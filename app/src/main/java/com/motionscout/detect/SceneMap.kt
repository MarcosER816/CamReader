package com.motionscout.detect

/**
 * One output of the scene model (D-044): per cell of a [gw]×[gh] grid over the model input, the probabilities of
 * sky, water, ground, object, other ([CHANNELS], channel-major as the model writes them), and the [view] it saw.
 * [regionOf] gives an object's region by the majority of the scene around it and under it: rule mirrored in
 * models/validate_models.py.
 */
class SceneMap(
    val probs: FloatArray,
    val gw: Int, val gh: Int,
    val view: DetectView,
    val timestampNs: Long,
) {
    init { require(probs.size == CHANNELS.size * gw * gh) { "scene map ${probs.size} != ${CHANNELS.size}x${gw}x$gh" } }

    private val cell = view.size.toDouble() / gw

    /**
     * Sums of the five channels over the cells voting for [box] (frame px x0, y0, x1, y1). [below] false: the box grown
     * by half its larger side on each side (the scene around it); true: the same width, from the box's middle down to
     * its larger side below its bottom (what it stands on or flies over). Both at least [MIN_CELLS] cells wide and tall.
     */
    fun votes(box: DoubleArray, below: Boolean = false): DoubleArray {
        val m = view.boxToModel(box)
        val cx = (m[0] + m[2]) / 2; val cy = (m[1] + m[3]) / 2
        val side = maxOf(m[2] - m[0], m[3] - m[1])
        val minSpan = MIN_CELLS * cell
        val halfW = maxOf((m[2] - m[0]) / 2 + side * GROW, minSpan / 2)
        val lb = view.letterbox
        val top = lb.padY.toDouble(); val bottom = (lb.padY + lb.newH).toDouble()
        val x0 = maxOf(cx - halfW, lb.padX.toDouble()); val x1 = minOf(cx + halfW, (lb.padX + lb.newW).toDouble())
        val y0: Double; val y1: Double
        if (below) {
            val end = minOf(maxOf(m[3] + side * BELOW, cy + minSpan), bottom)
            y1 = end; y0 = if (end - cy < minSpan) maxOf(top, end - minSpan) else cy
        } else {
            val halfH = maxOf((m[3] - m[1]) / 2 + side * GROW, minSpan / 2)
            y0 = maxOf(cy - halfH, top); y1 = minOf(cy + halfH, bottom)
        }
        val s = DoubleArray(CHANNELS.size)
        val plane = gw * gh
        for (j in 0 until gh) {
            val yc = (j + 0.5) * cell
            if (yc < y0 || yc > y1) continue
            for (i in 0 until gw) {
                val xc = (i + 0.5) * cell
                if (xc < x0 || xc > x1) continue
                for (c in CHANNELS.indices) s[c] += probs[c * plane + j * gw + i]
            }
        }
        return s
    }

    /**
     * Region of an object with frame box [box]: in each window the object's own pixels (channel "object") don't vote;
     * sky, water or ground wins if it holds at least [MIN_SHARE] of the rest (walls, trees, buildings are "other").
     * The region is the one both windows agree on, else UNSURE (no re-weighting): around alone calls cars at the
     * horizon sky, under alone calls a helicopter over the sea water (D-044).
     */
    fun regionOf(box: DoubleArray): Region {
        val around = regionFromVotes(votes(box, below = false))
        return if (around == regionFromVotes(votes(box, below = true))) around else Region.UNSURE
    }

    companion object {
        val CHANNELS = listOf("sky", "water", "ground", "object", "other")
        const val GROW = 0.5
        const val BELOW = 1.0
        const val MIN_CELLS = 3
        const val MIN_SHARE = 0.4

        fun regionFromVotes(s: DoubleArray): Region {
            val background = s[0] + s[1] + s[2] + s[4]
            if (background < 1e-6) return Region.UNSURE
            val best = (0..2).maxBy { s[it] }
            if (s[best] < MIN_SHARE * background) return Region.UNSURE
            return when (best) { 0 -> Region.SKY; 1 -> Region.WATER; else -> Region.GROUND }
        }
    }
}
