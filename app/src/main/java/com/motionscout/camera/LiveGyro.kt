package com.motionscout.camera

import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.HandlerThread
import com.motionscout.pipeline.GyroBuffer
import com.motionscout.pipeline.GyroSample

/** Gyroscope at the fastest rate (≈470 Hz on the POCO F7 Ultra, Phase 0) into a [GyroBuffer]. */
class LiveGyro(private val sm: SensorManager, val buffer: GyroBuffer = GyroBuffer()) {
    private var thread: HandlerThread? = null
    private val listener = object : SensorEventListener {
        override fun onSensorChanged(e: SensorEvent) = buffer.add(GyroSample(e.timestamp, e.values[0], e.values[1], e.values[2]))
        override fun onAccuracyChanged(s: Sensor, a: Int) {}
    }

    fun start(): Boolean {
        val s = sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE) ?: return false
        if (thread != null) return true
        val t = HandlerThread("gyro").apply { start() }
        thread = t
        return sm.registerListener(listener, s, SensorManager.SENSOR_DELAY_FASTEST, Handler(t.looper))
    }

    fun stop() {
        sm.unregisterListener(listener)
        thread?.quitSafely(); thread = null
    }
}
