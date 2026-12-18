package com.motionscout.motion

/** Per-stage wall-clock timing for one frame (ms). Not thread-safe: one per processing thread. */
class StageTimer {
    val ms = LinkedHashMap<String, Double>()

    inline fun <T> time(stage: String, block: () -> T): T {
        val t0 = System.nanoTime()
        try { return block() } finally { ms[stage] = (ms[stage] ?: 0.0) + (System.nanoTime() - t0) / 1e6 }
    }

    fun reset() = ms.clear()
}
