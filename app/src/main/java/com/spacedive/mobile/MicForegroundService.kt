package com.spacedive.mobile

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.os.Build
import android.os.IBinder

class MicForegroundService : Service() {

    companion object {
        const val ACTION_START = "com.spacedive.mobile.ACTION_START_MIC"
        const val ACTION_STOP = "com.spacedive.mobile.ACTION_STOP_MIC"
        private const val CHANNEL_ID = "spacedive_live_channel"
        private const val NOTIF_ID = 401
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            VoiceSessionController.onForegroundStopped()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "SpaceDive Live Session", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val notif = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(NOTIF_ID, notif)
        }
        VoiceSessionController.onForegroundMicReady(applicationContext)
        return START_STICKY
    }

    override fun onDestroy() {
        VoiceSessionController.onForegroundStopped()
        super.onDestroy()
    }

    private fun buildNotification(): Notification {
        val stopPi = PendingIntent.getService(
            this, 1, Intent(this, MicForegroundService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val openPi = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) Notification.Builder(this, CHANNEL_ID)
        else { @Suppress("DEPRECATION") Notification.Builder(this) }
        val stopAction = Notification.Action.Builder(null as Icon?, "Stop", stopPi).build()
        return builder
            .setSmallIcon(R.drawable.ic_skydive_cursor)
            .setContentTitle("SpaceDive is live")
            .setContentText("Listening — speak any command")
            .setOngoing(true)
            .setContentIntent(openPi)
            .addAction(stopAction)
            .build()
    }
}
