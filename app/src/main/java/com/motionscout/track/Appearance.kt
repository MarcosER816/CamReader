package com.motionscout.track

import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round
import kotlin.math.sqrt

/**
 * D-055 (Mark, 2026-12-21: "it loses the object when it stops moving … make it better at following and maintaining the
 * object"): a track's look, to find it again where motion says nothing (a stopped object has no motion blob).
 *
 * A template is the gray image inside the track's box, resampled to a grid of at most [GRID] × [GRID] cells (a small
 * box keeps its own pixels). [find] slides it over a window around a predicted centre, one cell at a time and then by
 * half and quarter cells, scoring by normalised cross-correlation (NCC: 1 = the same pattern, insensitive to a change
 * of brightness or contrast). Pure Kotlin, on the motion stage's work image (GRAY8, row-major).
 */
class Template private constructor(
    /** Grid size (cells). */
    val gw: Int, val gh: Int,
    /** The box it was taken from (px) and so the size of one cell (px). */
    val boxW: Double, val boxH: Double,
    private val v: FloatArray,
    private val norm: Double,
) {
    /** Standard deviation of the template's gray values (its contrast). */
    val std: Double get() = norm / sqrt((gw * gh).toDouble())

    class Match(val cx: Double, val cy: Double, val ncc: Double)

    /**
     * The best match of this template drawn at [scale] × its box size (the camera's zoom since it was taken), with its
     * centre within [radius] px of ([cx], [cy]). Null when nothing could be compared (window off the image).
     */
    fun find(img: ByteArray, w: Int, h: Int, cx: Double, cy: Double, radius: Double, scale: Double = 1.0): Match? {
        val bw = boxW * scale; val bh = boxH * scale
        val step = max(bw / gw, bh / gh).coerceAtLeast(0.5)
        val n = max(1, kotlin.math.ceil(radius / step).toInt())
        var best: Match? = null
        for (j in -n..n) for (i in -n..n) {
            val x = cx + i * step; val y = cy + j * step
            val s = ncc(img, w, h, x, y, bw, bh) ?: continue
            if (best == null || s > best.ncc) best = Match(x, y, s)
        }
        var b = best ?: return null
        // refine: half and quarter steps around the best
        for (f in doubleArrayOf(0.5, 0.25)) {
            val d = step * f
            var nb = b
            for (j in -1..1) for (i in -1..1) {
                if (i == 0 && j == 0) continue
                val x = b.cx + i * d; val y = b.cy + j * d
                if (kotlin.math.hypot(x - cx, y - cy) > radius + step) continue
                val s = ncc(img, w, h, x, y, bw, bh) ?: continue
                if (s > nb.ncc) nb = Match(x, y, s)
            }
            b = nb
        }
        return b
    }

    /** NCC of this template against the image's box of size [bw] × [bh] centred at ([cx], [cy]); null if under 70 % of it is inside the image. */
    fun ncc(img: ByteArray, w: Int, h: Int, cx: Double, cy: Double, bw: Double, bh: Double): Double? {
        val x0 = cx - bw / 2; val y0 = cy - bh / 2
        val sx = bw / gw; val sy = bh / gh
        var n = 0; var sum = 0.0; var sum2 = 0.0; var cross = 0.0; var tSum = 0.0; var t2 = 0.0
        for (r in 0 until gh) {
            val y = y0 + (r + 0.5) * sy
            if (y < 0 || y > h - 1) continue
            for (c in 0 until gw) {
                val x = x0 + (c + 0.5) * sx
                if (x < 0 || x > w - 1) continue
                val p = sample(img, w, h, x, y)
                val t = v[r * gw + c].toDouble()
                n++; sum += p; sum2 += p * p; cross += p * t; tSum += t; t2 += t * t
            }
        }
        if (n < 0.7 * gw * gh || n < 4) return null
        // over the cells inside the image: both sides centred on their own means
        val pv = sum2 - sum * sum / n; val tv = t2 - tSum * tSum / n
        if (pv <= 1e-9 || tv <= 1e-9) return 0.0
        return (cross - sum * tSum / n) / sqrt(pv * tv)
    }

    companion object {
        /** Cells along the longer side of the box at most. */
        const val GRID = 16

        /**
         * The template of the box ([x], [y], [bw], [bh], px) in [img]; null when the box is under [minSide] px, more than
         * 10 % of it is off the image, or it has less contrast than [minStd] gray levels (nothing to recognise).
         */
        fun of(img: ByteArray, w: Int, h: Int, x: Double, y: Double, bw: Double, bh: Double, minSide: Double = 5.0, minStd: Double = 4.0): Template? {
            if (bw < minSide || bh < minSide) return null
            val cut = (min(x + bw, w - 1.0) - max(x, 0.0)).coerceAtLeast(0.0) * (min(y + bh, h - 1.0) - max(y, 0.0)).coerceAtLeast(0.0)
            if (cut < 0.9 * bw * bh) return null
            val s = min(1.0, GRID / max(bw, bh))
            val gw = max(3, round(bw * s).toInt()); val gh = max(3, round(bh * s).toInt())
            val v = FloatArray(gw * gh)
            var sum = 0.0
            for (r in 0 until gh) for (c in 0 until gw) {
                val px = (x + (c + 0.5) * bw / gw).coerceIn(0.0, w - 1.0); val py = (y + (r + 0.5) * bh / gh).coerceIn(0.0, h - 1.0)
                val p = sample(img, w, h, px, py)
                v[r * gw + c] = p.toFloat(); sum += p
            }
            val mean = sum / v.size
            var ss = 0.0
            for (i in v.indices) { v[i] = (v[i] - mean).toFloat(); ss += v[i].toDouble() * v[i] }
            val norm = sqrt(ss)
            if (norm / sqrt(v.size.toDouble()) < minStd) return null
            return Template(gw, gh, bw, bh, v, norm)
        }

        /** Bilinear gray value at ([x], [y]) (inside the image). */
        fun sample(img: ByteArray, w: Int, h: Int, x: Double, y: Double): Double {
            val x0 = floor(x).toInt().coerceIn(0, w - 1); val y0 = floor(y).toInt().coerceIn(0, h - 1)
            val x1 = min(x0 + 1, w - 1); val y1 = min(y0 + 1, h - 1)
            val fx = x - x0; val fy = y - y0
            val a = (img[y0 * w + x0].toInt() and 255) * (1 - fx) + (img[y0 * w + x1].toInt() and 255) * fx
            val b = (img[y1 * w + x0].toInt() and 255) * (1 - fx) + (img[y1 * w + x1].toInt() and 255) * fx
            return a * (1 - fy) + b * fy
        }
    }
}
