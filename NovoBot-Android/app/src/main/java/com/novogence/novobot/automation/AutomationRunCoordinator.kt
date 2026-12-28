package com.novogence.novobot.automation

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import java.util.concurrent.atomic.AtomicInteger

/**
 * Coordinates scheduled automation execution between AlarmReceiver,
 * AutomationExecutionService, MainActivity, and AppViewModel.
 */
object AutomationRunCoordinator {
    private val activeForegroundActivities = AtomicInteger(0)

    private val _foregroundTriggers = MutableSharedFlow<String>(
        replay = 0,
        extraBufferCapacity = 16,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val foregroundTriggers: SharedFlow<String> = _foregroundTriggers.asSharedFlow()

    private val _dataRefreshEvents = MutableSharedFlow<Unit>(
        replay = 0,
        extraBufferCapacity = 8,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val dataRefreshEvents: SharedFlow<Unit> = _dataRefreshEvents.asSharedFlow()

    val isActivityInForeground: Boolean
        get() = activeForegroundActivities.get() > 0

    fun onActivityStarted() {
        activeForegroundActivities.incrementAndGet()
    }

    fun onActivityStopped() {
        activeForegroundActivities.updateAndGet { current ->
            if (current > 0) current - 1 else 0
        }
    }

    /**
     * Dispatches a scheduled automation ID to the active foreground ViewModel if one is listening.
     * Returns true if at least one active UI collector received the trigger.
     */
    fun dispatchToForeground(automationId: String): Boolean {
        if (!isActivityInForeground) return false
        if (_foregroundTriggers.subscriptionCount.value <= 0) return false
        return _foregroundTriggers.tryEmit(automationId)
    }

    fun notifyDataUpdated() {
        _dataRefreshEvents.tryEmit(Unit)
    }
}
