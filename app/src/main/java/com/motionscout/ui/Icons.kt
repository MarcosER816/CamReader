package com.motionscout.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/** D-065: the app's few icons, 24 dp, drawn here (no icon library for a dozen lines). [Icon] tints them. */
object AppIcons {
    private fun icon(name: String, stroke: String? = null, fill: String? = null): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
            fill?.let { addPath(addPathNodes(it), PathFillType.EvenOdd, fill = SolidColor(Color.Black)) }
            stroke?.let {
                addPath(addPathNodes(it), stroke = SolidColor(Color.Black), strokeLineWidth = 2f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round)
            }
        }.build()

    val back = icon("back", stroke = "M20 12H4M11 5L4 12L11 19")
    val close = icon("close", stroke = "M6 6L18 18M18 6L6 18")
    val share = icon("share", stroke = "M12 15V3M7.5 7.5L12 3L16.5 7.5M5 12V20H19V12")
    val delete = icon("delete", stroke = "M4 6H20M9 6V3.5H15V6M6 6L7 20.5H17L18 6M10 10V16.5M14 10V16.5")
    /** Two sliders. */
    val settings = icon("settings", stroke = "M3 8H11M17 8H21M3 16H7M13 16H21M17 8A3 3 0 1 1 11 8A3 3 0 1 1 17 8M13 16A3 3 0 1 1 7 16A3 3 0 1 1 13 16")
    /** A picture with a hill and a sun. */
    val photos = icon("photos", stroke = "M4 4H20V20H4ZM4 17L9.5 11.5L14 16L16.5 13.5L20 17M16 8.5H16.01")
    val more = icon("more", fill = "M5 10A2 2 0 1 0 5 14A2 2 0 1 0 5 10ZM12 10A2 2 0 1 0 12 14A2 2 0 1 0 12 10ZM19 10A2 2 0 1 0 19 14A2 2 0 1 0 19 10Z")
    val camera = icon("camera", stroke = "M3 7.5H7L9 4.5H15L17 7.5H21V19.5H3ZM15.5 13A3.5 3.5 0 1 1 8.5 13A3.5 3.5 0 1 1 15.5 13")
    val stop = icon("stop", fill = "M8 6H16A2 2 0 0 1 18 8V16A2 2 0 0 1 16 18H8A2 2 0 0 1 6 16V8A2 2 0 0 1 8 6Z")
    val check = icon("check", stroke = "M5 12.5L10 17.5L19 7")
    val down = icon("down", stroke = "M6 9L12 15L18 9")
    val up = icon("up", stroke = "M6 15L12 9L18 15")
    val warning = icon("warning", stroke = "M12 3.5L22 20.5H2ZM12 10V14.5M12 17.5H12.01")
}
