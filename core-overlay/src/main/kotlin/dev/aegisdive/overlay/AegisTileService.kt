package dev.aegisdive.overlay

import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/**
 * HyperOS 3 / Android 16 Quick Settings Tile for one-swipe master ON/OFF of AegisDive.
 */
class AegisTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        syncTile()
    }

    override fun onClick() {
        super.onClick()
        val currentlyOn = OverlayController.uiState.value.orbState != OrbState.OFF
        if (currentlyOn) {
            OverlayController.onEmergencyStop?.invoke()
            OverlayController.onTileToggle?.invoke(false)
            stopService(Intent(this, FloatingOrbService::class.java))
            OverlayController.setState(OrbState.OFF, "Off")
        } else {
            if (!Settings.canDrawOverlays(this)) {
                OverlayController.setState(OrbState.BLOCKED, "Enable overlay permission")
                syncTile()
                return
            }
            val intent = Intent(this, FloatingOrbService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(intent)
            } else {
                startService(intent)
            }
            OverlayController.setState(OrbState.IDLE, "Ready")
            OverlayController.onTileToggle?.invoke(true)
        }
        syncTile()
    }

    private fun syncTile() {
        val tile = qsTile ?: return
        val on = OverlayController.uiState.value.orbState != OrbState.OFF
        tile.state = if (on) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = if (on) "AegisDive ON" else "AegisDive"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = OverlayController.uiState.value.mode.name
        }
        tile.updateTile()
    }
}
