package com.motionscout.ui

import androidx.compose.ui.geometry.Offset
import com.motionscout.track.Radial

/** "person #3 · 12 ±1 m ▲ ✓": the parts that are known and switched on. */
internal fun pictureLabel(id: Int, cls: String?, distance: com.motionscout.distance.TrackDistance?, radial: Radial, photographed: Boolean, layers: com.motionscout.settings.OverlayLayers): String {
    val name = if (layers.ids) (cls?.let { "$it " } ?: "") + "#$id" else null
    val far = distance?.takeIf { it.shown && layers.distance }?.let {
        String.format(java.util.Locale.US, if (it.rangeM >= 10) "%.0f ±%.0f m" else "%.1f ±%.1f m", it.rangeM, if (it.rangeM >= 10) maxOf(1.0, it.rangeSigmaM) else it.rangeSigmaM)
    }
    val marks = when (radial) { Radial.APPROACHING -> " ▲"; Radial.RECEDING -> " ▼"; Radial.LATERAL -> "" } + if (photographed) " ✓" else ""
    return (listOfNotNull(name, far).joinToString(" · ") + if (layers.ids) marks else "").trim()
}

/**
 * Top left corner of a label [w] × [h] for a box [left, top, right, bottom]: above it, else below it, never outside the
 * view. Where another label ([taken], as left, top, right, bottom) is already, it goes above that one, up to three times.
 */
internal fun labelPlace(box: FloatArray, w: Float, h: Float, gap: Float, viewW: Float, viewH: Float, taken: List<FloatArray> = emptyList()): Offset {
    val x = box[0].coerceIn(0f, maxOf(0f, viewW - w))
    val first = maxOf(0f, if (box[1] - gap - h >= 0f) box[1] - gap - h else minOf(box[3] + gap, viewH - h))
    var y = first
    repeat(3) {
        val other = taken.firstOrNull { x < it[2] && x + w > it[0] && y < it[3] && y + h > it[1] } ?: return Offset(x, y)
        y = other[1] - h - 1f
    }
    return Offset(x, if (y >= 0f && taken.none { x < it[2] && x + w > it[0] && y < it[3] && y + h > it[1] }) y else first)
}

/**
 * D-066: something at ([x], [y]) outside the [picture] (left, top, right, bottom; view px): the point of its edge, [margin] px in, on the way to
 * it from the middle, and that way (unit). Null when it lies in the picture.
 */
internal fun edgePoint(x: Float, y: Float, picture: FloatArray, margin: Float): Pair<Offset, Offset>? {
    if (x in picture[0]..picture[2] && y in picture[1]..picture[3]) return null
    val cx = (picture[0] + picture[2]) / 2; val cy = (picture[1] + picture[3]) / 2; val dx = x - cx; val dy = y - cy; val n = kotlin.math.hypot(dx, dy)
    val hw = maxOf(1f, (picture[2] - picture[0]) / 2 - margin); val hh = maxOf(1f, (picture[3] - picture[1]) / 2 - margin)
    val k = minOf(if (dx == 0f) Float.MAX_VALUE else hw / kotlin.math.abs(dx), if (dy == 0f) Float.MAX_VALUE else hh / kotlin.math.abs(dy))
    return Offset(cx + dx * k, cy + dy * k) to Offset(dx / n, dy / n)
}
