package com.motionscout.capture

/**
 * D-060: how sharp the object is in a still, to pick the best of a short burst (the phone shakes, the object moves, AF
 * settles). The mean squared brightness step between pixels two apart, over the inner part of the crop (its rim is
 * background), relative to the mean brightness squared: a blurred edge is a small step over many pixels, a sharp one a
 * large step over few. Only stills of the same object at the same size are compared, so no absolute scale is needed.
 */
object Sharpness {
    /** [luma]: [w] × [h] brightness, row by row. */
    fun of(luma: IntArray, w: Int, h: Int, rim: Double = 0.15): Double {
        val x0 = maxOf(1, (w * rim).toInt()); val x1 = minOf(w - 2, w - 1 - (w * rim).toInt())
        val y0 = maxOf(1, (h * rim).toInt()); val y1 = minOf(h - 2, h - 1 - (h * rim).toInt())
        if (x1 <= x0 || y1 <= y0) return 0.0
        var e = 0.0; var m = 0.0; var n = 0
        for (y in y0..y1) for (x in x0..x1) {
            val i = y * w + x
            val gx = (luma[i + 1] - luma[i - 1]).toDouble(); val gy = (luma[i + w] - luma[i - w]).toDouble()
            e += gx * gx + gy * gy; m += luma[i]; n++
        }
        m /= n
        return e / n / maxOf(m * m, 1.0)
    }

    /** The one to keep of [scores] (in the order taken): the sharpest, but an earlier one unless a later one is clearly (10 %) better. */
    fun best(scores: List<Double>): Int {
        var b = 0
        for (i in scores.indices) if (scores[i] > scores[b] * 1.1) b = i
        return b
    }
}
