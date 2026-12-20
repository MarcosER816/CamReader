package com.motionscout.track

import kotlin.math.abs

/**
 * Tiny dense linear algebra for the track filters (n ≤ 8): row-major [DoubleArray]s, sizes passed explicitly.
 * No allocation tricks: a frame has a few dozen tracks, each a few 5×5 products.
 */
internal object SmallMat {
    fun eye(n: Int) = DoubleArray(n * n).also { for (i in 0 until n) it[i * n + i] = 1.0 }

    /** C(n×m) = A(n×k) · B(k×m). */
    fun mul(a: DoubleArray, b: DoubleArray, n: Int, k: Int, m: Int): DoubleArray {
        val c = DoubleArray(n * m)
        for (i in 0 until n) for (p in 0 until k) {
            val av = a[i * k + p]; if (av == 0.0) continue
            for (j in 0 until m) c[i * m + j] += av * b[p * m + j]
        }
        return c
    }

    fun transpose(a: DoubleArray, n: Int, m: Int) = DoubleArray(n * m).also { t -> for (i in 0 until n) for (j in 0 until m) t[j * n + i] = a[i * m + j] }

    fun add(a: DoubleArray, b: DoubleArray) = DoubleArray(a.size) { a[it] + b[it] }
    fun sub(a: DoubleArray, b: DoubleArray) = DoubleArray(a.size) { a[it] - b[it] }
    fun scale(a: DoubleArray, s: Double) = DoubleArray(a.size) { a[it] * s }

    /** A · P · Aᵀ for square A, P (n×n). */
    fun sandwich(a: DoubleArray, p: DoubleArray, n: Int): DoubleArray = symmetric(mul(mul(a, p, n, n, n), transpose(a, n, n), n, n, n), n)

    /** (P + Pᵀ)/2: keeps covariances symmetric against rounding. */
    fun symmetric(p: DoubleArray, n: Int): DoubleArray {
        val s = p.copyOf()
        for (i in 0 until n) for (j in i + 1 until n) { val v = 0.5 * (p[i * n + j] + p[j * n + i]); s[i * n + j] = v; s[j * n + i] = v }
        return s
    }

    /** Inverse by Gauss–Jordan with partial pivoting; null if singular. */
    fun inv(a: DoubleArray, n: Int): DoubleArray? {
        val m = a.copyOf(); val r = eye(n)
        for (c in 0 until n) {
            var piv = c
            for (i in c + 1 until n) if (abs(m[i * n + c]) > abs(m[piv * n + c])) piv = i
            if (abs(m[piv * n + c]) < 1e-300) return null
            if (piv != c) for (j in 0 until n) {
                var t = m[c * n + j]; m[c * n + j] = m[piv * n + j]; m[piv * n + j] = t
                t = r[c * n + j]; r[c * n + j] = r[piv * n + j]; r[piv * n + j] = t
            }
            val d = m[c * n + c]
            for (j in 0 until n) { m[c * n + j] /= d; r[c * n + j] /= d }
            for (i in 0 until n) if (i != c) {
                val f = m[i * n + c]; if (f == 0.0) continue
                for (j in 0 until n) { m[i * n + j] -= f * m[c * n + j]; r[i * n + j] -= f * r[c * n + j] }
            }
        }
        return r
    }

    /** Determinant of a 2×2. */
    fun det2(a: DoubleArray) = a[0] * a[3] - a[1] * a[2]

    /** Quadratic form yᵀ S⁻¹ y for 2-vectors (Mahalanobis distance²); +∞ if S is singular. */
    fun mahalanobis2(y0: Double, y1: Double, s: DoubleArray): Double {
        val d = det2(s); if (d <= 0) return Double.POSITIVE_INFINITY
        return (y0 * (s[3] * y0 - s[1] * y1) + y1 * (-s[2] * y0 + s[0] * y1)) / d
    }
}
