package com.motionscout.capture

import com.motionscout.detect.AppClass
import com.motionscout.detect.TrackLabel
import com.motionscout.distance.TrackDistance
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
    /** Attempts per track (aborted ones count) before it is left alone. */
    val maxAttempts: Int = 2,
    /** Exit times beyond this (s) count as "not leaving": the closest to the centre goes first among those. */
    val exitHorizonS: Double = 3.0,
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
    val historyFrames: Int = 45,
    /**
     * Phase 7 (D-050): while the gallery has not decided whether a new track is an object captured before (it needs a
     * few crops of it), CANDIDATE waits up to this long; past it the track is captured unchecked (counted).
     */
    val dedupWaitNs: Long = 1_000_000_000L,
    val zoom: ZoomConfig = ZoomConfig(),
)

/** What the state machine asks of the camera (SurveyCamera on the phone, a fake in the tests). Callbacks: once each, any thread. */
interface CaptureCamera {
    fun setZoom(ratio: Double)
    /** AF on track [trackId] at a point of the analysis frame (0–1, sensor orientation). False: no AF here ([done] is not called). */
    fun focus(trackId: Int, xNorm: Double, yNorm: Double, done: (Boolean) -> Unit): Boolean
    fun takePicture(done: (StillResult) -> Unit)
}

/** A still as ImageCapture gives it: JPEG bytes, buffer size, rotation to upright, sensor timestamp. */
class Still(val jpeg: ByteArray, val width: Int, val height: Int, val rotationDegrees: Int, val timestampNs: Long)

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
) {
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
)

/**
 * Phase 6 task 1 (D-049): SURVEY → CANDIDATE → ZOOMING → CAPTURING → COOLDOWN → SURVEY, every state with a timeout.
 *  - SURVEY: the next new object: a confirmed track seen now, with [AutoCaptureConfig.minHits], a class, not captured
 *    (the in-memory gallery; Phase 7 replaces it), attempts left. Priority: the one leaving the frame first (its
 *    velocity to the nearest edge); those not leaving within [AutoCaptureConfig.exitHorizonS], closest to the centre.
 *  - CANDIDATE: waits (≤ candidateTimeout) for the prediction to settle, then [ZoomSolver] on the boxes predicted at the
 *    zoomed frame's arrival and at the still. Too far off-centre for any zoom: the aim arrow, capture at survey zoom.
 *  - ZOOMING: until the frames show the zoom (on the expected lens), and the track is seen again (Phase 6 task 3).
 *  - CAPTURING: AF on the object if the lens can focus (≤ focusTimeout), then the still (≤ captureTimeout). The box at
 *    the still's timestamp comes from the Phase 4 predictor on the analysed frame just before it, mapped into the still
 *    ([StillMapping]); a track lost there, or a box mostly outside the still, saves nothing.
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
    private var lastLabel: TrackLabel? = null
    private var lastDistance: TrackDistance? = null
    private var focusing = false
    private var focusAskedNs = 0L
    private var stillAsked = false
    private var stillAskedNs = 0L
    private var aimed = false
    private var aimUntilNs = Long.MIN_VALUE
    private var aim: Pair<Double, Double>? = null
    private var note: String? = null
    private val stateMs = LinkedHashMap<String, Double>()
    private val history = ArrayDeque<CaptureFrame>()
    private val captured = LinkedHashSet<Int>()
    private val attemptsBy = HashMap<Int, Int>()
    private val stats = Stats()

    @Synchronized fun setEnabled(on: Boolean) {
        enabled = on
        if (!on && state != CaptureState.SURVEY && state != CaptureState.COOLDOWN) abort("turned off")
        publish()
    }

    /** Session reset: forget the captured tracks. */
    @Synchronized fun clearCaptured() { captured.clear(); attemptsBy.clear(); publish() }
    @Synchronized fun isCaptured(id: Int) = id in captured
    @Synchronized fun summary(): CaptureSummary = stats.summary()

    @Synchronized fun onFrame(f: CaptureFrame) {
        val now = f.timestampNs
        lastNow = now
        history.addLast(f)
        while (history.size > cfg.historyFrames) history.removeFirst()
        target?.let { id -> f.labels[id]?.let { lastLabel = it }; f.distances[id]?.let { lastDistance = it } }
        when (state) {
            CaptureState.SURVEY -> if (enabled && hold == null) pick(f)?.let { t ->
                token++; target = t.id; plan = null; zoomAsked = null; arrivedNs = null; lensFallback = false; replans = 0; planSize = null; planZoom = null; uncheckedCounted = false; planFromNs = null
                lastLabel = f.labels[t.id]; lastDistance = f.distances[t.id]
                focusing = false; stillAsked = false; aimed = false; stateMs.clear(); note = "new #${t.id}"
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
        val boxes = listOf(zoomLatencyMs, zoomLatencyMs + cfg.captureLatencyMs).mapNotNull { f.tracks.predict(t.id, it) }
        if (boxes.isEmpty()) return abort("no prediction")
        val zMax = zoomMax
        val p = ZoomSolver.solve(boxes, f.tracks.width, f.tracks.height, f.zoom ?: surveyZoom, surveyZoom, zMax, cfg.zoom)
        // Short of the zoom limit with time to spare: wait a frame, the prediction may narrow (it costs nothing yet).
        if (p.zoom < zMax - 1e-9 && planning < cfg.candidateTimeoutNs && exitTime(t, f.tracks.width, f.tracks.height) > cfg.settleExitS) return
        plan = p; stats.plan(p); noteSize(t, p.fromZoom)
        if (p.zooms) {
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
        val boxes = listOf(left, left + cfg.captureLatencyMs).mapNotNull { f.tracks.predict(t.id, it) }
        if (boxes.isEmpty()) return
        val p = ZoomSolver.solve(boxes, f.tracks.width, f.tracks.height, z, surveyZoom, zoomMax, cfg.zoom)
        if (p.zoom >= asked * (1 - cfg.replanDrop)) return
        replans++; stats.replans++
        val next = if (p.zooms) p.zoom else z
        plan = p; stats.plan(p); zoomAsked = next
        camera.setZoom(next)
        note = String.format(java.util.Locale.US, "re-plan %.2f× → %.2f× (%s)", asked, next, p.limit)
        if (!p.zooms && p.aimX != null && p.aimY != null) { aim = p.aimX to p.aimY; aimUntilNs = lastNow + cfg.aimShowNs; aimed = true; stats.aimed++ }
    }

    private fun noteSize(t: TrackOut, zoom: Double) { planSize = sqrt(max(t.w * t.h, 1e-9)); planZoom = zoom }

    /** [t]'s size against the plan's, scaled by the zoom since (true when there is nothing to compare). */
    private fun sizeOk(t: TrackOut, zoom: Double?): Boolean {
        val s0 = planSize ?: return true
        val z0 = planZoom ?: return true
        if (zoom == null || abs(zoom - z0) / z0 <= cfg.zoomTolerance) return true
        val r = sqrt(max(t.w * t.h, 1e-9)) / (s0 * zoom / z0)
        return r <= cfg.maxSizeChangeAfterZoom && r >= 1 / cfg.maxSizeChangeAfterZoom
    }

    private fun enterCapturing(f: CaptureFrame, t: TrackOut, now: Long) {
        go(CaptureState.CAPTURING, now)
        focusing = false; stillAsked = false
        if (cfg.focusBeforeCapture) {
            val tok = token
            focusAskedNs = now
            focusing = camera.focus(t.id, (t.cx / f.tracks.width).coerceIn(0.0, 1.0), (t.cy / f.tracks.height).coerceIn(0.0, 1.0)) { ok -> onFocus(tok, ok) }
        }
        if (!focusing && !stillAsked && state == CaptureState.CAPTURING) requestStill(now)
    }

    private fun capturing(now: Long) {
        if (!stillAsked) {
            if (focusing && now - focusAskedNs <= cfg.focusTimeoutNs) return
            if (focusing) stats.focusTimeouts++
            requestStill(now)
        } else if (now - stillAskedNs > cfg.captureTimeoutNs) abort("no still within ${cfg.captureTimeoutNs / 1_000_000} ms")
    }

    @Synchronized private fun onFocus(tok: Int, ok: Boolean) {
        if (tok != token || state != CaptureState.CAPTURING || stillAsked) { if (tok != token) stats.late++; return }
        stats.focus(ok)
        requestStill(lastNow)
        publish()
    }

    private fun requestStill(now: Long) {
        stillAsked = true; stillAskedNs = now
        val tok = token
        camera.takePicture { r -> onStill(tok, r) }
    }

    @Synchronized private fun onStill(tok: Int, r: StillResult) {
        if (tok != token || state != CaptureState.CAPTURING) { stats.late++; return }
        when (r) {
            is StillResult.Failed -> abort("still failed: ${r.reason}")
            is StillResult.Ok -> still(r.still)
        }
        publish()
    }

    private fun still(s: Still) {
        val id = target ?: return abort("no target")
        if (history.isEmpty()) return abort("no frames")
        val clockOk = abs(s.timestampNs - history.last().timestampNs) <= cfg.maxClockGapNs
        // The analysed frame just before the still (its box predicted forward to the still); off the clock: the newest.
        val fr = if (clockOk) history.lastOrNull { it.timestampNs <= s.timestampNs } ?: history.first() else history.last()
        val t = fr.tracks.tracks.firstOrNull { it.id == id }
        if (t == null || t.state == TrackState.TENTATIVE || t.lostFrames > cfg.maxLostAtCapture) return abort("lost at the still")
        if (!sizeOk(t, fr.zoom)) return abort("size changed after zooming")
        val dtMs = if (clockOk) max(0.0, (s.timestampNs - fr.timestampNs) / 1e6) else 0.0
        val pb = fr.tracks.predict(id, dtMs) ?: return abort("no prediction at the still")
        val zoom = fr.zoom ?: zoomAsked ?: surveyZoom
        // The still is taken with the frames' crop region (same zoom request): only aspect, size and rotation differ.
        val from = StreamGeom(fr.tracks.width, fr.tracks.height, fr.rotationDegrees, zoom)
        val to = StreamGeom(s.width, s.height, s.rotationDegrees, zoom)
        val uprightAspect = CaptureOutputs.uprightAspect(sensorAspect, fr.rotationDegrees)
        val box = StillMapping.map(RectD(pb.cx - pb.w / 2, pb.cy - pb.h / 2, pb.cx + pb.w / 2, pb.cy + pb.h / 2), from, to, uprightAspect)
        val inside = box.intersect(RectD(0.0, 0.0, s.width.toDouble(), s.height.toDouble())).area() / max(box.area(), 1e-9)
        if (inside < cfg.minInside) return abort("left the frame")
        val pxScale = StillMapping.unitsPerPx(from, uprightAspect) / StillMapping.unitsPerPx(to, uprightAspect)
        stats.stillDelay((s.timestampNs - stillAskedNs) / 1e6)
        if (lensFallback) stats.lensFallbacks++
        go(CaptureState.CAPTURING, lastNow) // close the CAPTURING time for the sidecar
        val job = CaptureJob(s, id, fr, t, box, dtMs, hypot(pb.sigmaX, pb.sigmaY) * pxScale, !clockOk, plan, LinkedHashMap(stateMs), aimed, lastLabel, lastDistance)
        captured += id; stats.captures++
        note = "captured #$id"
        toCooldown()
        sink(job)
    }

    private fun cooldown(f: CaptureFrame, now: Long) {
        val back = zoomAsked == null || (f.zoom != null && abs(f.zoom - surveyZoom) / surveyZoom <= cfg.zoomTolerance)
        val waited = now - enteredNs
        if ((back && waited >= cfg.cooldownMinNs) || waited > cfg.cooldownTimeoutNs) {
            if (!back) stats.abort("zoom did not return")
            go(CaptureState.SURVEY, now)
            stats.finished(stateMs)
            target = null; plan = null; zoomAsked = null
        }
    }

    private fun abort(reason: String) {
        stats.abort(reason)
        note = "abort #${target ?: "-"}: $reason"
        toCooldown()
    }

    private fun toCooldown() {
        token++ // later callbacks of this attempt are ignored
        go(CaptureState.COOLDOWN, lastNow)
        if (zoomAsked != null) camera.setZoom(surveyZoom)
    }

    private fun go(s: CaptureState, now: Long) {
        if (state != CaptureState.SURVEY) stateMs.merge(state.name, max(0.0, (now - enteredNs) / 1e6), Double::plus)
        if (s != state) onTransition(state, s)
        state = s; enteredNs = now
    }

    private fun track(f: CaptureFrame): TrackOut? = target?.let { id -> f.tracks.tracks.firstOrNull { it.id == id && it.state != TrackState.TENTATIVE } }

    private fun pick(f: CaptureFrame): TrackOut? {
        val w = f.tracks.width; val h = f.tracks.height
        val fl = filter
        // Phase 9: the smallest side in px of the reference width (the settings speak of a 1280-wide frame)
        val minSide = fl.minObjectPx.toDouble() * w / CaptureFilter.REFERENCE_WIDTH
        return f.tracks.shown.filter { t ->
            t.state == TrackState.CONFIRMED && t.seen && t.hits >= cfg.minHits && t.id !in captured && (attemptsBy[t.id] ?: 0) < cfg.maxAttempts &&
                (!cfg.requireLabel || f.labels[t.id]?.cls != null) &&
                min(t.w, t.h) >= minSide && f.labels[t.id].let { l -> fl.allow(l?.cls, l?.region) } &&
                dedup?.status(t.id) != com.motionscout.gallery.DedupStatus.CAPTURED_BEFORE
        // Review D-053: unknown movers after every labelled candidate (on the public clips all 5 unknown captures were
        // false motion: the bike's own wheel, a road stripe, a pole's parallax), so they never take a labelled object's turn.
        }.minWithOrNull(compareBy<TrackOut>({ f.labels[it.id]?.cls == AppClass.UNKNOWN }, { exitTime(it, w, h) }, { hypot(it.cx - w / 2.0, it.cy - h / 2.0) }))
    }

    /** Seconds until the box centre reaches the frame's edge at its own velocity; ∞ beyond the horizon. */
    internal fun exitTime(t: TrackOut, w: Int, h: Int): Double {
        fun axis(c: Double, v: Double, n: Int) = when { v > 1e-6 -> (n - c) / v; v < -1e-6 -> c / -v; else -> Double.POSITIVE_INFINITY }
        val te = min(axis(t.cx, t.vx, w), axis(t.cy, t.vy, h))
        return if (te > cfg.exitHorizonS) Double.POSITIVE_INFINITY else te
    }

    private fun publish() {
        val a = aim?.takeIf { lastNow <= aimUntilNs }
        status = CaptureStatus(state, enabled, target, zoomAsked, a?.first, a?.second, captured.size, note, captured.toSet())
    }

    private class Stats {
        var attempts = 0; var captures = 0; var aimed = 0; var lensFallbacks = 0; var late = 0; var focusTimeouts = 0; var replans = 0; var dedupUnchecked = 0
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
            plans.toList(), perState.mapValues { median(it.value) }, delays.takeIf { it.isNotEmpty() }?.let(::median), replans, dedupUnchecked)
        private fun median(v: List<Double>) = v.sorted().let { s -> if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2 }
    }
}
