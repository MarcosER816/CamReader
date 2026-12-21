package com.motionscout.motion

import com.motionscout.bundle.BundleReader
import com.motionscout.pipeline.Frame
import com.motionscout.pipeline.FrameBus
import com.motionscout.pipeline.ReplaySource
import com.motionscout.settings.withSensitivity
import com.motionscout.testing.FrameAugment
import com.motionscout.testing.TestOpenCv
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * Phase 2 end-to-end on the four public street clips (testdata/public, real traffic and pedestrians), clean and degraded.
 * No gyro and no camera metadata here, so ego-motion is image-only. Logs blobs per frame and per-stage timing.
 */
class MotionPublicClipsTest {
    private val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "testdata/public/sources.json").exists() }
    private val ids = listOf("crosswalk_close_call", "alewife_intersection", "red_light_cyclist", "appleton_mass_ave")

    companion object { val STILL = setOf("alewife_intersection", "red_light_cyclist") }

    @Before fun load() = TestOpenCv.load()

    private fun frames(id: String): List<Frame> {
        val bus = FrameBus(); val got = ArrayList<Frame>()
        bus.subscribe("collect") { got += it }
        BundleReader(File(root, "testdata/public/$id.zip")).use { ReplaySource(it, bus).run() }
        return got
    }

    class Run(val results: List<MotionResult?>, val summary: MotionSummary, val log: String)

    private fun run(frames: List<Frame>): Run {
        val engine = MotionEngine(MotionConfig(parallaxFilter = System.getenv("MOTIONSCOUT_NO_PARALLAX") == null))
        val results = frames.map { engine.process(it) }
        val log = results.withIndex().filter { it.value != null }.joinToString("\n") { (i, r) ->
            "$i ${r!!.ego.method} blobs=${r.blobs.map { "#${it.id}${it.source.name.first()} ${"%.1f".format(it.x)},${"%.1f".format(it.y)} ${"%.1f".format(it.w)}x${"%.1f".format(it.h)} flow=(${"%.1f".format(it.flowDx)},${"%.1f".format(it.flowDy)})" }}"
        }
        return Run(results, engine.stats.summary(), log)
    }

    @Test fun streetClipsCleanAndDegraded() {
        val variants: List<Pair<String, (List<Frame>) -> List<Frame>>> = listOf(
            "clean" to { fs -> fs },
            "noise σ8" to { fs -> fs.map { FrameAugment.gaussian(it, 8.0, seed = (it.timestampNs / 1000).toInt()) } },
            "dark ×0.4" to { fs -> fs.map { FrameAugment.gain(it, 0.4) } },
            "motion blur 4" to { fs -> fs.map { FrameAugment.motionBlurH(it, 4) } },
            "drops 10% + jitter" to { fs -> FrameAugment.dropAndJitter(fs, 0.1, 3_000_000L, seed = 9) },
        )
        for (id in ids) {
            val src = frames(id)
            for ((name, aug) in variants) {
                val r = run(aug(src))
                val s = r.summary
                val withBlob = r.results.count { (it?.blobs?.size ?: 0) > 0 }
                val tracks = r.results.filterNotNull().flatMap { it.blobs }.groupingBy { it.id }.eachCount()
                println("$id [$name]: frames ${s.frames}, ego ${s.egoMethods}, frames with blobs $withBlob, blobs/frame median ${s.blobsPerFrame.median} " +
                    "max ${s.blobsPerFrame.max}, tracks ${tracks.size} (longest ${tracks.values.maxOrNull() ?: 0} frames), total ms median ${"%.2f".format(s.stageMs["total"]!!.median)}, " +
                    "epipole frames ${s.epipoleFrames}, hidden/frame max ${s.parallaxHiddenPerFrame?.max}")
                if (name == "clean") System.getenv("MOTIONSCOUT_LOG_DIR")?.let { File(it, "$id.txt").writeText(r.log) }
                if (name == "clean") println(r.log.lines().filter { "blobs=[]" !in it }.take(6).joinToString("\n") { "    $it" })
                assertTrue(s.frames > 0)
                assertEquals(s.frames.toInt(), r.results.count { it != null })
                // Still camera (alewife; red_light is filmed from a bike stopped at the light): moving cars must be tracked
                // for at least ~2/3 s in every variant. The two clips filmed while riding are informational: forward
                // translation gives parallax a homography cannot model, and the followed truck in appleton barely moves
                // relative to the camera (D-034).
                if (id in STILL) assertTrue("$id [$name] longest track", (tracks.values.maxOrNull() ?: 0) >= 20)
            }
        }
    }

    /**
     * Phase 9 (D-052): the motion-sensitivity setting on the two still-camera clips, clean and with σ8 noise. Lower
     * sensitivity (higher noise multiples) must mark fewer motion pixels and higher more; at Low the moving cars must
     * still be tracked for 2/3 s (the setting trims noise, not the objects).
     */
    @Test fun sensitivityChangesHowMuchMotionCounts() {
        for (id in STILL) {
            val clean = frames(id)
            for ((name, fs) in listOf("clean" to clean, "noise σ8" to clean.map { FrameAugment.gaussian(it, 8.0, seed = (it.timestampNs / 1000).toInt()) })) {
                val px = com.motionscout.settings.Sensitivity.entries.associateWith { sens ->
                    val engine = MotionEngine(MotionConfig(parallaxFilter = System.getenv("MOTIONSCOUT_NO_PARALLAX") == null).withSensitivity(sens))
                    val rs = fs.map { engine.process(it) }
                    val maskPx = rs.filterNotNull().sumOf { r -> r.mask.count { it.toInt() != 0 }.toLong() }
                    val tracks = rs.filterNotNull().flatMap { it.blobs }.groupingBy { it.id }.eachCount()
                    println("$id [$name] ${sens.name}: mask px $maskPx, blob-frames ${tracks.values.sum()}, tracks ${tracks.size}, longest ${tracks.values.maxOrNull() ?: 0}")
                    if (sens == com.motionscout.settings.Sensitivity.LOW) assertTrue("$id [$name] Low still tracks the cars", (tracks.values.maxOrNull() ?: 0) >= 20)
                    maskPx
                }
                val (low, normal, high) = com.motionscout.settings.Sensitivity.entries.map { px.getValue(it) }
                assertTrue("$id [$name] mask px low $low < normal $normal < high $high", low < normal && normal < high)
            }
        }
    }
}
