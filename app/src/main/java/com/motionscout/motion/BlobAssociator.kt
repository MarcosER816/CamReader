package com.motionscout.motion

import kotlin.math.max
import kotlin.math.min

/**
 * Light frame-to-frame matching of blobs (not a tracker): predicts each previous blob's box into this frame
 * (camera homography + its own residual flow) and greedily pairs by IoU. Gives stable ids, age and the
 * area-change rate, the first approaching/receding cue: exp(slope) − 1 of a least-squares line through ln(area) over
 * the last [window] frames (robust to the frame-to-frame jitter of a mask; needs 3 frames).
 */
class BlobAssociator(private val window: Int = 6) {
    private var prev: List<Blob> = emptyList()
    private val areas = HashMap<Int, ArrayDeque<Int>>()
    private var nextId = 1

    fun reset() { prev = emptyList(); areas.clear() }

    private fun rate(history: ArrayDeque<Int>): Double? {
        val n = history.size
        if (n < 3) return null
        val xm = (n - 1) / 2.0
        val ys = history.map { kotlin.math.ln(it.toDouble()) }
        val ym = ys.average()
        var num = 0.0; var den = 0.0
        for (i in 0 until n) { num += (i - xm) * (ys[i] - ym); den += (i - xm) * (i - xm) }
        return kotlin.math.exp(num / den) - 1.0
    }

    fun associate(raw: List<RawBlob>, h: DoubleArray): List<Blob> {
        val predicted = prev.map { b ->
            val (px, py) = apply(h, b.cx, b.cy)
            val ox = px + b.flowDx - b.cx; val oy = py + b.flowDy - b.cy
            b to doubleArrayOf(b.x + ox, b.y + oy, b.w.toDouble(), b.h.toDouble())
        }
        val pairs = ArrayList<Triple<Int, Int, Double>>()
        for ((i, r) in raw.withIndex()) for ((j, p) in predicted.withIndex()) {
            val iou = iou(r.x.toDouble(), r.y.toDouble(), r.w.toDouble(), r.h.toDouble(), p.second)
            if (iou > 0.1) pairs += Triple(i, j, iou)
        }
        pairs.sortByDescending { it.third }
        val usedR = HashSet<Int>(); val usedP = HashSet<Int>()
        val match = HashMap<Int, Blob>()
        for ((i, j, _) in pairs) if (i !in usedR && j !in usedP) { usedR += i; usedP += j; match[i] = predicted[j].first }
        val out = raw.mapIndexed { i, r ->
            val p = match[i]
            val id = p?.id ?: nextId++
            val hist = if (p == null) ArrayDeque<Int>().also { areas[id] = it } else areas.getOrPut(id) { ArrayDeque() }
            hist.addLast(r.area); while (hist.size > window) hist.removeFirst()
            Blob(id, r.x, r.y, r.w, r.h, r.cx, r.cy, r.area, r.dx, r.dy, rate(hist), (p?.age ?: 0) + 1)
        }
        areas.keys.retainAll(out.map { it.id }.toSet())
        prev = out
        return out
    }

    companion object {
        fun apply(h: DoubleArray, x: Double, y: Double): Pair<Double, Double> {
            val wz = h[6] * x + h[7] * y + h[8]
            return (h[0] * x + h[1] * y + h[2]) / wz to (h[3] * x + h[4] * y + h[5]) / wz
        }

        fun iou(x: Double, y: Double, w: Double, h: Double, b: DoubleArray): Double {
            val ix = max(0.0, min(x + w, b[0] + b[2]) - max(x, b[0]))
            val iy = max(0.0, min(y + h, b[1] + b[3]) - max(y, b[1]))
            val inter = ix * iy
            val union = w * h + b[2] * b[3] - inter
            return if (union <= 0) 0.0 else inter / union
        }

    }
}
