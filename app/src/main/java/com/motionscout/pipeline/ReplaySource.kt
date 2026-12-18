package com.motionscout.pipeline

import com.motionscout.bundle.BundleReader

/**
 * Feeds a recorded bundle through the same [FrameBus] as the live camera. Gyro samples are
 * delivered to [gyroSink] in time order, each before the first frame whose mid-exposure is later,
 * so a subscriber sees the same "gyro up to now" as it would live.
 *
 * [realtime] = true sleeps between frames to reproduce the recorded timing (for on-device replay);
 * tests use false.
 */
class ReplaySource(
    private val reader: BundleReader,
    private val bus: FrameBus,
    private val gyroSink: (GyroSample) -> Unit = {},
    private val realtime: Boolean = false,
    private val sleeper: (Long) -> Unit = { ns -> Thread.sleep(ns / 1_000_000, (ns % 1_000_000).toInt()) },
) {
    /** Replays everything; returns the number of frames published. */
    fun run(): Int {
        val gyro = reader.gyro()
        var gi = 0
        var prevTs: Long? = null
        var n = 0
        for (f in reader.frames()) {
            while (gi < gyro.size && gyro[gi].timestampNs <= f.midExposureNs) gyroSink(gyro[gi++])
            if (realtime && prevTs != null) {
                val dt = f.timestampNs - prevTs
                if (dt > 0) sleeper(dt)
            }
            prevTs = f.timestampNs
            bus.publish(f)
            n++
        }
        while (gi < gyro.size) gyroSink(gyro[gi++])
        return n
    }
}
