package dev.aegisdive.onboarding

import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HyperOsChecklistTest {

    @Test
    fun buildsAllSevenHyperOs3ChecklistItemsAndDetectsA11y() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val comp = ComponentName(ctx, "dev.aegisdive.engine.AegisAccessibilityService")

        Settings.Secure.putString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, "")
        assertFalse(HyperOsChecklist.isAccessibilityEnabled(ctx, comp))

        val items = HyperOsChecklist.buildChecklist(ctx, comp)
        assertEquals(7, items.size)
        assertTrue(items.any { it.id == "hyperos_autostart" })
        assertTrue(items.any { it.id == "restricted" })
        assertTrue(items.all { it.actionIntent != null })

        // Enable accessibility via Settings.Secure shadow
        Settings.Secure.putString(
            ctx.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            comp.flattenToString(),
        )
        assertTrue(HyperOsChecklist.isAccessibilityEnabled(ctx, comp))
        assertTrue(HyperOsChecklist.buildChecklist(ctx, comp).first { it.id == "accessibility" }.granted)
    }
}
