package com.motionscout.motion

import com.motionscout.pipeline.GyroSample
import kotlin.math.sqrt

/**
 * Is the person holding the phone walking? From the accelerometer (D-043, Mark's idea: "use the information of the phone
 * to know whether the user is moving").
 *
 * The camera alone can't tell a slow walk from a phone swaying in the hand: after the gyro removes the rotation, both
 * leave ≈ 1.2–1.8 work px of parallax over 8 frames in the synthetic scenes. Steps can: each one shakes the phone. Walk
 * detection on phones works best by thresholding the spread of the acceleration (Brajdic & Harle, UbiComp 2013); a
 * regular rhythm at the pace of steps is also required here, so one bump (lifting the phone) is not a walk.
 *
 * Samples: accelerometer, m/s², gravity included (TYPE_ACCELEROMETER), in a [GyroSample] (same layout). The magnitude
 * is used, so the phone's orientation doesn't matter.
 */
class WalkDetector(private val cfg: MotionConfig = MotionConfig()) {
    /** [stdMs2]: spread of |a| over the window; [rhythm]: best autocorrelation at a step's period; [stepHz]: its pace. */
    data class State(val walking: Boolean, val stdMs2: Double, val rhythm: Double, val stepHz: Double)

    private var walking = false

    fun reset() { walking = false }

    /** The state at [tNs] from samples covering about [MotionConfig.walkWindowNs] before it (more are ignored). */
    fun update(samples: List<GyroSample>, tNs: Long): State {
        val s = measure(samples, tNs, cfg) ?: return State(false, 0.0, 0.0, 0.0).also { walking = false }
        // Hysteresis: starting needs clear steps, stopping needs them clearly gone.
        walking = if (walking) s.stdMs2 >= cfg.walkStopStdMs2 && s.rhythm >= cfg.walkStopRhythm
                  else s.stdMs2 >= cfg.walkStartStdMs2 && s.rhythm >= cfg.walkStartRhythm
        return s.copy(walking = walking)
    }

    companion object {
        private const val RATE_HZ = 50.0

        /** Spread and rhythm of |a| over the window ending at [tNs]; null with too few samples (< 25 Hz). */
        fun measure(samples: List<GyroSample>, tNs: Long, cfg: MotionConfig): State? {
            val t0 = tNs - cfg.walkWindowNs
            val win = samples.filter { it.timestampNs in t0..tNs }
            if (win.size < cfg.walkWindowNs / 1e9 * 25) return null
            // The window must be covered from its start (just after start-up there is less: no decision yet).
            if (win.first().timestampNs > t0 + cfg.walkWindowNs / 10 || win.last().timestampNs < tNs - cfg.walkWindowNs / 10) return null
            // |a| on an even 100 Hz grid (sensor events are not evenly spaced), smoothed over 0.1 s, which keeps steps
            // (1–3 Hz) and removes tremor and vibration (zeros at 10, 20, 30 Hz…: an engine's buzz is not a rhythm of
            // steps), then every other sample: 50 Hz.
            val n2 = (cfg.walkWindowNs / 1e9 * 2 * RATE_HZ).toInt()
            val raw = DoubleArray(n2)
            var j = 0
            fun mag(s: GyroSample) = sqrt((s.x * s.x + s.y * s.y + s.z * s.z).toDouble())
            for (i in 0 until n2) {
                val t = t0 + (i * 1e9 / (2 * RATE_HZ)).toLong()
                while (j + 1 < win.size && win[j + 1].timestampNs <= t) j++
                val a = win[j]; val b = win[minOf(j + 1, win.size - 1)]
                val f = if (b.timestampNs == a.timestampNs) 0.0 else ((t - a.timestampNs).toDouble() / (b.timestampNs - a.timestampNs)).coerceIn(0.0, 1.0)
                raw[i] = mag(a) + f * (mag(b) - mag(a))
            }
            val box = (0.1 * 2 * RATE_HZ).toInt()
            val n = (n2 - box + 1) / 2
            val m = DoubleArray(n) { k -> var sum = 0.0; for (q in 0 until box) sum += raw[2 * k + q]; sum / box }
            val mean = m.average()
            for (i in m.indices) m[i] -= mean
            val v = m.sumOf { it * it } / n
            val std = sqrt(v)
            if (v < 1e-12) return State(false, 0.0, 0.0, 0.0)
            // Normalised autocorrelation at lags of one step (0.3–0.8 s: 1.25–3.3 steps/s) or one stride (two steps).
            var best = -1.0; var bestLag = 0
            val lo = (0.3 * RATE_HZ).toInt(); val hi = (1.2 * RATE_HZ).toInt()
            for (lag in lo..minOf(hi, n / 2)) {
                var c = 0.0
                for (i in 0 until n - lag) c += m[i] * m[i + lag]
                val r = c / (n * v) // biased: long lags, with fewer products, can't score high by chance
                if (r > best) { best = r; bestLag = lag }
            }
            return State(false, std, best, if (bestLag == 0) 0.0 else RATE_HZ / bestLag)
        }
    }
}
