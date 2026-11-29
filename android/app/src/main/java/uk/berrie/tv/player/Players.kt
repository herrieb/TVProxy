package uk.berrie.tv.player

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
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

    fun create(context: Context, live: Boolean): ExoPlayer {
        val renderers = DefaultRenderersFactory(context)
            // FFmpeg audio (AC-3, E-AC-3, MP2) only where the device has no decoder
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
            .setEnableDecoderFallback(true)
        val load = DefaultLoadControl.Builder().apply {
            if (live) setBufferDurationsMs(10_000, 30_000, 2_000, 4_000)
            else setBufferDurationsMs(15_000, 50_000, 1_500, 3_000)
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
                val token = api?.token
                if (api != null && token != null && api.ownsUrl(req.url.toString()))
                    chain.proceed(req.newBuilder().header("Authorization", "Bearer $token").build())
                else chain.proceed(req)
            }
            .build()

    fun source(api: Api?, url: String, live: Boolean): MediaSource {
        val extractors = DefaultExtractorsFactory()
            .setTsExtractorFlags(
                DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS or
                    DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES,
            )
            .setConstantBitrateSeekingEnabled(true)
        val ds = OkHttpDataSource.Factory(httpFor(api, live)).setUserAgent("TVProxy-Android")
        return ProgressiveMediaSource.Factory(ds, extractors)
            .createMediaSource(MediaItem.Builder().setUri(url).setMimeType("video/mp2t").build())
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
