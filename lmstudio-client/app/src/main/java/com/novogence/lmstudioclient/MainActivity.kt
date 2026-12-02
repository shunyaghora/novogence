package com.novogence.lmstudioclient

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.novogence.lmstudioclient.ui.LmStudioViewModel
import com.novogence.lmstudioclient.ui.screens.DashboardScreen
import com.novogence.lmstudioclient.ui.screens.ServerConfigScreen
import com.novogence.lmstudioclient.ui.theme.LMStudioClientTheme

class MainActivity : ComponentActivity() {

    private val viewModel: LmStudioViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        setContent {
            LMStudioClientTheme {
                val uiState by viewModel.uiState.collectAsStateWithLifecycle()

                if (!uiState.isConfigLoaded) {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator()
                    }
                } else {
                    val navController = rememberNavController()
                    val startDestination = if (uiState.config.isConfigured) {
                        ROUTE_DASHBOARD
                    } else {
                        ROUTE_SETTINGS
                    }

                    NavHost(
                        navController = navController,
                        startDestination = startDestination
                    ) {
                        composable(ROUTE_DASHBOARD) {
                            DashboardScreen(
                                uiState = uiState,
                                onSelectModel = { viewModel.selectModel(it) },
                                onLoadSelectedModel = { viewModel.loadSelectedModel() },
                                onUnloadCurrentModel = { viewModel.unloadCurrentModel() },
                                onSetSelectedAsDefault = { viewModel.setSelectedAsDefault() },
                                onLoadDefaultModel = { viewModel.loadDefaultModel() },
                                onToggleUnloadPrevious = { viewModel.setUnloadPreviousOnLoad(it) },
                                onRefreshClick = { viewModel.refreshModels() },
                                onOpenSettingsClick = {
                                    viewModel.clearError()
                                    navController.navigate(ROUTE_SETTINGS)
                                },
                                onSnackbarShown = { viewModel.clearSnackbar() }
                            )
                        }

                        composable(ROUTE_SETTINGS) {
                            val canPop = navController.previousBackStackEntry != null
                            ServerConfigScreen(
                                uiState = uiState,
                                canNavigateBack = canPop,
                                onNavigateBack = { navController.popBackStack() },
                                onSaveAndConnect = { url, key ->
                                    viewModel.saveAndTestServerConfig(url, key) {
                                        if (canPop) {
                                            navController.popBackStack()
                                        } else {
                                            navController.navigate(ROUTE_DASHBOARD) {
                                                popUpTo(ROUTE_SETTINGS) { inclusive = true }
                                            }
                                        }
                                    }
                                }
                            )
                        }
                    }
                }
            }
        }
    }

    companion object {
        private const val ROUTE_DASHBOARD = "dashboard"
        private const val ROUTE_SETTINGS = "settings"
    }
}
