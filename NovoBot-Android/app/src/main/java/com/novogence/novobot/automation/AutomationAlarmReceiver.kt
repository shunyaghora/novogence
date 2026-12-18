package com.novogence.novobot.automation

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.novogence.novobot.MainActivity
import com.novogence.novobot.data.storage.AutomationStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Fires when a scheduled automation alarm triggers.
 * Launches NovoBot to execute the saved automation and re-arms daily repeating schedules.
 */
class AutomationAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val automationId = intent.getStringExtra(AutomationScheduler.EXTRA_AUTOMATION_ID) ?: return
        val pendingResult = goAsync()
        val appContext = context.applicationContext

        CoroutineScope(Dispatchers.IO).launch {
            try {
                val store = AutomationStore(appContext)
                val all = store.loadAll()
                val target = all.firstOrNull { it.id == automationId } ?: return@launch

                val updated = all.map { item ->
                    if (item.id != automationId) {
                        item
                    } else if (item.scheduleRepeatDaily) {
                        val next = AutomationScheduler.schedule(appContext, item)
                        item.copy(nextRunEpochMs = next)
                    } else {
                        item.copy(scheduleEnabled = false, nextRunEpochMs = null)
                    }
                }
                store.saveAll(updated)

                val launchIntent = Intent(appContext, MainActivity::class.java).apply {
                    addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP or
                            Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                    )
                    putExtra(MainActivity.EXTRA_RUN_AUTOMATION_ID, target.id)
                }
                runCatching { appContext.startActivity(launchIntent) }
            } finally {
                pendingResult.finish()
            }
        }
    }
}
