package com.motionscout.probe

import android.os.SystemClock
import com.motionscout.core.Stats
import org.opencv.android.OpenCVLoader
import org.opencv.calib3d.Calib3d
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfByte
import org.opencv.core.MatOfFloat
import org.opencv.core.MatOfPoint
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import org.opencv.video.DISOpticalFlow
import org.opencv.video.Video
import kotlin.math.abs

/**
 * Proves on the device that the OpenCV Maven artifact loads and that the Phase 1 building blocks
 * work through the Java bindings: sparse LK + RANSAC homography, and DIS dense flow.
 * Synthetic input: a blurred random texture shifted by a known (5, 3) px.
 */
class OpenCvProbe(private val iterations: Int = 20) {
    fun run(): OpenCvReport {
        if (!OpenCVLoader.initLocal()) return OpenCvReport(loaded = false, error = "OpenCVLoader.initLocal() returned false")
        return try {
            val tx = 5.0; val ty = 3.0
            val a = Mat(480, 640, CvType.CV_8UC1)
            Core.randu(a, 0.0, 255.0)
            Imgproc.GaussianBlur(a, a, Size(7.0, 7.0), 2.0)
            val m = Mat(2, 3, CvType.CV_64F).apply { put(0, 0, 1.0, 0.0, tx, 0.0, 1.0, ty) }
            val b = Mat()
            Imgproc.warpAffine(a, b, m, a.size())

            // Sparse LK + homography (ego-motion building block)
            val lkTimes = ArrayList<Double>()
            var trans = listOf(Double.NaN, Double.NaN)
            repeat(iterations) {
                val t0 = SystemClock.elapsedRealtimeNanos()
                val corners = MatOfPoint()
                Imgproc.goodFeaturesToTrack(a, corners, 300, 0.01, 8.0)
                val p0 = MatOfPoint2f(*corners.toArray().map { org.opencv.core.Point(it.x, it.y) }.toTypedArray())
                val p1 = MatOfPoint2f(); val st = MatOfByte(); val err = MatOfFloat()
                Video.calcOpticalFlowPyrLK(a, b, p0, p1, st, err)
                val ok = st.toArray()
                val src = MatOfPoint2f(*p0.toArray().filterIndexed { i, _ -> ok[i].toInt() == 1 }.toTypedArray())
                val dst = MatOfPoint2f(*p1.toArray().filterIndexed { i, _ -> ok[i].toInt() == 1 }.toTypedArray())
                val h = Calib3d.findHomography(src, dst, Calib3d.RANSAC, 1.0)
                lkTimes += (SystemClock.elapsedRealtimeNanos() - t0) / 1e6
                trans = listOf(h.get(0, 2)[0], h.get(1, 2)[0])
            }

            // Dense DIS on a 320x240 downscale (residual-motion building block)
            val a2 = Mat(); val b2 = Mat()
            Imgproc.resize(a, a2, Size(320.0, 240.0))
            Imgproc.resize(b, b2, Size(320.0, 240.0))
            val dis = DISOpticalFlow.create(DISOpticalFlow.PRESET_ULTRAFAST)
            val flow = Mat()
            val disTimes = ArrayList<Double>()
            repeat(iterations) {
                val t0 = SystemClock.elapsedRealtimeNanos()
                dis.calc(a2, b2, flow)
                disTimes += (SystemClock.elapsedRealtimeNanos() - t0) / 1e6
            }
            val inner = flow.submat(20, 220, 20, 300)
            val ch = ArrayList<Mat>(); Core.split(inner, ch)
            val med = ch.map { c -> val f = FloatArray(c.total().toInt()); c.clone().get(0, 0, f); Stats.median(f.map { it.toDouble() })!! }
            val expDis = listOf(tx / 2, ty / 2)
            val pass = abs(trans[0] - tx) < 0.25 && abs(trans[1] - ty) < 0.25 &&
                abs(med[0] - expDis[0]) < 0.5 && abs(med[1] - expDis[1]) < 0.5
            OpenCvReport(
                loaded = true, version = Core.getVersionString(),
                lkHomographyMedianMs = Stats.median(lkTimes),
                homographyTranslationPx = trans, homographyExpectedPx = listOf(tx, ty),
                disUltrafast320MedianMs = Stats.median(disTimes),
                disMedianFlowPx = med, disExpectedFlowPx = expDis, pass = pass,
            )
        } catch (e: Throwable) {
            OpenCvReport(loaded = true, version = runCatching { Core.getVersionString() }.getOrNull(), error = "${e.javaClass.simpleName}: ${e.message}")
        }
    }
}
