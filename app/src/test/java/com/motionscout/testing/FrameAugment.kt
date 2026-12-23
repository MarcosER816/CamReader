package com.motionscout.testing

import com.motionscout.pipeline.Frame
import com.motionscout.pipeline.PixelFormat
import kotlin.math.roundToInt
import kotlin.random.Random

/**
 * Deterministic degradations of recorded frames (luma plane), for testing pipeline modules under bad conditions.
 * Same seed → same bytes. I420 chroma is left untouched.
 */
object FrameAugment {
    /** Additive Gaussian noise of standard deviation [sigma] gray levels, clipped to 0..255. */
    fun gaussian(f: Frame, sigma: Double, seed: Int): Frame {
        val rnd = java.util.Random(seed.toLong() * 7919 + f.timestampNs)
        return mapLuma(f) { y, _ -> y + rnd.nextGaussian() * sigma }
    }

    /** Fraction [p] of pixels set to 0 or 255 (dead/hot pixels, transmission errors). */
    fun saltPepper(f: Frame, p: Double, seed: Int): Frame {
        val rnd = Random(seed * 31 + f.timestampNs.hashCode())
        return mapLuma(f) { y, _ -> if (rnd.nextDouble() < p) (if (rnd.nextBoolean()) 255.0 else 0.0) else y.toDouble() }
    }

    /** Exposure/gain change: y' = y * gain + offset (low light: gain < 1). */
    fun gain(f: Frame, gain: Double, offset: Double = 0.0): Frame = mapLuma(f) { y, _ -> y * gain + offset }

    /** Horizontal box blur over 2*radius+1 pixels (panning motion blur). */
    fun motionBlurH(f: Frame, radius: Int): Frame {
        val w = f.width; val h = f.height
        val src = f.luma()
        val out = ByteArray(w * h)
        for (r in 0 until h) {
            val row = r * w
            for (x in 0 until w) {
                var s = 0; var n = 0
                for (k in -radius..radius) { val xx = x + k; if (xx in 0 until w) { s += src[row + xx].toInt() and 0xFF; n++ } }
                out[row + x] = ((s + n / 2) / n).toByte()
            }
        }
        return withLuma(f, out)
    }

    /** Drops each frame with probability [p] and jitters timestamps by up to ±[jitterNs] (keeps them increasing). */
    fun dropAndJitter(frames: List<Frame>, p: Double, jitterNs: Long, seed: Int): List<Frame> {
        val rnd = Random(seed)
        var last = Long.MIN_VALUE
        return frames.filter { rnd.nextDouble() >= p }.map { f ->
            val ts = maxOf(f.timestampNs + rnd.nextLong(-jitterNs, jitterNs + 1), last + 1)
            last = ts
            Frame(ts, f.width, f.height, f.format, f.data, f.rotationDegrees, f.meta, f.arrivalNs - f.timestampNs + ts)
        }
    }

    private inline fun mapLuma(f: Frame, fn: (Int, Int) -> Double): Frame {
        val src = f.luma()
        val out = ByteArray(f.width * f.height)
        for (i in out.indices) out[i] = fn(src[i].toInt() and 0xFF, i).roundToInt().coerceIn(0, 255).toByte()
        return withLuma(f, out)
    }

    private fun withLuma(f: Frame, y: ByteArray): Frame {
        val data = if (f.format == PixelFormat.GRAY8) y else f.data.copyOf().also { y.copyInto(it) }
        return Frame(f.timestampNs, f.width, f.height, f.format, data, f.rotationDegrees, f.meta, f.arrivalNs)
    }

    /** The picture of [f] zoomed in [s] times about its middle, as CONTROL_ZOOM_RATIO does (bilinear). */
    fun zoomed(f: Frame, s: Double): ByteArray {
        val w = f.width; val h = f.height; val src = f.luma()
        val out = if (kotlin.math.abs(s - 1) < 1e-9) src.copyOf() else ByteArray(w * h).also { o ->
            val cx = (w - 1) / 2.0; val cy = (h - 1) / 2.0 // pixel centres, as MotionEngine.scaleAboutCentre
            for (y in 0 until h) {
                val sy = cy + (y - cy) / s; val y0 = kotlin.math.floor(sy).toInt().coerceIn(0, h - 2); val fy = sy - y0
                for (x in 0 until w) {
                    val sx = cx + (x - cx) / s; val x0 = kotlin.math.floor(sx).toInt().coerceIn(0, w - 2); val fx = sx - x0
                    val i = y0 * w + x0
                    val a = (src[i].toInt() and 255) * (1 - fx) + (src[i + 1].toInt() and 255) * fx
                    val b = (src[i + w].toInt() and 255) * (1 - fx) + (src[i + w + 1].toInt() and 255) * fx
                    o[y * w + x] = (a * (1 - fy) + b * fy + 0.5).toInt().coerceIn(0, 255).toByte()
                }
            }
        }
        return out
    }
}
