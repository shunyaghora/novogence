package com.novogence.novoring.ble

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Optional local phone-accelerometer source (~50 Hz) so users can test gesture detection,
 * live waveform plots, and phone control actions end-to-end without high-rate ring firmware.
 */
class PhoneAccelerometerSource(
    context: Context,
    private val onSample: (AccelSample) -> Unit,
) : SensorEventListener {

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val accelerometer: Sensor? = sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

    val isAvailable: Boolean get() = accelerometer != null

    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running.asStateFlow()

    fun start(): Boolean {
        val sensor = accelerometer ?: return false
        if (_running.value) return true
        val ok = sensorManager?.registerListener(this, sensor, SensorManager.SENSOR_DELAY_GAME) == true
        _running.value = ok
        return ok
    }

    fun stop() {
        if (!_running.value) return
        sensorManager?.unregisterListener(this)
        _running.value = false
    }

    override fun onSensorChanged(event: SensorEvent?) {
        if (event?.sensor?.type != Sensor.TYPE_ACCELEROMETER) return
        val sample = AccelSample(
            timestampMs = System.currentTimeMillis(),
            xG = event.values[0] / GRAVITY_MS2,
            yG = event.values[1] / GRAVITY_MS2,
            zG = event.values[2] / GRAVITY_MS2,
            source = SignalSource.PHONE_SIMULATOR,
        )
        onSample(sample)
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
        // Not needed for gesture detection.
    }

    companion object {
        private const val GRAVITY_MS2 = 9.80665f
    }
}
