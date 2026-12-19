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
 * @param gpuChange makes the GPU change stage (D-037); null, or if it throws, the CPU [ChangeDetector] is used.
 */
class MotionEngine(
    val cfg: MotionConfig = MotionConfig(),
    private val hFovFor: (Frame) -> Double? = { null },
    private val gyro: ((Long, Long) -> DoubleArray?)? = null,
    private val gyroAxes: GyroAxes = GyroAxes(DEFAULT_GYRO_AXES),
    private val gpuChange: ((MotionConfig) -> ChangeStage)? = null,
) {
    private val ego = EgoMotionEstimator(cfg)
    private val residual = ResidualFlow(cfg)
    private val segmenter = MotionSegmenter(cfg)
    private val associator = BlobAssociator(cfg)
    private fun daemonPool(n: Int, name: String) = java.util.concurrent.Executors.newFixedThreadPool(n) { r -> Thread(r, name).apply { isDaemon = true; priority = Thread.NORM_PRIORITY + 1 } }
    /** Baselines of the change stage, in parallel (D-036). */
    private val basePool = if (cfg.threads > 1 && cfg.parallelBaselines) daemonPool(cfg.threads, "motion-change-k") else null
    /** The change stage itself, concurrently with the flow stage. */
    private val changeExec = if (cfg.threads > 1) daemonPool(2, "motion-change") else null
    /** Why the GPU change stage is not in use (it failed to start, or failed on a frame); null if it is, or wasn't asked for. */
    @Volatile var changeError: String? = null; private set
    @Volatile private var changeImpl: ChangeStage? = null
    /**
     * All baselines at one resolution (frames ≤ changeCoarseWidth, or splitting off). Made on first use, i.e. on the
     * motion thread: the GPU stage's EGL setup and shader compiles must not run on the UI thread (D-038).
     */
    private val change: ChangeStage
        get() = changeImpl ?: synchronized(this) {
            changeImpl ?: (gpuChange?.let { f ->
                try { f(cfg) } catch (e: Throwable) { changeError = "GPU change stage unavailable: ${e.javaClass.simpleName}: ${e.message}"; null }
            } ?: ChangeDetector(cfg, basePool)).also { changeImpl = it }
        }
    /** "cpu" or "gpu: <renderer>" (never starts the stage: safe on the UI thread). */
    val changeBackend: String get() = changeImpl?.backend ?: if (gpuChange != null) "starting" else "cpu"
    /** Split mode (D-036): short pairs at full resolution, long pairs at changeCoarseWidth. */
    private val changeFine = ChangeDetector(cfg.copy(changePairs = cfg.changePairs.filter { maxOf(it.first, it.second) <= 2 }), basePool)
    private val changeCoarse = ChangeDetector(cfg.copy(changePairs = cfg.changePairs.filter { maxOf(it.first, it.second) > 2 }), basePool)
    private val coarseIn = Mat()
    private var longCounter = 0L
    private val changeIn = Mat()
    private val overlayMask = Mat()
    private var rx = FloatArray(0); private var ry = FloatArray(0)
    private val timer = StageTimer()
    private val src = Mat()
    private var prev = Mat()
    private var curr = Mat()
    private var prevTs = Long.MIN_VALUE
    private var prevMid = 0L
    private var prevLens: String? = null

    @Volatile var latest: MotionResult? = null; private set
    val stats = StageStats()

    /** Stops the engine's worker threads (daemon threads; also safe to just drop the engine). */
    fun close() { basePool?.shutdownNow(); changeExec?.shutdownNow(); changeImpl?.let { runCatching { it.close() } } }

    /** A GPU failure on a frame: switch to the CPU for good (the frame's change result is lost). Shutdown is not a failure. */
    private fun gpuFailed(e: Throwable): List<RawBlob> {
        if (e is InterruptedException || e is java.util.concurrent.RejectedExecutionException || e is java.util.concurrent.CancellationException) throw e
        val failed = changeImpl
        if (failed != null && failed !is ChangeDetector) {
            changeError = "GPU change stage failed, using the CPU: ${e.javaClass.simpleName}: ${e.message}"
            changeImpl = ChangeDetector(cfg, basePool); runCatching { failed.close() }
            return emptyList()
        }
        throw e
    }

    fun reset() { prev.release(); prev = Mat(); segmenter.reset(); associator.reset(); resetChange(); prevTs = Long.MIN_VALUE }

    private fun resetChange() { changeImpl?.reset(); changeFine.reset(); changeCoarse.reset() }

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
        if (restart) { segmenter.reset(); associator.reset(); resetChange(); swap(f, lens); return null }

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
            segmenter.reset(); associator.reset(); resetChange()
            MotionResult(f.timestampNs, w, hh, f.rotationDegrees, egoInfo, emptyList(), emptyList(), ByteArray(w * hh), 0.0, Double.NaN, FloatArray(0), LinkedHashMap(timer.ms))
        } else {
            // Small objects: change detection at the frame's own resolution (≤ changeMaxWidth), started now so it runs
            // while the flow stage below works (D-036).
            val changeTimer = StageTimer(); val coarseTimer = StageTimer()
            val split = cfg.splitLongPairs && (minOf(src.cols(), cfg.changeMaxWidth) > cfg.changeCoarseWidth || cfg.longPairEvery > 1 || cfg.changeCoarseWidth >= cfg.changeMaxWidth) &&
                changeFine.hasPairs && changeCoarse.hasPairs
            val changeTasks: List<() -> List<RawBlob>> = if (!cfg.smallObjects) emptyList() else {
                val input = resized(src, cfg.changeMaxWidth, changeIn)
                val jobs = ArrayList<() -> List<RawBlob>>()
                val hFine = e.h.clone()
                if (split) {
                    val hCoarse = e.h.clone()
                    jobs += { changeFine.detect(input, hFine, input.cols().toDouble() / w, changeTimer).also { hFine.release() } }
                    val computeLong = longCounter++ % cfg.longPairEvery == 0L
                    jobs += {
                        val c = resized(input, cfg.changeCoarseWidth, coarseIn)
                        changeCoarse.detect(c, hCoarse, c.cols().toDouble() / w, coarseTimer, computeLong).also { hCoarse.release() }
                    }
                } else {
                    val stage = change
                    jobs += {
                        try { stage.detect(input, hFine, input.cols().toDouble() / w, changeTimer) } catch (e: Throwable) { gpuFailed(e) } finally { hFine.release() }
                    }
                }
                if (changeExec != null) jobs.map { j -> val fut = changeExec.submit(java.util.concurrent.Callable(j)); { fut.get() } } else jobs
            }
            val changeTask: (() -> List<RawBlob>)? = if (changeTasks.isEmpty()) null else { { changeTasks.flatMap { it() } } }
            residual.compute(prev, curr, e.h, timer)
            val segmented = segmenter.segment(residual, e.h, timer, prev, curr)
            val flowRaw = if (cfg.flowBlobs) BlobAssociator.mergeFragments(segmented, cfg.mergeGapPx, cfg.mergeFlowPx) else emptyList()
            segmenter.mask.copyTo(overlayMask)
            val raw = if (changeTask == null) flowRaw else {
                val tWait = System.nanoTime()
                val detected = changeTask()
                timer.ms["change.wait"] = (System.nanoTime() - tWait) / 1e6 // time the flow stage waited for it
                changeTimer.ms.forEach { (k, v) -> timer.ms[k] = v }
                coarseTimer.ms.forEach { (k, v) -> timer.ms["coarse.$k"] = v }
                // A flow blob's recent path (up to the longest baseline back) also differs from old frames: skip that zone.
                val kmax = cfg.changePairs.maxOf { maxOf(it.first, it.second) }
                val small = BlobAssociator.mergeFragments(detected, cfg.changeMergeGapPx, Double.MAX_VALUE)
                    .filter { c ->
                        flowRaw.none { b ->
                            val m = 2.0 + kmax * kotlin.math.hypot(b.dx, b.dy)
                            c.x < b.x + b.w + m && b.x - m < c.x + c.w && c.y < b.y + b.h + m && b.y - m < c.y + c.h
                        }
                    }
                // Overlay: change mask(s) at the work resolution (any changed pixel marks the work pixel).
                for (d in if (split) listOf(changeFine, changeCoarse) else listOf(change)) d.markOverlay(overlayMask)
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

    /** [m] itself if it is at most [maxW] wide, else resized into [out] (area averaging). */
    private fun resized(m: Mat, maxW: Int, out: Mat): Mat {
        if (m.cols() <= maxW) return m
        Imgproc.resize(m, out, Size(maxW.toDouble(), Math.round(m.rows().toDouble() * maxW / m.cols()).toDouble()), 0.0, 0.0, Imgproc.INTER_AREA)
        return out
    }

    private fun swap(f: Frame, lens: String?) {
        val t = prev; prev = curr; curr = t
        prevTs = f.timestampNs; prevMid = f.midExposureNs; prevLens = lens
    }

    /** Residual vectors on a grid inside the motion mask (x, y, dx, dy). */
    private fun arrows(mask: ByteArray, w: Int, h: Int): FloatArray {
        val step = cfg.arrowStepPx
        if (rx.size != w * h) { rx = FloatArray(w * h); ry = FloatArray(w * h) } // reused: 2 × 300 KB per frame otherwise
        residual.rx.get(0, 0, rx); residual.ry.get(0, 0, ry)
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
    /** "cpu" or "gpu: <renderer> | <GL version>" (D-037). */
    val changeBackend: String = "cpu",
    val changeError: String? = null,
)
