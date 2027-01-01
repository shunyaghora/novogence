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
import com.novogence.novoring.gesture.AccelPoint3D
import com.novogence.novoring.gesture.GestureConfig
import com.novogence.novoring.gesture.GestureDetectorEngine
import com.novogence.novoring.gesture.GestureEvent
import com.novogence.novoring.gesture.GestureTrainingState
import com.novogence.novoring.gesture.ProcessedSample
import com.novogence.novoring.gesture.RingGesture
import com.novogence.novoring.gesture.SensitivityPreset
import com.novogence.novoring.gesture.SignalProcessor
import com.novogence.novoring.gesture.TrainedGesture
import com.novogence.novoring.gesture.TrainedGestureDetection
import com.novogence.novoring.gesture.TrainedGestureRecognizer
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
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt

/**
 * Central application-scoped coordinator uniting:
 * - BLE smart ring transport ([RingBleClient])
 * - Optional phone accelerometer simulator ([PhoneAccelerometerSource])
 * - Gravity removal, axis remapping & gesture recognition ([SignalProcessor], [GestureDetectorEngine])
 * - Custom gesture training & 80%+ confidence matching ([TrainedGestureRecognizer])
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
        val trainedGestures: List<TrainedGesture>,
        val trainedActionTriggersEnabled: Boolean,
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
            trainedGestures = settings.loadTrainedGestures(),
            trainedActionTriggersEnabled = settings.loadTrainedActionTriggersEnabled(),
            hapticsEnabled = settings.loadHapticsEnabled(),
            foregroundServiceEnabled = settings.loadForegroundServiceEnabled(),
            armed = settings.loadArmed(),
        )
    )
    val appSettings: StateFlow<AppSettingsState> = _appSettings.asStateFlow()

    private val _telemetry = MutableStateFlow(TelemetryState())
    val telemetry: StateFlow<TelemetryState> = _telemetry.asStateFlow()

    private val _trainingState = MutableStateFlow(GestureTrainingState())
    val trainingState: StateFlow<GestureTrainingState> = _trainingState.asStateFlow()

    val bleClient = RingBleClient(appContext, _appSettings.value.bleConfig)
    private val signalProcessor = SignalProcessor(_appSettings.value.gestureConfig)
    private val gestureEngine = GestureDetectorEngine(_appSettings.value.gestureConfig)
    private val trainedRecognizer = TrainedGestureRecognizer(
        initialGestures = _appSettings.value.trainedGestures,
        triggerCooldownMs = maxOf(_appSettings.value.gestureConfig.cooldownMs * 2L, 900L),
    )
    private val actionExecutor = PhoneActionExecutor(
        context = appContext,
        onTogglePause = { toggleArmed() },
    )
    private val phoneSource = PhoneAccelerometerSource(appContext) { sample ->
        ingestSample(sample)
    }

    private val waveformBuffer = ArrayDeque<ProcessedSample>()
    private val calibrationSamples = mutableListOf<AccelSample>()
    private val recordingBuffer = mutableListOf<AccelPoint3D>()
    private val logIdGen = AtomicLong(0L)
    private var tickJob: Job? = null
    private var eventCollectorJob: Job? = null
    private var lastWaveformEmitMs = 0L
    private var lastTrainingEmitMs = 0L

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
                if (!_trainingState.value.isRecording) {
                    val flushed = gestureEngine.tick(System.currentTimeMillis())
                    if (flushed != null) handleGestureEvent(flushed)
                }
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

        val now = sample.timestampMs
        val isRecording = _trainingState.value.isRecording

        if (isRecording) {
            val point = AccelPoint3D(processed.mappedXG, processed.mappedYG, processed.mappedZG)
            if (recordingBuffer.size < MAX_RECORDING_SAMPLES) {
                recordingBuffer.add(point)
            }
            if (now - lastTrainingEmitMs >= TRAINING_UI_THROTTLE_MS) {
                lastTrainingEmitMs = now
                _trainingState.update {
                    it.copy(recordingSamples = recordingBuffer.toList())
                }
            }
            if (now - lastWaveformEmitMs >= WAVEFORM_UI_THROTTLE_MS) {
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
            return
        }

        val trainedEval = trainedRecognizer.process(processed)
        if (trainedEval != null) {
            val shouldEmitTraining = trainedEval.triggered != null ||
                (now - lastTrainingEmitMs >= TRAINING_UI_THROTTLE_MS)
            if (shouldEmitTraining) {
                lastTrainingEmitMs = now
                _trainingState.update { current ->
                    current.copy(
                        liveScores = trainedEval.scores,
                        topMatch = trainedEval.topMatch,
                        lastTriggered = trainedEval.triggered ?: current.lastTriggered,
                    )
                }
            }
            trainedEval.triggered?.let { detection ->
                handleTrainedGestureDetection(detection)
            }
        }

        val detected = gestureEngine.process(processed)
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

    private fun handleTrainedGestureDetection(detection: TrainedGestureDetection) {
        val currentSettings = _appSettings.value
        val pct = (detection.confidence * 100f).roundToInt()
        val actions = detection.gesture.actions.filter { it.type != ActionType.NONE }

        if (actions.isEmpty()) {
            appendTrainedActionLog(
                detection = detection,
                actionLabel = "No actions",
                success = true,
                detail = "Detected at $pct% (no actions configured)",
            )
            return
        }

        if (!currentSettings.trainedActionTriggersEnabled) {
            appendTrainedActionLog(
                detection = detection,
                actionLabel = actions.joinToString(", ") { it.label() },
                success = false,
                detail = "Action Triggers off ($pct%)",
            )
            return
        }

        val hasPauseToggle = actions.any { it.type == ActionType.TOGGLE_GESTURE_PAUSE }
        if (!currentSettings.armed && !hasPauseToggle) {
            appendTrainedActionLog(
                detection = detection,
                actionLabel = actions.joinToString(", ") { it.label() },
                success = false,
                detail = "Paused on Dashboard ($pct%)",
            )
            return
        }

        scope.launch {
            actions.forEachIndexed { index, binding ->
                if (index > 0) delay(MULTI_ACTION_DELAY_MS)
                val result = actionExecutor.execute(binding, currentSettings.hapticsEnabled)
                appendTrainedActionLog(
                    detection = detection,
                    actionLabel = binding.label(),
                    success = result.success,
                    detail = "${result.message} ($pct%)",
                )
            }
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
            gestureName = gestureEvent.gesture.displayName,
            peakG = gestureEvent.peakG,
            confidence = gestureEvent.confidence,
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

    private fun appendTrainedActionLog(
        detection: TrainedGestureDetection,
        actionLabel: String,
        success: Boolean,
        detail: String,
    ) {
        val entry = ActionLogEntry(
            id = logIdGen.incrementAndGet(),
            timestampMs = detection.timestampMs,
            gesture = null,
            gestureName = detection.gesture.name,
            peakG = 0f,
            confidence = detection.confidence,
            actionLabel = actionLabel,
            success = success,
            detail = detail,
        )
        _telemetry.update { current ->
            current.copy(
                lastActionSummary = "${detection.gesture.name}: $actionLabel · $detail",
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
            trainedRecognizer.reset()
            waveformBuffer.clear()
            val ok = phoneSource.start()
            _telemetry.update { it.copy(simulatorRunning = ok) }
        } else {
            if (_trainingState.value.isRecording && !bleClient.state.value.isStreaming) {
                stopGestureRecording()
            }
            phoneSource.stop()
            trainedRecognizer.reset()
            _telemetry.update { it.copy(simulatorRunning = false, sampleRateHz = 0f) }
            _trainingState.update { it.copy(liveScores = emptyMap(), topMatch = null) }
        }
    }

    // ---- Gesture Training & Raw Data Mode ----

    fun startRawDataMode() {
        val ble = bleClient.state.value
        if (ble.connectionState == RingConnectionState.CONNECTED) {
            if (!ble.isStreaming) {
                bleClient.startAccelStream()
            }
            _trainingState.update {
                it.copy(statusMessage = "Raw Data Mode active via ${ble.connectedName ?: "BLE Ring"}")
            }
        } else if (phoneSource.isAvailable) {
            if (!_telemetry.value.simulatorRunning) {
                setSimulatorRunning(true)
            }
            _trainingState.update {
                it.copy(statusMessage = "Raw Data Mode active via Phone IMU (no BLE ring connected)")
            }
        } else {
            _trainingState.update {
                it.copy(statusMessage = "Connect a ring in the Ring tab to start Raw Data Mode")
            }
        }
    }

    fun stopRawDataMode() {
        if (_trainingState.value.isRecording) {
            stopGestureRecording()
        }
        val ble = bleClient.state.value
        if (ble.connectionState == RingConnectionState.CONNECTED && ble.isStreaming) {
            bleClient.stopAccelStream()
        }
        if (_telemetry.value.simulatorRunning) {
            setSimulatorRunning(false)
        }
        trainedRecognizer.reset()
        _trainingState.update {
            it.copy(
                liveScores = emptyMap(),
                topMatch = null,
                statusMessage = "Raw Data Mode stopped",
            )
        }
    }

    fun startGestureRecording() {
        val ble = bleClient.state.value
        val receiving = (ble.connectionState == RingConnectionState.CONNECTED && ble.isStreaming) ||
            _telemetry.value.simulatorRunning
        if (!receiving) {
            _trainingState.update {
                it.copy(statusMessage = "Start Raw Data Mode first to receive accelerometer data")
            }
            return
        }
        recordingBuffer.clear()
        val now = System.currentTimeMillis()
        lastTrainingEmitMs = 0L
        _trainingState.update {
            it.copy(
                isRecording = true,
                recordingSamples = emptyList(),
                recordingStartMs = now,
                pendingRecordedSamples = emptyList(),
                pendingDurationMs = 0L,
                pendingSampleRateHz = 0f,
                statusMessage = "Recording… perform your gesture (aim for 20–30+ samples)",
            )
        }
    }

    fun stopGestureRecording() {
        if (!_trainingState.value.isRecording) return
        val captured = recordingBuffer.toList()
        recordingBuffer.clear()
        val durationMs = (System.currentTimeMillis() - _trainingState.value.recordingStartMs).coerceAtLeast(1L)
        val estimatedHz = if (captured.size >= 2) {
            (captured.size * 1000f) / durationMs.toFloat()
        } else {
            _telemetry.value.sampleRateHz
        }
        val message = when {
            captured.size < TrainedGestureRecognizer.MIN_SAVE_SAMPLES ->
                "Only ${captured.size} samples captured. Try recording again (aim for 20–30+ samples)."
            captured.size < TrainedGestureRecognizer.RECOMMENDED_MIN_SAMPLES ->
                "Captured ${captured.size} samples (20–30+ recommended). Name and save, or record again."
            else ->
                "Captured ${captured.size} samples. Name and save your gesture."
        }
        _trainingState.update {
            it.copy(
                isRecording = false,
                recordingSamples = emptyList(),
                pendingRecordedSamples = captured,
                pendingDurationMs = durationMs,
                pendingSampleRateHz = estimatedHz,
                statusMessage = message,
            )
        }
    }

    fun discardPendingRecording() {
        _trainingState.update {
            it.copy(
                pendingRecordedSamples = emptyList(),
                pendingDurationMs = 0L,
                pendingSampleRateHz = 0f,
                statusMessage = null,
            )
        }
    }

    fun saveTrainedGesture(name: String): Boolean {
        val trimmed = name.trim()
        val pending = _trainingState.value.pendingRecordedSamples
        if (trimmed.isEmpty() || pending.size < TrainedGestureRecognizer.MIN_SAVE_SAMPLES) {
            return false
        }
        val storedSamples = TrainedGestureRecognizer.compactSamplesForStorage(pending)
        val gesture = TrainedGesture(
            id = UUID.randomUUID().toString(),
            name = trimmed,
            samples = storedSamples,
            sampleRateHz = _trainingState.value.pendingSampleRateHz.takeIf { it > 0f } ?: 50f,
            durationMs = _trainingState.value.pendingDurationMs,
            createdAtMs = System.currentTimeMillis(),
            actions = emptyList(),
            enabled = true,
        )
        val next = listOf(gesture) + _appSettings.value.trainedGestures
        persistTrainedGestures(next)
        _trainingState.update {
            it.copy(
                pendingRecordedSamples = emptyList(),
                pendingDurationMs = 0L,
                pendingSampleRateHz = 0f,
                statusMessage = "Saved \"$trimmed\" (${storedSamples.size} samples)",
            )
        }
        return true
    }

    fun renameTrainedGesture(gestureId: String, newName: String) {
        val trimmed = newName.trim()
        if (trimmed.isEmpty()) return
        val next = _appSettings.value.trainedGestures.map { gesture ->
            if (gesture.id == gestureId) gesture.copy(name = trimmed) else gesture
        }
        persistTrainedGestures(next)
    }

    fun deleteTrainedGesture(gestureId: String) {
        val next = _appSettings.value.trainedGestures.filterNot { it.id == gestureId }
        persistTrainedGestures(next)
        _trainingState.update { current ->
            current.copy(
                liveScores = current.liveScores - gestureId,
                topMatch = current.topMatch?.takeUnless { it.gestureId == gestureId },
                lastTriggered = current.lastTriggered?.takeUnless { it.gesture.id == gestureId },
            )
        }
    }

    fun setTrainedGestureEnabled(gestureId: String, enabled: Boolean) {
        val next = _appSettings.value.trainedGestures.map { gesture ->
            if (gesture.id == gestureId) gesture.copy(enabled = enabled) else gesture
        }
        persistTrainedGestures(next)
    }

    fun addActionToTrainedGesture(gestureId: String, binding: ActionBinding) {
        if (binding.type == ActionType.NONE) return
        val next = _appSettings.value.trainedGestures.map { gesture ->
            if (gesture.id == gestureId) {
                gesture.copy(actions = gesture.actions + binding)
            } else {
                gesture
            }
        }
        persistTrainedGestures(next)
    }

    fun removeActionFromTrainedGesture(gestureId: String, actionIndex: Int) {
        val next = _appSettings.value.trainedGestures.map { gesture ->
            if (gesture.id == gestureId && actionIndex in gesture.actions.indices) {
                val updated = gesture.actions.toMutableList().apply { removeAt(actionIndex) }
                gesture.copy(actions = updated)
            } else {
                gesture
            }
        }
        persistTrainedGestures(next)
    }

    fun setTrainedActionTriggersEnabled(enabled: Boolean) {
        settings.saveTrainedActionTriggersEnabled(enabled)
        _appSettings.update { it.copy(trainedActionTriggersEnabled = enabled) }
    }

    private fun persistTrainedGestures(gestures: List<TrainedGesture>) {
        settings.saveTrainedGestures(gestures)
        _appSettings.update { it.copy(trainedGestures = gestures) }
        trainedRecognizer.setGestures(gestures)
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
        trainedRecognizer.setCooldownMs(maxOf(config.cooldownMs * 2L, 900L))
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
        private const val MAX_RECORDING_SAMPLES = 300
        private const val MAX_ACTION_LOG = 50
        private const val WAVEFORM_UI_THROTTLE_MS = 33L
        private const val TRAINING_UI_THROTTLE_MS = 50L
        private const val MULTI_ACTION_DELAY_MS = 160L
        private const val CALIBRATION_TARGET_SAMPLES = 40
    }
}
