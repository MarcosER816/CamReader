package com.motionscout.gallery

import com.motionscout.detect.TrackLabel
import com.motionscout.pipeline.Frame
import com.motionscout.track.TrackState
import com.motionscout.track.TrackedMotion
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean

/** One crop → one embedding (LiteRT on the phone; recorded embeddings in the replay test). */
fun interface CropEmbedder {
    /**
     * [box] = x0, y0, x1, y1 in [frame]'s pixels (sensor orientation). The crop is the box + 10 % per side, turned
     * upright with the frame's rotation, stretched to the model's input (models/embed_study.py `crop_input`).
     */
    fun embed(frame: Frame, box: DoubleArray): FloatArray?
}

/**
 * Phase 7 (D-050) on the live and replay paths: each tracked frame → [SeenGallery.onFrame] (camera motion, linked
 * tracks), then the tracks that want a crop are embedded on [executor] (one job at a time; frames that arrive while it
 * runs embed nothing) and handed back to the gallery, which checks them. [executor] null: inline (tests).
 */
class GalleryStage(val gallery: SeenGallery, private val embedder: CropEmbedder?, private val executor: Executor? = null) {
    private val frames = ArrayDeque<Frame>()
    private val busy = AtomicBoolean(false)
    private var frameNo = 0L
    @Volatile var busyFrames = 0L; private set

    /** Frame bus subscriber: keeps the last few frames for the crops. */
    fun onFrame(f: Frame) = synchronized(frames) {
        frames.addLast(f)
        while (frames.size > KEEP_FRAMES) frames.removeFirst()
    }

    private fun frameAt(ts: Long): Frame? = synchronized(frames) { frames.lastOrNull { it.timestampNs == ts } }

    /** Motion thread, after tracking (and the labels of this frame). Returns at once when the embedder is busy. */
    fun onTracks(tm: TrackedMotion, labels: Map<Int, TrackLabel>) {
        val r = tm.motion
        val tracks = tm.tracks.tracks.filter { it.state != TrackState.TENTATIVE }
            .map { GalleryTrack(it.id, labels[it.id]?.cls, it.x, it.y, it.w, it.h, it.vx, it.vy, it.seen, it.lostFrames) }
        val n = frameNo++
        val want = gallery.onFrame(tracks, tm.camera, tm.restarted, r.width, r.height, r.timestampNs, n)
        val emb = embedder ?: return
        if (want.isEmpty()) return
        val f = frameAt(r.timestampNs) ?: return
        if (!busy.compareAndSet(false, true)) { busyFrames++; return }
        val scale = f.width.toDouble() / r.width
        val task = Runnable {
            try {
                for (t in want) {
                    val t0 = System.nanoTime()
                    val v = try { emb.embed(f, doubleArrayOf(t.x * scale, t.y * scale, (t.x + t.w) * scale, (t.y + t.h) * scale)) }
                        catch (e: Throwable) { gallery.lastError = "embed: ${e.javaClass.simpleName}: ${e.message}"; null }
                    if (v != null) gallery.addEmbedding(t, v, r.width, r.timestampNs, n, (System.nanoTime() - t0) / 1e6)
                }
            } finally { busy.set(false) }
        }
        // Review: after shutdown the executor refuses work; an in-flight frame must not throw on the motion thread.
        try { executor?.execute(task) ?: task.run() } catch (e: java.util.concurrent.RejectedExecutionException) { busy.set(false) }
    }

    /** Auto-capture saved [job]: the gallery's new entry (its place and time are those of the job's frame). */
    fun onCaptured(job: com.motionscout.capture.CaptureJob): Seen {
        val t = job.track
        return gallery.onCaptured(GalleryTrack(t.id, job.label?.cls, t.x, t.y, t.w, t.h, t.vx, t.vy, t.seen), job.frame.tracks.width, job.frame.tracks.timestampNs)
    }

    /** D-060: [t] is in the photo of [job] too (a rider's bicycle): it needs no photo of its own later. */
    fun onCapturedWith(job: com.motionscout.capture.CaptureJob, t: com.motionscout.track.TrackOut): Seen =
        gallery.onCaptured(GalleryTrack(t.id, job.frame.labels[t.id]?.cls, t.x, t.y, t.w, t.h, t.vx, t.vy, t.seen), job.frame.tracks.width, job.frame.tracks.timestampNs)

    companion object { const val KEEP_FRAMES = 4 }
}
