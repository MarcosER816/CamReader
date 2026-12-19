package com.motionscout.motion

import com.motionscout.pipeline.FpsMeter
import com.motionscout.pipeline.Frame
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Runs a [MotionEngine] on its own thread, always on the newest frame: the camera's analysis thread only hands frames
 * over (no waiting), and frames that arrive while the engine is busy are skipped (counted). So motion analysis can never
 * slow the camera pipeline, and its own rate ([fps]) is what the "analysis ≥ 20 FPS" device check reads.
 */
class MotionWorker(private val engine: MotionEngine, private val onResult: (MotionResult) -> Unit = {}) {
    private val executor: ExecutorService = Executors.newSingleThreadExecutor { r -> Thread(r, "motion").apply { priority = Thread.NORM_PRIORITY + 1 } }
    private val pending = AtomicReference<Frame?>(null)
    private val scheduled = AtomicBoolean(false)
    private val meter = FpsMeter()
    @Volatile var latest: MotionResult? = null; private set
    @Volatile var skipped: Long = 0; private set
    @Volatile var processed: Long = 0; private set
    @Volatile var errors: Long = 0; private set
    @Volatile var lastError: String? = null; private set
    @Volatile private var fpsNow = 0.0

    /** Called on the analysis thread; returns at once. */
    fun submit(f: Frame) {
        if (pending.getAndSet(f) != null) skipped++
        if (scheduled.compareAndSet(false, true)) executor.execute(::drain)
    }

    private fun drain() {
        while (true) {
            val f = pending.getAndSet(null)
            if (f == null) {
                scheduled.set(false)
                // A frame may have arrived between the read and the flag reset.
                if (pending.get() != null && scheduled.compareAndSet(false, true)) continue
                return
            }
            try {
                val r = engine.process(f)
                processed++
                meter.tick(System.nanoTime()); fpsNow = meter.fps()
                if (r != null) { latest = r; onResult(r) }
            } catch (e: Throwable) {
                errors++; lastError = "${e.javaClass.simpleName}: ${e.message}"
            }
        }
    }

    /** Frames analysed per second (last second). */
    fun fps(): Double = fpsNow

    /** "cpu" or "gpu: <renderer>" (D-037). */
    val changeBackend: String get() = engine.changeBackend
    val changeError: String? get() = engine.changeError

    fun summary(): MotionSummary = engine.stats.summary().copy(changeBackend = engine.changeBackend, changeError = engine.changeError)

    fun shutdown() { executor.shutdownNow(); engine.close() }
}
