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
    /**
     * [sw], [sh]: smoothed box size (gating and display); [born]: frame of the first sighting; [confirmed]: reported;
     * [lastX], [lastY]: where it was last seen, moved with the camera into the current frame (D-042: its own motion
     * after a gap is measured from there, not from the guessed position, as OC-SORT's observation-centric re-update).
     */
    private class Track(var blob: Blob, var vx: Double, var vy: Double, val areas: ArrayDeque<Double>, val sw: Double, val sh: Double,
                        val born: Long, val confirmed: Boolean, val lastX: Double, val lastY: Double,
                        /** Own motion as last measured (not faded while unseen): the base for the next measurement. */
                        val ovx: Double = vx, val ovy: Double = vy,
                        /** Bit i set: seen i frames ago (bit 0 = this frame). */
                        val hits: Long = 1L)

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

    /**
     * Share of its last [MotionConfig.trackHitWindow] frames (or of its life, if shorter) in which a track was seen
     * (D-042). Below [MotionConfig.minTrackHitRate] it is dropped: noise that a kept box keeps catching now and then
     * (Mark's clips at 1280: boxes alive for 100–268 frames, seen in 30 % of them) dies; an object that was seen all
     * along may vanish for about half the window and keep its box.
     */
    private fun hitRate(hits: Long, span: Long): Double {
        val q = cfg.trackHitWindow.coerceIn(1, 63)
        val n = minOf(span, q.toLong()).toInt()
        return java.lang.Long.bitCount(hits and ((1L shl n) - 1)).toDouble() / n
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
        val strong = raw0.filter { !it.weak }
        val raw0Weak = if (cfg.weakBlobs) raw0.filter { it.weak } else emptyList()
        val raw = absorbPieces(strong, pred)
        val match = HashMap<Int, Int>()
        assign(raw, pred, tracks.indices.toList(), match, 0)
        val usedP = HashSet<Int>(match.values)
        // Second pass (ByteTrack's idea, D-042): blobs the engine would drop (beside a flow object, in the parallax zone)
        // may still continue a shown track that nothing else matched; they never start one.
        val weak = ArrayList<RawBlob>()
        if (raw0Weak.isNotEmpty()) {
            val open = tracks.indices.filter { it !in usedP && tracks[it].confirmed }
            val wm = HashMap<Int, Int>()
            assign(raw0Weak, pred, open, wm, 0) { r, t ->
                // Beside a flow object: only a track moving unlike that object (else it is that object's own trail).
                r.refDx.isNaN() || hypot(t.vx - r.refDx, t.vy - r.refDy) >= cfg.weakMotionDiffPx
            }
            for ((i, j) in wm) { match[raw.size + weak.size] = j; weak += raw0Weak[i]; usedP += j }
        }

        val next = ArrayList<Track>()
        val a = cfg.boxSizeSmoothing
        for ((i, r) in (raw + weak).withIndex()) {
            val j = match[i]
            if (j == null) {
                val areas = ArrayDeque<Double>().apply { addLast(r.area) }
                val b = Blob(nextId++, r.x, r.y, r.w, r.h, r.cx, r.cy, r.area, r.dx, r.dy, null, 1, 0, r.source)
                next += Track(b, r.dx, r.dy, areas, r.w, r.h, frame, minAge(r.source) <= 1, r.cx, r.cy)
                continue
            }
            val t = tracks[j]
            // Own motion: residual flow when the blob has it, else the centroid displacement relative to the background,
            // from where it was last seen (moved with the camera), over the frames since.
            val (bx, by) = apply(h, t.lastX, t.lastY)
            val mx = (r.cx - bx) / (t.blob.missed + 1); val my = (r.cy - by) / (t.blob.missed + 1)
            val (vx, vy) = if (r.source == BlobSource.FLOW) r.dx to r.dy
                else if (t.blob.age == 1) mx to my else (0.5 * t.ovx + 0.5 * mx) to (0.5 * t.ovy + 0.5 * my)
            t.areas.addLast(r.area); while (t.areas.size > window) t.areas.removeFirst()
            val sw = a * t.sw + (1 - a) * r.w; val sh = a * t.sh + (1 - a) * r.h
            // Source: a track that was ever a flow blob stays one for confirmation (its pieces may show as change blobs).
            val source = if (t.blob.source == BlobSource.FLOW && r.source == BlobSource.CHANGE && t.confirmed) BlobSource.FLOW else r.source
            val age = t.blob.age + 1
            val span = frame - t.born + 1
            val ok = t.confirmed || (age >= needed(source, r.cx, r.cy, width, height) && age >= cfg.minTrackSeenFraction * span)
            val b = Blob(t.blob.id, r.cx - sw / 2, r.cy - sh / 2, sw, sh, r.cx, r.cy, r.area, vx, vy, rate(t.areas), age, 0, source)
            val hits = (t.hits shl 1) or 1L
            if (t.confirmed && hitRate(hits, span) < cfg.minTrackHitRate) continue // seen too seldom lately: noise
            next += Track(b, vx, vy, t.areas, sw, sh, t.born, ok, r.cx, r.cy, vx, vy, hits)
        }
        // Keep confirmed tracks that were not seen, unless something seen now already covers that place or it left the view.
        val seen = next.map { it.blob }
        for ((j, t) in tracks.withIndex()) {
            if (j in usedP) continue
            // Shown tracks are kept clamp(seen/2, coastFrames, coastMaxFrames) frames; new ones may miss a few frames
            // while they gather sightings (M-of-N confirmation, D-042), without being shown.
            val keep = if (t.confirmed) min(cfg.coastMaxFrames, max(cfg.coastFrames, t.blob.age / 2)) else cfg.tentativeMaxMissed
            if (t.blob.missed >= keep) continue
            val hits = t.hits shl 1
            if (t.confirmed && hitRate(hits, frame - t.born + 1) < cfg.minTrackHitRate) continue
            val p = pred[j]
            if (width > 0 && (p[4] < 0 || p[5] < 0 || p[4] >= width || p[5] >= height)) continue
            // Covered by a blob seen now that is it: one of its own kind (merged into something bigger), or one moving
            // the same way (D-042: a change track whose object now shows as a flow blob). A small thing beside a big one,
            // moving its own way, keeps its box.
            if (seen.any { containment(it.x, it.y, it.w, it.h, p) > 0.3 &&
                    (it.source == t.blob.source || hypot(it.flowDx - t.vx, it.flowDy - t.vy) < cfg.weakMotionDiffPx) }) continue
            val b = t.blob.copy(x = p[0], y = p[1], w = p[2], h = p[3], cx = p[4], cy = p[5], missed = t.blob.missed + 1)
            // Own motion fades while unseen (a guess gets worse with every frame).
            val damp = cfg.coastVelocityDamping
            val (lx, ly) = apply(h, t.lastX, t.lastY)
            next += Track(b, damp * t.vx, damp * t.vy, t.areas, t.sw, t.sh, t.born, t.confirmed, lx, ly, t.ovx, t.ovy, hits)
        }
        tracks = next
        confirmed = next.filter { it.confirmed }.mapTo(HashSet()) { it.blob.id }
        // Unconfirmed tracks that were not seen this frame are internal (kept to count sightings), not candidates.
        return next.filter { it.confirmed || it.blob.missed == 0 }.map { it.blob }
    }

    /**
     * Matches [blobs] to the tracks [cand] (indices into [tracks]/[pred]) into [out] (blob index + [offset] → track):
     * overlap (IoU > 0.1 or containment > 0.5) beats any distance match; a distance match needs the centre within
     * max([MotionConfig.assocGatePx], 0.75·box size) + speed + 1 px per unseen frame. Optimal assignment (Hungarian,
     * Kuhn 1955) or greedy best-first ([MotionConfig.hungarian] false).
     */
    private fun assign(blobs: List<RawBlob>, pred: List<DoubleArray>, cand: List<Int>, out: HashMap<Int, Int>, offset: Int,
                       allowed: (RawBlob, Track) -> Boolean = { _, _ -> true }) {
        if (blobs.isEmpty() || cand.isEmpty()) return
        val cost = Array(blobs.size) { DoubleArray(cand.size) { NO } }
        for ((i, r) in blobs.withIndex()) for ((c, j) in cand.withIndex()) {
            val p = pred[j]; val t = tracks[j]
            if (!allowed(r, t)) continue
            val iou = iou(r.x, r.y, r.w, r.h, p)
            val cont = containment(r.x, r.y, r.w, r.h, p)
            if (iou > 0.1 || cont > 0.5) { cost[i][c] = 1.0 - max(iou, 0.5 * cont); continue } // 0..0.9
            if (!cfg.assocDistanceGate) continue
            val gate = max(cfg.assocGatePx, 0.75 * max(max(r.w, r.h), max(t.sw, t.sh))) + hypot(t.vx, t.vy) + t.blob.missed
            val d = hypot(r.cx - p[4], r.cy - p[5])
            if (d < gate) cost[i][c] = 1.0 + d / gate // 1..2: below any overlap match
        }
        if (cfg.hungarian) {
            val a = hungarian(cost)
            for (i in a.indices) if (a[i] >= 0 && cost[i][a[i]] < NO) out[i + offset] = cand[a[i]]
        } else {
            val pairs = ArrayList<Triple<Int, Int, Double>>()
            for (i in blobs.indices) for (c in cand.indices) if (cost[i][c] < NO) pairs += Triple(i, c, cost[i][c])
            pairs.sortBy { it.third }
            val usedR = HashSet<Int>(); val usedC = HashSet<Int>()
            for ((i, c, _) in pairs) if (i !in usedR && c !in usedC) { usedR += i; usedC += c; out[i + offset] = cand[c] }
        }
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
        private const val NO = 1e6

        /**
         * Minimum-cost assignment of rows to columns (Hungarian method with potentials, O(n²·m)); a row may stay
         * unassigned (−1) if there are more rows than columns. Cells of [NO] or more count as forbidden; the caller drops
         * such pairs. Forbidden cells cost [NO] each, so the solver first maximises the number of allowed pairs.
         */
        fun hungarian(cost: Array<DoubleArray>): IntArray {
            val n0 = cost.size; if (n0 == 0) return IntArray(0)
            val m0 = cost[0].size; if (m0 == 0) return IntArray(n0) { -1 }
            val tr = n0 > m0 // the solver needs rows ≤ columns
            val n = if (tr) m0 else n0; val m = if (tr) n0 else m0
            fun c(i: Int, j: Int) = if (tr) cost[j][i] else cost[i][j]
            val u = DoubleArray(n + 1); val v = DoubleArray(m + 1); val p = IntArray(m + 1); val way = IntArray(m + 1)
            for (i in 1..n) {
                p[0] = i; var j0 = 0
                val minv = DoubleArray(m + 1) { Double.MAX_VALUE }; val used = BooleanArray(m + 1)
                do {
                    used[j0] = true
                    val i0 = p[j0]; var delta = Double.MAX_VALUE; var j1 = 0
                    for (j in 1..m) if (!used[j]) {
                        val cur = c(i0 - 1, j - 1) - u[i0] - v[j]
                        if (cur < minv[j]) { minv[j] = cur; way[j] = j0 }
                        if (minv[j] < delta) { delta = minv[j]; j1 = j }
                    }
                    for (j in 0..m) if (used[j]) { u[p[j]] += delta; v[j] -= delta } else minv[j] -= delta
                    j0 = j1
                } while (p[j0] != 0)
                do { val j1 = way[j0]; p[j0] = p[j1]; j0 = j1 } while (j0 != 0)
            }
            val out = IntArray(n0) { -1 }
            for (j in 1..m) if (p[j] != 0) { if (tr) out[j - 1] = p[j] - 1 else out[p[j] - 1] = j - 1 }
            return out
        }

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
            if (flowTol == Double.MAX_VALUE || flowTol == Double.POSITIVE_INFINITY) return mergeByGap(blobs, gap)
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

        /**
         * [mergeFragments] when motion doesn't matter (change blobs): boxes whose gaps along x and along y are both ≤
         * [gap] merge, until none do. Bounding boxes only grow when merged, so whatever the order, the end result is the
         * same (and the same as [mergeFragments]'s). Sweep over x-sorted boxes plus union-find, repeated while merging
         * makes new neighbours: about n log n, where the pairwise restart was up to n³ (D-043: 0.4 ms median, 4.6 ms p95
         * on the desktop at 1280 with 100–250 regions per frame, more on the phone while walking).
         */
        fun mergeByGap(blobs: List<RawBlob>, gap: Double): List<RawBlob> {
            var cur = blobs
            while (cur.size > 1) {
                val n = cur.size
                val parent = IntArray(n) { it }
                fun find(i: Int): Int { var r = i; while (parent[r] != r) r = parent[r]; var k = i; while (parent[k] != r) { val nx = parent[k]; parent[k] = r; k = nx }; return r }
                val order = (0 until n).sortedBy { cur[it].x }
                val active = ArrayList<Int>()
                var unions = 0
                for (i in order) {
                    val a = cur[i]
                    // Drop boxes that end more than gap before this one starts (x-sorted: they can't touch later ones either).
                    var w = 0
                    for (j in active) if (cur[j].x + cur[j].w + gap >= a.x) active[w++] = j
                    while (active.size > w) active.removeAt(active.size - 1)
                    for (j in active) {
                        val b = cur[j]
                        val gy = max(0.0, max(a.y, b.y) - min(a.y + a.h, b.y + b.h))
                        if (gy > gap) continue
                        val gx = max(0.0, max(a.x, b.x) - min(a.x + a.w, b.x + b.w))
                        if (gx > gap) continue
                        val ra = find(i); val rb = find(j)
                        if (ra != rb) { parent[maxOf(ra, rb)] = minOf(ra, rb); unions++ }
                    }
                    active += i
                }
                if (unions == 0) return cur
                // Groups in order of their first member, like the pairwise merge.
                val groups = LinkedHashMap<Int, MutableList<Int>>()
                for (i in 0 until n) groups.getOrPut(find(i)) { ArrayList(1) } += i
                cur = groups.values.map { g ->
                    if (g.size == 1) cur[g[0]] else {
                        var x0 = Double.MAX_VALUE; var y0 = Double.MAX_VALUE; var x1 = -Double.MAX_VALUE; var y1 = -Double.MAX_VALUE
                        var area = 0.0; var sx = 0.0; var sy = 0.0; var sdx = 0.0; var sdy = 0.0
                        for (i in g) {
                            val b = cur[i]
                            x0 = min(x0, b.x); y0 = min(y0, b.y); x1 = max(x1, b.x + b.w); y1 = max(y1, b.y + b.h)
                            area += b.area; sx += b.cx * b.area; sy += b.cy * b.area; sdx += b.dx * b.area; sdy += b.dy * b.area
                        }
                        RawBlob(x0, y0, x1 - x0, y1 - y0, sx / area, sy / area, area, sdx / area, sdy / area, cur[g[0]].source)
                    }
                }
            }
            return cur
        }
    }
}
