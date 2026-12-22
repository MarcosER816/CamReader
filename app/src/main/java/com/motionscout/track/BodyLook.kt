package com.motionscout.track

import kotlin.math.min
import kotlin.math.sqrt

/**
 * D-061: who is who: how bright a thing is in its upper and in its lower half (two histograms of [LEVELS] grey levels of
 * the middle of its box, from the 320×240 work image). Measured on 14 clips: a person is more like themselves 10–60 frames
 * later (0.95) than like somebody else in the picture (0.82) in 92 % of the cases, and clearly less (by 0.05) in 2 %.
 *
 * D-063: and which colour, when the frame has it: the same two histograms of its U and of its V plane. In 54,000 pairs of
 * the reference (somebody 10–60 frames later against somebody else then) grey picked the wrong one in 4.0 %, with colour 1.5 %.
 */
internal object BodyLook {
    const val LEVELS = 8
    /** Most colours lie close to grey (128): spread this much, so that the levels tell them apart. */
    private const val CHROMA_GAIN = 2.5f
    private const val NX = 8
    private const val NY = 10

    /** Null for a box too small to tell or mostly outside the picture. [chroma]: [com.motionscout.motion.MotionResult.chroma]. */
    fun of(img: ByteArray, w: Int, h: Int, x: Double, y: Double, bw: Double, bh: Double, chroma: ByteArray? = null, up: Up = Up.UPRIGHT): FloatArray? {
        if (up.wide(bw, bh) < 2.5 || up.tall(bw, bh) < 7 || img.size != w * h) return null
        // half of its width and nearly all of its height are in the picture
        val across = if (up.sideways) y + bh / 2 else x + bw / 2; val from = if (up.sideways) x else y; val tall = up.tall(bw, bh)
        if (across < 0 || across >= up.wide(w.toDouble(), h.toDouble()) || from < -0.1 * tall || from + tall > up.tall(w.toDouble(), h.toDouble()) + 0.1 * tall) return null
        val colour = chroma?.takeIf { it.size == 2 * w * h }; val planes = if (colour != null) 3 else 1
        val out = FloatArray(2 * LEVELS * planes)
        for (plane in 0 until planes) for (half in 0..1) {
            val at = (2 * plane + half) * LEVELS
            val b0 = if (half == 0) 0.12 else 0.48; val db = (if (half == 0) 0.36 else 0.40) / NY
            for (j in 0 until NY) for (i in 0 until NX) {
                val sa = 0.25 + 0.5 * (i + 0.5) / NX; val sb = b0 + db * (j + 0.5)
                val px = up.x(x, bw, sa, sb).toInt().coerceIn(0, w - 1); val py = up.y(y, bh, sa, sb).toInt().coerceIn(0, h - 1)
                val k = py * w + px
                val g = if (plane == 0 || colour == null) (img[k].toInt() and 0xFF).toFloat() else (((colour[(plane - 1) * w * h + k].toInt() and 0xFF) - 128) * CHROMA_GAIN + 128).coerceIn(0f, 255f)
                val v = (g / 256f * LEVELS - 0.5f).coerceIn(0f, LEVELS - 1.001f)
                val b = v.toInt(); val f = v - b
                out[at + b] += 1 - f; out[at + b + 1] += f
            }
        }
        for (i in out.indices) out[i] = out[i] / (NX * NY)
        return out
    }

    /** Likeness 0..1 (Bhattacharyya, mean of the histograms both have: of a grey and a coloured look the grey part). */
    fun like(a: FloatArray, b: FloatArray): Double { val n = min(a.size, b.size); var s = 0.0; for (i in 0 until n) s += sqrt((a[i] * b[i]).toDouble()); return min(1.0, s / (n / LEVELS)) }
}
