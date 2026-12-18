package com.motionscout.testing

import com.motionscout.pipeline.Frame
import com.motionscout.pipeline.PixelFormat
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Rect
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.cos
import kotlin.math.sin

/**
 * Synthetic frames with exact ground truth: a large multi-scale texture seen through a camera whose motion is a known
 * homography per frame, plus optionally a textured square moving (and/or scaling) on its own.
 */
class SyntheticScene(
    seed: Long = 1,
    val width: Int = 320,
    val height: Int = 240,
    /** Per-frame camera motion: rotation (deg), translation (px), scale, perspective terms. */
    private val rotDegPerFrame: Double = 0.3,
    private val shiftPerFrame: Pair<Double, Double> = 2.0 to 1.0,
    private val scalePerFrame: Double = 1.002,
    private val perspective: Pair<Double, Double> = 1e-6 to -1e-6,
    /** Fraction of the background that is textured (1 = everywhere; small = sky-like, few features). */
    texturedFraction: Double = 1.0,
) {
    private val bg = texture(seed, 3 * width, 3 * height, texturedFraction)
    private val objTex = texture(seed + 100, 400, 400, 1.0)

    /** Background-to-frame transform for frame t (texture is centred under the frame at t = 0). */
    fun cameraMatrix(t: Int): Mat {
        val a = Math.toRadians(rotDegPerFrame * t); val s = Math.pow(scalePerFrame, t.toDouble())
        val cx = width / 2.0; val cy = height / 2.0
        // Rotate/scale about the frame centre, then shift, then a little perspective.
        val m = Mat(3, 3, CvType.CV_64F)
        m.put(0, 0,
            s * cos(a), -s * sin(a), cx - s * (cos(a) * cx - sin(a) * cy) + shiftPerFrame.first * t,
            s * sin(a), s * cos(a), cy - s * (sin(a) * cx + cos(a) * cy) + shiftPerFrame.second * t,
            perspective.first * t, perspective.second * t, 1.0)
        val toBg = Mat(3, 3, CvType.CV_64F); toBg.put(0, 0, 1.0, 0.0, -width.toDouble(), 0.0, 1.0, -height.toDouble(), 0.0, 0.0, 1.0)
        val out = Mat(); Core.gemm(m, toBg, 1.0, Mat(), 0.0, out)
        return out
    }

    /** True homography previous → current frame. */
    fun trueH(t: Int): Mat {
        val out = Mat(); Core.gemm(cameraMatrix(t), cameraMatrix(t - 1).inv(), 1.0, Mat(), 0.0, out)
        return out
    }

    /** Ground-truth square of frame t, or null. */
    var square: ((Int) -> Rect)? = null

    fun frame(t: Int, tsNs: Long = 1_000_000_000L + t * 33_333_333L): Frame {
        val img = Mat(); Imgproc.warpPerspective(bg, img, cameraMatrix(t), Size(width.toDouble(), height.toDouble()), Imgproc.INTER_LINEAR)
        square?.invoke(t)?.let { r ->
            // The object's texture scales with its size (true looming), sampled from a fixed object texture.
            val patch = Mat(); Imgproc.resize(objTex.submat(Rect(0, 0, 200, 200)), patch, Size(r.width.toDouble(), r.height.toDouble()), 0.0, 0.0, Imgproc.INTER_AREA)
            val clipped = r.intersect(Rect(0, 0, width, height))
            if (clipped.width > 0 && clipped.height > 0) {
                patch.submat(Rect(clipped.x - r.x, clipped.y - r.y, clipped.width, clipped.height)).copyTo(img.submat(clipped))
            }
        }
        val data = ByteArray(width * height); img.get(0, 0, data)
        return Frame(tsNs, width, height, PixelFormat.GRAY8, data, 90, null, tsNs)
    }

    companion object {
        private fun Rect.intersect(o: Rect): Rect {
            val x0 = maxOf(x, o.x); val y0 = maxOf(y, o.y); val x1 = minOf(x + width, o.x + o.width); val y1 = minOf(y + height, o.y + o.height)
            return Rect(x0, y0, maxOf(0, x1 - x0), maxOf(0, y1 - y0))
        }

        /** Multi-scale noise texture (corners at several scales), mid-grey mean; optionally textured only in a band. */
        fun texture(seed: Long, w: Int, h: Int, texturedFraction: Double): Mat {
            Core.setRNGSeed(seed.toInt())
            val acc = Mat(h, w, CvType.CV_32F, Scalar(0.0))
            for ((sigma, amp) in listOf(1.2 to 50.0, 4.0 to 60.0, 12.0 to 50.0)) {
                val n = Mat(h, w, CvType.CV_32F); Core.randn(n, 0.0, 1.0)
                Imgproc.GaussianBlur(n, n, Size(0.0, 0.0), sigma)
                Core.normalize(n, n, -amp, amp, Core.NORM_MINMAX)
                Core.add(acc, n, acc)
            }
            Core.add(acc, Scalar(128.0), acc)
            if (texturedFraction < 1.0) {
                val flat = Mat(h, w, CvType.CV_32F, Scalar(150.0))
                val rows = (h * texturedFraction).toInt()
                acc.rowRange(h - rows, h).copyTo(flat.rowRange(h - rows, h))
                flat.copyTo(acc)
            }
            val out = Mat(); acc.convertTo(out, CvType.CV_8U)
            return out
        }
    }
}
