package com.motionscout.track

import com.motionscout.pipeline.Frame
import com.motionscout.pipeline.PixelFormat
import java.util.Random
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * D-061 (Mark, 2026-12-22: "try putting an artificial pole (you put it on the middle of the camera) with different sizes to
 * make the objects disappear from time to time"): a round grey post of a share of the picture's width, over its whole
 * height, fixed to the camera. The same shape is painted on the colour pictures the detector sees (tools/bench/pole.py).
 */
internal object Pole {
    /** First and last column + 1 the pole covers in a picture [w] px wide. */
    fun span(w: Int, percent: Double): IntRange { val n = w * percent / 100; return ((w - n) / 2).roundToInt() until ((w + n) / 2).roundToInt() }

    fun paint(f: Frame, percent: Double): Frame {
        val px = f.luma().copyOf(); val s = span(f.width, percent); val n = s.last - s.first + 1
        val rnd = Random(3)
        for (y in 0 until f.height) {
            val streak = if (y % 6 == 0) rnd.nextGaussian() * 5 else 0.0
            for (x in s) {
                val u = (x - s.first + 0.5) / n * 2 - 1
                px[y * f.width + x] = (70 + 110 * sqrt((1 - u * u).coerceAtLeast(0.0)) * (0.75 + 0.25 * u) + streak).roundToInt().coerceIn(0, 255).toByte()
            }
        }
        return Frame(f.timestampNs, f.width, f.height, PixelFormat.GRAY8, px, f.rotationDegrees, f.meta, f.arrivalNs)
    }
}
