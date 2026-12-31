package dev.aegisdive.voice

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceAutoStopDetectorTest {

    @Test
    fun ignoresQuietRoomThenAutoStopsOnceAfterSpeechAndPause() {
        val det = VoiceAutoStopDetector(pauseTimeoutMs = 500L)
        repeat(10) { assertFalse(det.onFrame(0.002f, 100L)) }

        // Speech starts (>= 2 frames)
        assertFalse(det.onFrame(0.08f, 100L))
        assertFalse(det.onFrame(0.09f, 100L))

        // Short pause does not trigger
        assertFalse(det.onFrame(0.005f, 200L))
        // Resumed speech resets timer
        assertFalse(det.onFrame(0.07f, 100L))

        // Full pause triggers exactly once
        assertFalse(det.onFrame(0.005f, 400L))
        assertTrue(det.onFrame(0.005f, 100L))
        assertFalse(det.onFrame(0.005f, 100L))
    }

    @Test
    fun pcm16RmsComputesNonZeroEnergyForSignal() {
        val silence = ByteArray(100)
        assertTrue(VoiceAutoStopDetector.computePcm16Rms(silence) == 0f)
        val tone = byteArrayOf(0x00, 0x40, 0x00, 0x40) // 16384 = 0.5 normalized
        assertTrue(VoiceAutoStopDetector.computePcm16Rms(tone) > 0.45f)
        assertTrue(VoiceAutoStopDetector.computePcm16Rms(byteArrayOf(0x01)) == 0f)
    }

    @Test
    fun quietModeResetAndNonPositiveFrameDurationWork() {
        val det = VoiceAutoStopDetector(pauseTimeoutMs = 2L, quietMode = true)
        assertFalse(det.onFrame(0.015f, 0L))
        assertFalse(det.onFrame(0.016f, 0L))
        assertFalse(det.onFrame(0.005f, 0L)) // coerced to 1ms
        assertTrue(det.onFrame(0.005f, 0L))  // hits 2ms
        det.reset()
        assertFalse(det.onFrame(0.005f, 100L))
    }
}
