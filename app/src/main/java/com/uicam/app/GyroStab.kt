package com.uicam.app

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/**
 * Hybrid Gyro-EIS: membaca TYPE_GAME_ROTATION_VECTOR (bebas drift magnetik; cadangan TYPE_GYROSCOPE)
 * pada SENSOR_DELAY_FASTEST. Sudut kasar (yaw/pitch/roll) diikuti pegas teredam kritis (low-pass);
 * selisih sudut mentah - sudut terhaluskan = guncangan tangan, dikompensasi di viewfinder
 * lewat graphicsLayer (nx, ny dalam fraksi lebar/tinggi, roll dalam derajat).
 */
class GyroStab(ctx: Context) : SensorEventListener {
    private val sm = ctx.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val sensor: Sensor? =
        sm.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR) ?: sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
    private val useRotVec = sensor?.type == Sensor.TYPE_GAME_ROTATION_VECTOR

    var nx by mutableFloatStateOf(0f)
    var ny by mutableFloatStateOf(0f)
    var roll by mutableFloatStateOf(0f)
    var invert = false

    val available get() = sensor != null

    private val rm = FloatArray(9)
    private val rm2 = FloatArray(9)
    private val ori = FloatArray(3)
    private val raw = FloatArray(3)       // yaw, pitch, roll (rad)
    private val smooth = FloatArray(3)
    private val vel = FloatArray(3)
    private var last = 0L
    private var lastOut = 0L
    private var primed = false
    private var fx = 0f
    private var fy = 0f
    private var fr = 0f

    // frekuensi alami pegas peredam (rad/s): ~1.6 Hz -> gerakan sengaja lolos, getaran tangan diredam
    private val omega = 10f

    private fun wrap(a: Float) = atan2(sin(a), cos(a))

    fun start() {
        last = 0L; lastOut = 0L; primed = false
        raw.fill(0f); smooth.fill(0f); vel.fill(0f); fx = 0f; fy = 0f; fr = 0f
        sensor?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_FASTEST) }
    }

    fun stop() {
        sm.unregisterListener(this)
        nx = 0f; ny = 0f; roll = 0f
    }

    override fun onSensorChanged(e: SensorEvent) {
        val dt = if (last == 0L) 0.005f else ((e.timestamp - last) / 1_000_000_000f).coerceIn(0.0005f, 0.05f)
        last = e.timestamp

        if (useRotVec) {
            SensorManager.getRotationMatrixFromVector(rm, e.values)
            SensorManager.remapCoordinateSystem(rm, SensorManager.AXIS_X, SensorManager.AXIS_Z, rm2)
            SensorManager.getOrientation(rm2, ori)
            raw[0] = ori[0]; raw[1] = ori[1]; raw[2] = ori[2]
        } else {
            // gyroscope: integrasi kecepatan sudut (yaw=z, pitch=x, roll=y)
            raw[0] = wrap(raw[0] + e.values[2] * dt)
            raw[1] = wrap(raw[1] + e.values[0] * dt)
            raw[2] = wrap(raw[2] + e.values[1] * dt)
        }
        if (!primed) { for (i in 0..2) smooth[i] = raw[i]; primed = true }

        // pegas teredam kritis: smooth mengejar raw dengan lembut
        for (i in 0..2) {
            val err = wrap(raw[i] - smooth[i])
            val acc = omega * omega * err - 2f * omega * vel[i]
            vel[i] += acc * dt
            smooth[i] = wrap(smooth[i] + vel[i] * dt)
        }
        val shakeYaw = wrap(raw[0] - smooth[0])
        val shakePitch = wrap(raw[1] - smooth[1])
        val shakeRoll = wrap(raw[2] - smooth[2])

        val sg = if (invert) -1f else 1f
        // low-pass tambahan pada keluaran agar tidak bergetar
        fx += (shakeYaw * 0.71f * sg - fx) * 0.55f
        fy += (shakePitch * 0.33f * sg - fy) * 0.55f
        fr += (Math.toDegrees(shakeRoll.toDouble()).toFloat() * sg - fr) * 0.55f

        // tulis state paling sering ~125 Hz agar ringan di 60-120 fps
        if (e.timestamp - lastOut >= 8_000_000L) {
            lastOut = e.timestamp
            nx = fx.coerceIn(-0.055f, 0.055f)     // batas = (1.12 - 1) / 2 dikurangi margin
            ny = fy.coerceIn(-0.055f, 0.055f)
            roll = fr.coerceIn(-4f, 4f)
        }
    }

    override fun onAccuracyChanged(s: Sensor?, a: Int) {}
}
