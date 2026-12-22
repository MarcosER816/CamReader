package com.motionscout.track

/**
 * D-064: which way is up in the pictures the tracker sees. The camera's frames keep the sensor's orientation: with the
 * phone held upright, people lie on their side in them ([rotation]: how far the picture must be turned clockwise to stand
 * upright, as CameraX says). What a rule calls high, wide, lower or in front is meant in the upright picture.
 */
class Up private constructor(val rotation: Int) {
    val sideways get() = rotation == 90 || rotation == 270

    fun tall(w: Double, h: Double) = if (sideways) w else h
    fun wide(w: Double, h: Double) = if (sideways) h else w

    /** How low a box reaches, larger is lower: of two things on the ground the one reaching lower is in front. */
    fun low(x: Double, y: Double, w: Double, h: Double) = when (rotation) { 90 -> x + w; 180 -> -y; 270 -> -x; else -> y + h }

    /** The picture point (x) at the share [a] from the left and [b] from the top of a box, both as seen upright. */
    fun x(x: Double, w: Double, a: Double, b: Double) = when (rotation) { 90 -> x + b * w; 180 -> x + (1 - a) * w; 270 -> x + (1 - b) * w; else -> x + a * w }

    /** ... and its y. */
    fun y(y: Double, h: Double, a: Double, b: Double) = when (rotation) { 90 -> y + (1 - a) * h; 180 -> y + (1 - b) * h; 270 -> y + a * h; else -> y + b * h }

    companion object {
        private val all = listOf(0, 90, 180, 270).associateWith { Up(it) }
        val UPRIGHT = all.getValue(0)
        fun of(rotationDegrees: Int) = all[Math.floorMod(rotationDegrees, 360)] ?: UPRIGHT
    }
}
