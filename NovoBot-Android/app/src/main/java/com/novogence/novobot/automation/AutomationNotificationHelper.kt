package com.novogence.novobot.automation

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.novogence.novobot.MainActivity
import com.novogence.novobot.R

object AutomationNotificationHelper {
    const val CHANNEL_RUNNING = "novobot_scheduled_running"
    const val CHANNEL_RESULTS = "novobot_scheduled_results"
    const val FOREGROUND_NOTIFICATION_ID = 41001

    fun ensureChannels(context: Context) {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return

        val runningChannel = NotificationChannel(
            CHANNEL_RUNNING,
            "Scheduled Tasks (Running)",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Shown while NovoBot executes a scheduled automation in the background."
            setShowBadge(false)
        }
        manager.createNotificationChannel(runningChannel)

        val resultsChannel = NotificationChannel(
            CHANNEL_RESULTS,
            "Scheduled Tasks (Results)",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Completion updates and alerts for scheduled automations."
        }
        manager.createNotificationChannel(resultsChannel)
    }

    fun canPostNotifications(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                return false
            }
        }
        return NotificationManagerCompat.from(context).areNotificationsEnabled()
    }

    fun buildRunningNotification(context: Context, title: String, contentText: String): Notification {
        ensureChannels(context)
        val openIntent = Intent(context, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        val pi = PendingIntent.getActivity(
            context,
            FOREGROUND_NOTIFICATION_ID,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(context, CHANNEL_RUNNING)
            .setSmallIcon(R.drawable.ic_stat_novobot)
            .setContentTitle(title)
            .setContentText(contentText)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setContentIntent(pi)
            .build()
    }

    fun showResultNotification(
        context: Context,
        automationId: String,
        automationName: String,
        succeeded: Boolean,
        summaryText: String,
        conversationId: String?
    ) {
        if (!canPostNotifications(context)) return
        ensureChannels(context)
        val openIntent = Intent(context, MainActivity::class.java).apply {
            data = Uri.parse("novobot://result/$automationId/${conversationId.orEmpty()}")
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
            )
            if (!conversationId.isNullOrBlank()) {
                putExtra(MainActivity.EXTRA_OPEN_CONVERSATION_ID, conversationId)
            }
        }
        val reqCode = ("result:$automationId").hashCode()
        val pi = PendingIntent.getActivity(
            context,
            reqCode,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val cleanSummary = summaryText.replace(Regex("\\s+"), " ").trim().take(240)
            .ifBlank { if (succeeded) "Completed successfully." else "Failed to execute." }
        val title = if (succeeded) {
            "Scheduled task completed: $automationName"
        } else {
            "Scheduled task failed: $automationName"
        }
        val notification = NotificationCompat.Builder(context, CHANNEL_RESULTS)
            .setSmallIcon(R.drawable.ic_stat_novobot)
            .setContentTitle(title)
            .setContentText(cleanSummary)
            .setStyle(NotificationCompat.BigTextStyle().bigText(cleanSummary))
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(pi)
            .build()
        runCatching {
            NotificationManagerCompat.from(context).notify(reqCode, notification)
        }
    }

    fun showTapToRunNotification(
        context: Context,
        automationId: String,
        automationName: String,
        reason: String
    ) {
        if (!canPostNotifications(context)) return
        ensureChannels(context)
        val launchIntent = Intent(context, MainActivity::class.java).apply {
            data = Uri.parse("novobot://run/$automationId")
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
            )
            putExtra(MainActivity.EXTRA_RUN_AUTOMATION_ID, automationId)
        }
        val reqCode = ("taprun:$automationId").hashCode()
        val pi = PendingIntent.getActivity(
            context,
            reqCode,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_RESULTS)
            .setSmallIcon(R.drawable.ic_stat_novobot)
            .setContentTitle("Scheduled task ready: $automationName")
            .setContentText(reason)
            .setStyle(NotificationCompat.BigTextStyle().bigText(reason))
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setContentIntent(pi)
            .build()
        runCatching {
            NotificationManagerCompat.from(context).notify(reqCode, notification)
        }
    }
}
