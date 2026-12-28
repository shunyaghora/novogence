package com.novogence.novobot

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.lifecycle.viewmodel.compose.viewModel
import com.novogence.novobot.automation.AutomationRunCoordinator
import com.novogence.novobot.ui.chat.ChatScreen
import com.novogence.novobot.ui.settings.SettingsScreen
import com.novogence.novobot.ui.theme.NovoBotTheme
import com.novogence.novobot.viewmodel.AppViewModel
import kotlinx.coroutines.flow.MutableStateFlow

class MainActivity : ComponentActivity() {
    private val assistTriggerCounter = MutableStateFlow(0)
    private val scheduledAutomationId = MutableStateFlow<Pair<Long, String>?>(null)
    private val openConversationId = MutableStateFlow<Pair<Long, String>?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        checkLaunchIntent(intent)

        setContent {
            NovoBotTheme {
                val viewModel: AppViewModel = viewModel()
                val state by viewModel.uiState.collectAsState()
                val assistTrigger by assistTriggerCounter.collectAsState()
                val scheduledTrigger by scheduledAutomationId.collectAsState()
                val conversationTrigger by openConversationId.collectAsState()

                // Dispatch scheduled automation triggers at the root level so they execute
                // even when Settings is currently open (ChatScreen not composed).
                LaunchedEffect(scheduledTrigger?.first) {
                    val autoId = scheduledTrigger?.second ?: return@LaunchedEffect
                    scheduledAutomationId.value = null
                    viewModel.runSavedAutomationById(autoId)
                }

                LaunchedEffect(conversationTrigger?.first) {
                    val convId = conversationTrigger?.second ?: return@LaunchedEffect
                    openConversationId.value = null
                    viewModel.openSavedConversationById(convId)
                }

                if (state.showingSettings) {
                    SettingsScreen(viewModel = viewModel, state = state)
                } else {
                    ChatScreen(
                        viewModel = viewModel,
                        state = state,
                        assistLaunchTrigger = assistTrigger
                    )
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        AutomationRunCoordinator.onActivityStarted()
    }

    override fun onStop() {
        AutomationRunCoordinator.onActivityStopped()
        super.onStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        checkLaunchIntent(intent)
    }

    private fun checkLaunchIntent(intent: Intent?) {
        if (intent == null) return
        val action = intent.action
        val startVoice = intent.getBooleanExtra(EXTRA_START_HANDS_FREE, false) ||
            action == Intent.ACTION_ASSIST ||
            action == Intent.ACTION_VOICE_COMMAND
        if (startVoice) {
            assistTriggerCounter.value += 1
            intent.removeExtra(EXTRA_START_HANDS_FREE)
        }
        val autoId = intent.getStringExtra(EXTRA_RUN_AUTOMATION_ID)
        if (!autoId.isNullOrBlank()) {
            scheduledAutomationId.value = System.nanoTime() to autoId
            intent.removeExtra(EXTRA_RUN_AUTOMATION_ID)
        }
        val convId = intent.getStringExtra(EXTRA_OPEN_CONVERSATION_ID)
        if (!convId.isNullOrBlank()) {
            openConversationId.value = System.nanoTime() to convId
            intent.removeExtra(EXTRA_OPEN_CONVERSATION_ID)
        }
    }

    companion object {
        const val EXTRA_START_HANDS_FREE = "com.novogence.novobot.EXTRA_START_HANDS_FREE"
        const val EXTRA_RUN_AUTOMATION_ID = "com.novogence.novobot.EXTRA_RUN_AUTOMATION_ID"
        const val EXTRA_OPEN_CONVERSATION_ID = "com.novogence.novobot.EXTRA_OPEN_CONVERSATION_ID"
    }
}
