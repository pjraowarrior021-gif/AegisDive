package dev.aegisdive.engine

import android.graphics.Bitmap
import dev.aegisdive.safety.SafetyFirewall
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EngineExtraTest {

    @Test
    fun edgeGuardClampsTapsAndDodgesGestureStripsAndPullToRefresh() {
        val clamped = EdgeGuard.clampTap(-50f, 9999f, 1080, 2400)
        assertTrue(clamped.x >= 12f && clamped.y <= 2388f)

        val (upStart, upEnd) = EdgeGuard.safeSwipe(ScrollDirection.UP, 1080, 2400)
        assertTrue("Scroll UP must start below pull-to-refresh strip", upStart.y > 200f)
        assertTrue(upEnd.y > upStart.y)

        val (dnStart, dnEnd) = EdgeGuard.safeSwipe(ScrollDirection.DOWN, 1080, 2400)
        assertTrue(dnStart.y > dnEnd.y)

        val (lStart, lEnd) = EdgeGuard.safeSwipe(ScrollDirection.LEFT, 1080, 2400)
        assertTrue(lStart.x < lEnd.x)

        val (rStart, rEnd) = EdgeGuard.safeSwipe(ScrollDirection.RIGHT, 1080, 2400)
        assertTrue(rStart.x > rEnd.x)
    }

    @Test
    fun loopGuardDetectsRepeatedCallAndNoChangeSteps() {
        val lg = LoopGuard(maxRepeatedCall = 2, maxNoChangeSteps = 2)
        assertNull(lg.checkBeforeAction("h1", "TAP:1"))
        lg.recordOutcome("h1", "h1", "TAP:1")
        lg.recordOutcome("h1", "h1", "TAP:1")
        assertNotNull(lg.checkBeforeAction("h1", "TAP:1"))
        assertTrue(lg.isStuckNoChange())
        lg.reset()
        assertFalse(lg.isStuckNoChange())
        assertNull(lg.checkBeforeAction("h1", "TAP:1"))
    }

    @Test
    fun screenCaptureFallbackEnforcesPolicyAndCompressesUnder48Kb() {
        val blockedEval = SafetyFirewall.Evaluation(SafetyFirewall.Verdict.HARD_BLOCK, "BANK", "blocked", allowsScreenshot = false)
        assertFalse(ScreenCaptureFallback.isScreenshotPermitted(ScreenCaptureFallback.CapturePolicyInput(blockedEval, decisionNeedsVision = true)))

        val safeEval = SafetyFirewall.Evaluation(SafetyFirewall.Verdict.ALLOW, "SAFE", "ok", allowsScreenshot = true)
        assertFalse(ScreenCaptureFallback.isScreenshotPermitted(ScreenCaptureFallback.CapturePolicyInput(safeEval, decisionNeedsVision = false)))
        assertFalse(ScreenCaptureFallback.isScreenshotPermitted(ScreenCaptureFallback.CapturePolicyInput(safeEval, decisionNeedsVision = true, isFlagSecure = true)))
        assertFalse(ScreenCaptureFallback.isScreenshotPermitted(ScreenCaptureFallback.CapturePolicyInput(safeEval, decisionNeedsVision = true, userOptedOutScreenshots = true)))
        assertTrue(ScreenCaptureFallback.isScreenshotPermitted(ScreenCaptureFallback.CapturePolicyInput(safeEval, decisionNeedsVision = true)))

        val bmp = Bitmap.createBitmap(1080, 2400, Bitmap.Config.ARGB_8888)
        val jpeg = ScreenCaptureFallback.compressUnderLimit(bmp)
        assertTrue("Compressed JPEG must stay <= 48 KiB", jpeg.size in 1..ScreenCaptureFallback.MAX_JPEG_BYTES)
        bmp.recycle()
    }
}
