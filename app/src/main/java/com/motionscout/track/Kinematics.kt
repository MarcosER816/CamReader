package com.motionscout.track

import com.motionscout.motion.Intrinsics
import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/** Radial motion of a track, from its scale rate (D-046). */
enum class Radial { APPROACHING, RECEDING, LATERAL }

/**
 * Per-track 3D motion in the camera frame (D-046; MASTER_PROMPT §0.4). Camera axes: x right and y down in the analysis
 * frame (sensor orientation), z forward along the optical axis. A point at depth Z seen at normalised image coordinates
 * (x, y) = ((u − cx)/f, (v − cy)/f) is P = Z·(x, y, 1), so
 *   Ṗ / Z = (Ż/Z)·(x, y, 1) + (ẋ, ẏ, 0),
 * where (ẋ, ẏ) = compensated pixel velocity ÷ focal length (rad/s at the image centre: the "angular velocity") and
 * Ż/Z = −(ds/dt)/s from the linear size s (s ∝ 1/Z). [vPerZ] is Ṗ / Z (1/s); [metric] multiplies by Z once the
 * distance is known. τ = s/(ds/dt) is the time to contact (+ approaching, − receding).
 */
@Serializable
data class Motion3d(
    /** (ẋ, ẏ): compensated pixel velocity ÷ focal length, rad/s; null without intrinsics. */
    val angularX: Double?,
    val angularY: Double?,
    /** Rate of change of the line of sight's direction (true angle, off-centre too), deg/s; null without intrinsics. */
    val angularSpeedDegS: Double?,
    /** d(ln s)/dt of the linear size s, 1/s, and its standard deviation. */
    val scaleRate: Double,
    val scaleRateSigma: Double,
    /** Ż/Z = −scaleRate, 1/s. */
    val radialRate: Double,
    /** Time to contact τ = s/(ds/dt) = 1/scaleRate, s (+ approaching, − receding); null when |rate| < 1e-6. */
    val ttcS: Double?,
    val radial: Radial,
    /** Ṗ/Z in the camera frame (1/s): multiply by the distance Z (m) for m/s; null without intrinsics. */
    val vPerZ: List<Double>?,
) {
    /** Metric velocity (m/s, camera frame) once the distance [z] (m) is known; null without intrinsics. */
    fun metric(z: Double): List<Double>? = vPerZ?.map { it * z }
}

/** Thresholds of the approaching / receding flag (D-046). */
data class RadialConfig(
    /** |d ln s/dt| (1/s) needed to call a track approaching or receding: τ shorter than 1/this (12.5 s). */
    val rateMin: Double = 0.08,
    /** ... and this many standard deviations of the rate estimate ... */
    val sigmas: Double = 2.0,
    /** ... and once flagged, it stays until the rate falls below this share of the entry threshold (hysteresis). */
    val keepFraction: Double = 0.5,
)

object Kinematics {
    /**
     * [cx], [cy], [vx], [vy]: centre and own (camera-compensated) velocity, work px and px/s; [rate], [rateSigma]: the
     * size filter's d(ln s)/dt; [prev]: the flag of the last frame (hysteresis).
     */
    fun of(cx: Double, cy: Double, vx: Double, vy: Double, rate: Double, rateSigma: Double, k: Intrinsics?,
           prev: Radial, cfg: RadialConfig = RadialConfig()): Motion3d {
        val enter = max(cfg.rateMin, cfg.sigmas * rateSigma)
        val keep = enter * cfg.keepFraction
        val radial = when {
            rate > enter -> Radial.APPROACHING
            rate < -enter -> Radial.RECEDING
            prev == Radial.APPROACHING && rate > keep -> Radial.APPROACHING
            prev == Radial.RECEDING && rate < -keep -> Radial.RECEDING
            else -> Radial.LATERAL
        }
        val ttc = if (abs(rate) < 1e-6) null else 1.0 / rate
        if (k == null) return Motion3d(null, null, null, rate, rateSigma, -rate, ttc, radial, null)
        val x = (cx - k.cx) / k.fx; val y = (cy - k.cy) / k.fy
        val xd = vx / k.fx; val yd = vy / k.fy
        // Direction n = p/|p| with p = (x, y, 1): |ṅ| = |ṗ − n(n·ṗ)| / |p|, ṗ = (ẋ, ẏ, 0).
        val pn = sqrt(x * x + y * y + 1)
        val dot = (x * xd + y * yd) / pn
        val ex = xd - x / pn * dot; val ey = yd - y / pn * dot; val ez = -1 / pn * dot
        val angSpeed = Math.toDegrees(sqrt(ex * ex + ey * ey + ez * ez) / pn)
        val zr = -rate
        return Motion3d(xd, yd, angSpeed, rate, rateSigma, zr, ttc, radial, listOf(xd + x * zr, yd + y * zr, zr))
    }
}
