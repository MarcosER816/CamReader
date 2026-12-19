package com.motionscout.motion

/**
 * Maps work-resolution points (sensor orientation, as analysed) onto the screen: rotate upright by the frame's
 * [rotationDegrees] (clockwise, CameraX convention), then fit the upright image into the view letterboxed and centred
 * (the preview uses FIT_CENTER with the same 4:3 field of view).
 */
class OverlayGeometry(
    private val width: Int, private val height: Int, private val rotationDegrees: Int,
    viewWidth: Float, viewHeight: Float,
) {
    private val quarter = rotationDegrees == 90 || rotationDegrees == 270
    /** Upright image size. */
    val uprightWidth = if (quarter) height else width
    val uprightHeight = if (quarter) width else height
    val scale = minOf(viewWidth / uprightWidth, viewHeight / uprightHeight)
    val left = (viewWidth - uprightWidth * scale) / 2f
    val top = (viewHeight - uprightHeight * scale) / 2f

    /** Upright coordinates of a sensor-orientation point (continuous pixel coordinates, edges at 0 and size). */
    fun upright(x: Float, y: Float): Pair<Float, Float> = when (rotationDegrees) {
        90 -> (height - y) to x
        180 -> (width - x) to (height - y)
        270 -> y to (width - x)
        else -> x to y
    }

    fun toView(x: Float, y: Float): Pair<Float, Float> = upright(x, y).let { (u, v) -> left + u * scale to top + v * scale }

    /** A sensor-orientation vector (flow) rotated upright and scaled to view pixels. */
    fun vectorToView(dx: Float, dy: Float): Pair<Float, Float> = when (rotationDegrees) {
        90 -> -dy * scale to dx * scale
        180 -> -dx * scale to -dy * scale
        270 -> dy * scale to -dx * scale
        else -> dx * scale to dy * scale
    }

    /** Box (x, y, w, h) in sensor orientation → view rectangle (left, top, right, bottom). */
    fun boxToView(x: Int, y: Int, w: Int, h: Int): FloatArray = boxToView(x.toDouble(), y.toDouble(), w.toDouble(), h.toDouble())

    /** Same, for fractional boxes; boxes smaller than [minSide] view px are grown around their centre so they stay visible. */
    fun boxToView(x: Double, y: Double, w: Double, h: Double, minSide: Float = 0f): FloatArray {
        val (ax, ay) = toView(x.toFloat(), y.toFloat()); val (bx, by) = toView((x + w).toFloat(), (y + h).toFloat())
        var l = minOf(ax, bx); var t = minOf(ay, by); var r = maxOf(ax, bx); var b = maxOf(ay, by)
        if (r - l < minSide) { val c = (l + r) / 2; l = c - minSide / 2; r = c + minSide / 2 }
        if (b - t < minSide) { val c = (t + b) / 2; t = c - minSide / 2; b = c + minSide / 2 }
        return floatArrayOf(l, t, r, b)
    }

    /** Upright ARGB pixels (uprightWidth × uprightHeight) tinting mask pixels with [argb]; others transparent. */
    fun uprightMask(mask: ByteArray, argb: Int): IntArray {
        val out = IntArray(width * height)
        for (y in 0 until height) for (x in 0 until width) {
            if (mask[y * width + x].toInt() == 0) continue
            val (u, v) = when (rotationDegrees) {
                90 -> (height - 1 - y) to x
                180 -> (width - 1 - x) to (height - 1 - y)
                270 -> y to (width - 1 - x)
                else -> x to y
            }
            out[v * uprightWidth + u] = argb
        }
        return out
    }
}
