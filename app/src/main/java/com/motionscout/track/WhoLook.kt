package com.motionscout.track

import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * D-064: who is who, by a small network made for telling people apart in security cameras (OSNet x0.25): a list of numbers per
 * person, of length 1; the same person gives nearly the same direction. This is only the arithmetic; the network runs with the detectors.
 */
object WhoLook {
    /** How many numbers a look has. */
    const val DIM = 512

    /** [v] at length 1; null when it is not a look at all. */
    fun unit(v: FloatArray): FloatArray? {
        var s = 0.0; for (x in v) s += x * x
        if (v.size != DIM || !(s > 1e-12) || s.isInfinite()) return null
        val k = (1 / sqrt(s)).toFloat(); return FloatArray(v.size) { v[it] * k }
    }

    /**
     * Which of the people at [boxes] (x0, y0, x1, y1) to look at when there is time for [most]: first those with somebody
     * else within half a width (they get mixed up), then the others; within both, other ones each [turn].
     */
    fun pick(boxes: List<DoubleArray>, most: Int, turn: Int): List<Int> {
        if (boxes.size <= most) return boxes.indices.toList()
        fun near(a: DoubleArray, b: DoubleArray): Boolean { val m = 0.5 * min(min(a[2] - a[0], a[3] - a[1]), min(b[2] - b[0], b[3] - b[1])); return min(a[2], b[2]) - max(a[0], b[0]) > -m && min(a[3], b[3]) - max(a[1], b[1]) > -m }
        val (crowd, rest) = boxes.indices.partition { i -> boxes.indices.any { it != i && near(boxes[i], boxes[it]) } }
        fun turned(l: List<Int>, n: Int) = if (l.isEmpty() || n <= 0) emptyList() else { val k = Math.floorMod(turn * n, l.size); (l.drop(k) + l.take(k)).take(n) }
        val a = turned(crowd, min(most, crowd.size)); return a + turned(rest, most - a.size)
    }

    fun like(a: FloatArray, b: FloatArray): Double { if (a.size != b.size) return 0.0; var s = 0.0; for (i in a.indices) s += a[i] * b[i]; return s }

    /** [old] moved by the share [part] towards [new], of length 1 again. */
    fun mean(old: FloatArray?, new: FloatArray, part: Float): FloatArray {
        if (old == null || old.size != new.size) return new.copyOf()
        val o = FloatArray(new.size) { old[it] + part * (new[it] - old[it]) }
        var s = 0.0; for (v in o) s += v * v
        val k = (1 / sqrt(s.coerceAtLeast(1e-12))).toFloat(); for (i in o.indices) o[i] *= k
        return o
    }
}
