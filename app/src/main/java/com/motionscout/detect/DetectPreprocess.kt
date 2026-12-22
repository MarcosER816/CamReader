package com.motionscout.detect

import com.motionscout.core.Letterbox
import com.motionscout.pipeline.Frame
import com.motionscout.pipeline.PixelFormat
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Rect
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc

/**
 * Camera frame → model input (D-044): colour (I420) or grey (GRAY8, repeated in R, G, B), crop, turn upright, letterbox
 * with bilinear resizing (cv2.INTER_LINEAR, as Ultralytics' LetterBox), float32 RGB NCHW in 0..1. Same steps as the
 * reference in models/validate_models.py (golden test: DetectPreprocessTest). One instance per thread (reuses buffers).
 */
class DetectPreprocess : AutoCloseable {
    private val raw = Mat()
    private val rgb = Mat()
    private val upright = Mat()
    private val resized = Mat()
    private val canvas = Mat()
    private val floats = Mat()
    private val planes = ArrayList<Mat>(3)
    private var lastFrame: Frame? = null
    private var plane = FloatArray(0)

    /** Writes the model input for [view] of [frame] into [out] (3 · width · height floats; allocated if null or wrong size). */
    fun prepare(frame: Frame, view: DetectView, out: FloatArray? = null): FloatArray {
        val n = view.size * view.sizeH
        val dst = if (out != null && out.size == 3 * n) out else FloatArray(3 * n)
        if (lastFrame !== frame) { // one colour conversion per frame, however many crops are taken from it
            when (frame.format) {
                PixelFormat.I420 -> {
                    raw.create(frame.height * 3 / 2, frame.width, CvType.CV_8UC1); raw.put(0, 0, frame.data)
                    Imgproc.cvtColor(raw, rgb, Imgproc.COLOR_YUV2RGB_I420)
                }
                PixelFormat.GRAY8 -> {
                    raw.create(frame.height, frame.width, CvType.CV_8UC1); raw.put(0, 0, frame.data)
                    Imgproc.cvtColor(raw, rgb, Imgproc.COLOR_GRAY2RGB)
                }
            }
            lastFrame = frame
        }
        val roi = rgb.submat(Rect(view.cropX, view.cropY, view.cropW, view.cropH))
        when (view.rotationDegrees) {
            90 -> Core.rotate(roi, upright, Core.ROTATE_90_CLOCKWISE)
            180 -> Core.rotate(roi, upright, Core.ROTATE_180)
            270 -> Core.rotate(roi, upright, Core.ROTATE_90_COUNTERCLOCKWISE)
            else -> roi.copyTo(upright)
        }
        roi.release()
        val lb = view.letterbox
        val p = Letterbox.PAD_VALUE.toDouble()
        canvas.create(view.sizeH, view.size, CvType.CV_8UC3); canvas.setTo(Scalar(p, p, p))
        val inner = canvas.submat(Rect(lb.padX, lb.padY, lb.newW, lb.newH))
        if (upright.cols() == lb.newW && upright.rows() == lb.newH) upright.copyTo(inner)
        else { Imgproc.resize(upright, resized, Size(lb.newW.toDouble(), lb.newH.toDouble()), 0.0, 0.0, Imgproc.INTER_LINEAR); resized.copyTo(inner) }
        inner.release()
        canvas.convertTo(floats, CvType.CV_32FC3, 1.0 / 255.0)
        planes.forEach { it.release() }; planes.clear()
        Core.split(floats, planes)
        if (plane.size != n) plane = FloatArray(n)
        for (c in 0 until 3) { planes[c].get(0, 0, plane); System.arraycopy(plane, 0, dst, c * n, n) }
        return dst
    }

    /** Forget the cached colour conversion (the next [prepare] converts its frame again). */
    fun forget() { lastFrame = null }

    override fun close() {
        listOf(raw, rgb, upright, resized, canvas, floats).forEach { it.release() }
        planes.forEach { it.release() }; planes.clear(); lastFrame = null
    }
}
