package com.motionscout.motion

import org.opencv.calib3d.Calib3d
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfByte
import org.opencv.core.MatOfFloat
import org.opencv.core.MatOfPoint
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.core.Size
import org.opencv.core.TermCriteria
import org.opencv.imgproc.Imgproc
import org.opencv.video.Video
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Background (camera) motion between two gray frames: GFTT corners balanced over a grid, pyramidal LK with a
 * forward-backward check, RANSAC homography. A gyro-rotation homography, when given, seeds LK and replaces the
 * estimate when too few features agree (sky, water, blur).
 */
class EgoMotionEstimator(private val cfg: MotionConfig) {
    private val corners = MatOfPoint()
    private val criteria = TermCriteria(TermCriteria.COUNT + TermCriteria.EPS, 20, 0.03)

    /** [src], [dst]: the tracked features (x, y interleaved, previous → current frame), for the epipole (D-040). */
    class Estimate(val method: EgoMethod, val h: Mat?, val tracked: Int, val inliers: Int, val inlierRatio: Double,
                   val src: DoubleArray = DoubleArray(0), val dst: DoubleArray = DoubleArray(0))

    /** [skip]: spots (work px) that are no background, as they are fixed to the camera (D-061); all corners are used when too few are left. */
    fun estimate(prev: Mat, curr: Mat, gyroH: Mat?, timer: StageTimer, skip: ((Double, Double) -> Boolean)? = null): Estimate {
        val pts = timer.time("features") { gridCorners(prev, skip).takeIf { it.size >= 2 * cfg.minInliers } ?: gridCorners(prev, null) }
        if (pts.size < 8) return fallback(gyroH, 0, 0)

        val p0 = MatOfPoint2f(*pts.toTypedArray())
        val (src, dst) = timer.time("lk") {
            val p1 = MatOfPoint2f()
            var flags = 0
            if (gyroH != null) { Core.perspectiveTransform(p0, p1, gyroH); flags = Video.OPTFLOW_USE_INITIAL_FLOW }
            val st = MatOfByte(); val err = MatOfFloat()
            val win = Size(cfg.lkWindow.toDouble(), cfg.lkWindow.toDouble())
            Video.calcOpticalFlowPyrLK(prev, curr, p0, p1, st, err, win, cfg.lkLevels, criteria, flags, 1e-4)
            // Backward check, seeded with the original positions.
            val back = MatOfPoint2f(); p0.copyTo(back)
            val st2 = MatOfByte(); val err2 = MatOfFloat()
            Video.calcOpticalFlowPyrLK(curr, prev, p1, back, st2, err2, win, cfg.lkLevels, criteria, Video.OPTFLOW_USE_INITIAL_FLOW, 1e-4)
            val a = p0.toArray(); val b = p1.toArray(); val c = back.toArray()
            val s1 = st.toArray(); val s2 = st2.toArray()
            val src = ArrayList<Point>(); val dst = ArrayList<Point>()
            for (i in a.indices) {
                if (s1[i].toInt() == 1 && s2[i].toInt() == 1 && hypot(a[i].x - c[i].x, a[i].y - c[i].y) <= cfg.forwardBackwardMaxPx) {
                    src += a[i]; dst += b[i]
                }
            }
            listOf(st, err, st2, err2, back, p1).forEach { it.release() }
            src to dst
        }
        p0.release()
        if (src.size < 8) return fallback(gyroH, src.size, 0)

        return timer.time("homography") {
            val inlierMask = Mat()
            val s = MatOfPoint2f(*src.toTypedArray()); val d = MatOfPoint2f(*dst.toTypedArray())
            val h = Calib3d.findHomography(s, d, Calib3d.RANSAC, cfg.ransacThresholdPx, inlierMask, 2000, 0.995)
            val inliers = if (inlierMask.empty()) 0 else Core.countNonZero(inlierMask)
            s.release(); d.release(); inlierMask.release()
            val ratio = inliers.toDouble() / src.size
            if (!h.empty() && inliers >= cfg.minInliers && ratio >= cfg.minInlierRatio && plausible(h)) {
                Estimate(EgoMethod.HOMOGRAPHY, h, src.size, inliers, ratio,
                    DoubleArray(2 * src.size) { if (it % 2 == 0) src[it / 2].x else src[it / 2].y },
                    DoubleArray(2 * dst.size) { if (it % 2 == 0) dst[it / 2].x else dst[it / 2].y })
            } else {
                h.release(); fallback(gyroH, src.size, inliers)
            }
        }
    }

    private fun fallback(gyroH: Mat?, tracked: Int, inliers: Int): Estimate {
        val ratio = if (tracked == 0) 0.0 else inliers.toDouble() / tracked
        return if (gyroH != null) Estimate(EgoMethod.GYRO, gyroH.clone(), tracked, inliers, ratio)
        else Estimate(EgoMethod.NONE, null, tracked, inliers, ratio)
    }

    /** Strongest corners of the frame, at most [MotionConfig.cornersPerCell] per grid cell so no region dominates. */
    private fun gridCorners(img: Mat, skip: ((Double, Double) -> Boolean)?): List<Point> {
        Imgproc.goodFeaturesToTrack(img, corners, cfg.maxCorners, cfg.gfttQuality, cfg.gfttMinDistance)
        val cw = img.cols().toDouble() / cfg.gridCols; val ch = img.rows().toDouble() / cfg.gridRows
        val count = IntArray(cfg.gridCols * cfg.gridRows)
        val out = ArrayList<Point>()
        for (p in corners.toArray()) { // sorted by strength
            if (skip != null && skip(p.x, p.y)) continue
            val cell = minOf((p.y / ch).toInt(), cfg.gridRows - 1) * cfg.gridCols + minOf((p.x / cw).toInt(), cfg.gridCols - 1)
            if (count[cell] < cfg.cornersPerCell) { count[cell]++; out += p }
        }
        return out
    }

    /** Rejects degenerate fits: scale of the affine part within 0.5–2 and only mild perspective. */
    private fun plausible(h: Mat): Boolean {
        val m = DoubleArray(9); h.get(0, 0, m)
        if (abs(m[8]) < 1e-9) return false
        val det = (m[0] * m[4] - m[1] * m[3]) / (m[8] * m[8])
        return det in 0.5..2.0 && abs(m[6] / m[8]) < 2e-3 && abs(m[7] / m[8]) < 2e-3
    }

    companion object {
        fun toList(h: Mat?): List<Double> {
            if (h == null) return emptyList()
            val m = DoubleArray(9); h.get(0, 0, m); return m.toList()
        }

        fun identity(): Mat = Mat.eye(3, 3, CvType.CV_64F)
    }
}
