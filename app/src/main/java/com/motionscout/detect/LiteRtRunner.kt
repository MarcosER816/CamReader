package com.motionscout.detect

import com.motionscout.core.ignoreFailure
import android.content.Context
import android.os.SystemClock
import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.CompiledModel
import com.google.ai.edge.litert.Environment
import com.google.ai.edge.litert.TensorBuffer

/**
 * Runs the shipped models with LiteRT's CompiledModel API (D-044): on the GPU, with LiteRT's silent CPU fallback
 * switched off so a "GPU" time really is a GPU time (as in the probe, D-006); if a model can't be compiled for the GPU,
 * or fails on it, that model moves to the CPU (the same file: the int8-weight COCO file is twice as fast there but
 * misses objects the full model finds, D-044) and [backend] says why. Use from one thread (the detection thread): models are created there on first use.
 */
class LiteRtRunner(private val context: Context, private var useGpu: Boolean = true) : ModelRunner {
    private class Loaded(val cm: CompiledModel, val ins: List<TensorBuffer>, val outs: List<TensorBuffer>, val backend: String) {
        /** Index of the output the app reads (the detection rows / the scene map), found on the first run. */
        var outIndex = -1
        fun close() { ins.forEach { ignoreFailure { it.close() } }; outs.forEach { ignoreFailure { it.close() } }; ignoreFailure { cm.close() } }
    }

    private var envOrNull: Environment? = null
    private val env: Environment get() = envOrNull ?: Environment.create().also { envOrNull = it }
    private val loaded = HashMap<DetectModel, Loaded?>()
    private val gpuErrors = HashMap<DetectModel, String>()
    private val ms = HashMap<DetectModel, Double>()

    override fun backend(model: DetectModel): String {
        val l = loaded[model] ?: return if (model in loaded) "failed" else "not loaded"
        return gpuErrors[model]?.let { "${l.backend} (GPU failed: $it)" } ?: l.backend
    }

    override fun lastMs(model: DetectModel): Double = ms[model] ?: Double.NaN

    /**
     * GPU (with the CPU as fallback) or CPU only, for the device check's GPU-vs-CPU latency (D-044). Closes the loaded
     * models; they load again on the chosen accelerator at the next run. Call on the detection thread.
     */
    fun setUseGpu(gpu: Boolean) {
        if (gpu == useGpu) return
        useGpu = gpu
        loaded.values.forEach { it?.close() }; loaded.clear(); gpuErrors.clear(); ms.clear()
    }

    /** Loads every model now (first GPU compile takes ~2 s each, D-006); call on the detection thread at start. */
    fun warmUp(models: Collection<DetectModel>) { for (m in models) load(m) }

    override fun run(model: DetectModel, input: FloatArray): FloatArray? {
        val l = load(model) ?: return null
        return try {
            runLoaded(model, l, input)
        } catch (e: Throwable) {
            if (l.backend != GPU) throw e
            // A GPU failure on a frame: this model continues on the CPU.
            gpuErrors[model] = "run: ${e.javaClass.simpleName}: ${e.message}"
            l.close()
            val cpu = loadOn(model, Accelerator.CPU).also { loaded[model] = it } ?: return null
            runLoaded(model, cpu, input)
        }
    }

    private fun runLoaded(model: DetectModel, l: Loaded, input: FloatArray): FloatArray {
        val t0 = SystemClock.elapsedRealtimeNanos()
        l.ins[0].writeFloat(input)
        l.cm.run(l.ins, l.outs)
        val out = if (l.outIndex >= 0) l.outs[l.outIndex].readFloat() else {
            // Output order is not guaranteed to match Python's: pick the output by size (as LiteRtProbe does).
            val all = l.outs.map { it.readFloat() }
            val i = all.indexOfFirst { a ->
                if (model == DetectModel.SCENE) a.size % SceneMap.CHANNELS.size == 0 else a.size % MAX_DET == 0 && a.size / MAX_DET in 6..64
            }
            require(i >= 0) { "${model.asset}: no usable output among sizes ${all.map { it.size }}" }
            l.outIndex = i
            all[i]
        }
        ms[model] = (SystemClock.elapsedRealtimeNanos() - t0) / 1e6
        return out
    }

    private fun load(model: DetectModel): Loaded? {
        if (model in loaded) return loaded[model]
        val l = (if (useGpu) loadOn(model, Accelerator.GPU) else null) ?: loadOn(model, Accelerator.CPU)
        loaded[model] = l
        return l
    }

    // disableAutoFallbackToCpu() is marked "tests only" in LiteRT 2.5.0; the app uses it on purpose so it knows, and
    // shows, which accelerator really runs (D-006, D-044), and does the CPU fallback itself.
    @android.annotation.SuppressLint("RestrictedApi")
    private fun loadOn(model: DetectModel, acc: Accelerator): Loaded? {
        val asset = model.asset
        var cm: CompiledModel? = null
        return try {
            val opts = CompiledModel.Options(acc).let { if (acc == Accelerator.GPU) it.disableAutoFallbackToCpu() else it }
            cm = CompiledModel.create(context.assets, "models/$asset", opts, env)
            Loaded(cm, cm.createInputBuffers(), cm.createOutputBuffers(), if (acc == Accelerator.GPU) GPU else "CPU")
        } catch (e: Throwable) {
            ignoreFailure { cm?.close() }
            if (acc == Accelerator.GPU) gpuErrors[model] = "${e.javaClass.simpleName}: ${e.message}"
            null
        }
    }

    override fun close() {
        loaded.values.forEach { it?.close() }; loaded.clear()
        envOrNull?.let { ignoreFailure { it.close() } }; envOrNull = null
    }

    private companion object { const val GPU = "GPU" }
}
