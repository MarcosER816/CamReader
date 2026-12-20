package com.motionscout.capture

import kotlinx.serialization.Serializable
import kotlin.math.max
import kotlin.math.min

/** An axis-aligned box; edges are continuous coordinates (a pixel i spans [i, i + 1]). */
@Serializable
data class RectD(val left: Double, val top: Double, val right: Double, val bottom: Double) {
    val width get() = right - left
    val height get() = bottom - top
    val cx get() = (left + right) / 2
    val cy get() = (top + bottom) / 2
    fun area() = max(0.0, width) * max(0.0, height)
    fun intersect(o: RectD) = RectD(max(left, o.left), max(top, o.top), min(right, o.right), min(bottom, o.bottom))
}

/**
 * One stream's buffer as CameraX hands it over: its size, the clockwise rotation that makes it upright
 * (ImageInfo.getRotationDegrees: "a clockwise rotation in degrees that needs to be applied to the image buffer"), and
 * the zoom ratio of the frame.
 */
@Serializable
data class StreamGeom(val width: Int, val height: Int, val rotationDegrees: Int, val zoomRatio: Double) {
    init { require(rotationDegrees in setOf(0, 90, 180, 270)) { "rotation $rotationDegrees" } }
    val uprightWidth get() = if (rotationDegrees % 180 == 0) width else height
    val uprightHeight get() = if (rotationDegrees % 180 == 0) height else width
}

/**
 * Phase 6 task 4 (D-049): a box in the analysis frame → the same scene region in the still.
 * Both streams show the camera's crop region (the sensor area the zoom ratio selects, the same for every stream of a
 * request), each cut to its own aspect ratio about the centre and scaled to its size; each buffer may be stored rotated.
 * So: buffer → upright (its rotation) → shared normalised units (crop-region width = 1, centred, aspect cut undone) →
 * the other zoom (× z_to / z_from about the centre) → the other stream's upright → its buffer.
 * [uprightAspect]: width / height of the crop region seen upright (a 4:3 sensor mounted at 90° gives 3/4).
 */
object StillMapping {
    fun map(box: RectD, from: StreamGeom, to: StreamGeom, uprightAspect: Double): RectD {
        val a = mapPoint(box.left, box.top, from, to, uprightAspect)
        val b = mapPoint(box.right, box.bottom, from, to, uprightAspect)
        return RectD(min(a[0], b[0]), min(a[1], b[1]), max(a[0], b[0]), max(a[1], b[1]))
    }

    fun mapPoint(x: Double, y: Double, from: StreamGeom, to: StreamGeom, uprightAspect: Double): DoubleArray {
        val u = toUpright(x, y, from)
        val kf = unitsPerPx(from, uprightAspect); val kt = unitsPerPx(to, uprightAspect)
        val s = to.zoomRatio / from.zoomRatio
        val px = (u[0] - from.uprightWidth / 2.0) * kf * s
        val py = (u[1] - from.uprightHeight / 2.0) * kf * s
        return fromUpright(px / kt + to.uprightWidth / 2.0, py / kt + to.uprightHeight / 2.0, to)
    }

    /** Normalised units (crop-region width = 1) per upright pixel: the side that fits the crop region whole sets it. */
    internal fun unitsPerPx(g: StreamGeom, uprightAspect: Double): Double {
        val a = g.uprightWidth.toDouble() / g.uprightHeight
        return if (a >= uprightAspect) 1.0 / g.uprightWidth else 1.0 / (uprightAspect * g.uprightHeight)
    }

    /** Buffer → upright (rotated [StreamGeom.rotationDegrees] clockwise). */
    internal fun toUpright(x: Double, y: Double, g: StreamGeom): DoubleArray = when (g.rotationDegrees) {
        0 -> doubleArrayOf(x, y)
        90 -> doubleArrayOf(g.height - y, x)
        180 -> doubleArrayOf(g.width - x, g.height - y)
        else -> doubleArrayOf(y, g.width - x)
    }

    /** Upright → buffer, the inverse of [toUpright]. */
    internal fun fromUpright(u: Double, v: Double, g: StreamGeom): DoubleArray = when (g.rotationDegrees) {
        0 -> doubleArrayOf(u, v)
        90 -> doubleArrayOf(v, g.height - u)
        180 -> doubleArrayOf(g.width - u, g.height - v)
        else -> doubleArrayOf(g.width - v, u)
    }

    /** A box in a buffer → the same box in that buffer seen upright (what a viewer shows after the EXIF rotation). */
    fun upright(box: RectD, g: StreamGeom): RectD {
        val a = toUpright(box.left, box.top, g); val b = toUpright(box.right, box.bottom, g)
        return RectD(min(a[0], b[0]), min(a[1], b[1]), max(a[0], b[0]), max(a[1], b[1]))
    }
}

/**
 * The crop of the still (Phase 6 task 5, D-049) in buffer px: [left]..[right) × [top]..[bottom); [outWidth] × [outHeight]
 * the saved size, upright; [upscale] ≥ 1 only when the crop is smaller than the minimum output; [clipped]: the object's
 * box itself reaches past the still's edge, or the box with its margin is larger than the still (the crop is the part
 * inside).
 */
@Serializable
data class CropPlan(val left: Int, val top: Int, val right: Int, val bottom: Int, val outWidth: Int, val outHeight: Int, val upscale: Double, val clipped: Boolean) {
    val width get() = right - left
    val height get() = bottom - top
}

/**
 * Virtual zoom (Phase 6 task 5): the box plus [margin] of its size on every side. A crop that does not fit is moved
 * inside the image (keeping its size) when it can be, else cut to the image. Upscaled only when its long side is below
 * [minLongSide], by at most [maxUpscale] (upscaling adds no detail; it only makes small crops easy to view).
 */
object CropPlanner {
    fun plan(box: RectD, imageWidth: Int, imageHeight: Int, rotationDegrees: Int, margin: Double = 0.2, minLongSide: Int = 640, maxUpscale: Double = 4.0): CropPlan {
        val mw = margin * max(box.width, 1.0); val mh = margin * max(box.height, 1.0)
        val (l, r, cx) = fit(box.left - mw, box.right + mw, imageWidth)
        val (t, b, cy) = fit(box.top - mh, box.bottom + mh, imageHeight)
        val left = kotlin.math.floor(l).toInt().coerceIn(0, imageWidth - 1)
        val top = kotlin.math.floor(t).toInt().coerceIn(0, imageHeight - 1)
        val right = kotlin.math.ceil(r).toInt().coerceIn(left + 1, imageWidth)
        val bottom = kotlin.math.ceil(b).toInt().coerceIn(top + 1, imageHeight)
        val w = right - left; val h = bottom - top
        val long = max(w, h)
        val up = if (long < minLongSide) min(minLongSide.toDouble() / long, maxUpscale) else 1.0
        val ow = Math.round(w * up).toInt().coerceAtLeast(1); val oh = Math.round(h * up).toInt().coerceAtLeast(1)
        val sideways = rotationDegrees % 180 != 0
        val boxInside = box.left >= 0 && box.top >= 0 && box.right <= imageWidth && box.bottom <= imageHeight
        return CropPlan(left, top, right, bottom, if (sideways) oh else ow, if (sideways) ow else oh, up, cx || cy || !boxInside)
    }

    /** [lo, hi] moved into [0, n] if it fits, else cut to it; the flag says it was cut. */
    private fun fit(lo: Double, hi: Double, n: Int): Triple<Double, Double, Boolean> {
        val len = hi - lo
        if (len >= n) return Triple(0.0, n.toDouble(), true)
        return when {
            lo < 0 -> Triple(0.0, len, false)
            hi > n -> Triple(n - len, n.toDouble(), false)
            else -> Triple(lo, hi, false)
        }
    }
}
