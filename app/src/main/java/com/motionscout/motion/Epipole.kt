package com.motionscout.motion

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * The epipole of a frame pair: where the camera is heading, seen in the current frame (the focus of expansion, the
 * "vanishing point" of a walk), D-040.
 *
 * After the background homography (one plane, plus the camera's rotation) has been removed, what is left of a STATIC
 * point is parallax, and parallax always points along the line through the point and the epipole (plane + parallax:
 * Irani & Anandan, IEEE TPAMI 20(6), 1998). Something that really moves leaves that line. So:
 *  1. Feature residuals r = dst − H·src (current frame, work px; [EpipoleTracker] measures them over 8 frames) that
 *     are clearly non-zero are parallax or movers.
 *  2. RANSAC over pairs of them: two lines (point, point + r) meet at a candidate epipole (homogeneous: it may be at
 *     infinity, when the camera moves sideways). Inliers: residual within [MotionConfig.epipolePerpTolPx] of the line
 *     to the candidate.
 *  3. Accepted only with enough inliers, most of the parallax features, spread over the frame (a single moving object
 *     is all in one place; a walk's parallax is everywhere), and a median inlier parallax showing that the camera
 *     really travels (standing with the phone in hand leaves ~1.7 px over 8 frames, walking ≥ 3). Refined by least
 *     squares over the inliers.
 * The inliers are kept, so a blob can be judged on evidence from OUTSIDE itself ([supportsWithout]).
 */
class Epipole(
    /** Homogeneous (x, y, w), |·| = 1; w = 0: at infinity (sideways motion). */
    val e: DoubleArray,
    val inlierX: DoubleArray, val inlierY: DoubleArray,
    val parallaxFeatures: Int,
    /** Median length (work px) of the inliers' parallax over the baseline: how strongly the camera translates. */
    val medianParallaxPx: Double,
    private val cfg: MotionConfig, private val width: Int, private val height: Int,
) {
    val inliers get() = inlierX.size

    /** The epipole in image px, or null when it is (nearly) at infinity. */
    val point: Pair<Double, Double>? get() = if (abs(e[2]) < 1e-9) null else (e[0] / e[2]) to (e[1] / e[2])

    /** Unit direction of the epipolar line at (x, y) (sign arbitrary), or null right at the epipole. */
    fun direction(x: Double, y: Double): Pair<Double, Double>? {
        val dx = e[0] - e[2] * x; val dy = e[1] - e[2] * y
        val n = hypot(dx, dy)
        // Within ~2 px of the epipole the line's direction is undefined.
        if (n < 2.0 * abs(e[2]) || n == 0.0) return null
        return (dx / n) to (dy / n)
    }

    /** |component of (vx, vy) across the epipolar line at (x, y)|: what parallax can't explain. */
    fun across(x: Double, y: Double, vx: Double, vy: Double): Double {
        val d = direction(x, y) ?: return 0.0
        return abs(vx * d.second - vy * d.first)
    }

    /**
     * Signed component of (vx, vy) across the epipolar line at (x, y); positive = clockwise from the direction away
     * from the epipole, so the sign stays the same while a thing keeps moving the same way.
     */
    fun acrossSigned(x: Double, y: Double, vx: Double, vy: Double): Double {
        val d = direction(x, y) ?: return 0.0
        val s = if (e[2] < 0) -1.0 else 1.0 // d points towards the epipole for e[2] > 0
        return -s * (vx * d.second - vy * d.first)
    }

    /** Is the epipole still supported by the inliers outside box (x0, y0, x1, y1) (grown by a margin)? */
    fun supportsWithout(x0: Double, y0: Double, x1: Double, y1: Double): Boolean {
        val m = 4.0
        val keep = inlierX.indices.filter { i -> inlierX[i] < x0 - m || inlierX[i] > x1 + m || inlierY[i] < y0 - m || inlierY[i] > y1 + m }
        return accepted(keep.size, parallaxFeatures, keep.map { inlierX[it] }, keep.map { inlierY[it] }, cfg, width, height)
    }

    companion object {
        /** [src], [dst]: matched features (x, y interleaved), previous → current frame; [h]: previous → current, row-major. */
        /** [hint]: the previous epipole (moved into this frame), tried as one more hypothesis: the heading changes slowly. */
        /** [walking]: the accelerometer shows steps (D-043), so less parallax is needed to accept the camera as travelling. */
        fun estimate(h: DoubleArray, src: DoubleArray, dst: DoubleArray, width: Int, height: Int, cfg: MotionConfig, seed: Long = 1, hint: DoubleArray? = null,
                     walking: Boolean = false): Epipole? {
            val n = src.size / 2
            val px = ArrayList<Double>(); val py = ArrayList<Double>(); val rx = ArrayList<Double>(); val ry = ArrayList<Double>()
            for (i in 0 until n) {
                val (hx, hy) = BlobAssociator.apply(h, src[2 * i], src[2 * i + 1])
                val x = dst[2 * i]; val y = dst[2 * i + 1]
                val dx = x - hx; val dy = y - hy
                if (hypot(dx, dy) >= cfg.epipoleMinParallaxPx) { px += x; py += y; rx += dx; ry += dy }
            }
            val m = px.size
            if (m < cfg.epipoleMinInliers) return null
            // Line through p along r, homogeneous, normalised so that l·(x, y, 1) is a distance in px.
            val lines = Array(m) { i ->
                val a = -ry[i]; val b = rx[i]; val nn = hypot(a, b)
                doubleArrayOf(a / nn, b / nn, -(a * px[i] + b * py[i]) / nn)
            }
            val len = DoubleArray(m) { hypot(rx[it], ry[it]) }
            val tol = DoubleArray(m) { cfg.epipolePerpTolPx + cfg.epipolePerpTolFraction * len[it] }
            val buf = IntArray(m)
            // Same test as [direction] / [across], on plain arrays (runs 150 × m times).
            fun inliersOf(e: DoubleArray): IntArray {
                var k = 0
                for (i in 0 until m) {
                    val dx = e[0] - e[2] * px[i]; val dy = e[1] - e[2] * py[i]
                    val n = hypot(dx, dy)
                    if (n < 2.0 * abs(e[2]) || n == 0.0) continue
                    if (abs(rx[i] * dy - ry[i] * dx) <= tol[i] * n) buf[k++] = i
                }
                return buf.copyOf(k)
            }
            val rnd = java.util.Random(seed)
            var best = hint?.let { inliersOf(normalise(it)) } ?: IntArray(0)
            repeat(cfg.epipoleRansacIterations) {
                val a = rnd.nextInt(m); var b = rnd.nextInt(m - 1); if (b >= a) b++
                val e = cross(lines[a], lines[b]); if (norm(e) == 0.0) return@repeat
                val ins = inliersOf(normalise(e))
                if (ins.size > best.size) best = ins
            }
            if (!accepted(best.size, m, best.map { px[it] }, best.map { py[it] }, cfg, width, height)) return null
            // Least squares: the e minimising Σ (l_i·e)² over the inliers, |e| = 1 (smallest eigenvector of LᵀL).
            val s = DoubleArray(9)
            for (i in best) for (r in 0..2) for (c in 0..2) s[3 * r + c] += lines[i][r] * lines[i][c]
            val refined = smallestEigenvector(s)
            val ins = inliersOf(refined).let { if (it.size >= best.size) it else null }
            val e = if (ins != null) refined else bestFit(lines, best)
            val use = ins ?: best
            if (!accepted(use.size, m, use.map { px[it] }, use.map { py[it] }, cfg, width, height)) return null
            val med = use.map { hypot(rx[it], ry[it]) }.sorted()[use.size / 2]
            // Handheld sway also leaves some parallax; only a camera that really travels (walking, riding) leaves this much.
            if (med < (if (walking) cfg.epipoleWalkMinMedianParallaxPx else cfg.epipoleMinMedianParallaxPx)) return null
            return Epipole(e, DoubleArray(use.size) { px[use[it]] }, DoubleArray(use.size) { py[use[it]] }, m, med, cfg, width, height)
        }

        private fun bestFit(lines: Array<DoubleArray>, idx: IntArray): DoubleArray = normalise(cross(lines[idx[0]], lines[idx[1]]))

        /** Enough inliers, most of the parallax features, spread over at least [MotionConfig.epipoleMinCells] grid cells. */
        internal fun accepted(inliers: Int, parallax: Int, xs: List<Double>, ys: List<Double>, cfg: MotionConfig, w: Int, h: Int): Boolean {
            if (inliers < cfg.epipoleMinInliers || inliers < cfg.epipoleMinInlierRatio * parallax) return false
            val cells = HashSet<Int>()
            for (i in xs.indices) cells += minOf((ys[i] * cfg.gridRows / h).toInt(), cfg.gridRows - 1) * cfg.gridCols + minOf((xs[i] * cfg.gridCols / w).toInt(), cfg.gridCols - 1)
            return cells.size >= cfg.epipoleMinCells
        }

        fun cross(a: DoubleArray, b: DoubleArray) = doubleArrayOf(a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0])
        private fun norm(v: DoubleArray) = sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2])
        fun normalise(v: DoubleArray): DoubleArray { val n = norm(v); return doubleArrayOf(v[0] / n, v[1] / n, v[2] / n) }

        /** Eigenvector of the smallest eigenvalue of a symmetric 3×3 matrix (Jacobi rotations). */
        internal fun smallestEigenvector(s: DoubleArray): DoubleArray {
            val a = s.copyOf(); val v = doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0)
            repeat(50) {
                var p = 0; var q = 1; var big = abs(a[1])
                if (abs(a[2]) > big) { p = 0; q = 2; big = abs(a[2]) }
                if (abs(a[5]) > big) { p = 1; q = 2; big = abs(a[5]) }
                if (big < 1e-15) return@repeat
                val app = a[4 * p]; val aqq = a[4 * q]; val apq = a[3 * p + q]
                val theta = 0.5 * kotlin.math.atan2(2 * apq, aqq - app)
                val c = kotlin.math.cos(theta); val sn = kotlin.math.sin(theta)
                for (k in 0..2) { // A ← Jᵀ A J, V ← V J (J rotates columns p, q)
                    val akp = a[3 * k + p]; val akq = a[3 * k + q]
                    a[3 * k + p] = c * akp - sn * akq; a[3 * k + q] = sn * akp + c * akq
                }
                for (k in 0..2) {
                    val apk = a[3 * p + k]; val aqk = a[3 * q + k]
                    a[3 * p + k] = c * apk - sn * aqk; a[3 * q + k] = sn * apk + c * aqk
                }
                for (k in 0..2) {
                    val vkp = v[3 * k + p]; val vkq = v[3 * k + q]
                    v[3 * k + p] = c * vkp - sn * vkq; v[3 * k + q] = sn * vkp + c * vkq
                }
            }
            val i = (0..2).minBy { a[4 * it] }
            return normalise(doubleArrayOf(v[i], v[3 + i], v[6 + i]))
        }
    }
}
