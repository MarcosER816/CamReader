package com.motionscout.track

import com.motionscout.pipeline.SummaryStat
import kotlinx.serialization.Serializable

/** Counters of the Phase 4 tracker for the diagnostics export (D-046). Updated on the motion thread. */
class TrackStats(private val keep: Int = 1800) {
    var frames = 0L; private set
    var births = 0L; internal set
    var confirmed = 0L; internal set
    var tentativeDropped = 0L; internal set
    var lostEvents = 0L; internal set
    var refound = 0L; internal set
    var reUpdates = 0L; internal set
    var deletedLeft = 0L; internal set
    var deletedExpired = 0L; internal set
    var resets = 0L; internal set
    var hintMatches = 0L; internal set
    /** Tracks re-found right after a lens switch or zoom step from Phase 2's unconfirmed candidates (Phase 6 review). */
    var reacquired = 0L; internal set
    var gateMatches = 0L; internal set
    var ocrMatches = 0L; internal set
    /** Phase 2 kept a blob's id but its box jumped beyond the gate: the track's filters started again (same id). */
    var restarts = 0L; internal set
    /** New tracks confirmed next to a lost or just-deleted one: likely the same object given a new id. */
    var suspectedSwitches = 0L; internal set
    /** D-055: tracks that have really moved (shown from then on); track-frames found by their look; looks searched and not found. */
    var verified = 0L; internal set
    /** Of [verified]: by its size or scale rate alone (coming or going straight at the camera). */
    var verifiedByScale = 0L; internal set
    var heldFrames = 0L; internal set
    var holdMisses = 0L; internal set
    /** Lost tracks found again by their look. */
    var refoundByLook = 0L; internal set
    /** D-055 look check: the look moved with the box (passed) or not (failed). */
    var lookPassed = 0L; internal set
    var lookFailed = 0L; internal set
    /** D-056: track-frames kept out of the zoomed view during a capture. */
    var keptOffView = 0L; internal set
    /** D-057: detector looks at tracks (named matches; covered, nothing matched), holds let go by the detector, track-frames held at a detection. */
    var detectorMatches = 0L; internal set
    var detectorMisses = 0L; internal set
    var detectorVetoes = 0L; internal set
    var heldByDetector = 0L; internal set
    /** D-057: track-frames hidden as a part of another track's object. */
    var partsHidden = 0L; internal set
    private val gaps = ArrayDeque<Double>()
    private val lifetimes = ArrayDeque<Double>()
    private val ms = ArrayDeque<Double>()
    private val shownPerFrame = ArrayDeque<Double>()
    private val lostPerFrame = ArrayDeque<Double>()
    private val radial = LongArray(Radial.entries.size)
    private var turnSum = 0.0
    private var turnN = 0L
    private var firstNs = Long.MIN_VALUE
    private var lastNs = Long.MIN_VALUE

    private fun ArrayDeque<Double>.push(v: Double) { addLast(v); while (size > keep) removeFirst() }

    internal fun refoundGap(frames: Int) = synchronized(this) { gaps.push(frames.toDouble()) }
    internal fun lifetime(frames: Int) = synchronized(this) { lifetimes.push(frames.toDouble()) }

    internal fun onFrame(f: TrackFrame) = synchronized(this) {
        frames++
        if (firstNs == Long.MIN_VALUE) firstNs = f.timestampNs
        lastNs = f.timestampNs
        ms.push(f.ms)
        val shown = f.shown
        shownPerFrame.push(shown.count { it.state == TrackState.CONFIRMED }.toDouble())
        lostPerFrame.push(shown.count { it.state == TrackState.LOST }.toDouble())
        for (t in shown) if (t.seen) { radial[t.motion.radial.ordinal]++; turnSum += t.turnProb; turnN++ }
    }

    fun summary(): TrackSummary = synchronized(this) {
        val minutes = if (lastNs > firstNs) (lastNs - firstNs) / 60e9 else 0.0
        TrackSummary(
            frames = frames, minutes = minutes, births = births, confirmed = confirmed, tentativeDropped = tentativeDropped,
            lostEvents = lostEvents, refound = refound, reUpdates = reUpdates, deletedLeft = deletedLeft,
            deletedExpired = deletedExpired, resets = resets, hintMatches = hintMatches, reacquired = reacquired, gateMatches = gateMatches,
            ocrMatches = ocrMatches, restarts = restarts, suspectedSwitches = suspectedSwitches,
            suspectedSwitchesPerMinute = if (minutes > 0) suspectedSwitches / minutes else null,
            refoundPerMinute = if (minutes > 0) refound / minutes else null,
            refoundGapFrames = SummaryStat.of(gaps.toList()), lifetimeFrames = SummaryStat.of(lifetimes.toList()),
            trackerMs = SummaryStat.of(ms.toList()), confirmedPerFrame = SummaryStat.of(shownPerFrame.toList()),
            lostPerFrame = SummaryStat.of(lostPerFrame.toList()),
            radialFrames = Radial.entries.associate { it.name to radial[it.ordinal] },
            meanTurnProb = if (turnN > 0) turnSum / turnN else null,
            verified = verified, heldFrames = heldFrames, holdMisses = holdMisses, refoundByLook = refoundByLook,
            lookPassed = lookPassed, lookFailed = lookFailed, keptOffView = keptOffView, verifiedByScale = verifiedByScale,
            detectorMatches = detectorMatches, detectorMisses = detectorMisses, detectorVetoes = detectorVetoes, heldByDetector = heldByDetector, partsHidden = partsHidden,
        )
    }
}

@Serializable
data class TrackSummary(
    val frames: Long,
    val minutes: Double,
    val births: Long,
    val confirmed: Long,
    val tentativeDropped: Long,
    val lostEvents: Long,
    /** Lost tracks found again (same id). */
    val refound: Long,
    /** Of those, re-updated along the virtual path (OC-SORT ORU). */
    val reUpdates: Long,
    val deletedLeft: Long,
    val deletedExpired: Long,
    val resets: Long,
    val hintMatches: Long,
    /** Phase 6 review (D-049): re-found from Phase 2's candidates right after a lens switch or zoom step. */
    val reacquired: Long = 0,
    val gateMatches: Long,
    val ocrMatches: Long,
    val restarts: Long,
    val suspectedSwitches: Long,
    val suspectedSwitchesPerMinute: Double?,
    val refoundPerMinute: Double?,
    val refoundGapFrames: SummaryStat,
    val lifetimeFrames: SummaryStat,
    val trackerMs: SummaryStat,
    val confirmedPerFrame: SummaryStat,
    val lostPerFrame: SummaryStat,
    /** Frames × seen tracks per flag. */
    val radialFrames: Map<String, Long>,
    val meanTurnProb: Double?,
    /** D-055: tracks verified as movers; track-frames held by their look; look searches that failed; lost tracks re-found by look. */
    val verified: Long = 0,
    val heldFrames: Long = 0,
    val holdMisses: Long = 0,
    val refoundByLook: Long = 0,
    val lookPassed: Long = 0,
    val lookFailed: Long = 0,
    val keptOffView: Long = 0,
    val verifiedByScale: Long = 0,
    /** D-057: see [TrackStats.detectorMatches]. */
    val detectorMatches: Long = 0,
    val detectorMisses: Long = 0,
    val detectorVetoes: Long = 0,
    val heldByDetector: Long = 0,
    val partsHidden: Long = 0,
)
