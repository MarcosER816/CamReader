package com.motionscout.pipeline

import com.motionscout.bundle.BundleManifest
import com.motionscout.bundle.BundleWriter
import java.io.File
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** What a clip stores per frame. */
enum class ClipPreset(val label: String) {
    /**
     * Y plane downscaled 4x (320x240 from 1280x960), gray: ≈ 13–15 MB for 10 s, small enough to send (a 640x480 clip,
     * 52 MB, was too big to upload; D-043).
     */
    SMALL("gray ¼"),

    /** Y plane downscaled 2x (640x480 from the 1280x960 analysis stream; 320x240 from 640x480), gray. */
    COMPACT("gray ½"),

    /** The analysis frame as is (I420 at analysis resolution), lossless. */
    FULL("YUV full");

    fun convert(f: Frame): Frame = when (this) {
        FULL -> f
        COMPACT -> Frame(f.timestampNs, f.width / 2, f.height / 2, PixelFormat.GRAY8,
            PlanePacker.downscale2x(f.luma(), f.width, f.height), f.rotationDegrees, f.meta, f.arrivalNs)
        SMALL -> Frame(f.timestampNs, f.width / 4, f.height / 4, PixelFormat.GRAY8,
            PlanePacker.downscale2x(PlanePacker.downscale2x(f.luma(), f.width, f.height), f.width / 2, f.height / 2), f.rotationDegrees, f.meta, f.arrivalNs)
    }

    /** The next preset for the screen's preset button. */
    fun next(): ClipPreset = entries[(ordinal + 1) % entries.size]
}

/** Result of one recording. */
data class ClipResult(val file: File, val manifest: BundleManifest?, val error: String? = null)

/**
 * Records [durationNs] of bus frames (by sensor timestamp, from the first accepted frame) plus the
 * gyro samples covering them into a [BundleWriter] on its own thread, so the analysis thread only
 * enqueues. If the writer falls behind, frames are dropped and counted (never blocks the camera).
 * Pure JVM; the Android layer only moves the finished file into MediaStore.
 */
class ClipRecorder(
    private val gyro: GyroBuffer,
    private val queueCapacity: Int = 90,
    /** Accelerometer, recorded alongside the gyro (D-043); null: none. */
    private val accel: GyroBuffer? = null,
    /** Capture results can arrive after their image; look the metadata up again at write time. */
    private val metaResolver: (Long) -> FrameMeta? = { null },
) {
    private class Job(
        val file: File, val header: BundleManifest, val preset: ClipPreset, val durationNs: Long,
        val onDone: (ClipResult) -> Unit,
    ) {
        val queue = ArrayBlockingQueue<Any>(1024)
        @Volatile var firstTs: Long? = null
        @Volatile var accepting = true
        val dropped = AtomicInteger(0)
        val enqueued = AtomicInteger(0)
    }

    private object EndOfClip

    /** Accelerometer kept from this long before the first frame, so the walk detector has a full window from the start. */
    private val cfgWalkWindowNs = 2_000_000_000L

    @Volatile private var job: Job? = null
    val isRecording: Boolean get() = job != null

    /** Progress 0..1 of the current recording, by sensor time. */
    @Volatile var progress: Float = 0f; private set

    fun start(file: File, header: BundleManifest, preset: ClipPreset, durationNs: Long, onDone: (ClipResult) -> Unit): Boolean {
        if (job != null) return false
        val j = Job(file, header, preset, durationNs, onDone)
        job = j
        progress = 0f
        Thread({ writeLoop(j) }, "clip-writer").start()
        return true
    }

    /** True while a FULL (colour) clip is being recorded: only then does the camera need to copy the chroma planes. */
    val wantsChroma: Boolean get() = job?.let { it.preset == ClipPreset.FULL && it.accepting } == true

    /** Call from the analysis thread (e.g. as a FrameBus subscriber). */
    fun onFrame(f: Frame) {
        val j = job ?: return
        if (!j.accepting) return
        // A gray frame packed just before a FULL clip started cannot go into a colour clip.
        if (j.preset == ClipPreset.FULL && f.format != PixelFormat.I420) { j.dropped.incrementAndGet(); return }
        val first = j.firstTs ?: f.timestampNs.also { j.firstTs = it }
        if (f.timestampNs - first >= j.durationNs) {
            j.accepting = false
            j.queue.put(EndOfClip)
            progress = 1f
            return
        }
        progress = ((f.timestampNs - first).toFloat() / j.durationNs).coerceIn(0f, 1f)
        if (j.queue.size >= queueCapacity) { j.dropped.incrementAndGet(); return }
        j.queue.put(f)
        j.enqueued.incrementAndGet()
    }

    /** Stop early (e.g. camera closed). The clip keeps what was recorded. */
    fun stop() {
        val j = job ?: return
        if (j.accepting) { j.accepting = false; j.queue.put(EndOfClip) }
    }

    private fun writeLoop(j: Job) {
        var result: ClipResult
        try {
            j.file.outputStream().use { os ->
                BundleWriter(os, j.header).use { w ->
                    var lastMid: Long? = null
                    while (true) {
                        val item = j.queue.poll(30, TimeUnit.SECONDS) ?: break
                        if (item === EndOfClip) break
                        val raw = item as Frame
                        val f = if (raw.meta != null) raw else metaResolver(raw.timestampNs)?.let {
                            Frame(raw.timestampNs, raw.width, raw.height, raw.format, raw.data, raw.rotationDegrees, it, raw.arrivalNs)
                        } ?: raw
                        w.writeFrame(j.preset.convert(f))
                        lastMid = f.midExposureNs
                    }
                    val first = j.firstTs
                    // Gyro covering the clip plus 50 ms either side; wait briefly for late samples.
                    if (lastMid != null) {
                        val deadline = System.nanoTime() + 200_000_000L
                        while (System.nanoTime() < deadline && gyro.range(lastMid + 50_000_000L, Long.MAX_VALUE).isEmpty()) Thread.sleep(10)
                    }
                    val samples = if (first == null || lastMid == null) emptyList() else gyro.range(first - 50_000_000L, lastMid + 50_000_000L)
                    val acc = if (first == null || lastMid == null || accel == null) emptyList() else accel.range(first - cfgWalkWindowNs, lastMid + 50_000_000L)
                    val m = w.finish(samples, droppedFrames = j.dropped.get(), accel = acc)
                    result = ClipResult(j.file, m)
                }
            }
        } catch (e: Throwable) {
            result = ClipResult(j.file, null, "${e.javaClass.simpleName}: ${e.message}")
        }
        job = null
        j.onDone(result)
    }
}
