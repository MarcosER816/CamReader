package com.motionscout.motion

import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Light frame-to-frame matching of blobs (not a full tracker, D-035).
 *  - Each track's box is predicted into the new frame with the camera homography plus its own motion (residual flow for
 *    flow blobs, a smoothed centroid velocity for small change blobs).
 *  - A blob matches a prediction by IoU > 0.1 or, failing that, by centre distance within a gate of
 *    max([MotionConfig.assocGatePx], 0.75·box size) + speed, so small and fast blobs (no overlap frame to frame) keep
 *    their id. Greedy, best first.
 *  - A confirmed track that is not seen is kept at its predicted position for up to [MotionConfig.coastFrames] frames
 *    (`missed` > 0): a mask that drops out for a frame no longer makes the box flicker.
 *  - Area-change rate: exp(slope) − 1 of a least-squares line through ln(area) over the last [window] matched frames
 *    (needs 3), the first approaching/receding cue.
 */
class BlobAssociator(private val cfg: MotionConfig = MotionConfig(), private val window: Int = 6) {
    /** [sw], [sh]: smoothed box size, so one bad mask (a waving arm briefly almost still) doesn't lose the match. */
    private class Track(var blob: Blob, var vx: Double, var vy: Double, val areas: ArrayDeque<Double>, val sw: Double, val sh: Double)

    private var tracks: List<Track> = emptyList()
    private var nextId = 1

    fun reset() { tracks = emptyList() }

    private fun rate(history: ArrayDeque<Double>): Double? {
        val n = history.size
        if (n < 3) return null
        val xm = (n - 1) / 2.0
        val ys = history.map { kotlin.math.ln(max(it, 1e-3)) }
        val ym = ys.average()
        var num = 0.0; var den = 0.0
        for (i in 0 until n) { num += (i - xm) * (ys[i] - ym); den += (i - xm) * (i - xm) }
        return kotlin.math.exp(num / den) - 1.0
    }

    fun associate(raw: List<RawBlob>, h: DoubleArray): List<Blob> {
        // Predicted centre and box of every live track in this frame.
        val pred = tracks.map { t ->
            val b = t.blob
            val (px, py) = apply(h, b.cx, b.cy)
            val ox = px + t.vx - b.cx; val oy = py + t.vy - b.cy
            val cx = b.cx + ox; val cy = b.cy + oy
            doubleArrayOf(b.x + ox, b.y + oy, b.w, b.h, cx, cy)
        }
        val pairs = ArrayList<Triple<Int, Int, Double>>()
        for ((i, r) in raw.withIndex()) for ((j, p) in pred.withIndex()) {
            val iou = iou(r.x, r.y, r.w, r.h, p)
            val cont = containment(r.x, r.y, r.w, r.h, p)
            if (iou > 0.1 || cont > 0.5) { pairs += Triple(i, j, 1.0 + max(iou, 0.5 * cont)); continue }
            val t = tracks[j]
            if (!cfg.assocDistanceGate) continue
            val gate = max(cfg.assocGatePx, 0.75 * max(max(r.w, r.h), max(t.sw, t.sh))) + hypot(t.vx, t.vy)
            val d = hypot(r.cx - p[4], r.cy - p[5])
            if (d < gate) pairs += Triple(i, j, 1.0 - d / gate) // below any overlap match
        }
        pairs.sortByDescending { it.third }
        val usedR = HashSet<Int>(); val usedP = HashSet<Int>()
        val match = HashMap<Int, Int>()
        for ((i, j, _) in pairs) if (i !in usedR && j !in usedP) { usedR += i; usedP += j; match[i] = j }

        val next = ArrayList<Track>()
        for ((i, r) in raw.withIndex()) {
            val j = match[i]
            if (j == null) {
                val areas = ArrayDeque<Double>().apply { addLast(r.area) }
                val b = Blob(nextId++, r.x, r.y, r.w, r.h, r.cx, r.cy, r.area, r.dx, r.dy, null, 1, 0, r.source)
                next += Track(b, r.dx, r.dy, areas, r.w, r.h)
                continue
            }
            val t = tracks[j]
            // Own motion: residual flow when the blob has it, else the centroid displacement relative to the background.
            val (bx, by) = apply(h, t.blob.cx, t.blob.cy)
            val mx = (r.cx - bx) / (t.blob.missed + 1); val my = (r.cy - by) / (t.blob.missed + 1)
            val (vx, vy) = if (r.source == BlobSource.FLOW) r.dx to r.dy
                else if (t.blob.age == 1) mx to my else (0.5 * t.vx + 0.5 * mx) to (0.5 * t.vy + 0.5 * my)
            t.areas.addLast(r.area); while (t.areas.size > window) t.areas.removeFirst()
            val b = Blob(t.blob.id, r.x, r.y, r.w, r.h, r.cx, r.cy, r.area, vx, vy, rate(t.areas), t.blob.age + 1, 0, r.source)
            next += Track(b, vx, vy, t.areas, 0.5 * t.sw + 0.5 * r.w, 0.5 * t.sh + 0.5 * r.h)
        }
        // Coast confirmed tracks that were not seen, unless something seen now already covers that place.
        val seen = next.map { it.blob }
        for ((j, t) in tracks.withIndex()) {
            if (j in usedP || t.blob.age < cfg.minTrackAge || t.blob.missed >= cfg.coastFrames) continue
            val p = pred[j]
            if (seen.any { containment(it.x, it.y, it.w, it.h, p) > 0.3 }) continue
            val b = t.blob.copy(x = p[0], y = p[1], w = p[2], h = p[3], cx = p[4], cy = p[5], missed = t.blob.missed + 1)
            next += Track(b, t.vx, t.vy, t.areas, t.sw, t.sh)
        }
        tracks = next
        return next.map { it.blob }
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

        /** Intersection over the smaller box's area (one box inside the other = 1). */
        fun containment(x: Double, y: Double, w: Double, h: Double, b: DoubleArray): Double {
            val ix = max(0.0, min(x + w, b[0] + b[2]) - max(x, b[0]))
            val iy = max(0.0, min(y + h, b[1] + b[3]) - max(y, b[1]))
            val small = min(w * h, b[2] * b[3])
            return if (small <= 0) 0.0 else ix * iy / small
        }

        /**
         * Blobs whose boxes are within [gap] px and whose own motion differs by < [flowTol] px/frame, or whose boxes overlap
         * substantially, are pieces of one object (legs and torso of a person); merged into one box, area-weighted flow.
         */
        fun mergeFragments(blobs: List<RawBlob>, gap: Double, flowTol: Double): List<RawBlob> {
            if (gap < 0) return blobs // merging disabled
            val list = blobs.toMutableList()
            var merged = true
            while (merged) {
                merged = false
                loop@ for (i in list.indices) for (j in i + 1 until list.size) {
                    val a = list[i]; val b = list[j]
                    val gx = max(0.0, max(a.x, b.x) - min(a.x + a.w, b.x + b.w))
                    val gy = max(0.0, max(a.y, b.y) - min(a.y + a.h, b.y + b.h))
                    val overlap = gx == 0.0 && gy == 0.0 && containment(a.x, a.y, a.w, a.h, doubleArrayOf(b.x, b.y, b.w, b.h)) > 0.2
                    if (!overlap && (gx > gap || gy > gap || hypot(a.dx - b.dx, a.dy - b.dy) >= flowTol)) continue
                    val x0 = min(a.x, b.x); val y0 = min(a.y, b.y)
                    val x1 = max(a.x + a.w, b.x + b.w); val y1 = max(a.y + a.h, b.y + b.h)
                    val area = a.area + b.area
                    list[i] = RawBlob(x0, y0, x1 - x0, y1 - y0, (a.cx * a.area + b.cx * b.area) / area, (a.cy * a.area + b.cy * b.area) / area,
                        area, (a.dx * a.area + b.dx * b.area) / area, (a.dy * a.area + b.dy * b.area) / area, a.source)
                    list.removeAt(j); merged = true
                    break@loop
                }
            }
            return list
        }
    }
}
