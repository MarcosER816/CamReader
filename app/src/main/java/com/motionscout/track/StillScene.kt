package com.motionscout.track

import com.motionscout.motion.BlobAssociator
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** Settings of [StillScene]. Work px (320×240) and grey levels. */
data class StillConfig(
    val enabled: Boolean = true,
    /** The camera stands while the picture is at most this far (px, its corners) from where the scene was learned; further: the scene is learned anew. */
    val maxShiftPx: Double = 24.0,
    /** At most this far (px), and no more than [firmChanged] of what is beside the followed things different, since the scene was learned [minAge] frames ago or more: the camera does not travel, whatever the flow says ([StillScene.firm]). */
    val firmPx: Double = 2.0,
    val firmChanged: Double = 0.2,
    /** ... and went at most this far in this frame. */
    val maxStepPx: Double = 1.5,
    /** Frames the scene has to be known before it is believed. */
    val minAge: Int = 15,
    /** A pixel is not the scene when it differs from it by this many grey levels, plus [noiseGain] times its usual difference, plus [edgePx] px of the scene's own edges (the camera's motion is not known better). */
    val minDiff: Double = 9.0,
    val noiseGain: Double = 3.0,
    val edgePx: Double = 0.35,
    /** Weight of the difference in colour (U and V together) against that in grey. */
    val chroma: Double = 1.0,
    /** What stays the same for this many frames where nothing is followed is part of the scene. */
    val absorbFrames: Int = 45,
    /** More of the picture than this differs: the light changed or the camera was moved; learned anew. */
    val maxChanged: Double = 0.5,
    /** D-066: the scene is kept while the camera is zoomed in on something for at most this many frames. */
    val asideFrames: Int = 300,
)

/**
 * D-064 (Mark, 2026-12-22: "detect an object 99 % of the time if the camera isn't moving … and follow it 99.9 % of the
 * time"): what the scene looks like without the things that move in it, learned while the camera stands (a tripod, a
 * window sill, or a hand held still: the picture is moved back by the camera's motion). Where something that came or
 * moved is now, the picture differs from it, also when the detector does not find the thing and when it has stopped.
 * Things that stood there from the start are part of the scene. Pure Kotlin; one motion thread.
 */
class StillScene(val cfg: StillConfig = StillConfig()) {
    /** One frame against the scene: [mask] 1 where it differs, in the scene's own coordinates; [toScene]: current picture → scene (null: the same). */
    class View(private val mask: ByteArray, private val w: Int, private val h: Int, private val toScene: DoubleArray?, val age: Int) {
        /**
         * Share of the box ([x], [y], [bw], [bh], current picture) that differs from the scene, of its part not covered by
         * [others] (x, y, w, h); null when less than [least] of the box is left or in the picture.
         */
        fun share(x: Double, y: Double, bw: Double, bh: Double, others: List<DoubleArray> = emptyList(), least: Double = 0.35): Double? {
            val nx = (bw * 2).toInt().coerceIn(4, 24); val ny = (bh * 2).toInt().coerceIn(6, 32); var n = 0; var on = 0
            for (j in 0 until ny) for (i in 0 until nx) {
                val px = x + (i + 0.5) / nx * bw; val py = y + (j + 0.5) / ny * bh
                if (px < 0 || py < 0 || px >= w || py >= h || others.any { px >= it[0] && px <= it[0] + it[2] && py >= it[1] && py <= it[1] + it[3] }) continue
                val v = at(px, py); if (v < 0) continue
                n++; on += v
            }
            return if (n < least * nx * ny || n < 4) null else on.toDouble() / n
        }

        /**
         * The middle of what differs from the scene in and a little around ([margin]) the box, of its part not covered by [others], as
         * the distance from the box's centre in its widths and heights; null when that is less than [least] of the box.
         */
        fun middle(x: Double, y: Double, bw: Double, bh: Double, others: List<DoubleArray> = emptyList(), margin: Double = 0.15, least: Double = 0.1): DoubleArray? {
            val nx = (bw * 2).toInt().coerceIn(6, 24); val ny = (bh * 2).toInt().coerceIn(8, 32); var on = 0; var sx = 0.0; var sy = 0.0
            for (j in 0 until ny) for (i in 0 until nx) {
                val fx = ((i + 0.5) / nx - 0.5) * (1 + 2 * margin); val fy = ((j + 0.5) / ny - 0.5) * (1 + 2 * margin); val px = x + (0.5 + fx) * bw; val py = y + (0.5 + fy) * bh
                if (px < 0 || py < 0 || px >= w || py >= h || others.any { px >= it[0] && px <= it[0] + it[2] && py >= it[1] && py <= it[1] + it[3] }) continue
                if (at(px, py) == 1) { on++; sx += fx; sy += fy }
            }
            return if (on < least * nx * ny) null else doubleArrayOf(sx / on, sy / on)
        }

        /** 1: differs from the scene, 0: is the scene, -1: not known. */
        fun at(px: Double, py: Double): Int {
            var u = px; var v = py
            if (toScene != null) { val p = BlobAssociator.apply(toScene, px, py); u = p.first; v = p.second }
            val i = u.toInt(); val j = v.toInt()
            return if (u < 0 || v < 0 || i >= w || j >= h) -1 else mask[j * w + i].toInt()
        }
    }

    private var w = 0; private var h = 0
    private var bg = FloatArray(0); private var bu = FloatArray(0); private var bv = FloatArray(0)
    private var noise = FloatArray(0); private var cand = FloatArray(0); private var candN = ShortArray(0); private var grad = FloatArray(0)
    /** This frame moved back onto the scene, what of it lies in the picture, and what is not to be learned: kept between frames, so that nothing is allocated. */
    private var nowY = FloatArray(0); private var nowU = FloatArray(0); private var nowV = FloatArray(0); private var inPicture = BooleanArray(0); private var keep = BooleanArray(0)
    /** Scene → current picture. */
    private var toNow: DoubleArray? = null
    private var age = 0
    /** Times the scene was learned anew, and the share of the last frame that differs from it. */
    var restarts = 0; private set
    var changed = 0.0; private set

    /**
     * The camera has not gone anywhere for [StillConfig.minAge] frames or more: the picture still lies where the scene was learned. Surer than
     * the background's flow ([TravelSense]) and the epipole, which big people walking through the picture deceive for a second and more.
     */
    var firm = false; private set

    /** Frames in a row of another view (zoomed in). */
    private var aside = 0

    fun reset() { age = 0; toNow = null; firm = false; aside = 0 }

    /**
     * Next frame: [img] (grey) and [chroma] (U, then V; null: grey only) of [width] × [height] px; [m] moves the last frame's picture to this
     * one (null: it did not move); [stands]: this is the view the scene belongs to (the same zoom); [claimed]: the camera is said to travel, which
     * counts unless the picture is [firm]. [kept]: boxes (x, y, w, h) that are not learned as scene.
     * Null while the camera moves or the scene is not known yet.
     */
    fun onFrame(img: ByteArray?, chroma: ByteArray?, width: Int, height: Int, m: DoubleArray?, stands: Boolean, kept: List<DoubleArray>, claimed: Boolean = false): View? {
        if (!cfg.enabled) return null
        if (img == null || img.size != width * height) { reset(); return null }
        if (!stands) {
            // D-066: zoomed in for a photo: where the scene is goes on being known, for when the camera is back
            if (age == 0 || width != w || height != h || ++aside > cfg.asideFrames) reset() else { firm = false; if (m != null) toNow = toNow?.let { SmallMat.mul(m, it, 3, 3, 3) } ?: m }
            return null
        }
        val back = aside > 0; aside = 0
        if (width != w || height != h) { reset(); w = width; h = height }
        val colour = chroma?.takeIf { it.size == 2 * w * h && cfg.chroma > 0 }
        val before = toNow
        if (age > 0) follow(img, m?.takeIf { shift(it) > STILL_PX }, if (back) 6 else 1)
        val off = toNow?.let(::shift) ?: 0.0; val step = if (back || toNow === before) 0.0 else apart(before, toNow)
        if (age == 0 || off > (if (claimed) cfg.firmPx else cfg.maxShiftPx) || (colour != null) != bu.isNotEmpty()) { learn(img, colour); return null }
        val t = toNow?.takeIf { off > STILL_PX }
        val n = w * h; if (nowY.size != n) { nowY = FloatArray(n); nowU = FloatArray(n); nowV = FloatArray(n); inPicture = BooleanArray(n); keep = BooleanArray(n) }
        val cur = nowY; val known = if (t == null) null else inPicture.also { it.fill(false) }
        val cu = if (colour != null) nowU else null; val cv = if (colour != null) nowV else null
        if (t == null) for (i in 0 until n) { cur[i] = (img[i].toInt() and 255).toFloat(); if (colour != null) { cu!![i] = (colour[i].toInt() and 255).toFloat(); cv!![i] = (colour[n + i].toInt() and 255).toFloat() } }
        else for (y in 0 until h) for (x in 0 until w) {
            val i = y * w + x; val d = t[6] * x + t[7] * y + t[8]; val u = (t[0] * x + t[1] * y + t[2]) / d; val v = (t[3] * x + t[4] * y + t[5]) / d
            if (u < 0 || v < 0 || u > w - 1 || v > h - 1) continue
            known!![i] = true
            val x0 = min(u.toInt(), w - 2); val y0 = min(v.toInt(), h - 2); val fx = (u - x0).toFloat(); val fy = (v - y0).toFloat(); val k = y0 * w + x0
            cur[i] = mix(img, k, fx, fy)
            if (colour != null) { cu!![i] = mix(colour, k, fx, fy); cv!![i] = mix(colour, n + k, fx, fy) }
        }
        // the light of the whole picture (exposure): its median difference
        val g = offset(cur, known)
        val mask = ByteArray(n); var on = 0; var all = 0; var beside = 0; var besideOn = 0
        val edge = (if (t == null) EDGE_STILL else cfg.edgePx).toFloat(); val least = cfg.minDiff.toFloat(); val gain = cfg.noiseGain.toFloat(); val cw = cfg.chroma.toFloat()
        val hold = keep; hold.fill(false); for (b in kept) protect(b, hold)
        for (i in 0 until n) {
            if (known != null && !known[i]) { mask[i] = -1; continue }
            all++; val free = !hold[i]; if (free) beside++
            val c = cur[i] - g; var d = abs(c - bg[i])
            if (cu != null) d += cw * (abs(cu[i] - bu[i]) + abs(cv!![i] - bv[i])) * 0.5f
            if (d > least + gain * noise[i] + edge * grad[i]) {
                mask[i] = 1; on++; if (free) besideOn++
                if (abs(c - cand[i]) <= SAME) { if (candN[i] < Short.MAX_VALUE) candN[i]++; cand[i] += (c - cand[i]) * 0.1f } else { cand[i] = c; candN[i] = 0 }
                if (candN[i] >= cfg.absorbFrames && !hold[i]) { bg[i] = cand[i]; candN[i] = 0; if (cu != null) { bu[i] = cu[i]; bv[i] = cv!![i] } }
            } else {
                candN[i] = 0
                noise[i] += 0.05f * (min(d, 20f) - noise[i])
                bg[i] += LEARN * (c - bg[i]); if (cu != null) { bu[i] += LEARN * (cu[i] - bu[i]); bv[i] += LEARN * (cv!![i] - bv[i]) }
            }
        }
        changed = on.toDouble() / max(1, all); val still = beside > BESIDE * all && besideOn <= cfg.firmChanged * beside
        if (changed > cfg.maxChanged || (claimed || back) && !still) { learn(img, colour); return null }
        if (++age % 10 == 0) edges()
        firm = age >= cfg.minAge && off <= cfg.firmPx && still
        return if (age < cfg.minAge || step > cfg.maxStepPx || claimed && !firm) null else View(mask, w, h, t?.let { SmallMat.inv(it, 3) }, age)
    }

    /**
     * Where the scene is in this picture: with the camera's motion [m] since the last frame, or without it (a camera on a tripod does not
     * move, but its measured motion is never quite nothing and would add up), whichever fits the scene better; then put right by what is
     * left of a shift against the scene itself, so that nothing adds up.
     */
    private fun follow(img: ByteArray, m: DoubleArray?, times: Int = 1) {
        val moved = m?.let { toNow?.let { t -> SmallMat.mul(it, t, 3, 3, 3) } ?: it }
        if (moved == null && toNow == null) return
        toNow = listOf(null, toNow, moved).distinct().minByOrNull { misfit(img, it) - if (it == null) SURE else 0.0 }
        repeat(times) { settle(img) }
    }

    private fun settle(img: ByteArray) {
        val t = toNow ?: return
        // least squares over the scene's edges: which shift (px) explains the difference left?
        var a = 0.0; var b = 0.0; var c = 0.0; var p = 0.0; var q = 0.0
        for (y in 2 until h - 2 step 2) for (x in 2 until w - 2 step 2) {
            val i = y * w + x; if (grad[i] < 6f) continue
            val r = (at(img, t, x, y) ?: continue) - bg[i]; if (abs(r) > 25) continue
            val gx = (bg[i + 1] - bg[i - 1]) / 2.0; val gy = (bg[i + w] - bg[i - w]) / 2.0
            a += gx * gx; b += gx * gy; c += gy * gy; p += gx * r; q += gy * r
        }
        val det = a * c - b * b; if (det < 1e-3 * (a + c) * (a + c) || a + c < 1e3) return
        val dx = ((c * p - b * q) / det).coerceIn(-0.5, 0.5); val dy = ((a * q - b * p) / det).coerceIn(-0.5, 0.5)
        toNow = SmallMat.mul(t, doubleArrayOf(1.0, 0.0, -dx, 0.0, 1.0, -dy, 0.0, 0.0, 1.0), 3, 3, 3)
    }

    private fun misfit(img: ByteArray, t: DoubleArray?): Double {
        var s = 0.0; var n = 0
        for (y in 1 until h - 1 step 3) for (x in 1 until w - 1 step 3) { s += min(abs((at(img, t, x, y) ?: continue) - bg[y * w + x]), 20f); n++ }
        return if (n < w * h / 18) Double.MAX_VALUE else s / n
    }

    /** The picture where scene pixel ([x], [y]) is with [t]; null: outside. */
    private fun at(img: ByteArray, t: DoubleArray?, x: Int, y: Int): Float? {
        if (t == null) return (img[y * w + x].toInt() and 255).toFloat()
        val d = t[6] * x + t[7] * y + t[8]; val u = (t[0] * x + t[1] * y + t[2]) / d; val v = (t[3] * x + t[4] * y + t[5]) / d
        if (u < 0 || v < 0 || u > w - 1 || v > h - 1) return null
        val x0 = min(u.toInt(), w - 2); val y0 = min(v.toInt(), h - 2)
        return mix(img, y0 * w + x0, (u - x0).toFloat(), (v - y0).toFloat())
    }

    private fun mix(p: ByteArray, k: Int, fx: Float, fy: Float): Float {
        val a = (p[k].toInt() and 255) * (1 - fx) + (p[k + 1].toInt() and 255) * fx; val b = (p[k + w].toInt() and 255) * (1 - fx) + (p[k + w + 1].toInt() and 255) * fx
        return a * (1 - fy) + b * fy
    }

    private fun learn(img: ByteArray, colour: ByteArray?) {
        val n = w * h; if (age > 0) restarts++
        // while the camera travels this happens at every frame: the arrays are used again
        if (bg.size != n) { bg = FloatArray(n); noise = FloatArray(n); cand = FloatArray(n); candN = ShortArray(n); grad = FloatArray(n) }
        val c = if (colour == null) 0 else n; if (bu.size != c) { bu = FloatArray(c); bv = FloatArray(c) }
        for (i in 0 until n) bg[i] = (img[i].toInt() and 255).toFloat()
        if (colour != null) for (i in 0 until n) { bu[i] = (colour[i].toInt() and 255).toFloat(); bv[i] = (colour[n + i].toInt() and 255).toFloat() }
        noise.fill(1f); bg.copyInto(cand); candN.fill(0)
        toNow = null; age = 1; firm = false; edges()
    }

    /** Grey levels per px of the learned scene. */
    private fun edges() {
        for (y in 1 until h - 1) for (x in 1 until w - 1) { val i = y * w + x; grad[i] = max(max(abs(bg[i + 1] - bg[i]), abs(bg[i] - bg[i - 1])), max(abs(bg[i + w] - bg[i]), abs(bg[i] - bg[i - w]))) }
    }

    private fun offset(cur: FloatArray, known: BooleanArray?): Float {
        val hist = IntArray(129); var n = 0
        for (i in 0 until w * h step 7) { if (known != null && !known[i]) continue; hist[(cur[i] - bg[i] + 64.5f).toInt().coerceIn(0, 128)]++; n++ }
        var s = 0; for (k in hist.indices) { s += hist[k]; if (2 * s >= n) return (k - 64).toFloat() }
        return 0f
    }

    private fun protect(b: DoubleArray, hold: BooleanArray) {
        val inv = toNow?.let { SmallMat.inv(it, 3) }
        val (cx, cy) = if (inv == null) (b[0] + b[2] / 2) to (b[1] + b[3] / 2) else BlobAssociator.apply(inv, b[0] + b[2] / 2, b[1] + b[3] / 2)
        val rw = 0.6 * b[2] + 1; val rh = 0.6 * b[3] + 1
        for (y in max(0, (cy - rh).toInt())..min(h - 1, (cy + rh).toInt())) for (x in max(0, (cx - rw).toInt())..min(w - 1, (cx + rw).toInt())) hold[y * w + x] = true
    }

    /** The farthest two ways of moving the picture (null: not at all) put one of its corners apart (px). */
    private fun apart(a: DoubleArray?, b: DoubleArray?): Double {
        var s = 0.0
        for (x in doubleArrayOf(0.0, w.toDouble())) for (y in doubleArrayOf(0.0, h.toDouble())) {
            val p = if (a == null) x to y else BlobAssociator.apply(a, x, y); val q = if (b == null) x to y else BlobAssociator.apply(b, x, y); s = max(s, hypot(p.first - q.first, p.second - q.second))
        }
        return s
    }

    /** The farthest a corner of the picture goes with [m] (px). */
    private fun shift(m: DoubleArray): Double {
        var s = 0.0
        for (x in doubleArrayOf(0.0, w.toDouble())) for (y in doubleArrayOf(0.0, h.toDouble())) { val p = BlobAssociator.apply(m, x, y); s = max(s, hypot(p.first - x, p.second - y)) }
        return s
    }

    private companion object {
        /** Below this (px) the camera did not move: the error of its measured motion. */
        const val STILL_PX = 0.08
        /** Grey levels by which the camera's motion has to fit the scene better than none. */
        const val SURE = 0.05
        const val EDGE_STILL = 0.12
        /** This share of the picture has to be free of followed things to tell whether the camera stands. */
        const val BESIDE = 0.3
        const val LEARN = 0.04f
        /** Grey levels a pixel may differ from frame to frame and still show the same thing. */
        const val SAME = 6f
    }
}
