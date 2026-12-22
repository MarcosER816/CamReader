package com.motionscout.track

import com.motionscout.motion.AttachedMap
import com.motionscout.motion.MotionResult
import kotlin.math.hypot

/**
 * D-062: does the camera itself go somewhere (somebody walks or rides with it), told from the picture alone? One plane's
 * motion then fits only a part of the background: near and far things shift differently, and a large share of what
 * belongs to no followed object still moves after the camera's motion is taken off. Measured on the 14 clips: 0.45–0.81
 * with a travelling camera, at most 0.27 with one that stands or only turns. The epipole and the step detector say so
 * too, but late (24 % of the frames of somebody walking behind two people, the first after a second) or not at all (no
 * motion sensors, riding); until then a person who walks along with the camera, and stays where they are in the
 * picture, was not believed to move.
 */
class TravelSense(private val share: Double, private val px: Double = 0.3, private val frames: Int = 9) {
    private val last = ArrayDeque<Double>()
    /** The share of the last frame that had enough background to tell. */
    var now = 0.0; private set

    fun reset() { last.clear(); now = 0.0 }

    /** [flow]: residual flow of a [w] × [h] picture; [objects]: x, y, w, h of the followed things, which are no background; [pairS]: time (s) between the two pictures. */
    fun onFrame(flow: FloatArray?, w: Int, h: Int, objects: List<DoubleArray>, fixed: AttachedMap?, pairS: Double = ObjectFollower.FRAME_S): Boolean {
        val st = MotionResult.FLOW_STEP; val gw = w / st; val gh = h / st
        if (share <= 0 || flow == null || flow.size != 2 * gw * gh) return false
        var n = 0; var moving = 0; var all = 0; val far = px * (pairS / ObjectFollower.FRAME_S).coerceIn(0.5, 10.0)
        for (j in EVERY / 2 until gh step EVERY) for (i in EVERY / 2 until gw step EVERY) {
            all++
            val x = (i + 0.5) * st; val y = (j + 0.5) * st
            if (objects.any { x >= it[0] - PAD && x <= it[0] + it[2] + PAD && y >= it[1] - PAD && y <= it[1] + it[3] + PAD } || fixed?.staysAt(x, y) == true) continue
            val k = 2 * (j * gw + i); n++
            if (hypot(flow[k], flow[k + 1]) > far) moving++
        }
        if (n < LEAST * all) return false
        now = moving.toDouble() / n
        last.addLast(now); while (last.size > frames) last.removeFirst()
        return last.size == frames && last.sorted()[frames / 2] >= share
    }

    private companion object {
        /** Every how many-th flow vector is looked at. */
        const val EVERY = 4
        /** Work px around an object that are not background either. */
        const val PAD = 4.0
        /** Share of the picture that has to be background. */
        const val LEAST = 0.15
    }
}
