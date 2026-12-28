package com.novogence.novobot.automation

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.util.Log
import com.novogence.novobot.MainActivity
import com.novogence.novobot.data.models.SavedAutomation
import com.novogence.novobot.data.storage.AutomationStore
import java.util.Calendar

/**
 * Local AlarmManager scheduler for SavedAutomations.
 * Uses setAlarmClock when exact alarms are permitted (immune to Doze deferral and grants
 * foreground-service exemption), with graceful fallback to setExactAndAllowWhileIdle /
 * setAndAllowWhileIdle otherwise.
 */
object AutomationScheduler {
    private const val TAG = "AutomationScheduler"
    const val ACTION_RUN_SCHEDULED = "com.novogence.novobot.ACTION_RUN_SCHEDULED_AUTOMATION"
    const val EXTRA_AUTOMATION_ID = "com.novogence.novobot.EXTRA_AUTOMATION_ID"

    data class ReconciledSchedule(
        val automation: SavedAutomation,
        val armAtEpochMs: Long?
    )

    fun canScheduleExactAlarms(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return false
        return alarmManager.canScheduleExactAlarms()
    }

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

    /**
     * Computes the next daily trigger after an alarm fires, using a 60-second safety margin
     * so an alarm delivered slightly early (or right on the boundary) never double-fires on the same day.
     */
    fun computeNextTriggerAfterFireEpochMs(
        hour: Int,
        minute: Int,
        firedAtEpochMs: Long = System.currentTimeMillis(),
        scheduledForEpochMs: Long? = null
    ): Long {
        val referenceMs = maxOf(firedAtEpochMs, scheduledForEpochMs ?: firedAtEpochMs) + 60_000L
        return computeNextTriggerEpochMs(hour, minute, referenceMs)
    }

    /**
     * Pure reconciliation rule used on boot, time/timezone change, package update, and app startup.
     */
    fun reconcileScheduleOnStartup(
        automation: SavedAutomation,
        nowEpochMs: Long = System.currentTimeMillis()
    ): ReconciledSchedule {
        if (!automation.scheduleEnabled) {
            return ReconciledSchedule(automation, armAtEpochMs = null)
        }
        if (automation.scheduleRepeatDaily) {
            val next = computeNextTriggerEpochMs(automation.scheduleHour, automation.scheduleMinute, nowEpochMs)
            return ReconciledSchedule(automation.copy(nextRunEpochMs = next), armAtEpochMs = next)
        }
        val savedNext = automation.nextRunEpochMs
        return when {
            savedNext != null && savedNext > nowEpochMs + 1000L -> {
                ReconciledSchedule(automation, armAtEpochMs = savedNext)
            }
            savedNext == null -> {
                val next = computeNextTriggerEpochMs(automation.scheduleHour, automation.scheduleMinute, nowEpochMs)
                ReconciledSchedule(automation.copy(nextRunEpochMs = next), armAtEpochMs = next)
            }
            else -> {
                // One-time scheduled alarm time passed while the device was off or unable to deliver.
                ReconciledSchedule(
                    automation = automation.copy(
                        scheduleEnabled = false,
                        nextRunEpochMs = null,
                        lastRunStatus = "Missed (scheduled time passed while offline)"
                    ),
                    armAtEpochMs = null
                )
            }
        }
    }

    fun schedule(
        context: Context,
        automation: SavedAutomation,
        triggerAtOverrideMs: Long? = null
    ): Long? {
        if (!automation.scheduleEnabled) {
            cancel(context, automation.id)
            return null
        }
        val now = System.currentTimeMillis()
        val triggerAt = triggerAtOverrideMs?.takeIf { it > now + 1000L }
            ?: computeNextTriggerEpochMs(automation.scheduleHour, automation.scheduleMinute, now)
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return null
        val pi = buildPendingIntent(context, automation.id)

        val exactPermitted = canScheduleExactAlarms(context)
        if (exactPermitted) {
            try {
                val showIntent = buildShowIntent(context, automation.id)
                val clockInfo = AlarmManager.AlarmClockInfo(triggerAt, showIntent)
                alarmManager.setAlarmClock(clockInfo, pi)
                return triggerAt
            } catch (e: Exception) {
                Log.w(TAG, "setAlarmClock failed for ${automation.id}, trying setExactAndAllowWhileIdle", e)
            }
            try {
                alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
                return triggerAt
            } catch (e: SecurityException) {
                Log.w(TAG, "setExactAndAllowWhileIdle denied for ${automation.id}, falling back to inexact", e)
            }
        }

        runCatching {
            alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
        }.onFailure { e ->
            Log.e(TAG, "Failed to schedule alarm for ${automation.id}", e)
        }
        return triggerAt
    }

    fun cancel(context: Context, automationId: String) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val pi = buildPendingIntent(context, automationId)
        runCatching { alarmManager.cancel(pi) }
        runCatching { pi.cancel() }
    }

    /**
     * Re-arms all enabled schedules from disk (called on boot, time/timezone changes,
     * exact-alarm permission grant, app update, and app startup).
     */
    suspend fun rescheduleAll(context: Context): List<SavedAutomation> {
        val appContext = context.applicationContext
        val store = AutomationStore(appContext)
        val now = System.currentTimeMillis()
        return store.updateAll { all ->
            all.map { item ->
                val reconciled = reconcileScheduleOnStartup(item, now)
                if (reconciled.armAtEpochMs != null) {
                    val armed = schedule(appContext, reconciled.automation, triggerAtOverrideMs = reconciled.armAtEpochMs)
                    reconciled.automation.copy(nextRunEpochMs = armed)
                } else {
                    cancel(appContext, item.id)
                    reconciled.automation
                }
            }
        }
    }

    private fun buildPendingIntent(context: Context, automationId: String): PendingIntent {
        val intent = Intent(context, AutomationAlarmReceiver::class.java).apply {
            action = ACTION_RUN_SCHEDULED
            data = Uri.parse("novobot://automation/$automationId")
            putExtra(EXTRA_AUTOMATION_ID, automationId)
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        return PendingIntent.getBroadcast(context, automationId.hashCode(), intent, flags)
    }

    private fun buildShowIntent(context: Context, automationId: String): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            data = Uri.parse("novobot://automation-show/$automationId")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        return PendingIntent.getActivity(context, ("show:$automationId").hashCode(), intent, flags)
    }
}
