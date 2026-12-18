package com.novogence.novobot

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.lifecycle.viewmodel.compose.viewModel
import com.novogence.novobot.ui.chat.ChatScreen
import com.novogence.novobot.ui.settings.SettingsScreen
import com.novogence.novobot.ui.theme.NovoBotTheme
import com.novogence.novobot.viewmodel.AppViewModel
import kotlinx.coroutines.flow.MutableStateFlow

class MainActivity : ComponentActivity() {
    private val assistTriggerCounter = MutableStateFlow(0)
    private val scheduledAutomationId = MutableStateFlow<Pair<Long, String>?>(null)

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

                if (state.showingSettings) {
                    SettingsScreen(viewModel = viewModel, state = state)
                } else {
                    ChatScreen(
                        viewModel = viewModel,
                        state = state,
                        assistLaunchTrigger = assistTrigger,
                        scheduledAutomationTrigger = scheduledTrigger
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        checkLaunchIntent(intent)
    }

    private fun checkLaunchIntent(intent: Intent?) {
        val action = intent?.action
        val startVoice = intent?.getBooleanExtra(EXTRA_START_HANDS_FREE, false) == true ||
            action == Intent.ACTION_ASSIST ||
            action == Intent.ACTION_VOICE_COMMAND
        if (startVoice) {
            assistTriggerCounter.value += 1
        }
        val autoId = intent?.getStringExtra(EXTRA_RUN_AUTOMATION_ID)
        if (!autoId.isNullOrBlank()) {
            scheduledAutomationId.value = System.currentTimeMillis() to autoId
        }
    }

    companion object {
        const val EXTRA_START_HANDS_FREE = "com.novogence.novobot.EXTRA_START_HANDS_FREE"
        const val EXTRA_RUN_AUTOMATION_ID = "com.novogence.novobot.EXTRA_RUN_AUTOMATION_ID"
    }
}
