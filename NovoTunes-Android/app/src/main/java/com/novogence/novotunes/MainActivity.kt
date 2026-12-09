package com.novogence.novotunes

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import com.novogence.novotunes.ui.library.LibraryScreen
import com.novogence.novotunes.ui.player.NowPlayingSheet
import com.novogence.novotunes.ui.player.QueueBottomSheet
import com.novogence.novotunes.ui.player.SleepTimerDialog
import com.novogence.novotunes.ui.settings.SettingsScreen
import com.novogence.novotunes.ui.settings.SourceEditorDialog
import com.novogence.novotunes.ui.theme.NovoTunesTheme
import com.novogence.novotunes.viewmodel.LibraryViewModel

class MainActivity : ComponentActivity() {
    override fun onStop() {
        super.onStop()
        (application as? NovoTunesApplication)?.audioEngine?.savePlaybackStateBlocking()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        setContent {
            NovoTunesTheme {
                val viewModel: LibraryViewModel = viewModel()
                val state by viewModel.uiState.collectAsState()
                val playerState by viewModel.playerState.collectAsState()

                var pickedTreeUriForDialog by remember { mutableStateOf<String?>(null) }
                var pickedSshKeyForDialog by remember { mutableStateOf<String?>(null) }
                var pickingForDialog by remember { mutableStateOf(false) }

                // Request notification permission on Android 13+ so media controls notification appears
                val notificationPermLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.RequestPermission()
                ) { _ -> }

                LaunchedEffect(Unit) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        val granted = ContextCompat.checkSelfPermission(
                            this@MainActivity,
                            Manifest.permission.POST_NOTIFICATIONS
                        ) == PackageManager.PERMISSION_GRANTED
                        if (!granted) {
                            notificationPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
                    }
                }

                // Native Android Storage Access Framework folder tree picker
                val folderPickerLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.OpenDocumentTree()
                ) { uri ->
                    if (uri != null) {
                        if (pickingForDialog) {
                            try {
                                contentResolver.takePersistableUriPermission(
                                    uri,
                                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                                )
                            } catch (_: SecurityException) {
                            }
                            pickedTreeUriForDialog = uri.toString()
                        } else {
                            viewModel.addLocalFolderFromTreeUri(uri)
                        }
                    }
                    pickingForDialog = false
                }

                // SSH Private Key file picker
                val sshKeyPickerLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.OpenDocument()
                ) { uri ->
                    if (uri != null) {
                        val text = try {
                            contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                        } catch (_: Exception) {
                            null
                        }
                        if (!text.isNullOrBlank()) {
                            pickedSshKeyForDialog = text
                        }
                    }
                }

                fun launchFolderPicker(forDialog: Boolean) {
                    pickingForDialog = forDialog
                    try {
                        folderPickerLauncher.launch(null)
                    } catch (_: ActivityNotFoundException) {
                        pickingForDialog = false
                        Toast.makeText(
                            this@MainActivity,
                            "No folder picker found on this device. Enter the path manually in Settings.",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }

                fun launchSshKeyPicker() {
                    try {
                        sshKeyPickerLauncher.launch(arrayOf("*/*"))
                    } catch (_: ActivityNotFoundException) {
                        Toast.makeText(
                            this@MainActivity,
                            "No file picker found on this device. Paste the key directly instead.",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }

                BackHandler(enabled = state.showingSettings) {
                    viewModel.setShowingSettings(false)
                }

                if (state.showingSettings) {
                    SettingsScreen(
                        viewModel = viewModel,
                        state = state,
                        playerState = playerState,
                        onPickLocalFolder = { launchFolderPicker(forDialog = false) },
                        onBack = { viewModel.setShowingSettings(false) }
                    )
                } else {
                    LibraryScreen(
                        viewModel = viewModel,
                        state = state,
                        playerState = playerState,
                        onPickLocalFolder = { launchFolderPicker(forDialog = false) }
                    )
                }

                if (state.showingNowPlaying) {
                    NowPlayingSheet(
                        playerState = playerState,
                        player = viewModel.player,
                        onOpenQueue = { viewModel.setShowingQueueSheet(true) },
                        onOpenSleepTimer = { viewModel.setShowingSleepTimerDialog(true) },
                        onDismiss = { viewModel.setShowingNowPlaying(false) }
                    )
                }

                if (state.showingQueueSheet) {
                    QueueBottomSheet(
                        playerState = playerState,
                        player = viewModel.player,
                        onDismiss = { viewModel.setShowingQueueSheet(false) }
                    )
                }

                if (state.showingSleepTimerDialog) {
                    SleepTimerDialog(
                        remainingSeconds = playerState.sleepTimerRemainingSeconds,
                        onStartTimer = { minutes -> viewModel.player.startSleepTimer(minutes) },
                        onExtendTimer = { extra -> viewModel.player.extendSleepTimer(extra) },
                        onCancelTimer = { viewModel.player.cancelSleepTimer() },
                        onDismiss = { viewModel.setShowingSleepTimerDialog(false) }
                    )
                }

                if (state.showingAddSourceDialog) {
                    SourceEditorDialog(
                        existingSource = state.editingSource,
                        initialType = state.addSourceInitialType,
                        pickedLocalTreeUri = pickedTreeUriForDialog,
                        pickedSshKeyContent = pickedSshKeyForDialog,
                        onRequestPickLocalFolder = { launchFolderPicker(forDialog = true) },
                        onRequestPickSshKey = { launchSshKeyPicker() },
                        onClearPickedValues = {
                            pickedTreeUriForDialog = null
                            pickedSshKeyForDialog = null
                        },
                        onSave = { source, password, sshKey ->
                            if (state.editingSource == null) {
                                viewModel.addSource(source, password, sshKey)
                            } else {
                                viewModel.updateSource(source, password, sshKey)
                            }
                            viewModel.dismissSourceDialog()
                        },
                        onDismiss = { viewModel.dismissSourceDialog() }
                    )
                }
            }
        }
    }
}
