package com.motionscout.track

import com.motionscout.motion.BlobAssociator
import kotlinx.serialization.Serializable
import java.util.Random
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * D-055 (Mark, 2026-12-21: "It loses the object or person when it stops moving … too much noise … it detects too much
 * and don't maintain the box"): synthetic scenes for the "has really moved" gate and the appearance hold. The motion
 * stage's boxes are given, and exist only while the object moves (as in the app: a stopped thing makes no motion).
 * The JVM proof (TrackHoldTest) and the probe's on-device tracker check run this same code.
 */
object HoldScenarios {
    const val W = 320
    const val H = 240
    internal const val DT_NS = 33_333_333L
    internal const val OW = 24
    internal const val OH = 48

    /** Smooth random texture (sum of random blobs), values 40..215. */
    private fun texture(tw: Int, th: Int, seed: Long, blobs: Int): FloatArray {
        val r = Random(seed)
        val v = FloatArray(tw * th) { 128f }
        repeat(blobs) {
            val cx = r.nextDouble() * tw; val cy = r.nextDouble() * th
            val rad = 2.0 + r.nextDouble() * max(3.0, min(tw, th) / 4.0)
            val a = (r.nextDouble() - 0.5) * 90
            val x0 = max(0, (cx - 2 * rad).toInt()); val x1 = min(tw - 1, (cx + 2 * rad).toInt())
            val y0 = max(0, (cy - 2 * rad).toInt()); val y1 = min(th - 1, (cy + 2 * rad).toInt())
            for (y in y0..y1) for (x in x0..x1) {
                val d2 = ((x - cx) * (x - cx) + (y - cy) * (y - cy)) / (rad * rad)
                v[y * tw + x] += (a * exp(-d2)).toFloat()
            }
        }
        for (i in v.indices) v[i] = v[i].coerceIn(40f, 215f)
        return v
    }

    private val background by lazy { texture(W + 200, H, 1L, 400) }
    private val objectTex by lazy { texture(OW, OH, 2L, 25) }
    /** The same person turned round: another look (D-057, [DetectorScenarios]). */
    internal val turnedTex by lazy { texture(OW, OH, 77L, 25) }

    /** The frame: background shifted by [pan] px (the camera turned), the object (if any) at image ([ox], [oy]) top-left, pixel noise. */
    internal fun frame(ox: Double?, oy: Double, pan: Int, noise: Random, tex: FloatArray = objectTex): ByteArray {
        val img = ByteArray(W * H)
        for (y in 0 until H) for (x in 0 until W) {
            var v = background[y * (W + 200) + (x + pan + 100).coerceIn(0, W + 199)]
            if (ox != null) {
                val u = x - ox; val t = y - oy
                if (u >= 0 && u < OW && t >= 0 && t < OH) v = tex[t.toInt() * OW + u.toInt()]
            }
            img[y * W + x] = (v + noise.nextGaussian() * 2).roundToInt().coerceIn(0, 255).toByte()
        }
        return img
    }

    internal fun mask(ox: Double?, oy: Double): ByteArray {
        val m = ByteArray(W * H)
        if (ox == null) return m
        for (y in oy.toInt() until oy.toInt() + OH) for (x in ox.toInt() until ox.toInt() + OW)
            if (x in 0 until W && y in 0 until H) m[y * W + x] = -1
        return m
    }

    @Serializable
    data class StopAndGo(val stopFrames: Int, val pan: Int, val ids: Int, val stopFramesOnIt: Int, val stopFramesShown: Int)

    /**
     * A person (24 × 48 px, own texture) walks right at 3 px/frame for 40 frames, stands still for [stopFrames] (no
     * motion boxes at all), then walks on for 40. Camera still, or turning [pan] px/frame. Counts the ids shown, and the
     * stop frames with a shown, seen box on the person at IoU ≥ 0.7.
     */
    fun stopAndGo(cfg: TrackerConfig, stopFrames: Int = 90, pan: Int = 0): StopAndGo {
        val t = ObjectTracker(cfg)
        val noise = Random(3L)
        val ids = HashSet<Int>()
        var onIt = 0; var shownStop = 0
        var x = 60.0; val y = 100.0
        val walk1 = 40; val total = walk1 + stopFrames + 40
        for (f in 0 until total) {
            val moving = f < walk1 || f >= walk1 + stopFrames
            if (moving && f > 0) x += 3.0
            val ix = x - pan * f // image coordinates: the world shifts left as the camera turns right
            val img = frame(ix, y, pan * f, noise)
            val obs = if (moving) listOf(Observation(ix + 0.5, y - 0.5, OW.toDouble(), OH.toDouble())) else emptyList()
            val hm = if (pan != 0 && f > 0) doubleArrayOf(1.0, 0.0, -pan.toDouble(), 0.0, 1.0, 0.0, 0.0, 0.0, 1.0) else null
            val out = t.update(obs, hm, f * DT_NS, W, H, image = img, mask = if (moving) mask(ix, y) else ByteArray(W * H))
            val shown = out.tracks.filter { it.state != TrackState.TENTATIVE }
            shown.forEach { ids += it.id }
            if (!moving) {
                val s = shown.filter { it.seen }
                if (s.isNotEmpty()) shownStop++
                if (s.any { BlobAssociator.iou(ix, y, OW.toDouble(), OH.toDouble(), doubleArrayOf(it.x, it.y, it.w, it.h)) >= 0.7 }) onIt++
            }
        }
        return StopAndGo(stopFrames, pan, ids.size, onIt, shownStop)
    }

    /**
     * The person walks 40 frames, stands until frame 70, then is gone from the image with no motion box (walked out while
     * the motion was missed). The last frame a shown box was seen (should be 69: held while there, not after).
     */
    fun goneAfterStop(cfg: TrackerConfig): Int {
        val t = ObjectTracker(cfg)
        var x = 60.0; val y = 100.0
        var lastSeen = -1
        for (f in 0 until 140) {
            if (f in 1 until 40) x += 3.0
            val img = frame(if (f < 70) x else null, y, 0, Random(f.toLong()))
            val obs = if (f < 40) listOf(Observation(x, y, OW.toDouble(), OH.toDouble())) else emptyList()
            val out = t.update(obs, null, f * DT_NS, W, H, image = img, mask = if (f < 40) mask(x, y) else ByteArray(W * H))
            if (out.tracks.any { it.seen && it.state != TrackState.TENTATIVE }) lastSeen = f
        }
        return lastSeen
    }

    @Serializable
    data class OverBackground(val lookPassed: Long, val lookFailed: Long, val heldFrames: Long)

    /** A box that wanders over static background (a flicker, a shadow edge) for 40 frames, then stops: never held. */
    fun boxOverBackground(cfg: TrackerConfig): OverBackground {
        val t = ObjectTracker(cfg)
        var x = 60.0
        for (f in 0 until 80) {
            val img = frame(null, 0.0, 0, Random(f.toLong()))
            val moving = f < 40
            if (moving) x += 3.0
            val obs = if (moving) listOf(Observation(x, 100.0, OW.toDouble(), OH.toDouble())) else emptyList()
            t.update(obs, null, f * DT_NS, W, H, image = img, mask = if (moving) mask(x, 100.0) else ByteArray(W * H))
        }
        return OverBackground(t.stats.lookPassed, t.stats.lookFailed, t.stats.heldFrames)
    }

    /**
     * Noise: 6 spots (6–26 px) whose boxes pop up and jitter in place (σ 1.5 px, size σ 10 % per side) for 300 frames,
     * each off one third of the time. The number of ids ever shown.
     */
    fun jitter(cfg: TrackerConfig): Int {
        val t = ObjectTracker(cfg)
        val r = Random(5L)
        val spots = List(6) { doubleArrayOf(30.0 + r.nextDouble() * 260, 30.0 + r.nextDouble() * 180, 6.0 + r.nextDouble() * 20) }
        val ids = HashSet<Int>()
        for (f in 0 until 300) {
            val obs = spots.filterIndexed { i, _ -> ((f / 10 + i) % 3) != 0 && r.nextDouble() < 0.9 }.map { s ->
                Observation(s[0] + r.nextGaussian() * 1.5, s[1] + r.nextGaussian() * 1.5, s[2] * (1 + 0.1 * r.nextGaussian()), s[2] * (1 + 0.1 * r.nextGaussian()))
            }
            t.update(obs, null, f * DT_NS, W, H).tracks.filter { it.state != TrackState.TENTATIVE }.forEach { ids += it.id }
        }
        return ids.size
    }

    /** A real mover (24 × 48 at 3 px/frame, boxes every frame): the first frame it is shown. */
    fun firstShown(cfg: TrackerConfig): Int {
        val t = ObjectTracker(cfg)
        for (f in 0 until 30) {
            val out = t.update(listOf(Observation(60.0 + 3.0 * f, 100.0, OW.toDouble(), OH.toDouble())), null, f * DT_NS, W, H)
            if (out.tracks.any { it.state != TrackState.TENTATIVE }) return f
        }
        return -1
    }

    @Serializable
    data class Result(
        val still: StopAndGo, val pan: StopAndGo, val withoutHold: StopAndGo, val lastSeenAfterGone: Int,
        val overBackground: OverBackground, val noiseShownBefore: Int, val noiseShownAfter: Int, val moverFirstShown: Int,
        val allPass: Boolean,
    )

    /** All of them, with the shipped config; pass/fail by the same thresholds as the JVM proof. */
    fun run(cfg: TrackerConfig = TrackerConfig()): Result {
        val still = stopAndGo(cfg)
        val pan = stopAndGo(cfg, stopFrames = 60, pan = 1)
        val off = stopAndGo(cfg.copy(hold = false))
        val gone = goneAfterStop(cfg)
        val bg = boxOverBackground(cfg)
        val before = jitter(cfg.copy(verify = false, hold = false))
        val after = jitter(cfg)
        val first = firstShown(cfg)
        return Result(still, pan, off, gone, bg, before, after, first, passes(still, pan, off, gone, bg, before, after, first))
    }

    fun passes(still: StopAndGo, pan: StopAndGo, off: StopAndGo, gone: Int, bg: OverBackground, before: Int, after: Int, first: Int) =
        still.ids == 1 && still.stopFramesOnIt >= 0.95 * still.stopFrames &&
            pan.ids == 1 && pan.stopFramesOnIt >= 0.95 * pan.stopFrames &&
            off.stopFramesOnIt == 0 && off.ids >= 2 &&
            gone in 69..70 &&
            bg.heldFrames == 0L && bg.lookFailed > 0 &&
            before > 0 && after == 0 &&
            first in 2..10
}
