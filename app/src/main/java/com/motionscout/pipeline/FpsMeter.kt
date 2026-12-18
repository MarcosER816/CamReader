package com.motionscout.pipeline

/** Events per second over a sliding time window. Not thread-safe: one writer thread. */
class FpsMeter(private val windowNs: Long = 1_000_000_000L) {
    private val times = ArrayDeque<Long>()

    fun tick(nowNs: Long) {
        times.addLast(nowNs)
        while (times.isNotEmpty() && nowNs - times.first() > windowNs) times.removeFirst()
    }

    /** (n-1) intervals over the span of the window; 0 with fewer than two events. */
    fun fps(): Double {
        if (times.size < 2) return 0.0
        val span = times.last() - times.first()
        return if (span <= 0) 0.0 else (times.size - 1) * 1e9 / span
    }
}
