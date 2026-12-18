package com.motionscout.motion

import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc

/** A connected component before cross-frame association. */
class RawBlob(val x: Int, val y: Int, val w: Int, val h: Int, val cx: Double, val cy: Double, val area: Int, val dx: Double, val dy: Double)

/**
 * Residual magnitude → motion mask → blobs.
 *  1. Per-frame noise floor: median + noiseK·1.4826·MAD of the residual magnitude over valid pixels (the background is
 *     the majority), never below minThresholdPx.
 *  2. Temporal consistency: a pixel counts only if it was also above threshold in one of the previous
 *     [MotionConfig.temporalFrames] frames (warped into this frame by the camera homography and dilated, since objects move).
 *  3. Morphology (open, then close), connected components, area filter.
 */
class MotionSegmenter(private val cfg: MotionConfig) {
    private val history = ArrayDeque<Mat>()   // previous raw masks, already warped into the latest frame
    private val raw = Mat(); private val support = Mat(); val mask = Mat()
    private val labels = Mat(); private val stats = Mat(); private val centroids = Mat()
    private val openK = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(cfg.openPx.toDouble(), cfg.openPx.toDouble()))
    private val closeK = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(cfg.closePx.toDouble(), cfg.closePx.toDouble()))
    private val dilK = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(cfg.temporalDilatePx.toDouble(), cfg.temporalDilatePx.toDouble()))
    var noiseFloorPx = 0.0; private set
    var thresholdPx = 0.0; private set

    fun reset() { history.forEach { it.release() }; history.clear() }

    private val warpedPrev = Mat(); private val diff = Mat(); private val diffMask = Mat()
    private val diffDilK = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(cfg.diffDilatePx.toDouble(), cfg.diffDilatePx.toDouble()))
    var diffThreshold = 0.0; private set

    /** Pixels whose intensity changed beyond the noise after compensating the camera motion (prev warped by [h]). */
    private fun photometric(prev: Mat, curr: Mat, h: Mat, valid: Mat) {
        Imgproc.warpPerspective(prev, warpedPrev, h, curr.size(), Imgproc.INTER_LINEAR)
        Core.absdiff(curr, warpedPrev, diff)
        val w = diff.cols(); val hh = diff.rows()
        val d = ByteArray(w * hh); diff.get(0, 0, d)
        val v = ByteArray(w * hh); valid.get(0, 0, v)
        val hist = IntArray(256); var n = 0
        var i = 0
        while (i < d.size) { if (v[i].toInt() != 0) { hist[d[i].toInt() and 0xFF]++; n++ }; i += 2 }
        fun quantile(h: IntArray, total: Int, q: Double): Int { var c = 0; for (k in h.indices) { c += h[k]; if (c >= q * total) return k }; return 255 }
        val med = quantile(hist, n, 0.5)
        val dev = IntArray(256); for (k in hist.indices) dev[kotlin.math.abs(k - med)] += hist[k]
        val mad = quantile(dev, n, 0.5)
        diffThreshold = maxOf(cfg.minDiffLevels, med + cfg.diffNoiseK * 1.4826 * mad)
        Imgproc.threshold(diff, diffMask, diffThreshold, 255.0, Imgproc.THRESH_BINARY)
        Imgproc.dilate(diffMask, diffMask, diffDilK, org.opencv.core.Point(-1.0, -1.0), 1, Core.BORDER_REPLICATE)
    }

    private val gx = Mat(); private val gy = Mat(); private val jxx = Mat(); private val jyy = Mat(); private val jxy = Mat()
    private val tmp = Mat(); val effMag = Mat()

    /**
     * Aperture-aware residual magnitude. Along a straight edge (floor grout, door frame) dense flow can only measure the
     * component normal to the edge; the along-edge part is guessed and, after subtracting the camera motion, shows up as
     * a false "moving" streak. With the local structure tensor (eigenvalues λ1 ≥ λ2, edge normal n, tangent t):
     * m² = (r·n)² + (λ2+e)/(λ1+e)·(r·t)². Corners and flat areas keep the full magnitude; pure edges keep the normal part.
     */
    private fun apertureMagnitude(r: ResidualFlow, curr: Mat) {
        Imgproc.Sobel(curr, gx, CvType.CV_32F, 1, 0, 3)
        Imgproc.Sobel(curr, gy, CvType.CV_32F, 0, 1, 3)
        val win = Size(cfg.tensorWindowPx.toDouble(), cfg.tensorWindowPx.toDouble())
        Core.multiply(gx, gx, tmp); Imgproc.boxFilter(tmp, jxx, -1, win)
        Core.multiply(gy, gy, tmp); Imgproc.boxFilter(tmp, jyy, -1, win)
        Core.multiply(gx, gy, tmp); Imgproc.boxFilter(tmp, jxy, -1, win)
        val n = curr.cols() * curr.rows()
        val a = FloatArray(n); jxx.get(0, 0, a)
        val c = FloatArray(n); jyy.get(0, 0, c)
        val b = FloatArray(n); jxy.get(0, 0, b)
        val rx = FloatArray(n); r.rx.get(0, 0, rx)
        val ry = FloatArray(n); r.ry.get(0, 0, ry)
        val out = FloatArray(n)
        val e = cfg.tensorFlatLevel
        for (i in 0 until n) {
            val tr = a[i] + c[i]; val det = kotlin.math.sqrt((a[i] - c[i]) * (a[i] - c[i]) + 4f * b[i] * b[i])
            val l1 = 0.5f * (tr + det); val l2 = 0.5f * (tr - det)
            val r2 = rx[i] * rx[i] + ry[i] * ry[i]
            // Squared component along the λ1 eigenvector: rᵀ(J − λ2·I)r / (λ1 − λ2), no trigonometry.
            val rn2 = if (det > 1e-3f) ((a[i] - l2) * rx[i] * rx[i] + 2f * b[i] * rx[i] * ry[i] + (c[i] - l2) * ry[i] * ry[i]) / det else r2
            val rt2 = maxOf(0f, r2 - rn2)
            out[i] = kotlin.math.sqrt(rn2 + (l2 + e) / (l1 + e) * rt2)
        }
        effMag.create(curr.size(), CvType.CV_32F); effMag.put(0, 0, out)
    }

    /** Morphology with replicated borders (OpenCV's default constant border value can fill image edges). */
    private fun morph(m: Mat, op: Int, k: Mat) =
        Imgproc.morphologyEx(m, m, op, k, org.opencv.core.Point(-1.0, -1.0), 1, Core.BORDER_REPLICATE)

    fun segment(r: ResidualFlow, h: Mat, timer: StageTimer, prev: Mat? = null, curr: Mat? = null): List<RawBlob> {
        val w = r.mag.cols(); val hh = r.mag.rows()
        timer.time("threshold") {
            val magMat = if (cfg.apertureAware && curr != null) { apertureMagnitude(r, curr); effMag } else r.mag
            val mags = FloatArray(w * hh); magMat.get(0, 0, mags)
            val v = ByteArray(w * hh); r.valid.get(0, 0, v)
            val sample = FloatArray((w * hh + 1) / 2); var n = 0
            var i = 0
            while (i < mags.size) { if (v[i].toInt() != 0) sample[n++] = mags[i]; i += 2 }
            if (n < 100) { noiseFloorPx = 0.0; thresholdPx = Double.POSITIVE_INFINITY }
            else {
                val s = sample.copyOf(n); s.sort()
                val med = s[n / 2].toDouble()
                for (k in 0 until n) s[k] = kotlin.math.abs(s[k] - med.toFloat())
                s.sort()
                val sigma = 1.4826 * s[n / 2]
                noiseFloorPx = med
                thresholdPx = maxOf(cfg.minThresholdPx, med + cfg.noiseK * sigma)
            }
            Imgproc.threshold(magMat, raw, if (thresholdPx.isInfinite()) 1e9 else thresholdPx, 255.0, Imgproc.THRESH_BINARY)
            raw.convertTo(raw, CvType.CV_8U)
            Core.bitwise_and(raw, r.valid, raw)
            if (cfg.photometricGate && prev != null && curr != null) {
                photometric(prev, curr, h, r.valid)
                Core.bitwise_and(raw, diffMask, raw)
            }
        }
        timer.time("temporal") {
            // Bring earlier masks into this frame, then require support from at least one of them.
            for (k in history.indices) {
                val warped = Mat(); Imgproc.warpPerspective(history[k], warped, h, raw.size(), Imgproc.INTER_NEAREST)
                history[k].release(); history[k] = warped
            }
            if (history.isEmpty()) { mask.create(raw.size(), CvType.CV_8U); mask.setTo(Scalar(0.0)) }
            else {
                support.create(raw.size(), CvType.CV_8U); support.setTo(Scalar(0.0))
                for (m in history) Core.bitwise_or(support, m, support)
                Imgproc.dilate(support, support, dilK, org.opencv.core.Point(-1.0, -1.0), 1, Core.BORDER_REPLICATE)
                Core.bitwise_and(raw, support, mask)
            }
            history.addFirst(raw.clone())
            while (history.size > cfg.temporalFrames) history.removeLast().release()
        }
        timer.time("morphology") {
            morph(mask, Imgproc.MORPH_OPEN, openK)
            morph(mask, Imgproc.MORPH_CLOSE, closeK)
        }
        return timer.time("components") { components(r, w, hh) }
    }

    private fun components(r: ResidualFlow, w: Int, hh: Int): List<RawBlob> {
        val n = Imgproc.connectedComponentsWithStats(mask, labels, stats, centroids, 8, CvType.CV_32S)
        if (n <= 1) return emptyList()
        val st = IntArray(n * 5); stats.get(0, 0, st)
        val keep = BooleanArray(n)
        val maxArea = cfg.maxBlobAreaFraction * w * hh
        for (k in 1 until n) { val a = st[k * 5 + 4]; keep[k] = a >= cfg.minBlobArea && a <= maxArea }
        val lab = IntArray(w * hh); labels.get(0, 0, lab)
        val rx = FloatArray(w * hh); r.rx.get(0, 0, rx)
        val ry = FloatArray(w * hh); r.ry.get(0, 0, ry)
        val sx = DoubleArray(n); val sy = DoubleArray(n)
        val out = ByteArray(w * hh)
        for (i in lab.indices) {
            val l = lab[i]
            if (l > 0 && keep[l]) { sx[l] += rx[i]; sy[l] += ry[i]; out[i] = -1 }
        }
        mask.put(0, 0, out) // final mask = kept blobs only
        val c = DoubleArray(n * 2); centroids.get(0, 0, c)
        return (1 until n).filter { keep[it] }.map { k ->
            val a = st[k * 5 + 4]
            RawBlob(st[k * 5], st[k * 5 + 1], st[k * 5 + 2], st[k * 5 + 3], c[k * 2], c[k * 2 + 1], a, sx[k] / a, sy[k] / a)
        }
    }
}
