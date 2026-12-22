package com.motionscout.detect

import com.motionscout.core.Letterbox

/**
 * What a model is shown (D-044): a crop of the camera frame (sensor orientation, frame pixels), turned upright by the
 * frame's clockwise [rotationDegrees] (the CameraX convention, as in OverlayGeometry), letterboxed into a
 * [size]×[sizeH] input (scale to fit, centred, grey 114: the Ultralytics / validate_models.py spec).
 * Maps points both ways, so detection boxes come back in frame pixels. Spec mirrored in models/validate_models.py.
 */
class DetectView(
    val cropX: Int, val cropY: Int, val cropW: Int, val cropH: Int,
    val rotationDegrees: Int,
    val size: Int,
    /** Height of the model input; [size] is its width (D-061: the full-size detector takes the upright 3:4 picture without bars). */
    val sizeH: Int = size,
) {
    init {
        require(cropW > 0 && cropH > 0) { "empty crop" }
        require(rotationDegrees in setOf(0, 90, 180, 270)) { "rotation $rotationDegrees" }
    }

    private val quarter = rotationDegrees == 90 || rotationDegrees == 270
    val uprightW = if (quarter) cropH else cropW
    val uprightH = if (quarter) cropW else cropH
    val letterbox: Letterbox = Letterbox.of(uprightW, uprightH, size, sizeH)

    /** Frame (sensor) point → model-input point. */
    fun toModel(x: Double, y: Double): DoubleArray {
        val lx = x - cropX; val ly = y - cropY
        val (u, v) = when (rotationDegrees) {
            90 -> (cropH - ly) to lx
            180 -> (cropW - lx) to (cropH - ly)
            270 -> ly to (cropW - lx)
            else -> lx to ly
        }
        return doubleArrayOf(u * letterbox.scale + letterbox.padX, v * letterbox.scale + letterbox.padY)
    }

    /** Model-input point → frame (sensor) point. */
    fun toFrame(mx: Double, my: Double): DoubleArray {
        val u = (mx - letterbox.padX) / letterbox.scale; val v = (my - letterbox.padY) / letterbox.scale
        val (lx, ly) = when (rotationDegrees) {
            90 -> v to (cropH - u)
            180 -> (cropW - u) to (cropH - v)
            270 -> (cropW - v) to u
            else -> u to v
        }
        return doubleArrayOf(lx + cropX, ly + cropY)
    }

    /** Model-input box (x0, y0, x1, y1) → frame box (x0, y0, x1, y1), corners reordered after the rotation. */
    fun boxToFrame(b: DoubleArray): DoubleArray = corners(b, ::toFrame)

    /** Frame box → model-input box. */
    fun boxToModel(b: DoubleArray): DoubleArray = corners(b, ::toModel)

    private fun corners(b: DoubleArray, f: (Double, Double) -> DoubleArray): DoubleArray {
        val p = f(b[0], b[1]); val q = f(b[2], b[3])
        return doubleArrayOf(minOf(p[0], q[0]), minOf(p[1], q[1]), maxOf(p[0], q[0]), maxOf(p[1], q[1]))
    }

    override fun toString() = "DetectView(crop $cropX,$cropY ${cropW}x$cropH, rot $rotationDegrees, ${size}x$sizeH)"

    companion object {
        fun full(frameW: Int, frameH: Int, rotationDegrees: Int, size: Int, sizeH: Int = size) = DetectView(0, 0, frameW, frameH, rotationDegrees, size, sizeH)

        /**
         * A [side]×[side] crop (frame px) centred on (cx, cy), moved inside the frame; the frame itself if it is smaller.
         * Side and corner are even so an I420 crop keeps whole chroma pixels.
         */
        fun crop(frameW: Int, frameH: Int, cx: Double, cy: Double, side: Int, rotationDegrees: Int, size: Int): DetectView {
            val w = minOf(side, frameW) and 1.inv(); val h = minOf(side, frameH) and 1.inv()
            val x = (cx - w / 2.0).toInt().coerceIn(0, frameW - w) and 1.inv()
            val y = (cy - h / 2.0).toInt().coerceIn(0, frameH - h) and 1.inv()
            return DetectView(x, y, w, h, rotationDegrees, size)
        }
    }
}
