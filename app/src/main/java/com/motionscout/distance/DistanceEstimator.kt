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
    /** The distance filter's random walk in ln Z (1/√s), on top of its rate's own uncertainty. */
    val logRandomWalk: Double = 0.05,
    /**
     * How fast Ż/Z may change (1/s per √s). It sets how well the rate is known: with detector boxes at 10 Hz (5 %), about
     * ±0.07/s at 0.1 (computed: steady-state Kalman); 0.3 would leave ±0.19/s, no better than not knowing it.
     */
    val rateWalk: Double = 0.1,
    /** Ż/Z at a track's first measurement: 0 ± this (1/s; 0.5: 5 m/s at 10 m). */
    val rateStart: Double = 0.5,
    /** Size measurements refused by the gate this many times in a row start the track's filter again (no lock-out). */
    val gateRestartAfter: Int = 3,
    /** A track's distance is shown once its σ is below this share of the distance. */
    val showMaxRel: Double = 0.6,
    /**
     * Gravity (review pass): an upright object's height is measured along the image axis the vertical is within this
     * many degrees of; between the two axes the box mixes height and width, and there is no size estimate.
     */
    val rollMaxDeg: Double = 30.0,
    /** ... and none when the camera points more than this many degrees up or down. */
    val pitchMaxDeg: Double = 60.0,
    /** Accelerometer samples averaged for gravity (ns): steps (about 2 Hz) average out over a second. */
    val gravityWindowNs: Long = 1_000_000_000L,
    /**
     * Outlier gate (review pass): a measurement further than this many σ (its own and the filter's) from what the
     * track's filter expects is not used: a motion box over part of the object, AF on the background.
     */
    val gateSigmas: Double = 3.0,
)

object SizeDistance {
    /**
     * Z = f × H × k / h (pinhole, MASTER_PROMPT Phase 5 task 2) from a box ([x], [y], [w], [h] in [frameW] × [frameH]
     * work px) of an upright object of real height [prior].
     *  - [vertical]: the world's vertical in camera axes ([Upright.cameraVertical], from gravity). The height runs along
     *    the image axis the vertical is closest to; k is its foreshortening when the phone is tilted up or down
     *    ([Upright.foreshortening]). Null when the vertical lies between the axes or along the view.
     *  - Without gravity (replays): along the frame's x axis when the frame is shown rotated by 90° or 270° (the app is
     *    portrait: the sensor's long side is the phone's vertical), else along y; k = 1.
     * Null when the box touches the edge along that axis (it may be cut off) or is degenerate.
     */
    fun estimate(x: Double, y: Double, w: Double, h: Double, frameW: Int, frameH: Int, rotationDegrees: Int,
                 f: FocalPx, prior: SizePrior, fromDetector: Boolean, cfg: DistanceConfig = DistanceConfig(),
                 vertical: DoubleArray? = null): DistanceMeasurement? {
        val axis = if (vertical != null) Upright.axis(vertical, cfg.rollMaxDeg, cfg.pitchMaxDeg) ?: return null
            else if (rotationDegrees == 90 || rotationDegrees == 270) Upright.Axis.X else Upright.Axis.Y
        val alongX = axis == Upright.Axis.X
        val ext = if (alongX) w else h
        val lo = if (alongX) x else y
        val size = if (alongX) frameW else frameH
        val focal = if (alongX) f.fx else f.fy
        if (ext <= 0 || prior.meanM <= 0) return null
        if (lo < cfg.edgePx || lo + ext > size - cfg.edgePx) return null
        val k = if (vertical == null) 1.0 else
            Upright.foreshortening(vertical, axis, if (alongX) (x + w / 2 - f.cx) / f.fx else (y + h / 2 - f.cy) / f.fy)
        if (k < 0.2) return null
        val z = focal * prior.meanM * k / ext
        val boxRel = (if (fromDetector) cfg.detectorBoxRel else cfg.motionBoxRel) + cfg.boxPx / ext
        val priorRel = prior.sdM / prior.meanM
        val rel = sqrt(priorRel * priorRel + boxRel * boxRel + f.relSigma * f.relSigma)
        return DistanceMeasurement(DistanceSource.SIZE, z, z * rel, priorRel = priorRel, detail =
            String.format(java.util.Locale.US, "%s %.2f±%.2f m over %.1f px (%s box), f %.1f px, along %s%s", prior.cls.lowercase(), prior.meanM, prior.sdM, ext,
                if (fromDetector) "detector" else "motion", focal, if (alongX) "x" else "y", if (vertical == null) "" else String.format(java.util.Locale.US, ", tilt factor %.3f", k)))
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
 * Kalman filter on x = [u, v, b], u = ln Z, v = du/dt = Ż/Z, b = ln(H_true / H_prior), the object's own size against its
 * class prior.
 *  - A size measurement sees u − b (f·H_prior/h = Z·H_prior/H_true) with its box and focal-length noise; b starts at
 *    0 ± the prior's relative spread and never drifts. So repeated size measurements average their noise but not the
 *    prior's error: one person is 1.60 m tall on every frame.
 *  - A focus measurement sees u alone: with both, the filter learns b (the object's real size).
 *  - v is learned from the measurements themselves (review pass): the Phase 4 scale rate of the motion boxes drove the
 *    distance far off on the public clips (a car the detector saw at 3.5 m reached 0.5 m), and the outlier gate then
 *    refused the right boxes. u follows v between measurements; v may change by [DistanceConfig.rateWalk] per √s.
 */
class DistanceFilter private constructor(private var u: Double, private var v: Double, private var b: Double, private val p: DoubleArray) {
    val depthM: Double get() = exp(u)
    val logSigma: Double get() = sqrt(max(p[0], 0.0))
    val sigmaM: Double get() = depthM * logSigma
    /** Ż/Z (1/s) from the distances: negative while approaching. */
    val rate: Double get() = v
    val rateSigma: Double get() = sqrt(max(p[4], 0.0))
    /** The object's size relative to its prior, exp(b) (1 = as the prior says). */
    val sizeFactor: Double get() = exp(b)
    var sizeUpdates = 0; private set
    var focusUpdates = 0; private set
    private var priorSet = false

    /** x ← F x, P ← F P Fᵀ + Q, F = [[1, dt, 0], [0, 1, 0], [0, 0, 1]]. P is row-major 3 × 3. */
    fun predict(dt: Double, cfg: DistanceConfig) {
        if (dt <= 0) return
        u += v * dt
        val p00 = p[0] + 2 * dt * p[1] + dt * dt * p[4]
        val p01 = p[1] + dt * p[4]
        val p02 = p[2] + dt * p[5]
        p[0] = p00 + cfg.logRandomWalk * cfg.logRandomWalk * dt
        p[1] = p01; p[3] = p01; p[2] = p02; p[6] = p02
        p[4] += cfg.rateWalk * cfg.rateWalk * dt
    }

    private fun h(m: DistanceMeasurement) = if (m.source == DistanceSource.SIZE) -1.0 else 0.0
    private fun r(m: DistanceMeasurement) = if (m.source == DistanceSource.SIZE) m.noiseLogSigma * m.noiseLogSigma else m.logSigma * m.logSigma

    /** How many σ [m] is from what the filter expects (its innovation over √S). */
    fun innovationSigmas(m: DistanceMeasurement): Double {
        val hb = h(m)
        val pb = if (m.source == DistanceSource.SIZE && !priorSet) m.priorRel * m.priorRel else p[8]
        val cross = if (m.source == DistanceSource.SIZE && !priorSet) 0.0 else p[2]
        val s = p[0] + 2 * hb * cross + hb * hb * pb + r(m)
        return abs(ln(m.depthM) - (u + hb * b)) / sqrt(max(s, 1e-12))
    }

    /** A measurement z = h·x + noise (variance [r]), h = (1, 0, hb). */
    private fun update(z: Double, hb: Double, r: Double) {
        val ph = DoubleArray(3) { i -> p[3 * i] + hb * p[3 * i + 2] } // P·hᵀ
        val s = ph[0] + hb * ph[2] + r
        val y = z - (u + hb * b)
        u += ph[0] / s * y; v += ph[1] / s * y; b += ph[2] / s * y
        for (i in 0 until 3) for (j in 0 until 3) p[3 * i + j] -= ph[i] * ph[j] / s // P − K S Kᵀ
        p[8] = max(p[8], 0.0)
    }

    fun add(m: DistanceMeasurement) {
        when (m.source) {
            DistanceSource.SIZE -> {
                if (!priorSet) { p[8] = m.priorRel * m.priorRel; p[2] = 0.0; p[6] = 0.0; p[5] = 0.0; p[7] = 0.0; priorSet = true }
                update(ln(m.depthM), -1.0, r(m)); sizeUpdates++
            }
            DistanceSource.FOCUS -> { update(ln(m.depthM), 0.0, r(m)); focusUpdates++ }
        }
    }

    companion object {
        /**
         * A broad start at the first measurement, which is then applied: σ of ln Z = 2 (a factor of e² either way), the
         * rate 0 ± [DistanceConfig.rateStart] per second.
         */
        fun start(m: DistanceMeasurement, cfg: DistanceConfig = DistanceConfig()) =
            DistanceFilter(ln(m.depthM), 0.0, 0.0, doubleArrayOf(4.0, 0.0, 0.0, 0.0, cfg.rateStart * cfg.rateStart, 0.0, 0.0, 0.0, 0.0)).also { it.add(m) }
    }
}

/** Range along the line of sight from depth Z at normalised image position (x, y) = ((u − cx)/fx, (v − cy)/fy). */
fun rangeFromDepth(depthM: Double, x: Double, y: Double): Double = depthM * sqrt(1 + x * x + y * y)

internal fun Double.relTo(o: Double) = abs(this - o) / max(abs(o), 1e-12)
