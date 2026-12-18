package com.motionscout.camera

import android.content.Context
import android.os.PowerManager
import java.util.concurrent.Executors

/** PowerManager thermal status (+ headroom forecast) for the HUD. */
class ThermalMonitor(context: Context) {
    private val pm = context.getSystemService(PowerManager::class.java)
    private val exec = Executors.newSingleThreadExecutor()
    @Volatile var status: Int = pm.currentThermalStatus; private set
    val seen = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val listener = PowerManager.OnThermalStatusChangedListener { status = it; seen += name(it) }

    fun start() { seen += name(status); pm.addThermalStatusListener(exec, listener) }
    fun stop() = pm.removeThermalStatusListener(listener)

    @Volatile private var headroomAtMs = 0L
    @Volatile private var lastHeadroom = Float.NaN

    /**
     * Forecast of thermal headroom in 10 s (1.0 = throttling threshold); NaN if unsupported.
     * The platform rate-limits this call (NaN when polled too often), so it is refreshed at most every 2 s.
     */
    fun headroom(): Float {
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - headroomAtMs >= 2_000) {
            headroomAtMs = now
            val h = pm.getThermalHeadroom(10)
            if (!h.isNaN() || lastHeadroom.isNaN()) lastHeadroom = h
        }
        return lastHeadroom
    }

    fun statusName() = name(status)

    companion object {
        fun name(s: Int) = when (s) {
            PowerManager.THERMAL_STATUS_NONE -> "NONE"
            PowerManager.THERMAL_STATUS_LIGHT -> "LIGHT"
            PowerManager.THERMAL_STATUS_MODERATE -> "MODERATE"
            PowerManager.THERMAL_STATUS_SEVERE -> "SEVERE"
            PowerManager.THERMAL_STATUS_CRITICAL -> "CRITICAL"
            PowerManager.THERMAL_STATUS_EMERGENCY -> "EMERGENCY"
            PowerManager.THERMAL_STATUS_SHUTDOWN -> "SHUTDOWN"
            else -> "UNKNOWN($s)"
        }
    }
}
