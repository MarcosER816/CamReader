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
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorService
import kotlin.math.max

/** A change-detection stage (CPU [ChangeDetector] or GPU [com.motionscout.motion.gpu.GpuChangeDetector], D-037). */
interface ChangeStage {
    val hasPairs: Boolean
    /** Changed pixels of the last frame (255), at the change resolution. */
    val mask: Mat
    /** Per baseline: noise s_k (levels) and mean registration tolerance ε_k (px, over tiles) of the last frame. */
    val info: Map<Int, Pair<Double, Double>>
    /** "cpu", or "gpu: <renderer>". */
    val backend: String
    fun reset()
    /**
     * @param full luma at the change resolution; @param hWork previous → current homography at the work resolution;
     * @param scale change-resolution px per work px; @param compute false = only store the frame. Returns blobs in
     * work-resolution coordinates.
     */
    fun detect(full: Mat, hWork: Mat, scale: Double, timer: StageTimer, compute: Boolean = true): List<RawBlob>
    /** ORs the last frame's changed pixels into [overlay] (a smaller CV_8U image): any changed pixel marks its cell. */
    fun markOverlay(overlay: Mat)
    fun close() {}
}

/**
 * Small-object path (D-035, D-036): camera-compensated change detection at the full analysis resolution (live 1280×960,
 * 16× the pixels of the flow path), where dense flow cannot resolve objects of a few pixels.
 *
 * For each baseline k (frames back), the frame t−k is warped into frame t with the chained camera homographies and
 * D_k = |I_t − W_k| is compared with an *edge-aware* tolerance  K·s_k + ε_k·G, where s_k is the robust noise of D_k,
 * G the local gradient (grey levels per px) and ε_k the registration error measured on this frame pair, per tile of an
 * 8×6 grid (≈ the 95th percentile of D/G on that tile's edge pixels; parallax from near structures stays local).
 * Misregistration and parallax move edges by ≤ ε_k px, which changes intensity by ≤ ε_k·G; a moving object changes it by
 * its contrast, independent of the camera.
 *
 * A pixel is "changed" for a pair (k1, k2) only if it differs from BOTH frames t−k1 and t−k2 (three-frame
 * differencing): the ghost an object leaves where it was at t−k1 differs from only one of them. The short pair (1, 2)
 * finds fast small movers; the long pair (4, 8) accumulates slow motion (a walker far away moves < 1 px per frame)
 * and only fires when the camera registration over 8 frames is good (small ε), e.g. when the phone is held still.
 *
 * The baselines are independent: with [pool] they run in parallel (one core each), so the stage costs about one
 * baseline's time instead of four (D-036). Results are identical either way.
 */
class ChangeDetector(private val cfg: MotionConfig, private val pool: ExecutorService? = null) : ChangeStage {
    private val ks = cfg.changePairs.flatMap { listOf(it.first, it.second) }.distinct().sorted()
    private val kmax = ks.maxOrNull() ?: 0
    override val hasPairs = cfg.changePairs.isNotEmpty()
    override val backend = "cpu"
    private val frames = ArrayDeque<Mat>()     // blurred frames, oldest first
    private val hs = ArrayDeque<Mat?>()        // hs[j]: frame j−1 → frame j (change resolution)
    override val mask = Mat()
    override val info = LinkedHashMap<Int, Pair<Double, Double>>()
    /** Per baseline: ε per tile (px) of the last frame, row-major (for the GPU comparison tests). */
    internal val tileEps = LinkedHashMap<Int, FloatArray>()

    private val gx = Mat(); private val gy = Mat(); private val ax = Mat(); private val ay = Mat()
    private val g8 = Mat()
    private val gS8 = Mat(); private val gS = Mat(); private val gSSafe = Mat()
    private val labels = Mat(); private val stats = Mat(); private val centroids = Mat(); private val small = Mat()
    private val dil3 = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(3.0, 3.0))

    /** Working buffers of one baseline (one per baseline, so baselines can run on different threads). */
    private inner class Scratch {
        val warped = Mat(); val valid = Mat(); val d8 = Mat(); val epsMap = Mat(); val epsMapF = Mat(); val thr = Mat(); val hist = Mat()
        val ratio = Mat(); val edges = Mat(); val dS = Mat(); val vS = Mat(); val dS32 = Mat()
        val edgeF = Mat(); val ratio2 = Mat(); val sumR2 = Mat(); val sumE = Mat()
        val epsGrid = Mat(cfg.changeTilesY, cfg.changeTilesX, CvType.CV_32F)
        val out = Mat()
        var s = 0.0; var eps = 0.0; var e = FloatArray(0)
        /** ms: warp, valid, stats, thr. */
        val ms = DoubleArray(4)
    }
    private val scratch = ks.associateWith { Scratch() }

    override fun reset() {
        frames.forEach { it.release() }; frames.clear(); hs.forEach { it?.release() }; hs.clear()
        if (!mask.empty()) mask.setTo(Scalar(0.0))
    }

    override fun detect(full: Mat, hWork: Mat, scale: Double, timer: StageTimer, compute: Boolean): List<RawBlob> = timer.time("change") {
        val tP = System.nanoTime()
        val cur = Mat(); Imgproc.GaussianBlur(full, cur, Size(3.0, 3.0), 0.0)
        val hFull = scaled(hWork, scale)
        frames.addLast(cur); hs.addLast(hFull)
        while (frames.size > kmax + 1) { frames.removeFirst().release(); hs.removeFirst()?.release() }
        val w = cur.cols(); val h = cur.rows()
        mask.create(h, w, CvType.CV_8U); mask.setTo(Scalar(0.0))
        info.clear()
        val t = frames.size - 1
        if (!compute || cfg.changePairs.none { t >= it.second }) return@time emptyList()

        // Local gradient (L1, grey levels per px), dilated so a ≤1 px offset still sees the edge.
        Imgproc.Sobel(cur, gx, CvType.CV_16S, 1, 0, 3); Imgproc.Sobel(cur, gy, CvType.CV_16S, 0, 1, 3)
        Core.convertScaleAbs(gx, ax, 0.125); Core.convertScaleAbs(gy, ay, 0.125)
        Core.add(ax, ay, g8); Imgproc.dilate(g8, g8, dil3)
        Imgproc.resize(g8, gS8, statsSize(w, h), 0.0, 0.0, Imgproc.INTER_NEAREST)
        gS8.convertTo(gS, CvType.CV_32F)
        Core.max(gS, Scalar(1.0), gSSafe)
        timer.ms.merge("change.prep", (System.nanoTime() - tP) / 1e6, Double::plus)

        val todo = ks.filter { t >= it }
        val tB = System.nanoTime()
        if (pool != null && todo.size > 1) {
            pool.invokeAll(todo.map { k -> Callable { changedAgainst(k, t, cur, w, h) } }).forEach { it.get() }
        } else todo.forEach { changedAgainst(it, t, cur, w, h) }
        timer.ms["change.baselines"] = (System.nanoTime() - tB) / 1e6 // wall time
        for (k in todo) {
            val sc = scratch.getValue(k); info[k] = sc.s to sc.eps; tileEps[k] = sc.e.copyOf()
            listOf("warp", "valid", "stats", "thr").forEachIndexed { i, n -> timer.ms.merge("change.$n", sc.ms[i], Double::plus) }
        }
        val both = Mat()
        for ((k1, k2) in cfg.changePairs) {
            if (k1 !in todo || k2 !in todo) continue
            Core.bitwise_and(scratch.getValue(k1).out, scratch.getValue(k2).out, both); Core.bitwise_or(mask, both, mask)
        }
        both.release()
        val bp = cfg.changeBorderPx
        mask.rowRange(0, bp).setTo(Scalar(0.0)); mask.rowRange(h - bp, h).setTo(Scalar(0.0))
        mask.colRange(0, bp).setTo(Scalar(0.0)); mask.colRange(w - bp, w).setTo(Scalar(0.0))
        timer.time("change.cc") { components(mask, cfg, scale, labels, stats, centroids) }
    }

    /** Statistics are taken on a sample ≤ 320 px wide: cheap, and the distributions are the same. */
    private fun statsSize(w: Int, h: Int): Size { val f = max(1, w / 320); return Size((w / f).toDouble(), (h / f).toDouble()) }

    private fun changedAgainst(k: Int, t: Int, cur: Mat, w: Int, h: Int) {
        val sc = scratch.getValue(k)
        var t0 = System.nanoTime()
        fun lap(i: Int) { val n = System.nanoTime(); sc.ms[i] = (n - t0) / 1e6; t0 = n }
        val m = Mat.eye(3, 3, CvType.CV_64F)
        for (j in t - k + 1..t) { val n = Mat(); Core.gemm(hs[j]!!, m, 1.0, Mat(), 0.0, n); m.release(); n.copyTo(m); n.release() }
        Imgproc.warpPerspective(frames[t - k], sc.warped, m, cur.size(), Imgproc.INTER_LINEAR, Core.BORDER_CONSTANT, Scalar(0.0))
        lap(0)
        // Valid = where the old frame lands, inset towards its centre by ~border px (cheaper than eroding the mask).
        val corners = MatOfFloat(0f, 0f, w - 1f, 0f, w - 1f, h - 1f, 0f, h - 1f).reshape(2, 4)
        val mapped = Mat(); Core.perspectiveTransform(corners, mapped, m)
        val pts = FloatArray(8); mapped.get(0, 0, pts)
        sc.valid.create(h, w, CvType.CV_8U); sc.valid.setTo(Scalar(0.0))
        val mx = (pts[0] + pts[2] + pts[4] + pts[6]) / 4.0; val my = (pts[1] + pts[3] + pts[5] + pts[7]) / 4.0
        val inset = (0 until 4).map { i ->
            val dx = pts[2 * i] - mx; val dy = pts[2 * i + 1] - my; val d = kotlin.math.hypot(dx, dy)
            val f = if (d > 0) max(0.0, (d - 1.5 * cfg.changeBorderPx) / d) else 0.0
            Point(mx + dx * f, my + dy * f)
        }
        Imgproc.fillConvexPoly(sc.valid, MatOfPoint(*inset.toTypedArray()), Scalar(255.0))
        m.release(); mapped.release(); corners.release()
        lap(1)

        Core.absdiff(cur, sc.warped, sc.d8)
        val ss = statsSize(w, h)
        Imgproc.resize(sc.d8, sc.dS, ss, 0.0, 0.0, Imgproc.INTER_NEAREST)
        Imgproc.resize(sc.valid, sc.vS, ss, 0.0, 0.0, Imgproc.INTER_NEAREST)
        // Robust noise of D: median/0.6745 (|difference of two noisy frames| is half-normal), floor 1 level.
        Imgproc.calcHist(listOf(sc.dS), MatOfInt(0), sc.vS, sc.hist, MatOfInt(256), MatOfFloat(0f, 256f))
        val s = max(1.0, histQuantile(sc.hist, 0.5) / 0.6745)
        // Registration tolerance per tile: 2 × RMS of D/G over the tile's clear edges (G > 8 s), via two area resizes.
        sc.dS.convertTo(sc.dS32, CvType.CV_32F)
        Core.divide(sc.dS32, gSSafe, sc.ratio)
        Core.compare(gS, Scalar(8.0 * s), sc.edges, Core.CMP_GT); Core.bitwise_and(sc.edges, sc.vS, sc.edges)
        val tx = cfg.changeTilesX; val ty = cfg.changeTilesY
        sc.edges.convertTo(sc.edgeF, CvType.CV_32F, 1.0 / 255)
        Core.multiply(sc.ratio, sc.ratio, sc.ratio2); Core.multiply(sc.ratio2, sc.edgeF, sc.ratio2)
        val tiles = Size(tx.toDouble(), ty.toDouble())
        Imgproc.resize(sc.ratio2, sc.sumR2, tiles, 0.0, 0.0, Imgproc.INTER_AREA)
        Imgproc.resize(sc.edgeF, sc.sumE, tiles, 0.0, 0.0, Imgproc.INTER_AREA)
        val r2 = FloatArray(tx * ty); sc.sumR2.get(0, 0, r2)
        val ef = FloatArray(tx * ty); sc.sumE.get(0, 0, ef)
        val pxPerTile = ss.width * ss.height / (tx * ty)
        val epsMax = cfg.changeEpsMaxFor(w)
        val e = FloatArray(tx * ty) { i ->
            // A tile with too few edges to measure gets ε max: it is flat (sky, wall), where G ≈ 0 and ε hardly matters.
            // The edge count is a float mean × area: round it (30 edges came out as 29.999998, D-037).
            if (Math.round(ef[i] * pxPerTile) < cfg.changeTileMinEdges) epsMax.toFloat()
            else (cfg.changeEpsPerRms * kotlin.math.sqrt(r2[i] / ef[i])).coerceIn(cfg.changeEpsMin, epsMax).toFloat()
        }
        // ε map in 1/16 px steps as 8-bit, so the full-resolution threshold below is all 8-bit arithmetic (4× cheaper than float).
        sc.epsGrid.put(0, 0, FloatArray(e.size) { (e[it] * EPS_STEPS).toFloat() })
        Imgproc.resize(sc.epsGrid, sc.epsMapF, Size(w.toDouble(), h.toDouble()), 0.0, 0.0, Imgproc.INTER_LINEAR)
        sc.epsMapF.convertTo(sc.epsMap, CvType.CV_8U)
        sc.s = s; sc.eps = e.average(); sc.e = e
        lap(2)
        // Changed: D > K·s + ε·G (full resolution, 8-bit saturating: thresholds above 255 can't be exceeded anyway).
        Core.multiply(g8, sc.epsMap, sc.thr, 1.0 / EPS_STEPS); Core.add(sc.thr, Scalar(cfg.changeNoiseK * s - 0.5), sc.thr) // −0.5: integer D > x ⇔ D > round(x − 0.5)
        Core.compare(sc.d8, sc.thr, sc.out, Core.CMP_GT); Core.bitwise_and(sc.out, sc.valid, sc.out)
        lap(3)
    }

    private fun histQuantile(hst: Mat, q: Double): Int {
        val v = FloatArray(hst.rows()); hst.get(0, 0, v)
        val total = v.sum(); var c = 0f
        for (i in v.indices) { c += v[i]; if (c >= q * total) return i }
        return v.size - 1
    }

    override fun markOverlay(overlay: Mat) = markFromMask(mask, overlay, small)

    /** Statistics of one 8-connected region, as cv::connectedComponentsWithStats gives them. */
    class Region(val left: Int, val top: Int, val width: Int, val height: Int, val area: Int, val cx: Double, val cy: Double)

    companion object {
        const val EPS_STEPS = 16.0

        /** Regions in a fixed order (top, left, area, cy, cx), so the CPU and GPU paths hand the tracker the same list. */
        private val regionOrder = compareBy<Region>({ it.top }, { it.left }, { it.area }, { it.cy }, { it.cx })

        /** Connected regions of [mask] → blobs in work-resolution coordinates (size limits, thin-line filter). */
        fun components(mask: Mat, cfg: MotionConfig, scale: Double, labels: Mat, stats: Mat, centroids: Mat): List<RawBlob> {
            val n = Imgproc.connectedComponentsWithStats(mask, labels, stats, centroids, 8, CvType.CV_32S)
            if (n <= 1) return emptyList()
            val st = IntArray(n * 5); stats.get(0, 0, st)
            val c = DoubleArray(n * 2); centroids.get(0, 0, c)
            val regions = (1 until n).map { k -> Region(st[k * 5], st[k * 5 + 1], st[k * 5 + 2], st[k * 5 + 3], st[k * 5 + 4], c[k * 2], c[k * 2 + 1]) }
            return blobs(regions, cfg, scale, mask.cols(), mask.rows())
        }

        /** Regions → blobs: size limits, the thin-line filter, work-resolution coordinates. */
        fun blobs(regions: List<Region>, cfg: MotionConfig, scale: Double, w: Int, h: Int): List<RawBlob> {
            // Size limits are set for 640 px wide; scale them with the resolution (area by the square).
            val r = w / 640.0
            val minArea = max(cfg.changeMinAreaPx.toDouble(), cfg.changeMinAreaPx * r * r * cfg.changeMinAreaScale)
            val maxArea = cfg.changeMaxAreaFraction * w * h
            val out = ArrayList<RawBlob>()
            for (g in regions.sortedWith(regionOrder)) {
                if (g.area < minArea || g.area > maxArea) continue
                // 1-px-thin lines are edges that slid along themselves (misregistration), not objects.
                if (minOf(g.width, g.height) <= 1 && maxOf(g.width, g.height) >= 4) continue
                out += RawBlob(
                    g.left / scale, g.top / scale, g.width / scale, g.height / scale,
                    g.cx / scale, g.cy / scale, g.area / (scale * scale), 0.0, 0.0, BlobSource.CHANGE,
                )
            }
            return out
        }

        /**
         * 8-connected regions of a sparse pixel set ([idx]: y·w + x, first [n] entries, any order; sorted in place):
         * the same regions and statistics as connectedComponentsWithStats on the full mask, at a cost that grows with
         * the number of changed pixels instead of the frame size. D-042: the pixels are put in raster order through a
         * bitset (no sort), and the neighbours above are found with a pointer that walks the previous row, so the whole
         * pass is linear; the phone's p95 here was 11.9 ms with a sort and a binary search per neighbour.
         * [bits]: optional scratch of at least (max index / 64 + 1) words, cleared on return.
         */
        fun sparseRegions(idx: IntArray, n0: Int, w: Int, bits: LongArray? = null): List<Region> {
            if (n0 == 0) return emptyList()
            var maxIdx = 0
            for (i in 0 until n0) if (idx[i] > maxIdx) maxIdx = idx[i]
            val words = maxIdx / 64 + 1
            val b = if (bits != null && bits.size >= words) bits else LongArray(words)
            for (i in 0 until n0) { val p = idx[i]; b[p ushr 6] = b[p ushr 6] or (1L shl (p and 63)) }
            var n = 0 // duplicates collapse, as on a mask
            for (wi in 0 until words) {
                var word = b[wi]
                while (word != 0L) { idx[n++] = (wi shl 6) + java.lang.Long.numberOfTrailingZeros(word); word = word and (word - 1) }
                b[wi] = 0L
            }
            val parent = IntArray(n) { it }
            fun find(a: Int): Int { var r = a; while (parent[r] != r) { parent[r] = parent[parent[r]]; r = parent[r] }; return r }
            fun union(i: Int, j: Int) { val a = find(i); val c = find(j); if (a != c) parent[maxOf(a, c)] = minOf(a, c) }
            var up = 0 // first pixel that can still be an upper neighbour
            for (i in 0 until n) {
                val p = idx[i]; val x = p % w
                // Left.
                if (x > 0 && i > 0 && idx[i - 1] == p - 1) union(i, i - 1)
                // Above-left, above, above-right: consecutive in raster order, just behind this row.
                val lo = if (x > 0) p - w - 1 else p - w
                val hi = if (x < w - 1) p - w + 1 else p - w
                while (up < i && idx[up] < lo) up++
                var j = up
                while (j < i && idx[j] <= hi) { union(i, j); j++ }
            }
            // Statistics per root (roots are the smallest index of their region).
            val minX = IntArray(n); val minY = IntArray(n); val maxX = IntArray(n); val maxY = IntArray(n)
            val area = IntArray(n); val sx = LongArray(n); val sy = LongArray(n)
            for (i in 0 until n) {
                val r = find(i); val x = idx[i] % w; val y = idx[i] / w
                if (area[r] == 0) { minX[r] = x; maxX[r] = x; minY[r] = y; maxY[r] = y }
                else { if (x < minX[r]) minX[r] = x; if (x > maxX[r]) maxX[r] = x; if (y < minY[r]) minY[r] = y; if (y > maxY[r]) maxY[r] = y }
                area[r]++; sx[r] += x; sy[r] += y
            }
            val out = ArrayList<Region>()
            for (r in 0 until n) if (area[r] > 0) {
                out += Region(minX[r], minY[r], maxX[r] - minX[r] + 1, maxY[r] - minY[r] + 1, area[r], sx[r].toDouble() / area[r], sy[r].toDouble() / area[r])
            }
            return out
        }

        /** Overlay cells of a full-resolution mask (INTER_AREA: a cell is marked if any of its pixels is). */
        fun markFromMask(mask: Mat, overlay: Mat, tmp: Mat) {
            if (mask.empty()) return
            Imgproc.resize(mask, tmp, overlay.size(), 0.0, 0.0, Imgproc.INTER_AREA)
            Imgproc.threshold(tmp, tmp, 0.0, 255.0, Imgproc.THRESH_BINARY)
            Core.bitwise_or(overlay, tmp, overlay)
        }

        /** H at the work resolution → H at a resolution [s]× larger: S·H·S⁻¹. */
        fun scaled(h: Mat, s: Double): Mat {
            val v = DoubleArray(9); h.get(0, 0, v)
            val out = Mat(3, 3, CvType.CV_64F)
            out.put(0, 0, v[0], v[1], v[2] * s, v[3], v[4], v[5] * s, v[6] / s, v[7] / s, v[8])
            return out
        }
    }
}
