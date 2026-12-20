package com.motionscout.distance

import com.motionscout.profile.DeviceCameraProfile
import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.round

/**
 * Phase 5 proof, shared by the JVM test and the probe's "distance" button (D-048): an object of known height at known
 * distances, projected through the phone's camera model (every lens at its own view and zoomed), then measured back
 * through [SizeDistance]. Exact boxes must give Z within [MAX_REL] (a pure math check); boxes rounded to whole pixels of
 * the 1280 × 960 analysis stream show what pixel size alone costs.
 */
object DistanceSelfTest {
    const val MAX_REL = 0.02

    @Serializable
    data class Row(val lensId: String, val zoomRatio: Double, val fxAnalysis: Double, val distanceM: Double, val offAxisDeg: Double,
                   val boxPx: Double, val recoveredM: Double, val rel: Double, val roundedRel: Double, val rangeM: Double, val rangeRecoveredM: Double)

    @Serializable
    data class Result(val width: Int, val height: Int, val maxRel: Double, val worstExactRel: Double, val allPass: Boolean, val rows: List<Row>,
                      val focal: List<FocalPx>)

    fun run(profile: DeviceCameraProfile, width: Int = 1280, height: Int = 960, distances: List<Double> = listOf(5.0, 10.0, 20.0, 40.0)): Result {
        val model = CameraModel(profile)
        val prior = SizePrior("PERSON", Dimension.HEIGHT, 1.683, 0.100, "test")
        // each lens at the zoom where the sweep first used it, plus 2× those ratios (a zoom crop) and the optical max
        val zooms = (profile.switchUpRatios.values.flatMap { listOf(it.toDouble(), it * 2.0) } + profile.opticalMaxZoomRatio.toDouble())
            .filter { it <= profile.zoomRatioMax }.distinct().sorted()
        val rows = ArrayList<Row>()
        for (z in zooms) {
            val f = model.focalPx(null, z, width, height) ?: continue
            for (d in distances) for (offDeg in listOf(0.0, 0.4 * f.hFovDeg / 2)) {
                // Portrait use (rotation 90°): the person's height runs along the sensor's x axis. Centre at angle offDeg
                // off the axis along y; the box's x extent is the projection of the height at depth d.
                val yc = d * kotlin.math.tan(Math.toRadians(offDeg))
                val u0 = f.cx + f.fx * (-prior.meanM / 2) / d; val u1 = f.cx + f.fx * (prior.meanM / 2) / d
                val v = f.cy + f.fy * yc / d
                val w = u1 - u0; val h = 0.4 * w // any width: not measured
                val exact = SizeDistance.estimate(u0, v - h / 2, w, h, width, height, 90, f, prior, true) ?: continue
                val ru0 = round(u0); val ru1 = round(u1)
                val rounded = SizeDistance.estimate(ru0, v - h / 2, ru1 - ru0, h, width, height, 90, f, prior, true)
                val range = d * kotlin.math.sqrt(1 + (yc / d) * (yc / d))
                val rr = rangeFromDepth(exact.depthM, 0.0, (v - f.cy) / f.fy)
                rows += Row(f.lensId, z, f.fx, d, offDeg, w, exact.depthM, abs(exact.depthM - d) / d,
                    rounded?.let { abs(it.depthM - d) / d } ?: Double.NaN, range, rr)
            }
        }
        val worst = rows.maxOfOrNull { maxOf(it.rel, abs(it.rangeRecoveredM - it.rangeM) / it.rangeM) } ?: Double.NaN
        return Result(width, height, MAX_REL, worst, rows.isNotEmpty() && worst < MAX_REL, rows, model.table(width, height, zooms))
    }
}
