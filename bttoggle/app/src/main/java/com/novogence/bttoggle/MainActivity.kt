package com.novogence.bttoggle

import android.Manifest
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.novogence.bttoggle.ui.BluetoothViewModel
import com.novogence.bttoggle.ui.BtToggleEvent
import com.novogence.bttoggle.ui.screens.DeviceSelectionScreen
import com.novogence.bttoggle.ui.screens.MainToggleScreen
import com.novogence.bttoggle.ui.theme.BTToggleTheme

class MainActivity : ComponentActivity() {

    private val viewModel: BluetoothViewModel by viewModels()

    private val requestBluetoothPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        viewModel.onPermissionResult(granted)
    }

    private val enableBluetoothLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        viewModel.onBluetoothEnableResult(result.resultCode == Activity.RESULT_OK)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        setContent {
            BTToggleTheme {
                val navController = rememberNavController()
                val uiState by viewModel.uiState.collectAsStateWithLifecycle()

                LaunchedEffect(Unit) {
                    viewModel.events.collect { event ->
                        when (event) {
                            BtToggleEvent.RequestBluetoothPermission -> {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                    requestBluetoothPermissionLauncher.launch(
                                        Manifest.permission.BLUETOOTH_CONNECT
                                    )
                                } else {
                                    viewModel.onPermissionResult(true)
                                }
                            }

                            BtToggleEvent.RequestEnableBluetooth -> {
                                enableBluetoothLauncher.launch(
                                    Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)
                                )
                            }
                        }
                    }
                }

                NavHost(
                    navController = navController,
                    startDestination = ROUTE_MAIN
                ) {
                    composable(ROUTE_MAIN) {
                        MainToggleScreen(
                            uiState = uiState,
                            onToggleClick = { viewModel.onToggleClicked() },
                            onSelectDeviceClick = {
                                viewModel.onOpenDeviceSelection()
                                navController.navigate(ROUTE_DEVICES)
                            },
                            onCloseClick = { finish() },
                            onOpenBluetoothSettings = { openSystemBluetoothSettings() }
                        )
                    }

                    composable(ROUTE_DEVICES) {
                        DeviceSelectionScreen(
                            uiState = uiState,
                            onNavigateBack = { navController.popBackStack() },
                            onDeviceSelected = { device ->
                                viewModel.selectDevice(device)
                                navController.popBackStack()
                            },
                            onRefreshClick = { viewModel.refreshPairedDevices() },
                            onRequestPermissionClick = { viewModel.requestBluetoothPermission() },
                            onEnableBluetoothClick = { viewModel.requestEnableBluetooth() },
                            onOpenBluetoothSettings = { openSystemBluetoothSettings() }
                        )
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        viewModel.onResume()
    }

    private fun openSystemBluetoothSettings() {
        startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
    }

    companion object {
        private const val ROUTE_MAIN = "main"
        private const val ROUTE_DEVICES = "devices"
    }
}
