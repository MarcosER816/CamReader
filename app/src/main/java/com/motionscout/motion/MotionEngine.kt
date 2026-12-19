package com.motionscout.motion

import com.motionscout.pipeline.Frame
import com.motionscout.pipeline.SummaryStat
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc

/**
 * Phase 2 pipeline for one stream of frames (live FrameBus or replay): luma → work resolution → ego-motion →
 * residual flow → mask → blobs. Call [process] from one thread (the analysis thread). Keeps the latest result for the
 * overlay and per-stage timing statistics for the diagnostics export.
 *
 * @param hFovFor horizontal FOV (deg) of the lens that produced a frame, for the gyro model; null = no gyro model.
 * @param gyro integrated device rotation (rad, device axes) between two camera timestamps; null when not covered.
 */
class MotionEngine(
    val cfg: MotionConfig = MotionConfig(),
    private val hFovFor: (Frame) -> Double? = { null },
    private val gyro: ((Long, Long) -> DoubleArray?)? = null,
    private val gyroAxes: GyroAxes = GyroAxes(DEFAULT_GYRO_AXES),
) {
    private val ego = EgoMotionEstimator(cfg)
    private val residual = ResidualFlow(cfg)
    private val segmenter = MotionSegmenter(cfg)
    private val associator = BlobAssociator(cfg)
    private val change = ChangeDetector(cfg)
    private val changeIn = Mat()
    private val changeSmall = Mat()
    private val overlayMask = Mat()
    private val timer = StageTimer()
    private val src = Mat()
    private var prev = Mat()
    private var curr = Mat()
    private var prevTs = Long.MIN_VALUE
    private var prevMid = 0L
    private var prevLens: String? = null

    @Volatile var latest: MotionResult? = null; private set
    val stats = StageStats()

    fun reset() { prev.release(); prev = Mat(); segmenter.reset(); associator.reset(); change.reset(); prevTs = Long.MIN_VALUE }

    /** Processes one frame; returns null for the first frame of a sequence (nothing to compare with yet). */
    fun process(f: Frame): MotionResult? {
        if (f.width < MIN_SIDE || f.height < MIN_SIDE) return null // nothing to analyse (e.g. image-free replay bundles)
        timer.reset()
        val t0 = System.nanoTime()
        timer.time("convert") {
            if (src.rows() != f.height || src.cols() != f.width || src.type() != CvType.CV_8UC1) src.create(f.height, f.width, CvType.CV_8UC1)
            src.put(0, 0, f.luma())
            if (f.width > cfg.workWidth) {
                Imgproc.resize(src, curr, Size(cfg.workWidth.toDouble(), Math.round(f.height.toDouble() * cfg.workWidth / f.width).toDouble()), 0.0, 0.0, Imgproc.INTER_AREA)
            } else src.copyTo(curr)
        }
        val lens = f.meta?.physicalCameraId
        val restart = prev.empty() || prev.size() != curr.size() || f.timestampNs - prevTs > cfg.maxFrameGapNs ||
            f.timestampNs <= prevTs || (lens != null && prevLens != null && lens != prevLens)
        if (restart) { segmenter.reset(); associator.reset(); change.reset(); swap(f, lens); return null }

        val gyroH = gyro?.let { g ->
            val fov = hFovFor(f) ?: return@let null
            val theta = g(prevMid + cfg.gyroTimeOffsetNs, f.midExposureNs + cfg.gyroTimeOffsetNs) ?: return@let null
            gyroAxes.homography(theta, Intrinsics.fromHfov(curr.cols(), curr.rows(), fov))
        }
        val e = ego.estimate(prev, curr, gyroH, timer)
        gyroH?.release()
        val egoInfo = EgoMotion(e.method, e.tracked, e.inliers, e.inlierRatio, EgoMotionEstimator.toList(e.h))
        val w = curr.cols(); val hh = curr.rows()
        val result = if (e.h == null) {
            segmenter.reset(); associator.reset(); change.reset()
            MotionResult(f.timestampNs, w, hh, f.rotationDegrees, egoInfo, emptyList(), emptyList(), ByteArray(w * hh), 0.0, Double.NaN, FloatArray(0), LinkedHashMap(timer.ms))
        } else {
            residual.compute(prev, curr, e.h, timer)
            val segmented = segmenter.segment(residual, e.h, timer, prev, curr)
            val flowRaw = if (cfg.flowBlobs) BlobAssociator.mergeFragments(segmented, cfg.mergeGapPx, cfg.mergeFlowPx) else emptyList()
            segmenter.mask.copyTo(overlayMask)
            val raw = if (!cfg.smallObjects) flowRaw else {
                // Small objects: change detection at the frame's own resolution (≤ changeMaxWidth); blobs already covered
                // by a flow blob are dropped.
                val input = if (src.cols() > cfg.changeMaxWidth) {
                    Imgproc.resize(src, changeIn, Size(cfg.changeMaxWidth.toDouble(), Math.round(src.rows().toDouble() * cfg.changeMaxWidth / src.cols()).toDouble()), 0.0, 0.0, Imgproc.INTER_AREA)
                    changeIn
                } else src
                // A flow blob's recent path (up to the longest baseline back) also differs from old frames: skip that zone.
                val kmax = cfg.changePairs.maxOf { maxOf(it.first, it.second) }
                val small = BlobAssociator.mergeFragments(change.detect(input, e.h, input.cols().toDouble() / w, timer), cfg.changeMergeGapPx, Double.MAX_VALUE)
                    .filter { c ->
                        flowRaw.none { b ->
                            val m = 2.0 + kmax * kotlin.math.hypot(b.dx, b.dy)
                            c.x < b.x + b.w + m && b.x - m < c.x + c.w && c.y < b.y + b.h + m && b.y - m < c.y + c.h
                        }
                    }
                // Overlay: change mask at the work resolution (any changed pixel marks the work pixel).
                Imgproc.resize(change.mask, changeSmall, curr.size(), 0.0, 0.0, Imgproc.INTER_AREA)
                Imgproc.threshold(changeSmall, changeSmall, 0.0, 255.0, Imgproc.THRESH_BINARY)
                Core.bitwise_or(overlayMask, changeSmall, overlayMask)
                flowRaw + small
            }
            val tracks = timer.time("blobs") { associator.associate(raw, egoInfo.h.toDoubleArray()) }
            val blobs = tracks.filter { it.age >= cfg.minTrackAge }
            val mask = ByteArray(w * hh); overlayMask.get(0, 0, mask)
            val arrows = timer.time("arrows") { arrows(mask, w, hh) }
            e.h.release()
            MotionResult(f.timestampNs, w, hh, f.rotationDegrees, egoInfo, blobs, tracks.filter { it.age < cfg.minTrackAge }, mask, segmenter.noiseFloorPx, segmenter.thresholdPx, arrows, LinkedHashMap(timer.ms))
        }
        (result.stageMs as MutableMap<String, Double>)["total"] = (System.nanoTime() - t0) / 1e6
        stats.add(result)
        swap(f, lens)
        latest = result
        return result
    }

    private fun swap(f: Frame, lens: String?) {
        val t = prev; prev = curr; curr = t
        prevTs = f.timestampNs; prevMid = f.midExposureNs; prevLens = lens
    }

    /** Residual vectors on a grid inside the motion mask (x, y, dx, dy). */
    private fun arrows(mask: ByteArray, w: Int, h: Int): FloatArray {
        val step = cfg.arrowStepPx
        val rx = FloatArray(w * h); residual.rx.get(0, 0, rx)
        val ry = FloatArray(w * h); residual.ry.get(0, 0, ry)
        val out = ArrayList<Float>()
        var y = step / 2
        while (y < h) {
            var x = step / 2
            while (x < w) {
                val i = y * w + x
                if (mask[i].toInt() != 0) { out += x.toFloat(); out += y.toFloat(); out += rx[i]; out += ry[i] }
                x += step
            }
            y += step
        }
        return out.toFloatArray()
    }

    companion object {
        const val MIN_SIDE = 32

        /**
         * Device gyro → camera rotation for the POCO F7 Ultra back cameras (sensor orientation 90): camera x = device y,
         * camera y = device x, camera z = device z. Measured on Mark's clip (D-033): median corner error 0.99 px vs 2.84 px
         * uncompensated on the 111 frame pairs with clear rotation; the next-best mapping gave 1.66 px.
         */
        val DEFAULT_GYRO_AXES = listOf(2, 1, 3)
    }
}

/** Per-stage timing and outcome counters over a session (bounded). */
class StageStats(private val keep: Int = 1800) {
    private val stages = LinkedHashMap<String, ArrayDeque<Double>>()
    private val methods = LinkedHashMap<String, Int>()
    private val blobCounts = ArrayDeque<Double>()
    var frames = 0L; private set

    @Synchronized fun add(r: MotionResult) {
        frames++
        for ((k, v) in r.stageMs) stages.getOrPut(k) { ArrayDeque() }.let { q -> q.addLast(v); if (q.size > keep) q.removeFirst() }
        methods.merge(r.ego.method.name, 1, Int::plus)
        blobCounts.addLast(r.blobs.size.toDouble()); if (blobCounts.size > keep) blobCounts.removeFirst()
    }

    @Synchronized fun summary(): MotionSummary = MotionSummary(
        frames = frames,
        egoMethods = LinkedHashMap(methods),
        blobsPerFrame = SummaryStat.of(blobCounts.toList()),
        stageMs = stages.mapValues { SummaryStat.of(it.value.toList()) },
    )
}

@kotlinx.serialization.Serializable
data class MotionSummary(
    val frames: Long,
    val egoMethods: Map<String, Int>,
    val blobsPerFrame: SummaryStat,
    val stageMs: Map<String, SummaryStat>,
)
