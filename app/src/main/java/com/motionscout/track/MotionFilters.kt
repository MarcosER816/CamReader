package com.motionscout.track

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Centre motion of one track (D-046): an interacting multiple model (IMM, Blom & Bar-Shalom 1988) filter over
 * constant velocity (CV) and coordinated turn (CT) models, on the state [x, y, vx, vy, ω] in work px, px/s and rad/s,
 * in the current frame's image coordinates (sensor orientation). With [imm] false it is a plain CV Kalman filter
 * (the comparison D-046 records).
 *
 * CT is the turn at a constant rate: the velocity turns at ω, v̇x = −ω·vy, v̇y = ω·vx (Pulford 2015, eq. 11); its
 * exact solution over a step T is used (sin ωT/ω, (1 − cos ωT)/ω terms; checked against numerical integration in
 * MotionFiltersTest). CV is the same state with ω forced to 0.
 *
 * Process noise is scale-relative: an object's image acceleration and its size both grow as 1/distance, so the noise
 * densities are in object sizes (√(w·h)) rather than pixels, and one tuning fits near and far objects.
 */
class CentreFilter private constructor(
    private val imm: Boolean,
    private val p: FilterParams,
    private val xs: Array<DoubleArray>,
    private val ps: Array<DoubleArray>,
    private val mu: DoubleArray,
) {
    val models get() = xs.size

    /** Combined state [x, y, vx, vy, ω] and its 5×5 covariance (moment-matched mixture). */
    fun mean(): DoubleArray = DoubleArray(N) { i -> xs.indices.sumOf { j -> mu[j] * xs[j][i] } }

    fun cov(): DoubleArray {
        val m = mean(); val out = DoubleArray(N * N)
        for (j in xs.indices) {
            val d = DoubleArray(N) { xs[j][it] - m[it] }
            for (a in 0 until N) for (b in 0 until N) out[a * N + b] += mu[j] * (ps[j][a * N + b] + d[a] * d[b])
        }
        return out
    }

    /** Probability of the turn model (0 without IMM). */
    val turnProb: Double get() = if (imm) mu[1] else 0.0

    fun copy() = CentreFilter(imm, p, Array(xs.size) { xs[it].copyOf() }, Array(ps.size) { ps[it].copyOf() }, mu.copyOf())

    /**
     * D-055: the object was found standing still (appearance hold at its last box): its velocity and turn rate are scaled
     * by [keep] (0..1), so the box stops with it instead of sliding on for the frames the filter needs to learn it.
     */
    fun settle(keep: Double) {
        for (x in xs) { x[2] *= keep; x[3] *= keep; x[4] *= keep }
    }

    /** D-066: from now on it goes straight on with this velocity (px/s). */
    fun go(vx: Double, vy: Double) { for (x in xs) { x[2] = vx; x[3] = vy; x[4] = 0.0 } }

    /**
     * Camera compensation: [h] (row-major 3×3, previous → current frame pixels) moves the position; its Jacobian at the
     * position moves the velocity (own motion is carried along with the background) and the covariance.
     */
    fun warp(h: DoubleArray) {
        for (j in xs.indices) {
            val x = xs[j]
            val wz = h[6] * x[0] + h[7] * x[1] + h[8]
            val u = (h[0] * x[0] + h[1] * x[1] + h[2]) / wz
            val v = (h[3] * x[0] + h[4] * x[1] + h[5]) / wz
            // d(u, v)/d(x, y) of the projective map
            val j00 = (h[0] - u * h[6]) / wz; val j01 = (h[1] - u * h[7]) / wz
            val j10 = (h[3] - v * h[6]) / wz; val j11 = (h[4] - v * h[7]) / wz
            val vx = j00 * x[2] + j01 * x[3]; val vy = j10 * x[2] + j11 * x[3]
            x[0] = u; x[1] = v; x[2] = vx; x[3] = vy
            val a = SmallMat.eye(N)
            a[0] = j00; a[1] = j01; a[N] = j10; a[N + 1] = j11
            a[2 * N + 2] = j00; a[2 * N + 3] = j01; a[3 * N + 2] = j10; a[3 * N + 3] = j11
            ps[j] = SmallMat.sandwich(a, ps[j], N)
        }
    }

    /** IMM interaction (mixing) and the models' predictions over [dt] seconds; [size] scales the process noise. */
    fun predict(dt: Double, size: Double) {
        if (dt <= 0) return
        if (imm) mix(dt)
        for (j in xs.indices) {
            val (f, fx) = transition(j, xs[j], dt)
            ps[j] = SmallMat.add(SmallMat.sandwich(f, ps[j], N), processNoise(j, dt, size))
            xs[j] = fx
        }
    }

    private fun mix(dt: Double) {
        val sw = 1 - exp(-dt / p.switchTimeS) // probability of changing model during dt
        val pij = arrayOf(doubleArrayOf(1 - sw, sw), doubleArrayOf(sw, 1 - sw))
        val cbar = DoubleArray(2) { j -> pij[0][j] * mu[0] + pij[1][j] * mu[1] }
        val nx = Array(2) { DoubleArray(N) }; val np = Array(2) { DoubleArray(N * N) }
        for (j in 0 until 2) {
            val w = DoubleArray(2) { i -> pij[i][j] * mu[i] / max(cbar[j], 1e-300) }
            for (i in 0 until 2) for (a in 0 until N) nx[j][a] += w[i] * xs[i][a]
            for (i in 0 until 2) {
                val d = DoubleArray(N) { xs[i][it] - nx[j][it] }
                for (a in 0 until N) for (b in 0 until N) np[j][a * N + b] += w[i] * (ps[i][a * N + b] + d[a] * d[b])
            }
        }
        for (j in 0 until 2) { xs[j] = nx[j]; ps[j] = np[j]; mu[j] = cbar[j] }
    }

    /** (Jacobian, predicted state) of model [j] over [t]. */
    private fun transition(j: Int, x: DoubleArray, t: Double): Pair<DoubleArray, DoubleArray> {
        val f = SmallMat.eye(N)
        if (j == 0) { // CV: ω forced to 0
            f[0 * N + 2] = t; f[1 * N + 3] = t; f[4 * N + 4] = 0.0
            return f to doubleArrayOf(x[0] + x[2] * t, x[1] + x[3] * t, x[2], x[3], 0.0)
        }
        val w = x[4]; val vx = x[2]; val vy = x[3]
        val wt = w * t
        val s = sin(wt); val c = cos(wt)
        // a = sin(ωT)/ω, b = (1 − cos ωT)/ω and their derivatives in ω; series near ω = 0
        val a: Double; val b: Double; val da: Double; val db: Double
        if (kotlin.math.abs(wt) < 1e-4) {
            a = t - w * w * t * t * t / 6; b = w * t * t / 2
            da = -w * t * t * t / 3; db = t * t / 2 - w * w * t * t * t * t / 8
        } else {
            a = s / w; b = (1 - c) / w
            da = t * c / w - s / (w * w); db = t * s / w - (1 - c) / (w * w)
        }
        val nx = doubleArrayOf(x[0] + a * vx - b * vy, x[1] + b * vx + a * vy, c * vx - s * vy, s * vx + c * vy, w)
        f[0 * N + 2] = a; f[0 * N + 3] = -b; f[0 * N + 4] = da * vx - db * vy
        f[1 * N + 2] = b; f[1 * N + 3] = a; f[1 * N + 4] = db * vx + da * vy
        f[2 * N + 2] = c; f[2 * N + 3] = -s; f[2 * N + 4] = -t * s * vx - t * c * vy
        f[3 * N + 2] = s; f[3 * N + 3] = c; f[3 * N + 4] = t * c * vx - t * s * vy
        return f to nx
    }

    private fun processNoise(j: Int, t: Double, size: Double): DoubleArray {
        val qa = if (imm) (if (j == 0) p.cvAccel else p.ctAccel) else p.singleAccel
        val q = (qa * size) * (qa * size) // continuous white-noise acceleration density, (px/s²)²·s
        val out = DoubleArray(N * N)
        val t2 = t * t; val t3 = t2 * t
        for (k in 0..1) {
            out[k * N + k] = q * t3 / 3; out[k * N + k + 2] = q * t2 / 2
            out[(k + 2) * N + k] = q * t2 / 2; out[(k + 2) * N + k + 2] = q * t
        }
        out[4 * N + 4] = if (j == 0) OMEGA_FLOOR else p.turnNoise * p.turnNoise * t
        return out
    }

    /** Predicted position covariance (2×2) plus the measurement noise of a box of [size] px. */
    fun innovationCov(size: Double): DoubleArray {
        val c = cov(); val r = measVar(size)
        return doubleArrayOf(c[0] + r, c[1], c[N], c[N + 1] + r)
    }

    fun measVar(size: Double): Double { val s = p.posNoise * size + p.posNoiseMinPx; return s * s }

    /** Kalman update of every model with the measured centre; model probabilities from the models' likelihoods. */
    fun update(zx: Double, zy: Double, size: Double) {
        val r = measVar(size)
        val logL = DoubleArray(xs.size)
        for (j in xs.indices) {
            val x = xs[j]; val pp = ps[j]
            val y0 = zx - x[0]; val y1 = zy - x[1]
            val s = doubleArrayOf(pp[0] + r, pp[1], pp[N], pp[N + 1] + r)
            val det = SmallMat.det2(s)
            val si = doubleArrayOf(s[3] / det, -s[1] / det, -s[2] / det, s[0] / det)
            // K = P Hᵀ S⁻¹ (5×2): P's first two columns times S⁻¹
            val k = DoubleArray(N * 2)
            for (a in 0 until N) {
                val p0 = pp[a * N]; val p1 = pp[a * N + 1]
                k[a * 2] = p0 * si[0] + p1 * si[2]; k[a * 2 + 1] = p0 * si[1] + p1 * si[3]
            }
            for (a in 0 until N) x[a] += k[a * 2] * y0 + k[a * 2 + 1] * y1
            // Joseph form: (I − KH) P (I − KH)ᵀ + K R Kᵀ
            val ikh = SmallMat.eye(N)
            for (a in 0 until N) { ikh[a * N] -= k[a * 2]; ikh[a * N + 1] -= k[a * 2 + 1] }
            val pk = SmallMat.sandwich(ikh, pp, N)
            for (a in 0 until N) for (b in 0 until N) pk[a * N + b] += r * (k[a * 2] * k[b * 2] + k[a * 2 + 1] * k[b * 2 + 1])
            ps[j] = pk
            logL[j] = -0.5 * (y0 * (si[0] * y0 + si[1] * y1) + y1 * (si[2] * y0 + si[3] * y1)) - 0.5 * ln(max(det, 1e-300)) - ln(2 * PI)
        }
        if (imm) {
            val m = logL.max()
            val w = DoubleArray(2) { mu[it] * exp(logL[it] - m) }
            val sum = w.sum()
            if (sum > 0 && sum.isFinite()) for (j in 0 until 2) mu[j] = (w[j] / sum).coerceIn(MU_FLOOR, 1 - MU_FLOOR)
        }
    }

    companion object {
        const val N = 5
        private const val OMEGA_FLOOR = 1e-6
        private const val MU_FLOOR = 1e-4

        /**
         * A new track at ([x], [y]); [vx], [vy]: a velocity measured elsewhere (Phase 2's own motion, px/s), NaN = none
         * (start at rest). [size] sets the initial velocity uncertainty.
         */
        fun start(x: Double, y: Double, size: Double, p: FilterParams, imm: Boolean, vx: Double = Double.NaN, vy: Double = Double.NaN): CentreFilter {
            val n = if (imm) 2 else 1
            val pos = p.posNoise * size + p.posNoiseMinPx
            val vel = p.initVelSizes * size
            fun p0(turn: Boolean) = DoubleArray(N * N).also {
                it[0] = pos * pos; it[N + 1] = pos * pos; it[2 * N + 2] = vel * vel; it[3 * N + 3] = vel * vel
                it[4 * N + 4] = if (turn) p.initTurn * p.initTurn else OMEGA_FLOOR
            }
            val v0x = if (vx.isFinite()) vx else 0.0; val v0y = if (vy.isFinite()) vy else 0.0
            return CentreFilter(imm, p,
                Array(n) { doubleArrayOf(x, y, v0x, v0y, 0.0) }, Array(n) { p0(it == 1) },
                if (imm) doubleArrayOf(1 - p.initTurnProb, p.initTurnProb) else doubleArrayOf(1.0))
        }
    }
}

/**
 * Apparent size and shape of one track: [ls, vls, lr] with ls = ln √(w·h) (linear size, log), vls = d(ln s)/dt (1/s),
 * lr = ln(w/h). A log scale makes the rate the inverse time-to-contact directly (τ = s/(ds/dt) = 1/vls) and keeps the
 * noise relative (a far object's box jitters by as many per cent as a near one's). The aspect ratio has no velocity, as
 * in SORT/OC-SORT, where r is taken as constant.
 */
class SizeFilter private constructor(private val p: FilterParams, private var x: DoubleArray, private var pp: DoubleArray) {
    val logSize get() = x[0]
    val rate get() = x[1]
    val logAspect get() = x[2]
    val rateSigma get() = sqrt(max(pp[4], 0.0))
    val size get() = exp(x[0])
    fun state() = x.copyOf()
    fun cov() = pp.copyOf()
    fun copy() = SizeFilter(p, x.copyOf(), pp.copyOf())

    /** The size stops changing (its uncertainty stays). */
    fun settle() { x[1] = 0.0 }

    fun predict(dt: Double) {
        if (dt <= 0) return
        val f = doubleArrayOf(1.0, dt, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0)
        x = doubleArrayOf(x[0] + dt * x[1], x[1], x[2])
        val q = p.sizeAccel * p.sizeAccel
        val qn = doubleArrayOf(q * dt * dt * dt / 3, q * dt * dt / 2, 0.0, q * dt * dt / 2, q * dt, 0.0, 0.0, 0.0, p.aspectWalk * p.aspectWalk * dt)
        pp = SmallMat.add(SmallMat.sandwich(f, pp, 3), qn)
    }

    /** Update with a measured box [w] × [h]. */
    fun update(w: Double, h: Double) {
        val z0 = ln(sqrt(max(w * h, 1e-6))); val z1 = ln(max(w, 1e-3) / max(h, 1e-3))
        val y0 = z0 - x[0]; val y1 = z1 - x[2]
        // Robust update: a jump beyond 3 σ (two blobs merging, a box losing half its mask) has its noise raised until
        // it is a 3 σ step, so one bad box can't fake a time to contact.
        fun robust(r: Double, y: Double, prior: Double): Double { val k = y * y / (prior + r); return if (k > 9) r * k / 9 else r }
        val r0 = robust(p.sizeNoise * p.sizeNoise, y0, pp[0]); val r1 = robust(p.aspectNoise * p.aspectNoise, y1, pp[8])
        // H = [[1,0,0],[0,0,1]]
        val s = doubleArrayOf(pp[0] + r0, pp[2], pp[6], pp[8] + r1)
        val det = SmallMat.det2(s)
        val si = doubleArrayOf(s[3] / det, -s[1] / det, -s[2] / det, s[0] / det)
        val k = DoubleArray(6)
        for (a in 0 until 3) {
            val c0 = pp[a * 3]; val c1 = pp[a * 3 + 2]
            k[a * 2] = c0 * si[0] + c1 * si[2]; k[a * 2 + 1] = c0 * si[1] + c1 * si[3]
        }
        x = DoubleArray(3) { a -> x[a] + k[a * 2] * y0 + k[a * 2 + 1] * y1 }
        val ikh = SmallMat.eye(3)
        for (a in 0 until 3) { ikh[a * 3] -= k[a * 2]; ikh[a * 3 + 2] -= k[a * 2 + 1] }
        val np = SmallMat.sandwich(ikh, pp, 3)
        for (a in 0 until 3) for (b in 0 until 3) np[a * 3 + b] += r0 * k[a * 2] * k[b * 2] + r1 * k[a * 2 + 1] * k[b * 2 + 1]
        pp = np
    }

    companion object {
        fun start(w: Double, h: Double, p: FilterParams): SizeFilter {
            val x = doubleArrayOf(ln(sqrt(max(w * h, 1e-6))), 0.0, ln(max(w, 1e-3) / max(h, 1e-3)))
            val pp = doubleArrayOf(p.sizeNoise * p.sizeNoise, 0.0, 0.0, 0.0, p.initRate * p.initRate, 0.0, 0.0, 0.0, p.aspectNoise * p.aspectNoise)
            return SizeFilter(p, x, pp)
        }
    }
}

/** Noise and start values of the track filters (D-046). Sizes are √(w·h) of the box. */
data class FilterParams(
    /** CV model of the IMM: acceleration density in sizes/s^1.5 (nearly constant velocity). */
    val cvAccel: Double = 0.5,
    /** CT model of the IMM. */
    val ctAccel: Double = 0.3,
    /** CT turn-rate noise density, rad/s^1.5. */
    val turnNoise: Double = 1.0,
    /** Mean time (s) before the IMM expects a change of model. */
    val switchTimeS: Double = 1.0,
    val initTurnProb: Double = 0.1,
    /** The single CV filter (no IMM): acceleration density, sizes/s^1.5. */
    val singleAccel: Double = 1.0,
    /** Measured centre noise: this share of the size plus [posNoiseMinPx]. */
    val posNoise: Double = 0.04,
    val posNoiseMinPx: Double = 0.3,
    /** Velocity uncertainty of a new track, sizes/s. */
    val initVelSizes: Double = 2.0,
    /** Turn-rate uncertainty of a new track, rad/s. */
    val initTurn: Double = 1.0,
    /**
     * Size filter: log-size noise per measurement (Phase 2 boxes on Mark's clips: 0.10–0.16, D-046), its rate's
     * random-walk density (1/s^1.5), aspect noise and drift.
     */
    val sizeNoise: Double = 0.12,
    val sizeAccel: Double = 0.05,
    val initRate: Double = 0.5,
    val aspectNoise: Double = 0.1,
    val aspectWalk: Double = 0.2,
)
