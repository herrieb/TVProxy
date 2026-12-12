package uk.berrie.tv.player

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import okhttp3.OkHttpClient
import uk.berrie.tv.data.Api
import uk.berrie.tv.data.Marker
import uk.berrie.tv.data.Recording
import uk.berrie.tv.data.Source
import java.util.concurrent.TimeUnit

/**
 * Everything the provider sends is continuous MPEG-TS, even behind `.m3u8`
 * names, so every item is played as a progressive TS source with access-unit
 * detection (some channels have no AU delimiters and stall otherwise).
 */
@OptIn(UnstableApi::class)
object Players {

    /**
     * [bufferS] (setting "Buffer"): seconds of video collected before playback
     * starts and after a stall. A live stream arrives at real-time speed (after
     * the relay's ~5 s start burst), so a bigger buffer means a later start and
     * that much behind live, but it rides out longer hiccups of the provider.
     */
    fun bufferDurations(live: Boolean, bufferS: Int): IntArray {
        val b = bufferS.coerceIn(1, 120) * 1000
        return if (live) intArrayOf(maxOf(b, 10_000), maxOf(b * 3, 30_000), b, b)
        else intArrayOf(maxOf(b, 15_000), maxOf(b * 2, 50_000), minOf(b, 1_500), minOf(b, 3_000))
    }

    fun create(context: Context, live: Boolean, bufferS: Int = 2): ExoPlayer {
        val renderers = DefaultRenderersFactory(context)
            // FFmpeg audio (AC-3, E-AC-3, MP2) only where the device has no decoder
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
            .setEnableDecoderFallback(true)
        val load = DefaultLoadControl.Builder().apply {
            val d = bufferDurations(live, bufferS)
            setBufferDurationsMs(d[0], d[1], d[2], d[3])
        }.build()
        return ExoPlayer.Builder(context, renderers)
            .setLoadControl(load)
            .setSeekBackIncrementMs(10_000)
            .setSeekForwardIncrementMs(30_000)
            .build()
            .apply { setWakeMode(C.WAKE_MODE_NETWORK) }
    }

    /** OkHttp client that adds the device token, but only for this server's App API. */
    fun httpFor(api: Api?, live: Boolean): OkHttpClient =
        Api.defaultHttp.newBuilder()
            .readTimeout(if (live) 20 else 30, TimeUnit.SECONDS)
            .addInterceptor { chain ->
                val req = chain.request()
                val headers = api?.mediaHeaders(req.url.toString()) ?: emptyMap()   // the token (and the Adult key)
                if (headers.isEmpty()) chain.proceed(req)
                else chain.proceed(req.newBuilder().apply { headers.forEach { (k, v) -> header(k, v) } }.build())
            }
            .build()

    /** [transfer] hears every bit of data that arrives (the start watch of live channels). */
    fun source(api: Api?, url: String, live: Boolean, transfer: TransferListener? = null): MediaSource {
        val extractors = DefaultExtractorsFactory()
            .setTsExtractorFlags(
                DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS or
                    DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES,
            )
            .setConstantBitrateSeekingEnabled(true)
        val ds = OkHttpDataSource.Factory(httpFor(api, live)).setUserAgent("TVProxy-Android").setTransferListener(transfer)
        return ProgressiveMediaSource.Factory(ds, extractors)
            .createMediaSource(MediaItem.Builder().setUri(url).setMimeType("video/mp2t").build())
    }

    /**
     * A live channel: the server's own channels are continuous MPEG-TS ([source]); a partner channel's link answers a
     * redirect to an HLS playlist on the partner server ([hls], docs/PARTNER.md), which OkHttp follows (the token
     * header is dropped on the other host; the signed link is enough) and the HLS source plays (its segments are
     * resolved against the playlist's address after the redirect).
     */
    fun live(api: Api?, url: String, hls: Boolean, transfer: TransferListener? = null): MediaSource {
        if (!hls) return source(api, url, live = true, transfer = transfer)
        val ds = OkHttpDataSource.Factory(httpFor(api, live = true)).setUserAgent("TVProxy-Android").setTransferListener(transfer)
        return androidx.media3.exoplayer.hls.HlsMediaSource.Factory(ds)
            .createMediaSource(MediaItem.Builder().setUri(url).setMimeType(androidx.media3.common.MimeTypes.APPLICATION_M3U8).build())
    }

    /**
     * Ears only (§8): a channel's sound only (`/audio/live/<id>`): MPEG-TS with only audio, or ADTS. The
     * format is detected from the data (no fixed MIME type).
     */
    fun audio(api: Api?, url: String, transfer: TransferListener? = null): MediaSource {
        val extractors = DefaultExtractorsFactory()
            .setTsExtractorFlags(DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS)
        val ds = OkHttpDataSource.Factory(httpFor(api, live = true)).setUserAgent("TVProxy-Android").setTransferListener(transfer)
        return ProgressiveMediaSource.Factory(ds, extractors).createMediaSource(MediaItem.fromUri(url))
    }

    /**
     * A film file (MP4, MKV, WebM): the container is detected from the file and
     * ExoPlayer seeks in it with the file's own index.
     */
    fun file(api: Api?, url: String): MediaSource {
        val ds = OkHttpDataSource.Factory(httpFor(api, live = false)).setUserAgent("TVProxy-Android")
        return ProgressiveMediaSource.Factory(ds, DefaultExtractorsFactory())
            .createMediaSource(MediaItem.fromUri(url))
    }

    /**
     * A film with an external subtitle ([subtitle]: a WebVTT file on the device) and/or from the
     * device ([cacheKey]: a downloaded film, read through [Downloads.dataSourceFactory]).
     */
    fun film(context: Context, api: Api?, url: String, subtitle: MediaItem.SubtitleConfiguration?, cacheKey: String? = null): MediaSource {
        val upstream: androidx.media3.datasource.DataSource.Factory =
            if (cacheKey != null) uk.berrie.tv.download.Downloads.dataSourceFactory()
            else OkHttpDataSource.Factory(httpFor(api, live = false)).setUserAgent("TVProxy-Android")
        // file:// (the subtitle) from the device, http(s) through [upstream]
        val ds = androidx.media3.datasource.DefaultDataSource.Factory(context, upstream)
        val item = MediaItem.Builder().setUri(url).apply {
            cacheKey?.let { setCustomCacheKey(it) }
            subtitle?.let { setSubtitleConfigurations(listOf(it)) }
        }.build()
        return androidx.media3.exoplayer.source.DefaultMediaSourceFactory(ds, DefaultExtractorsFactory()).createMediaSource(item)
    }

    /** A (partly) downloaded recording: the device first, the network for the rest; [startByte] = jump point. */
    fun cached(uri: String, key: String, startByte: Long): MediaSource {
        val extractors = DefaultExtractorsFactory()
            .setTsExtractorFlags(
                DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS or
                    DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES,
            )
            .setConstantBitrateSeekingEnabled(true)
        val base = uk.berrie.tv.download.Downloads.dataSourceFactory()
        val ds = if (startByte > 0) uk.berrie.tv.download.OffsetDataSource.Factory(base, startByte) else base
        return ProgressiveMediaSource.Factory(ds, extractors)
            .createMediaSource(MediaItem.Builder().setUri(uri).setCustomCacheKey(key).setMimeType("video/mp2t").build())
    }

    /** URL of [src] starting at [byte]: server `…/file?skip=N`, home `/<token>/skip/N/<source>/<path>`. */
    fun skipUrl(src: Source, byte: Long): String {
        if (byte <= 0) return src.url
        return if (src.where == "home") src.url.replaceFirst("/files/", "/skip/$byte/")
        else src.url + (if ('?' in src.url) "&" else "?") + "skip=$byte"
    }

    /** Seconds from the recording start of a marker (for progress and the clock). */
    fun offsetOf(r: Recording, m: Marker): Double = (m.at - r.start).coerceAtLeast(0.0)
}
