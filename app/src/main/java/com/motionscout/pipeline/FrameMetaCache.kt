package com.motionscout.pipeline

/**
 * Capture results arrive on the camera thread, images on the analysis thread, in either order.
 * Results are kept here by SENSOR_TIMESTAMP so a frame can find its metadata.
 */
class FrameMetaCache(private val capacity: Int = 64) {
    private val map = object : LinkedHashMap<Long, FrameMeta>(capacity, 0.75f, false) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, FrameMeta>?) = size > capacity
    }
    @Volatile var latest: FrameMeta? = null; private set

    @Synchronized fun put(m: FrameMeta) { map[m.sensorTimestampNs] = m; latest = m }
    @Synchronized fun get(sensorTimestampNs: Long): FrameMeta? = map[sensorTimestampNs]
}
