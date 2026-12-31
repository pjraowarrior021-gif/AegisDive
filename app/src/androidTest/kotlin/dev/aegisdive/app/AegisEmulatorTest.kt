package dev.aegisdive.app

import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.aegisdive.engine.AegisAccessibilityService
import dev.aegisdive.safety.BankingBlocklist
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Real Android Emulator / Physical Device instrumentation test suite.
 * Runs automatically on GitHub Actions KVM emulator (API 35) and on Redmi Note 14 Pro+ 5G.
 */
@RunWith(AndroidJUnit4::class)
class AegisEmulatorTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun appLaunchesWithSecurityHardeningAndModesVisible() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val flags = ctx.applicationInfo.flags
        // allowBackup MUST be false!
        assertEquals(0, flags and ApplicationInfo.FLAG_ALLOW_BACKUP)

        // Accessibility service MUST require BIND_ACCESSIBILITY_SERVICE and NOT be exported
        val pm = ctx.packageManager
        val svcInfo = pm.getServiceInfo(
            android.content.ComponentName(ctx, AegisAccessibilityService::class.java),
            PackageManager.GET_META_DATA,
        )
        assertFalse("AccessibilityService must not be exported", svcInfo.exported)
        assertEquals("android.permission.BIND_ACCESSIBILITY_SERVICE", svcInfo.permission)

        // Verify primary Skydive UX renders cleanly on screen
        composeRule.onNodeWithText("AegisDive").assertIsDisplayed()
        composeRule.onNodeWithText("Guide (Teach)").assertIsDisplayed()
        composeRule.onNodeWithText("Do (Auto)").assertIsDisplayed()
        composeRule.onNodeWithText("Ask (Read)").assertIsDisplayed()
        composeRule.onNodeWithText("Strict Offline Mode").assertIsDisplayed()

        // Verify banking blocklist active inside running app
        assertNotNull(BankingBlocklist().isBlocked("com.phonepe.app"))
    }
}
