package com.motionscout.camera

import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.HandlerThread
import com.motionscout.pipeline.GyroBuffer
import com.motionscout.pipeline.GyroSample

/**
 * Accelerometer (m/s², gravity included: TYPE_ACCELEROMETER) at 100 Hz into a [GyroBuffer] (same layout), for the walk
 * detector (D-043). Below 200 Hz, so it needs no permission; the timestamps share the camera's clock like the gyro's.
 */
class LiveAccel(private val sm: SensorManager, val buffer: GyroBuffer = GyroBuffer(4096)) {
    private var thread: HandlerThread? = null
    private val listener = object : SensorEventListener {
        override fun onSensorChanged(e: SensorEvent) = buffer.add(GyroSample(e.timestamp, e.values[0], e.values[1], e.values[2]))
        override fun onAccuracyChanged(s: Sensor, a: Int) {}
    }

    fun start(): Boolean {
        val s = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return false
        if (thread != null) return true
        val t = HandlerThread("accel").apply { start() }
        thread = t
        return sm.registerListener(listener, s, PERIOD_US, Handler(t.looper))
    }

    fun stop() {
        sm.unregisterListener(listener)
        thread?.quitSafely(); thread = null
    }

    companion object { const val PERIOD_US = 10_000 }
}
