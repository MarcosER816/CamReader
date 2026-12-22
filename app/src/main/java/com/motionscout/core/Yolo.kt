package com.motionscout.core

import com.motionscout.probe.Detection
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Letterbox geometry shared with models/validate_models.py: scale to fit [size], centre,
 * pad with grey 114. Must stay in sync with the Python validator.
 */
data class Letterbox(val scale: Float, val newW: Int, val newH: Int, val padX: Int, val padY: Int, val size: Int,
                     /** Height of the model input ([size]: its width; the same unless the model takes a whole upright picture, D-061). */
                     val height: Int = size) {
    /** Map a box from model-input pixels back to original-image pixels. */
    fun unmap(box: List<Float>): List<Float> = listOf(
        (box[0] - padX) / scale, (box[1] - padY) / scale,
        (box[2] - padX) / scale, (box[3] - padY) / scale,
    )

    companion object {
        const val PAD_VALUE = 114

        fun of(srcW: Int, srcH: Int, size: Int = 640, height: Int = size): Letterbox {
            val s = min(size.toFloat() / srcW, height.toFloat() / srcH)
            // Python's round() is banker's rounding; Kotlin roundToInt is half-up. They differ only
            // on exact .5 which cannot occur for these scales with integer inputs except by accident;
            // a 1-px difference is within the device-vs-Python tolerance anyway.
            val nw = (srcW * s).roundToInt()
            val nh = (srcH * s).roundToInt()
            return Letterbox(s, nw, nh, (size - nw) / 2, (height - nh) / 2, size, height)
        }
    }
}

object Yolo {
    /**
     * Convert ARGB_8888 pixels of an already letterboxed [size]x[height] image into the model input:
     * float32 NCHW, RGB, scaled to 0..1.
     */
    fun argbToNchw(pixels: IntArray, size: Int, height: Int = size): FloatArray {
        require(pixels.size == size * height)
        val plane = size * height
        val out = FloatArray(3 * plane)
        for (i in 0 until plane) {
            val p = pixels[i]
            out[i] = ((p shr 16) and 0xFF) / 255f
            out[plane + i] = ((p shr 8) and 0xFF) / 255f
            out[2 * plane + i] = (p and 0xFF) / 255f
        }
        return out
    }

    /**
     * Decode the NMS-free head output: [rows] rows of [stride] floats, each
     * x1, y1, x2, y2, score, class, (mask coefficients…). Boxes are in model-input pixels.
     */
    fun decode(output: FloatArray, stride: Int, names: List<String>, minScore: Float): List<Detection> {
        require(stride >= 6 && output.size % stride == 0)
        val dets = ArrayList<Detection>()
        for (r in 0 until output.size / stride) {
            val o = r * stride
            val score = output[o + 4]
            if (score < minScore) continue
            val cls = output[o + 5].roundToInt()
            val label = names.getOrElse(cls) { "class$cls" }
            dets += Detection(label, score, listOf(output[o], output[o + 1], output[o + 2], output[o + 3]))
        }
        return dets.sortedByDescending { it.score }
    }

    fun iou(a: List<Float>, b: List<Float>): Float {
        val ix = max(0f, min(a[2], b[2]) - max(a[0], b[0]))
        val iy = max(0f, min(a[3], b[3]) - max(a[1], b[1]))
        val inter = ix * iy
        val ua = (a[2] - a[0]) * (a[3] - a[1]) + (b[2] - b[0]) * (b[3] - b[1]) - inter
        return if (ua <= 0f) 0f else inter / ua
    }

    /**
     * Every expected detection must be matched by a detection of the same label with IoU >= [minIou]
     * and score >= [minScore]. Used to check GPU/CPU outputs on the device against the Python result.
     */
    fun matches(expected: List<Detection>, actual: List<Detection>, minIou: Float = 0.7f, minScore: Float = 0.4f): Boolean =
        expected.all { e -> actual.any { a -> a.label == e.label && a.score >= minScore && iou(a.box, e.box) >= minIou } }
}
