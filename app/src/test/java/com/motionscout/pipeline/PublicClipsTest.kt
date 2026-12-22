package com.motionscout.pipeline

import com.motionscout.bundle.BundleManifest
import com.motionscout.bundle.BundleReader
import com.motionscout.bundle.BundleWriter
import com.motionscout.testing.FrameAugment
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Real street footage (openly licensed public videos, testdata/public/) replayed through the live pipeline's
 * FrameBus, clean and with deterministic degradations. Not phone footage: no gyro, no camera metadata.
 */
class PublicClipsTest {
    @get:Rule val tmp = TemporaryFolder()

    private val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "testdata/public/sources.json").exists() }
    private val dir = File(root, "testdata/public")
    private val sources = Json.parseToJsonElement(File(dir, "sources.json").readText()).jsonObject["clips"]!!.jsonArray.map { it.jsonObject }
    private val lock = Json.parseToJsonElement(File(dir, "sources.lock.json").readText()).jsonObject["clips"]!!.jsonObject
    private fun JsonObject.s(k: String) = this[k]!!.jsonPrimitive.content

    private fun replay(file: File): List<Frame> {
        val bus = FrameBus()
        val got = ArrayList<Frame>()
        bus.subscribe("collect") { got += it }
        BundleReader(file).use { ReplaySource(it, bus).run() }
        return got
    }

    private fun lumaDiff(a: Frame, b: Frame): Double {
        var s = 0L
        for (i in a.data.indices) s += abs((a.data[i].toInt() and 0xFF) - (b.data[i].toInt() and 0xFF))
        return s.toDouble() / a.data.size
    }

    private fun stdDev(f: Frame): Double {
        val v = f.data.map { (it.toInt() and 0xFF).toDouble() }
        val m = v.average()
        return sqrt(v.sumOf { (it - m) * (it - m) } / v.size)
    }

    @Test fun bundlesMatchLockAndAttribution() {
        assertEquals(6, sources.size)
        val attribution = File(dir, "ATTRIBUTION.md").readText()
        for (c in sources) {
            val id = c.s("id")
            val zip = File(dir, "$id.zip")
            val l = lock[id]!!.jsonObject
            val sha = MessageDigest.getInstance("SHA-256").digest(zip.readBytes()).joinToString("") { "%02x".format(it) }
            assertEquals("$id sha256", l.s("bundleSha256"), sha)
            BundleReader(zip).use { r ->
                val m = r.manifest
                assertEquals(320, m.width); assertEquals(240, m.height); assertEquals(PixelFormat.GRAY8, m.format)
                assertEquals(l["frames"]!!.jsonPrimitive.int, m.frameCount)
                assertEquals(0, m.gyroCount)
                assertFalse(m.cameraTimestampSourceRealtime)
                assertTrue(m.notes.contains(c.s("author")) && m.notes.contains(c.s("license")) && m.notes.contains("not from the phone"))
            }
            // Colour 640x480 excerpt of the same segment (for detection / object search), pinned by hash.
            val mp4 = File(dir, "color/$id.mp4")
            val mp4Sha = MessageDigest.getInstance("SHA-256").digest(mp4.readBytes()).joinToString("") { "%02x".format(it) }
            assertEquals("$id colour mp4 sha256", l.s("colorMp4Sha256"), mp4Sha)
            for (k in listOf("title", "author", "license", "page")) assertTrue("$id $k in ATTRIBUTION.md", attribution.contains(c.s(k)))
        }
    }

    @Test fun cleanClipsReplayThroughThePipeline() {
        for (c in sources) {
            val id = c.s("id")
            val frames = replay(File(dir, "$id.zip"))
            assertEquals(id, (c["durationS"]!!.jsonPrimitive.content.toDouble() * 30).toInt(), frames.size)
            frames.zipWithNext().forEach { (a, b) -> assertTrue(abs(b.timestampNs - a.timestampNs - 33_333_333L) <= 1) }
            // Real scenes, not blank: every frame has texture.
            assertTrue(id, frames.all { stdDev(it) > 20 })
            // Real motion: no frozen (duplicate) frames, and a clear median frame-to-frame change.
            val diffs = frames.zipWithNext().map { (a, b) -> lumaDiff(a, b) }
            assertTrue("$id has a frozen frame", diffs.all { it > 0.1 })
            assertTrue("$id median diff ${diffs.sorted()[diffs.size / 2]}", diffs.sorted()[diffs.size / 2] > 1.0)
            // SessionStats (the HUD/export numbers) consume replayed frames like live ones.
            val stats = SessionStats()
            frames.forEach { stats.onFrame(it, 1_000_000L) }
            assertEquals(frames.size.toLong(), stats.summary().frames)
            assertEquals(0.0, stats.summary().metaHitRate!!, 0.0)
        }
    }

    /** Writes [frames] as a bundle, replays it and checks nothing was lost on the way. */
    private fun roundTrip(name: String, template: BundleManifest, frames: List<Frame>): List<Frame> {
        val f = File(tmp.root, "$name.zip")
        f.outputStream().use { os -> BundleWriter(os, template.copy(preset = "PUBLIC+$name", notes = "")).use { w -> frames.forEach(w::writeFrame); w.finish(emptyList()) } }
        val back = replay(f)
        assertEquals(frames.size, back.size)
        frames.zip(back).forEach { (a, b) -> assertEquals(a.timestampNs, b.timestampNs); assertArrayEquals(a.data, b.data) }
        return back
    }

    @Test fun noisyVariantsReplayAndHaveTheIntendedStatistics() {
        for (c in sources) {
            val id = c.s("id")
            val zip = File(dir, "$id.zip")
            val template = BundleReader(zip).use { it.manifest }
            val clean = replay(zip)

            // 1. Sensor noise, sigma 8: measured on mid-grey pixels (no clipping) it is 8 +- 5 %, zero mean.
            val noisy = roundTrip("${id}_noise8", template, clean.map { FrameAugment.gaussian(it, 8.0, seed = 1) })
            var n = 0L; var sum = 0.0; var sq = 0.0
            for ((a, b) in clean.zip(noisy)) for (i in a.data.indices) {
                val y = a.data[i].toInt() and 0xFF
                if (y in 40..215) { val d = ((b.data[i].toInt() and 0xFF) - y).toDouble(); n++; sum += d; sq += d * d }
            }
            val mean = sum / n; val sigma = sqrt(sq / n - mean * mean)
            assertEquals("$id noise sigma", 8.0, sigma, 0.4)
            assertEquals("$id noise mean", 0.0, mean, 0.1)
            // Deterministic: same seed → same bytes; other seed → different.
            assertArrayEquals(noisy[5].data, FrameAugment.gaussian(clean[5], 8.0, seed = 1).data)
            assertFalse(noisy[5].data.contentEquals(FrameAugment.gaussian(clean[5], 8.0, seed = 2).data))

            // 2. Low light: gain 0.3 plus noise; mean brightness drops to ~30 %.
            val dark = roundTrip("${id}_lowlight", template, clean.map { FrameAugment.gaussian(FrameAugment.gain(it, 0.3), 4.0, seed = 3) })
            val cleanMean = clean.sumOf { f -> f.data.sumOf { (it.toInt() and 0xFF).toLong() } }.toDouble() / clean.size / (320 * 240)
            val darkMean = dark.sumOf { f -> f.data.sumOf { (it.toInt() and 0xFF).toLong() } }.toDouble() / dark.size / (320 * 240)
            assertEquals("$id low light mean", 0.3 * cleanMean, darkMean, 1.5)

            // 3. Motion blur: horizontal detail (mean |dx|) falls by more than 30 %.
            val blurred = roundTrip("${id}_blur", template, clean.map { FrameAugment.motionBlurH(it, 3) })
            fun dx(f: Frame): Double { var s = 0L; for (r in 0 until 240) for (x in 1 until 320) s += abs((f.data[r * 320 + x].toInt() and 0xFF) - (f.data[r * 320 + x - 1].toInt() and 0xFF)); return s.toDouble() }
            assertTrue("$id blur", dx(blurred[60]) < 0.7 * dx(clean[60]))

            // 4. Dead/hot pixels: 1 % of pixels forced to 0 or 255.
            val sp = FrameAugment.saltPepper(clean[10], 0.01, seed = 4)
            val changed = sp.data.indices.count { sp.data[it] != clean[10].data[it] }
            assertTrue("$id salt-pepper $changed", changed in 400..1000)

            // 5. Dropped frames + timestamp jitter: ~10 % fewer frames, still strictly increasing.
            val dropped = roundTrip("${id}_drop", template, FrameAugment.dropAndJitter(clean, 0.1, 2_000_000L, seed = 5))
            assertTrue("$id dropped ${dropped.size}", dropped.size in 95..117)
            dropped.zipWithNext().forEach { (a, b) -> assertTrue(b.timestampNs > a.timestampNs) }
        }
    }
}
