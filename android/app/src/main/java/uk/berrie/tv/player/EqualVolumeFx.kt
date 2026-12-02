package uk.berrie.tv.player

import android.media.audiofx.DynamicsProcessing
import androidx.media3.common.C
import uk.berrie.tv.data.EqualVolume

/**
 * Equal volume (§9, Android TV): a one-band compressor (+ makeup gain, and a limiter at night) on the
 * player's audio session with [DynamicsProcessing] (Android 9+). The numbers come from
 * [EqualVolume.params]. When the effect cannot be built, [apply] says so and nothing changes: the
 * sound always keeps playing. Sound passed through to an amplifier (AC-3 passthrough) is not changed.
 */
class EqualVolumeFx {
    private var fx: DynamicsProcessing? = null
    private var key: Triple<Int, String, Int>? = null

    /** On for [mode] on [sessionId] with [channels] channels (off: released). False when it could not be built. */
    fun apply(sessionId: Int, mode: String, channels: Int): Boolean {
        val p = EqualVolume.params(mode)
        if (p == null || sessionId == C.AUDIO_SESSION_ID_UNSET || sessionId == 0) { release(); return true }
        val ch = channels.coerceIn(1, 8)
        val k = Triple(sessionId, EqualVolume.of(mode), ch)
        if (k == key && fx != null) return true
        release()
        return try {
            val cfg = DynamicsProcessing.Config.Builder(
                DynamicsProcessing.VARIANT_FAVOR_TIME_RESOLUTION, ch,
                false, 0,          // pre-EQ
                true, 1,           // one compressor band over everything
                false, 0,          // post-EQ
                p.limiter,
            ).build()
            cfg.setMbcBandAllChannelsTo(0, DynamicsProcessing.MbcBand(
                true, 20_000f, p.attackMs, p.releaseMs, p.ratio, p.thresholdDb, p.kneeDb,
                -90f, 1f,          // no noise gate / expander
                0f, p.makeupDb,
            ))
            if (p.limiter) cfg.setLimiterAllChannelsTo(DynamicsProcessing.Limiter(true, true, 0, 1f, 60f, 10f, p.limiterThresholdDb, 0f))
            fx = DynamicsProcessing(0, sessionId, cfg).apply { enabled = true }
            key = k
            true
        } catch (e: Throwable) {
            release()
            false
        }
    }

    fun release() {
        runCatching { fx?.release() }
        fx = null; key = null
    }
}
