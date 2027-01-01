package com.novogence.novoring.gesture

import com.novogence.novoring.actions.ActionBinding
import com.novogence.novoring.ble.SignalSource
import kotlinx.serialization.Serializable

/**
 * Single 3-axis bias-corrected, axis-remapped accelerometer sample (in g),
 * preserving both gravity orientation (poses like "point up" / "tilt left")
 * and dynamic acceleration (motions like "twist clockwise").
 */
@Serializable
data class AccelPoint3D(
    val x: Float,
    val y: Float,
    val z: Float,
)

/**
 * A user-recorded custom gesture template with optional phone action triggers.
 */
@Serializable
data class TrainedGesture(
    val id: String,
    val name: String,
    val samples: List<AccelPoint3D>,
    val sampleRateHz: Float = 50f,
    val durationMs: Long = 0L,
    val createdAtMs: Long = 0L,
    val actions: List<ActionBinding> = emptyList(),
    val enabled: Boolean = true,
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

/**
 * Live UI state for the Gesture Training workflow in the Gestures tab.
 */
data class GestureTrainingState(
    val isRecording: Boolean = false,
    val recordingSamples: List<AccelPoint3D> = emptyList(),
    val recordingStartMs: Long = 0L,
    val pendingRecordedSamples: List<AccelPoint3D> = emptyList(),
    val pendingDurationMs: Long = 0L,
    val pendingSampleRateHz: Float = 0f,
    val liveScores: Map<String, Float> = emptyMap(),
    val topMatch: TrainedGestureScore? = null,
    val lastTriggered: TrainedGestureDetection? = null,
    val statusMessage: String? = null,
) {
    val hasPendingRecording: Boolean get() = pendingRecordedSamples.isNotEmpty()
}
