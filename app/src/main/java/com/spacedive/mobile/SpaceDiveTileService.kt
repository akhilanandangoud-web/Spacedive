package com.spacedive.mobile

import android.Manifest
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.core.content.ContextCompat

class SpaceDiveTileService : TileService() {

    override fun onStartListening() { super.onStartListening(); refreshTile() }

    private fun refreshTile() {
        val tile = qsTile ?: return
        val active = VoiceSessionController.isRunning
        tile.state = if (active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) tile.subtitle = if (active) "Active" else "Go"
        tile.updateTile()
    }

    override fun onClick() {
        super.onClick()
        if (VoiceSessionController.isRunning) { VoiceSessionController.stop(this); refreshTile(); return }
        val hasMic = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (hasMic && SpaceDiveAccessibilityService.instance != null && Prefs.hasAnyKey(this)) {
            VoiceSessionController.start(this); refreshTile()
        } else {
            val intent = Intent(this, MainActivity::class.java).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
            if (Build.VERSION.SDK_INT >= 34) {
                startActivityAndCollapse(PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
            } else { @Suppress("DEPRECATION") startActivityAndCollapse(intent) }
        }
    }
}
