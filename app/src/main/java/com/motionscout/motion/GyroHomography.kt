package com.motionscout.motion

import org.opencv.calib3d.Calib3d
import org.opencv.core.CvType
import org.opencv.core.Mat
import kotlin.math.tan

/** Pinhole intrinsics at the work resolution, in sensor orientation (like the analysis frames). */
data class Intrinsics(val fx: Double, val fy: Double, val cx: Double, val cy: Double) {
    fun k(): Mat = Mat(3, 3, CvType.CV_64F).also { it.put(0, 0, fx, 0.0, cx, 0.0, fy, cy, 0.0, 0.0, 1.0) }

    companion object {
        /** From the lens's horizontal field of view (Phase 0 profile) and the frame size; square pixels, centred. */
        fun fromHfov(width: Int, height: Int, hFovDeg: Double): Intrinsics {
            val f = (width / 2.0) / tan(Math.toRadians(hFovDeg) / 2)
            return Intrinsics(f, f, (width - 1) / 2.0, (height - 1) / 2.0)
        }
    }
}

/**
 * Device gyro axes → camera rotation, as a signed axis permutation: camera rotation component i = sign · gyro[axis].
 * Encoded as 3 numbers in {±1, ±2, ±3} (1 = device x, 2 = y, 3 = z). The value used on the phone was measured from
 * Mark's clip (D-033): the mapping whose rotation homography best matched the image homographies.
 */
data class GyroAxes(val map: List<Int>) {
    init { require(map.size == 3 && map.map { kotlin.math.abs(it) }.sorted() == listOf(1, 2, 3)) { "bad axis map $map" } }

    fun toCamera(theta: DoubleArray): DoubleArray =
        DoubleArray(3) { i -> val a = map[i]; (if (a > 0) 1.0 else -1.0) * theta[kotlin.math.abs(a) - 1] }

    /** H = K · R(v) · K⁻¹ mapping previous-frame pixels to current-frame pixels for a pure rotation. */
    fun homography(theta: DoubleArray, k: Intrinsics): Mat {
        val v = toCamera(theta)
        val rv = Mat(3, 1, CvType.CV_64F).also { it.put(0, 0, *v) }
        val r = Mat(); Calib3d.Rodrigues(rv, r)
        val km = k.k()
        val tmp = Mat(); org.opencv.core.Core.gemm(km, r, 1.0, Mat(), 0.0, tmp)
        val h = Mat(); org.opencv.core.Core.gemm(tmp, km.inv(), 1.0, Mat(), 0.0, h)
        listOf(rv, r, km, tmp).forEach { it.release() }
        return h
    }

    companion object {
        /** All 48 signed permutations (for calibration). */
        fun all(): List<GyroAxes> {
            val perms = listOf(listOf(1, 2, 3), listOf(1, 3, 2), listOf(2, 1, 3), listOf(2, 3, 1), listOf(3, 1, 2), listOf(3, 2, 1))
            return perms.flatMap { p -> (0 until 8).map { s -> GyroAxes(p.mapIndexed { i, a -> if ((s shr i) and 1 == 1) -a else a }) } }
        }
    }
}
