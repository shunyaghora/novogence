package com.novogence.novoring.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.novogence.novoring.MainActivity
import com.novogence.novoring.NovoRingApplication
import com.novogence.novoring.R

/**
 * Connected-device foreground service keeping BLE accelerometer reception and gesture
 * triggering active when NovoRing is backgrounded (e.g., while scrolling other apps).
 */
class RingForegroundService : Service() {

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val controller = (application as NovoRingApplication).controller
        when (intent?.action) {
            ACTION_TOGGLE_ARM -> controller.toggleArmed()
            ACTION_STOP -> {
                controller.disconnect()
                stopSelf()
                return START_NOT_STICKY
            }
        }
        val notification = buildNotification(controller)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun buildNotification(controller: RingController): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val toggleIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, RingForegroundService::class.java).setAction(ACTION_TOGGLE_ARM),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stopIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, RingForegroundService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val armed = controller.appSettings.value.armed
        val ringName = controller.bleClient.state.value.connectedName ?: "Smart ring"
        val statusText = if (armed) "$ringName · Gestures armed" else "$ringName · Gestures paused"

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("NovoRing")
            .setContentText(statusText)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(0, if (armed) "Pause" else "Resume", toggleIntent)
            .addAction(0, "Disconnect", stopIntent)
            .build()
    }

    private fun createChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "NovoRing Connection",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Keeps smart ring gesture control active in the background"
        }
        nm.createNotificationChannel(channel)
    }

    companion object {
        private const val CHANNEL_ID = "novoring_ble_channel"
        private const val NOTIFICATION_ID = 4201
        const val ACTION_TOGGLE_ARM = "com.novogence.novoring.ACTION_TOGGLE_ARM"
        const val ACTION_STOP = "com.novogence.novoring.ACTION_STOP"
    }
}
