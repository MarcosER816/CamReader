package com.motionscout.detect

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.float
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Phase 3 proof (golden tensors): raw outputs of the shipped models, saved by models/make_golden.py, decoded by the
 * app's decoder and box mapping, match the reference: Ultralytics' own predictor on the same .tflite for the detectors,
 * and validate_models' mirror of the vote rule for the scene model.
 */
class GoldenDecodeTest {
    private val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "models/manifest.json").exists() }
    private val dir = File(root, "app/src/test/resources/golden")
    private val labels = com.motionscout.TestJson
        .decodeFromString(com.motionscout.probe.ModelLabels.serializer(), File(root, "app/src/main/assets/models/labels.json").readText()).models

    private fun floats(f: File): FloatArray {
        val bb = ByteBuffer.wrap(f.readBytes()).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        return FloatArray(bb.remaining()).also { bb.get(it) }
    }

    private fun goldens(kind: String): List<Pair<JsonObject, FloatArray>> =
        Json.parseToJsonElement(File(dir, "index.json").readText()).jsonObject.getValue("goldens").jsonArray.map { it.jsonObject }
            .map { g -> Json.parseToJsonElement(File(dir, g.getValue("json").jsonPrimitive.content).readText()).jsonObject to floats(File(dir, g.getValue("bin").jsonPrimitive.content)) }
            .filter { it.first.getValue("kind").jsonPrimitive.content == kind }

    private val noRunner = object : ModelRunner {
        override fun backend(model: DetectModel) = "none"
        override fun lastMs(model: DetectModel) = 0.0
        override fun run(model: DetectModel, input: FloatArray): FloatArray? = null
        override fun close() {}
    }

    /** The pipeline holds OpenCV Mats: without this the test passed only after another one in the same JVM had loaded it. */
    @org.junit.Before fun load() = com.motionscout.testing.TestOpenCv.load()

    @Test fun detectorOutputsDecodeLikeUltralytics() {
        val all = goldens("detect")
        assertEquals(4, all.size)
        for ((meta, raw) in all) {
            val model = meta.getValue("model").jsonPrimitive.content
            val dm = if (model.startsWith("yoloe")) DetectModel.OPEN_VOCAB else DetectModel.COCO
            val (w, h) = meta.getValue("image_size").jsonArray.map { it.jsonPrimitive.int }
            val shape = meta.getValue("shape").jsonArray.map { it.jsonPrimitive.int }
            assertEquals(shape.reduce(Int::times), raw.size)
            assertEquals(MAX_DET, shape[1])
            val view = DetectView.full(w, h, 0, meta.getValue("size").jsonPrimitive.int)
            val lb = meta.getValue("letterbox").jsonObject
            assertEquals(lb.getValue("padX").jsonPrimitive.int, view.letterbox.padX); assertEquals(lb.getValue("padY").jsonPrimitive.int, view.letterbox.padY)
            assertEquals(lb.getValue("scale").jsonPrimitive.double, view.letterbox.scale.toDouble(), 1e-6)
            val pipeline = DetectionPipeline(noRunner, mapOf(dm to labels.getValue(model)))
            val got = pipeline.decode(raw, dm, view, toWork = 1.0)
            val ref = meta.getValue("reference").jsonArray.map { it.jsonObject }
            println("golden $model on ${meta.getValue("image").jsonPrimitive.content}: app " +
                got.joinToString { "${it.rawLabel} %.3f [%.1f %.1f %.1f %.1f]".format(it.score, it.x0, it.y0, it.x1, it.y1) } +
                " | Ultralytics " + ref.joinToString { r -> "${r.getValue("label").jsonPrimitive.content} ${r.getValue("score").jsonPrimitive.content} ${r.getValue("box")}" })
            assertTrue(ref.isNotEmpty())
            // Every reference detection is found with the same label, score and box (Ultralytics clips boxes to the image).
            for (r in ref) {
                val label = r.getValue("label").jsonPrimitive.content; val score = r.getValue("score").jsonPrimitive.float
                val b = r.getValue("box").jsonArray.map { it.jsonPrimitive.double }
                val m = got.firstOrNull { d ->
                    d.rawLabel == label && kotlin.math.abs(d.score - score) <= 0.01f &&
                        listOf(d.x0.coerceIn(0.0, w.toDouble()) - b[0], d.y0.coerceIn(0.0, h.toDouble()) - b[1],
                            d.x1.coerceIn(0.0, w.toDouble()) - b[2], d.y1.coerceIn(0.0, h.toDouble()) - b[3]).all { kotlin.math.abs(it) <= 1.5 }
                }
                assertTrue("$model: reference $label $score $b not decoded (app: $got)", m != null)
                assertEquals(Taxonomy.map(label), m!!.cls)
            }
            // ... and the app finds nothing confident that Ultralytics does not report.
            assertEquals(ref.count { it.getValue("score").jsonPrimitive.float >= 0.3f }, got.count { it.score >= 0.3f })
        }
    }

    @Test fun sceneVotesAndRegionsMatchPython() {
        val all = goldens("scene")
        assertEquals(2, all.size)
        for ((meta, raw) in all) {
            val (w, h) = meta.getValue("image_size").jsonArray.map { it.jsonPrimitive.int }
            val size = meta.getValue("size").jsonPrimitive.int
            val shape = meta.getValue("shape").jsonArray.map { it.jsonPrimitive.int }
            val map = SceneMap(raw, shape[3], shape[2], DetectView.full(w, h, 0, size), 0L)
            for (b in meta.getValue("boxes").jsonArray.map { it.jsonObject }) {
                val box = b.getValue("box").jsonArray.map { it.jsonPrimitive.double }.toDoubleArray()
                for ((key, below) in listOf("votes" to false, "votes_below" to true)) {
                    val want = b.getValue(key).jsonArray.map { it.jsonPrimitive.double }
                    val votes = map.votes(box, below)
                    for (i in want.indices) assertEquals("$key $i of ${box.toList()}", want[i], votes[i], 1e-3 * maxOf(1.0, want[i]))
                }
                val votes = map.votes(box)
                val region = map.regionOf(box)
                println("scene ${meta.getValue("image").jsonPrimitive.content} ${box.toList()}: $region (votes ${votes.map { "%.1f".format(it) }})")
                assertEquals(b.getValue("region").jsonPrimitive.content, region.name.lowercase())
            }
        }
    }
}
