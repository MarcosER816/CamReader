package com.motionscout.capture

import com.motionscout.detect.AppClass
import com.motionscout.detect.TrackLabel
import com.motionscout.distance.TrackDistance
import com.motionscout.track.PredictedBox
import com.motionscout.track.TrackFrame
import com.motionscout.track.TrackOut
import com.motionscout.track.TrackState
import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

enum class CaptureState { SURVEY, CANDIDATE, ZOOMING, CAPTURING, COOLDOWN }

/** Phase 6 task 1 (D-049): who is captured, and how long each state may last. Times in ns of the frame clock. */
@Serializable
data class AutoCaptureConfig(
    /** A track must have been seen this many times (Phase 4 hits) before it is captured. */
    val minHits: Int = 5,
    /**
     * Only tracks with a class verdict: a detector class or UNKNOWN. UNKNOWN is a verdict (ClassFusion: no detection
     * matched in 12 frames and 2 detection passes) and is captured: MASTER_PROMPT §0.5 and Phase 3 ("still tracked &
     * capturable", "the unknown-mover path must still capture them"). A track with no verdict yet (null) waits; the
     * "unknown" class switch in the settings (on by default) turns unknown movers off (review, D-053).
     */
    val requireLabel: Boolean = true,
    /**
     * Attempts per track (aborted ones count) before it is left alone, at least [retryAfterNs] apart (D-060: 2 at once until
     * then: two failures in a second, and the object never got its photo). Those tried less often go first.
     */
    val maxAttempts: Int = 4,
    val retryAfterNs: Long = 700_000_000L,
    /** Exit times beyond this (s) count as "not leaving" (order: an object leaving sooner goes first, D-058; the exposure plan's "leaving the frame"). */
    val exitHorizonS: Double = 3.0,
    /** D-058: an object about to leave (within [exitHorizonS]) goes before those farther from the centre. */
    val exitOrder: Boolean = true,
    /**
     * CANDIDATE: while the plan is short of the optical maximum, a young track's prediction may still narrow (its
     * velocity settles), so the plan waits for up to this long, unless the object leaves the frame within [settleExitS].
     */
    val candidateTimeoutNs: Long = 600_000_000L,
    val settleExitS: Double = 2.0,
    /** ZOOMING: the zoom must show in the frames' metadata within this time ... */
    val zoomTimeoutNs: Long = 2_000_000_000L,
    /**
     * ... and until it shows, the plan is checked again on every frame (review pass: on the replay a box that grew after
     * planning put the object outside the asked zoom). A fresh plan this much lower than the asked zoom replaces it,
     * at most [maxReplans] times; a fresh plan without zoom cancels it (capture at the current zoom).
     */
    val replanDrop: Double = 0.1,
    val maxReplans: Int = 2,
    /** ... on the lens the zoom sweep saw at that ratio; past this the zoom is taken on whatever lens the HAL chose. */
    val lensWaitNs: Long = 1_000_000_000L,
    /** ... and the track must be seen again in the zoomed frames within this time. */
    val reacquireTimeoutNs: Long = 1_000_000_000L,
    /** CAPTURING: AF on the object first (when the lens can focus), for at most this long. */
    val focusBeforeCapture: Boolean = true,
    val focusTimeoutNs: Long = 800_000_000L,
    /**
     * After a zoom step or lens switch, the target's size (in survey-zoom units) may differ from its size when the plan
     * was made by at most this factor, at entering CAPTURING and at the still. Review pass (D-049): on the replay a track
     * that was re-acquired after the zoom shrank onto fragments of the object and then another object (14×30 → 3×5 px).
     */
    val maxSizeChangeAfterZoom: Double = 2.5,
    /** The still must come within this time of asking. */
    val captureTimeoutNs: Long = 3_000_000_000L,
    /** From asking for the still to its exposure (ms), for the zoom solver (CAPTURE_MODE_MINIMIZE_LATENCY; device check C2). */
    val captureLatencyMs: Double = 150.0,
    /** At the still, the track may have been unseen for at most this many frames. */
    val maxLostAtCapture: Int = 3,
    /** Share of the predicted box that must fall inside the still, else nothing is saved. */
    val minInside: Double = 0.6,
    /** COOLDOWN: back at the survey zoom and at least this long, or this long at most. */
    val cooldownMinNs: Long = 300_000_000L,
    val cooldownTimeoutNs: Long = 2_000_000_000L,
    /** Relative zoom difference that counts as arrived. */
    val zoomTolerance: Double = 0.03,
    /** How long the aim arrow stays after a capture at the survey zoom. */
    val aimShowNs: Long = 1_500_000_000L,
    /** The still's timestamp must be this close to the frames' to be on their clock. */
    val maxClockGapNs: Long = 2_000_000_000L,
    val historyFrames: Int = 150,
    /**
     * Phase 7 (D-050): while the gallery has not decided whether a new track is an object captured before (it needs a
     * few crops of it), CANDIDATE waits up to this long; past it the track is captured unchecked (counted).
     */
    val dedupWaitNs: Long = 1_000_000_000L,
    /**
     * D-060: stills per object, of which the sharpest is saved: while no other object waits, it is not leaving within
     * [burstMinExitS], and the first was asked at most [burstNs] ago.
     */
    val shots: Int = 3,
    val burstNs: Long = 900_000_000L,
    val burstMinExitS: Double = 0.8,
    /** D-060: other waiting objects at least this far inside a still, that a longer lens would not show better, are cut from it too. */
    val shareInside: Double = 0.98,
    /** D-060: how far back (s) the phone's own movement is measured, for speeds in the picture. */
    val driftS: Double = 0.25,
    val zoom: ZoomConfig = ZoomConfig(),
    /** D-054: shutter, ISO and metering for each object's still (Mark's request of 2026-12-21). */
    val exposure: ExposureConfig = ExposureConfig(),
)

/** What the state machine asks of the camera (SurveyCamera on the phone, a fake in the tests). Callbacks: once each, any thread. */
interface CaptureCamera {
    fun setZoom(ratio: Double)
    /**
     * AF (and, D-054, AE metering) on track [trackId] at a point of the analysis frame (0–1, sensor orientation), over a
     * square region [sizeNorm] of the frame wide (the object's box). False: no AF here ([done] is not called).
     */
    fun focus(trackId: Int, xNorm: Double, yNorm: Double, sizeNorm: Double, done: (Boolean) -> Unit): Boolean
    fun takePicture(done: (StillResult) -> Unit)
    /**
     * D-054: what exposure control the camera allows while lens [lensId] (the frame's active physical camera) is in use
     * (null: unknown, nothing is changed).
     */
    fun exposureLimits(lensId: String?): SensorLimits? = null
    /** The still's longer side (px), for the plan's 1-still-pixel blur floor; null: unknown. */
    val stillLongSide: Int? get() = null
    /**
     * D-054: the still's settings for one object ([ExposurePlan.mode] ≠ AUTO), or with null back to the camera's AE.
     * [applied]: once, any thread, when the camera has taken them (true) or refused them (false); not called if never.
     */
    fun setExposure(plan: ExposurePlan?, applied: (Boolean) -> Unit) {}
    /** D-060: the attempt is over: AF and AE stop looking at the object's place (else the survey is exposed for that spot for seconds). */
    fun releaseFocus() {}
}

/**
 * A still as ImageCapture gives it: JPEG bytes, buffer size, rotation to upright, sensor timestamp, and (D-054) the
 * exposure the camera wrote into the JPEG's own EXIF (null: none there).
 */
class Still(val jpeg: ByteArray, val width: Int, val height: Int, val rotationDegrees: Int, val timestampNs: Long, val camera: StillExposure? = null)

/** The still's exposure as the camera recorded it (ExposureTime in ns, FNumber, ISO); null fields: not recorded. */
@Serializable
data class StillExposure(val exposureTimeNs: Long?, val fNumber: Double?, val iso: Int?)

sealed interface StillResult {
    class Ok(val still: Still) : StillResult
    class Failed(val reason: String) : StillResult
}

/** One analysed frame, as the state machine sees it. */
class CaptureFrame(
    val tracks: TrackFrame,
    val zoom: Double?,
    val lensId: String?,
    val focalLengthMm: Double?,
    val rotationDegrees: Int,
    val labels: Map<Int, TrackLabel> = emptyMap(),
    val distances: Map<Int, TrackDistance> = emptyMap(),
    /** The frame's exposure (ns), ISO and CONTROL_AE_STATE from its capture result (null: not known). */
    val exposureNs: Long? = null,
    val iso: Int? = null,
    val aeState: Int? = null,
    /** D-060: the camera's motion: the last frame's picture → this one (row-major 3×3, work px); null: unknown or restarted. */
    val camera: DoubleArray? = null,
) {
    val timestampNs get() = tracks.timestampNs
}

/** A still to crop and save, with everything the sidecar needs (built in the state machine, saved elsewhere). */
class CaptureJob(
    val still: Still,
    val trackId: Int,
    val frame: CaptureFrame,
    val track: TrackOut,
    /** The object's box in the still's buffer (px). */
    val boxInStill: RectD,
    val predictedMs: Double,
    val predictSigmaPx: Double,
    val clockMismatch: Boolean,
    val plan: ZoomPlan?,
    val stateMs: Map<String, Double>,
    val aimed: Boolean,
    /** The track's last label and distance during the attempt (review pass: the still's frame may lack them). */
    val lastLabel: TrackLabel? = null,
    val lastDistance: TrackDistance? = null,
    /** D-054: the settings planned for this object's still (null: none planned). */
    val exposure: ExposurePlan? = null,
    /** D-060: the other stills of this attempt with the object in them, for the saver to pick the sharpest. */
    val others: List<CaptureJob> = emptyList(),
    /** D-060: cut from a still taken for another object, which saves the full picture. */
    val sharedStill: Boolean = false,
    /** D-060: photographed together with [track]: a rider's bicycle, the person who pushes one. */
    val with: TrackOut? = null,
    /** Which of how many stills this is, and how sharp the object is in each (set by the saver). */
    val shot: Int = 0,
    val sharpness: List<Double> = emptyList(),
) {
    /** This still as the one to save, chosen by [sharpness]. */
    fun chosen(shot: Int, sharpness: List<Double>) = CaptureJob(still, trackId, frame, track, boxInStill, predictedMs, predictSigmaPx, clockMismatch, plan, stateMs, aimed, lastLabel, lastDistance,
        exposure, emptyList(), sharedStill, with, shot, sharpness)

    val label: TrackLabel? get() = frame.labels[trackId] ?: lastLabel
    val distance: TrackDistance? get() = frame.distances[trackId] ?: lastDistance
}

/** For the HUD and overlay. [aimX], [aimY]: the aim arrow (analysis frame, sensor orientation), while shown. */
@Serializable
data class CaptureStatus(
    val state: CaptureState = CaptureState.SURVEY,
    val enabled: Boolean = false,
    val targetId: Int? = null,
    val zoomAsked: Double? = null,
    val aimX: Double? = null,
    val aimY: Double? = null,
    val captured: Int = 0,
    val note: String? = null,
    /** Tracks captured this session (this session's tracks; Phase 7's SeenGallery adds objects seen again under a new id: [dedup]). */
    val capturedIds: Set<Int> = emptySet(),
)

@Serializable
data class CaptureSummary(
    val attempts: Int,
    val captures: Int,
    val aborts: Map<String, Int>,
    val aimed: Int,
    /** Captures where the HAL kept another lens than the zoom sweep's for that ratio (after lensWaitNs). */
    val lensFallbacks: Int,
    /** Callbacks that came after their attempt had ended (timeouts). */
    val lateCallbacks: Int,
    /** AF before the still: "locked" / "not locked" answers, and the times it took longer than focusTimeout. */
    val focus: Map<String, Int>,
    val focusTimeouts: Int,
    /** The last plans: zoom asked and what limited it. */
    val recentPlans: List<ZoomPlan>,
    /** Median time per state over completed attempts (ms). */
    val stateMedianMs: Map<String, Double>,
    /** Still timestamp − timestamp of the frame that asked for it (ms; includes the analysis pipeline's delay). */
    val stillDelayMedianMs: Double?,
    /** Zoom requests lowered while waiting for the zoom (the object no longer fitted the first plan). */
    val replans: Int = 0,
    /** Attempts that went on before the gallery could compare the track (no appearance within dedupWaitNs, Phase 7). */
    val dedupUnchecked: Int = 0,
    /** D-054: the exposure plans by mode and reason ("MANUAL motion", "AUTO AE shutter sharp enough", …). */
    val exposurePlans: Map<String, Int> = emptyMap(),
    /**
     * Stills taken after applyWait with neither the camera's answer nor frames showing the planned exposure; plans made
     * while AE was still searching (after aeSettle); settings the camera refused (the still then went with AE's).
     */
    val exposureNotSeen: Int = 0,
    val aeNotSettled: Int = 0,
    val exposureRefused: Int = 0,
    /** D-057: targets followed to the whole object they turned out to be a part of. */
    val retargeted: Int = 0,
    /** D-060: stills taken; photos cut from a still taken for another object; zooms not made as they would not have changed the lens; person and bicycle photographed together. */
    val stills: Int = 0,
    val fromSameStill: Int = 0,
    val sameLensZoomsSkipped: Int = 0,
    val together: Int = 0,
)

/**
 * Phase 6 task 1 (D-049): SURVEY → CANDIDATE → ZOOMING → CAPTURING → COOLDOWN → SURVEY, every state with a timeout.
 *  - SURVEY: the next new object: a confirmed track seen now, with [AutoCaptureConfig.minHits], a class, not captured
 *    (the in-memory gallery; Phase 7 replaces it), attempts left. Priority (D-056, Mark: "Every object should be
 *    photographed once at the start when it appears", "Farthest to the center first"; D-058): the one about to leave
 *    the frame first (within [AutoCaptureConfig.exitHorizonS]), then the one farthest from its centre (labelled objects
 *    before unknown movers, D-053).
 *  - CANDIDATE: waits (≤ candidateTimeout) for the prediction to settle, then [ZoomSolver] on the boxes predicted at the
 *    zoomed frame's arrival and at the still. Too far off-centre for any zoom: the aim arrow, capture at survey zoom.
 *  - ZOOMING: until the frames show the zoom (on the expected lens), and the track is seen again (Phase 6 task 3).
 *  - CAPTURING: AF on the object if the lens can focus (≤ focusTimeout), then up to three stills (≤ captureTimeout each,
 *    D-060) while nobody else waits; the sharpest is saved. The box at a still's time lies between the analysed frames
 *    around it, mapped into the still ([StillMapping]); a track lost there, or a box mostly outside, saves nothing.
 *    Other waiting objects in the same still that a longer lens would not show better are cut from it too.
 *  - COOLDOWN: back to the survey zoom.
 * Driven by [onFrame] (motion thread); camera callbacks may come on any thread: everything is synchronised, and a
 * callback from an attempt that has ended (token) is ignored.
 */
/**
 * Phase 9 (D-052): what the user lets auto-capture take: [allow] by class and region (an object without a label yet
 * comes with nulls), objects whose box's shorter side is at least [minObjectPx] px of a [REFERENCE_WIDTH]-px-wide frame,
 * and zooms up to [maxZoom] (null: the optical maximum).
 */
class CaptureFilter(
    val allow: (AppClass?, com.motionscout.detect.Region?) -> Boolean = { _, _ -> true },
    val minObjectPx: Int = 0,
    val maxZoom: Double? = null,
) {
    companion object { const val REFERENCE_WIDTH = 1280 }
}

class AutoCapture(
    private val camera: CaptureCamera,
    val surveyZoom: Double,
    val opticalMax: Double,
    /** Asking for a zoom → first zoomed frame (ms): the probe's lens-switch latency (D-005). */
    val zoomLatencyMs: Double,
    /** Width / height of the sensor's crop region in sensor orientation (4:3); turned upright with each frame's rotation. */
    val sensorAspect: Double,
    val cfg: AutoCaptureConfig = AutoCaptureConfig(),
    /** The lens the zoom sweep saw at a zoom ratio (null: unknown, any lens will do). */
    private val expectedLens: (Double) -> String? = { null },
    /** Every state change (diagnostics, tests): from, to. */
    private val onTransition: (CaptureState, CaptureState) -> Unit = { _, _ -> },
    /** Receives each capture; called under the lock: hand it to another thread. */
    private val sink: (CaptureJob) -> Unit,
) {
    @Volatile var status = CaptureStatus(); private set
    var enabled = false; private set
    private var state = CaptureState.SURVEY
    private var enteredNs = 0L
    private var lastNow = 0L
    private var token = 0
    private var target: Int? = null
    private var plan: ZoomPlan? = null
    private var zoomAsked: Double? = null
    private var arrivedNs: Long? = null
    private var lensFallback = false
    private var replans = 0
    private var uncheckedCounted = false
    /** When planning began: after the gallery's answer or its wait (Phase 7 review: the wait used up the planning time). */
    private var planFromNs: Long? = null
    /** Phase 7 (D-050): the SeenGallery; tracks it knows as captured before are not attempted. */
    @Volatile var dedup: com.motionscout.gallery.DedupCheck? = null
    /**
     * Phase 8 (D-051): why no new attempt may start (for example "storage full"); null: none. An attempt under way
     * finishes (its photo is small next to the stop margin).
     */
    @Volatile var hold: String? = null
    /** Phase 9 (D-052): the user's capture settings (classes per region, smallest object, zoom cap). */
    @Volatile var filter: CaptureFilter = CaptureFilter()
    /** The highest zoom a plan may ask for: the optical maximum, or the user's cap (never below the survey zoom). */
    val zoomMax: Double get() = filter.maxZoom?.coerceIn(surveyZoom, opticalMax) ?: opticalMax
    /** The target's √(w·h) at [planZoom], refreshed while the frames are at the plan's zoom. */
    private var planSize: Double? = null
    private var planZoom: Double? = null
    /** Whether [planSize] is of the whole object (a detection's box) or of a moving region: only like is compared with like. */
    private var planWhole = false
    private var lastLabel: TrackLabel? = null
    private var lastDistance: TrackDistance? = null
    private var focusing = false
    private var focusAskedNs = 0L
    /** D-054: after AF, waiting for AE (metered on the object) to settle; then waiting for the planned settings. */
    private var settling = false
    private var settleFromNs = 0L
    private var exposing = false
    private var exposeAskedNs = 0L
    private var exposurePlan: ExposurePlan? = null
    private var exposureSet = false
    private var exposureApplied = false
    private var stillAsked = false
    private var stillAskedNs = 0L
    private var aimed = false
    private var aimUntilNs = Long.MIN_VALUE
    private var aim: Pair<Double, Double>? = null
    private var note: String? = null
    private val stateMs = LinkedHashMap<String, Double>()
    private val history = ArrayDeque<CaptureFrame>()
    private val captured = LinkedHashSet<Int>()
    /** D-057: earlier ids of the current target (parts of its object it was followed from); captured with it. */
    private val partsOfTarget = HashSet<Int>()
    private val attemptsBy = HashMap<Int, Int>()
    /** When a failed target may be tried again (frame time). */
    private val retryAt = HashMap<Int, Long>()
    /** D-060: the stills of this attempt, and when the first was asked for. */
    private val shots = ArrayList<Still>()
    private var burstFromNs = 0L
    private var focusAsked = false
    private val stats = Stats()

    @Synchronized fun setEnabled(on: Boolean) {
        enabled = on
        if (!on && state != CaptureState.SURVEY && state != CaptureState.COOLDOWN) abort("turned off")
        publish()
    }

    /** Session reset: forget the captured tracks. */
    @Synchronized fun clearCaptured() { captured.clear(); attemptsBy.clear(); retryAt.clear(); publish() }
    @Synchronized fun isCaptured(id: Int) = id in captured
    @Synchronized fun summary(): CaptureSummary = stats.summary()

    @Synchronized fun onFrame(f: CaptureFrame) {
        val now = f.timestampNs
        lastNow = now
        history.addLast(f)
        while (history.size > cfg.historyFrames) history.removeFirst()
        // D-057: the target became a moving part of a bigger track's object (a foot under a person's box): follow the whole
        target?.let { id ->
            val whole = f.tracks.tracks.firstOrNull { it.id == id }?.partOf ?: -1
            if (whole >= 0 && f.tracks.tracks.any { it.id == whole && it.state != TrackState.TENTATIVE }) {
                partsOfTarget += id; target = whole; stats.retargeted++; note = "#$id is part of #$whole"
                planSize = null; planZoom = null // the plan's size was the part's
            }
        }
        // D-060: the target is a bicycle and its rider has come into view (or got a name): the photo is the person's, with it
        track(f)?.takeIf { f.labels[it.id]?.cls == AppClass.BICYCLE || f.labels[it.id]?.cls == AppClass.MOTORCYCLE }?.let { b ->
            companion(f, b)?.takeIf { it.id !in captured }?.let { rider -> partsOfTarget += b.id; target = rider.id; planSize = null; planZoom = null; note = "#${b.id} is ridden by #${rider.id}" }
        }
        target?.let { id -> f.labels[id]?.let { lastLabel = it }; f.distances[id]?.let { lastDistance = it } }
        when (state) {
            CaptureState.SURVEY -> if (enabled && hold == null) pick(f)?.let { t ->
                token++; target = t.id; partsOfTarget.clear(); plan = null; zoomAsked = null; arrivedNs = null; lensFallback = false; replans = 0; planSize = null; planZoom = null; uncheckedCounted = false; planFromNs = null
                lastLabel = f.labels[t.id]; lastDistance = f.distances[t.id]
                focusing = false; stillAsked = false; aimed = false; stateMs.clear(); note = "new #${t.id}"
                settling = false; exposing = false; exposurePlan = null
                shots.clear(); focusAsked = false
                attemptsBy.merge(t.id, 1, Int::plus); stats.attempts++
                go(CaptureState.CANDIDATE, now)
                candidate(f, now)
            }
            CaptureState.CANDIDATE -> candidate(f, now)
            CaptureState.ZOOMING -> zooming(f, now)
            CaptureState.CAPTURING -> capturing(now)
            CaptureState.COOLDOWN -> cooldown(f, now)
        }
        publish()
    }

    private fun candidate(f: CaptureFrame, now: Long) {
        val t = track(f) ?: return abort("lost before zooming")
        val waited = now - enteredNs
        when (dedup?.status(t.id)) {
            com.motionscout.gallery.DedupStatus.CAPTURED_BEFORE -> return abort("captured before")
            com.motionscout.gallery.DedupStatus.PENDING -> if (waited < cfg.dedupWaitNs) return else if (!uncheckedCounted) { uncheckedCounted = true; stats.dedupUnchecked++ }
            else -> {}
        }
        // Review (Phase 7): the planning timeout and the settle wait count from here, not from entering CANDIDATE; with
        // the 1 s gallery wait in front, one unseen frame aborted at once ("not seen while planning" in the replay).
        val planning = now - (planFromNs ?: now.also { planFromNs = it })
        if (!t.seen) { if (planning > cfg.candidateTimeoutNs) abort("not seen while planning"); return }
        val boxes = listOf(zoomLatencyMs, zoomLatencyMs + cfg.captureLatencyMs).mapNotNull { predicted(f, t, it) }
        if (boxes.isEmpty()) return abort("no prediction")
        val zMax = zoomMax
        val p = ZoomSolver.solve(boxes, f.tracks.width, f.tracks.height, f.zoom ?: surveyZoom, surveyZoom, zMax, cfg.zoom)
        val zooms = p.zooms && longerLens(p.zoom, f)
        // Short of the zoom limit with time to spare: wait a frame, the prediction may narrow. D-060: only if a sure
        // prediction would give more (an object far off-centre used to wait 0.6 s for nothing).
        val best = ZoomSolver.solve(boxes, f.tracks.width, f.tracks.height, f.zoom ?: surveyZoom, surveyZoom, zMax, cfg.zoom.copy(sigmas = 0.0))
        val worthWaiting = best.zooms && longerLens(best.zoom, f) && (!zooms || best.zoom >= p.zoom * (1 + cfg.replanDrop))
        if (worthWaiting && planning < cfg.candidateTimeoutNs && exitTime(f, t) > cfg.settleExitS) return
        plan = p; stats.plan(p); noteSize(t, p.fromZoom)
        if (p.zooms && !zooms) stats.sameLens++
        if (zooms) {
            zoomAsked = p.zoom
            camera.setZoom(p.zoom)
            note = String.format(java.util.Locale.US, "zoom %.2f× (%s)", p.zoom, p.limit)
            go(CaptureState.ZOOMING, now)
        } else {
            if (p.aimX != null && p.aimY != null) { aim = p.aimX to p.aimY; aimUntilNs = now + cfg.aimShowNs; aimed = true; stats.aimed++ }
            note = if (aimed) "too far off-centre to zoom: capturing at survey zoom" else "no zoom gain: capturing as it is"
            enterCapturing(f, t, now)
        }
    }

    private fun zooming(f: CaptureFrame, now: Long) {
        val t = track(f) ?: return abort("lost mid-zoom")
        val asked = zoomAsked ?: return abort("no zoom asked")
        val z = f.zoom
        val zoomOk = z != null && abs(z - asked) / asked <= cfg.zoomTolerance
        val want = expectedLens(asked)
        val lensOk = want == null || f.lensId == null || f.lensId == want
        val waited = now - enteredNs
        if (!zoomOk || (!lensOk && waited <= cfg.lensWaitNs)) {
            if (waited > cfg.zoomTimeoutNs) return abort(if (!zoomOk) "zoom did not arrive" else "lens did not switch")
            if (!zoomOk) {
                val p0 = plan
                if (t.seen && p0 != null && z != null && abs(z - p0.fromZoom) / p0.fromZoom <= cfg.zoomTolerance) noteSize(t, z)
                replan(f, t, asked, waited)
            }
            return
        }
        if (!lensOk) lensFallback = true
        val arrived = arrivedNs ?: now.also { arrivedNs = it }
        if (!t.seen || t.state == TrackState.TENTATIVE) {
            if (now - arrived > cfg.reacquireTimeoutNs) abort("not seen again after zooming")
            return
        }
        if (!sizeOk(t, z)) return abort("size changed after zooming")
        enterCapturing(f, t, now)
    }

    /**
     * Still at the zoom the plan started from: does the asked zoom still hold the object when it arrives? The boxes are
     * predicted from this frame to the zoom's remaining latency and the still.
     */
    private fun replan(f: CaptureFrame, t: TrackOut, asked: Double, waitedNs: Long) {
        val p0 = plan ?: return
        val z = f.zoom ?: return
        if (!t.seen || replans >= cfg.maxReplans || abs(z - p0.fromZoom) / p0.fromZoom > cfg.zoomTolerance) return
        val left = max(0.0, zoomLatencyMs - waitedNs / 1e6)
        val boxes = listOf(left, left + cfg.captureLatencyMs).mapNotNull { predicted(f, t, it) }
        if (boxes.isEmpty()) return
        val p = ZoomSolver.solve(boxes, f.tracks.width, f.tracks.height, z, surveyZoom, zoomMax, cfg.zoom)
        if (p.zoom >= asked * (1 - cfg.replanDrop)) return
        replans++; stats.replans++
        val next = if (p.zooms && longerLens(p.zoom, f)) p.zoom else z // D-060: no zoom left that changes the lens: stay
        plan = p; stats.plan(p); zoomAsked = next
        camera.setZoom(next)
        note = String.format(java.util.Locale.US, "re-plan %.2f× → %.2f× (%s)", asked, next, p.limit)
        if (!p.zooms && p.aimX != null && p.aimY != null) { aim = p.aimX to p.aimY; aimUntilNs = lastNow + cfg.aimShowNs; aimed = true; stats.aimed++ }
    }

    private fun noteSize(t: TrackOut, zoom: Double) { planSize = sqrt(max(t.w * t.h, 1e-9)); planZoom = zoom; planWhole = t.whole }

    /** [t]'s size against the plan's, scaled by the zoom since (true when there is nothing to compare). */
    private fun sizeOk(t: TrackOut, zoom: Double?): Boolean {
        val s0 = planSize ?: return true
        if (t.whole != planWhole) return true // a foot's box against the person's says nothing (D-060: it aborted good attempts)
        val z0 = planZoom ?: return true
        if (zoom == null || abs(zoom - z0) / z0 <= cfg.zoomTolerance) return true
        val r = sqrt(max(t.w * t.h, 1e-9)) / (s0 * zoom / z0)
        return r <= cfg.maxSizeChangeAfterZoom && r >= 1 / cfg.maxSizeChangeAfterZoom
    }

    private fun enterCapturing(f: CaptureFrame, t: TrackOut, now: Long) {
        go(CaptureState.CAPTURING, now)
        focusing = false; stillAsked = false; settling = false; exposing = false; exposurePlan = null
        if (cfg.focusBeforeCapture) {
            val tok = token
            focusAskedNs = now
            // D-054: the AF / AE region is the object's box (a 10 % square took the background around small objects)
            val size = (1.2 * max(t.w / f.tracks.width, t.h / f.tracks.height)).coerceIn(0.04, 0.5)
            focusAsked = true
            focusing = camera.focus(t.id, (t.cx / f.tracks.width).coerceIn(0.0, 1.0), (t.cy / f.tracks.height).coerceIn(0.0, 1.0), size) { ok -> onFocus(tok, ok) }
        }
        if (!focusing && !stillAsked && state == CaptureState.CAPTURING) afterFocus(now)
    }

    private fun capturing(now: Long) {
        if (!stillAsked) {
            if (focusing && now - focusAskedNs <= cfg.focusTimeoutNs) return
            if (focusing) { stats.focusTimeouts++; focusing = false; afterFocus(now); return }
            when {
                settling -> settle(now)
                exposing -> waitExposure(now)
            }
        } else if (now - stillAskedNs > cfg.captureTimeoutNs) { if (shots.isNotEmpty()) finish() else abort("no still within ${cfg.captureTimeoutNs / 1_000_000} ms") }
    }

    @Synchronized private fun onFocus(tok: Int, ok: Boolean) {
        if (tok != token || state != CaptureState.CAPTURING || stillAsked || !focusing) { if (tok != token) stats.late++; return }
        stats.focus(ok)
        focusing = false
        afterFocus(lastNow)
        publish()
    }

    /**
     * D-054: after AF, the still's settings for this object. AE meters on the object's box (set with the AF region); if
     * the newest frame says AE is still searching, wait up to [ExposureConfig.aeSettleNs]. Then [ExposurePlanner]: a
     * shutter short enough for the object's speed, the ISO raised to keep the brightness. Without exposure control or
     * a plan, the still is asked at once (as before).
     */
    private fun afterFocus(now: Long) {
        val ec = cfg.exposure
        if (!ec.enabled || camera.exposureLimits(history.lastOrNull()?.lensId) == null) return requestStill(now)
        settling = true; settleFromNs = now
        settle(now)
    }

    private fun settle(now: Long) {
        val f = history.lastOrNull() ?: return requestStill(now)
        if (f.aeState == AE_STATE_SEARCHING && now - settleFromNs <= cfg.exposure.aeSettleNs) return
        if (f.aeState == AE_STATE_SEARCHING) stats.aeNotSettled++
        settling = false
        val p = planExposure(f) ?: return requestStill(now)
        exposurePlan = p
        stats.exposurePlans.merge("${p.mode} ${p.reason}", 1, Int::plus)
        note = "#$target ${p.describe()}"
        if (p.mode == ExposureMode.AUTO) return requestStill(now)
        exposing = true; exposeAskedNs = now; exposureApplied = false; exposureSet = true
        val tok = token
        camera.setExposure(p) { ok -> onExposureApplied(tok, ok) }
    }

    /**
     * The camera has the settings. MANUAL: the still goes now (the still request is built after this and carries them;
     * whether the sensor applies them on that very frame is checked on the phone with the still's own EXIF, C8).
     * SHUTTER_PRIORITY: AE still has to pick the ISO for the new shutter: [waitExposure] waits for the frames.
     * Refused: the still goes now, with AE's exposure.
     */
    @Synchronized private fun onExposureApplied(tok: Int, ok: Boolean) {
        if (tok != token || state != CaptureState.CAPTURING || stillAsked || !exposing) { if (tok != token) stats.late++; return }
        if (!ok) stats.exposureRefused++
        exposureApplied = true
        val p = exposurePlan
        if (!ok || p?.mode == ExposureMode.MANUAL) { exposing = false; requestStill(lastNow) }
        publish()
    }

    /**
     * Waiting for the settings: the camera's answer ([onExposureApplied]) or frames that show them (exposure within the
     * tolerance; MANUAL: ISO too; SHUTTER_PRIORITY: AE no longer searching). After [ExposureConfig.applyWaitNs] the still
     * goes anyway (counted).
     */
    private fun waitExposure(now: Long) {
        val p = exposurePlan ?: return requestStill(now)
        val f = history.lastOrNull()
        fun near(a: Long?, b: Long?) = a != null && b != null && abs(a - b) <= cfg.exposure.applyTolerance * b
        val shown = f != null && near(f.exposureNs, p.exposureNs) && when (p.mode) {
            ExposureMode.MANUAL -> near(f.iso?.toLong(), p.iso?.toLong())
            else -> f.aeState != AE_STATE_SEARCHING
        }
        if (!shown && now - exposeAskedNs <= cfg.exposure.applyWaitNs) return
        if (!shown) stats.exposureNotSeen++
        exposing = false
        requestStill(now)
    }

    /** The plan for the target on frame [f]; null when the target is not in it. */
    private fun planExposure(f: CaptureFrame): ExposurePlan? {
        val t = track(f) ?: return null
        val w = f.tracks.width; val h = f.tracks.height
        // an object about to leave the frame gets no wait for new settings: the still at once, with AE's
        val te = exitTime(f, t)
        val crop = max(t.w, t.h) * (1 + 2 * CROP_MARGIN)
        val scale = camera.stillLongSide?.let { it.toDouble() / max(w, h) }
        // D-060: what blurs is the motion in the picture: its own and the phone's (a person followed with the phone stands still in it)
        val d = drift(f, t.cx, t.cy)
        val p = ExposurePlanner.plan(hypot(t.vx + d[0], t.vy + d[1]), crop, scale, f.exposureNs, f.iso, camera.exposureLimits(f.lensId), cfg.exposure)
        return if (p.mode != ExposureMode.AUTO && te < cfg.exposure.minExitS) p.copy(mode = ExposureMode.AUTO, exposureNs = null, iso = null, planBlurPx = p.aeBlurPx, reason = "leaving the frame")
        else p
    }

    private fun requestStill(now: Long) {
        stillAsked = true; stillAskedNs = now; stats.stills++
        if (shots.isEmpty()) burstFromNs = now
        val tok = token
        camera.takePicture { r -> onStill(tok, r) }
    }

    @Synchronized private fun onStill(tok: Int, r: StillResult) {
        if (tok != token || state != CaptureState.CAPTURING) { stats.late++; return }
        when (r) {
            is StillResult.Failed -> if (shots.isNotEmpty()) finish() else abort("still failed: ${r.reason}")
            is StillResult.Ok -> { shots += r.still; stats.stillDelay((r.still.timestampNs - stillAskedNs) / 1e6); if (another()) requestStill(lastNow) else finish() }
        }
        publish()
    }

    /** D-060: one more still of this object? Not when others wait, when it is leaving, or out of sight. */
    private fun another(): Boolean {
        if (shots.size >= cfg.shots || lastNow - burstFromNs > cfg.burstNs) return false
        val f = history.lastOrNull() ?: return false
        val t = track(f) ?: return false
        return t.seen && exitTime(f, t) > cfg.burstMinExitS && waiting(f).none { it.id != t.id }
    }

    /** Where an object is in a still: the job without the attempt's own data, or why there is none. */
    private class Placed(val frame: CaptureFrame, val track: TrackOut, val with: TrackOut?, val box: RectD, val dtMs: Double, val sigmaPx: Double, val clockOk: Boolean, val inside: Double)

    /**
     * The object [id] at the moment of still [s]. The still's time lies between two analysed frames: its box is taken between
     * the two (D-060; when the later one is not there yet, or lost it, predicted from the earlier one). Off the frames'
     * clock: the newest frame.
     */
    private fun place(id: Int, s: Still, why: (String) -> Unit = {}): Placed? {
        if (history.isEmpty()) { why("no frames"); return null }
        // Review of D-060: against the kept frames' whole span, not the newest frame alone: the first still of a burst may be
        // seconds old by the time the last one arrives (or fails to), and is still on the frames' clock.
        val clockOk = s.timestampNs >= history.first().timestampNs - cfg.maxClockGapNs && s.timestampNs <= history.last().timestampNs + cfg.maxClockGapNs
        val i = if (clockOk) history.indexOfLast { it.timestampNs <= s.timestampNs }.coerceAtLeast(0) else history.size - 1
        val fr = history[i]
        val t = fr.tracks.tracks.firstOrNull { it.id == id }
        if (t == null || t.state == TrackState.TENTATIVE || (if (t.whole) !t.seen else t.lostFrames > cfg.maxLostAtCapture)) { why("lost at the still"); return null }
        if (id == target && !sizeOk(t, fr.zoom)) { why("size changed after zooming"); return null }
        val dtMs = if (clockOk) max(0.0, (s.timestampNs - fr.timestampNs) / 1e6) else 0.0
        val pb = predicted(fr, t, dtMs, together = false) ?: run { why("no prediction at the still"); return null }
        fun rect(b: PredictedBox) = RectD(b.cx - b.w / 2, b.cy - b.h / 2, b.cx + b.w / 2, b.cy + b.h / 2)
        val next = if (clockOk && s.timestampNs > fr.timestampNs) history.getOrNull(i + 1) else null
        fun at(o: TrackOut, p: PredictedBox): RectD {
            val n = next?.takeIf { it.zoom == null || fr.zoom == null || abs(it.zoom - fr.zoom) / fr.zoom <= cfg.zoomTolerance }?.tracks?.tracks?.firstOrNull { it.id == o.id && it.state != TrackState.TENTATIVE && it.seen && it.whole == o.whole }
            if (n == null || !o.seen) return rect(p)
            val q = (s.timestampNs - fr.timestampNs).toDouble() / (next.timestampNs - fr.timestampNs)
            fun mix(a: Double, b: Double) = a + (b - a) * q
            return RectD(mix(o.x, n.x), mix(o.y, n.y), mix(o.x + o.w, n.x + n.w), mix(o.y + o.h, n.y + n.h))
        }
        var r = at(t, pb)
        val with = companion(fr, t)
        if (with != null) predicted(fr, with, dtMs, together = false)?.let { r = union(r, at(with, it)) }
        val zoom = fr.zoom ?: zoomAsked ?: surveyZoom
        // The still is taken with the frames' crop region (same zoom request): only aspect, size and rotation differ.
        val from = StreamGeom(fr.tracks.width, fr.tracks.height, fr.rotationDegrees, zoom)
        val to = StreamGeom(s.width, s.height, s.rotationDegrees, zoom)
        val uprightAspect = CaptureOutputs.uprightAspect(sensorAspect, fr.rotationDegrees)
        val box = StillMapping.map(r, from, to, uprightAspect)
        val inside = box.intersect(RectD(0.0, 0.0, s.width.toDouble(), s.height.toDouble())).area() / max(box.area(), 1e-9)
        if (inside < cfg.minInside) { why("left the frame"); return null }
        val pxScale = StillMapping.unitsPerPx(from, uprightAspect) / StillMapping.unitsPerPx(to, uprightAspect)
        return Placed(fr, t, with, box, dtMs, hypot(pb.sigmaX, pb.sigmaY) * pxScale, clockOk, inside)
    }

    private fun union(a: RectD, b: RectD) = RectD(min(a.left, b.left), min(a.top, b.top), max(a.right, b.right), max(a.bottom, b.bottom))

    /** The stills are in: the object's photo (the sharpest is picked when saving), and those of others in the same stills. */
    private fun finish() {
        val id = target ?: return abort("no target")
        var reason = "no still"
        val mine = shots.mapNotNull { s -> place(id, s) { reason = it }?.let { s to it } }
        if (mine.isEmpty()) return abort(reason)
        if (lensFallback) stats.lensFallbacks++
        go(CaptureState.CAPTURING, lastNow) // close the CAPTURING time for the sidecar
        fun job(id: Int, s: Still, p: Placed, main: Boolean) = CaptureJob(s, id, p.frame, p.track, p.box, p.dtMs, p.sigmaPx, !p.clockOk, if (main) plan else null, LinkedHashMap(stateMs), main && aimed,
            if (main) lastLabel else null, if (main) lastDistance else null, exposurePlan, sharedStill = !main, with = p.with)
        fun emit(id: Int, l: List<Pair<Still, Placed>>, main: Boolean) {
            val jobs = l.map { (s, p) -> job(id, s, p, main) }
            val first = jobs.first()
            captured += id; first.with?.let { captured += it.id; stats.together++ }
            stats.captures++
            sink(CaptureJob(first.still, id, first.frame, first.track, first.boxInStill, first.predictedMs, first.predictSigmaPx, first.clockMismatch, first.plan, first.stateMs, first.aimed, first.lastLabel, first.lastDistance,
                first.exposure, jobs.drop(1), first.sharedStill, first.with))
        }
        captured += partsOfTarget
        note = "captured #$id"
        emit(id, mine, true)
        // D-060: at the survey zoom the still shows everything: others that wait and that no longer lens would show better
        val f = history.last()
        val atSurvey = zoomAsked == null || abs((f.zoom ?: surveyZoom) - surveyZoom) / surveyZoom <= cfg.zoomTolerance
        // a bicycle whose rider is known: the rider's photo, with the bicycle, as in [pick]
        val others = waiting(f).map { o -> if (f.labels[o.id]?.cls == AppClass.PERSON) o else companion(f, o)?.takeIf { it.id !in captured } ?: o }.distinctBy { it.id }
        if (atSurvey) for (o in others) {
            if (o.id in captured || dedup?.status(o.id) == com.motionscout.gallery.DedupStatus.PENDING) continue
            val boxes = listOf(zoomLatencyMs, zoomLatencyMs + cfg.captureLatencyMs).mapNotNull { predicted(f, o, it) }
            if (boxes.isNotEmpty() && ZoomSolver.solve(boxes, f.tracks.width, f.tracks.height, f.zoom ?: surveyZoom, surveyZoom, zoomMax, cfg.zoom).let { it.zooms && longerLens(it.zoom, f) }) continue
            val theirs = shots.mapNotNull { s -> place(o.id, s)?.takeIf { it.inside >= cfg.shareInside }?.let { s to it } }
            if (theirs.isNotEmpty()) { stats.fromSameStill++; emit(o.id, theirs, false) }
        }
        toCooldown()
    }

    private fun cooldown(f: CaptureFrame, now: Long) {
        val back = zoomAsked == null || (f.zoom != null && abs(f.zoom - surveyZoom) / surveyZoom <= cfg.zoomTolerance)
        val waited = now - enteredNs
        // D-060: nothing to go back from (no zoom, no exposure set): the next object at once
        val least = if (zoomAsked == null && exposurePlan?.exposureNs == null) 0L else cfg.cooldownMinNs
        if ((back && waited >= least) || waited > cfg.cooldownTimeoutNs) {
            if (!back) stats.abort("zoom did not return")
            go(CaptureState.SURVEY, now)
            stats.finished(stateMs)
            target = null; plan = null; zoomAsked = null
        }
    }

    private fun abort(reason: String) {
        stats.abort(reason)
        note = "abort #${target ?: "-"}: $reason"
        target?.let { retryAt[it] = lastNow + cfg.retryAfterNs }
        toCooldown()
    }

    private fun toCooldown() {
        token++ // later callbacks of this attempt are ignored
        settling = false; exposing = false; shots.clear()
        if (focusAsked) { camera.releaseFocus(); focusAsked = false }
        if (exposureSet) { camera.setExposure(null) {}; exposureSet = false } // back to the camera's AE (D-054)
        go(CaptureState.COOLDOWN, lastNow)
        if (zoomAsked != null) camera.setZoom(surveyZoom)
    }

    private fun go(s: CaptureState, now: Long) {
        if (state != CaptureState.SURVEY) stateMs.merge(state.name, max(0.0, (now - enteredNs) / 1e6), Double::plus)
        if (s != state) onTransition(state, s)
        state = s; enteredNs = now
    }

    private fun track(f: CaptureFrame): TrackOut? = target?.let { id -> f.tracks.tracks.firstOrNull { it.id == id && it.state != TrackState.TENTATIVE } }

    /**
     * D-060: a person and the bicycle or motorcycle they ride or push are one thing to photograph: [t]'s other half, if the
     * two overlap and stand on the same ground.
     */
    private fun companion(f: CaptureFrame, t: TrackOut): TrackOut? {
        val c = f.labels[t.id]?.cls ?: return null
        val want = when (c) { AppClass.PERSON -> setOf(AppClass.BICYCLE, AppClass.MOTORCYCLE); AppClass.BICYCLE, AppClass.MOTORCYCLE -> setOf(AppClass.PERSON); else -> return null }
        fun overlap(a: TrackOut, b: TrackOut): Double {
            val ix = min(a.x + a.w, b.x + b.w) - max(a.x, b.x); val iy = min(a.y + a.h, b.y + b.h) - max(a.y, b.y)
            return if (ix <= 0 || iy <= 0) 0.0 else ix * iy / min(a.w * a.h, b.w * b.h)
        }
        return f.tracks.shown.filter { o -> o.id != t.id && o.whole && o.seen && f.labels[o.id]?.cls in want && abs((o.y + o.h) - (t.y + t.h)) <= 0.3 * max(o.h, t.h) && overlap(o, t) >= 0.25 }.maxByOrNull { overlap(it, t) }
    }

    /**
     * D-060: how the phone's own movement shifts the picture at ([x], [y]), px/s, over the last [AutoCaptureConfig.driftS]
     * (hand tremor averages out; turning or walking stays). Tracks carry their speed against the background; what leaves the
     * picture, blurs, or lies elsewhere at the still is the sum of the two.
     */
    private fun drift(f: CaptureFrame, x: Double, y: Double): DoubleArray {
        var dx = 0.0; var dy = 0.0; var t = 0.0
        val i0 = history.indexOfLast { it === f }.takeIf { it >= 0 } ?: return doubleArrayOf(0.0, 0.0)
        for (i in i0 downTo 1) {
            val a = history[i - 1]; val b = history[i]
            val h = b.camera ?: break
            if (a.zoom != null && b.zoom != null && abs(a.zoom - b.zoom) / a.zoom > cfg.zoomTolerance) break
            val w = h[6] * x + h[7] * y + h[8]
            if (abs(w) < 1e-9) break
            dx += (h[0] * x + h[1] * y + h[2]) / w - x; dy += (h[3] * x + h[4] * y + h[5]) / w - y
            t += (b.timestampNs - a.timestampNs) / 1e9
            if (t >= cfg.driftS) break
        }
        return if (t < 0.05) doubleArrayOf(0.0, 0.0) else doubleArrayOf(dx / t, dy / t)
    }

    /** [t]'s box [ms] ms after frame [f] in the picture then: its own motion and the phone's; [together]: with its [companion]. */
    private fun predicted(f: CaptureFrame, t: TrackOut, ms: Double, together: Boolean = true): PredictedBox? {
        val p = f.tracks.predict(t.id, ms) ?: return null
        val d = drift(f, p.cx, p.cy)
        val q = p.copy(cx = p.cx + d[0] * ms / 1000, cy = p.cy + d[1] * ms / 1000)
        val o = (if (together) companion(f, t) else null)?.let { predicted(f, it, ms, together = false) } ?: return q
        val l = min(q.cx - q.w / 2, o.cx - o.w / 2); val r = max(q.cx + q.w / 2, o.cx + o.w / 2)
        val a = min(q.cy - q.h / 2, o.cy - o.h / 2); val b = max(q.cy + q.h / 2, o.cy + o.h / 2)
        return q.copy(cx = (l + r) / 2, cy = (a + b) / 2, w = r - l, h = b - a)
    }

    /**
     * D-060: does zooming to [zoom] switch to another lens than the frame's? On the same lens a zoom only cuts and enlarges
     * the same picture, which the crop does as well, and costs the time and often the object. Unknown lenses: assumed so.
     */
    private fun longerLens(zoom: Double, f: CaptureFrame): Boolean {
        val then = expectedLens(zoom) ?: return true
        val now = f.lensId ?: f.zoom?.let(expectedLens) ?: return true
        return then != now
    }

    /** The objects that may be photographed now, in no order. */
    private fun waiting(f: CaptureFrame): List<TrackOut> {
        val w = f.tracks.width
        val fl = filter
        // Phase 9: the smallest side in px of the reference width (the settings speak of a 1280-wide frame)
        val minSide = fl.minObjectPx.toDouble() * w / CaptureFilter.REFERENCE_WIDTH
        // D-060: a photo of a moving piece (a foot, before the detector named the person) is not a photo of the person: the
        // whole object still gets its own (D-057 counted it as done)
        return f.tracks.shown.filter { t ->
            t.state == TrackState.CONFIRMED && t.seen && t.hits >= cfg.minHits && t.id !in captured && (attemptsBy[t.id] ?: 0) < cfg.maxAttempts &&
                f.timestampNs >= (retryAt[t.id] ?: Long.MIN_VALUE) &&
                (!cfg.requireLabel || f.labels[t.id]?.cls != null) &&
                min(t.w, t.h) >= minSide && f.labels[t.id].let { l -> fl.allow(l?.cls, l?.region) } &&
                dedup?.status(t.id) != com.motionscout.gallery.DedupStatus.CAPTURED_BEFORE &&
                companion(f, t)?.let { it.id in captured } != true // the bicycle of a rider who has a photo is in it
        }
    }

    private fun pick(f: CaptureFrame): TrackOut? {
        val w = f.tracks.width; val h = f.tracks.height
        // Review D-053: unknown movers after every labelled candidate (on the public clips all 5 unknown captures were
        // false motion: the bike's own wheel, a road stripe, a pole's parallax), so they never take a labelled object's turn.
        // D-058 (Mark's yes): the one about to leave (within exitHorizonS) goes first, the soonest gone before the others;
        // among the rest the farthest from the centre (D-056, Mark: "Farthest to the center first"), those tried before last.
        val t = waiting(f).minWithOrNull(compareBy<TrackOut>({ f.labels[it.id]?.cls == AppClass.UNKNOWN }, { if (cfg.exitOrder) exitTime(f, it) else 0.0 }, { attemptsBy[it.id] ?: 0 }, { -hypot(it.cx - w / 2.0, it.cy - h / 2.0) }))
            ?: return null
        // a bicycle with its rider: the photo is the person's, with the bicycle
        return if (f.labels[t.id]?.cls == AppClass.PERSON) t else companion(f, t)?.takeIf { it.id !in captured && (attemptsBy[it.id] ?: 0) < cfg.maxAttempts } ?: t
    }

    companion object {
        /** CaptureResult.CONTROL_AE_STATE_SEARCHING (Camera2 constant; kept here so this file stays plain Kotlin). */
        const val AE_STATE_SEARCHING = 1
        /** CropPlanner's margin around the box (each side), for the crop size the blur budget refers to. */
        const val CROP_MARGIN = 0.2
    }

    /** Seconds until the box centre reaches the picture's edge, by its own motion and the phone's (D-060); ∞ beyond the horizon. */
    internal fun exitTime(f: CaptureFrame, t: TrackOut): Double {
        val d = drift(f, t.cx, t.cy)
        fun axis(c: Double, v: Double, n: Int) = when { v > 1e-6 -> (n - c) / v; v < -1e-6 -> c / -v; else -> Double.POSITIVE_INFINITY }
        val te = min(axis(t.cx, t.vx + d[0], f.tracks.width), axis(t.cy, t.vy + d[1], f.tracks.height))
        return if (te > cfg.exitHorizonS) Double.POSITIVE_INFINITY else te
    }

    private fun publish() {
        val a = aim?.takeIf { lastNow <= aimUntilNs }
        status = CaptureStatus(state, enabled, target, zoomAsked, a?.first, a?.second, captured.size, note, captured.toSet())
    }

    private class Stats {
        var attempts = 0; var captures = 0; var aimed = 0; var lensFallbacks = 0; var late = 0; var focusTimeouts = 0; var replans = 0; var dedupUnchecked = 0; var retargeted = 0; var stills = 0; var fromSameStill = 0; var sameLens = 0; var together = 0
        var exposureNotSeen = 0; var aeNotSettled = 0; var exposureRefused = 0
        val exposurePlans = LinkedHashMap<String, Int>()
        val aborts = LinkedHashMap<String, Int>()
        val focus = LinkedHashMap<String, Int>()
        val plans = ArrayDeque<ZoomPlan>()
        val perState = LinkedHashMap<String, ArrayList<Double>>()
        val delays = ArrayList<Double>()
        fun abort(r: String) { aborts.merge(r, 1, Int::plus) }
        fun focus(ok: Boolean) { focus.merge(if (ok) "locked" else "not locked", 1, Int::plus) }
        fun plan(p: ZoomPlan) { plans.addLast(p); while (plans.size > 20) plans.removeFirst() }
        fun stillDelay(ms: Double) { delays += ms; if (delays.size > 200) delays.removeAt(0) }
        fun finished(ms: Map<String, Double>) { for ((k, v) in ms) perState.getOrPut(k) { ArrayList() }.let { l -> l += v; if (l.size > 200) l.removeAt(0) } }
        fun summary() = CaptureSummary(attempts, captures, LinkedHashMap(aborts), aimed, lensFallbacks, late, LinkedHashMap(focus), focusTimeouts,
            plans.toList(), perState.mapValues { median(it.value) }, delays.takeIf { it.isNotEmpty() }?.let(::median), replans, dedupUnchecked,
            LinkedHashMap(exposurePlans), exposureNotSeen, aeNotSettled, exposureRefused, retargeted, stills, fromSameStill, sameLens, together)
        private fun median(v: List<Double>) = v.sorted().let { s -> if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2 }
    }
}
