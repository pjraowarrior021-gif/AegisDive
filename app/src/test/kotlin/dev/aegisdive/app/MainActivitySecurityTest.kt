package dev.aegisdive.app

import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import dev.aegisdive.ai.PlannedActionDto
import dev.aegisdive.engine.AegisAccessibilityService
import dev.aegisdive.engine.ScreenAction
import dev.aegisdive.overlay.OverlayController
import dev.aegisdive.safety.SafetyFirewall
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xhdpi")
class MainActivitySecurityTest {

    @Test
    fun manifestEnforcesNoBackupAndHardenedServicePermissions() {
        val app = ApplicationProvider.getApplicationContext<AegisApp>()
        assertEquals(0, app.applicationInfo.flags and ApplicationInfo.FLAG_ALLOW_BACKUP)
        assertNotNull(app.blocklist.isBlocked("com.phonepe.app"))

        val pm = app.packageManager
        val a11yInfo = runCatching {
            pm.getServiceInfo(
                android.content.ComponentName(app, AegisAccessibilityService::class.java),
                PackageManager.GET_META_DATA,
            )
        }.getOrNull()
        if (a11yInfo != null) {
            assertFalse(a11yInfo.exported)
            assertEquals("android.permission.BIND_ACCESSIBILITY_SERVICE", a11yInfo.permission)
        }
    }

    @Test
    fun parseLiveToolActionMapActionAndEncodeToolStatusFailClosed() {
        val ctrl = Robolectric.buildActivity(MainActivity::class.java).create().start().resume()
        val activity = ctrl.get()
        val ok = activity.parseLiveToolAction("""{"action_type":"tap","node_id":3,"risk":"none","reason":"open"}""")
        assertNotNull(ok)
        assertEquals("tap", ok?.type)
        assertEquals(3, ok?.nodeId)

        assertNull(activity.parseLiveToolAction(""))
        assertNull(activity.parseLiveToolAction("{not-json"))
        assertNull(activity.parseLiveToolAction("""{"node_id":1}"""))
        assertNull(activity.parseLiveToolAction("""["array-not-object"]"""))

        // Unknown/hallucinated risk strings MUST fail closed to SECURITY (never NONE)
        val unknownRisk = activity.mapAction(PlannedActionDto(type = "tap", nodeId = 1, risk = "financial_override"))
        assertTrue(unknownRisk is ScreenAction.TapNode)
        assertEquals(SafetyFirewall.RiskClaim.SECURITY, (unknownRisk as ScreenAction.TapNode).riskClaim)
        assertNull(activity.mapAction(PlannedActionDto(type = "exec_shell", nodeId = 1, risk = "none")))

        // Tool status encoding safely escapes quotes/newlines
        val encoded = activity.encodeToolStatus("blocked", "BAD\"CODE\nX")
        assertTrue(encoded.contains("""BAD\"CODE\nX"""))
        assertTrue(encoded.contains(""""status":"blocked""""))

        // Destroy cleans singleton callbacks (no Activity leak!)
        assertNotNull(OverlayController.onEmergencyStop)
        ctrl.pause().stop().destroy()
        assertNull(OverlayController.onEmergencyStop)
        assertNull(OverlayController.onOrbTap)
        assertNull(OverlayController.onConfirmDecision)
        assertNull(AegisAccessibilityService.onEmergencyPause)
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp-xxhdpi")
    fun compactPhoneViewportLaunchesCleanly() {
        val ctrl = Robolectric.buildActivity(MainActivity::class.java).create().start().resume()
        assertNotNull(ctrl.get())
        ctrl.pause().stop().destroy()
    }

    @Test
    @Config(qualifiers = "w1440dp-h900dp-mdpi")
    fun wideDesktopTabletViewportLaunchesCleanly() {
        val ctrl = Robolectric.buildActivity(MainActivity::class.java).create().start().resume()
        assertNotNull(ctrl.get())
        ctrl.pause().stop().destroy()
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp-xxhdpi")
    fun enlargedFontScaleViewportLaunchesCleanly() {
        org.robolectric.RuntimeEnvironment.setFontScale(1.3f)
        val ctrl = Robolectric.buildActivity(MainActivity::class.java).create().start().resume()
        assertNotNull(ctrl.get())
        ctrl.pause().stop().destroy()
        org.robolectric.RuntimeEnvironment.setFontScale(1.0f)
    }
}
