package com.motionscout.capture

import com.motionscout.track.PredictedBox
import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sqrt

/** Phase 6 task 2 (D-049): how much room the zoom solver leaves around the predicted box. */
@Serializable
data class ZoomConfig(
    /** The predicted box grows by this many standard deviations of its centre and of its half-size. */
    val sigmas: Double = 2.0,
    /** ... and by this share of its width / height on every side: the crop's margin (task 5), so the crop keeps it. */
    val margin: Double = 0.2,
    /** A zoom that gains less than this factor over the current one is not worth a lens switch: capture as it is. */
    val minGain: Double = 1.15,
    /** Zoom ratios below the optical maximum are rounded down to this step. */
    val step: Double = 0.05,
)

/**
 * The zoom chosen for one object. [zoom] is the ratio to ask for; [maxByPosition] the highest ratio at which the
 * expanded predicted box stays inside the centred field of view; [maxBySize] the same if the object were at the centre.
 * [limit]: what set the zoom ("optical max", "position", "size"). [aimX], [aimY]: a unit vector (analysis frame, sensor
 * orientation) from the centre towards the object when its position alone keeps the zoom at [fromZoom] (the aim
 * arrow); null otherwise.
 */
@Serializable
data class ZoomPlan(
    val zoom: Double,
    val fromZoom: Double,
    val maxByPosition: Double,
    val maxBySize: Double,
    val limit: String,
    val aimX: Double? = null,
    val aimY: Double? = null,
) {
    val zooms: Boolean get() = zoom > fromZoom
}

/**
 * Phase 6 task 2 (D-049). The camera's zoom crops around the frame centre: at zoom z the frame shows the centred
 * 1/(z/z₀) of the current one (CONTROL_ZOOM_RATIO, D-048). So an object at offset d from the centre with half-size e
 * (grown by k·σ and the margin) stays in view while (|d| + e)·z/z₀ ≤ half the frame, on both axes:
 *     z ≤ z₀ · min(W/2 / (|dx| + ex), H/2 / (|dy| + ey)).
 * The boxes are the track's predicted boxes at the times the zoomed frame arrives and the still is taken (Phase 4
 * predictor, with covariance); the smallest bound wins. Clamped to [zoomMin, zoomMax] (survey zoom, optical maximum).
 * Coordinates: work px, edges continuous (a pixel i spans [i, i + 1]), so the centre is (W/2, H/2).
 */
object ZoomSolver {
    fun solve(boxes: List<PredictedBox>, width: Int, height: Int, zoomNow: Double, zoomMin: Double, zoomMax: Double, cfg: ZoomConfig = ZoomConfig()): ZoomPlan {
        require(boxes.isNotEmpty()) { "no predicted box" }
        val hw = width / 2.0; val hh = height / 2.0
        var rPos = Double.MAX_VALUE; var rSize = Double.MAX_VALUE
        for (b in boxes) {
            val ex = b.w / 2 * (1 + 2 * cfg.margin) + cfg.sigmas * sqrt(b.sigmaX * b.sigmaX + varHalf(b.cov[10]))
            val ey = b.h / 2 * (1 + 2 * cfg.margin) + cfg.sigmas * sqrt(b.sigmaY * b.sigmaY + varHalf(b.cov[15]))
            val dx = abs(b.cx - hw); val dy = abs(b.cy - hh)
            rPos = min(rPos, min(hw / (dx + ex), hh / (dy + ey)))
            rSize = min(rSize, min(hw / ex, hh / ey))
        }
        val zPos = zoomNow * rPos; val zSize = zoomNow * rSize
        val raw = min(zPos, zoomMax)
        if (raw < zoomNow * cfg.minGain) {
            // Not worth zooming. The arrow only when the position is what holds it back: centred, it would zoom.
            val last = boxes.last()
            val ax = last.cx - hw; val ay = last.cy - hh; val n = hypot(ax, ay)
            val aim = zSize >= zoomNow * cfg.minGain && n > 1e-9
            val z = zoomNow.coerceIn(zoomMin, zoomMax)
            return ZoomPlan(z, zoomNow, zPos, zSize, if (aim) "position" else "size", if (aim) ax / n else null, if (aim) ay / n else null)
        }
        val z = if (raw >= zoomMax) zoomMax else floor(raw / cfg.step + 1e-9) * cfg.step
        val limit = when {
            raw >= zoomMax -> "optical max"
            zPos < zSize * 0.999 -> "position" // off-centre: the position sets it (zPos ≤ zSize always)
            else -> "size"
        }
        return ZoomPlan(z.coerceIn(zoomMin, zoomMax), zoomNow, zPos, zSize, limit)
    }

    /** Variance of the half-size from the variance of the size. */
    private fun varHalf(v: Double) = if (v > 0) v / 4 else 0.0
}
