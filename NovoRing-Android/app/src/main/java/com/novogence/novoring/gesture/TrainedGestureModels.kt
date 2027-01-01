package com.novogence.novoring.gesture

import com.novogence.novoring.actions.ActionBinding
import com.novogence.novoring.actions.ActionType
import com.novogence.novoring.ble.SignalSource
import kotlinx.serialization.Serializable

/**
 * Single 3-axis accelerometer point (in g), retaining both gravity orientation and linear motion.
 */
@Serializable
data class AccelPoint3D(
    val x: Float,
    val y: Float,
    val z: Float,
)

/**
 * A user-trained gesture built from 5 recorded repetitions and assigned a single phone action.
 */
@Serializable
data class TrainedGesture(
    val id: String,
    val name: String,
    val repetitions: List<List<AccelPoint3D>>,
    val action: ActionBinding = ActionBinding(ActionType.NONE),
    val enabled: Boolean = true,
    val createdAtMs: Long = 0L,
)

data class TrainedGestureScore(
    val gestureId: String,
    val gestureName: String,
    val confidence: Float,
)

data class TrainedGestureDetection(
    val gesture: TrainedGesture,
    val confidence: Float,
    val timestampMs: Long,
    val source: SignalSource = SignalSource.BLE_RING,
)

enum class RecordingPhase {
    IDLE,
    GET_READY,
    RECORDING_REP,
    PAUSING,
    REVIEW,
}

data class RecordingState(
    val phase: RecordingPhase = RecordingPhase.IDLE,
    val currentRep: Int = 0, // 1..5 during recording
    val totalReps: Int = TARGET_REPETITIONS,
    val phaseProgress: Float = 0f, // 0f..1f within current phase
    val countdownSec: Float = 0f,
    val completedReps: List<List<AccelPoint3D>> = emptyList(),
    val currentRepSamples: List<AccelPoint3D> = emptyList(),
    val consistencyScore: Float = 0f,
    val statusMessage: String? = null,
) {
    val isActive: Boolean
        get() = phase == RecordingPhase.GET_READY ||
            phase == RecordingPhase.RECORDING_REP ||
            phase == RecordingPhase.PAUSING

    companion object {
        const val MIN_REPETITIONS = 1
        const val MAX_REPETITIONS = 10
        const val DEFAULT_REPETITIONS = 5
        const val TARGET_REPETITIONS = DEFAULT_REPETITIONS
    }
}
