package com.motionscout.distance

import com.motionscout.detect.AppClass
import com.motionscout.detect.TrackLabel
import com.motionscout.pipeline.FrameMeta
import com.motionscout.pipeline.SummaryStat
import com.motionscout.track.TrackFrame
import com.motionscout.track.TrackOut
import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.exp

/** Where the AF region was put and for which track (set by the camera control when it starts a focus action). */
data class AfRequest(val trackId: Int, val xNorm: Double, val yNorm: Double, val requestNs: Long)

/** One track's distance (MASTER_PROMPT Phase 5 task 5: overlay and capture metadata). */
@Serializable
data class TrackDistance(
    val id: Int,
    /** The class whose size prior the distance uses (else, with focus readings only, this frame's label). */
    val cls: String?,
    /** Z along the optical axis (m) and its standard deviation. */
    val depthM: Double,
    val sigmaM: Double,
    /** Straight-line distance from the phone (m): what a tape measure gives. */
    val rangeM: Double,
    val rangeSigmaM: Double,
    /** σ small enough to show (DistanceConfig.showMaxRel). */
    val shown: Boolean,
    val sizeUpdates: Int,
    val focusUpdates: Int,
    /** The object's size relative to its class prior, as the filter has learned it (1 = the prior's mean). */
    val sizeFactor: Double,
    /** This frame's measurements and their inverse-variance fusion (null: none this frame). */
    val size: DistanceMeasurement?,
    val focus: DistanceMeasurement?,
    val fused: DistanceFusion.Fused?,
    /** Metric velocity (Vx, Vy, Vz) m/s in the camera frame (Phase 4's v/Z × Z); null without intrinsics. */
    val velocityMS: List<Double>?,
)

class DistanceFrame(val timestampNs: Long, val focal: FocalPx?, val tracks: Map<Int, TrackDistance>, val focusNote: String?)

/**
 * Phase 5 (D-048) on the motion thread, after tracking and detection: for every confirmed track a distance with its
 * uncertainty, from the class's size prior and (when AF has locked on it) the lens's focus distance, fused by inverse
 * variance and smoothed per track ([DistanceFilter]). Zooming in gives more pixels on the object and a smaller box
 * error, so the next measurements weigh more ("use the zoom to approximate distance").
 */
class DistanceStage(val model: CameraModel?, val priors: SizePriorTable, val cfg: DistanceConfig = DistanceConfig()) {
    private class St(val filter: DistanceFilter) {
        var lastDetBox: List<Double>? = null
        /** The class whose size prior the filter has used (a label can fade between detector passes; the distance stays). */
        var cls: AppClass? = null
        var framesSinceSize = 0
    }

    private val states = HashMap<Int, St>()
    /** Set by the camera control when it puts the AF region on a track (null: none). */
    @Volatile var afRequest: AfRequest? = null
    private var afUsedNs = Long.MIN_VALUE
    private var lastTs = Long.MIN_VALUE
    private var frameDt = 1 / 30.0
    @Volatile var latest: DistanceFrame? = null; private set
    val stats = DistanceStats()

    fun reset() { states.clear(); lastTs = Long.MIN_VALUE }

    fun onFrame(tf: TrackFrame, meta: FrameMeta?, rotationDegrees: Int, labels: Map<Int, TrackLabel>): DistanceFrame {
        val dt = if (lastTs == Long.MIN_VALUE || tf.timestampNs <= lastTs) 0.0 else (tf.timestampNs - lastTs) / 1e9
        lastTs = tf.timestampNs
        if (dt in 1e-3..0.5) frameDt = 0.9 * frameDt + 0.1 * dt
        val zoom = meta?.zoomRatio?.toDouble()
        val focal = model?.focalPx(meta?.physicalCameraId, zoom, tf.width, tf.height)
        val lens = model?.lensFor(meta?.physicalCameraId, zoom)

        // Focus: once per AF request, on the frame AF reports it locked (only then is the reading the object's).
        var focusNote: String? = null
        var focusFor: Pair<Int, DistanceMeasurement>? = null
        val req = afRequest
        if (req != null && lens != null && req.requestNs != afUsedNs && (meta?.sensorTimestampNs ?: Long.MIN_VALUE) > req.requestNs) {
            val t = tf.tracks.firstOrNull { it.id == req.trackId }
            val o = FocusDistance.estimate(meta?.focusDistanceDiopters, meta?.afState, lens, abs(t?.motion?.radialRate ?: 0.0), cfg)
            focusNote = o.reason
            when {
                o.measurement != null && t != null && contains(t, req, tf) -> { focusFor = t.id to o.measurement; afUsedNs = req.requestNs; stats.focus("ok") }
                o.measurement != null -> { focusNote = "AF locked, but track #${req.trackId} is no longer under the AF point"; afUsedNs = req.requestNs; stats.focus("moved away") }
                // waiting for the lock: try the next frame; anything else will not change for this request
                o.reason.startsWith("AF not locked") -> Unit
                else -> { afUsedNs = req.requestNs; stats.focus(o.reason.substringBefore(':')) }
            }
        }

        val out = HashMap<Int, TrackDistance>()
        for (t in tf.shown) {
            val st = states[t.id]
            st?.filter?.predict(dt, t.motion.scaleRate, t.motion.scaleRateSigma, cfg)
            st?.let { it.framesSinceSize++ }
            val label = labels[t.id]
            val cls = label?.cls?.takeIf { it != AppClass.UNKNOWN && it != AppClass.OTHER }
            val prior = cls?.let { priors.forClass(it) }
            var size: DistanceMeasurement? = null
            var usedDet: List<Double>? = null
            if (prior != null && focal != null && t.seen) sizeMeasurement(t, label, cls, prior, focal, rotationDegrees, tf, st)?.let { (m, d) -> size = m; usedDet = d }
            val focus = focusFor?.takeIf { it.first == t.id }?.second
            val ms = listOfNotNull(size, focus)
            val fused = DistanceFusion.inverseVariance(ms)
            var s = st
            for (m in ms) {
                // A new class means another prior: the size factor learned against the old one no longer applies.
                val newPrior = m.source == DistanceSource.SIZE && s?.cls != null && s.cls != cls
                if (s == null || newPrior) { s = St(DistanceFilter.start(m)).also { n -> n.lastDetBox = s?.lastDetBox }; states[t.id] = s } else s.filter.add(m)
                if (m.source == DistanceSource.SIZE) { s.framesSinceSize = 0; s.cls = cls }
            }
            usedDet?.let { d -> s?.lastDetBox = d }
            size?.let { stats.size(usedDet != null) }
            val f = s?.filter ?: continue
            val (rx, ry) = if (focal != null) (t.cx - focal.cx) / focal.fx to (t.cy - focal.cy) / focal.fy else 0.0 to 0.0
            val range = rangeFromDepth(f.depthM, rx, ry)
            out[t.id] = TrackDistance(t.id, (s.cls ?: cls)?.label, f.depthM, f.sigmaM, range, range * f.logSigma, f.logSigma <= cfg.showMaxRel,
                f.sizeUpdates, f.focusUpdates, f.sizeFactor, size, focus, fused, t.motion.metric(f.depthM))
        }
        states.keys.retainAll(tf.tracks.map { it.id }.toSet())
        val df = DistanceFrame(tf.timestampNs, focal, out, focusNote)
        stats.onFrame(df)
        latest = df
        return df
    }

    /**
     * The detector's box if a new one matched this track recently (it covers the whole object), its height carried to
     * now by the track's scale rate; else the motion box, at most every [MOTION_EVERY] frames (its errors are
     * correlated from frame to frame and would otherwise count many times).
     */
    private fun sizeMeasurement(t: TrackOut, label: TrackLabel?, cls: AppClass, prior: SizePrior, focal: FocalPx, rot: Int, tf: TrackFrame,
                                st: St?): Pair<DistanceMeasurement, List<Double>?>? {
        val db = label?.detBox
        val age = label?.framesSinceMatch
        if (db != null && age != null && age <= cfg.maxDetectorBoxAgeFrames && label.detCls == cls) {
            if (st?.lastDetBox == db) return null // this detection was used already; the next one comes within a few frames
            val k = exp(t.motion.scaleRate * age * frameDt)
            val w = (db[2] - db[0]) * k; val h = (db[3] - db[1]) * k
            val cx = (db[0] + db[2]) / 2; val cy = (db[1] + db[3]) / 2
            return SizeDistance.estimate(cx - w / 2, cy - h / 2, w, h, tf.width, tf.height, rot, focal, prior, fromDetector = true, cfg = cfg)?.let { it to db }
        }
        if (st != null && st.framesSinceSize < MOTION_EVERY) return null
        return SizeDistance.estimate(t.x, t.y, t.w, t.h, tf.width, tf.height, rot, focal, prior, fromDetector = false, cfg = cfg)?.let { it to null }
    }

    private fun contains(t: TrackOut, req: AfRequest, tf: TrackFrame): Boolean {
        val x = req.xNorm * tf.width; val y = req.yNorm * tf.height
        val m = 0.25 * maxOf(t.w, t.h) // the box moved a little since the request
        return x >= t.x - m && x <= t.x + t.w + m && y >= t.y - m && y <= t.y + t.h + m
    }

    fun summary(): DistanceSummary = stats.summary()

    companion object {
        /** Motion-box size measurements: at most one per this many frames (about 3 per second at 30 fps). */
        const val MOTION_EVERY = 10
    }
}

/** Counters for the diagnostics export (D-048). */
class DistanceStats(private val keep: Int = 1800) {
    private var frames = 0L
    private var detectorSizes = 0L
    private var motionSizes = 0L
    private val focusOutcomes = HashMap<String, Long>()
    private val rel = ArrayDeque<Double>()
    private val depth = ArrayDeque<Double>()
    private var lastFocal: FocalPx? = null

    @Synchronized fun size(detector: Boolean) { if (detector) detectorSizes++ else motionSizes++ }
    @Synchronized fun focus(reason: String) { focusOutcomes.merge(reason, 1L, Long::plus) }
    @Synchronized fun onFrame(f: DistanceFrame) {
        frames++
        lastFocal = f.focal ?: lastFocal
        for (t in f.tracks.values) if (t.shown) {
            rel.addLast(t.sigmaM / t.depthM); depth.addLast(t.rangeM)
            while (rel.size > keep) rel.removeFirst()
            while (depth.size > keep) depth.removeFirst()
        }
    }

    @Synchronized fun summary() = DistanceSummary(frames, detectorSizes, motionSizes, focusOutcomes.toMap(), SummaryStat.of(depth.toList()),
        SummaryStat.of(rel.toList()), lastFocal)
}

@Serializable
data class DistanceSummary(
    val frames: Long,
    /** Size-prior measurements from detector boxes and from motion boxes. */
    val detectorSizeMeasurements: Long,
    val motionSizeMeasurements: Long,
    /** Focus readings per outcome ("ok", or why not: fixed-focus lens, calibration, moved away …). */
    val focusOutcomes: Map<String, Long>,
    /** Shown distances (m) and their relative σ, over the last track-frames. */
    val rangeM: SummaryStat,
    val relSigma: SummaryStat,
    val lastFocal: FocalPx?,
)
