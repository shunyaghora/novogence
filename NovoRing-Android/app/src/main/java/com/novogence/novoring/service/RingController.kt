package com.novogence.novoring.service

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.novogence.novoring.actions.ActionBinding
import com.novogence.novoring.actions.ActionType
import com.novogence.novoring.actions.PhoneActionExecutor
import com.novogence.novoring.ble.AccelSample
import com.novogence.novoring.ble.PhoneAccelerometerSource
import com.novogence.novoring.ble.RingBleClient
import com.novogence.novoring.ble.RingConnectionState
import com.novogence.novoring.data.SettingsRepository
import com.novogence.novoring.gesture.AccelPoint3D
import com.novogence.novoring.gesture.RecordingPhase
import com.novogence.novoring.gesture.RecordingState
import com.novogence.novoring.gesture.TrainedGesture
import com.novogence.novoring.gesture.TrainedGestureDetection
import com.novogence.novoring.gesture.TrainedGestureRecognizer
import com.novogence.novoring.gesture.TrainedGestureScore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.UUID
import kotlin.math.roundToInt

/**
 * Simple application-scoped controller uniting:
 * - BLE ring or phone accelerometer stream
 * - Guided 5-repetition gesture recording with pauses and live signal visualization
 * - Multi-template gesture recognition (80%+ confidence) and phone action execution
 */
class RingController(private val appContext: Context) {

    private val settings = SettingsRepository(appContext)
    private val scope = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob())

    data class UiState(
        val gestures: List<TrainedGesture> = emptyList(),
        val triggersEnabled: Boolean = true,
        val recordingReps: Int = SettingsRepository.DEFAULT_RECORDING_REPS,
        val matchThreshold: Float = SettingsRepository.DEFAULT_MATCH_THRESHOLD,
        val lastDeviceAddress: String? = null,
        val lastDeviceName: String? = null,
        val phoneSensorRunning: Boolean = false,
        val phoneSensorAvailable: Boolean = true,
        val liveSignal: List<AccelPoint3D> = emptyList(),
        val latestPoint: AccelPoint3D? = null,
        val sampleRateHz: Float = 0f,
        val liveScores: Map<String, Float> = emptyMap(),
        val topMatch: TrainedGestureScore? = null,
        val lastTriggered: TrainedGestureDetection? = null,
        val lastActionStatus: String? = null,
        val recording: RecordingState = RecordingState(),
    )

    private val _uiState = MutableStateFlow(
        UiState(
            gestures = settings.loadTrainedGestures(),
            triggersEnabled = settings.loadTriggersEnabled(),
            recordingReps = settings.loadRecordingReps(),
            matchThreshold = settings.loadMatchThreshold(),
            lastDeviceAddress = settings.loadLastDeviceAddress(),
            lastDeviceName = settings.loadLastDeviceName(),
        )
    )
    val uiState: StateFlow<UiState> = _uiState.asStateFlow()

    val bleClient = RingBleClient(
        context = appContext,
        lastAddress = _uiState.value.lastDeviceAddress,
        lastName = _uiState.value.lastDeviceName,
    )

    private val recognizer = TrainedGestureRecognizer(
        initialGestures = _uiState.value.gestures,
        initialTriggerThreshold = _uiState.value.matchThreshold,
    )
    private val actionExecutor = PhoneActionExecutor(appContext)
    private val phoneSource = PhoneAccelerometerSource(appContext) { sample ->
        scope.launch { ingestSample(sample) }
    }

    private val liveBuffer = ArrayDeque<AccelPoint3D>()
    private val recentTimestamps = ArrayDeque<Long>()
    private val activeRepBuffer = mutableListOf<AccelPoint3D>()
    private var recordingJob: Job? = null
    private var lastUiEmitMs = 0L
    private var lastSampleMs = 0L

    init {
        _uiState.update { it.copy(phoneSensorAvailable = phoneSource.isAvailable) }

        scope.launch {
            bleClient.samples.collect { sample ->
                ingestSample(sample)
            }
        }

        scope.launch {
            bleClient.state.collect { ble ->
                if (ble.connectionState == RingConnectionState.CONNECTED && ble.connectedAddress != null) {
                    val name = ble.connectedName ?: ble.connectedAddress
                    if (_uiState.value.lastDeviceAddress != ble.connectedAddress ||
                        _uiState.value.lastDeviceName != name
                    ) {
                        settings.saveLastDevice(ble.connectedAddress, name)
                        _uiState.update {
                            it.copy(lastDeviceAddress = ble.connectedAddress, lastDeviceName = name)
                        }
                    }
                    startForegroundService()
                }
            }
        }
    }

    val isReceivingSignal: Boolean
        get() = (bleClient.state.value.connectionState == RingConnectionState.CONNECTED &&
            bleClient.state.value.accelSamplesReceived > 0L) ||
            _uiState.value.phoneSensorRunning

    private fun ingestSample(sample: AccelSample) {
        val now = sample.timestampMs
        lastSampleMs = now
        val rateHz = updateSampleRate(now)
        val point = AccelPoint3D(sample.xG, sample.yG, sample.zG)

        liveBuffer.addLast(point)
        while (liveBuffer.size > MAX_LIVE_SIGNAL_POINTS) {
            liveBuffer.removeFirst()
        }

        val recPhase = _uiState.value.recording.phase
        if (recPhase == RecordingPhase.RECORDING_REP) {
            if (activeRepBuffer.size < MAX_REP_CAPTURE_POINTS) {
                activeRepBuffer.add(point)
            }
        }

        // Suppress action triggers while any recording/review step is active.
        val eval = if (recPhase == RecordingPhase.IDLE) {
            recognizer.process(sample, rateHz)
        } else {
            null
        }

        val shouldEmit = eval?.triggered != null || (now - lastUiEmitMs >= UI_THROTTLE_MS)
        if (shouldEmit) {
            lastUiEmitMs = now
            _uiState.update { cur ->
                cur.copy(
                    liveSignal = liveBuffer.toList(),
                    latestPoint = point,
                    sampleRateHz = rateHz,
                    liveScores = eval?.scores ?: cur.liveScores,
                    topMatch = eval?.topMatch ?: cur.topMatch,
                    lastTriggered = eval?.triggered ?: cur.lastTriggered,
                    recording = if (cur.recording.phase == RecordingPhase.RECORDING_REP) {
                        cur.recording.copy(currentRepSamples = activeRepBuffer.toList())
                    } else {
                        cur.recording
                    },
                )
            }
        }

        eval?.triggered?.let { detection ->
            handleDetection(detection)
        }
    }

    private fun handleDetection(detection: TrainedGestureDetection) {
        val cur = _uiState.value
        val pct = (detection.confidence * 100f).roundToInt()
        val binding = detection.gesture.action

        if (!cur.triggersEnabled) {
            _uiState.update {
                it.copy(lastActionStatus = "${detection.gesture.name} ($pct%) · Triggers off")
            }
            return
        }
        if (binding.type == ActionType.NONE) {
            _uiState.update {
                it.copy(lastActionStatus = "${detection.gesture.name} ($pct%) · No action assigned")
            }
            return
        }

        scope.launch {
            val result = actionExecutor.execute(binding)
            _uiState.update {
                it.copy(lastActionStatus = "${detection.gesture.name} ($pct%) → ${binding.label()} · ${result.message}")
            }
        }
    }

    private fun updateSampleRate(timestampMs: Long): Float {
        recentTimestamps.addLast(timestampMs)
        val cutoff = timestampMs - RATE_WINDOW_MS
        while (recentTimestamps.isNotEmpty() && recentTimestamps.first() < cutoff) {
            recentTimestamps.removeFirst()
        }
        if (recentTimestamps.size < 2) return 0f
        val spanMs = (recentTimestamps.last() - recentTimestamps.first()).coerceAtLeast(1L)
        return ((recentTimestamps.size - 1) * 1000f) / spanMs.toFloat()
    }

    // ---- Connection & Sensor controls ----

    fun startScan() = bleClient.startScanning()
    fun stopScan() = bleClient.stopScanning()
    fun connect(address: String, displayName: String? = null) = bleClient.connect(address, displayName)
    fun reconnectLast() = bleClient.reconnectLast()
    fun clearPacketLog() = bleClient.clearPacketLog()

    fun disconnect() {
        cancelRecording()
        bleClient.disconnect()
        stopForegroundService()
        if (!_uiState.value.phoneSensorRunning) {
            clearLiveBuffers()
        }
    }

    fun setPhoneSensorRunning(enable: Boolean) {
        if (enable) {
            clearLiveBuffers()
            val ok = phoneSource.start()
            _uiState.update { it.copy(phoneSensorRunning = ok) }
        } else {
            if (_uiState.value.recording.isActive &&
                bleClient.state.value.connectionState != RingConnectionState.CONNECTED
            ) {
                cancelRecording()
            }
            phoneSource.stop()
            _uiState.update { it.copy(phoneSensorRunning = false) }
            if (bleClient.state.value.connectionState != RingConnectionState.CONNECTED) {
                clearLiveBuffers()
            }
        }
    }

    private fun clearLiveBuffers() {
        liveBuffer.clear()
        recentTimestamps.clear()
        recognizer.reset()
        _uiState.update {
            it.copy(
                liveSignal = emptyList(),
                latestPoint = null,
                sampleRateHz = 0f,
                liveScores = emptyMap(),
                topMatch = null,
            )
        }
    }

    // ---- 5-Repetition Guided Recording Flow ----

    fun startFiveRepRecording() {
        val bleConnected = bleClient.state.value.connectionState == RingConnectionState.CONNECTED
        if (!bleConnected && !_uiState.value.phoneSensorRunning) {
            if (phoneSource.isAvailable) {
                setPhoneSensorRunning(true)
            } else {
                _uiState.update {
                    it.copy(
                        recording = RecordingState(
                            statusMessage = "Connect your ring in the Ring tab first."
                        )
                    )
                }
                return
            }
        }

        recordingJob?.cancel()
        activeRepBuffer.clear()
        val capturedReps = mutableListOf<List<AccelPoint3D>>()
        val totalReps = _uiState.value.recordingReps
            .coerceIn(RecordingState.MIN_REPETITIONS, RecordingState.MAX_REPETITIONS)

        recordingJob = scope.launch {
            // Brief get-ready countdown before Rep 1.
            val readyMsg = if (totalReps == 1) {
                "Get ready to perform your gesture…"
            } else {
                "Get ready to repeat your gesture $totalReps times with pauses…"
            }
            runTimedPhase(
                phase = RecordingPhase.GET_READY,
                repNumber = 1,
                totalReps = totalReps,
                durationMs = GET_READY_MS,
                completedReps = emptyList(),
                statusMessage = readyMsg,
            )

            for (rep in 1..totalReps) {
                activeRepBuffer.clear()
                actionExecutor.vibrate(PhoneActionExecutor.HapticCue.TICK)

                runTimedPhase(
                    phase = RecordingPhase.RECORDING_REP,
                    repNumber = rep,
                    totalReps = totalReps,
                    durationMs = REP_RECORD_MS,
                    maxExtendMs = MAX_REP_RECORD_MS,
                    minSamplesForExtend = TrainedGestureRecognizer.MIN_REP_SAMPLES,
                    completedReps = capturedReps.toList(),
                    statusMessage = "Rep $rep of $totalReps: Perform your gesture now",
                )

                val captured = activeRepBuffer.toList()
                activeRepBuffer.clear()

                val rawRep = when {
                    captured.size >= TrainedGestureRecognizer.MIN_REP_SAMPLES -> captured
                    captured.size == 1 -> listOf(captured[0], captured[0])
                    else -> emptyList()
                }

                if (rawRep.size < TrainedGestureRecognizer.MIN_REP_SAMPLES) {
                    actionExecutor.vibrate(PhoneActionExecutor.HapticCue.ERROR)
                    _uiState.update {
                        it.copy(
                            recording = RecordingState(
                                phase = RecordingPhase.IDLE,
                                statusMessage = "No sensor samples arrived during Rep $rep. Check your ring connection or enable Phone Sensor.",
                            )
                        )
                    }
                    return@launch
                }

                capturedReps.add(TrainedGestureRecognizer.trimAndCompactRepetition(rawRep))

                if (rep < totalReps) {
                    actionExecutor.vibrate(PhoneActionExecutor.HapticCue.DOUBLE)
                    runTimedPhase(
                        phase = RecordingPhase.PAUSING,
                        repNumber = rep,
                        totalReps = totalReps,
                        durationMs = PAUSE_BETWEEN_REPS_MS,
                        completedReps = capturedReps.toList(),
                        statusMessage = "Pause — return hand to rest before Rep ${rep + 1}",
                    )
                }
            }

            actionExecutor.vibrate(PhoneActionExecutor.HapticCue.DOUBLE)
            val consistency = TrainedGestureRecognizer.computeConsistency(capturedReps)
            val repLabel = if (totalReps == 1) "1 sample" else "$totalReps repetitions"
            val consistencyText = if (totalReps > 1) " (${(consistency * 100).roundToInt()}% consistency)" else ""
            _uiState.update {
                it.copy(
                    recording = RecordingState(
                        phase = RecordingPhase.REVIEW,
                        currentRep = totalReps,
                        totalReps = totalReps,
                        phaseProgress = 1f,
                        countdownSec = 0f,
                        completedReps = capturedReps.toList(),
                        currentRepSamples = emptyList(),
                        consistencyScore = consistency,
                        statusMessage = "Captured $repLabel$consistencyText. Name it and assign an action.",
                    )
                )
            }
        }
    }

    private suspend fun runTimedPhase(
        phase: RecordingPhase,
        repNumber: Int,
        totalReps: Int,
        durationMs: Long,
        completedReps: List<List<AccelPoint3D>>,
        statusMessage: String,
        maxExtendMs: Long = durationMs,
        minSamplesForExtend: Int = 0,
    ) {
        val startMs = System.currentTimeMillis()
        while (currentCoroutineContext().isActive) {
            val now = System.currentTimeMillis()
            val elapsed = now - startMs
            val effectiveTarget = if (
                phase == RecordingPhase.RECORDING_REP &&
                elapsed >= durationMs &&
                activeRepBuffer.size < minSamplesForExtend &&
                now - lastSampleMs <= LOW_RATE_ALIVE_WINDOW_MS
            ) {
                maxExtendMs
            } else {
                durationMs
            }
            val remaining = (effectiveTarget - elapsed).coerceAtLeast(0L)
            val progress = (elapsed.toFloat() / effectiveTarget.toFloat()).coerceIn(0f, 1f)
            _uiState.update { cur ->
                cur.copy(
                    recording = RecordingState(
                        phase = phase,
                        currentRep = repNumber,
                        totalReps = totalReps,
                        phaseProgress = progress,
                        countdownSec = remaining / 1000f,
                        completedReps = completedReps,
                        currentRepSamples = if (phase == RecordingPhase.RECORDING_REP) activeRepBuffer.toList() else emptyList(),
                        statusMessage = statusMessage,
                    )
                )
            }
            val doneBase = elapsed >= durationMs &&
                (phase != RecordingPhase.RECORDING_REP || activeRepBuffer.size >= minSamplesForExtend || now - lastSampleMs > LOW_RATE_ALIVE_WINDOW_MS)
            if (doneBase || elapsed >= maxExtendMs) break
            delay(PHASE_TICK_MS)
        }
    }

    fun cancelRecording() {
        recordingJob?.cancel()
        recordingJob = null
        activeRepBuffer.clear()
        _uiState.update { it.copy(recording = RecordingState()) }
    }

    fun saveRecordedGesture(name: String, action: ActionBinding): Boolean {
        val trimmed = name.trim()
        val rec = _uiState.value.recording
        val reps = rec.completedReps
        val expected = rec.totalReps.coerceAtLeast(RecordingState.MIN_REPETITIONS)
        if (trimmed.isEmpty() || reps.size < expected) {
            return false
        }
        val gesture = TrainedGesture(
            id = UUID.randomUUID().toString(),
            name = trimmed,
            repetitions = reps,
            action = action,
            enabled = true,
            createdAtMs = System.currentTimeMillis(),
        )
        val next = listOf(gesture) + _uiState.value.gestures
        persistGestures(next)
        val repWord = if (reps.size == 1) "1 sample" else "${reps.size} reps"
        _uiState.update {
            it.copy(
                recording = RecordingState(
                    statusMessage = "Saved \"$trimmed\" ($repWord → ${action.label()})"
                )
            )
        }
        return true
    }

    // ---- Saved Gesture Management ----

    fun updateGestureAction(gestureId: String, action: ActionBinding) {
        val next = _uiState.value.gestures.map { g ->
            if (g.id == gestureId) g.copy(action = action) else g
        }
        persistGestures(next)
    }

    fun setGestureEnabled(gestureId: String, enabled: Boolean) {
        val next = _uiState.value.gestures.map { g ->
            if (g.id == gestureId) g.copy(enabled = enabled) else g
        }
        persistGestures(next)
    }

    fun deleteGesture(gestureId: String) {
        val next = _uiState.value.gestures.filterNot { it.id == gestureId }
        persistGestures(next)
        _uiState.update { cur ->
            cur.copy(
                liveScores = cur.liveScores - gestureId,
                topMatch = cur.topMatch?.takeUnless { it.gestureId == gestureId },
                lastTriggered = cur.lastTriggered?.takeUnless { it.gesture.id == gestureId },
            )
        }
    }

    fun setTriggersEnabled(enabled: Boolean) {
        settings.saveTriggersEnabled(enabled)
        _uiState.update { it.copy(triggersEnabled = enabled) }
    }

    fun setRecordingReps(reps: Int) {
        val clamped = reps.coerceIn(RecordingState.MIN_REPETITIONS, RecordingState.MAX_REPETITIONS)
        settings.saveRecordingReps(clamped)
        _uiState.update { it.copy(recordingReps = clamped) }
    }

    fun setMatchThreshold(threshold: Float) {
        val clamped = threshold.coerceIn(
            TrainedGestureRecognizer.MIN_TRIGGER_THRESHOLD,
            TrainedGestureRecognizer.MAX_TRIGGER_THRESHOLD,
        )
        settings.saveMatchThreshold(clamped)
        recognizer.setTriggerThreshold(clamped)
        _uiState.update { it.copy(matchThreshold = clamped) }
    }

    fun testAction(binding: ActionBinding) {
        scope.launch {
            val result = actionExecutor.execute(binding)
            _uiState.update { it.copy(lastActionStatus = "Test: ${binding.label()} · ${result.message}") }
        }
    }

    private fun persistGestures(gestures: List<TrainedGesture>) {
        settings.saveTrainedGestures(gestures)
        _uiState.update { it.copy(gestures = gestures) }
        recognizer.setGestures(gestures)
    }

    private fun startForegroundService() {
        runCatching {
            ContextCompat.startForegroundService(
                appContext,
                Intent(appContext, RingForegroundService::class.java),
            )
        }
    }

    private fun stopForegroundService() {
        runCatching {
            appContext.stopService(Intent(appContext, RingForegroundService::class.java))
        }
    }

    companion object {
        private const val MAX_LIVE_SIGNAL_POINTS = 100
        private const val MAX_REP_CAPTURE_POINTS = 160
        private const val UI_THROTTLE_MS = 33L
        private const val RATE_WINDOW_MS = 4_000L
        private const val GET_READY_MS = 1_500L
        private const val REP_RECORD_MS = 2_000L
        private const val MAX_REP_RECORD_MS = 3_500L
        private const val LOW_RATE_ALIVE_WINDOW_MS = 3_000L
        private const val PAUSE_BETWEEN_REPS_MS = 2_000L
        private const val PHASE_TICK_MS = 50L
    }
}
