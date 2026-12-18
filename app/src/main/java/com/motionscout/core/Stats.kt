package com.motionscout.core

import kotlin.math.ceil

object Stats {
    fun median(xs: List<Double>): Double? = percentile(xs, 50.0)

    /** Nearest-rank percentile (p in 0..100). Null for an empty list. */
    fun percentile(xs: List<Double>, p: Double): Double? {
        if (xs.isEmpty()) return null
        require(p in 0.0..100.0)
        val s = xs.sorted()
        if (p == 50.0) {
            val n = s.size
            return if (n % 2 == 1) s[n / 2] else (s[n / 2 - 1] + s[n / 2]) / 2.0
        }
        val rank = ceil(p / 100.0 * s.size).toInt().coerceIn(1, s.size)
        return s[rank - 1]
    }
}
