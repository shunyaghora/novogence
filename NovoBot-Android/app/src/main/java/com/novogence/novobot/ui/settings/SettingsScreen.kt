package com.novogence.novobot.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.novogence.novobot.viewmodel.AppUiState
import com.novogence.novobot.viewmodel.AppViewModel
import com.novogence.novobot.viewmodel.SettingsTab

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    viewModel: AppViewModel,
    state: AppUiState
) {
    BackHandler { viewModel.closeSettings() }
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(state.statusToast) {
        state.statusToast?.let { snackbarHostState.showSnackbar(it) }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = { Text("NovoBot Settings") },
                navigationIcon = {
                    IconButton(onClick = { viewModel.closeSettings() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back to chat")
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            val tabs = SettingsTab.entries
            ScrollableTabRow(
                selectedTabIndex = tabs.indexOf(state.settingsSelectedTab).coerceAtLeast(0),
                edgePadding = 12.dp
            ) {
                tabs.forEach { tab ->
                    Tab(
                        selected = state.settingsSelectedTab == tab,
                        onClick = { viewModel.selectSettingsTab(tab) },
                        text = { Text(tab.label) }
                    )
                }
            }

            when (state.settingsSelectedTab) {
                SettingsTab.CONNECTIONS -> ProvidersSettingsTab(viewModel = viewModel, state = state)
                SettingsTab.PHONE_USE -> PhoneUseSettingsTab(viewModel = viewModel, state = state)
                SettingsTab.AUTOMATIONS -> AutomationsSettingsTab(viewModel = viewModel, state = state)
                SettingsTab.SKILLS -> SkillsSettingsTab(viewModel = viewModel, state = state)
                SettingsTab.MCP -> MCPSettingsTab(viewModel = viewModel, state = state)
                SettingsTab.A2A -> A2ASettingsTab(viewModel = viewModel, state = state)
                SettingsTab.TOOLS -> ToolsAndParsingSettingsTab(viewModel = viewModel, state = state)
                SettingsTab.ABOUT -> AboutSettingsTab()
            }
        }
    }
}
