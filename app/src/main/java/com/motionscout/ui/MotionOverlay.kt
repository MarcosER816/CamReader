package com.motionscout.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.graphics.nativeCanvas
import com.motionscout.detect.AppClass
import com.motionscout.detect.Region
import com.motionscout.detect.TrackLabel
import com.motionscout.motion.MotionResult
import com.motionscout.motion.OverlayGeometry
import com.motionscout.track.Radial
import com.motionscout.track.TrackFrame
import com.motionscout.track.TrackState
import androidx.compose.ui.graphics.PathEffect
import kotlin.math.hypot

private val MaskTint = 0x66FF3030
private val Confirmed = Color(0xFFFF3B30)
private val Arrow = Color(0xFF00E5FF)
private val Heading = Color(0xFF64FFDA)
private val LabelPaint = android.graphics.Paint().apply { color = android.graphics.Color.WHITE; textSize = 34f; isAntiAlias = true; typeface = android.graphics.Typeface.DEFAULT_BOLD }
private val LabelBack = android.graphics.Paint().apply { color = 0xAA000000.toInt() }
private val UnknownPaint = android.graphics.Paint(LabelPaint).apply { color = 0xFFFFB300.toInt() }
private val PathDot = Color(0xFFFFFFFF)
/** A lost track is drawn (dashed) this long (s). */
private const val LOST_SHOWN_S = 0.5
private val LostDash = PathEffect.dashPathEffect(floatArrayOf(18f, 12f))
private val Target = Color(0xFF76FF03)
private val Aim = Color(0xFFFFEA00)

/**
 * Phase 2 debug overlay: motion-mask tint (flow and small-object change), residual-flow arrows (×4), confirmed (red;
 * thin = briefly not seen, predicted) and candidate (yellow) boxes. Boxes are at least 36 px on screen.
 * Phase 3 (D-044): each box's class from the detectors (amber "unknown" for a mover no detector names) and its region
 * (sky / water; ground is not marked).
 * Phase 9 (D-052): [layers] switches each part off (mask, flow, boxes, ids, vectors, predictions, distance).
 * D-065: all that is the [technical] view. Without it only what an object is, where, how far, and whether it has been
 * photographed: [PictureOverlay].
 */
@Composable
fun MotionOverlay(result: MotionResult?, modifier: Modifier = Modifier, labels: Map<Int, TrackLabel> = emptyMap(), tracks: TrackFrame? = null,
                  distances: Map<Int, com.motionscout.distance.TrackDistance> = emptyMap(), capture: com.motionscout.capture.CaptureStatus? = null,
                  layers: com.motionscout.settings.OverlayLayers = com.motionscout.settings.OverlayLayers(), technical: Boolean = true) {
    if (!technical) { PictureOverlay(result, modifier, labels, tracks, distances, capture, layers); return }
    // Phase 9 (D-052): each layer can be switched off in the settings; the mask bitmap is not even built then.
    val maskImage: ImageBitmap? = remember(result, layers.mask) {
        result?.takeIf { layers.mask }?.takeIf { r -> r.mask.any { it.toInt() != 0 } }?.let { r ->
            val g = OverlayGeometry(r.width, r.height, r.rotationDegrees, 1f, 1f)
            Bitmap.createBitmap(g.uprightMask(r.mask, MaskTint), g.uprightWidth, g.uprightHeight, Bitmap.Config.ARGB_8888).asImageBitmap()
        }
    }
    Canvas(modifier) {
        val r = result ?: return@Canvas
        val g = OverlayGeometry(r.width, r.height, r.rotationDegrees, size.width, size.height)
        maskImage?.let {
            drawImage(it, srcOffset = IntOffset.Zero, srcSize = IntSize(it.width, it.height),
                dstOffset = IntOffset(g.left.toInt(), g.top.toInt()),
                dstSize = IntSize((g.uprightWidth * g.scale).toInt(), (g.uprightHeight * g.scale).toInt()))
        }
        val a = r.arrows
        var i = if (layers.flow) 0 else a.size
        while (i + 3 < a.size) {
            val (x, y) = g.toView(a[i], a[i + 1]); val (dx, dy) = g.vectorToView(a[i + 2] * 4f, a[i + 3] * 4f)
            if (hypot(dx, dy) > 1f) drawLine(Arrow, Offset(x, y), Offset(x + dx, y + dy), strokeWidth = 3f)
            i += 4
        }
        fun box(x: Double, y: Double, w: Double, h: Double, c: Color, width: Float) {
            val b = g.boxToView(x, y, w, h, minSide = 36f) // tiny objects stay visible
            drawRect(c, Offset(b[0], b[1]), Size(b[2] - b[0], b[3] - b[1]), style = Stroke(width))
        }
        // D-041: candidates (not yet confirmed) are no longer drawn: they come and go by design, and read as flicker.
        // D-040: the heading point (epipole) while the phone travels, as a ring; nothing when it is outside the view.
        r.epipole?.takeIf { kotlin.math.abs(it[2]) > 1e-9 }?.let { e ->
            val ex = (e[0] / e[2]).toFloat(); val ey = (e[1] / e[2]).toFloat()
            if (ex in 0f..r.width.toFloat() && ey in 0f..r.height.toFloat()) {
                val (vx, vy) = g.toView(ex, ey)
                drawCircle(Heading, radius = 28f, center = Offset(vx, vy), style = Stroke(4f))
                drawLine(Heading, Offset(vx - 40f, vy), Offset(vx + 40f, vy), strokeWidth = 3f)
                drawLine(Heading, Offset(vx, vy - 40f), Offset(vx, vy + 40f), strokeWidth = 3f)
            }
        }
        fun label(x: Double, y: Double, w: Double, h: Double, text: String, paint: android.graphics.Paint) {
            val r0 = g.boxToView(x, y, w, h, minSide = 36f)
            val tw = paint.measureText(text)
            val ty = if (r0[1] > 44f) r0[1] - 8f else r0[3] + 36f
            drawContext.canvas.nativeCanvas.apply {
                drawRect(r0[0] - 4f, ty - 32f, r0[0] + tw + 4f, ty + 8f, LabelBack)
                drawText(text, r0[0], ty, paint)
            }
        }
        // Phase 6 (D-049): the aim arrow when the object is too far off-centre to zoom (turn the phone that way).
        if (capture?.aimX != null && capture.aimY != null) {
            val (cx0, cy0) = g.toView((r.width / 2.0).toFloat(), (r.height / 2.0).toFloat())
            val (ax, ay) = g.vectorToView(capture.aimX.toFloat(), capture.aimY.toFloat())
            val n = hypot(ax, ay).takeIf { it > 1e-6f } ?: 1f
            val ux = ax / n; val uy = ay / n
            val tip = Offset(cx0 + ux * 220f, cy0 + uy * 220f)
            drawLine(Aim, Offset(cx0, cy0), tip, strokeWidth = 14f)
            drawLine(Aim, tip, Offset(tip.x - ux * 60f - uy * 40f, tip.y - uy * 60f + ux * 40f), strokeWidth = 14f)
            drawLine(Aim, tip, Offset(tip.x - ux * 60f + uy * 40f, tip.y - uy * 60f - ux * 40f), strokeWidth = 14f)
        }
        // Phase 4 (D-046): tracks instead of blobs: "#id class ▲ τ", own velocity (where it is in 0.5 s), path dots for the
        // next second (every 0.2 s); a track just lost is dashed at its predicted place for LOST_SHOWN_S
        // (D-059: longer, the guesses only litter the picture; it is still waited for and keeps its number).
        if (tracks != null && tracks.timestampNs == r.timestampNs) {
            for (t in tracks.shown) {
                val lost = t.state == TrackState.LOST
                if (lost && t.unseenS > LOST_SHOWN_S) continue
                val b = g.boxToView(t.x, t.y, t.w, t.h, minSide = 36f)
                // Phase 6: the auto-capture target, in green around the box
                if (capture != null && capture.targetId == t.id) drawRect(Target, Offset(b[0] - 10f, b[1] - 10f), Size(b[2] - b[0] + 20f, b[3] - b[1] + 20f), style = Stroke(6f))
                if (layers.boxes) drawRect(if (lost) Confirmed.copy(alpha = 0.6f) else Confirmed, Offset(b[0], b[1]), Size(b[2] - b[0], b[3] - b[1]),
                    style = Stroke(if (lost) 3f else 5f, pathEffect = if (lost) LostDash else null))
                val (cx, cy) = g.toView(t.cx.toFloat(), t.cy.toFloat())
                val (dx, dy) = g.vectorToView((t.vx * 0.5).toFloat(), (t.vy * 0.5).toFloat())
                if (!lost && layers.vectors) drawLine(Confirmed, Offset(cx, cy), Offset(cx + dx, cy + dy), strokeWidth = 6f)
                if (!lost && layers.predictions) for (p in tracks.path(t.id)) {
                    val (px, py) = g.toView(p.cx.toFloat(), p.cy.toFloat())
                    drawCircle(PathDot, radius = 6f, center = Offset(px, py))
                }
                val l = labels[t.id]
                val cls = l?.let { it.cls.label + when (it.region) { Region.SKY -> " · sky"; Region.WATER -> " · water"; else -> "" } }
                val radial = when (t.motion.radial) {
                    Radial.APPROACHING -> " ▲" + (t.motion.ttcS?.let { String.format(java.util.Locale.US, " %.1fs", it) } ?: "")
                    Radial.RECEDING -> " ▼"
                    Radial.LATERAL -> ""
                }
                // Phase 5 (D-048): distance ± σ (straight line from the phone) once its σ is small enough.
                val dist = distances[t.id]?.takeIf { it.shown && layers.distance }?.let { String.format(java.util.Locale.US, " %.1f±%.1fm", it.rangeM, it.rangeSigmaM) } ?: ""
                val shot = if (capture != null && t.id in capture.capturedIds) " ✓" else ""
                val text = if (layers.ids) "#${t.id}" + (cls?.let { " $it" } ?: "") + dist + radial + shot + (if (lost) " (lost)" else if (t.held) " (still)" else "") else dist.trim()
                if (text.isNotEmpty()) label(t.x, t.y, t.w, t.h, text, if (l?.cls == AppClass.UNKNOWN) UnknownPaint else LabelPaint)
            }
            return@Canvas
        }
        r.blobs.forEach { b ->
            // Same box whether seen this frame or kept at its predicted place (D-041); a kept one is only a little fainter.
            if (layers.boxes) box(b.x, b.y, b.w, b.h, if (b.missed > 0) Confirmed.copy(alpha = 0.7f) else Confirmed, 5f)
            val (cx, cy) = g.toView(b.cx.toFloat(), b.cy.toFloat()); val (dx, dy) = g.vectorToView(b.flowDx.toFloat() * 8f, b.flowDy.toFloat() * 8f)
            if (layers.vectors) drawLine(Confirmed, Offset(cx, cy), Offset(cx + dx, cy + dy), strokeWidth = 6f)
            labels[b.id]?.takeIf { layers.ids }?.let { l ->
                val text = l.cls.label + when (l.region) { Region.SKY -> " · sky"; Region.WATER -> " · water"; else -> "" }
                val r0 = g.boxToView(b.x, b.y, b.w, b.h, minSide = 36f)
                val paint = if (l.cls == AppClass.UNKNOWN) UnknownPaint else LabelPaint
                val tw = paint.measureText(text)
                val ty = if (r0[1] > 44f) r0[1] - 8f else r0[3] + 36f
                drawContext.canvas.nativeCanvas.apply {
                    drawRect(r0[0] - 4f, ty - 32f, r0[0] + tw + 4f, ty + 8f, LabelBack)
                    drawText(text, r0[0], ty, paint)
                }
            }
        }
    }
}

/**
 * D-065: the everyday overlay. White: followed; orange: being photographed now; green with a tick: photographed. Lines
 * and text in dp, each with a dark edge, so they can be read on snow and at night.
 */
@Composable
private fun PictureOverlay(result: MotionResult?, modifier: Modifier, labels: Map<Int, TrackLabel>, tracks: TrackFrame?,
                           distances: Map<Int, com.motionscout.distance.TrackDistance>, capture: com.motionscout.capture.CaptureStatus?,
                           layers: com.motionscout.settings.OverlayLayers) {
    val text = remember { android.graphics.Paint().apply { isAntiAlias = true; typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, 600, false) } }
    Canvas(modifier) {
        val r = result ?: return@Canvas
        val g = OverlayGeometry(r.width, r.height, r.rotationDegrees, size.width, size.height)
        text.textSize = 13.dp.toPx() * fontScale
        val lineH = -text.fontMetrics.ascent + text.fontMetrics.descent
        val radius = CornerRadius(6.dp.toPx())
        val names = ArrayList<Triple<String, Color, FloatArray>>() // drawn last: no box runs through a name
        val inView = g.boxToView(0.0, 0.0, r.width.toDouble(), r.height.toDouble(), minSide = 0f).let { floatArrayOf(maxOf(it[0], 0f), maxOf(it[1], 0f), minOf(it[2], size.width), minOf(it[3], size.height)) }
        for (t in tracks?.shown.orEmpty()) {
            val lost = t.state == TrackState.LOST
            val target = capture?.targetId == t.id; val done = capture != null && t.id in capture.capturedIds
            val plain = if (target) PictureColors.target else if (done) PictureColors.done else PictureColors.followed
            // D-066: zoomed in on something else: where the others are outside the picture, at its edge
            if (t.away) {
                val (x, y) = g.toView(t.cx.toFloat(), t.cy.toFloat())
                val e = edgePoint(x, y, inView, 20.dp.toPx())
                if (e != null) {
                    val (at, way) = e; val l = 11.dp.toPx(); val wide = 8.dp.toPx(); val back = Offset(at.x - way.x * l, at.y - way.y * l)
                    // a dart: longer than wide and notched, so that one sees which way it points
                    val p = Path().apply {
                        moveTo(at.x + way.x * l, at.y + way.y * l); lineTo(back.x - way.y * wide, back.y + way.x * wide)
                        lineTo(at.x - way.x * l * 0.45f, at.y - way.y * l * 0.45f); lineTo(back.x + way.y * wide, back.y - way.x * wide); close()
                    }
                    drawPath(p, PictureColors.edge, style = Stroke(4.dp.toPx(), join = StrokeJoin.Round)); drawPath(p, plain)
                    val s = pictureLabel(t.id, labels[t.id]?.cls?.label, null, Radial.LATERAL, done, layers); val r1 = 16.dp.toPx()
                    if (s.isNotEmpty()) names += Triple(s, plain, floatArrayOf(at.x - r1, at.y - r1, at.x + r1, at.y + r1))
                    continue
                }
            }
            if (lost && t.unseenS > LOST_SHOWN_S) continue
            val color = plain.copy(alpha = if (lost) 0.5f else 1f)
            val b = g.boxToView(t.x, t.y, t.w, t.h, minSide = 12.dp.toPx())
            if (layers.boxes || target) {
                val at = Offset(b[0], b[1]); val sz = Size(b[2] - b[0], b[3] - b[1]); val w = (if (target) 3.dp else 2.dp).toPx()
                drawRoundRect(PictureColors.edge, at, sz, radius, style = Stroke(w + 2.dp.toPx()))
                drawRoundRect(color, at, sz, radius, style = Stroke(w))
            }
            val s = pictureLabel(t.id, labels[t.id]?.cls?.label, distances[t.id], t.motion.radial, done, layers)
            if (s.isNotEmpty()) names += Triple(s, color, b)
        }
        val taken = ArrayList<FloatArray>()
        for ((s, color, b) in names.sortedBy { it.third[1] }) {
            val pad = 4.dp.toPx(); val w = text.measureText(s) + 2 * pad
            val at = labelPlace(b, w, lineH, 3.dp.toPx(), size.width, size.height, taken)
            taken += floatArrayOf(at.x, at.y, at.x + w, at.y + lineH)
            drawRoundRect(PictureColors.edge, at, Size(w, lineH), CornerRadius(4.dp.toPx()))
            text.color = color.toArgb()
            drawContext.canvas.nativeCanvas.drawText(s, at.x + pad, at.y - text.fontMetrics.ascent, text)
        }
        // Phase 6 (D-049): the object is too far off-centre to zoom: turn the phone that way (the status line says it too).
        if (capture?.aimX != null && capture.aimY != null) {
            val (cx, cy) = g.toView(r.width / 2f, r.height / 2f)
            val (ax, ay) = g.vectorToView(capture.aimX.toFloat(), capture.aimY.toFloat())
            val n = hypot(ax, ay)
            if (n > 1e-6f) {
                val ux = ax / n; val uy = ay / n; val len = 72.dp.toPx(); val head = 20.dp.toPx()
                val tip = Offset(cx + ux * len, cy + uy * len)
                val p = Path().apply {
                    moveTo(cx, cy); lineTo(tip.x, tip.y)
                    moveTo(tip.x - ux * head - uy * head, tip.y - uy * head + ux * head); lineTo(tip.x, tip.y)
                    lineTo(tip.x - ux * head + uy * head, tip.y - uy * head - ux * head)
                }
                drawPath(p, PictureColors.edge, style = Stroke(9.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
                drawPath(p, PictureColors.target, style = Stroke(5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        }
    }
}
