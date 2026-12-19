package com.motionscout.motion

/** Per-stage wall-clock timing for one frame (ms). Not thread-safe: one per processing thread. */
class StageTimer {
    val ms = LinkedHashMap<String, Double>()
    var depth = 0
    /** Time this thread spent in named stages: outermost [time] calls plus [wait]s (D-043: the rest is reported as "other"). */
    var namedMs = 0.0

    inline fun <T> time(stage: String, block: () -> T): T {
        val t0 = System.nanoTime()
        depth++
        try { return block() } finally {
            depth--
            val d = (System.nanoTime() - t0) / 1e6
            ms[stage] = (ms[stage] ?: 0.0) + d
            if (depth == 0) namedMs += d
        }
    }

    /** A time this thread spent waiting for another one, measured by the caller. */
    fun wait(stage: String, waitedMs: Double) { ms[stage] = waitedMs; namedMs += waitedMs }

    fun reset() { ms.clear(); depth = 0; namedMs = 0.0 }
}
