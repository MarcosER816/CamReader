package com.motionscout.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StatsTest {
    @Test fun medianOddEvenEmpty() {
        assertEquals(2.0, Stats.median(listOf(3.0, 1.0, 2.0))!!, 0.0)
        assertEquals(2.5, Stats.median(listOf(4.0, 1.0, 2.0, 3.0))!!, 0.0)
        assertNull(Stats.median(emptyList()))
    }

    @Test fun nearestRankPercentile() {
        val xs = (1..50).map { it.toDouble() }
        assertEquals(45.0, Stats.percentile(xs, 90.0)!!, 0.0)
        assertEquals(1.0, Stats.percentile(xs, 0.0)!!, 0.0)
        assertEquals(50.0, Stats.percentile(xs, 100.0)!!, 0.0)
    }
}
