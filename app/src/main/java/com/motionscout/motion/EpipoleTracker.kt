package com.motionscout.motion

import org.opencv.calib3d.Calib3d
import org.opencv.core.Mat
import org.opencv.core.MatOfByte
import org.opencv.core.MatOfFloat
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.core.Size
import org.opencv.core.TermCriteria
import org.opencv.video.Video
import kotlin.math.hypot

/**
 * The epipole over a long baseline (D-040). Between consecutive frames a walk's parallax is a few tenths of a work
 * pixel, too little to find the epipole; the change stage, though, compares frames up to 8 apart, where it adds up.
 * So the features of frame t−K (the ego-motion stage found them when that frame was "previous") are tracked straight
 * into frame t, seeded by the chain of per-frame homographies; a homography is fitted to them (any plane: the
 * parallax relative to any plane points at the same epipole) and [Epipole.estimate] runs on what it leaves.
 */
class EpipoleTracker(private val cfg: MotionConfig) {
    private class Entry(val img: Mat, val corners: DoubleArray, val h: DoubleArray, val g: DoubleArray?)
    /** Oldest first: frame t−K … t−1, each with its corners and the homography to the next frame. */
    private val ring = ArrayDeque<Entry>()
    private val criteria = TermCriteria(TermCriteria.COUNT + TermCriteria.EPS, 20, 0.03)

    /** How far the background moved over the baseline (largest corner displacement of the homography chain, work px). */
    var lastCameraMotionPx = 0.0; private set
    /** Whether the last estimate used the gyro's rotation (D-043) rather than a fitted homography. */
    var usedGyro = false; private set

    fun reset() { ring.forEach { it.img.release() }; ring.clear() }

    /**
     * [prev], [prevCorners]: the previous frame and its tracked corners (x, y interleaved); [h]: previous → [curr].
     * [g]: the gyro's rotation homography previous → [curr] (K·R·K⁻¹, row-major), or null. While [walking] (steps on the
     * accelerometer) and every frame of the baseline has one (D-043), their chain removes the camera's rotation, whatever
     * the scene's depth: what is left of every static feature is the walk itself, pointing at the epipole. Otherwise a
     * homography fitted to the features stands in for the rotation, and only features off its plane show the walk.
     * Returns this frame's long-baseline epipole, or null.
     */
    fun update(prev: Mat, prevCorners: DoubleArray, h: DoubleArray, curr: Mat, exclude: List<DoubleArray> = emptyList(), hint: DoubleArray? = null,
               timer: StageTimer = StageTimer(), g: DoubleArray? = null, walking: Boolean = false): Epipole? {
        ring.addLast(Entry(prev.clone(), prevCorners, h, g))
        while (ring.size > cfg.epipoleBaselineFrames) ring.removeFirst().img.release()
        if (ring.size < cfg.epipoleMinBaselineFrames) return null
        val old = ring.first()
        // Spread matters, not density: every k-th of the (grid-balanced) corners, at most epipoleMaxFeatures.
        val all = old.corners.size / 2
        if (all < cfg.epipoleMinInliers) return null
        val step = (all + cfg.epipoleMaxFeatures - 1) / cfg.epipoleMaxFeatures
        val pick = IntArray((all + step - 1) / step) { it * step }
        val n = pick.size
        var chain = doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0)
        for (e in ring) chain = WalkMath.mul(e.h, chain) // t−K → t
        // A fixed camera watching traffic on a straight road: the cars all move along lines through the road's vanishing
        // point and look like parallax. But the background itself didn't move: no epipole without camera motion.
        val w = curr.cols().toDouble(); val hh = curr.rows().toDouble()
        lastCameraMotionPx = listOf(0.0 to 0.0, w to 0.0, 0.0 to hh, w to hh).maxOf { (x, y) -> val (u, v) = BlobAssociator.apply(chain, x, y); hypot(u - x, v - y) }
        if (lastCameraMotionPx < cfg.epipoleMinCameraMotionPx) return null
        val p0 = MatOfPoint2f(*Array(n) { Point(old.corners[2 * pick[it]], old.corners[2 * pick[it] + 1]) })
        val p1 = MatOfPoint2f(*Array(n) { val (x, y) = BlobAssociator.apply(chain, old.corners[2 * pick[it]], old.corners[2 * pick[it] + 1]); Point(x, y) })
        val t0 = System.nanoTime()
        // Seeded by the homography chain, only the parallax is left to find: a smaller window than the ego-motion LK.
        val win = Size(cfg.epipoleLkWindow.toDouble(), cfg.epipoleLkWindow.toDouble())
        val st = MatOfByte(); val err = MatOfFloat()
        Video.calcOpticalFlowPyrLK(old.img, curr, p0, p1, st, err, win, cfg.lkLevels, criteria, Video.OPTFLOW_USE_INITIAL_FLOW, 1e-4)
        val back = MatOfPoint2f(); p0.copyTo(back); val st2 = MatOfByte(); val err2 = MatOfFloat()
        Video.calcOpticalFlowPyrLK(curr, old.img, p1, back, st2, err2, win, cfg.lkLevels, criteria, Video.OPTFLOW_USE_INITIAL_FLOW, 1e-4)
        val a = p0.toArray(); val b = p1.toArray(); val c = back.toArray(); val s1 = st.toArray(); val s2 = st2.toArray()
        val src = ArrayList<Point>(); val dst = ArrayList<Point>()
        // Features on things already reported as moving (boxes x0, y0, x1, y1 in this frame) would pull the epipole.
        fun excluded(p: Point) = exclude.any { r -> p.x >= r[0] - 3 && p.x <= r[2] + 3 && p.y >= r[1] - 3 && p.y <= r[3] + 3 }
        for (i in a.indices) if (s1[i].toInt() == 1 && s2[i].toInt() == 1 && hypot(a[i].x - c[i].x, a[i].y - c[i].y) <= cfg.forwardBackwardMaxPx && !excluded(b[i])) { src += a[i]; dst += b[i] }
        listOf(p0, p1, st, err, back, st2, err2).forEach { it.release() }
        val t1 = System.nanoTime(); timer.ms["epipole.lk"] = (t1 - t0) / 1e6
        if (src.size < cfg.epipoleMinInliers) return null
        val xs = DoubleArray(2 * src.size) { if (it % 2 == 0) src[it / 2].x else src[it / 2].y }
        val xd = DoubleArray(2 * dst.size) { if (it % 2 == 0) dst[it / 2].x else dst[it / 2].y }
        // Only while walking: standing, the gyro's small errors (time offset, focal length, rolling shutter) look like
        // travel. On Mark's table clip they gave a "heading" in 39 of 300 frames, where the fitted plane gave none.
        if (cfg.epipoleGyro && walking && ring.all { it.g != null }) {
            usedGyro = true
            var rot = doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0)
            for (e in ring) rot = WalkMath.mul(e.g!!, rot) // t−K → t, rotation only
            return Epipole.estimate(rot, xs, xd, curr.cols(), curr.rows(), cfg, hint = hint, walking = walking).also { timer.ms["epipole.fit"] = (System.nanoTime() - t1) / 1e6 }
        }
        usedGyro = false
        val s = MatOfPoint2f(*src.toTypedArray()); val d = MatOfPoint2f(*dst.toTypedArray())
        val inl = Mat()
        val hm = Calib3d.findHomography(s, d, Calib3d.RANSAC, cfg.ransacThresholdPx, inl, 2000, 0.995)
        s.release(); d.release(); inl.release()
        if (hm.empty()) return null
        val hk = DoubleArray(9); hm.get(0, 0, hk); hm.release()
        val t2 = System.nanoTime(); timer.ms["epipole.h"] = (t2 - t1) / 1e6
        return Epipole.estimate(hk, xs, xd, curr.cols(), curr.rows(), cfg, hint = hint, walking = walking).also { timer.ms["epipole.fit"] = (System.nanoTime() - t2) / 1e6 }
    }
}

internal object WalkMath {
    fun mul(a: DoubleArray, b: DoubleArray) = DoubleArray(9) { i -> val r = i / 3; val c = i % 3; a[3 * r] * b[c] + a[3 * r + 1] * b[3 + c] + a[3 * r + 2] * b[6 + c] }
}
