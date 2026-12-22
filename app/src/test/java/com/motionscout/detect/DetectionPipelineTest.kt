package com.motionscout.detect

import com.motionscout.motion.Blob
import com.motionscout.motion.EgoMethod
import com.motionscout.motion.EgoMotion
import com.motionscout.motion.MotionResult
import com.motionscout.pipeline.Frame
import com.motionscout.pipeline.PixelFormat
import com.motionscout.testing.TestOpenCv
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Phase 3 end to end without LiteRT: real frames (portrait, rotated 90°) → the app's preprocessing → a stand-in
 * detector that reports every bright rectangle it sees in the model input as a "car" (NMS-free rows, model px) →
 * the app's decoder and box mapping → fusion with motion blobs. A moving car is labelled, a parked one is ignored,
 * a mover with nothing on it becomes unknown, and the scene region re-weights the label.
 */
class DetectionPipelineTest {
    @Before fun load() = TestOpenCv.load()

    private val w = 320; private val h = 240

    /** Bright rectangles (frame px) on a dark frame. */
    private fun frame(t: Long, rects: List<IntArray>): Frame {
        val d = ByteArray(w * h) { 30 }
        for (r in rects) for (y in r[1] until r[1] + r[3]) for (x in r[0] until r[0] + r[2]) d[y * w + x] = 250.toByte()
        return Frame(t, w, h, PixelFormat.GRAY8, d, 90, null, t)
    }

    private class Fake(var sceneChannel: Int) : ModelRunner {
        var runs = HashMap<DetectModel, Int>()
        override fun backend(model: DetectModel) = "fake"
        override fun lastMs(model: DetectModel) = 1.0
        override fun close() {}
        override fun run(model: DetectModel, input: FloatArray): FloatArray {
            runs.merge(model, 1, Int::plus)
            if (model == DetectModel.SCENE) {
                val g = DetectModel.SCENE.inputSize / 8
                return FloatArray(5 * g * g).also { a -> for (i in 0 until g * g) a[sceneChannel * g * g + i] = 1f }
            }
            val stride = if (model == DetectModel.OPEN_VOCAB) 38 else 6
            val out = FloatArray(MAX_DET * stride)
            if (model == DetectModel.OPEN_VOCAB) return out
            // Bounding boxes of bright components of the red plane.
            val n = 640; val seen = BooleanArray(n * n); var row = 0
            for (start in 0 until n * n) {
                if (seen[start] || input[start] < 0.9f) continue
                var x0 = n; var y0 = n; var x1 = 0; var y1 = 0
                val stack = ArrayDeque<Int>().apply { add(start) }; seen[start] = true
                while (stack.isNotEmpty()) {
                    val p = stack.removeLast(); val x = p % n; val y = p / n
                    x0 = minOf(x0, x); y0 = minOf(y0, y); x1 = maxOf(x1, x + 1); y1 = maxOf(y1, y + 1)
                    for (q in intArrayOf(p - 1, p + 1, p - n, p + n)) if (q in 0 until n * n && !seen[q] && input[q] >= 0.9f && (q % n - x).let { it in -1..1 }) { seen[q] = true; stack.add(q) }
                }
                val o = row++ * stride
                out[o] = x0.toFloat(); out[o + 1] = y0.toFloat(); out[o + 2] = x1.toFloat(); out[o + 3] = y1.toFloat(); out[o + 4] = 0.8f; out[o + 5] = 2f // "car"
            }
            return out
        }
    }

    private fun result(t: Long, blobs: List<Blob>) = MotionResult(t, w, h, 90, EgoMotion(EgoMethod.HOMOGRAPHY, 100, 90, 0.9, List(9) { if (it % 4 == 0) 1.0 else 0.0 }),
        blobs, emptyList(), ByteArray(w * h), 0.0, 0.0, FloatArray(0), emptyMap())

    private fun blob(id: Int, r: IntArray) = Blob(id, r[0].toDouble(), r[1].toDouble(), r[2].toDouble(), r[3].toDouble(),
        r[0] + r[2] / 2.0, r[1] + r[3] / 2.0, (r[2] * r[3]).toDouble(), 2.0, 0.0, null, 5)

    @Test fun movingCarLabelledParkedCarIgnoredMoverWithoutDetectionUnknown() {
        val labels = (0 until 80).map { if (it == 2) "car" else "class$it" }
        val fake = Fake(sceneChannel = 2) // ground everywhere
        val p = DetectionPipeline(fake, mapOf(DetectModel.COCO to labels, DetectModel.OPEN_VOCAB to listOf("drone", "helicopter", "fish", "trailer", "floating plant")))
        val parked = intArrayOf(220, 150, 60, 40)
        val shadow = intArrayOf(100, 190, 16, 16) // moving, but nothing a detector would name
        for (i in 0 until 40) {
            val t = 1_000_000_000L + i * 33_333_333L
            val car = intArrayOf(30 + 2 * i, 60, 50, 30)
            val f = frame(t, listOf(car, parked))
            p.onFrame(f)
            p.onMotion(result(t, listOf(blob(1, car), blob(2, shadow))))
        }
        val s = p.summary()
        println("pipeline: labels ${p.labels}; passes ${s.passes}; matched ${s.matchedBlobs}, unmatched ${s.unmatchedBlobs}, ignored ${s.ignoredDetections}; runs ${fake.runs}")
        assertEquals(AppClass.CAR, p.labels.getValue(1).cls)
        assertEquals(Region.GROUND, p.labels.getValue(1).region)
        assertEquals(AppClass.UNKNOWN, p.labels.getValue(2).cls)
        // The parked car was seen by every detection pass and never labelled anything.
        val passes = s.passes.filterKeys { it != "SCENE" }.values.sum()
        assertTrue(passes >= 10)
        assertEquals(passes, s.ignoredDetections)
        // The detection boxes came back to the frame's rectangles through the 90° turn and the letterbox: the parked car
        // exactly, the moving one at its place in the frame the pass looked at (30 + 2i, 60, 50×30).
        val pk = p.lastDetections.single { it.x0 > 200 }
        assertTrue("parked $pk", kotlin.math.abs(pk.x0 - 220) < 1.5 && kotlin.math.abs(pk.y0 - 150) < 1.5 && kotlin.math.abs(pk.x1 - 280) < 1.5 && kotlin.math.abs(pk.y1 - 190) < 1.5)
        val mv = p.lastDetections.single { it.x0 < 200 }
        val i = Math.round((mv.x0 - 30) / 2)
        assertTrue("moving $mv", i in 0..39 && kotlin.math.abs(mv.x0 - (30 + 2 * i)) < 1.5 && kotlin.math.abs(mv.x1 - (80 + 2 * i)) < 1.5 &&
            kotlin.math.abs(mv.y0 - 60) < 1.5 && kotlin.math.abs(mv.y1 - 90) < 1.5)

        // Same scene read as sky: the "car" is suspicious there and is reported as other.
        fake.sceneChannel = 0
        for (i in 40 until 60) {
            val t = 1_000_000_000L + i * 33_333_333L
            val car = intArrayOf(30 + 2 * i, 60, 50, 30)
            p.onFrame(frame(t, listOf(car, parked)))
            p.onMotion(result(t, listOf(blob(1, car))))
        }
        assertEquals(Region.SKY, p.labels.getValue(1).region)
        assertEquals(AppClass.OTHER, p.labels.getValue(1).cls)
    }

    /** D-062: a model that does not load or run gives no answer: that is not a look at an empty picture. */
    @Test fun noAnswerIsNotAnEmptyPicture() {
        val labels = mapOf(DetectModel.COCO to (0 until 80).map { if (it == 2) "car" else "class$it" }, DetectModel.OPEN_VOCAB to listOf("drone"))
        for (broken in listOf(false, true)) {
            val fake = Fake(sceneChannel = 2)
            val p = DetectionPipeline(object : ModelRunner by fake { override fun run(model: DetectModel, input: FloatArray, frame: Frame, view: DetectView) = if (broken && model == DetectModel.COCO) null else fake.run(model, input) }, labels)
            var looks = 0; val car = intArrayOf(30, 60, 50, 30)
            for (i in 0 until 12) { val t = 1_000_000_000L + i * 33_333_333L; p.onFrame(frame(t, listOf(car))); p.onMotion(result(t, listOf(blob(1, car)))); looks += p.takePasses().size }
            println("detector ${if (broken) "gives no answer" else "works"}: $looks looks for the follower, ${p.stats.unanswered} without an answer")
            assertEquals(broken, looks == 0); assertEquals(broken, p.stats.unanswered > 0)
        }
    }

    /**
     * D-064: the people of a pass are shown to the who-is-who network: upright although the phone's frame lies on its side, in colour, at
     * most as many as allowed; when the network fails, the detections come all the same. A grey picture is not shown to it.
     */
    @Test fun peopleAreShownToTheWhoIsWhoNetworkUpright() {
        // ten people lying on their side: the head (red) towards the frame's left, the feet (blue) towards its right
        val people = List(10) { intArrayOf(40 + 90 * (it % 3), 8 + 58 * (it / 3), 60, 24) }
        fun colour(t: Long): Frame {
            val d = ByteArray(w * h * 3 / 2) { if (it < w * h) 90 else 128.toByte() }
            for (r in people) for (y in r[1] until r[1] + r[3]) for (x in r[0] until r[0] + r[2]) {
                val head = x < r[0] + r[2] / 2; d[y * w + x] = if (head) 82 else 41
                val c = y / 2 * (w / 2) + x / 2; d[w * h + c] = if (head) 90 else 240.toByte(); d[w * h + w * h / 4 + c] = if (head) 240.toByte() else 110
            }
            return Frame(t, w, h, PixelFormat.I420, d, 90, null, t)
        }
        val labels = mapOf(DetectModel.COCO to (0 until 80).map { if (it == 0) "person" else "class$it" }, DetectModel.OPEN_VOCAB to listOf("drone"))
        class Runner(val broken: Boolean) : ModelRunner {
            var asked = 0; val inputs = ArrayList<FloatArray>()
            override fun backend(model: DetectModel) = "fake"; override fun lastMs(model: DetectModel) = 1.0; override fun close() {}
            override fun run(model: DetectModel, input: FloatArray): FloatArray? {
                if (model != DetectModel.WHO) return null
                asked++; if (broken) error("no such thing"); inputs += input; return FloatArray(512) { if (it == asked % 512) 3f else 0f }
            }
            override fun run(model: DetectModel, input: FloatArray, frame: Frame, view: DetectView): FloatArray? = when (model) {
                DetectModel.WHO -> run(model, input)
                DetectModel.COCO -> FloatArray(MAX_DET * 6).also { o -> for ((k, r) in people.withIndex()) { val m = view.boxToModel(DoubleArray(4) { if (it < 2) r[it].toDouble() else r[it - 2].toDouble() + r[it] }); for (j in 0 until 4) o[6 * k + j] = m[j].toFloat(); o[6 * k + 4] = 0.9f } }
                else -> null
            }
        }
        for ((name, broken, grey) in listOf(Triple("works", false, false), Triple("fails", true, false), Triple("grey picture", false, true))) {
            val r = Runner(broken); val p = DetectionPipeline(r, labels, whoMs = 1e9); var passes = 0; var boxes = 0; var looks = 0
            for (i in 0 until 6) {
                val t = 1_000_000_000L + i * 33_333_333L; p.onFrame(if (grey) frame(t, people) else colour(t)); p.onMotion(result(t, listOf(blob(1, people[0]))))
                for (q in p.takePasses()) { passes++; boxes += q.boxes.size; val n = q.boxes.count { it.who != null }; looks += n; assertTrue("at most six people a pass: $n", n <= 6); for (b in q.boxes) b.who?.let { assertEquals(1.0, com.motionscout.track.WhoLook.like(it, it), 1e-5) } }
            }
            println("who is who $name: $passes passes, $boxes people found, $looks looked at, the network asked ${r.asked} times; ${p.lastError}")
            assertTrue(passes > 0); assertEquals("every person found", 10 * passes, boxes)
            when (name) { "works" -> { assertEquals(6 * passes, looks); assertEquals(looks, r.asked) }; "fails" -> { assertEquals(0, looks); assertEquals("asked once, then left alone", 1, r.asked) }; else -> assertEquals(0, r.asked) }
            for (x in r.inputs) {
                assertEquals(3 * 128 * 256, x.size); fun at(px: Int, py: Int, c: Int) = x[3 * (py * 128 + px) + c]
                assertTrue("the head is at the top and red", at(64, 60, 0) > 0.7f && at(64, 60, 2) < 0.3f); assertTrue("the feet are at the bottom and blue", at(64, 200, 2) > 0.7f && at(64, 200, 0) < 0.3f)
            }
        }
    }
}
