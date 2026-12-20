package com.motionscout.track

import com.motionscout.motion.Blob
import com.motionscout.motion.Intrinsics
import com.motionscout.motion.MotionEngine
import com.motionscout.motion.MotionResult
import kotlinx.serialization.Serializable

/** One motion frame with its tracks: [blobs] are the motion blobs relabelled with track ids (for detection and labels). */
class TrackedMotion(val motion: MotionResult, val tracks: TrackFrame, val blobs: List<Blob>)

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

    fun onMotion(r: MotionResult): TrackedMotion {
        // Phase 6 task 3 (D-049): a lens switch hands over a bridge from our last frame; anything else starts again.
        val bridge = r.bridge?.takeIf { it.size == 9 && r.segment != segment && r.bridgeFrom == segment && lastTs != Long.MIN_VALUE }
        if (r.segment != segment) {
            if (bridge == null) { tracker.reset(); lastTs = Long.MIN_VALUE } else bridged++
            segment = r.segment; lastMap = emptyMap()
        }
        // Phase 2's own motion is px per frame pair: px/s over that pair's interval.
        val pair = if (r.prevTimestampNs != Long.MIN_VALUE && r.timestampNs > r.prevTimestampNs) r.timestampNs - r.prevTimestampNs
            else if (lastTs != Long.MIN_VALUE && r.timestampNs > lastTs) r.timestampNs - lastTs else 0L
        val dt = if (pair > 0) pair / 1e9 else 1 / 30.0
        lastTs = r.timestampNs
        val obs = r.blobs.filter { it.missed == 0 }.map { Observation(it.x, it.y, it.w, it.h, it.id, it.age, it.flowDx / dt, it.flowDy / dt) }
        val k = r.hFovDeg?.let { Intrinsics.fromHfov(r.width, r.height, it) }
        // Camera motion: the ego estimate; when it failed for this pair (blur, a zoom step), the gyro's rotation (with the
        // zoom step, MotionEngine.withZoom) rather than none (Phase 6, D-049).
        val ego = r.ego.h.takeIf { it.size == 9 }?.toDoubleArray()
        var h = ego ?: r.rotationH
        var hSize = r.rotationH ?: h
        if (bridge != null) {
            h = h?.let { MotionEngine.mul3(it, bridge) } ?: bridge
            hSize = hSize?.let { MotionEngine.mul3(it, bridge) } ?: bridge
        }
        val tf = tracker.update(obs, h, r.timestampNs, r.width, r.height, k, hSize)
        val alive = tf.shown.map { it.id }.toHashSet()
        val used = HashSet<Int>()
        val out = ArrayList<Blob>(r.blobs.size)
        for (b in r.blobs) if (b.missed == 0) tf.blobToTrack[b.id]?.takeIf { it in alive && used.add(it) }?.let { out += b.copy(id = it) }
        for (b in r.blobs) if (b.missed > 0) lastMap[b.id]?.takeIf { it in alive && used.add(it) }?.let { out += b.copy(id = it) }
        val blobIds = r.blobs.map { it.id }.toHashSet()
        lastMap = (lastMap.filterKeys { it in blobIds } + tf.blobToTrack)
        return TrackedMotion(r, tf, out).also { latest = it }
    }

    fun summary(): TrackSummary = tracker.stats.summary()
}

/** The probe's on-device run of the Phase 4 scenarios (same code as the JVM proof). */
@Serializable
data class TrackerSelfTest(val seeds: String, val maxError: Double, val allPass: Boolean, val ms: Double, val scores: List<TrackScenarios.Score>)

object TrackSelfTest {
    fun run(seeds: IntRange = 1..5): TrackerSelfTest {
        val t0 = System.nanoTime()
        val scores = TrackScenarios.all(seeds)
        return TrackerSelfTest("${seeds.first}-${seeds.last}", TrackScenarios.MAX_ERROR, scores.all(TrackScenarios::passes), (System.nanoTime() - t0) / 1e6, scores)
    }
}
