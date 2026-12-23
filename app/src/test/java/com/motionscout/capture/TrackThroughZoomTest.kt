package com.motionscout.capture

import com.motionscout.motion.EgoMethod
import com.motionscout.motion.EgoMotion
import com.motionscout.motion.MotionEngine
import com.motionscout.motion.MotionResult
import com.motionscout.motion.Blob
import com.motionscout.pipeline.Frame
import com.motionscout.pipeline.FrameMeta
import com.motionscout.testing.SyntheticScene
import com.motionscout.testing.TestOpenCv
import com.motionscout.track.TrackingStage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.tan

/**
 * Phase 6 task 3 (D-049): tracks keep their ids through a lens switch. The motion engine restarts on a new physical
 * camera (its frames don't chain) but hands the tracker a bridge: the focal-length ratio about the centre (× the gyro's
 * rotation over the gap); the tracker moves its tracks by it.
 */
class TrackThroughZoomTest {
    private val w = 320; private val h = 240

    /** The engine on synthetic frames: lens "3" (ultrawide, 98.02°) until frame 6, then lens "4" (tele, 32.48°) at 2.4×. */
    @Test fun engineBridgesALensSwitchAndNothingElse() {
        TestOpenCv.load()
        val fov = mapOf("3" to 98.02, "4" to 32.48)
        val engine = MotionEngine(hFovFor = { f -> f.meta?.physicalCameraId?.let(fov::get) })
        val scene = SyntheticScene()
        fun frame(t: Int, lens: String, ts: Long = 1_000_000_000L + t * 33_333_333L): Frame {
            val f = scene.frame(t, ts)
            return Frame(f.timestampNs, f.width, f.height, f.format, f.data, 90, FrameMeta(ts, zoomRatio = if (lens == "3") 0.6f else 2.4f, physicalCameraId = lens), f.arrivalNs)
        }
        val rs = (0 until 10).map { t -> engine.process(frame(t, if (t < 6) "3" else "4")) }
        assertNull("the switch frame restarts the engine", rs[6])
        val first = rs[7]!!
        val b = first.bridge!!
        val s = tan(Math.toRadians(98.02 / 2)) / tan(Math.toRadians(32.48 / 2))
        val expect = MotionEngine.scaleAboutCentre(doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0), s, w, h)
        println("bridge scale ${"%.4f".format(b[0])} (focal ratio ${"%.4f".format(s)}), from segment ${first.bridgeFrom} to ${first.segment}")
        for (i in 0 until 9) assertEquals(expect[i], b[i], 1e-9)
        assertEquals(rs[5]!!.segment, first.bridgeFrom)
        assertEquals(first.segment, rs[5]!!.segment + 1)
        assertNull("only the first result after the switch carries it", rs[8]!!.bridge)
        // a gap longer than maxBridgeGapNs (or any other restart): no bridge
        val e2 = MotionEngine(hFovFor = { f -> f.meta?.physicalCameraId?.let(fov::get) })
        for (t in 0 until 4) e2.process(frame(t, "3"))
        assertNull(e2.process(frame(4, "4", ts = 1_000_000_000L + 3 * 33_333_333L + 1_000_000_000L)))
        assertNull(e2.process(frame(5, "4", ts = 1_000_000_000L + 3 * 33_333_333L + 1_033_333_333L))!!.bridge)
        // D-066: a pause of the camera on the same lens (it takes a photo) is bridged without a scale
        val e3 = MotionEngine(hFovFor = { f -> f.meta?.physicalCameraId?.let(fov::get) })
        for (t in 0 until 4) e3.process(frame(t, "3"))
        assertNull(e3.process(frame(4, "3", ts = 1_000_000_000L + 3 * 33_333_333L + 700_000_000L)))
        val pause = e3.process(frame(5, "3", ts = 1_000_000_000L + 3 * 33_333_333L + 733_333_333L))!!.bridge!!
        for (i in 0 until 9) assertEquals(if (i % 4 == 0) 1.0 else 0.0, pause[i], 1e-9)
    }

    private fun result(ts: Long, seg: Int, blobs: List<Blob>, bridge: DoubleArray? = null, from: Int = -1) =
        MotionResult(ts, w, h, 90, EgoMotion(EgoMethod.HOMOGRAPHY, 100, 90, 0.9, listOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0)),
            blobs, emptyList(), ByteArray(0), 0.0, 0.0, FloatArray(0), emptyMap()).also {
            it.segment = seg; it.bridge = bridge; it.bridgeFrom = from; it.prevTimestampNs = ts - 33_333_333L
        }

    private fun blob(id: Int, cx: Double, cy: Double, bw: Double, bh: Double) = Blob(id, cx - bw / 2, cy - bh / 2, bw, bh, cx, cy, bw * bh, 0.0, 0.0, null, 10)

    /** TrackingStage: a bridged segment keeps the track id (and its distance-relevant size); an unbridged one starts again. */
    @Test fun trackingKeepsIdsAcrossTheBridge() {
        fun runOnce(bridged: Boolean): Pair<Int, Int> {
            val st = TrackingStage(com.motionscout.track.TrackerConfig(verify = false)) // a still box: the D-055 gate is not what this tests
            var ts = 0L
            var id0 = -1
            // segment 0: a 10 × 24 person at (175, 130) on the ultrawide
            for (i in 0 until 20) { ts += 33_333_333L; id0 = st.onMotion(result(ts, 0, listOf(blob(1, 175.0, 130.0, 10.0, 24.0)))).tracks.shown.single().id }
            // the switch to 4× the focal length: one frame missing, then the same person 4× larger, 4× further from the centre
            val s = 4.0
            val b = MotionEngine.scaleAboutCentre(doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0), s, w, h)
            val cx = (w - 1) / 2.0 + (175.0 - (w - 1) / 2.0) * s; val cy = (h - 1) / 2.0 + (130.0 - (h - 1) / 2.0) * s
            ts += 66_666_666L
            var shown = st.onMotion(result(ts, 1, emptyList(), if (bridged) b else null, if (bridged) 0 else -1)).tracks.shown
            // Phase 2 needs a few frames to confirm blobs again on the new lens
            for (i in 0 until 3) { ts += 33_333_333L; shown = st.onMotion(result(ts, 1, emptyList())).tracks.shown }
            ts += 33_333_333L
            shown = st.onMotion(result(ts, 1, listOf(blob(50, cx, cy, 40.0, 96.0)))).tracks.shown
            val t = shown.single { it.seen }
            println("${if (bridged) "bridged" else "not bridged"}: id before $id0, after ${t.id}, box ${"%.1f×%.1f".format(t.w, t.h)} at (${"%.1f".format(t.cx)}, ${"%.1f".format(t.cy)}), bridges ${st.bridged}")
            return id0 to t.id
        }
        val (before, after) = runOnce(true)
        assertEquals("same id through the lens switch", before, after)
        val (b2, a2) = runOnce(false)
        assertTrue("without a bridge the track starts again", b2 != a2)
    }
}
