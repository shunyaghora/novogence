package com.novogence.novobot.automation

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import com.novogence.novobot.data.models.SavedAutomation
import java.util.Calendar

/**
 * Local AlarmManager scheduler for SavedAutomations.
 * Uses exact alarms when permitted and gracefully falls back to allow-while-idle alarms otherwise.
 */
object AutomationScheduler {
    const val ACTION_RUN_SCHEDULED = "com.novogence.novobot.ACTION_RUN_SCHEDULED_AUTOMATION"
    const val EXTRA_AUTOMATION_ID = "com.novogence.novobot.EXTRA_AUTOMATION_ID"

    fun computeNextTriggerEpochMs(hour: Int, minute: Int, nowEpochMs: Long = System.currentTimeMillis()): Long {
        val cal = Calendar.getInstance().apply {
            timeInMillis = nowEpochMs
            set(Calendar.HOUR_OF_DAY, hour.coerceIn(0, 23))
            set(Calendar.MINUTE, minute.coerceIn(0, 59))
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        if (cal.timeInMillis <= nowEpochMs + 1000L) {
            cal.add(Calendar.DAY_OF_YEAR, 1)
        }
        return cal.timeInMillis
    }

    fun schedule(context: Context, automation: SavedAutomation): Long? {
        if (!automation.scheduleEnabled) {
            cancel(context, automation.id)
            return null
        }
        val triggerAt = computeNextTriggerEpochMs(automation.scheduleHour, automation.scheduleMinute)
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return null
        val pi = buildPendingIntent(context, automation.id)

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !alarmManager.canScheduleExactAlarms()) {
                alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
            } else {
                alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
            }
        } catch (_: SecurityException) {
            alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
        }
        return triggerAt
    }

    fun cancel(context: Context, automationId: String) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val pi = buildPendingIntent(context, automationId)
        runCatching { alarmManager.cancel(pi) }
        runCatching { pi.cancel() }
    }

    private fun buildPendingIntent(context: Context, automationId: String): PendingIntent {
        val intent = Intent(context, AutomationAlarmReceiver::class.java).apply {
            action = ACTION_RUN_SCHEDULED
            putExtra(EXTRA_AUTOMATION_ID, automationId)
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        return PendingIntent.getBroadcast(context, automationId.hashCode(), intent, flags)
    }
}
