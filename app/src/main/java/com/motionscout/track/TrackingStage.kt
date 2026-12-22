package com.motionscout.track

import com.motionscout.motion.Blob
import com.motionscout.motion.BlobSource
import com.motionscout.motion.Intrinsics
import com.motionscout.motion.MotionEngine
import com.motionscout.motion.MotionResult
import kotlinx.serialization.Serializable

/**
 * One motion frame with its tracks: [blobs] are the motion blobs relabelled with track ids (for detection and labels).
 * Phase 7 (D-050): [camera] is the homography from the previous frame to this one that moved the tracks (ego motion,
 * with a lens or zoom bridge); null with [restarted]: tracking started again and earlier positions do not carry over.
 */
class TrackedMotion(val motion: MotionResult, val tracks: TrackFrame, val blobs: List<Blob>, val camera: DoubleArray? = null, val restarted: Boolean = false)

/**
 * Phase 4 (D-046) on the live and replay paths: Phase 2 motion results → [ObjectTracker] → [TrackedMotion].
 * Observations are the confirmed blobs seen this frame (not the boxes Phase 2 keeps at a predicted place, not the
 * parallax-hidden ones); each brings its Phase 2 id as a hint and its sightings as hits. Camera: the frame's
 * homography for positions, the gyro's rotation (if any) for sizes. A restart of the motion engine restarts tracking,
 * except across a lens switch (Phase 6 task 3, D-049), which the engine bridges: the tracks are moved by it and kept.
 * Call from one thread (the motion thread).
 */
class TrackingStage(cfg: TrackerConfig = TrackerConfig()) {
    val tracker = ObjectTracker(cfg)
    @Volatile var latest: TrackedMotion? = null; private set
    private var segment = Int.MIN_VALUE
    private var lastTs = Long.MIN_VALUE
    /** Phase 2 blob id → track id, for the boxes Phase 2 keeps while a blob is unseen. */
    private var lastMap: Map<Int, Int> = emptyMap()
    /** Lens switches the tracks were carried across (Phase 6 task 3). */
    var bridged = 0; private set
    /** Results since the last bridge (Int.MAX_VALUE: none yet). */
    private var sinceBridge = Int.MAX_VALUE

    /** [zoomedIn]: the frame is zoomed in past the survey view for a capture (D-056: tracks out of view are kept). */
    fun onMotion(r: MotionResult, zoomedIn: Boolean = false): TrackedMotion {
        // Phase 6 task 3 (D-049): a lens switch hands over a bridge from our last frame; anything else starts again.
        val bridge = r.bridge?.takeIf { it.size == 9 && r.segment != segment && r.bridgeFrom == segment && lastTs != Long.MIN_VALUE }
        var restarted = false
        if (r.segment != segment) {
            if (bridge == null) { tracker.reset(); lastTs = Long.MIN_VALUE; sinceBridge = Int.MAX_VALUE; restarted = true } else { bridged++; sinceBridge = 0 }
            segment = r.segment; lastMap = emptyMap()
        } else if (sinceBridge < Int.MAX_VALUE) sinceBridge++
        // Phase 2's own motion is px per frame pair: px/s over that pair's interval.
        val pair = if (r.prevTimestampNs != Long.MIN_VALUE && r.timestampNs > r.prevTimestampNs) r.timestampNs - r.prevTimestampNs
            else if (lastTs != Long.MIN_VALUE && r.timestampNs > lastTs) r.timestampNs - lastTs else 0L
        val dt = if (pair > 0) pair / 1e9 else 1 / 30.0
        lastTs = r.timestampNs
        val obs = r.blobs.filter { it.missed == 0 }.map { Observation(it.x, it.y, it.w, it.h, it.id, it.age, it.flowDx / dt, it.flowDy / dt) }
        val k = r.hFovDeg?.let { Intrinsics.fromHfov(r.width, r.height, it) }
        // Camera motion: the ego estimate. When the flow fails for a pair (blur), the engine itself falls back to the gyro's
        // rotation (method GYRO, with a zoom step: MotionEngine.withZoom). `?: r.rotationH` only covers a result without
        // an ego matrix, which has no gyro rotation either (review pass, D-049: kept as a guard, not a second fallback).
        val ego = r.ego.h.takeIf { it.size == 9 }?.toDoubleArray()
        var h = ego ?: r.rotationH
        var hSize = r.rotationH ?: h
        if (bridge != null) {
            h = h?.let { MotionEngine.mul3(it, bridge) } ?: bridge
            hSize = hSize?.let { MotionEngine.mul3(it, bridge) } ?: bridge
        }
        // Phase 6 review (D-049): after a bridge Phase 2 starts again and confirms nothing for a few frames (up to 13 on
        // the replays); meanwhile its unconfirmed candidates may re-find the carried tracks (never start new ones).
        val reacquire = if (sinceBridge <= REACQUIRE_FRAMES) r.candidates.map { Observation(it.x, it.y, it.w, it.h, -1, 0, it.flowDx / dt, it.flowDy / dt) } else emptyList()
        val tf = tracker.update(obs, h, r.timestampNs, r.width, r.height, k, hSize, reacquire, r.work, r.mask, zoomedIn)
        val alive = tf.shown.map { it.id }.toHashSet()
        val used = HashSet<Int>()
        val out = ArrayList<Blob>(r.blobs.size)
        for (b in r.blobs) if (b.missed == 0) tf.blobToTrack[b.id]?.takeIf { it in alive && used.add(it) }?.let { out += b.copy(id = it) }
        for (b in r.blobs) if (b.missed > 0) lastMap[b.id]?.takeIf { it in alive && used.add(it) }?.let { out += b.copy(id = it) }
        // D-055: a track held by its look has no motion blob: report its box, so its label (and the detector's view of a
        // stopped person or car) stays with it.
        for (t in tf.shown) if (t.held && used.add(t.id)) out += Blob(t.id, t.x, t.y, t.w, t.h, t.cx, t.cy, t.w * t.h, 0.0, 0.0, null, t.hits, 0, BlobSource.HELD)
        val blobIds = r.blobs.map { it.id }.toHashSet()
        lastMap = (lastMap.filterKeys { it in blobIds } + tf.blobToTrack)
        return TrackedMotion(r, tf, out, if (restarted) null else h, restarted).also { latest = it }
    }

    /** D-057: the detector's looks since the last frame (from [com.motionscout.detect.DetectionPipeline.takeLooks]); call before [onMotion]. */
    fun onDetector(looks: List<DetectorLook>) = tracker.onDetector(looks)

    fun summary(): TrackSummary = tracker.stats.summary()

    companion object {
        /** Results after a bridge during which Phase 2's candidates may re-find tracks (1 s at 30 fps; the capture's reacquire timeout). */
        const val REACQUIRE_FRAMES = 30
    }
}

/** The probe's on-device run of the Phase 4 scenarios (same code as the JVM proof). */
@Serializable
data class TrackerSelfTest(val seeds: String, val maxError: Double, val allPass: Boolean, val ms: Double, val scores: List<TrackScenarios.Score>,
                           /** D-055: the "has really moved" gate and the appearance hold ([HoldScenarios]). */
                           val hold: HoldScenarios.Result? = null,
                           /** D-057: the detector's looks fed back into the tracker ([DetectorScenarios]). */
                           val detector: DetectorScenarios.Result? = null)

object TrackSelfTest {
    fun run(seeds: IntRange = 1..5): TrackerSelfTest {
        val t0 = System.nanoTime()
        val scores = TrackScenarios.all(seeds)
        val hold = HoldScenarios.run()
        val det = DetectorScenarios.run()
        return TrackerSelfTest("${seeds.first}-${seeds.last}", TrackScenarios.MAX_ERROR, scores.all(TrackScenarios::passes) && hold.allPass && det.allPass,
            (System.nanoTime() - t0) / 1e6, scores, hold, det)
    }
}
