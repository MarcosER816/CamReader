package com.motionscout.probe

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.security.MessageDigest

/**
 * The APK ships exactly the model files the Python CI job validated: same SHA-256 as
 * models/manifest.json, and the label/expectation assets the device check reads parse.
 */
class ModelAssetsTest {
    private val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "models/manifest.json").exists() }
    private val assets = File(root, "app/src/main/assets")

    @Test fun shippedModelsMatchManifestHashes() {
        val manifest = Json.parseToJsonElement(File(root, "models/manifest.json").readText()).jsonObject["models"]!!.jsonObject
        assertTrue(manifest.isNotEmpty())
        for ((name, spec) in manifest) {
            val f = File(assets, "models/$name")
            assertTrue("missing asset $f", f.exists())
            val sha = MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString("") { "%02x".format(it) }
            assertEquals(name, spec.jsonObject["sha256"]!!.jsonPrimitive.content, sha)
        }
    }

    @Test fun labelsAndExpectationParse() {
        val json = Json { ignoreUnknownKeys = true }
        val labels = json.decodeFromString(ModelLabels.serializer(), File(assets, "models/labels.json").readText())
        assertEquals(80, labels.models.getValue("yolo26n.tflite").size)
        assertEquals("person", labels.models.getValue("yolo26n.tflite")[0])
        assertEquals(listOf("drone", "helicopter", "fish", "trailer", "floating plant"), labels.models.getValue("yoloe26n_seg_custom.tflite"))
        assertEquals(listOf("sky", "water", "ground", "object", "other"), labels.models.getValue("scene_regions.tflite")) // D-044
        val exp = json.decodeFromString(SampleExpectation.serializer(), File(assets, "samples/expected.json").readText())
        assertTrue(File(assets, "samples/${exp.image}").exists())
        assertEquals(setOf("person", "umbrella"), exp.detections.getValue("yolo26n.tflite").map { it.label }.toSet())
    }
}
