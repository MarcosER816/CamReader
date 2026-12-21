package com.motionscout.probe

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.os.SystemClock
import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.CompiledModel
import com.google.ai.edge.litert.Environment
import com.motionscout.core.Letterbox
import com.motionscout.core.Stats
import com.motionscout.core.Yolo
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Labels per shipped model (assets/models/labels.json, written and checked by models/validate_models.py). */
@Serializable
data class ModelLabels(val models: Map<String, List<String>>)

/** Python reference detections for the bundled sample image (assets/samples/expected.json). */
@Serializable
data class SampleExpectation(val image: String, val detections: Map<String, List<Detection>>)

/**
 * LiteRT smoke test: load each shipped model with the CompiledModel API, run [iterations] inferences
 * on GPU and on CPU on the bundled COCO sample, report timing and check the detections against the
 * Python result for the same file. GPU runs disable the silent CPU fallback so a GPU number really
 * is a GPU number.
 */
class LiteRtProbe(
    private val context: Context,
    private val iterations: Int = 50,
    private val onProgress: (String) -> Unit = {},
) {
    private val json = Json { ignoreUnknownKeys = true }

    fun run(): LiteRtReport {
        val env = try { Environment.create() } catch (e: Throwable) {
            return LiteRtReport(emptyList(), emptyList(), "Environment.create: ${e.javaClass.simpleName}: ${e.message}")
        }
        val accels = runCatching { env.getAvailableAccelerators().map { it.name } }.getOrElse { listOf("error: ${it.message}") }
        val labels = json.decodeFromString(ModelLabels.serializer(), asset("models/labels.json"))
        val expected = json.decodeFromString(SampleExpectation.serializer(), asset("samples/expected.json"))
        val inputs = HashMap<Int, Pair<FloatArray, Letterbox>>()
        val runs = ArrayList<LiteRtRun>()
        for (model in labels.models.keys) for (acc in listOf(Accelerator.GPU, Accelerator.CPU)) {
            onProgress("LiteRT $model on ${acc.name}")
            // The scene model (D-044) takes 320 px and outputs region probabilities: timed, not decoded.
            val scene = model == com.motionscout.detect.DetectModel.SCENE.asset
            val (input, letterbox) = inputs.getOrPut(if (scene) com.motionscout.detect.DetectModel.SCENE.inputSize else 640) { loadSample(expected.image, if (scene) 320 else 640) }
            runs += runOne(env, model, acc, input, letterbox, labels.models.getValue(model), if (scene) null else expected.detections[model], scene).also(::logRun)
        }
        env.close()
        // Phase 8 (D-051): the NPU last, in its own environment (LiteRT's built-in Qualcomm provider). Review: Qualcomm's
        // native code could crash the process. Every run's result is also written to the crash-safe log (below), and
        // the line before each NPU attempt names the model, so after a crash the log still holds the answer.
        var npu = NpuInfo()
        val npuEnv = try {
            val p = com.google.ai.edge.litert.BuiltinNpuAcceleratorProvider(context)
            npu = NpuInfo(p.isDeviceSupported(), p.isLibraryReady(), p.getLibraryDir())
            if (p.isDeviceSupported()) Environment.create(context, p) else null
        } catch (e: Throwable) { npu = npu.copy(error = "${e.javaClass.simpleName}: ${e.message}"); null }
        if (npuEnv != null) {
            npu = npu.copy(accelerators = runCatching { npuEnv.getAvailableAccelerators().map { it.name } }.getOrElse { listOf("error: ${it.message}") })
            for (model in labels.models.keys) {
                onProgress("LiteRT $model on NPU")
                com.motionscout.perf.AppLog.i("PROBE", "LiteRT $model on NPU: compiling")
                val scene = model == com.motionscout.detect.DetectModel.SCENE.asset
                val (input, letterbox) = inputs.getOrPut(if (scene) com.motionscout.detect.DetectModel.SCENE.inputSize else 640) { loadSample(expected.image, if (scene) 320 else 640) }
                runs += runOne(npuEnv, model, Accelerator.NPU, input, letterbox, labels.models.getValue(model), if (scene) null else expected.detections[model], scene).also(::logRun)
            }
            npuEnv.close()
        }
        return LiteRtReport(accels, runs, npu = npu)
    }

    // disableAutoFallbackToCpu() is marked "tests only" in LiteRT 2.5.0. The probe is a measurement harness and must
    // fail instead of silently timing the CPU when asked for the GPU (D-006), so it uses it on purpose.
    @android.annotation.SuppressLint("RestrictedApi")
    private fun runOne(
        env: Environment, model: String, acc: Accelerator, input: FloatArray, lb: Letterbox,
        names: List<String>, expected: List<Detection>?, scene: Boolean = false,
    ): LiteRtRun {
        var cm: CompiledModel? = null
        return try {
            val opts = CompiledModel.Options(acc).let { if (acc != Accelerator.CPU) it.disableAutoFallbackToCpu() else it }
            val t0 = SystemClock.elapsedRealtimeNanos()
            cm = CompiledModel.create(context.assets, "models/$model", opts, env)
            val initMs = ms(t0)
            val full = runCatching { cm.isFullyAccelerated() }.getOrNull()
            val ins = cm.createInputBuffers()
            val outs = cm.createOutputBuffers()
            val writes = ArrayList<Double>(); val runsMs = ArrayList<Double>(); val reads = ArrayList<Double>(); val natives = ArrayList<Double>(); val totals = ArrayList<Double>()
            var first: Double? = null
            var all: List<FloatArray> = emptyList()
            repeat(iterations + 1) { i ->
                var t = SystemClock.elapsedRealtimeNanos()
                ins[0].writeFloat(input)
                val w = ms(t)
                t = SystemClock.elapsedRealtimeNanos()
                cm.run(ins, outs)
                val r = ms(t)
                t = SystemClock.elapsedRealtimeNanos()
                all = outs.map { it.readFloat() } // read every output: that is the real per-frame cost
                val rd = ms(t)
                if (i == 0) first = w + r + rd else {
                    writes += w; runsMs += r; reads += rd; totals += w + r + rd
                    natives += cm.lastNativeInferenceDurationNanoseconds / 1e6
                }
            }
            // The detection tensor is MAX_DET rows of 6 (+32 mask coefficients for YOLOE); output order
            // is not guaranteed to match Python's, so pick it by shape, not by index.
            val dets = if (scene) emptyList() else {
                val det = all.firstOrNull { it.size % MAX_DET == 0 && it.size / MAX_DET in 6..64 }
                    ?: error("no detection output among sizes ${all.map { it.size }}")
                val stride = det.size / MAX_DET
                Yolo.decode(det, stride, names, 0.25f).take(10).map { it.copy(box = lb.unmap(it.box)) }
            }
            ins.forEach { it.close() }; outs.forEach { it.close() }
            LiteRtRun(
                model = model, accelerator = acc.name, ok = true, initMs = initMs, fullyAccelerated = full,
                iterations = iterations, firstRunMs = first,
                medianRunMs = Stats.median(runsMs), p90RunMs = Stats.percentile(runsMs, 90.0),
                medianWriteMs = Stats.median(writes), medianReadMs = Stats.median(reads),
                medianNativeMs = Stats.median(natives.filter { it > 0 }),
                medianTotalMs = Stats.median(totals),
                topDetections = dets,
                matchesExpected = expected?.let { Yolo.matches(it, dets) },
            )
        } catch (e: Throwable) {
            LiteRtRun(model = model, accelerator = acc.name, ok = false, error = "${e.javaClass.simpleName}: ${e.message}")
        } finally {
            quietly { cm?.close() }
        }
    }

    private fun loadSample(name: String, size: Int): Pair<FloatArray, Letterbox> {
        val src = context.assets.open("samples/$name").use { BitmapFactory.decodeStream(it) }
        val lb = Letterbox.of(src.width, src.height, size)
        val dst = androidx.core.graphics.createBitmap(lb.size, lb.size)
        Canvas(dst).apply {
            drawColor(Color.rgb(Letterbox.PAD_VALUE, Letterbox.PAD_VALUE, Letterbox.PAD_VALUE))
            drawBitmap(src, null, Rect(lb.padX, lb.padY, lb.padX + lb.newW, lb.padY + lb.newH), Paint(Paint.FILTER_BITMAP_FLAG))
        }
        val px = IntArray(lb.size * lb.size)
        dst.getPixels(px, 0, lb.size, 0, 0, lb.size, lb.size)
        return Yolo.argbToNchw(px, lb.size) to lb
    }

    private fun logRun(r: LiteRtRun) = com.motionscout.perf.AppLog.i("PROBE", "LiteRT ${r.model} on ${r.accelerator}: " +
        if (r.ok) "ok, median ${r.medianRunMs} ms, matches ${r.matchesExpected}" else "failed: ${r.error}")

    private fun asset(path: String) = context.assets.open(path).bufferedReader().use { it.readText() }
    private fun ms(t0: Long) = (SystemClock.elapsedRealtimeNanos() - t0) / 1e6

    companion object {
        /** Rows of the NMS-free head (Ultralytics export default max_det). */
        const val MAX_DET = 1000
    }
}
