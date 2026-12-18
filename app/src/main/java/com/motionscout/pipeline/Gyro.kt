package com.motionscout.pipeline

import kotlinx.serialization.Serializable

/** Angular velocity (rad/s, device axes) at [timestampNs] (SensorEvent.timestamp, elapsedRealtimeNanos base). */
@Serializable
data class GyroSample(val timestampNs: Long, val x: Float, val y: Float, val z: Float)

/** Thread-safe ring buffer of recent gyro samples, ordered by time. */
class GyroBuffer(private val capacity: Int = 16384) {
    private val ts = LongArray(capacity)
    private val xs = FloatArray(capacity); private val ys = FloatArray(capacity); private val zs = FloatArray(capacity)
    private var head = 0
    private var size = 0

    @Synchronized fun add(s: GyroSample) {
        ts[head] = s.timestampNs; xs[head] = s.x; ys[head] = s.y; zs[head] = s.z
        head = (head + 1) % capacity
        if (size < capacity) size++
    }

    @Synchronized fun count(): Int = size

    /** Samples with t0 <= t <= t1, oldest first. */
    @Synchronized fun range(t0: Long, t1: Long): List<GyroSample> {
        val out = ArrayList<GyroSample>()
        val start = (head - size + capacity) % capacity
        for (k in 0 until size) {
            val i = (start + k) % capacity
            if (ts[i] in t0..t1) out += GyroSample(ts[i], xs[i], ys[i], zs[i])
        }
        return out
    }
}

/**
 * Frame ↔ gyro alignment. Camera and gyro timestamps share a clock when the camera's
 * SENSOR_INFO_TIMESTAMP_SOURCE is REALTIME; [cameraToGyroOffsetNs] covers a known constant offset
 * otherwise (gyroTime = cameraTime + offset).
 */
class GyroAlignment(private val samples: List<GyroSample>, private val cameraToGyroOffsetNs: Long = 0L) {
    init {
        require(samples.zipWithNext().all { (a, b) -> b.timestampNs > a.timestampNs }) { "gyro samples must be strictly increasing in time" }
    }

    /** Angular velocity at camera time [tNs], linearly interpolated; null outside the sample range. */
    fun rateAt(tNs: Long): FloatArray? {
        val t = tNs + cameraToGyroOffsetNs
        if (samples.isEmpty() || t < samples.first().timestampNs || t > samples.last().timestampNs) return null
        val i = upperIndex(t)
        if (i == 0) return floatArrayOf(samples[0].x, samples[0].y, samples[0].z)
        val a = samples[i - 1]; val b = samples[i]
        val f = ((t - a.timestampNs).toDouble() / (b.timestampNs - a.timestampNs)).toFloat()
        return floatArrayOf(a.x + f * (b.x - a.x), a.y + f * (b.y - a.y), a.z + f * (b.z - a.z))
    }

    /**
     * Rotation angle vector (rad, small-angle: per-axis integral of the rate) between camera times
     * [t0Ns] and [t1Ns], trapezoid rule on the samples with interpolated end points.
     * Null if the interval is not fully covered by samples.
     */
    fun integrate(t0Ns: Long, t1Ns: Long): DoubleArray? {
        require(t1Ns >= t0Ns)
        val r0 = rateAt(t0Ns) ?: return null
        val r1 = rateAt(t1Ns) ?: return null
        val a = t0Ns + cameraToGyroOffsetNs; val b = t1Ns + cameraToGyroOffsetNs
        val pts = ArrayList<Pair<Long, FloatArray>>()
        pts += a to r0
        for (s in samples) if (s.timestampNs in (a + 1) until b) pts += s.timestampNs to floatArrayOf(s.x, s.y, s.z)
        pts += b to r1
        val out = DoubleArray(3)
        for ((p, q) in pts.zipWithNext()) {
            val dt = (q.first - p.first) / 1e9
            for (k in 0..2) out[k] += 0.5 * (p.second[k] + q.second[k]) * dt
        }
        return out
    }

    /** Index of the first sample with timestamp >= t (binary search). */
    private fun upperIndex(t: Long): Int {
        var lo = 0; var hi = samples.size - 1
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (samples[mid].timestampNs < t) lo = mid + 1 else hi = mid
        }
        return lo
    }
}
