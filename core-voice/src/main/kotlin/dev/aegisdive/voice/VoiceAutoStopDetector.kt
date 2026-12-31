package dev.aegisdive.voice

/**
 * Lightweight, zero-AI RMS energy detector (cleanly ported from FlowLite-Android).
 *
 * - Waits until real speech is detected (>= 2 consecutive frames above threshold)
 *   so quiet rooms never trigger premature stop.
 * - Resets silence timer whenever speech resumes.
 * - Fires true once when continuous silence hits [pauseTimeoutMs].
 */
class VoiceAutoStopDetector(
    private val pauseTimeoutMs: Long = 1600L,
    private val quietMode: Boolean = false,
) {
    private val speechThresholdRms: Float = if (quietMode) 0.014f else 0.024f
    private val silenceThresholdRms: Float = if (quietMode) 0.010f else 0.016f

    private var consecutiveSpeechFrames = 0
    private var speechDetected = false
    private var silenceElapsedMs = 0L
    private var triggered = false

    fun reset() {
        consecutiveSpeechFrames = 0
        speechDetected = false
        silenceElapsedMs = 0L
        triggered = false
    }

    fun onFrame(rms: Float, frameDurationMs: Long): Boolean {
        if (triggered) return false
        if (rms >= speechThresholdRms) {
            consecutiveSpeechFrames++
            if (consecutiveSpeechFrames >= 2) speechDetected = true
            silenceElapsedMs = 0L
            return false
        }
        consecutiveSpeechFrames = 0
        if (!speechDetected) return false
        if (rms <= silenceThresholdRms) {
            silenceElapsedMs += frameDurationMs.coerceAtLeast(1L)
            if (silenceElapsedMs >= pauseTimeoutMs) {
                triggered = true
                return true
            }
        }
        return false
    }

    companion object {
        /** Computes normalized RMS (0..1) from 16-bit little-endian PCM bytes. */
        fun computePcm16Rms(pcm: ByteArray): Float {
            if (pcm.size < 2) return 0f
            var sumSq = 0.0
            val samples = pcm.size / 2
            var i = 0
            while (i + 1 < pcm.size) {
                val lo = pcm[i].toInt() and 0xFF
                val hi = pcm[i + 1].toInt()
                val sample = (hi shl 8) or lo
                val norm = sample / 32768.0
                sumSq += norm * norm
                i += 2
            }
            return kotlin.math.sqrt(sumSq / samples).toFloat()
        }
    }
}
