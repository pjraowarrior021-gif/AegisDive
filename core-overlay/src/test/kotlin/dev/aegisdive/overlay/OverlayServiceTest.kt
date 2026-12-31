package dev.aegisdive.overlay

import android.content.Intent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSettings

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OverlayServiceTest {

    @Test
    fun floatingOrbServiceStopsCleanlyWithoutOverlayPermissionAndOnActionStop() {
        ShadowSettings.setCanDrawOverlays(false)
        OverlayController.reset()
        val ctrl = Robolectric.buildService(FloatingOrbService::class.java).create()
        val svc = ctrl.get()
        assertNotNull(svc)
        // Without overlay permission in Robolectric default shadow, state reports OFF
        assertEquals(OrbState.OFF, OverlayController.uiState.value.orbState)
        var stopped = false
        OverlayController.onEmergencyStop = { stopped = true }
        svc.onStartCommand(Intent().setAction(FloatingOrbService.ACTION_STOP), 0, 1)
        assertTrue(stopped)
        svc.setTemporarilyHiddenForCapture(true)
        svc.setTemporarilyHiddenForCapture(false)
        ctrl.destroy()
        assertNull(FloatingOrbService.instance)
        OverlayController.onEmergencyStop = null
    }

    @Test
    fun floatingOrbServiceAttachesViewsWhenOverlayGrantedAndRendersAllStates() {
        ShadowSettings.setCanDrawOverlays(true)
        OverlayController.reset()
        val ctrl = Robolectric.buildService(FloatingOrbService::class.java).create()
        val svc = ctrl.get()
        assertNotNull(FloatingOrbService.instance)
        listOf(
            OrbState.IDLE, OrbState.LISTENING, OrbState.THINKING,
            OrbState.ACTING, OrbState.GUIDE, OrbState.CONFIRM, OrbState.BLOCKED, OrbState.OFF,
        ).forEach { OverlayController.setState(it, it.label) }
        OverlayController.showGuide(dev.aegisdive.engine.NodeBounds(10, 200, 300, 280), "Tap here")
        OverlayController.showConfirm(ConfirmPrompt("tok-ov", dev.aegisdive.engine.NodeBounds(10, 200, 300, 280), "Confirm?", "SEND", 5))
        svc.setTemporarilyHiddenForCapture(true)
        svc.setTemporarilyHiddenForCapture(false)
        OverlayController.clearConfirm()
        OverlayController.clearGuide()
        ctrl.destroy()
        assertNull(FloatingOrbService.instance)
        ShadowSettings.setCanDrawOverlays(false)
    }

    @Test
    fun tileServiceInitializesAndTogglesSafely() {
        ShadowSettings.setCanDrawOverlays(false)
        OverlayController.reset()
        val tileCtrl = Robolectric.buildService(AegisTileService::class.java).create()
        val tileSvc = tileCtrl.get()
        tileSvc.onStartListening()
        tileSvc.onClick()
        // Without overlay permission, switches to BLOCKED instead of crashing
        assertEquals(OrbState.BLOCKED, OverlayController.uiState.value.orbState)

        // With overlay permission ON, toggles OFF -> ON (IDLE) -> OFF
        ShadowSettings.setCanDrawOverlays(true)
        OverlayController.reset()
        tileSvc.onClick()
        assertEquals(OrbState.IDLE, OverlayController.uiState.value.orbState)
        var stopped = false
        OverlayController.onEmergencyStop = { stopped = true }
        tileSvc.onClick()
        assertTrue(stopped)
        assertEquals(OrbState.OFF, OverlayController.uiState.value.orbState)
        OverlayController.onEmergencyStop = null
        ShadowSettings.setCanDrawOverlays(false)
        // Note: tileCtrl.destroy() omitted due to Robolectric 4.14.1 ShadowTileService ClassCastException bug.
    }
}
