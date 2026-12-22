package com.motionscout.motion

import com.motionscout.pipeline.Frame
import com.motionscout.pipeline.PixelFormat
import com.motionscout.testing.TestOpenCv
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/** D-063: the colour of a camera frame at the size of the motion stage's work picture. */
class WorkChromaTest {
    @Before fun load() = TestOpenCv.load()

    /** U is 100 left of the middle and 180 right of it, V is 90 above the middle and 200 below. */
    private fun frame(w: Int, h: Int, t: Long = 0): Frame {
        val d = ByteArray(w * h * 3 / 2); val cw = w / 2; val ch = h / 2; val rnd = java.util.Random(5)
        for (i in 0 until w * h) d[i] = (60 + rnd.nextInt(120)).toByte()
        for (y in 0 until ch) for (x in 0 until cw) { d[w * h + y * cw + x] = (if (x < cw / 2) 100 else 180).toByte(); d[w * h + cw * ch + y * cw + x] = (if (y < ch / 2) 90 else 200).toByte() }
        return Frame(t, w, h, PixelFormat.I420, d, 90, null, t)
    }

    @Test fun planesInTheirPlacesAtAnySize() {
        for ((w, h) in listOf(1280 to 960, 640 to 480, 320 to 240)) {
            val c = WorkChroma.of(frame(w, h), 320, 240)!!
            fun at(plane: Int, x: Int, y: Int) = c[plane * 320 * 240 + y * 320 + x].toInt() and 0xFF
            assertEquals(2 * 320 * 240, c.size)
            assertArrayEquals("$w", intArrayOf(100, 180, 90, 200), intArrayOf(at(0, 20, 200), at(0, 300, 20), at(1, 300, 20), at(1, 20, 200)))
        }
    }

    @Test fun greyFramesHaveNone() {
        assertNull(WorkChroma.of(Frame(0, 640, 480, PixelFormat.GRAY8, ByteArray(640 * 480), 90, null, 0), 320, 240))
    }

    @Test fun theMotionStageHandsItOn() {
        val e = MotionEngine(MotionConfig()); e.process(frame(1280, 960)); val r = e.process(frame(1280, 960, 33_333_333L))!!
        assertNotNull(r.chroma); assertEquals(2 * r.width * r.height, r.chroma!!.size)
        val f = frame(1280, 960); val ms = (0 until 60).map { val t = System.nanoTime(); WorkChroma.of(f, 320, 240); (System.nanoTime() - t) / 1e6 }.sorted()[30]
        println(String.format(java.util.Locale.US, "colour planes of a 1280x960 frame: %.2f ms (median, desktop JVM)", ms))
    }
}
