package com.motionscout.gallery

import android.content.Context
import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.CompiledModel
import com.google.ai.edge.litert.Environment
import com.google.ai.edge.litert.TensorBuffer
import com.motionscout.core.ignoreFailure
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

/**
 * Phase 7 (D-050): MediaPipe Image Embedder MobileNet-V3 small (assets/models/[ASSET], Apache-2.0 in its metadata):
 * 224×224 RGB in 0..1 (NHWC) → 1024 floats. On the CPU (about 4 ms on a Pixel 6 per Google's table; the GPU is busy
 * with the detectors). Use from one thread (the embed thread).
 */
class LiteRtEmbedder(private val context: Context) : CropEmbedder, AutoCloseable {
    private var env: Environment? = null
    private var cm: CompiledModel? = null
    private var ins: List<TensorBuffer> = emptyList()
    private var outs: List<TensorBuffer> = emptyList()
    private val prep = EmbedPreprocess()
    @Volatile var loadError: String? = null; private set

    private fun load(): Boolean {
        if (cm != null) return true
        if (loadError != null) return false
        return try {
            val e = Environment.create().also { env = it }
            val m = CompiledModel.create(context.assets, "models/$ASSET", CompiledModel.Options(Accelerator.CPU), e)
            cm = m; ins = m.createInputBuffers(); outs = m.createOutputBuffers()
            true
        } catch (t: Throwable) { loadError = "${t.javaClass.simpleName}: ${t.message}"; false }
    }

    override fun embed(frame: Frame, box: DoubleArray): FloatArray? {
        // Review: frames carry colour only while the detector (or a colour clip) needs it (SurveySession.wantChroma). A
        // gray crop would not compare with the colour crops the threshold was measured on, so gray frames embed nothing.
        if (frame.format != PixelFormat.I420) return null
        if (!load()) return null
        val x = prep.prepare(frame, box) ?: return null
        ins[0].writeFloat(x)
        cm!!.run(ins, outs)
        return outs.map { it.readFloat() }.firstOrNull { it.size == DIM }
    }

    override fun close() {
        ins.forEach { ignoreFailure { it.close() } }; outs.forEach { ignoreFailure { it.close() } }
        cm?.let { ignoreFailure { it.close() } }; env?.let { ignoreFailure { it.close() } }
        cm = null; env = null; prep.close()
    }

    companion object {
        const val ASSET = "mobilenet_v3_small_embedder.tflite"
        const val SIZE = 224
        const val DIM = 1024
    }
}

/**
 * The embedder's input, as models/embed_study.py `crop_input` builds it: the box + [MARGIN] per side (floor / ceil,
 * clamped to the frame), turned upright with the frame's rotation, stretched to 224×224 (bilinear), RGB / 255, NHWC.
 */
class EmbedPreprocess : AutoCloseable {
    private val raw = Mat(); private val rgb = Mat(); private val upright = Mat(); private val resized = Mat(); private val floats = Mat()
    private var lastFrame: Frame? = null

    fun prepare(frame: Frame, box: DoubleArray): FloatArray? {
        val r = cropRect(box, frame.width, frame.height) ?: return null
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
        Imgproc.resize(upright, resized, Size(LiteRtEmbedder.SIZE.toDouble(), LiteRtEmbedder.SIZE.toDouble()), 0.0, 0.0, Imgproc.INTER_LINEAR)
        resized.convertTo(floats, CvType.CV_32FC3, 1.0 / 255.0)
        val out = FloatArray(3 * LiteRtEmbedder.SIZE * LiteRtEmbedder.SIZE)
        floats.get(0, 0, out) // HWC, interleaved RGB: the model's NHWC layout
        return out
    }

    override fun close() { listOf(raw, rgb, upright, resized, floats).forEach { it.release() }; lastFrame = null }

    companion object {
        const val MARGIN = 0.1

        /** x0, y0, x1, y1 (ints) of the crop for [box] in a [w]×[h] frame; null if empty. Same arithmetic as the Python study. */
        fun cropRect(box: DoubleArray, w: Int, h: Int): IntArray? {
            val mx = (box[2] - box[0]) * MARGIN; val my = (box[3] - box[1]) * MARGIN
            val a = max(0, floor(box[0] - mx).toInt()); val b = max(0, floor(box[1] - my).toInt())
            var c = min(w, ceil(box[2] + mx).toInt()); var d = min(h, ceil(box[3] + my).toInt())
            c = max(c, a + 1); d = max(d, b + 1)
            if (a >= w || b >= h) return null
            return intArrayOf(a, b, min(c, w), min(d, h))
        }
    }
}
