package com.novogence.novochat

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.lifecycle.viewmodel.compose.viewModel
import com.novogence.novochat.ui.chat.ChatScreen
import com.novogence.novochat.ui.settings.SettingsScreen
import com.novogence.novochat.ui.theme.NovoChatTheme
import com.novogence.novochat.viewmodel.AppViewModel

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            NovoChatTheme {
                val viewModel: AppViewModel = viewModel()
                val state by viewModel.uiState.collectAsState()

                if (state.showingSettings) {
                    SettingsScreen(viewModel = viewModel, state = state)
                } else {
                    ChatScreen(viewModel = viewModel, state = state)
                }
            }
        }
    }
}
