package com.motionscout.pipeline

import com.motionscout.core.Stats
import kotlinx.serialization.Serializable

/**
 * Rolling statistics of the live pipeline for the HUD and the Phase 1 diagnostics export.
 * Written from the analysis thread (frames) and the camera thread (capture results); read from UI.
 */
class SessionStats(private val keep: Int = 1800) {
    private val analysisFps = FpsMeter()
    private val cameraFps = FpsMeter()
    private val fpsSamples = ArrayDeque<Double>()          // analysis fps, sampled once per second
    private val latencyMs = ArrayDeque<Double>()           // arrival - sensor timestamp
    private val handleMs = ArrayDeque<Double>()            // conversion + bus publish
    private val physicalCounts = HashMap<String, Int>()
    private var lastFpsSampleNs = 0L
    var frames = 0L; private set
    var metaHits = 0L; private set
    var captureResults = 0L; private set

    @Synchronized fun onCaptureResult(nowNs: Long) { cameraFps.tick(nowNs); captureResults++ }

    @Synchronized fun onFrame(f: Frame, handledNs: Long) {
        frames++
        analysisFps.tick(f.arrivalNs)
        if (f.meta != null) metaHits++
        f.meta?.physicalCameraId?.let { physicalCounts.merge(it, 1, Int::plus) }
        push(latencyMs, (f.arrivalNs - f.timestampNs) / 1e6)
        push(handleMs, handledNs / 1e6)
        if (f.arrivalNs - lastFpsSampleNs >= 1_000_000_000L && frames > 1) {
            push(fpsSamples, analysisFps.fps()); lastFpsSampleNs = f.arrivalNs
        }
    }

    private fun push(q: ArrayDeque<Double>, v: Double) { q.addLast(v); if (q.size > keep) q.removeFirst() }

    @Synchronized fun analysisFps() = analysisFps.fps()
    @Synchronized fun cameraFps() = cameraFps.fps()
    @Synchronized fun latencyMedianMs() = Stats.median(latencyMs.takeLast(60))
    @Synchronized fun handleMedianMs() = Stats.median(handleMs.takeLast(60))

    @Synchronized fun summary(): PipelineSummary = PipelineSummary(
        frames = frames,
        captureResults = captureResults,
        metaHitRate = if (frames == 0L) null else metaHits.toDouble() / frames,
        analysisFpsPerSecond = SummaryStat.of(fpsSamples.toList()),
        pipelineLatencyMs = SummaryStat.of(latencyMs.toList()),
        handleMs = SummaryStat.of(handleMs.toList()),
        physicalCameraFrames = physicalCounts.toSortedMap(),
    )
}

@Serializable
data class SummaryStat(val n: Int, val min: Double?, val median: Double?, val p95: Double?, val max: Double?) {
    companion object {
        fun of(xs: List<Double>) = SummaryStat(xs.size, xs.minOrNull(), Stats.median(xs), Stats.percentile(xs, 95.0), xs.maxOrNull())
    }
}

@Serializable
data class PipelineSummary(
    val frames: Long,
    val captureResults: Long,
    val metaHitRate: Double?,
    /** One sample per second of the 1-second sliding-window analysis FPS. */
    val analysisFpsPerSecond: SummaryStat,
    /** elapsedRealtime at analyzer entry minus SENSOR_TIMESTAMP (start of exposure). */
    val pipelineLatencyMs: SummaryStat,
    /** Time to convert the image and run all FrameBus subscribers. */
    val handleMs: SummaryStat,
    val physicalCameraFrames: Map<String, Int>,
)
