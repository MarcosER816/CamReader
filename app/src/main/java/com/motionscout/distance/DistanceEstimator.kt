package com.motionscout.distance

import com.motionscout.detect.AppClass
import com.motionscout.profile.LensProfile
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.sqrt

/** The real-world dimension a size prior gives. Only height: the dimension least changed by the angle of view (D-048). */
@Serializable
enum class Dimension { HEIGHT }

/** One class's real size (MASTER_PROMPT Phase 5 task 2): mean and standard deviation in metres, and where they come from. */
@Serializable
data class SizePrior(val cls: String, val dimension: Dimension, val meanM: Double, val sdM: Double, val source: String, val derivation: String = "")

/** The table in `assets/config/distance_priors.json`. */
@Serializable
data class SizePriorTable(val version: Int, val about: String = "", val priors: List<SizePrior>) {
    fun forClass(c: AppClass): SizePrior? = priors.firstOrNull { it.cls == c.name }

    companion object {
        const val ASSET = "config/distance_priors.json"
        private val json = Json { ignoreUnknownKeys = true }
        fun parse(text: String): SizePriorTable = json.decodeFromString(serializer(), text)
    }
}

enum class DistanceSource { SIZE, FOCUS }

/**
 * One distance measurement of a track: [depthM] is Z, the distance along the optical axis (what the pinhole model and
 * the focus distance give); [sigmaM] its standard deviation; [detail] how it was made.
 */
@Serializable
data class DistanceMeasurement(
    val source: DistanceSource,
    val depthM: Double,
    val sigmaM: Double,
    val detail: String,
    /**
     * The part of the relative error that is the size prior's (the object's real height is unknown but fixed: the
     * same on every frame, so it does not average out over frames); 0 for focus.
     */
    val priorRel: Double = 0.0,
) {
    /** Standard deviation of ln Z (the errors are relative: a share of the distance). */
    val logSigma: Double get() = sigmaM / depthM
    /** The part that changes from one measurement to the next (box noise, focal length). */
    val noiseLogSigma: Double get() = sqrt(max(logSigma * logSigma - priorRel * priorRel, 1e-12))
}

/** Phase 5 settings (D-048): measurement noise and smoothing. The assumed values are device check items. */
data class DistanceConfig(
    /** Box height noise as a share of the height: a detector box (whole object) ... */
    val detectorBoxRel: Double = 0.05,
    /** ... and a motion box (trailing edges, a part of the object can be still: D-035). */
    val motionBoxRel: Double = 0.15,
    /** Plus this many work px (box edges are sub-pixel at best in the 320 px work frame). */
    val boxPx: Double = 0.5,
    /** A box this close to the frame's edge (work px) along the measured axis may be cut off: no size estimate. */
    val edgePx: Double = 1.0,
    /** A detector box older than this (motion frames) is not used; the motion box is used instead. */
    val maxDetectorBoxAgeFrames: Int = 6,
    /**
     * Focus: AF settles somewhere inside the depth of field, which spans ± the hyperfocal distance in diopters around
     * the focus (near and far limits 1/s ± 1/H): uniform, σ = D_h / √3. APPROXIMATE calibration ("measured in
     * diopters", not "calibrated") adds this many D_h (assumed; device check: are focus readings usable?).
     */
    val focusCalApproxHyperfocals: Double = 0.5,
    /** Time between the AF scan and the reading (s): an approaching object moves meanwhile (assumed). */
    val afLatencyS: Double = 0.3,
    /** The distance filter's random walk in ln Z (1/√s), on top of the scale rate's own uncertainty. */
    val logRandomWalk: Double = 0.05,
    /** A track's distance is shown once its σ is below this share of the distance. */
    val showMaxRel: Double = 0.6,
)

object SizeDistance {
    /**
     * Z = f × H / h (pinhole, MASTER_PROMPT Phase 5 task 2) from a box ([x], [y], [w], [h] in [frameW] × [frameH] work px)
     * of an object of real height [prior]. The object's height runs along the frame's x axis when the frame is shown
     * rotated by 90° or 270° (portrait: the sensor's long side is horizontal in the sensor frame), else along y.
     * Null when the box touches the edge along that axis (it may be cut off) or is degenerate.
     */
    fun estimate(x: Double, y: Double, w: Double, h: Double, frameW: Int, frameH: Int, rotationDegrees: Int,
                 f: FocalPx, prior: SizePrior, fromDetector: Boolean, cfg: DistanceConfig = DistanceConfig()): DistanceMeasurement? {
        val alongX = rotationDegrees == 90 || rotationDegrees == 270
        val ext = if (alongX) w else h
        val lo = if (alongX) x else y
        val size = if (alongX) frameW else frameH
        val focal = if (alongX) f.fx else f.fy
        if (ext <= 0 || prior.meanM <= 0) return null
        if (lo < cfg.edgePx || lo + ext > size - cfg.edgePx) return null
        val z = focal * prior.meanM / ext
        val boxRel = (if (fromDetector) cfg.detectorBoxRel else cfg.motionBoxRel) + cfg.boxPx / ext
        val priorRel = prior.sdM / prior.meanM
        val rel = sqrt(priorRel * priorRel + boxRel * boxRel + f.relSigma * f.relSigma)
        return DistanceMeasurement(DistanceSource.SIZE, z, z * rel, priorRel = priorRel, detail =
            String.format(java.util.Locale.US, "%s %.2f±%.2f m over %.1f px (%s box), f %.1f px", prior.cls.lowercase(), prior.meanM, prior.sdM, ext,
                if (fromDetector) "detector" else "motion", focal))
    }
}

/** The outcome of reading the lens's focus distance: a measurement, or why there is none (MASTER_PROMPT: "say so"). */
@Serializable
data class FocusOutcome(val measurement: DistanceMeasurement?, val reason: String)

object FocusDistance {
    const val AF_STATE_PASSIVE_FOCUSED = 2
    const val AF_STATE_FOCUSED_LOCKED = 4

    /**
     * LENS_FOCUS_DISTANCE [diopters] → Z = 1/D m (measured from the front of the lens, along the axis), used only when the
     * lens can focus, its calibration is APPROXIMATE or CALIBRATED, and AF has locked ([afState] FOCUSED_LOCKED: after a
     * focus action on the object's box). [radialRate]: |Ż/Z| (1/s) of the object, for the motion during the AF latency.
     */
    fun estimate(diopters: Float?, afState: Int?, lens: LensProfile, radialRate: Double, cfg: DistanceConfig = DistanceConfig()): FocusOutcome {
        if (!lens.hasAutofocus) return FocusOutcome(null, "lens ${lens.id} is fixed-focus: no focus distance")
        when (lens.focusDistanceCalibration) {
            "APPROXIMATE", "CALIBRATED" -> Unit
            null -> return FocusOutcome(null, "lens ${lens.id}: focus calibration not reported: focus ignored")
            else -> return FocusOutcome(null, "lens ${lens.id}: focus calibration ${lens.focusDistanceCalibration}: focus ignored")
        }
        if (afState != AF_STATE_FOCUSED_LOCKED) return FocusOutcome(null, "AF not locked on the object (state ${afState ?: "–"})")
        val d = diopters?.toDouble() ?: return FocusOutcome(null, "no focus distance in the frame")
        val dh = lens.hyperfocalDiopters?.toDouble()?.takeIf { it > 0 } ?: return FocusOutcome(null, "lens ${lens.id}: no hyperfocal distance: focus ignored")
        if (d <= dh) return FocusOutcome(null, String.format(java.util.Locale.US, "focused at %.3f D, beyond the hyperfocal distance (%.1f m): only far, no value", d, 1 / dh))
        val cal = if (lens.focusDistanceCalibration == "APPROXIMATE") cfg.focusCalApproxHyperfocals * dh else 0.0
        val sigmaD = sqrt(dh * dh / 3 + cal * cal)
        // d ln Z = −dD / D; plus the object's own motion during the AF latency
        val logSigma = sqrt((sigmaD / d) * (sigmaD / d) + (radialRate * cfg.afLatencyS).let { it * it })
        val z = 1 / d
        return FocusOutcome(DistanceMeasurement(DistanceSource.FOCUS, z, z * logSigma, detail =
            String.format(java.util.Locale.US, "focus %.3f D (%s), depth of field ±%.3f D", d, lens.focusDistanceCalibration, dh)), "ok")
    }
}

/** Inverse-variance fusion (MASTER_PROMPT Phase 5 task 4), in ln Z: the errors are relative, so the log keeps it unbiased. */
object DistanceFusion {
    @Serializable
    data class Fused(val depthM: Double, val sigmaM: Double, val weights: List<Double>) {
        val logSigma: Double get() = sigmaM / depthM
    }

    fun inverseVariance(ms: List<DistanceMeasurement>): Fused? {
        val ok = ms.filter { it.depthM > 0 && it.sigmaM > 0 && it.depthM.isFinite() && it.sigmaM.isFinite() }
        if (ok.isEmpty()) return null
        val w = ok.map { 1 / (it.logSigma * it.logSigma) }
        val sw = w.sum()
        val u = ok.indices.sumOf { w[it] * ln(ok[it].depthM) } / sw
        val z = exp(u)
        return Fused(z, z / sqrt(sw), w.map { it / sw })
    }
}

/**
 * A track's distance over time (MASTER_PROMPT Phase 5 task 4, "feed Z into the track's state, smooth over time"): a
 * Kalman filter on x = [u, b], u = ln Z and b = ln(H_true / H_prior), the object's own size against its class prior.
 *  - A size measurement sees u − b (f·H_prior/h = Z·H_prior/H_true) with its box and focal-length noise; b starts at
 *    0 ± the prior's relative spread and never drifts. So repeated size measurements average their noise but not the
 *    prior's error: one person is 1.60 m tall on every frame.
 *  - A focus measurement sees u alone: with both, the filter learns b (the object's real size).
 *  - Between measurements u follows the track's own scale rate (Phase 4): d ln Z/dt = −d ln s/dt, so an approaching
 *    object's distance keeps falling between detector passes; the rate's uncertainty and a small random walk widen it.
 */
class DistanceFilter private constructor(private var u: Double, private var b: Double, private val p: DoubleArray) {
    val depthM: Double get() = exp(u)
    val logSigma: Double get() = sqrt(max(p[0], 0.0))
    val sigmaM: Double get() = depthM * logSigma
    /** The object's size relative to its prior, exp(b) (1 = as the prior says). */
    val sizeFactor: Double get() = exp(b)
    var sizeUpdates = 0; private set
    var focusUpdates = 0; private set
    private var priorSet = false

    fun predict(dt: Double, scaleRate: Double, scaleRateSigma: Double, cfg: DistanceConfig) {
        if (dt <= 0) return
        u -= scaleRate * dt
        p[0] += (scaleRateSigma * dt).let { it * it } + cfg.logRandomWalk * cfg.logRandomWalk * dt
    }

    /** A measurement z = h·x + noise (variance [r]), h = (1, hb). */
    private fun update(z: Double, hb: Double, r: Double) {
        val ph0 = p[0] + hb * p[1]; val ph1 = p[2] + hb * p[3] // P·hᵀ
        val s = ph0 + hb * ph1 + r
        val k0 = ph0 / s; val k1 = ph1 / s
        val y = z - (u + hb * b)
        u += k0 * y; b += k1 * y
        // P − K·S·Kᵀ (symmetric)
        val p00 = p[0] - k0 * k0 * s; val p01 = p[1] - k0 * k1 * s; val p11 = p[3] - k1 * k1 * s
        p[0] = p00; p[1] = p01; p[2] = p01; p[3] = max(p11, 0.0)
    }

    fun add(m: DistanceMeasurement) {
        when (m.source) {
            DistanceSource.SIZE -> {
                if (!priorSet) { p[3] = m.priorRel * m.priorRel; p[1] = 0.0; p[2] = 0.0; priorSet = true }
                update(ln(m.depthM), -1.0, m.noiseLogSigma * m.noiseLogSigma); sizeUpdates++
            }
            DistanceSource.FOCUS -> { update(ln(m.depthM), 0.0, m.logSigma * m.logSigma); focusUpdates++ }
        }
    }

    companion object {
        /** A broad start (σ of ln Z = 2: a factor of e² either way) at the first measurement, which is then applied. */
        fun start(m: DistanceMeasurement) = DistanceFilter(ln(m.depthM), 0.0, doubleArrayOf(4.0, 0.0, 0.0, 0.0)).also { it.add(m) }
    }
}

/** Range along the line of sight from depth Z at normalised image position (x, y) = ((u − cx)/fx, (v − cy)/fy). */
fun rangeFromDepth(depthM: Double, x: Double, y: Double): Double = depthM * sqrt(1 + x * x + y * y)

internal fun Double.relTo(o: Double) = abs(this - o) / max(abs(o), 1e-12)
