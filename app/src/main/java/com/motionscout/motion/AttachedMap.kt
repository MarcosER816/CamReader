package com.motionscout.motion

import kotlin.math.hypot

/**
 * D-061: which parts of the picture are fixed to the camera (a pole, a strap, handlebars, a window frame, a finger)? Every
 * spot adds up how far the background should have moved there by the camera's motion, and how far the picture moved in
 * fact, over about the last [memoryPx] of the background's way (a slow pan counts as much as a quick one) and a few
 * seconds ([fade] a frame). A spot that went less than [r2] of the way is fixed. The motion engine leaves these spots out
 * of the camera's motion: on a slow pan they differ from the background by less than its limit for outliers and bend it
 * (a pole of 6 % on a pan of 0.9 px a frame: things that stand drifted by 17 px in 7 s, 1 px without the pole).
 * The tracker takes them neither for background beside an object nor for something that moves.
 */
class AttachedMap(private val r2: Double, private val memoryPx: Double = 12.0, private val knownPx: Double = 3.0, private val fade: Double = 0.99) {
    private val gw = 80; private val gh = 60
    private val went = FloatArray(gw * gh); private val due = FloatArray(gw * gh)
    private var w = 0; private var h = 0
    /** Anything fixed at all: most of the time there is nothing, and nothing to look up. */
    private var some = false
    fun reset() { went.fill(0f); due.fill(0f); some = false }

    fun onFrame(flow: FloatArray?, hm: DoubleArray?, width: Int, height: Int) {
        w = width; h = height
        val st = MotionResult.FLOW_STEP; val fw = width / st; val fh = height / st
        if (flow == null || hm == null || flow.size != 2 * fw * fh) return
        some = false
        for (j in 0 until gh) for (i in 0 until gw) {
            val x = (i + 0.5) * width / gw; val y = (j + 0.5) * height / gh; val n = j * gw + i
            val d = hm[6] * x + hm[7] * y + hm[8]
            val ex = (hm[0] * x + hm[1] * y + hm[2]) / d - x; val ey = (hm[3] * x + hm[4] * y + hm[5]) / d - y; val e = hypot(ex, ey)
            went[n] *= fade.toFloat(); due[n] *= fade.toFloat()
            if (e >= MIN_STEP) {
                val k = 2 * ((y / st).toInt().coerceAtMost(fh - 1) * fw + (x / st).toInt().coerceAtMost(fw - 1))
                val keep = (1 - e / memoryPx).coerceAtLeast(0.0).toFloat()
                went[n] = keep * went[n] + hypot(flow[k] + ex, flow[k + 1] + ey).toFloat(); due[n] = keep * due[n] + e.toFloat()
            }
            if (due[n] >= knownPx && went[n] <= r2 * due[n]) some = true
        }
    }

    private fun cell(x: Double, n: Int, of: Int) = (x * n / of).toInt().coerceIn(0, n - 1)
    private fun fixed(n: Int) = due[n] >= knownPx && went[n] <= r2 * due[n]

    /** Does the picture at (x, y) not go along with the background? True also beside something fixed, where the flow is a mix of both. */
    fun staysAt(x: Double, y: Double): Boolean { if (!some || w == 0) return false; val n = cell(y, gh, h) * gw + cell(x, gw, w); return due[n] >= knownPx && went[n] <= MIXED * due[n] }

    /** ... there or within a spot's width of it: a corner on the edge of a pole. */
    fun staysNear(x: Double, y: Double): Boolean {
        if (!some || w == 0) return false
        val dx = w.toDouble() / gw; val dy = h.toDouble() / gh
        for (j in -1..1) for (i in -1..1) if (staysAt(x + i * dx, y + j * dy)) return true
        return false
    }

    /** Share of the box that is fixed to the camera. */
    fun share(x: Double, y: Double, bw: Double, bh: Double): Double {
        if (!some || w == 0 || bw <= 0 || bh <= 0) return 0.0
        val x0 = cell(x, gw, w); val x1 = cell(x + bw, gw, w); val y0 = cell(y, gh, h); val y1 = cell(y + bh, gh, h)
        var s = 0; for (j in y0..y1) for (i in x0..x1) if (fixed(j * gw + i)) s++
        return s.toDouble() / ((x1 - x0 + 1) * (y1 - y0 + 1))
    }

    /** Something fixed to the camera ends the box on the left, the right, above or below: it hides a part of the thing. (Not the thing itself: the camera may be following it.) */
    fun cuts(x: Double, y: Double, bw: Double, bh: Double) = some && sides(x, y, bw, bh).any { it }

    /** The box without what lies within [NEAR_PX] of the sides something fixed ends it on: there the flow is a mix of both. Null: too little is left. */
    fun clear(x: Double, y: Double, bw: Double, bh: Double): DoubleArray? {
        val c = if (some) sides(x, y, bw, bh) else return doubleArrayOf(x, y, bw, bh)
        val l = if (c[0]) NEAR_PX else 0.0; val r = if (c[1]) NEAR_PX else 0.0; val t = if (c[2]) NEAR_PX else 0.0; val b = if (c[3]) NEAR_PX else 0.0
        val nw = bw - l - r; val nh = bh - t - b
        return if (nw < maxOf(LEFT_PX, LEFT * bw) || nh < maxOf(LEFT_PX, LEFT * bh)) null else doubleArrayOf(x + l, y + t, nw, nh)
    }

    /** Left, right, above, below: is what lies [NEAR_PX] or half of it beside the box fixed for at least half its length? */
    private fun sides(x: Double, y: Double, bw: Double, bh: Double): BooleanArray {
        fun line(sx: Double, sy: Double, sw: Double, sh: Double) = sx + sw > 0 && sy + sh > 0 && sx < w && sy < h && share(sx, sy, sw, sh) >= 0.5
        fun col(at: Double) = line(at, y, EPS, bh)
        fun row(at: Double) = line(x, at, bw, EPS)
        val n = NEAR_PX; val t = n / 2
        return booleanArrayOf(col(x - t) || col(x - n), col(x + bw + t) || col(x + bw + n), row(y - t) || row(y - n), row(y + bh + t) || row(y + bh + n))
    }

    private companion object {
        /** Work px a frame: less is the flow's own noise. */
        const val MIN_STEP = 0.15
        const val MIXED = 0.65
        const val NEAR_PX = 8.0
        const val EPS = 1e-6
        /** [clear]: this much of each side has to be left, px and share. */
        const val LEFT_PX = 6.0
        const val LEFT = 0.35
    }
}
