package com.novogence.novoring.gesture

import com.novogence.novoring.ble.AccelSample
import com.novogence.novoring.ble.SignalSource
import kotlinx.serialization.Serializable

/**
 * Finger and hand gestures recognized by NovoRing's accelerometer pipeline.
 */
@Serializable
enum class RingGesture(val displayName: String, val description: String) {
    SINGLE_TAP("Single Tap", "Crisp single tap impulse on finger or surface"),
    DOUBLE_TAP("Double Tap", "Two quick taps within the multi-tap window"),
    TRIPLE_TAP("Triple Tap", "Three quick taps within the multi-tap window"),
    FLICK_UP("Flick Up", "Quick upward finger/hand flick"),
    FLICK_DOWN("Flick Down", "Quick downward finger/hand flick"),
    FLICK_LEFT("Flick Left", "Quick flick to the left"),
    FLICK_RIGHT("Flick Right", "Quick flick to the right"),
    TWIST_CW("Twist Clockwise", "Roll finger/wrist clockwise"),
    TWIST_CCW("Twist Counter-Clockwise", "Roll finger/wrist counter-clockwise"),
    SHAKE("Shake", "Rapid back-and-forth shake (3+ oscillations)"),
    RING_SHUTTER("Ring Shutter Event", "Built-in 56ff camera/shutter trigger (0x07)"),
}

@Serializable
enum class SensitivityPreset(
    val displayName: String,
    val tapThresholdG: Float,
    val flickThresholdG: Float,
    val twistAngleDeg: Float,
    val shakeThresholdG: Float,
) {
    LOW("Low (Firm)", tapThresholdG = 1.6f, flickThresholdG = 1.7f, twistAngleDeg = 65f, shakeThresholdG = 2.0f),
    MEDIUM("Medium (Balanced)", tapThresholdG = 1.15f, flickThresholdG = 1.25f, twistAngleDeg = 48f, shakeThresholdG = 1.55f),
    HIGH("High (Light)", tapThresholdG = 0.75f, flickThresholdG = 0.90f, twistAngleDeg = 35f, shakeThresholdG = 1.25f),
}

@Serializable
enum class AxisSlot(val label: String) { X("X"), Y("Y"), Z("Z") }

@Serializable
data class AxisOrientationConfig(
    val horizontalAxis: AxisSlot = AxisSlot.X,
    val verticalAxis: AxisSlot = AxisSlot.Y,
    val tapAxis: AxisSlot = AxisSlot.Z,
    val invertX: Boolean = false,
    val invertY: Boolean = false,
    val invertZ: Boolean = false,
    val leftHandMirror: Boolean = false,
)

@Serializable
data class GestureConfig(
    val sensitivity: SensitivityPreset = SensitivityPreset.MEDIUM,
    val tapThresholdG: Float = SensitivityPreset.MEDIUM.tapThresholdG,
    val flickThresholdG: Float = SensitivityPreset.MEDIUM.flickThresholdG,
    val twistAngleDeg: Float = SensitivityPreset.MEDIUM.twistAngleDeg,
    val shakeThresholdG: Float = SensitivityPreset.MEDIUM.shakeThresholdG,
    val cooldownMs: Long = 380L,
    val doubleTapWindowMs: Long = 420L,
    val lowLatencySingleTap: Boolean = false,
    val enableTwistGestures: Boolean = true,
    val enableShakeGesture: Boolean = true,
    val orientation: AxisOrientationConfig = AxisOrientationConfig(),
    val biasXG: Float = 0f,
    val biasYG: Float = 0f,
    val biasZG: Float = 0f,
)

/**
 * Filtered accelerometer sample after DC bias removal, axis remapping, and gravity separation.
 */
data class ProcessedSample(
    val timestampMs: Long,
    val raw: AccelSample,
    val mappedXG: Float,
    val mappedYG: Float,
    val mappedZG: Float,
    val gravityXG: Float,
    val gravityYG: Float,
    val gravityZG: Float,
    val linearXG: Float,
    val linearYG: Float,
    val linearZG: Float,
    val linearMagnitudeG: Float,
    val jerkGPerSec: Float,
    val rollDeg: Float,
    val sampleRateHz: Float,
)

data class GestureEvent(
    val gesture: RingGesture,
    val timestampMs: Long,
    val peakG: Float,
    val confidence: Float,
    val source: SignalSource = SignalSource.BLE_RING,
)
