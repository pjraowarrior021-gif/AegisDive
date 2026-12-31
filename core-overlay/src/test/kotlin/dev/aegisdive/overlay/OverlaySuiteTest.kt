package dev.aegisdive.overlay

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.test.core.app.ApplicationProvider
import dev.aegisdive.engine.AgentMode
import dev.aegisdive.engine.NodeBounds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OverlaySuiteTest {

    @Test
    fun overlayControllerTransitionsCleanly() {
        OverlayController.reset()
        assertEquals(OrbState.OFF, OverlayController.uiState.value.orbState)

        OverlayController.setMode(AgentMode.DO)
        assertEquals(AgentMode.DO, OverlayController.uiState.value.mode)

        OverlayController.setState(OrbState.LISTENING, "Listening")
        assertEquals(OrbState.LISTENING, OverlayController.uiState.value.orbState)

        val bounds = NodeBounds(100, 300, 500, 420)
        OverlayController.showGuide(bounds, "Tap Dark Theme")
        assertEquals(OrbState.GUIDE, OverlayController.uiState.value.orbState)
        assertEquals("Tap Dark Theme", OverlayController.uiState.value.guidePrompt?.instruction)
        OverlayController.clearGuide()
        assertNull(OverlayController.uiState.value.guidePrompt)

        OverlayController.showConfirm(ConfirmPrompt("tok1", bounds, "Confirm send", "SEND", 30))
        assertEquals(OrbState.CONFIRM, OverlayController.uiState.value.orbState)
        OverlayController.clearConfirm()
        assertNull(OverlayController.uiState.value.confirmPrompt)
    }

    @Test
    fun guideOverlayViewRendersAboveAndBelowTargetsWithoutCrashing() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val view = GuideOverlayView(ctx)
        view.layout(0, 0, 1080, 2400)
        val bmp = Bitmap.createBitmap(1080, 2400, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)

        // Null guide -> safe no-op
        view.setGuide(null)
        view.draw(canvas)

        // Target near bottom -> label pill above
        view.setGuide(GuidePrompt(NodeBounds(100, 900, 600, 1020), "Tap Settings button here"))
        view.draw(canvas)
        assertEquals(android.view.View.VISIBLE, view.visibility)

        // Target near top -> label pill below
        view.setGuide(GuidePrompt(NodeBounds(50, 20, 400, 100), "Top bar button"))
        view.draw(canvas)
        assertTrue(view.visibility == android.view.View.VISIBLE)

        // Pre-layout zero dimensions -> safe no-op
        val zeroView = GuideOverlayView(ctx)
        zeroView.setGuide(GuidePrompt(NodeBounds(10, 10, 50, 50), "Before layout"))
        zeroView.draw(canvas)
        bmp.recycle()
    }
}
