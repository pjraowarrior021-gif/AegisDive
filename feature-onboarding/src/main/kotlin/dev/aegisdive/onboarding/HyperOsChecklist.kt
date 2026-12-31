package dev.aegisdive.onboarding

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.content.ContextCompat

/**
 * HyperOS 3 (Android 16) permission checker & deep-link helper specifically tuned
 * for Xiaomi Redmi Note 14 Pro+ 5G (sideloaded APK restricted settings, dual autostart,
 * aggressive battery killing, background pop-ups, and Lock-in-Recents).
 */
object HyperOsChecklist {

    data class ChecklistItem(
        val id: String,
        val title: String,
        val detail: String,
        val granted: Boolean,
        val actionIntent: Intent?,
    )

    fun buildChecklist(context: Context, accessibilityServiceComponent: ComponentName): List<ChecklistItem> {
        val pkgUri = Uri.parse("package:${context.packageName}")
        val overlayOk = Settings.canDrawOverlays(context)
        val a11yOk = isAccessibilityEnabled(context, accessibilityServiceComponent)
        val micOk = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        val notifOk = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        } else true
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val batteryOk = pm?.isIgnoringBatteryOptimizations(context.packageName) ?: false

        return listOf(
            ChecklistItem(
                id = "restricted",
                title = "Allow Restricted Settings (Android 13–16)",
                detail = "For sideloaded APKs: App info -> ⋮ -> Allow restricted settings.",
                granted = a11yOk,
                actionIntent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkgUri),
            ),
            ChecklistItem(
                id = "accessibility",
                title = "Accessibility Service",
                detail = "Turn ON Settings -> Accessibility -> Downloaded apps -> AegisDive.",
                granted = a11yOk,
                actionIntent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS),
            ),
            ChecklistItem(
                id = "overlay",
                title = "Display Over Other Apps",
                detail = "Needed for the floating orb, Guide highlight rings, and Confirm Pill.",
                granted = overlayOk,
                actionIntent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, pkgUri),
            ),
            ChecklistItem(
                id = "battery",
                title = "Battery: No Restrictions",
                detail = "Prevents HyperOS 3 from killing AegisDive mid-task.",
                granted = batteryOk,
                actionIntent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
            ),
            ChecklistItem(
                id = "hyperos_autostart",
                title = "HyperOS Dual Autostart + Pop-ups",
                detail = "Enable Background autostart in App Permissions AND Security app, plus 'Open new windows in background'.",
                granted = false, // Xiaomi exposes no reliable read API
                actionIntent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkgUri),
            ),
            ChecklistItem(
                id = "mic",
                title = "Microphone (Optional for Live Voice)",
                detail = "Skip if you only use Type mode.",
                granted = micOk,
                actionIntent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkgUri),
            ),
            ChecklistItem(
                id = "notifications",
                title = "Notifications (Persistent STOP button)",
                detail = "Keeps the emergency STOP action always reachable.",
                granted = notifOk,
                actionIntent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                    putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                },
            ),
        )
    }

    fun isAccessibilityEnabled(context: Context, serviceComponent: ComponentName): Boolean {
        val enabled = Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
        ) ?: return false
        val flat = serviceComponent.flattenToString()
        val short = serviceComponent.flattenToShortString()
        return enabled.split(':').any { it.equals(flat, ignoreCase = true) || it.equals(short, ignoreCase = true) }
    }
}
