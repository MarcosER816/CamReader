package com.motionscout.core

import com.motionscout.probe.FrameSample
import com.motionscout.probe.ZoomStepResult
import kotlin.math.abs
import kotlin.math.roundToInt

/** A zoom value to request during the sweep. */
data class ZoomStep(val index: Int, val ratio: Float, val direction: String)

object ZoomSweepPlan {
    /**
     * Steps from [min] to [max] and back. Dense (0.1) in the ultrawide band (< 1.0) and around the
     * expected telephoto switch (2.0..3.0), coarser elsewhere. Every value is clamped to the
     * advertised range; min and max are always included.
     */
    fun build(min: Float, max: Float): List<ZoomStep> {
        require(min > 0f && max >= min) { "bad zoom range $min..$max" }
        val candidates = buildList {
            add(min)
            var r = 0.5f
            while (r < 1.0f) { add(r); r += 0.1f }
            addAll(listOf(0.95f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f))
            r = 2.1f
            while (r <= 3.0f + 1e-3f) { add(r); r += 0.1f }
            addAll(listOf(3.5f, 4f, 5f, 6f, 8f, 10f, 15f, 20f, 30f, 40f, 60f, 80f, 100f, 120f))
            add(max)
        }
        val up = candidates
            .map { (it * 100).roundToInt() / 100f }
            .filter { it >= min - 1e-4f && it <= max + 1e-4f }
            .map { it.coerceIn(min, max) }
            .distinct()
            .sorted()
        val down = up.dropLast(1).reversed()
        return up.mapIndexed { i, r -> ZoomStep(i, r, "UP") } +
            down.mapIndexed { i, r -> ZoomStep(up.size + i, r, "DOWN") }
    }
}

object ZoomSweepAnalysis {
    const val ZOOM_TOLERANCE = 0.005f

    /**
     * Summarise each step from the raw frames. Frames must carry the step index they arrived in and
     * their time since that step's request ([FrameSample.tMs]). Pure function, unit-tested.
     */
    fun analyze(steps: List<ZoomStep>, frames: List<FrameSample>): List<ZoomStepResult> {
        val byStep = frames.groupBy { it.step }
        var previousSettled: String? = null
        return steps.map { step ->
            val fs = byStep[step.index].orEmpty().sortedBy { it.tMs }
            val settled = fs.lastOrNull { it.physicalId != null }?.physicalId
            val switchedFrom = if (previousSettled != null && settled != null && settled != previousSettled) previousSettled else null
            val switchLatency = if (switchedFrom != null) fs.firstOrNull { it.physicalId == settled }?.tMs else null
            val result = ZoomStepResult(
                index = step.index,
                requestedRatio = step.ratio,
                direction = step.direction,
                framesReceived = fs.size,
                firstFrameMs = fs.firstOrNull()?.tMs,
                zoomAppliedMs = fs.firstOrNull { it.zoomRatio != null && abs(it.zoomRatio - step.ratio) <= ZOOM_TOLERANCE }?.tMs,
                physicalIdCounts = fs.mapNotNull { it.physicalId }.groupingBy { it }.eachCount().toSortedMap(),
                settledPhysicalId = settled,
                focalLengthsMm = fs.mapNotNull { it.focalLengthMm }.distinct().sorted(),
                switchedFrom = switchedFrom,
                switchLatencyMs = switchLatency,
            )
            if (settled != null) previousSettled = settled
            result
        }
    }
}
