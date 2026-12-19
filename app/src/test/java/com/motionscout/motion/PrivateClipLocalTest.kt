package com.motionscout.motion

import com.motionscout.bundle.BundleReader
import com.motionscout.pipeline.Frame
import com.motionscout.pipeline.GyroAlignment
import com.motionscout.testing.TestOpenCv
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import kotlin.math.sqrt

/**
 * Runs only where Mark's full clip (with images) is available locally: MOTIONSCOUT_PRIVATE_CLIP=<path to zip>.
 * The images are not in the repository (privacy, see PHASE_1 proof). Writes derived numbers only.
 */
class PrivateClipLocalTest {
    private val path = System.getenv("MOTIONSCOUT_PRIVATE_CLIP")

    private fun frames(): Pair<List<Frame>, GyroAlignment> = BundleReader(File(path!!)).use { r -> r.frames().toList() to GyroAlignment(r.gyro()) }

    /** For each frame pair with a confident image homography, how well does each gyro axis mapping predict it? */
    @Test fun calibrateGyroAxes() {
        assumeTrue("MOTIONSCOUT_PRIVATE_CLIP not set", path != null)
        TestOpenCv.load()
        val (fs, gyro) = frames()
        val k = Intrinsics.fromHfov(320, 240, ULTRAWIDE_HFOV)
        val est = EgoMotionEstimator(MotionConfig())
        val corners = listOf(0.0 to 0.0, 319.0 to 0.0, 0.0 to 239.0, 319.0 to 239.0)
        val pairs = ArrayList<Triple<DoubleArray, DoubleArray, Int>>() // image H, gyro theta, index
        val m0 = org.opencv.core.Mat(240, 320, org.opencv.core.CvType.CV_8U); val m1 = org.opencv.core.Mat(240, 320, org.opencv.core.CvType.CV_8U)
        for (i in 1 until fs.size) {
            m0.put(0, 0, fs[i - 1].data); m1.put(0, 0, fs[i].data)
            val e = est.estimate(m0, m1, null, StageTimer())
            if (e.method != EgoMethod.HOMOGRAPHY || e.inliers < 60) continue
            val theta = gyro.integrate(fs[i - 1].midExposureNs, fs[i].midExposureNs) ?: continue
            pairs += Triple(EgoMotionEstimator.toList(e.h).toDoubleArray(), theta, i)
        }
        fun err(h1: DoubleArray, h2: DoubleArray) = sqrt(corners.sumOf { (x, y) ->
            val (a, b) = BlobAssociator.apply(h1, x, y); val (c, d) = BlobAssociator.apply(h2, x, y); (a - c) * (a - c) + (b - d) * (b - d) } / 4)
        val identity = doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0)
        val ranking = GyroAxes.all().map { ax ->
            val errs = pairs.map { (h, th, _) -> val g = DoubleArray(9); ax.homography(th, k).get(0, 0, g); err(h, g) }.sorted()
            ax.map to errs[errs.size / 2]
        }.sortedBy { it.second }
        println("pairs used: ${pairs.size} of ${fs.size - 1}")
        println("median corner error with no compensation (identity): ${"%.2f".format(pairs.map { err(it.first, identity) }.sorted()[pairs.size / 2])} px")
        ranking.take(6).forEach { println("axes ${it.first}: median corner error ${"%.2f".format(it.second)} px") }
        // Pairs with clear motion only (no-compensation error > 1.5 px): the mapping must win there too.
        val big = pairs.filter { err(it.first, identity) > 1.5 }
        val bigRank = GyroAxes.all().map { ax ->
            val errs = big.map { (h, th, _) -> val g = DoubleArray(9); ax.homography(th, k).get(0, 0, g); err(h, g) }.sorted()
            ax.map to errs[errs.size / 2]
        }.sortedBy { it.second }
        println("pairs with motion > 1.5 px: ${big.size}; median no-compensation error ${"%.2f".format(big.map { err(it.first, identity) }.sorted()[big.size / 2])} px")
        bigRank.take(4).forEach { println("  axes ${it.first}: median ${"%.2f".format(it.second)} px") }
        // Camera/gyro time offset with the best mapping (rolling shutter, filter delay).
        val best = GyroAxes(bigRank[0].first)
        for (offMs in listOf(-20, -10, -5, 0, 5, 10, 20)) {
            val errs = big.map { (h, _, i) ->
                val th = gyro.integrate(fs[i - 1].midExposureNs + offMs * 1_000_000L, fs[i].midExposureNs + offMs * 1_000_000L) ?: return@map Double.NaN
                val g = DoubleArray(9); best.homography(th, k).get(0, 0, g); err(h, g) }.filter { !it.isNaN() }.sorted()
            println("  offset ${offMs} ms: median ${"%.2f".format(errs[errs.size / 2])} px")
        }
        // Derived numbers only (no images): image homography + gyro rotation per pair, for a CI regression test.
        val out = File(System.getenv("MOTIONSCOUT_FIXTURE_OUT") ?: return)
        out.writeText("# frame index i, then the image homography frame i-1 -> i (row-major, 320x240 work resolution), from Mark's Phase 1 clip.\n" +
            pairs.joinToString("\n", postfix = "\n") { (h, _, i) -> "$i ${h.joinToString(" ") { "%.9g".format(it) }}" })
        println("wrote ${out.path}")
    }

    /** End-to-end replay of the real clip (images included): blobs per frame and per-stage timing. */
    @Test fun replayRealClip() {
        assumeTrue("MOTIONSCOUT_PRIVATE_CLIP not set", path != null)
        TestOpenCv.load()
        val (fs, gyro) = frames()
        // MOTIONSCOUT_OLD=1: the Phase 2 engine as first shipped (no small-object path, IoU-only matching), for comparison.
        val cfg = if (System.getenv("MOTIONSCOUT_OLD") != null) MotionConfig(smallObjects = false, coastFrames = 0, mergeGapPx = -1.0, assocDistanceGate = false).d040Tracker()
            else MotionConfig(parallaxFilter = System.getenv("MOTIONSCOUT_NO_PARALLAX") == null) // D-040 on/off
                .let { if (System.getenv("MOTIONSCOUT_OLD_TRACKER") != null) it.d040Tracker() else it } // D-041 on/off
                .let { c -> System.getenv("MOTIONSCOUT_CFG")?.let { variant(c, it) } ?: c }
        // D-043: the accelerometer, in clips from 0.2.9 on (older clips: none, so no walk detection).
        val acc = BundleReader(File(path!!)).use { it.accel() }
        val engine = MotionEngine(cfg, hFovFor = { ULTRAWIDE_HFOV }, gyro = { a, b -> gyro.integrate(a, b) },
            accel = if (acc.isEmpty()) null else { t0, t1 -> acc.filter { it.timestampNs in t0..t1 } })
        val bus = com.motionscout.pipeline.FrameBus()
        val log = StringBuilder()
        var idx = -1
        // MOTIONSCOUT_UPSCALE=4: frames upscaled 4× (cubic). The compact clips are 320×240, so the change stage then runs
        // at 1280 as on the phone; the hand's tremor and the rolling shutter scale with it, sensor noise doesn't.
        val up = System.getenv("MOTIONSCOUT_UPSCALE")?.toIntOrNull() ?: 1
        fun scaled(f: Frame): Frame {
            if (up == 1) return f
            val m = org.opencv.core.Mat(f.height, f.width, org.opencv.core.CvType.CV_8U); m.put(0, 0, f.luma())
            val o = org.opencv.core.Mat(); org.opencv.imgproc.Imgproc.resize(m, o, org.opencv.core.Size(f.width * up.toDouble(), f.height * up.toDouble()), 0.0, 0.0, org.opencv.imgproc.Imgproc.INTER_CUBIC)
            val d = ByteArray(f.width * up * f.height * up); o.get(0, 0, d)
            return Frame(f.timestampNs, f.width * up, f.height * up, com.motionscout.pipeline.PixelFormat.GRAY8, d, f.rotationDegrees, f.meta, f.arrivalNs)
        }
        bus.subscribe("motion") { f0 -> idx++; val f = scaled(f0); engine.process(f)?.let { r ->
            log.append("$idx ${r.ego.method} inl=${r.ego.inliers}/${r.ego.tracked} thr=${"%.2f".format(r.thresholdPx)} blobs=${r.blobs.size} cand=${r.candidates.size} reg=${r.changeRegions} walk=${r.walking} gyroEpi=${r.epipoleGyro} epi=${r.epipole?.let { e -> "%.4f,%.4f,%.6f".format(e[0], e[1], e[2]) }} par=${r.parallaxPx?.let { "%.2f".format(it) }}")
            r.blobs.forEach { b -> log.append(" [#${b.id}${b.source.name.first()} ${"%.1f".format(b.x)},${"%.1f".format(b.y)} ${"%.1f".format(b.w)}x${"%.1f".format(b.h)} a=${"%.0f".format(b.area)} flow=(${"%.1f".format(b.flowDx)},${"%.1f".format(b.flowDy)}) rate=${b.areaRate?.let { "%.3f".format(it) }} m=${b.missed}]") }
            log.append("\n") } }
        BundleReader(File(path!!)).use { com.motionscout.pipeline.ReplaySource(it, bus).run() }
        val s = engine.stats.summary()
        println("frames=${s.frames} ego=${s.egoMethods} blobsPerFrame=${s.blobsPerFrame} epipoleFrames=${s.epipoleFrames} parallaxHidden=${s.parallaxHiddenPerFrame}")
        s.stageMs.forEach { (k, v) -> println("stage $k: median ${"%.2f".format(v.median)} ms p95 ${"%.2f".format(v.p95)} ms") }
        System.getenv("MOTIONSCOUT_LOG_OUT")?.let { File(it).writeText(log.toString()); println("log -> $it") }
    }

    /** MOTIONSCOUT_CFG="key=value,…" for local experiments: a few tuning keys only. */
    private fun variant(c: MotionConfig, spec: String): MotionConfig = spec.split(',').filter { it.isNotBlank() }.fold(c) { m, kv ->
        val (k, v) = kv.split('=').let { it[0].trim() to it[1].trim() }
        when (k) {
            "pairs" -> m.copy(changePairs = v.split(';').map { p -> p.split(':').let { it[0].toInt() to it[1].toInt() } })
            "gaps" -> m.copy(tentativeMaxMissed = v.toInt())
            "weak" -> m.copy(weakBlobs = v.toBoolean())
            "hungarian" -> m.copy(hungarian = v.toBoolean())
            "epsMax" -> m.copy(changeEpsMax = v.toDouble())
            "noiseK" -> m.copy(changeNoiseK = v.toDouble())
            "changeAge" -> m.copy(minChangeTrackAge = v.toInt())
            "hitRate" -> m.copy(minTrackHitRate = v.toDouble())
            "epsScale" -> m.copy(changeEpsMaxScales = v.toBoolean())
            else -> error("unknown key $k")
        }
    }

    companion object { const val ULTRAWIDE_HFOV = 96.9 }
}
