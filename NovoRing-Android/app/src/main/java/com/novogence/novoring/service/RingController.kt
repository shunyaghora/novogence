package com.novogence.novoring.service

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.novogence.novoring.actions.ActionBinding
import com.novogence.novoring.actions.ActionLogEntry
import com.novogence.novoring.actions.ActionType
import com.novogence.novoring.actions.DefaultMappings
import com.novogence.novoring.actions.PhoneActionExecutor
import com.novogence.novoring.ble.AccelSample
import com.novogence.novoring.ble.PhoneAccelerometerSource
import com.novogence.novoring.ble.RingBleClient
import com.novogence.novoring.ble.RingBleConfig
import com.novogence.novoring.ble.RingConnectionState
import com.novogence.novoring.ble.RingFamily
import com.novogence.novoring.ble.RingSignalEvent
import com.novogence.novoring.ble.SignalSource
import com.novogence.novoring.data.SettingsRepository
import com.novogence.novoring.gesture.GestureConfig
import com.novogence.novoring.gesture.GestureDetectorEngine
import com.novogence.novoring.gesture.GestureEvent
import com.novogence.novoring.gesture.ProcessedSample
import com.novogence.novoring.gesture.RingGesture
import com.novogence.novoring.gesture.SensitivityPreset
import com.novogence.novoring.gesture.SignalProcessor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong

/**
 * Central application-scoped coordinator uniting:
 * - BLE smart ring transport ([RingBleClient])
 * - Optional phone accelerometer simulator ([PhoneAccelerometerSource])
 * - Gravity removal, axis remapping & gesture recognition ([SignalProcessor], [GestureDetectorEngine])
 * - Phone action execution ([PhoneActionExecutor])
 * - Live UI telemetry & calibration state
 */
class RingController(private val appContext: Context) {

    private val settings = SettingsRepository(appContext)
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())

    data class AppSettingsState(
        val bleConfig: RingBleConfig,
        val gestureConfig: GestureConfig,
        val mappings: Map<RingGesture, ActionBinding>,
        val hapticsEnabled: Boolean,
        val foregroundServiceEnabled: Boolean,
        val armed: Boolean,
    )

    data class TelemetryState(
        val waveform: List<ProcessedSample> = emptyList(),
        val latestSample: ProcessedSample? = null,
        val sampleRateHz: Float = 0f,
        val recentPeakG: Float = 0f,
        val lastGesture: GestureEvent? = null,
        val lastActionSummary: String? = null,
        val actionLog: List<ActionLogEntry> = emptyList(),
        val simulatorRunning: Boolean = false,
        val simulatorAvailable: Boolean = true,
        val isCalibrating: Boolean = false,
        val calibrationSampleCount: Int = 0,
        val calibrationMessage: String? = null,
    )

    private val _appSettings = MutableStateFlow(
        AppSettingsState(
            bleConfig = settings.loadBleConfig(),
            gestureConfig = settings.loadGestureConfig(),
            mappings = settings.loadMappings(),
            hapticsEnabled = settings.loadHapticsEnabled(),
            foregroundServiceEnabled = settings.loadForegroundServiceEnabled(),
            armed = settings.loadArmed(),
        )
    )
    val appSettings: StateFlow<AppSettingsState> = _appSettings.asStateFlow()

    private val _telemetry = MutableStateFlow(TelemetryState())
    val telemetry: StateFlow<TelemetryState> = _telemetry.asStateFlow()

    val bleClient = RingBleClient(appContext, _appSettings.value.bleConfig)
    private val signalProcessor = SignalProcessor(_appSettings.value.gestureConfig)
    private val gestureEngine = GestureDetectorEngine(_appSettings.value.gestureConfig)
    private val actionExecutor = PhoneActionExecutor(
        context = appContext,
        onTogglePause = { toggleArmed() },
    )
    private val phoneSource = PhoneAccelerometerSource(appContext) { sample ->
        ingestSample(sample)
    }

    private val waveformBuffer = ArrayDeque<ProcessedSample>()
    private val calibrationSamples = mutableListOf<AccelSample>()
    private val logIdGen = AtomicLong(0L)
    private var tickJob: Job? = null
    private var eventCollectorJob: Job? = null
    private var lastWaveformEmitMs = 0L

    init {
        _telemetry.update { it.copy(simulatorAvailable = phoneSource.isAvailable) }
        eventCollectorJob = scope.launch {
            bleClient.events.collect { event ->
                when (event) {
                    is RingSignalEvent.Accel -> ingestSample(event.sample)
                    is RingSignalEvent.ShutterTrigger -> handleGestureEvent(
                        GestureEvent(
                            gesture = RingGesture.RING_SHUTTER,
                            timestampMs = event.timestampMs,
                            peakG = 1f,
                            confidence = 1f,
                            source = SignalSource.BLE_RING,
                        )
                    )
                    is RingSignalEvent.RawIgnored -> Unit
                }
            }
        }
        // Flush pending single/double taps cleanly even when the hand stops moving.
        tickJob = scope.launch {
            while (isActive) {
                delay(40L)
                val flushed = gestureEngine.tick(System.currentTimeMillis())
                if (flushed != null) handleGestureEvent(flushed)
            }
        }
        // Keep last connected device persisted cleanly when BLE transitions to CONNECTED.
        scope.launch {
            bleClient.state.collect { state ->
                if (state.connectionState == RingConnectionState.CONNECTED && state.connectedAddress != null) {
                    val cur = _appSettings.value.bleConfig
                    if (cur.lastDeviceAddress != state.connectedAddress ||
                        cur.lastDeviceName != state.connectedName ||
                        cur.lastDeviceFamily != state.activeFamily
                    ) {
                        updateBleConfig(
                            cur.copy(
                                lastDeviceAddress = state.connectedAddress,
                                lastDeviceName = state.connectedName,
                                lastDeviceFamily = state.activeFamily,
                            )
                        )
                    }
                    if (_appSettings.value.foregroundServiceEnabled) {
                        startForegroundService()
                    }
                }
            }
        }
    }

    private fun ingestSample(sample: AccelSample) {
        if (_telemetry.value.isCalibrating) {
            calibrationSamples.add(sample)
            val count = calibrationSamples.size
            _telemetry.update { it.copy(calibrationSampleCount = count) }
            if (count >= CALIBRATION_TARGET_SAMPLES) {
                finishCalibration()
            }
        }

        val processed = signalProcessor.process(sample)
        waveformBuffer.addLast(processed)
        while (waveformBuffer.size > MAX_WAVEFORM_POINTS) {
            waveformBuffer.removeFirst()
        }

        val peakWindow = maxOf(
            _telemetry.value.recentPeakG * 0.96f,
            processed.linearMagnitudeG,
        )

        val detected = gestureEngine.process(processed)
        val now = sample.timestampMs
        if (now - lastWaveformEmitMs >= WAVEFORM_UI_THROTTLE_MS || detected != null) {
            lastWaveformEmitMs = now
            _telemetry.update {
                it.copy(
                    waveform = waveformBuffer.toList(),
                    latestSample = processed,
                    sampleRateHz = processed.sampleRateHz,
                    recentPeakG = peakWindow,
                )
            }
        }

        if (detected != null) {
            handleGestureEvent(detected)
        }
    }

    private fun handleGestureEvent(event: GestureEvent) {
        val currentSettings = _appSettings.value
        val binding = currentSettings.mappings[event.gesture] ?: ActionBinding(ActionType.NONE)
        _telemetry.update { it.copy(lastGesture = event) }

        // Always allow TOGGLE_GESTURE_PAUSE even while paused, otherwise respect armed state.
        val isPauseToggle = binding.type == ActionType.TOGGLE_GESTURE_PAUSE
        if (!currentSettings.armed && !isPauseToggle) {
            appendActionLog(event, binding.label(), false, "Paused (ignored)")
            return
        }
        if (binding.type == ActionType.NONE) {
            appendActionLog(event, "Unassigned", true, "No action mapped")
            return
        }

        scope.launch {
            val result = actionExecutor.execute(binding, currentSettings.hapticsEnabled)
            appendActionLog(event, binding.label(), result.success, result.message)
        }
    }

    private fun appendActionLog(
        gestureEvent: GestureEvent,
        actionLabel: String,
        success: Boolean,
        detail: String,
    ) {
        val entry = ActionLogEntry(
            id = logIdGen.incrementAndGet(),
            timestampMs = gestureEvent.timestampMs,
            gesture = gestureEvent.gesture,
            peakG = gestureEvent.peakG,
            actionLabel = actionLabel,
            success = success,
            detail = detail,
        )
        _telemetry.update { current ->
            current.copy(
                lastActionSummary = "$actionLabel · $detail",
                actionLog = (listOf(entry) + current.actionLog).take(MAX_ACTION_LOG),
            )
        }
    }

    // ---- Public UI actions ----

    fun startScan() = bleClient.startScanning()
    fun stopScan() = bleClient.stopScanning()
    fun connect(address: String, familyOverride: RingFamily? = null, displayName: String? = null) =
        bleClient.connect(address, familyOverride, displayName)
    fun reconnectLast() = bleClient.reconnectLast()
    fun startStream() = bleClient.startAccelStream()
    fun stopStream() = bleClient.stopAccelStream()
    fun toggleJringCameraMode(enable: Boolean) = bleClient.toggleJringCameraMode(enable)
    fun clearPacketLog() = bleClient.clearPacketLog()
    fun clearActionLog() {
        _telemetry.update { it.copy(actionLog = emptyList(), lastActionSummary = null) }
    }

    fun disconnect() {
        bleClient.disconnect()
        if (!_telemetry.value.simulatorRunning) {
            stopForegroundService()
        }
    }

    fun setSimulatorRunning(enable: Boolean) {
        if (enable) {
            signalProcessor.reset()
            gestureEngine.reset()
            waveformBuffer.clear()
            val ok = phoneSource.start()
            _telemetry.update { it.copy(simulatorRunning = ok) }
        } else {
            phoneSource.stop()
            _telemetry.update { it.copy(simulatorRunning = false, sampleRateHz = 0f) }
        }
    }

    fun triggerManualGesture(gesture: RingGesture) {
        handleGestureEvent(
            GestureEvent(
                gesture = gesture,
                timestampMs = System.currentTimeMillis(),
                peakG = if (gesture == RingGesture.TWIST_CW || gesture == RingGesture.TWIST_CCW) {
                    _appSettings.value.gestureConfig.twistAngleDeg
                } else {
                    _appSettings.value.gestureConfig.tapThresholdG * 1.25f
                },
                confidence = 1f,
                source = SignalSource.MANUAL_TEST,
            )
        )
    }

    fun testAction(binding: ActionBinding) {
        scope.launch {
            val result = actionExecutor.execute(binding, _appSettings.value.hapticsEnabled)
            _telemetry.update { it.copy(lastActionSummary = "${binding.label()} · ${result.message}") }
        }
    }

    fun startRestCalibration() {
        calibrationSamples.clear()
        _telemetry.update {
            it.copy(
                isCalibrating = true,
                calibrationSampleCount = 0,
                calibrationMessage = "Hold your hand still while sampling...",
            )
        }
    }

    fun cancelCalibration() {
        calibrationSamples.clear()
        _telemetry.update {
            it.copy(isCalibrating = false, calibrationSampleCount = 0, calibrationMessage = null)
        }
    }

    private fun finishCalibration() {
        val (bx, by, bz) = SignalProcessor.estimateRestBias(calibrationSamples)
        calibrationSamples.clear()
        val updated = _appSettings.value.gestureConfig.copy(
            biasXG = bx,
            biasYG = by,
            biasZG = bz,
        )
        updateGestureConfig(updated)
        signalProcessor.reset()
        _telemetry.update {
            it.copy(
                isCalibrating = false,
                calibrationSampleCount = 0,
                calibrationMessage = "Bias calibrated (%.2f, %.2f, %.2f g)".format(bx, by, bz),
            )
        }
    }

    fun resetCalibrationBias() {
        updateGestureConfig(
            _appSettings.value.gestureConfig.copy(biasXG = 0f, biasYG = 0f, biasZG = 0f)
        )
        signalProcessor.reset()
        _telemetry.update { it.copy(calibrationMessage = "Bias reset to zero") }
    }

    fun setArmed(armed: Boolean) {
        settings.saveArmed(armed)
        _appSettings.update { it.copy(armed = armed) }
        if (_appSettings.value.foregroundServiceEnabled &&
            bleClient.state.value.connectionState == RingConnectionState.CONNECTED
        ) {
            startForegroundService()
        }
    }

    fun toggleArmed(): Boolean {
        val next = !_appSettings.value.armed
        setArmed(next)
        return next
    }

    fun updateBleConfig(config: RingBleConfig) {
        settings.saveBleConfig(config)
        _appSettings.update { it.copy(bleConfig = config) }
        bleClient.updateConfig(config)
    }

    fun updateGestureConfig(config: GestureConfig) {
        settings.saveGestureConfig(config)
        _appSettings.update { it.copy(gestureConfig = config) }
        signalProcessor.updateConfig(config)
        gestureEngine.updateConfig(config)
    }

    fun applySensitivityPreset(preset: SensitivityPreset) {
        val cur = _appSettings.value.gestureConfig
        updateGestureConfig(
            cur.copy(
                sensitivity = preset,
                tapThresholdG = preset.tapThresholdG,
                flickThresholdG = preset.flickThresholdG,
                twistAngleDeg = preset.twistAngleDeg,
                shakeThresholdG = preset.shakeThresholdG,
            )
        )
    }

    fun updateMapping(gesture: RingGesture, binding: ActionBinding) {
        val next = _appSettings.value.mappings.toMutableMap().apply {
            put(gesture, binding)
        }
        settings.saveMappings(next)
        _appSettings.update { it.copy(mappings = next) }
    }

    fun resetMappings() {
        val defaults = DefaultMappings.defaults()
        settings.saveMappings(defaults)
        _appSettings.update { it.copy(mappings = defaults) }
    }

    fun setHapticsEnabled(enabled: Boolean) {
        settings.saveHapticsEnabled(enabled)
        _appSettings.update { it.copy(hapticsEnabled = enabled) }
    }

    fun setForegroundServiceEnabled(enabled: Boolean) {
        settings.saveForegroundServiceEnabled(enabled)
        _appSettings.update { it.copy(foregroundServiceEnabled = enabled) }
        if (!enabled) stopForegroundService()
        else if (bleClient.state.value.connectionState == RingConnectionState.CONNECTED) startForegroundService()
    }

    fun startForegroundService() {
        try {
            val intent = Intent(appContext, RingForegroundService::class.java)
            ContextCompat.startForegroundService(appContext, intent)
        } catch (_: Exception) {
        }
    }

    fun stopForegroundService() {
        try {
            appContext.stopService(Intent(appContext, RingForegroundService::class.java))
        } catch (_: Exception) {
        }
    }

    companion object {
        private const val MAX_WAVEFORM_POINTS = 100
        private const val MAX_ACTION_LOG = 50
        private const val WAVEFORM_UI_THROTTLE_MS = 33L
        private const val CALIBRATION_TARGET_SAMPLES = 40
    }
}
