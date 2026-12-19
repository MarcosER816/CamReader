package com.motionscout.motion

import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc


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
    // Per-frame arrays, reused (D-042: about 1.5 MB was allocated per frame for these).
    private var bytesA = ByteArray(0); private var bytesB = ByteArray(0); private var floats = FloatArray(0)
    private var labs = IntArray(0); private var fx = FloatArray(0); private var fy = FloatArray(0)
    private fun ensure(n: Int) {
        if (bytesA.size == n) return
        bytesA = ByteArray(n); bytesB = ByteArray(n); floats = FloatArray(n); labs = IntArray(n); fx = FloatArray(n); fy = FloatArray(n)
    }
    private val diffDilK = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(cfg.diffDilatePx.toDouble(), cfg.diffDilatePx.toDouble()))
    var diffThreshold = 0.0; private set

    /** Pixels whose intensity changed beyond the noise after compensating the camera motion (prev warped by [h]). */
    private fun photometric(prev: Mat, curr: Mat, h: Mat, valid: Mat) {
        Imgproc.warpPerspective(prev, warpedPrev, h, curr.size(), Imgproc.INTER_LINEAR)
        Core.absdiff(curr, warpedPrev, diff)
        val w = diff.cols(); val hh = diff.rows()
        ensure(w * hh)
        val d = bytesA; diff.get(0, 0, d)
        val v = bytesB; valid.get(0, 0, v)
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
    private val t1 = Mat(); private val t2 = Mat(); private val t3 = Mat(); private val rx2 = Mat(); private val ry2 = Mat()
    private val det = Mat(); private val r2 = Mat(); private val rn2 = Mat(); private val ratio = Mat()

    // All in OpenCV vector ops (a per-pixel Kotlin loop cost 17–19 ms on the phone, see D-035). With d = a − c:
    // det = √(d² + 4b²), λ1,2 = (a + c ± det)/2, (r·n)² = r²/2 + (d(rx² − ry²)/2 + 2b·rx·ry)/det; isotropic (det → 0) gives r²/2
    // for both components and a ratio of 1, so m = |r| without a special case.
    private fun apertureMagnitude(r: ResidualFlow, curr: Mat) {
        Imgproc.Sobel(curr, gx, CvType.CV_32F, 1, 0, 3)
        Imgproc.Sobel(curr, gy, CvType.CV_32F, 0, 1, 3)
        val win = Size(cfg.tensorWindowPx.toDouble(), cfg.tensorWindowPx.toDouble())
        Core.multiply(gx, gx, tmp); Imgproc.boxFilter(tmp, jxx, -1, win)
        Core.multiply(gy, gy, tmp); Imgproc.boxFilter(tmp, jyy, -1, win)
        Core.multiply(gx, gy, tmp); Imgproc.boxFilter(tmp, jxy, -1, win)
        Core.subtract(jxx, jyy, t1)                                   // d
        Core.multiply(t1, t1, t2); Core.multiply(jxy, jxy, t3); Core.scaleAdd(t3, 4.0, t2, t2)
        Core.sqrt(t2, det); Core.max(det, Scalar(1e-3), det)
        Core.multiply(r.rx, r.rx, rx2); Core.multiply(r.ry, r.ry, ry2)
        Core.add(rx2, ry2, r2)
        Core.subtract(rx2, ry2, t2); Core.multiply(t1, t2, t2, 0.5)  // d(rx² − ry²)/2
        Core.multiply(r.rx, r.ry, t3); Core.multiply(t3, jxy, t3, 2.0) // 2b·rx·ry
        Core.add(t2, t3, t2); Core.divide(t2, det, t2)
        Core.scaleAdd(r2, 0.5, t2, rn2)
        // ratio = (λ2 + e)/(λ1 + e) with λ1,2 = (a + c ± det)/2
        Core.add(jxx, jyy, t1)
        Core.subtract(t1, det, t2); Core.add(t1, det, t3)
        val e2 = Scalar(2.0 * cfg.tensorFlatLevel)
        Core.add(t2, e2, t2); Core.add(t3, e2, t3); Core.divide(t2, t3, ratio)
        Core.subtract(r2, rn2, t1); Core.max(t1, Scalar(0.0), t1)     // (r·t)²
        Core.multiply(t1, ratio, t1); Core.add(t1, rn2, t1)
        Core.sqrt(t1, effMag)
    }

    private var ex = Mat(); private var ey = Mat(); private val dxm = Mat(); private val dym = Mat(); private val nrm = Mat(); val acrossMag = Mat()

    /**
     * While the camera translates (an epipole is known, D-040), only the residual ACROSS the epipolar line can be a mover:
     * along it, parallax of static things looks the same. m = min(m_in, |r × d̂|), d̂ the unit direction to the epipole.
     */
    private fun acrossMagnitude(r: ResidualFlow, ep: Epipole, magIn: Mat) {
        val w = r.rx.cols(); val hh = r.rx.rows()
        if (ex.cols() != w || ex.rows() != hh) {
            ex = Mat(hh, w, CvType.CV_32F); ey = Mat(hh, w, CvType.CV_32F)
            val row = FloatArray(w) { it.toFloat() }; for (y in 0 until hh) ex.put(y, 0, row)
            for (y in 0 until hh) ey.row(y).setTo(Scalar(y.toDouble()))
        }
        val e = ep.e
        // d = (ex − ew·x, ey − ew·y), across = |rx·dy − ry·dx| / |d|
        Core.multiply(ex, Scalar(-e[2]), dxm); Core.add(dxm, Scalar(e[0]), dxm)
        Core.multiply(ey, Scalar(-e[2]), dym); Core.add(dym, Scalar(e[1]), dym)
        Core.magnitude(dxm, dym, nrm); Core.max(nrm, Scalar(1e-6), nrm)
        Core.multiply(r.rx, dym, t1); Core.multiply(r.ry, dxm, t2); Core.subtract(t1, t2, t1)
        Core.absdiff(t1, Scalar(0.0), t1); Core.divide(t1, nrm, acrossMag)
        Core.min(acrossMag, magIn, acrossMag)
    }

    /** Where static things visibly move because the camera translates: clear residual, but along the epipolar lines (D-040). Empty without an epipole. */
    var parallax = Mat(); private set
    private val zoneA = Mat(); private val zoneB = Mat()
    private val zoneK = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(5.0, 5.0))

    private fun parallaxZone(fullMag: Mat, valid: Mat) {
        if (parallax.empty()) parallax = Mat()
        Imgproc.threshold(fullMag, zoneA, maxOf(cfg.parallaxZonePx, thresholdPx), 255.0, Imgproc.THRESH_BINARY)
        Imgproc.threshold(acrossMag, zoneB, thresholdPx, 255.0, Imgproc.THRESH_BINARY_INV)
        Core.bitwise_and(zoneA, zoneB, zoneA); zoneA.convertTo(parallax, CvType.CV_8U)
        Core.bitwise_and(parallax, valid, parallax)
        Imgproc.dilate(parallax, parallax, zoneK, org.opencv.core.Point(-1.0, -1.0), 1, Core.BORDER_REPLICATE)
    }

    /** Morphology with replicated borders (OpenCV's default constant border value can fill image edges). */
    private fun morph(m: Mat, op: Int, k: Mat) =
        Imgproc.morphologyEx(m, m, op, k, org.opencv.core.Point(-1.0, -1.0), 1, Core.BORDER_REPLICATE)

    fun segment(r: ResidualFlow, h: Mat, timer: StageTimer, prev: Mat? = null, curr: Mat? = null, epipole: Epipole? = null): List<RawBlob> {
        val w = r.mag.cols(); val hh = r.mag.rows()
        timer.time("threshold") {
            var magMat = if (cfg.apertureAware && curr != null) { apertureMagnitude(r, curr); effMag } else r.mag
            val fullMag = magMat
            if (epipole != null) { acrossMagnitude(r, epipole, magMat); magMat = acrossMag }
            ensure(w * hh)
            val mags = floats; magMat.get(0, 0, mags)
            val v = bytesB; r.valid.get(0, 0, v)
            // Median and MAD from 0.02 px histograms over every other pixel (no sort: cheap on the phone).
            val hist = IntArray(HIST_BINS); var n = 0
            var i = 0
            while (i < mags.size) { if (v[i].toInt() != 0) { hist[minOf((mags[i] * HIST_SCALE).toInt(), HIST_BINS - 1)]++; n++ }; i += 2 }
            if (n < 100) { noiseFloorPx = 0.0; thresholdPx = Double.POSITIVE_INFINITY }
            else {
                val medBin = quantileBin(hist, n, 0.5)
                val med = (medBin + 0.5) / HIST_SCALE
                val dev = IntArray(HIST_BINS)
                for (k in hist.indices) if (hist[k] != 0) dev[kotlin.math.abs(k - medBin)] += hist[k]
                val mad = quantileBin(dev, n, 0.5) / HIST_SCALE
                noiseFloorPx = med
                thresholdPx = maxOf(cfg.minThresholdPx, med + cfg.noiseK * 1.4826 * mad)
            }
            if (epipole != null && !thresholdPx.isInfinite()) parallaxZone(fullMag, r.valid) else parallax.release()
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

    private fun quantileBin(h: IntArray, total: Int, q: Double): Int { var c = 0; for (k in h.indices) { c += h[k]; if (c >= q * total) return k }; return h.size - 1 }

    private companion object { const val HIST_SCALE = 50.0; const val HIST_BINS = 1500 }

    private fun components(r: ResidualFlow, w: Int, hh: Int): List<RawBlob> {
        val n = Imgproc.connectedComponentsWithStats(mask, labels, stats, centroids, 8, CvType.CV_32S)
        if (n <= 1) return emptyList()
        val st = IntArray(n * 5); stats.get(0, 0, st)
        val keep = BooleanArray(n)
        val maxArea = cfg.maxBlobAreaFraction * w * hh
        for (k in 1 until n) { val a = st[k * 5 + 4]; keep[k] = a >= cfg.minBlobArea && a <= maxArea }
        ensure(w * hh)
        val lab = labs; labels.get(0, 0, lab)
        val rx = fx; r.rx.get(0, 0, rx)
        val ry = fy; r.ry.get(0, 0, ry)
        val sx = DoubleArray(n); val sy = DoubleArray(n)
        val out = bytesA; java.util.Arrays.fill(out, 0)
        for (i in lab.indices) {
            val l = lab[i]
            if (l > 0 && keep[l]) { sx[l] += rx[i]; sy[l] += ry[i]; out[i] = -1 }
        }
        mask.put(0, 0, out) // final mask = kept blobs only
        val c = DoubleArray(n * 2); centroids.get(0, 0, c)
        return (1 until n).filter { keep[it] }.map { k ->
            val a = st[k * 5 + 4]
            RawBlob(st[k * 5].toDouble(), st[k * 5 + 1].toDouble(), st[k * 5 + 2].toDouble(), st[k * 5 + 3].toDouble(),
                c[k * 2], c[k * 2 + 1], a.toDouble(), sx[k] / a, sy[k] / a)
        }
    }
}
