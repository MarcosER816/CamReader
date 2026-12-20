package com.motionscout.distance

import com.motionscout.pipeline.GyroSample
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.sqrt

/**
 * The world's vertical in the camera frame (D-048 review pass), from the accelerometer's gravity. The app is locked to
 * portrait, so the display rotation does not say how the phone is held: held sideways, a person's height runs along the
 * image's y axis, not x; tilted up or down, it is foreshortened.
 *
 * Device → camera axes: the gyro's mapping calibrated on this phone's back cameras (D-033: camera x = device y,
 * camera y = device x, camera z = device z). Gravity is a direction vector, the gyro's rate an axial one: the two
 * mappings can differ only by an overall sign, which nothing here depends on (a vertical segment has no sign).
 */
object Upright {
    const val G = 9.80665

    /**
     * Mean accelerometer reading (gravity included) as a unit vector in camera axes (x right, y down, z forward in the
     * sensor image), or null: too few samples, or a mean away from 1 g by more than [maxOffG] (the phone is being
     * accelerated: in a car, swung), so the mean is not the vertical.
     */
    fun cameraVertical(samples: List<GyroSample>, axes: List<Int>, minSamples: Int = 10, maxOffG: Double = 0.25): DoubleArray? {
        if (samples.size < minSamples) return null
        var x = 0.0; var y = 0.0; var z = 0.0
        for (s in samples) { x += s.x; y += s.y; z += s.z }
        val n = samples.size.toDouble()
        val dev = doubleArrayOf(x / n, y / n, z / n)
        val m = sqrt(dev[0] * dev[0] + dev[1] * dev[1] + dev[2] * dev[2])
        if (abs(m / G - 1) > maxOffG) return null
        return DoubleArray(3) { i -> val a = axes[i]; (if (a > 0) 1.0 else -1.0) * dev[abs(a) - 1] / m }
    }

    /** Which image axis an upright object's height runs along. */
    enum class Axis { X, Y }

    /**
     * The axis an upright object's height runs along, from the vertical [v] (camera axes): the one the vertical's
     * in-image direction is within [rollMaxDeg] of; null when it lies between the two (the box then mixes height and
     * width) or when the camera points more than [pitchMaxDeg] up or down (the vertical is mostly along the view).
     */
    fun axis(v: DoubleArray, rollMaxDeg: Double, pitchMaxDeg: Double): Axis? {
        val inPlane = sqrt(v[0] * v[0] + v[1] * v[1])
        if (inPlane < kotlin.math.cos(Math.toRadians(pitchMaxDeg))) return null
        val phi = Math.toDegrees(atan2(abs(v[1]), abs(v[0]))) // 0: along x, 90: along y
        return when {
            phi <= rollMaxDeg -> Axis.X
            phi >= 90 - rollMaxDeg -> Axis.Y
            else -> null
        }
    }

    /**
     * Foreshortening of a vertical segment centred at normalised image position [p] (along [axis], (u − c) / f): its
     * image extent along that axis is f·H·k / Z with k = |d_a − d_z·p_a| (d/dZ of u = f·X/Z along the segment's direction
     * d). The roll is left out of d_a (d_a = ± the vertical's in-image length): for a box, the width fills in what the
     * roll takes from the height (a 30° roll with a 0.3 aspect changes the extent by 2 %, cos 30° alone would say 13 %).
     * k = 1 for a level camera anywhere in the picture; cos α at the centre for a camera tilted by α.
     */
    fun foreshortening(v: DoubleArray, axis: Axis, pA: Double): Double {
        val inPlane = sqrt(v[0] * v[0] + v[1] * v[1])
        val comp = if (axis == Axis.X) v[0] else v[1]
        val dA = if (comp >= 0) inPlane else -inPlane
        return abs(dA - v[2] * pA)
    }
}
