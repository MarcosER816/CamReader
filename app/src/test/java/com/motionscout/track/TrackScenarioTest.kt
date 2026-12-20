package com.motionscout.track

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/**
 * Phase 4 proof (D-046): synthetic trajectories (no images) with a still and a panning camera: straight line,
 * constant-turn arcs at 45 and 90°/s, stop-and-go, approaching, receding, a 10-frame and a 2 s occlusion, and two
 * objects crossing (one blob while they overlap). For the shipped
 * tracker: 0 id switches, 0.5 s-ahead centre error below [TrackScenarios.MAX_ERROR] of the box diagonal (median over
 * scored frames), the expected approaching / receding / lateral flag in ≥ 95 % of the scored frames, and a confirmed
 * track on the object in ≥ 95 % of them. The constant-velocity filter alone is printed beside it (the IMM decision).
 * Seeds 1–20 are scored; tuning used seeds 101–110 only.
 */
class TrackScenarioTest {
    private val seeds = 1..20

    private fun row(s: TrackScenarios.Score) = String.format(Locale.US, "%-9s %-5s %-3s  switches %d  coverage %.3f  err median %.3f p90 %.3f  flag %.3f  ttc err %s  frames %d",
        s.kind, if (s.pan) "pan" else "still", if (s.imm) "IMM" else "CV", s.idSwitches, s.coverage, s.errMedian, s.errP90, s.radialOk,
        s.ttcErrMedian?.let { String.format(Locale.US, "%.3f", it) } ?: "–", s.frames)

    @Test fun shippedTrackerPassesAllScenarios() {
        val cfg = TrackerConfig()
        val scores = TrackScenarios.all(seeds, cfg)
        val cv = TrackScenarios.all(seeds, cfg.copy(imm = false))
        println("Phase 4 scenarios, seeds ${seeds.first}–${seeds.last}, X = ${TrackScenarios.MAX_ERROR} of the box diagonal")
        for ((a, b) in scores.zip(cv)) { println(row(a)); println(row(b)) }
        for (s in scores) {
            assertEquals("id switches ${s.kind} pan=${s.pan}", 0, s.idSwitches)
            assertTrue("0.5 s error ${row(s)}", s.errMedian < TrackScenarios.MAX_ERROR)
            assertTrue("flag ${row(s)}", s.radialOk >= 0.95)
            assertTrue("coverage ${row(s)}", s.coverage >= 0.95)
        }
    }

    /**
     * The IMM decision (task 2: "add IMM if tests show CV alone loses turning objects"): the constant-velocity filter
     * alone, at several process-noise levels, on the same seeds. Too little noise lags the 90°/s arc; more noise widens
     * the gates and makes the two crossing objects swap. No setting passes every scenario.
     */
    @Test fun constantVelocityAloneFails() {
        println("CV alone, seeds ${seeds.first}–${seeds.last}: q = singleAccel (acceleration density, sizes/s^1.5), worst median error, failing scenarios")
        for (q in listOf(0.5, 1.0, 2.0, 3.0, 4.0)) {
            val rows = TrackScenarios.all(seeds, TrackerConfig(imm = false, filter = FilterParams(singleAccel = q)))
            val failing = rows.filterNot { TrackScenarios.passes(it) }
            println(String.format(Locale.US, "  q %.1f  worst err median %.3f  id switches %d  ARC90 still %.3f pan %.3f  failing: %s", q,
                rows.maxOf { it.errMedian }, rows.sumOf { it.idSwitches },
                rows.first { it.kind == "ARC90" && !it.pan }.errMedian, rows.first { it.kind == "ARC90" && it.pan }.errMedian,
                failing.joinToString(" ") { "${it.kind}/${if (it.pan) "pan" else "still"}" }.ifEmpty { "none" }))
            assertTrue("CV alone passes every scenario at q $q: revisit D-046", failing.isNotEmpty())
        }
    }
}
