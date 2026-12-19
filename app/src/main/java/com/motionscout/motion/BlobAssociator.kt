package com.motionscout.motion

import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Light frame-to-frame matching of blobs (not a full tracker, D-035, D-041).
 *  - Each track's box is predicted into the new frame with the camera homography plus its own motion (residual flow for
 *    flow blobs, a smoothed centroid velocity for small change blobs).
 *  - Pieces first: several blobs inside a confirmed track's predicted box are one measurement of it (D-041), so an
 *    object whose mask breaks up keeps one box and one id.
 *  - A blob matches a prediction by IoU > 0.1 or, failing that, by centre distance within a gate of
 *    max([MotionConfig.assocGatePx], 0.75·box size) + speed (+ a little per frame unseen). Greedy, best first.
 *  - Confirmation (D-041): a track is reported once seen in [MotionConfig.minTrackAge] frames ([MotionConfig.minChangeTrackAge]
 *    for change blobs, which hand tremor can fake for a frame or three; its artefacts drift steadily too, so motion
 *    alone can't vouch for one) and in most of the frames since it started.
 *    In the outer band of the picture a change blob needs [MotionConfig.minEdgeChangeTrackAge] frames (lens distortion).
 *    Once confirmed it stays confirmed for the rest of its life: no blinking at the threshold.
 *  - A confirmed track that is not seen is kept at its predicted position (`missed` > 0) for up to
 *    clamp(seen/2, [MotionConfig.coastFrames], [MotionConfig.coastMaxFrames]) frames, and dropped at once when that
 *    position leaves the picture: a box goes away when its object does, not when one mask drops out.
 *  - The reported box size is smoothed ([MotionConfig.boxSizeSmoothing]) around the measured centre: masks that are a
 *    bit bigger or smaller frame to frame no longer make the box pump.
 *  - Area-change rate: exp(slope) − 1 of a least-squares line through ln(area) over the last [window] matched frames
 *    (needs 3, raw areas), the first approaching/receding cue.
 */
class BlobAssociator(private val cfg: MotionConfig = MotionConfig(), private val window: Int = 6) {
    /** [sw], [sh]: smoothed box size (gating and display); [born]: frame of the first sighting; [confirmed]: reported. */
    private class Track(var blob: Blob, var vx: Double, var vy: Double, val areas: ArrayDeque<Double>, val sw: Double, val sh: Double,
                        val born: Long, val confirmed: Boolean)

    private var tracks: List<Track> = emptyList()
    private var nextId = 1
    private var frame = 0L

    /** Ids of the tracks confirmed after the last [associate] call (what is reported). */
    var confirmed: Set<Int> = emptySet()
        private set

    fun reset() { tracks = emptyList(); confirmed = emptySet() }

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

    private fun minAge(source: BlobSource) = if (source == BlobSource.CHANGE) max(cfg.minTrackAge, cfg.minChangeTrackAge) else cfg.minTrackAge

    /**
     * Seen frames needed to report a track whose centre is at [cx], [cy] now. Near the edge of the ultrawide's picture the
     * homography fits worst (lens distortion), so the hand's tremor leaves small change there: a change blob in that band
     * needs [MotionConfig.minEdgeChangeTrackAge] frames, unless it moves out of it first (D-041).
     */
    private fun needed(source: BlobSource, cx: Double, cy: Double, width: Int, height: Int): Int {
        val base = minAge(source)
        if (source != BlobSource.CHANGE || width <= 0 || cfg.changeEdgeMarginFraction <= 0) return base
        val m = cfg.changeEdgeMarginFraction * width
        val edge = cx < m || cy < m || cx > width - m || cy > height - m
        return if (edge) max(base, cfg.minEdgeChangeTrackAge) else base
    }

    /** [width], [height]: the frame (work px); a kept box whose centre leaves it is dropped. 0 = unknown. */
    fun associate(raw0: List<RawBlob>, h: DoubleArray, width: Int = 0, height: Int = 0): List<Blob> {
        frame++
        // Predicted centre and box of every live track in this frame.
        val pred = tracks.map { t ->
            val b = t.blob
            val (px, py) = apply(h, b.cx, b.cy)
            val ox = px + t.vx - b.cx; val oy = py + t.vy - b.cy
            val cx = b.cx + ox; val cy = b.cy + oy
            doubleArrayOf(b.x + ox, b.y + oy, b.w, b.h, cx, cy)
        }
        val raw = absorbPieces(raw0, pred)
        val pairs = ArrayList<Triple<Int, Int, Double>>()
        for ((i, r) in raw.withIndex()) for ((j, p) in pred.withIndex()) {
            val iou = iou(r.x, r.y, r.w, r.h, p)
            val cont = containment(r.x, r.y, r.w, r.h, p)
            if (iou > 0.1 || cont > 0.5) { pairs += Triple(i, j, 1.0 + max(iou, 0.5 * cont)); continue }
            val t = tracks[j]
            if (!cfg.assocDistanceGate) continue
            val gate = max(cfg.assocGatePx, 0.75 * max(max(r.w, r.h), max(t.sw, t.sh))) + hypot(t.vx, t.vy) + t.blob.missed
            val d = hypot(r.cx - p[4], r.cy - p[5])
            if (d < gate) pairs += Triple(i, j, 1.0 - d / gate) // below any overlap match
        }
        pairs.sortByDescending { it.third }
        val usedR = HashSet<Int>(); val usedP = HashSet<Int>()
        val match = HashMap<Int, Int>()
        for ((i, j, _) in pairs) if (i !in usedR && j !in usedP) { usedR += i; usedP += j; match[i] = j }

        val next = ArrayList<Track>()
        val a = cfg.boxSizeSmoothing
        for ((i, r) in raw.withIndex()) {
            val j = match[i]
            if (j == null) {
                val areas = ArrayDeque<Double>().apply { addLast(r.area) }
                val b = Blob(nextId++, r.x, r.y, r.w, r.h, r.cx, r.cy, r.area, r.dx, r.dy, null, 1, 0, r.source)
                next += Track(b, r.dx, r.dy, areas, r.w, r.h, frame, minAge(r.source) <= 1)
                continue
            }
            val t = tracks[j]
            // Own motion: residual flow when the blob has it, else the centroid displacement relative to the background.
            val (bx, by) = apply(h, t.blob.cx, t.blob.cy)
            val mx = (r.cx - bx) / (t.blob.missed + 1); val my = (r.cy - by) / (t.blob.missed + 1)
            val (vx, vy) = if (r.source == BlobSource.FLOW) r.dx to r.dy
                else if (t.blob.age == 1) mx to my else (0.5 * t.vx + 0.5 * mx) to (0.5 * t.vy + 0.5 * my)
            t.areas.addLast(r.area); while (t.areas.size > window) t.areas.removeFirst()
            val sw = a * t.sw + (1 - a) * r.w; val sh = a * t.sh + (1 - a) * r.h
            // Source: a track that was ever a flow blob stays one for confirmation (its pieces may show as change blobs).
            val source = if (t.blob.source == BlobSource.FLOW && r.source == BlobSource.CHANGE && t.confirmed) BlobSource.FLOW else r.source
            val age = t.blob.age + 1
            val span = frame - t.born + 1
            val ok = t.confirmed || (age >= needed(source, r.cx, r.cy, width, height) && age >= cfg.minTrackSeenFraction * span)
            val b = Blob(t.blob.id, r.cx - sw / 2, r.cy - sh / 2, sw, sh, r.cx, r.cy, r.area, vx, vy, rate(t.areas), age, 0, source)
            next += Track(b, vx, vy, t.areas, sw, sh, t.born, ok)
        }
        // Keep confirmed tracks that were not seen, unless something seen now already covers that place or it left the view.
        val seen = next.map { it.blob }
        for ((j, t) in tracks.withIndex()) {
            if (j in usedP || !t.confirmed) continue
            val keep = min(cfg.coastMaxFrames, max(cfg.coastFrames, t.blob.age / 2))
            if (t.blob.missed >= keep) continue
            val p = pred[j]
            if (width > 0 && (p[4] < 0 || p[5] < 0 || p[4] >= width || p[5] >= height)) continue
            // Covered by a blob of its own kind seen now: that blob is it (merged into something bigger). A small change
            // track next to a flow object is kept (the engine drops change blobs beside flow objects, D-041).
            if (seen.any { it.source == t.blob.source && containment(it.x, it.y, it.w, it.h, p) > 0.3 }) continue
            val b = t.blob.copy(x = p[0], y = p[1], w = p[2], h = p[3], cx = p[4], cy = p[5], missed = t.blob.missed + 1)
            // Own motion fades while unseen (a guess gets worse with every frame).
            val damp = cfg.coastVelocityDamping
            next += Track(b, damp * t.vx, damp * t.vy, t.areas, t.sw, t.sh, t.born, true)
        }
        tracks = next
        confirmed = next.filter { it.confirmed }.mapTo(HashSet()) { it.blob.id }
        return next.map { it.blob }
    }

    /**
     * Blobs that lie inside one confirmed track's predicted box (grown by [MotionConfig.pieceMarginFraction]), when there
     * are several, are merged into one: pieces of that object's mask. Larger, older tracks claim first. A blob that
     * overlaps another track's own prediction (seen at least twice) is that track's, not a piece: a small thing passing
     * a big one keeps its box. Only pieces of the track's own kind (flow pieces of a flow object): a change blob next to
     * a flow object is handled by the engine, and absorbing them let one box grow over neighbours.
     */
    private fun absorbPieces(raw: List<RawBlob>, pred: List<DoubleArray>): List<RawBlob> {
        if (cfg.pieceMarginFraction < 0 || raw.size < 2) return raw
        val claimed = BooleanArray(raw.size)
        val out = ArrayList<RawBlob>()
        val order = tracks.indices.filter { tracks[it].confirmed }.sortedByDescending { tracks[it].blob.age * pred[it][2] * pred[it][3] }
        for (j in order) {
            val p = pred[j]; val m = cfg.pieceMarginFraction
            val g = doubleArrayOf(p[0] - m * p[2], p[1] - m * p[3], p[2] * (1 + 2 * m), p[3] * (1 + 2 * m))
            val inside = raw.indices.filter { !claimed[it] && raw[it].source == tracks[j].blob.source && !ownedElsewhere(raw[it], j, pred) && raw[it].cx >= g[0] && raw[it].cx <= g[0] + g[2] && raw[it].cy >= g[1] && raw[it].cy <= g[1] + g[3]
                && containment(raw[it].x, raw[it].y, raw[it].w, raw[it].h, g) > 0.6 }
            if (inside.size < 2) continue
            inside.forEach { claimed[it] = true }
            out += inside.map { raw[it] }.reduce(::union)
        }
        raw.indices.filterTo(ArrayList()) { !claimed[it] }.mapTo(out) { raw[it] }
        return out
    }

    private fun ownedElsewhere(r: RawBlob, j: Int, pred: List<DoubleArray>): Boolean = tracks.indices.any { k ->
        if (k == j || tracks[k].blob.age < 2) return@any false
        val p = pred[k]
        val small = doubleArrayOf(p[0], p[1], p[2], p[3])
        // Only tracks of about this blob's size: the big track's own box always "contains" its pieces.
        p[2] * p[3] <= 4 * max(1.0, r.w * r.h) && (iou(r.x, r.y, r.w, r.h, small) > 0.1 || containment(r.x, r.y, r.w, r.h, small) > 0.5
            || hypot(r.cx - p[4], r.cy - p[5]) < max(cfg.assocGatePx, 0.75 * max(r.w, r.h)) + hypot(tracks[k].vx, tracks[k].vy))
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
        /** One box around both; area-weighted centre and flow; flow wins over change as the source. */
        fun union(a: RawBlob, b: RawBlob): RawBlob {
            val x0 = min(a.x, b.x); val y0 = min(a.y, b.y)
            val x1 = max(a.x + a.w, b.x + b.w); val y1 = max(a.y + a.h, b.y + b.h)
            val area = a.area + b.area
            val src = if (a.source == BlobSource.FLOW || b.source == BlobSource.FLOW) BlobSource.FLOW else BlobSource.CHANGE
            return RawBlob(x0, y0, x1 - x0, y1 - y0, (a.cx * a.area + b.cx * b.area) / area, (a.cy * a.area + b.cy * b.area) / area,
                area, (a.dx * a.area + b.dx * b.area) / area, (a.dy * a.area + b.dy * b.area) / area, src)
        }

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
