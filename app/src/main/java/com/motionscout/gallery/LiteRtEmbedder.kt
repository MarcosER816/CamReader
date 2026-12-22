package com.motionscout.gallery

import android.content.Context
import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.CompiledModel
import com.google.ai.edge.litert.Environment
import com.google.ai.edge.litert.TensorBuffer
import com.motionscout.core.ignoreFailure
import com.motionscout.pipeline.Frame
import com.motionscout.pipeline.PixelFormat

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
        const val SIZE = EmbedPreprocess.SIZE
        const val DIM = 1024
    }
}
