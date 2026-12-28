package com.novogence.novobot.automation

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import androidx.core.content.ContextCompat
import com.novogence.novobot.MainActivity
import com.novogence.novobot.data.models.SavedAutomation
import com.novogence.novobot.data.storage.AutomationStore
import com.novogence.novobot.phoneuse.service.NovoBotAccessibilityService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Fires when a scheduled automation alarm triggers.
 * Re-arms daily repeating schedules (or disables one-time schedules), then dispatches
 * execution to the foreground UI if active, or starts AutomationExecutionService in the
 * background (avoiding Android 10+ Background Activity Launch blocks).
 */
class AutomationAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val automationId = intent.getStringExtra(AutomationScheduler.EXTRA_AUTOMATION_ID) ?: return
        val pendingResult = goAsync()
        val appContext = context.applicationContext

        val powerManager = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val wakeLock = runCatching {
            powerManager?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "NovoBot:AutomationAlarm")
                ?.apply {
                    setReferenceCounted(false)
                    acquire(30_000L)
                }
        }.getOrNull()

        CoroutineScope(Dispatchers.IO).launch {
            try {
                val firedAt = System.currentTimeMillis()
                val store = AutomationStore(appContext)
                var target: SavedAutomation? = null

                store.updateAll { all ->
                    all.map { item ->
                        if (item.id != automationId) {
                            item
                        } else {
                            target = item
                            if (item.scheduleRepeatDaily) {
                                val nextTrigger = AutomationScheduler.computeNextTriggerAfterFireEpochMs(
                                    hour = item.scheduleHour,
                                    minute = item.scheduleMinute,
                                    firedAtEpochMs = firedAt,
                                    scheduledForEpochMs = item.nextRunEpochMs
                                )
                                val armed = AutomationScheduler.schedule(
                                    context = appContext,
                                    automation = item,
                                    triggerAtOverrideMs = nextTrigger
                                )
                                item.copy(nextRunEpochMs = armed)
                            } else {
                                item.copy(scheduleEnabled = false, nextRunEpochMs = null)
                            }
                        }
                    }
                }

                val resolved = target ?: return@launch
                AutomationRunCoordinator.notifyDataUpdated()

                // 1. If NovoBot is already visible in the foreground, run directly inside AppViewModel.
                if (AutomationRunCoordinator.dispatchToForeground(resolved.id)) {
                    Log.i(TAG, "Dispatched scheduled automation ${resolved.id} directly to foreground UI")
                    return@launch
                }

                // 2. Otherwise start the foreground execution service so the task executes reliably
                //    even while NovoBot is backgrounded, killed, or the screen is off.
                val serviceStarted = runCatching {
                    ContextCompat.startForegroundService(
                        appContext,
                        AutomationExecutionService.createIntent(appContext, resolved.id)
                    )
                }.onFailure { e ->
                    Log.w(TAG, "startForegroundService failed for ${resolved.id}; attempting fallbacks", e)
                }.isSuccess

                if (serviceStarted) {
                    return@launch
                }

                // 3. Fallbacks if Android restricted background FGS starts:
                val launchIntent = Intent(appContext, MainActivity::class.java).apply {
                    data = Uri.parse("novobot://run/${resolved.id}")
                    addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP or
                            Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                    )
                    putExtra(MainActivity.EXTRA_RUN_AUTOMATION_ID, resolved.id)
                }

                val accessibilityService = NovoBotAccessibilityService.instance
                if (accessibilityService != null && accessibilityService.isConnectionLive()) {
                    val launched = runCatching { accessibilityService.startActivity(launchIntent) }.isSuccess
                    if (launched) return@launch
                }

                if (Settings.canDrawOverlays(appContext)) {
                    val launched = runCatching { appContext.startActivity(launchIntent) }.isSuccess
                    if (launched) return@launch
                }

                // 4. Final fallback: post an actionable high-priority notification so the task is never lost silently.
                store.updateAll { all ->
                    all.map { item ->
                        if (item.id == resolved.id) {
                            item.copy(
                                lastRunEpochMs = firedAt,
                                lastRunStatus = "Waiting for tap (grant Alarms & battery exemption to auto-run)"
                            )
                        } else item
                    }
                }
                AutomationRunCoordinator.notifyDataUpdated()
                AutomationNotificationHelper.showTapToRunNotification(
                    context = appContext,
                    automationId = resolved.id,
                    automationName = resolved.name,
                    reason = "Tap to run now. Grant Alarms & reminders and disable battery optimization for automatic execution."
                )
            } finally {
                runCatching {
                    if (wakeLock?.isHeld == true) wakeLock.release()
                }
                pendingResult.finish()
            }
        }
    }

    companion object {
        private const val TAG = "AutomationAlarmReceiver"
    }
}
