package com.motionscout.gallery

import com.motionscout.pipeline.Frame
import com.motionscout.pipeline.PixelFormat
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Rect
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

// Moved out of LiteRtEmbedder.kt (with its input size), so it is plain Kotlin + OpenCV (the JVM-only bench in tools/bench compiles it).

/**
 * The embedder's input, as models/embed_study.py `crop_input` builds it: the box + [MARGIN] per side (floor / ceil,
 * clamped to the frame), turned upright with the frame's rotation, stretched to [outW]×[outH] (bilinear), RGB / 255, NHWC.
 * D-064: also the who-is-who network's input (128×256, no margin).
 */
class EmbedPreprocess(private val outW: Int = SIZE, private val outH: Int = SIZE, private val margin: Double = MARGIN) : AutoCloseable {
    private val raw = Mat(); private val rgb = Mat(); private val upright = Mat(); private val resized = Mat(); private val floats = Mat()
    private var lastFrame: Frame? = null

    fun prepare(frame: Frame, box: DoubleArray): FloatArray? {
        val r = cropRect(box, frame.width, frame.height, margin) ?: return null
        if (lastFrame !== frame) {
            when (frame.format) {
                PixelFormat.I420 -> { raw.create(frame.height * 3 / 2, frame.width, CvType.CV_8UC1); raw.put(0, 0, frame.data); Imgproc.cvtColor(raw, rgb, Imgproc.COLOR_YUV2RGB_I420) }
                PixelFormat.GRAY8 -> { raw.create(frame.height, frame.width, CvType.CV_8UC1); raw.put(0, 0, frame.data); Imgproc.cvtColor(raw, rgb, Imgproc.COLOR_GRAY2RGB) }
            }
            lastFrame = frame
        }
        val roi = rgb.submat(Rect(r[0], r[1], r[2] - r[0], r[3] - r[1]))
        when (frame.rotationDegrees) {
            90 -> Core.rotate(roi, upright, Core.ROTATE_90_CLOCKWISE)
            180 -> Core.rotate(roi, upright, Core.ROTATE_180)
            270 -> Core.rotate(roi, upright, Core.ROTATE_90_COUNTERCLOCKWISE)
            else -> roi.copyTo(upright)
        }
        roi.release()
        Imgproc.resize(upright, resized, Size(outW.toDouble(), outH.toDouble()), 0.0, 0.0, Imgproc.INTER_LINEAR)
        resized.convertTo(floats, CvType.CV_32FC3, 1.0 / 255.0)
        val out = FloatArray(3 * outW * outH)
        floats.get(0, 0, out) // HWC, interleaved RGB: the model's NHWC layout
        return out
    }

    /** Forget the cached colour conversion. */
    fun forget() { lastFrame = null }

    override fun close() { listOf(raw, rgb, upright, resized, floats).forEach { it.release() }; lastFrame = null }

    companion object {
        /** The embedder's input side (px). */
        const val SIZE = 224
        const val MARGIN = 0.1

        /** x0, y0, x1, y1 (ints) of the crop for [box] in a [w]×[h] frame; null if empty. Same arithmetic as the Python study. */
        fun cropRect(box: DoubleArray, w: Int, h: Int, margin: Double = MARGIN): IntArray? {
            val mx = (box[2] - box[0]) * margin; val my = (box[3] - box[1]) * margin
            val a = max(0, floor(box[0] - mx).toInt()); val b = max(0, floor(box[1] - my).toInt())
            var c = min(w, ceil(box[2] + mx).toInt()); var d = min(h, ceil(box[3] + my).toInt())
            c = max(c, a + 1); d = max(d, b + 1)
            if (a >= w || b >= h) return null
            return intArrayOf(a, b, min(c, w), min(d, h))
        }
    }
}
