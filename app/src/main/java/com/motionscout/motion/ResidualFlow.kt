package com.motionscout.motion

import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Scalar
import org.opencv.video.DISOpticalFlow

/**
 * Dense flow minus camera motion. DIS runs current → previous (so every value lives on a current-frame pixel);
 * the homography predicts where each current pixel was in the previous frame. Residual (forward, px/frame):
 *   r(x) = (H⁻¹x − x) − flowBack(x)
 * which is 0 on background and the object's own image motion on independently moving things.
 */
class ResidualFlow(private val cfg: MotionConfig) {
    private val dis = DISOpticalFlow.create(cfg.disPreset).also { it.finestScale = cfg.disFinestScale }
    private var grid = Mat()
    private val flowBack = Mat()
    private val predPos = Mat()
    private val res = Mat()
    val rx = Mat(); val ry = Mat(); val mag = Mat()
    /** 255 where the previous-frame position is inside the frame (minus margin). */
    val valid = Mat()
    private val px = Mat(); private val py = Mat(); private val tmp = Mat()

    fun compute(prev: Mat, curr: Mat, h: Mat, timer: StageTimer) {
        val w = curr.cols(); val hh = curr.rows()
        if (grid.cols() != w || grid.rows() != hh) grid = makeGrid(w, hh)
        timer.time("dis") { dis.calc(curr, prev, flowBack) }
        timer.time("residual") {
            val hInv = h.inv(); Core.perspectiveTransform(grid, predPos, hInv); hInv.release()
            Core.subtract(predPos, grid, res)          // predicted backward displacement
            Core.subtract(res, flowBack, res)          // minus measured backward displacement
            val ch = ArrayList<Mat>(2); Core.split(res, ch); ch[0].copyTo(rx); ch[1].copyTo(ry); ch.forEach { it.release() }
            Core.magnitude(rx, ry, mag)
            // Valid: previous position inside the frame, and the pixel itself away from the border.
            val pc = ArrayList<Mat>(2); Core.split(predPos, pc); pc[0].copyTo(px); pc[1].copyTo(py); pc.forEach { it.release() }
            val m = cfg.borderMarginPx.toDouble()
            Core.inRange(px, Scalar(m), Scalar(w - 1 - m), valid)
            Core.inRange(py, Scalar(m), Scalar(hh - 1 - m), tmp)
            Core.bitwise_and(valid, tmp, valid)
            val b = cfg.borderMarginPx
            valid.rowRange(0, b).setTo(Scalar(0.0)); valid.rowRange(hh - b, hh).setTo(Scalar(0.0))
            valid.colRange(0, b).setTo(Scalar(0.0)); valid.colRange(w - b, w).setTo(Scalar(0.0))
        }
    }

    private fun makeGrid(w: Int, h: Int): Mat {
        val g = Mat(h, w, CvType.CV_32FC2)
        val row = FloatArray(w * 2)
        for (y in 0 until h) {
            for (x in 0 until w) { row[2 * x] = x.toFloat(); row[2 * x + 1] = y.toFloat() }
            g.put(y, 0, row)
        }
        return g
    }
}
