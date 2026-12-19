package com.motionscout.motion

import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfFloat
import org.opencv.core.MatOfInt
import org.opencv.core.MatOfPoint
import org.opencv.core.Point
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.max

/**
 * Small-object path (D-035): camera-compensated change detection at the full analysis resolution (up to 640 px wide,
 * 4× the pixels of the flow path), where dense flow cannot resolve objects of a few pixels.
 *
 * For each baseline k (frames back), the frame t−k is warped into frame t with the chained camera homographies and
 * D_k = |I_t − W_k| is compared with an *edge-aware* tolerance  K·s_k + ε_k·G, where s_k is the robust noise of D_k,
 * G the local gradient (grey levels per px) and ε_k the registration error measured on this frame pair, per tile of an
 * 8×6 grid (≈ the 95th percentile of D/G on that tile's edge pixels; parallax from near structures stays local). Misregistration and parallax move edges by ≤ ε_k px, which changes intensity by ≤ ε_k·G;
 * a moving object changes it by its contrast, independent of the camera.
 *
 * A pixel is "changed" for a pair (k1, k2) only if it differs from BOTH frames t−k1 and t−k2 (three-frame
 * differencing): the ghost an object leaves where it was at t−k1 differs from only one of them. The short pair (1, 2)
 * finds fast small movers; the long pair (4, 8) accumulates slow motion (a walker far away moves < 1 px per frame)
 * and only fires when the camera registration over 8 frames is good (small ε), e.g. when the phone is held still.
 */
class ChangeDetector(private val cfg: MotionConfig) {
    private val ks = cfg.changePairs.flatMap { listOf(it.first, it.second) }.distinct().sorted()
    private val kmax = ks.max()
    private val frames = ArrayDeque<Mat>()     // blurred frames, oldest first
    private val hs = ArrayDeque<Mat?>()        // hs[j]: frame j−1 → frame j (change resolution)
    val mask = Mat()
    /** Per baseline: noise s_k (levels) and mean registration tolerance ε_k (px, over tiles) of the last frame. */
    val info = LinkedHashMap<Int, Pair<Double, Double>>()

    private val gx = Mat(); private val gy = Mat(); private val ax = Mat(); private val ay = Mat()
    private val g8 = Mat(); private val g32 = Mat()
    private val warped = Mat(); private val valid = Mat(); private val d8 = Mat(); private val d32 = Mat()
    private val epsMap = Mat(); private val ratio = Mat(); private val edges = Mat(); private val thr = Mat(); private val hist = Mat()
    private val labels = Mat(); private val stats = Mat(); private val centroids = Mat()
    private val dil3 = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(3.0, 3.0))
    private val epsGrid = Mat(cfg.changeTilesY, cfg.changeTilesX, CvType.CV_32F)
    private val edgeF = Mat(); private val ratio2 = Mat(); private val sumR2 = Mat(); private val sumE = Mat()
    private val gHalf = Mat(); private val gHalfSafe = Mat(); private val dHalf = Mat(); private val vHalf = Mat(); private val dHalf32 = Mat()

    fun reset() {
        frames.forEach { it.release() }; frames.clear(); hs.forEach { it?.release() }; hs.clear()
        if (!mask.empty()) mask.setTo(Scalar(0.0))
    }

    /**
     * @param full luma at the change resolution; @param hWork previous → current homography at the work resolution;
     * @param scale change-resolution px per work px. Returns blobs in work-resolution coordinates.
     */
    fun detect(full: Mat, hWork: Mat, scale: Double, timer: StageTimer): List<RawBlob> = timer.time("change") {
        val tP = System.nanoTime()
        val cur = Mat(); Imgproc.GaussianBlur(full, cur, Size(3.0, 3.0), 0.0)
        val hFull = scaled(hWork, scale)
        frames.addLast(cur); hs.addLast(hFull)
        while (frames.size > kmax + 1) { frames.removeFirst().release(); hs.removeFirst()?.release() }
        val w = cur.cols(); val h = cur.rows()
        mask.create(h, w, CvType.CV_8U); mask.setTo(Scalar(0.0))
        info.clear()
        val t = frames.size - 1
        if (cfg.changePairs.none { t >= it.second }) return@time emptyList()

        // Local gradient (L1, grey levels per px), dilated so a ≤1 px offset still sees the edge.
        Imgproc.Sobel(cur, gx, CvType.CV_16S, 1, 0, 3); Imgproc.Sobel(cur, gy, CvType.CV_16S, 0, 1, 3)
        Core.convertScaleAbs(gx, ax, 0.125); Core.convertScaleAbs(gy, ay, 0.125)
        Core.add(ax, ay, g8); Imgproc.dilate(g8, g8, dil3)
        g8.convertTo(g32, CvType.CV_32F)
        Imgproc.resize(g32, gHalf, Size((w / 2).toDouble(), (h / 2).toDouble()), 0.0, 0.0, Imgproc.INTER_NEAREST)
        Core.max(gHalf, Scalar(1.0), gHalfSafe)

        timer.ms.merge("change.prep", (System.nanoTime() - tP) / 1e6, Double::plus)
        val changed = HashMap<Int, Mat>()
        for (k in ks) if (t >= k) changed[k] = changedAgainst(k, t, cur, w, h, timer)
        for ((k1, k2) in cfg.changePairs) {
            val a = changed[k1] ?: continue; val b = changed[k2] ?: continue
            val both = Mat(); Core.bitwise_and(a, b, both); Core.bitwise_or(mask, both, mask); both.release()
        }
        changed.values.forEach { it.release() }
        val bp = cfg.changeBorderPx
        mask.rowRange(0, bp).setTo(Scalar(0.0)); mask.rowRange(h - bp, h).setTo(Scalar(0.0))
        mask.colRange(0, bp).setTo(Scalar(0.0)); mask.colRange(w - bp, w).setTo(Scalar(0.0))
        timer.time("change.cc") { components(scale, w, h) }
    }

    private fun changedAgainst(k: Int, t: Int, cur: Mat, w: Int, h: Int, timer: StageTimer): Mat {
        val m = Mat.eye(3, 3, CvType.CV_64F)
        for (j in t - k + 1..t) { val n = Mat(); Core.gemm(hs[j]!!, m, 1.0, Mat(), 0.0, n); m.release(); n.copyTo(m); n.release() }
        timer.time("change.warp") { Imgproc.warpPerspective(frames[t - k], warped, m, cur.size(), Imgproc.INTER_LINEAR, Core.BORDER_CONSTANT, Scalar(0.0)) }
        timer.time("change.valid") {
        // Valid = where the old frame lands, minus a border (warp interpolation, lens edge).
        val corners = MatOfFloat(0f, 0f, w - 1f, 0f, w - 1f, h - 1f, 0f, h - 1f).reshape(2, 4)
        val mapped = Mat(); Core.perspectiveTransform(corners, mapped, m)
        val pts = FloatArray(8); mapped.get(0, 0, pts)
        valid.create(h, w, CvType.CV_8U); valid.setTo(Scalar(0.0))
        // Inset the quadrilateral towards its centre by ~border px (cheaper than eroding the mask).
        val mx = (pts[0] + pts[2] + pts[4] + pts[6]) / 4.0; val my = (pts[1] + pts[3] + pts[5] + pts[7]) / 4.0
        val inset = (0 until 4).map { i ->
            val dx = pts[2 * i] - mx; val dy = pts[2 * i + 1] - my; val d = kotlin.math.hypot(dx, dy)
            val f = if (d > 0) max(0.0, (d - 1.5 * cfg.changeBorderPx) / d) else 0.0
            Point(mx + dx * f, my + dy * f)
        }
        Imgproc.fillConvexPoly(valid, MatOfPoint(*inset.toTypedArray()), Scalar(255.0))
        m.release(); mapped.release(); corners.release()
        }
        val tS = System.nanoTime()

        Core.absdiff(cur, warped, d8)
        // Statistics on a half-resolution sample (every other pixel and row): 4× cheaper, same distributions.
        val half = Size((w / 2).toDouble(), (h / 2).toDouble())
        Imgproc.resize(d8, dHalf, half, 0.0, 0.0, Imgproc.INTER_NEAREST)
        Imgproc.resize(valid, vHalf, half, 0.0, 0.0, Imgproc.INTER_NEAREST)
        // Robust noise of D: median/0.6745 (|difference of two noisy frames| is half-normal), floor 1 level.
        Imgproc.calcHist(listOf(dHalf), MatOfInt(0), vHalf, hist, MatOfInt(256), MatOfFloat(0f, 256f))
        val med = histQuantile(hist, 0.5) // bin index = level
        val s = max(1.0, med / 0.6745)
        // Registration tolerance: high quantile of D/G on clear edges (G > 8 s).
        dHalf.convertTo(dHalf32, CvType.CV_32F)
        Core.divide(dHalf32, gHalfSafe, ratio)
        Core.compare(gHalf, Scalar(8.0 * s), edges, Core.CMP_GT); Core.bitwise_and(edges, vHalf, edges)
        val hw = dHalf.cols(); val hh = dHalf.rows()
        // ε per tile (local: parallax concentrates on near structures): RMS of D/G over the tile's edge pixels, ×2 (≈ the
        // 95th percentile of a half-normal), from two area-averaging resizes; smoothed into a per-pixel map.
        val tx = cfg.changeTilesX; val ty = cfg.changeTilesY
        edges.convertTo(edgeF, CvType.CV_32F, 1.0 / 255)
        Core.multiply(ratio, ratio, ratio2); Core.multiply(ratio2, edgeF, ratio2)
        val tiles = Size(tx.toDouble(), ty.toDouble())
        Imgproc.resize(ratio2, sumR2, tiles, 0.0, 0.0, Imgproc.INTER_AREA)
        Imgproc.resize(edgeF, sumE, tiles, 0.0, 0.0, Imgproc.INTER_AREA)
        val r2 = FloatArray(tx * ty); sumR2.get(0, 0, r2)
        val ef = FloatArray(tx * ty); sumE.get(0, 0, ef)
        val pxPerTile = hw.toDouble() * hh / (tx * ty)
        val e = FloatArray(tx * ty) { i ->
            if (ef[i] * pxPerTile < cfg.changeTileMinEdges) cfg.changeEpsMax.toFloat()
            else (cfg.changeEpsPerRms * kotlin.math.sqrt(r2[i] / ef[i])).coerceIn(cfg.changeEpsMin, cfg.changeEpsMax).toFloat()
        }
        epsGrid.put(0, 0, e)
        // A tile with too few edges to measure gets ε max: it is flat (sky, wall), where G ≈ 0 and ε hardly matters.
        Imgproc.resize(epsGrid, epsMap, Size(w.toDouble(), h.toDouble()), 0.0, 0.0, Imgproc.INTER_LINEAR)
        val eps = e.average()
        info[k] = s to eps
        timer.ms.merge("change.stats", (System.nanoTime() - tS) / 1e6, Double::plus)
        val tT = System.nanoTime()
        // Changed: D > K·s + ε·G (full resolution).
        d8.convertTo(d32, CvType.CV_32F)
        Core.multiply(g32, epsMap, thr); Core.add(thr, Scalar(cfg.changeNoiseK * s), thr)
        val out = Mat(); Core.compare(d32, thr, out, Core.CMP_GT); Core.bitwise_and(out, valid, out)
        timer.ms.merge("change.thr", (System.nanoTime() - tT) / 1e6, Double::plus)
        return out
    }

    private fun histQuantile(hst: Mat, q: Double): Int {
        val v = FloatArray(hst.rows()); hst.get(0, 0, v)
        val total = v.sum(); var c = 0f
        for (i in v.indices) { c += v[i]; if (c >= q * total) return i }
        return v.size - 1
    }

    /** Quantile where values beyond the histogram range (counted in [total]) sit above the last bin. */
    private fun components(scale: Double, w: Int, h: Int): List<RawBlob> {
        val n = Imgproc.connectedComponentsWithStats(mask, labels, stats, centroids, 8, CvType.CV_32S)
        if (n <= 1) return emptyList()
        val st = IntArray(n * 5); stats.get(0, 0, st)
        val c = DoubleArray(n * 2); centroids.get(0, 0, c)
        val maxArea = cfg.changeMaxAreaFraction * w * h
        val out = ArrayList<RawBlob>()
        for (k in 1 until n) {
            val a = st[k * 5 + 4]
            if (a < cfg.changeMinAreaPx || a > maxArea) continue
            // 1-px-thin lines are edges that slid along themselves (misregistration), not objects.
            val bw = st[k * 5 + 2]; val bh = st[k * 5 + 3]
            if (minOf(bw, bh) <= 1 && maxOf(bw, bh) >= 4) continue
            out += RawBlob(
                st[k * 5] / scale, st[k * 5 + 1] / scale, st[k * 5 + 2] / scale, st[k * 5 + 3] / scale,
                c[k * 2] / scale, c[k * 2 + 1] / scale, a / (scale * scale), 0.0, 0.0, BlobSource.CHANGE,
            )
        }
        return out
    }

    companion object {
        /** H at the work resolution → H at a resolution [s]× larger: S·H·S⁻¹. */
        fun scaled(h: Mat, s: Double): Mat {
            val v = DoubleArray(9); h.get(0, 0, v)
            val out = Mat(3, 3, CvType.CV_64F)
            out.put(0, 0, v[0], v[1], v[2] * s, v[3], v[4], v[5] * s, v[6] / s, v[7] / s, v[8])
            return out
        }
    }
}
