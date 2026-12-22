package com.motionscout.detect

import com.motionscout.motion.Blob
import com.motionscout.track.DetectorLook
import kotlinx.serialization.Serializable

/** Phase 3 fusion tuning (D-044). Frames are motion frames; boxes are in work pixels. */
data class FusionConfig(
    /** A detection matches a blob if their IoU is at least this ... */
    val matchIou: Double = 0.3,
    /** ... or this share of the smaller box lies inside the larger one ... */
    val containFraction: Double = 0.6,
    /** ... and the smaller is at least this share of the larger (a moving arm in a person's box; not noise on a parked car). */
    val containMinAreaRatio: Double = 0.02,
    /** Detections below this score are not used. */
    val minScore: Float = 0.3f,
    /** "other" evidence counts this much (a person on a bench: the person's box should win). */
    val otherWeight: Double = 0.5,
    /** Class evidence kept per detection pass that covered the track (old evidence fades, a new class can take over). */
    val decay: Double = 0.8,
    /** Evidence (score × weight, summed) a class needs before it is shown. */
    val labelMin: Double = 0.3,
    /** A shown class is replaced only by one with this much more evidence (no flicker between two classes). */
    val switchRatio: Double = 1.3,
    /** K: a blob with no matching detection for this many frames is "unknown" ... */
    val unknownAfterFrames: Int = 12,
    /** ... once at least this many detection passes looked at it (a slow detector must not make everything unknown). */
    val unknownMinPasses: Int = 2,
    /** A class stays shown this many frames after the last matching detection (blur, a missed pass) before "unknown". */
    val holdFrames: Int = 30,
    /** A track not reported for this many frames is forgotten. */
    val forgetFrames: Int = 60,
)

/** What the overlay and the stats show for one tracked object. */
@Serializable
data class TrackLabel(
    val cls: AppClass,
    /** Evidence behind [cls] (0 for UNKNOWN). */
    val evidence: Double,
    val region: Region,
    /** The detector's own label of the last match (null if none yet). */
    val rawLabel: String?,
    /** Frames since the last matching detection (null: never matched). */
    val framesSinceMatch: Int?,
    /**
     * The last matching detection's box (x0, y0, x1, y1, work px) and its own class, for the size-prior distance (D-048):
     * detector boxes cover the whole object, motion boxes may not.
     */
    val detBox: List<Double>? = null,
    val detCls: AppClass? = null,
    /** That detection's own score (0–1, the detector's confidence in [detCls]); the sidecar's "confidence" (review D-053). */
    val detScore: Double? = null,
)

/** What one detection pass did, for the stats. */
data class PassOutcome(val matchedBlobs: Int, val unmatchedBlobs: Int, val ignoredDetections: Int, val usedDetections: Int)

/**
 * Detections + motion (D-044): a detection counts as a moving object only where a motion blob overlaps it (a parked car
 * is never labelled); per track, class evidence accumulates over passes; the scene region re-weights it (a "car" in the
 * sky becomes "other" at low weight, see [Taxonomy.project]); a blob that no detection matches for K frames is UNKNOWN.
 * Not thread-safe: the caller serialises calls.
 */
class ClassFusion(val cfg: FusionConfig = FusionConfig()) {
    private class State(val firstFrame: Int) {
        var lastSeenFrame = firstFrame
        var lastMatchFrame = -1
        var passesSinceMatch = 0
        val evidence = DoubleArray(AppClass.entries.size)
        var region = Region.UNSURE
        var rawLabel: String? = null
        var shown: AppClass? = null
        var detBox: List<Double>? = null
        var detCls: AppClass? = null
        var detScore: Double? = null
    }

    private val states = HashMap<Int, State>()
    var frame = 0; private set

    /**
     * D-057: what the last pass saw of each track it covered, for the tracker: the matching detection's box, or none.
     * Replaced by each pass; the caller hands it to [com.motionscout.track.TrackingStage.onDetector].
     */
    var lastLooks: List<DetectorLook> = emptyList(); private set

    /** Every motion frame, with its reported blobs: counts frames per track, forgets ended tracks. */
    fun onFrame(blobs: List<Blob>) {
        frame++
        for (b in blobs) states.getOrPut(b.id) { State(frame) }.lastSeenFrame = frame
        if (frame % 30 == 0) states.values.removeIf { frame - it.lastSeenFrame > cfg.forgetFrames }
    }

    /** True for a track id fusion has seen in [onFrame]. */
    fun knows(id: Int) = id in states

    /** Sets a track's region (from the newest scene map). */
    fun setRegion(id: Int, region: Region) { states[id]?.region = region }

    /**
     * A finished detection pass. [blobs] are the reported blobs of the frame the pass looked at (work px), [dets] its
     * detections (work px), [covered] the part of that frame it saw (x0, y0, x1, y1, work px): blobs outside are not judged.
     */
    fun onDetections(blobs: List<Blob>, dets: List<ObjectDet>, covered: DoubleArray, atNs: Long = DetectorLook.NOW): PassOutcome {
        val usable = dets.filter { it.score >= cfg.minScore }
        val used = BooleanArray(usable.size)
        var matched = 0; var unmatched = 0
        val looks = ArrayList<DetectorLook>()
        for (b in blobs) {
            val cx = b.x + b.w / 2; val cy = b.y + b.h / 2
            if (cx < covered[0] || cx > covered[2] || cy < covered[1] || cy > covered[3]) continue
            val s = states.getOrPut(b.id) { State(frame) }
            var best = -1; var bestQ = 0.0
            for ((i, d) in usable.withIndex()) {
                val q = matchQuality(b, d)
                if (q > 0 && q * d.score > bestQ) { bestQ = q * d.score; best = i }
            }
            for (k in s.evidence.indices) s.evidence[k] *= cfg.decay
            if (best >= 0) {
                val d = usable[best]; used[best] = true
                s.evidence[d.cls.ordinal] += d.score * (if (d.cls == AppClass.OTHER) cfg.otherWeight else 1.0)
                s.lastMatchFrame = frame; s.passesSinceMatch = 0; s.rawLabel = d.rawLabel
                s.detBox = listOf(d.x0, d.y0, d.x1, d.y1); s.detCls = d.cls; s.detScore = d.score.toDouble()
                matched++
                looks += DetectorLook(b.id, doubleArrayOf(d.x0, d.y0, d.x1, d.y1), d.cls != AppClass.OTHER, atNs = atNs)
            } else {
                s.passesSinceMatch++
                unmatched++
                // D-057: too small to match (a foot, a wheel): the smallest detection around its centre is its object for
                // the tracker's box (not for the class evidence); none around it: nothing there
                val around = usable.filter { cx in it.x0..it.x1 && cy in it.y0..it.y1 }.minByOrNull { it.area }
                looks += if (around == null) DetectorLook(b.id, null, false, atNs = atNs)
                    else DetectorLook(b.id, doubleArrayOf(around.x0, around.y0, around.x1, around.y1), around.cls != AppClass.OTHER, around = true, atNs = atNs)
            }
        }
        lastLooks = looks
        // Detections no blob overlaps: still things (parked cars, people standing) — ignored by design.
        val ignored = used.count { !it }
        return PassOutcome(matched, unmatched, ignored, usable.size - ignored)
    }

    /** > 0 if [d] matches blob [b]: the IoU, or half the contained share when one box holds the other. */
    fun matchQuality(b: Blob, d: ObjectDet): Double {
        val ix = minOf(b.x + b.w, d.x1) - maxOf(b.x, d.x0)
        val iy = minOf(b.y + b.h, d.y1) - maxOf(b.y, d.y0)
        if (ix <= 0 || iy <= 0) return 0.0
        val inter = ix * iy
        val ab = b.w * b.h; val ad = d.area
        val iou = inter / (ab + ad - inter)
        if (iou >= cfg.matchIou) return iou
        val small = minOf(ab, ad); val large = maxOf(ab, ad)
        if (small <= 0 || small < cfg.containMinAreaRatio * large) return 0.0
        val contained = inter / small
        return if (contained >= cfg.containFraction) contained * 0.5 else 0.0
    }

    /** The label of track [id] now (null: not known yet, or too early to call it unknown). */
    fun label(id: Int): TrackLabel? {
        val s = states[id] ?: return null
        val since = if (s.lastMatchFrame >= 0) frame - s.lastMatchFrame else null
        // Evidence as reported in the track's region: classes that don't belong there become other / animal, weighted down.
        val proj = DoubleArray(AppClass.entries.size)
        for (c in AppClass.entries) {
            val e = s.evidence[c.ordinal]
            if (e <= 0) continue
            val p = Taxonomy.project(c, s.region)
            proj[p.cls.ordinal] += e * p.weight
        }
        val best = AppClass.entries.maxBy { proj[it.ordinal] }
        val recent = since != null && since <= cfg.holdFrames
        if (recent && proj[best.ordinal] >= cfg.labelMin) {
            val cur = s.shown
            val pick = if (cur != null && cur != AppClass.UNKNOWN && proj[cur.ordinal] * cfg.switchRatio >= proj[best.ordinal]) cur else best
            s.shown = pick
            return TrackLabel(pick, proj[pick.ordinal], s.region, s.rawLabel, since, s.detBox, s.detCls, s.detScore)
        }
        val waited = since ?: (frame - s.firstFrame + 1) // frames it has been seen without a match
        if (waited >= cfg.unknownAfterFrames && s.passesSinceMatch >= cfg.unknownMinPasses && !recent) {
            s.shown = AppClass.UNKNOWN
            return TrackLabel(AppClass.UNKNOWN, 0.0, s.region, s.rawLabel, since, s.detBox, s.detCls, s.detScore)
        }
        // A shown class (or unknown) stays until the rules above decide otherwise, as its region reports it.
        return s.shown?.let { shown ->
            val c = if (shown == AppClass.UNKNOWN) shown else Taxonomy.project(shown, s.region).cls
            TrackLabel(c, proj[c.ordinal], s.region, s.rawLabel, since, s.detBox, s.detCls, s.detScore)
        }
    }

    fun reset() { states.clear(); frame = 0 }
}
