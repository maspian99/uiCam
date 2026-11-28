package com.uicam.app

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue

/**
 * Stabilizer software (HP tanpa OIS/EIS): membaca gyroscope lalu menggeser
 * preview berlawanan arah guncangan. Beta v0.1: efek hanya pada preview.
 */
class GyroStab(ctx: Context) : SensorEventListener {
    private val sm = ctx.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val gyro: Sensor? = sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
    private var last = 0L

    var offX by mutableFloatStateOf(0f)
    var offY by mutableFloatStateOf(0f)

    val available get() = gyro != null

    fun start() {
        last = 0L
        gyro?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
    }

    fun stop() {
        sm.unregisterListener(this)
        offX = 0f; offY = 0f
    }

    override fun onSensorChanged(e: SensorEvent) {
        if (last != 0L) {
            val dt = (e.timestamp - last) / 1_000_000_000f
            val k = 900f                 // piksel per radian
            offX = ((offX * 0.90f) + e.values[1] * dt * k).coerceIn(-28f, 28f)
            offY = ((offY * 0.90f) + e.values[0] * dt * k).coerceIn(-28f, 28f)
        }
        last = e.timestamp
    }

    override fun onAccuracyChanged(s: Sensor?, a: Int) {}
}
