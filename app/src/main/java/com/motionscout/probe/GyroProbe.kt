package com.motionscout.probe

import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock
import com.motionscout.core.Stats
import kotlinx.coroutines.delay

/** Gyroscope facts + measured delivery rate and clock base (for camera/gyro timestamp alignment). */
class GyroProbe(private val sm: SensorManager, private val runMs: Long = 2000) {
    suspend fun run(): GyroReport {
        val s = sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE) ?: return GyroReport(present = false)
        val ts = ArrayList<Long>(2000)
        val lag = ArrayList<Double>(2000)
        val lock = Any() // dedicated lock: never synchronize on a boxed/value-based object
        val l = object : SensorEventListener {
            override fun onSensorChanged(e: SensorEvent) {
                synchronized(lock) {
                    ts += e.timestamp
                    lag += (SystemClock.elapsedRealtimeNanos() - e.timestamp) / 1e6
                }
            }
            override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) {}
        }
        sm.registerListener(l, s, SensorManager.SENSOR_DELAY_FASTEST)
        delay(runMs)
        sm.unregisterListener(l)
        val (t, d) = synchronized(lock) { ts.toList() to lag.toList() }
        val rate = if (t.size > 1) (t.size - 1) / ((t.last() - t.first()) / 1e9) else null
        return GyroReport(
            present = true, name = s.name, vendor = s.vendor, minDelayUs = s.minDelay,
            maxRangeRadS = s.maximumRange, resolutionRadS = s.resolution, fifoMaxEventCount = s.fifoMaxEventCount,
            samples = t.size, measuredRateHz = rate, medianArrivalMinusTimestampMs = Stats.median(d),
        )
    }
}
