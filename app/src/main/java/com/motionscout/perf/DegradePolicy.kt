package com.motionscout.perf

import kotlinx.serialization.Serializable
import kotlin.math.max

/**
 * Phase 8 (D-051): how hard the app works. FULL is the normal mode; each step down lowers the rates of the stages that
 * cost most but are not needed every frame, and keeps motion and tracking at the full frame rate (they find the
 * objects; MASTER_PROMPT: flow + tracking ≥ 20 FPS, detection ≥ 8–10 Hz while it can).
 */
enum class PerfLevel { FULL, REDUCED, LOW, MINIMAL }

/** What a level sets. Frames are analysis frames (30 fps on this phone). */
@Serializable
data class PerfKnobs(
    /** A full-frame detection pass every this many frames (1 = up to 30 Hz, as fast as the detector answers). */
    val detectEveryFrames: Int,
    /** Scene model every this many frames. */
    val sceneEveryFrames: Int,
    /** Open-vocabulary model on every n-th full pass (it is the slower model). */
    val openVocabEveryPasses: Int,
    /** Change stage width cap (small objects; 1280 → 640 is a quarter of the pixels). */
    val changeMaxWidth: Int,
    /** Appearance crops (Phase 7): every this many frames, at most [embedPerFrame] tracks. */
    val embedEveryFrames: Int,
    val embedPerFrame: Int,
    /** D-061: full-frame passes with the full-size detector (else 640 px, a third of the work). */
    val detectFullRes: Boolean = false,
) {
    companion object {
        fun of(level: PerfLevel): PerfKnobs = when (level) {
            PerfLevel.FULL -> PerfKnobs(1, 15, 6, 1280, 2, 2, detectFullRes = true)
            // Detection at 15 Hz (it leads the tracking, D-059) and at 640 px; the helpers slow down.
            PerfLevel.REDUCED -> PerfKnobs(2, 30, 6, 1280, 4, 1)
            // Detection 10 Hz; small-object change stage at 640 (D-036's earlier width).
            PerfLevel.LOW -> PerfKnobs(3, 45, 8, 640, 6, 1)
            // Detection 5 Hz, open vocabulary rarely: the phone is hot.
            PerfLevel.MINIMAL -> PerfKnobs(6, 90, 12, 640, 10, 1)
        }
    }
}

data class DegradeConfig(
    /**
     * Motion FPS below this for [slowForMs] → one level down (MASTER_PROMPT: flow + tracking ≥ 20 FPS). D-059: 24, since the
     * detector now uses the GPU as often as it can and the motion stage shares it: the detector gives way first.
     */
    val minFps: Double = 24.0,
    val slowForMs: Long = 5_000,
    /** Motion FPS at or above this for [fastForMs] gives one performance step back. */
    val recoverFps: Double = 27.0,
    val fastForMs: Long = 30_000,
    /** Performance alone lowers at most to this level (heat may go further). */
    val maxPerfLevel: PerfLevel = PerfLevel.LOW,
    /** A lower need must hold this long before one level comes back (no flapping at a threshold). */
    val holdDownMs: Long = 30_000,
    /** Thermal headroom forecast (1.0 = throttling) at which the policy acts before the status changes. */
    val headroomReduced: Float = 0.85f,
    val headroomLow: Float = 1.0f,
)

/** One look at the phone: PowerManager thermal status (0 NONE … 6 SHUTDOWN), headroom forecast (NaN: none), motion FPS. */
data class DegradeInput(val nowMs: Long, val thermalStatus: Int, val headroom: Float, val fps: Double?)

@Serializable
data class DegradeSummary(
    val level: String,
    val reason: String,
    val knobs: PerfKnobs,
    /** Level changes with their time (ms since start) and reason, last 50. */
    val changes: List<String>,
    /** Milliseconds spent at each level. */
    val msAt: Map<String, Long>,
)

/**
 * Phase 8 (D-051): picks the level from heat (PowerManager status and headroom) and from the measured frame rate.
 * - Heat: MODERATE → REDUCED, SEVERE → LOW, CRITICAL and above → MINIMAL; a headroom forecast ≥ 0.85 asks for at least
 *   REDUCED and ≥ 1.0 for LOW, before the status changes.
 * - Speed: motion FPS under 20 for 5 s → one step down (at most to LOW); ≥ 25 for 30 s → one step back.
 * - Going down is immediate; coming back is one level at a time, after the lower need has held for 30 s.
 * Pure: the caller feeds it (motion thread), tests drive it with a fake clock; [summary] may be read from any thread.
 */
class DegradePolicy(val cfg: DegradeConfig = DegradeConfig()) {
    var level = PerfLevel.FULL; private set
    var reason = "normal"; private set
    private var perfSteps = 0
    private var slowSince: Long? = null
    private var fastSince: Long? = null
    private var lowerSince: Long? = null
    private var startMs: Long? = null
    private var lastMs: Long? = null
    private val changes = ArrayDeque<String>()
    private val msAt = LinkedHashMap<String, Long>()

    val knobs: PerfKnobs get() = PerfKnobs.of(level)

    fun thermalLevel(status: Int, headroom: Float): PerfLevel {
        val byStatus = when {
            status >= 4 -> PerfLevel.MINIMAL // CRITICAL, EMERGENCY, SHUTDOWN
            status == 3 -> PerfLevel.LOW // SEVERE
            status == 2 -> PerfLevel.REDUCED // MODERATE
            else -> PerfLevel.FULL // NONE, LIGHT
        }
        val byHeadroom = when {
            headroom.isNaN() -> PerfLevel.FULL
            headroom >= cfg.headroomLow -> PerfLevel.LOW
            headroom >= cfg.headroomReduced -> PerfLevel.REDUCED
            else -> PerfLevel.FULL
        }
        return maxOf(byStatus, byHeadroom)
    }

    /** One update; returns the level in force. Changes are logged with [log]. */
    @Synchronized fun update(i: DegradeInput, log: (String) -> Unit = {}): PerfLevel {
        val start = startMs ?: i.nowMs.also { startMs = it }
        lastMs?.let { msAt.merge(level.name, max(0L, i.nowMs - it), Long::plus) }
        lastMs = i.nowMs

        // Speed: count slow and fast stretches.
        val fps = i.fps
        if (fps != null && fps < cfg.minFps) {
            fastSince = null
            val since = slowSince ?: i.nowMs.also { slowSince = it }
            if (i.nowMs - since >= cfg.slowForMs && perfSteps < cfg.maxPerfLevel.ordinal) { perfSteps++; slowSince = i.nowMs }
        } else if (fps != null && fps >= cfg.recoverFps) {
            slowSince = null
            val since = fastSince ?: i.nowMs.also { fastSince = it }
            if (i.nowMs - since >= cfg.fastForMs && perfSteps > 0) { perfSteps--; fastSince = i.nowMs }
        } else { slowSince = null; fastSince = null }

        val heat = thermalLevel(i.thermalStatus, i.headroom)
        val byPerf = PerfLevel.entries[perfSteps]
        val need = maxOf(heat, byPerf)
        val why = when {
            need == PerfLevel.FULL -> "normal"
            heat >= byPerf -> "heat: status ${i.thermalStatus}" + (if (!i.headroom.isNaN()) String.format(java.util.Locale.US, ", headroom %.2f", i.headroom) else "")
            else -> String.format(java.util.Locale.US, "slow: %.1f fps", fps ?: Double.NaN)
        }
        when {
            need > level -> { lowerSince = null; set(need, why, i.nowMs - start, log) }
            need < level -> {
                val since = lowerSince ?: i.nowMs.also { lowerSince = it }
                if (i.nowMs - since >= cfg.holdDownMs) { lowerSince = i.nowMs; set(PerfLevel.entries[level.ordinal - 1], "recovered ($why)", i.nowMs - start, log) }
            }
            else -> lowerSince = null
        }
        return level
    }

    private fun set(l: PerfLevel, why: String, atMs: Long, log: (String) -> Unit) {
        val line = "${atMs / 1000}s ${level.name} → ${l.name}: $why"
        level = l; reason = why
        changes.addLast(line); while (changes.size > 50) changes.removeFirst()
        log("perf $line")
    }

    @Synchronized fun summary() = DegradeSummary(level.name, reason, knobs, changes.toList(), LinkedHashMap(msAt))
}
