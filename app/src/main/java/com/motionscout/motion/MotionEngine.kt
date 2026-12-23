package com.motionscout.motion

import com.motionscout.core.ignoreFailure
import com.motionscout.pipeline.Frame
import com.motionscout.pipeline.SummaryStat
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.abs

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
    /** Accelerometer samples (m/s², gravity included) between two camera times, for the walk detector (D-043); null: none. */
    private val accel: ((Long, Long) -> List<com.motionscout.pipeline.GyroSample>)? = null,
    private val gpuChange: ((MotionConfig) -> ChangeStage)? = null,
) {
    private val ego = EgoMotionEstimator(cfg)
    /** D-061: what is fixed to the camera is not background. */
    private val attached = AttachedMap(cfg.attachedRatio)
    private val residual = ResidualFlow(cfg)
    private val segmenter = MotionSegmenter(cfg)
    private val associator = BlobAssociator(cfg)
    private val epipoles = EpipoleTracker(cfg)
    private val walkDetector = WalkDetector(cfg)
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
    private var prevZoom: Float? = null
    private var prevHFov: Double? = null
    /** Restarts so far (MotionResult.segment). */
    private var segment = 0
    /** Phase 6 task 3: the lens-switch bridge waiting for the next result, and the segment it starts from. */
    private var pendingBridge: DoubleArray? = null
    private var pendingBridgeFrom = -1
    /** Last epipole and how many frames it has been carried without a new estimate (D-040). */
    private var epipole: Epipole? = null
    private var epipoleAge = 0
    private var epipoleFresh: Epipole? = null
    /** Per track id: signed across-line motion and speed of its last matched frames (D-040). */
    private val across = HashMap<Int, ArrayDeque<DoubleArray>>()

    @Volatile var latest: MotionResult? = null; private set
    val stats = StageStats()

    /** Stops the engine's worker threads (daemon threads; also safe to just drop the engine). */
    fun close() { basePool?.shutdownNow(); changeExec?.shutdownNow(); changeImpl?.let { ignoreFailure { it.close() } } }

    /** A GPU failure on a frame: switch to the CPU for good (the frame's change result is lost). Shutdown is not a failure. */
    private fun gpuFailed(e: Throwable): List<RawBlob> {
        if (e is InterruptedException || e is java.util.concurrent.RejectedExecutionException || e is java.util.concurrent.CancellationException) throw e
        val failed = changeImpl
        if (failed != null && failed !is ChangeDetector) {
            changeError = "GPU change stage failed, using the CPU: ${e.javaClass.simpleName}: ${e.message}"
            changeImpl = ChangeDetector(cfg, basePool); ignoreFailure { failed.close() }
            return emptyList()
        }
        throw e
    }

    fun reset() { prev.release(); prev = Mat(); segmenter.reset(); associator.reset(); resetChange(); prevTs = Long.MIN_VALUE; resetEpipole(); walkDetector.reset(); attached.reset() }

    private fun resetEpipole() { epipole = null; epipoles.reset(); across.clear() }

    private fun resetChange() { changeImpl?.reset(); changeFine.reset(); changeCoarse.reset() }

    /**
     * Phase 8 (D-051): the thermal policy may cap the change stage's width below [MotionConfig.changeMaxWidth] while the
     * app runs (1280 → 640). A new width restarts the change stage (its baselines are images of the old size).
     */
    @Volatile var changeWidthCap: Int = Int.MAX_VALUE
    private var lastChangeWidth = -1

    /** Processes one frame; returns null for the first frame of a sequence (nothing to compare with yet). */
    fun process(f: Frame): MotionResult? {
        if (f.width < MIN_SIDE || f.height < MIN_SIDE) return null // nothing to analyse (e.g. image-free replay bundles)
        timer.reset()
        var changeRegions = 0
        val t0 = System.nanoTime()
        timer.time("convert") {
            if (src.rows() != f.height || src.cols() != f.width || src.type() != CvType.CV_8UC1) src.create(f.height, f.width, CvType.CV_8UC1)
            src.put(0, 0, f.luma())
            if (f.width > cfg.workWidth) {
                Imgproc.resize(src, curr, Size(cfg.workWidth.toDouble(), Math.round(f.height.toDouble() * cfg.workWidth / f.width).toDouble()), 0.0, 0.0, Imgproc.INTER_AREA)
            } else src.copyTo(curr)
        }
        val lens = f.meta?.physicalCameraId
        val hFov = hFovFor(f)
        val lensChange = lens != null && prevLens != null && lens != prevLens
        val zoom = f.meta?.zoomRatio
        val z0 = prevZoom
        val zoomStep = cfg.restartOnZoomStep && zoom != null && z0 != null && z0 > 0f && abs(zoom / z0 - 1f) > cfg.zoomStepTolerance
        val restart = prev.empty() || prev.size() != curr.size() || f.timestampNs - prevTs > cfg.maxFrameGapNs ||
            f.timestampNs <= prevTs || lensChange || zoomStep
        if (restart) {
            // Phase 6 task 3 (D-049): across a lens switch or a zoom step the scene is the same, only the view changed:
            // hand the tracker the bridge so it keeps its tracks. Any other restart (gap, size change) drops it.
            val chains = (lensChange || zoomStep || f.timestampNs - prevTs > cfg.maxFrameGapNs) && !prev.empty() && prev.size() == curr.size() && f.timestampNs > prevTs &&
                f.timestampNs - prevTs <= cfg.maxBridgeGapNs
            val b = if (chains) bridge(f, hFov, if (lensChange) null else if (zoom != null && z0 != null) (zoom / z0).toDouble() else 1.0) else null
            val earlier = pendingBridge
            if (b != null && earlier != null) pendingBridge = mul3(b, earlier) // two switches before a result: chain them
            else { pendingBridge = b; pendingBridgeFrom = segment }
            segmenter.reset(); associator.reset(); resetChange(); resetEpipole(); attached.reset(); swap(f, lens, hFov); segment++; return null
        }

        val gyroH = gyro?.let { g ->
            val fov = hFov ?: return@let null
            val theta = g(prevMid + cfg.gyroTimeOffsetNs, f.midExposureNs + cfg.gyroTimeOffsetNs) ?: return@let null
            gyroAxes.homography(theta, Intrinsics.fromHfov(curr.cols(), curr.rows(), fov)).also { withZoom(it, f.meta?.zoomRatio) }
        }
        val walk = accel?.let { a -> timer.time("walk") { walkDetector.update(a(f.timestampNs - cfg.walkWindowNs, f.timestampNs), f.timestampNs) } }
        val e = ego.estimate(prev, curr, gyroH, timer, if (cfg.skipAttached) attached::staysNear else null)
        val gyroArr = gyroH?.let { m -> DoubleArray(9).also { m.get(0, 0, it) } }
        gyroH?.release()
        val egoInfo = EgoMotion(e.method, e.tracked, e.inliers, e.inlierRatio, EgoMotionEstimator.toList(e.h))
        val w = curr.cols(); val hh = curr.rows()
        val result = if (e.h == null) {
            // No camera motion for this pair (blur, no texture, no gyro): the stages that chain frames restart, but the
            // shown boxes are kept where they were (D-042: one bad frame used to wipe every box and id).
            segmenter.reset(); resetChange(); resetEpipole()
            val kept = associator.associate(emptyList(), IDENTITY, w, hh).filter { it.id in associator.confirmed }
            MotionResult(f.timestampNs, w, hh, f.rotationDegrees, egoInfo, kept, emptyList(), ByteArray(w * hh), 0.0, Double.NaN, FloatArray(0), LinkedHashMap(timer.ms))
        } else {
            // Small objects: change detection at the frame's own resolution (≤ changeMaxWidth), started now so it runs
            // while the flow stage below works (D-036).
            val changeTimer = StageTimer(); val coarseTimer = StageTimer()
            val changeMax = minOf(cfg.changeMaxWidth, changeWidthCap)
            if (changeMax != lastChangeWidth) { if (lastChangeWidth != -1) resetChange(); lastChangeWidth = changeMax }
            val split = cfg.splitLongPairs && (minOf(src.cols(), changeMax) > cfg.changeCoarseWidth || cfg.longPairEvery > 1 || cfg.changeCoarseWidth >= changeMax) &&
                changeFine.hasPairs && changeCoarse.hasPairs
            val changeTasks: List<() -> List<RawBlob>> = if (!cfg.smallObjects) emptyList() else {
                val input = resized(src, changeMax, changeIn)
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
            val hArr = egoInfo.h.toDoubleArray()
            // The epipole (8-frame feature tracking) runs while the dense flow is computed; the mask needs both.
            val epTimer = StageTimer()
            val epTask = if (changeExec != null && cfg.parallaxFilter) changeExec.submit(java.util.concurrent.Callable { epTimer.time("epipole") { updateEpipole(e, hArr, epTimer, gyroArr, walk?.walking == true) } }) else null
            val epInline = if (epTask == null) timer.time("epipole") { updateEpipole(e, hArr, timer, gyroArr, walk?.walking == true) } else null
            residual.compute(prev, curr, e.h, timer)
            val ep = if (epTask != null) {
                val tW = System.nanoTime(); val r = epTask.get(); timer.wait("epipole.wait", (System.nanoTime() - tW) / 1e6)
                epTimer.ms.forEach { (k, v) -> timer.ms[k] = v }; r
            } else epInline
            val segmented = segmenter.segment(residual, e.h, timer, prev, curr, ep)
            val flowRaw = if (cfg.flowBlobs) BlobAssociator.mergeFragments(segmented, cfg.mergeGapPx, cfg.mergeFlowPx) else emptyList()
            segmenter.mask.copyTo(overlayMask)
            val raw = if (changeTask == null) flowRaw else {
                val tWait = System.nanoTime()
                val detected = changeTask()
                timer.wait("change.wait", (System.nanoTime() - tWait) / 1e6) // time the flow stage waited for it
                changeTimer.ms.forEach { (k, v) -> timer.ms[k] = v }
                coarseTimer.ms.forEach { (k, v) -> timer.ms["coarse.$k"] = v }
                // A flow blob's recent path (up to the longest baseline back) also differs from old frames: skip that zone.
                val kmax = cfg.changePairs.maxOf { maxOf(it.first, it.second) }
                val zone = segmenter.parallax.takeIf { !it.empty() }?.let { z -> ByteArray(w * hh).also { z.get(0, 0, it) } }
                // Blobs beside a flow object are not dropped but marked weak (D-042): they may continue a shown track
                // moving unlike that object, never start one.
                val small = timer.time("merge") { BlobAssociator.mergeFragments(detected, cfg.changeMergeGapPx, Double.MAX_VALUE).mapNotNull { c ->
                    val beside = flowRaw.firstOrNull { b ->
                        val m = 2.0 + kmax * kotlin.math.hypot(b.dx, b.dy)
                        c.x < b.x + b.w + m && b.x - m < c.x + c.w && c.y < b.y + b.h + m && b.y - m < c.y + c.h
                    }
                    when {
                        beside != null -> c.weakened(beside.dx, beside.dy)
                        // In the parallax zone: dropped. Kept as weak evidence, they let parallax tracks live on while
                        // walking (synthetic walk: 0.04 → 0.46 false boxes per frame).
                        zone != null && zoneShare(zone, w, hh, c) >= cfg.parallaxZoneFraction -> null
                        else -> c
                    }
                } }
                changeRegions = detected.size
                // Overlay: change mask(s) at the work resolution (any changed pixel marks the work pixel).
                timer.time("overlay") { for (d in if (split) listOf(changeFine, changeCoarse) else listOf(change)) d.markOverlay(overlayMask) }
                flowRaw + small
            }
            val tracks = timer.time("blobs") { associator.associate(raw, hArr, w, hh) }
            val shown = associator.confirmed
            val confirmed = tracks.filter { it.id in shown }
            // Parallax (D-040): motion along the epipolar line, with the epipole also supported away from this blob.
            val hidden = timer.time("parallax") { parallaxExplained(tracks, confirmed, ep) }
            val blobs = if (hidden.isEmpty()) confirmed else confirmed.filter { it !in hidden }
            val mask = ByteArray(w * hh); overlayMask.get(0, 0, mask)
            for (b in hidden) clearBox(mask, w, hh, b) // no tint where nothing is reported
            val arrows = timer.time("arrows") { arrows(mask, w, hh) }
            e.h.release()
            MotionResult(f.timestampNs, w, hh, f.rotationDegrees, egoInfo, blobs, tracks.filter { it.id !in shown }, mask,
                segmenter.noiseFloorPx, segmenter.thresholdPx, arrows, LinkedHashMap(timer.ms), ep?.e?.copyOf(), hidden, epipoleFresh?.medianParallaxPx)
        }
        val total = (System.nanoTime() - t0) / 1e6
        val stageMs = result.stageMs as MutableMap<String, Double>
        stageMs["total"] = total
        stageMs["other"] = maxOf(0.0, total - timer.namedMs) // this thread's time outside the named stages
        result.changeRegions = changeRegions
        result.walking = walk?.walking
        result.epipoleGyro = result.parallaxPx != null && epipoles.usedGyro
        result.hFovDeg = hFov
        result.rotationH = gyroArr
        result.segment = segment
        result.work = ByteArray(curr.cols() * curr.rows()).also { curr.get(0, 0, it) } // D-055: the tracker's appearance hold
        result.chroma = WorkChroma.of(f, curr.cols(), curr.rows()) // D-063: who is who, in colour
        // none without a camera motion (too few features): the arrays then hold nothing, or an older frame
        result.flow = if (result.ego.method == EgoMethod.NONE || rx.size != result.width * result.height) null else flowGrid(result.width, result.height) // D-059: does a detected object move against what is beside it?
        attached.onFrame(result.flow, result.ego.h.takeIf { it.size == 9 }?.toDoubleArray(), result.width, result.height)
        result.prevTimestampNs = prevTs
        pendingBridge?.let { b -> result.bridge = b; result.bridgeFrom = pendingBridgeFrom; pendingBridge = null }
        stats.add(result)
        swap(f, lens, hFov)
        latest = result
        return result
    }

    /**
     * This frame's epipole from the ego-motion features; without one, the last one moved into this frame by the
     * camera homography, for up to [MotionConfig.epipoleHoldFrames] frames (the heading of a walk changes slowly).
     */
    private fun updateEpipole(e: EgoMotionEstimator.Estimate, h: DoubleArray, timer: StageTimer, g: DoubleArray?, walking: Boolean): Epipole? {
        if (!cfg.parallaxFilter) return null
        // Last frame's reported movers, moved into this frame, are left out of the epipole.
        val movers = latest?.blobs.orEmpty().filter { it.missed == 0 }.map { b ->
            val (x0, y0) = BlobAssociator.apply(h, b.x, b.y); val (x1, y1) = BlobAssociator.apply(h, b.x + b.w, b.y + b.h)
            doubleArrayOf(minOf(x0, x1) - b.w * 0.25, minOf(y0, y1) - b.h * 0.25, maxOf(x0, x1) + b.w * 0.25, maxOf(y0, y1) + b.h * 0.25)
        }
        val hint = epipole?.e?.let { m -> DoubleArray(3) { r -> h[3 * r] * m[0] + h[3 * r + 1] * m[1] + h[3 * r + 2] * m[2] } }
        val fresh = if (e.method == EgoMethod.HOMOGRAPHY) epipoles.update(prev, e.src, h, curr, movers, hint, timer, g, walking) else { epipoles.reset(); null }
        val w = curr.cols(); val hh = curr.rows()
        epipoleFresh = fresh
        if (fresh != null) { epipole = fresh; epipoleAge = 0; return fresh }
        val old = epipole ?: return null
        if (++epipoleAge > cfg.epipoleHoldFrames) { epipole = null; return null }
        val m = old.e; val moved = Epipole.normalise(DoubleArray(3) { r -> h[3 * r] * m[0] + h[3 * r + 1] * m[1] + h[3 * r + 2] * m[2] })
        // The inliers stay where they were measured: their spread is what matters for supportsWithout.
        return Epipole(moved, old.inlierX, old.inlierY, old.parallaxFeatures, old.medianParallaxPx, cfg, w, hh).also { epipole = it }
    }

    /**
     * Confirmed blobs that parallax explains: while the camera translates, a static thing moves along the line through
     * the epipole; only motion ACROSS it (summed with sign over the track's last frames) shows a mover. The epipole must
     * also be supported by features outside the blob, so a big mover can't make its own "epipole".
     */
    private fun parallaxExplained(tracks: List<Blob>, confirmed: List<Blob>, ep: Epipole?): List<Blob> {
        if (ep == null) { across.clear(); return emptyList() }
        val live = tracks.mapTo(HashSet()) { it.id }
        across.keys.retainAll(live)
        for (b in tracks) if (b.missed == 0) {
            val q = across.getOrPut(b.id) { ArrayDeque() }
            q.addLast(doubleArrayOf(ep.acrossSigned(b.cx, b.cy, b.flowDx, b.flowDy), kotlin.math.hypot(b.flowDx, b.flowDy)))
            while (q.size > cfg.parallaxFrames) q.removeFirst()
        }
        return confirmed.filter { b ->
            val q = across[b.id] ?: return@filter false
            val sum = q.sumOf { it[0] }; val path = q.sumOf { it[1] }
            kotlin.math.abs(sum) <= cfg.parallaxAcrossPx + cfg.parallaxAcrossFraction * path && ep.supportsWithout(b.x, b.y, b.x + b.w, b.y + b.h)
        }
    }

    /** Share of a blob's box (work px, at least 1 px) inside the parallax zone. */
    private fun zoneShare(zone: ByteArray, w: Int, h: Int, b: RawBlob): Double {
        val x0 = b.x.toInt().coerceIn(0, w - 1); val y0 = b.y.toInt().coerceIn(0, h - 1)
        val x1 = kotlin.math.ceil(b.x + b.w).toInt().coerceIn(x0 + 1, w); val y1 = kotlin.math.ceil(b.y + b.h).toInt().coerceIn(y0 + 1, h)
        var n = 0; var inZone = 0
        for (y in y0 until y1) for (x in x0 until x1) { n++; if (zone[y * w + x].toInt() != 0) inZone++ }
        return inZone.toDouble() / n
    }

    private fun clearBox(mask: ByteArray, w: Int, h: Int, b: Blob) {
        val x0 = maxOf(0, b.x.toInt()); val y0 = maxOf(0, b.y.toInt())
        val x1 = minOf(w - 1, kotlin.math.ceil(b.x + b.w).toInt()); val y1 = minOf(h - 1, kotlin.math.ceil(b.y + b.h).toInt())
        for (y in y0..y1) for (x in x0..x1) mask[y * w + x] = 0
    }

    /** [m] itself if it is at most [maxW] wide, else resized into [out] (area averaging). */
    private fun resized(m: Mat, maxW: Int, out: Mat): Mat {
        if (m.cols() <= maxW) return m
        Imgproc.resize(m, out, Size(maxW.toDouble(), Math.round(m.rows().toDouble() * maxW / m.cols()).toDouble()), 0.0, 0.0, Imgproc.INTER_AREA)
        return out
    }

    /**
     * D-048: a zoom step on the same lens scales the image about its centre without changing any distance, like the
     * camera's rotation. The gyro's homography (the prior for the camera motion, and what the tracker compensates sizes
     * with) gets it too: H = S·H_R, S = scale by zoom / previous zoom about the centre. Otherwise a zoom-in reads as
     * every object approaching and the Phase 5 distance follows it.
     */
    private fun withZoom(h: Mat, zoom: Float?) {
        val z0 = prevZoom ?: return; val z1 = zoom ?: return
        if (z0 <= 0f || abs(z1 / z0 - 1f) < 1e-3f) return
        val a = DoubleArray(9); h.get(0, 0, a)
        h.put(0, 0, *scaleAboutCentre(a, (z1 / z0).toDouble(), curr.cols(), curr.rows()))
    }

    private fun swap(f: Frame, lens: String?, hFov: Double?) {
        val t = prev; prev = curr; curr = t
        // a frame whose capture result lacks a key keeps the last known value (a missing zoom is no zoom step)
        prevTs = f.timestampNs; prevMid = f.midExposureNs; prevLens = lens ?: prevLens; prevZoom = f.meta?.zoomRatio ?: prevZoom; prevHFov = hFov
    }

    /**
     * Phase 6 task 3 (D-049): previous frame (old lens) → [f] (new lens). Both views are centred pinhole views of the
     * same scene: K₁·R·K₀⁻¹ = S·(K₀·R·K₀⁻¹), S the focal-length ratio f₁/f₀ = tan(hFOV₀/2) / tan(hFOV₁/2) about the centre
     * (same frame width), R the gyro's rotation over the gap (identity without a gyro). The lenses' small offset from
     * each other (parallax of a ~1 cm baseline) is left out. A zoom step on the same lens is the same with S = z₁/z₀
     * ([zoomScale]) when the fields of view are not known. Null without both fields of view (or the zoom scale).
     */
    private fun bridge(f: Frame, hFov1: Double?, zoomScale: Double?): DoubleArray? {
        val fov0 = prevHFov; val fov1 = hFov1
        val s = if (fov0 != null && fov1 != null) kotlin.math.tan(Math.toRadians(fov0) / 2) / kotlin.math.tan(Math.toRadians(fov1) / 2)
            else zoomScale ?: return null
        val a = gyro?.let { g ->
            val theta = g(prevMid + cfg.gyroTimeOffsetNs, f.midExposureNs + cfg.gyroTimeOffsetNs) ?: return@let null
            val m = gyroAxes.homography(theta, Intrinsics.fromHfov(curr.cols(), curr.rows(), fov0 ?: return@let null))
            DoubleArray(9).also { m.get(0, 0, it); m.release() }
        } ?: doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0)
        return scaleAboutCentre(a, s, curr.cols(), curr.rows())
    }

    /** The residual flow of this frame ([arrows] just read it) at every [MotionResult.FLOW_STEP]-th pixel and row. */
    private fun flowGrid(w: Int, h: Int): FloatArray {
        val st = MotionResult.FLOW_STEP; val gw = w / st; val gh = h / st
        val out = FloatArray(2 * gw * gh)
        var k = 0
        for (y in 0 until gh) { var i = y * st * w; for (x in 0 until gw) { out[k++] = rx[i]; out[k++] = ry[i]; i += st } }
        return out
    }

    /** Residual vectors on a grid inside the motion mask (x, y, dx, dy). */
    private fun arrows(mask: ByteArray, w: Int, h: Int): FloatArray {
        val step = cfg.arrowStepPx
        if (rx.size != w * h) { rx = FloatArray(w * h); ry = FloatArray(w * h) } // reused: 2 × 300 KB per frame otherwise
        residual.rx.get(0, 0, rx); residual.ry.get(0, 0, ry)
        var n = 0
        for (pass in 0..1) { // count, then fill (no boxed floats)
            val out = if (pass == 1) FloatArray(4 * n) else null
            var k = 0
            var y = step / 2
            while (y < h) {
                var x = step / 2
                while (x < w) {
                    val i = y * w + x
                    if (mask[i].toInt() != 0) {
                        if (out == null) n++ else { out[k++] = x.toFloat(); out[k++] = y.toFloat(); out[k++] = rx[i]; out[k++] = ry[i] }
                    }
                    x += step
                }
                y += step
            }
            if (out != null) return out
        }
        return FloatArray(0)
    }

    companion object {
        const val MIN_SIDE = 32
        private val IDENTITY = doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0)

        /**
         * Device gyro → camera rotation for the POCO F7 Ultra back cameras (sensor orientation 90): camera x = device y,
         * camera y = device x, camera z = device z. Measured on Mark's clip (D-033): median corner error 0.99 px vs 2.84 px
         * uncompensated on the 111 frame pairs with clear rotation; the next-best mapping gave 1.66 px.
         */
        val DEFAULT_GYRO_AXES = listOf(2, 1, 3)

        /** S·[a]: S scales by [s] about the frame centre ((w − 1)/2, (h − 1)/2, pixel-index coordinates like the intrinsics). */
        fun scaleAboutCentre(a: DoubleArray, s: Double, w: Int, h: Int): DoubleArray {
            val cx = (w - 1) / 2.0; val cy = (h - 1) / 2.0
            val r = a.copyOf()
            for (j in 0 until 3) { r[j] = s * a[j] + cx * (1 - s) * a[6 + j]; r[3 + j] = s * a[3 + j] + cy * (1 - s) * a[6 + j] }
            return r
        }

        /** [a]·[b], row-major 3×3. */
        fun mul3(a: DoubleArray, b: DoubleArray) = DoubleArray(9) { k -> val i = k / 3; val j = k % 3; a[3 * i] * b[j] + a[3 * i + 1] * b[3 + j] + a[3 * i + 2] * b[6 + j] }
    }
}

/** Per-stage timing and outcome counters over a session (bounded). */
class StageStats(private val keep: Int = 1800) {
    private val stages = LinkedHashMap<String, ArrayDeque<Double>>()
    private val methods = LinkedHashMap<String, Int>()
    private val blobCounts = ArrayDeque<Double>()
    private val hiddenCounts = ArrayDeque<Double>()
    private val regionCounts = ArrayDeque<Double>()
    var frames = 0L; private set
    private var epipoleFrames = 0L
    private var walkingFrames = 0L
    private var epipoleGyroFrames = 0L

    @Synchronized fun add(r: MotionResult) {
        frames++
        for ((k, v) in r.stageMs) stages.getOrPut(k) { ArrayDeque() }.let { q -> q.addLast(v); if (q.size > keep) q.removeFirst() }
        methods.merge(r.ego.method.name, 1, Int::plus)
        blobCounts.addLast(r.blobs.size.toDouble()); if (blobCounts.size > keep) blobCounts.removeFirst()
        hiddenCounts.addLast(r.parallaxHidden.size.toDouble()); if (hiddenCounts.size > keep) hiddenCounts.removeFirst()
        regionCounts.addLast(r.changeRegions.toDouble()); if (regionCounts.size > keep) regionCounts.removeFirst()
        if (r.walking == true) walkingFrames++
        if (r.epipoleGyro) epipoleGyroFrames++
        if (r.epipole != null) epipoleFrames++
    }

    @Synchronized fun summary(): MotionSummary = MotionSummary(
        frames = frames,
        egoMethods = LinkedHashMap(methods),
        blobsPerFrame = SummaryStat.of(blobCounts.toList()),
        stageMs = stages.mapValues { SummaryStat.of(it.value.toList()) },
        epipoleFrames = epipoleFrames,
        parallaxHiddenPerFrame = SummaryStat.of(hiddenCounts.toList()),
        changeRegionsPerFrame = SummaryStat.of(regionCounts.toList()),
        walkingFrames = walkingFrames,
        epipoleGyroFrames = epipoleGyroFrames,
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
    /** Frames with an epipole, i.e. the camera translating enough to see parallax (D-040). */
    val epipoleFrames: Long = 0,
    /** Confirmed blobs hidden per frame because parallax explains their motion (D-040). */
    val parallaxHiddenPerFrame: SummaryStat? = null,
    /** Change regions found per frame before merging (D-043): how noisy the change stage is. */
    val changeRegionsPerFrame: SummaryStat? = null,
    /** Frames the accelerometer showed steps (D-043); 0 without an accelerometer. */
    val walkingFrames: Long = 0,
    /** Fresh epipoles found with the gyro's rotation (D-043) rather than a fitted homography. */
    val epipoleGyroFrames: Long = 0,
)
