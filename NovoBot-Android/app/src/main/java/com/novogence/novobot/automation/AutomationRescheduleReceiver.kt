package com.novogence.novobot.automation

import android.app.AlarmManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Re-arms all enabled scheduled automations after device reboot, app update,
 * clock/timezone changes, or when the user grants exact-alarm permission.
 */
class AutomationRescheduleReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action !in SUPPORTED_ACTIONS) return

        val pendingResult = goAsync()
        val appContext = context.applicationContext
        val powerManager = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val wakeLock = runCatching {
            powerManager?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "NovoBot:AutomationReschedule")
                ?.apply {
                    setReferenceCounted(false)
                    acquire(20_000L)
                }
        }.getOrNull()

        CoroutineScope(Dispatchers.IO).launch {
            try {
                val updated = AutomationScheduler.rescheduleAll(appContext)
                val activeCount = updated.count { it.scheduleEnabled }
                Log.i(TAG, "Re-armed $activeCount scheduled automation(s) after $action")
                AutomationRunCoordinator.notifyDataUpdated()
            } catch (e: Exception) {
                Log.e(TAG, "Failed to reschedule automations on $action", e)
            } finally {
                runCatching {
                    if (wakeLock?.isHeld == true) wakeLock.release()
                }
                pendingResult.finish()
            }
        }
    }

    companion object {
        private const val TAG = "AutomationReschedule"
        private val SUPPORTED_ACTIONS = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED
        )
    }
}
