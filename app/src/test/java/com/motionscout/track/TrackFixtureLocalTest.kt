package com.motionscout.track

import com.motionscout.bundle.BundleReader
import com.motionscout.motion.MotionConfig
import com.motionscout.motion.MotionEngine
import com.motionscout.motion.MotionResult
import com.motionscout.pipeline.Frame
import com.motionscout.pipeline.GyroAlignment
import com.motionscout.testing.TestOpenCv
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.Locale

/**
 * Local only (Mark's clips have images of his home and are not committed): runs the Phase 2 engine on a clip, as the
 * phone would (frames upscaled to the phone's 1280 px analysis, gyro, ultrawide FOV), and writes the tracker's input
 * as derived numbers only: per frame the time, camera homography, gyro rotation and the confirmed blobs' boxes.
 * MOTIONSCOUT_PRIVATE_CLIP=<zip> MOTIONSCOUT_TRACK_FIXTURE_OUT=<txt> [MOTIONSCOUT_UPSCALE=4].
 * [TrackReplayTest] reads the files in CI.
 */
class TrackFixtureLocalTest {
    private val path = System.getenv("MOTIONSCOUT_PRIVATE_CLIP")

    @Test fun writeTrackerInput() {
        assumeTrue("MOTIONSCOUT_PRIVATE_CLIP not set", path != null)
        val out = File(System.getenv("MOTIONSCOUT_TRACK_FIXTURE_OUT") ?: return)
        TestOpenCv.load()
        val up = System.getenv("MOTIONSCOUT_UPSCALE")?.toIntOrNull() ?: 4
        val (frames, gyro) = BundleReader(File(path!!)).use { r -> r.frames().toList() to GyroAlignment(r.gyro()) }
        val acc = BundleReader(File(path)).use { it.accel() }
        val engine = MotionEngine(MotionConfig(), hFovFor = { HFOV }, gyro = { a, b -> gyro.integrate(a, b) },
            accel = if (acc.isEmpty()) null else { t0, t1 -> acc.filter { it.timestampNs in t0..t1 } })
        val sb = StringBuilder()
        sb.append("# Phase 4 tracker input (D-046), derived from Mark's clip ${File(path).name.substringAfter('-')} (no images).\n")
        sb.append("# Phase 2 engine at ${up}x upscale; F index tNs segment method hFov h[9] r[9]|-; B id x y w h flowDx flowDy age missed source\n")
        for ((i, f0) in frames.withIndex()) {
            val r = engine.process(scaled(f0, up)) ?: continue
            write(sb, i, r)
        }
        out.writeText(sb.toString())
        println("wrote ${out.path}: ${frames.size} frames")
    }

    private fun write(sb: StringBuilder, i: Int, r: MotionResult) {
        fun g(v: Double) = String.format(Locale.US, "%.6g", v)
        sb.append("F $i ${r.timestampNs} ${r.segment} ${r.ego.method} ${r.hFovDeg ?: "-"} ${r.width} ${r.height} ")
        sb.append(if (r.ego.h.size == 9) r.ego.h.joinToString(" ") { g(it) } else "-")
        sb.append(' ')
        sb.append(r.rotationH?.joinToString(" ") { g(it) } ?: "-")
        sb.append('\n')
        for (b in r.blobs) sb.append("B ${b.id} ${g(b.x)} ${g(b.y)} ${g(b.w)} ${g(b.h)} ${g(b.flowDx)} ${g(b.flowDy)} ${b.age} ${b.missed} ${b.source}\n")
    }

    private fun scaled(f: Frame, up: Int): Frame {
        if (up == 1) return f
        val m = org.opencv.core.Mat(f.height, f.width, org.opencv.core.CvType.CV_8U); m.put(0, 0, f.luma())
        val o = org.opencv.core.Mat()
        org.opencv.imgproc.Imgproc.resize(m, o, org.opencv.core.Size(f.width * up.toDouble(), f.height * up.toDouble()), 0.0, 0.0, org.opencv.imgproc.Imgproc.INTER_CUBIC)
        val d = ByteArray(f.width * up * f.height * up); o.get(0, 0, d)
        m.release(); o.release()
        return Frame(f.timestampNs, f.width * up, f.height * up, com.motionscout.pipeline.PixelFormat.GRAY8, d, f.rotationDegrees, f.meta, f.arrivalNs)
    }

    private companion object { const val HFOV = 96.9 }
}
