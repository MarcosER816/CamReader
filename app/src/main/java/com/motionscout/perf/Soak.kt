package com.motionscout.perf

import kotlinx.serialization.Serializable

/**
 * Phase 8 (D-051): one row of the soak record, every [SoakRecorder.intervalMs]. Memory in MiB (Java heap in use, native
 * heap allocated), temperatures in °C, frame times in ms.
 */
@Serializable
data class SoakRow(
    val tS: Double,
    val fps: Double?,
    val motionMsMedian: Double?,
    val motionMsP95: Double?,
    val detectHz: Double?,
    val thermal: String,
    val headroom: Float?,
    val batteryTempC: Double?,
    val batteryPct: Int?,
    val level: String,
    val javaHeapMb: Double,
    val nativeHeapMb: Double,
    val captures: Int,
    val galleryEntries: Int,
    val freeStorageMb: Long?,
)

@Serializable
data class SoakSummary(
    val intervalMs: Long,
    val rows: List<SoakRow>,
    val durationS: Double,
    val fpsMin: Double?,
    val fpsMedian: Double?,
    /** Share of rows with motion FPS ≥ 20 (MASTER_PROMPT's flow + tracking target). */
    val fpsAtLeast20: Double?,
    val detectHzMedian: Double?,
    val javaHeapStartMb: Double?,
    val javaHeapEndMb: Double?,
    val nativeHeapStartMb: Double?,
    val nativeHeapEndMb: Double?,
    val nativeHeapMaxMb: Double?,
    /** Least-squares slope of the native heap over the run, MiB per minute (a leak shows as a steady climb). */
    val nativeHeapSlopeMbPerMin: Double?,
    val thermalSeen: List<String>,
    val droppedRows: Int,
)

/** A bounded record of [SoakRow]s (1 h at 5 s; older rows are dropped and counted). Thread-safe. */
class SoakRecorder(val intervalMs: Long = 5_000, private val maxRows: Int = 720) {
    private val rows = ArrayDeque<SoakRow>()
    private var lastMs: Long? = null
    private var dropped = 0

    /** True when a new row is due at [nowMs]; the caller then builds the row and calls [add]. */
    @Synchronized fun due(nowMs: Long): Boolean {
        val l = lastMs
        if (l != null && nowMs - l < intervalMs) return false
        lastMs = nowMs; return true
    }

    @Synchronized fun add(r: SoakRow) {
        rows.addLast(r)
        while (rows.size > maxRows) { rows.removeFirst(); dropped++ }
    }

    @Synchronized fun clear() { rows.clear(); lastMs = null; dropped = 0 }

    @Synchronized fun summary(): SoakSummary {
        val list = rows.toList()
        val fps = list.mapNotNull { it.fps }.sorted()
        val det = list.mapNotNull { it.detectHz }.sorted()
        fun med(v: List<Double>) = if (v.isEmpty()) null else v[v.size / 2]
        val slope = if (list.size < 3) null else {
            val xs = list.map { it.tS / 60.0 }; val ys = list.map { it.nativeHeapMb }
            val mx = xs.average(); val my = ys.average()
            val sxx = xs.sumOf { (it - mx) * (it - mx) }
            if (sxx <= 0) null else xs.indices.sumOf { (xs[it] - mx) * (ys[it] - my) } / sxx
        }
        return SoakSummary(
            intervalMs, list, if (list.size < 2) 0.0 else list.last().tS - list.first().tS,
            fps.firstOrNull(), med(fps), if (fps.isEmpty()) null else fps.count { it >= 20.0 }.toDouble() / fps.size, med(det),
            list.firstOrNull()?.javaHeapMb, list.lastOrNull()?.javaHeapMb, list.firstOrNull()?.nativeHeapMb, list.lastOrNull()?.nativeHeapMb,
            list.maxOfOrNull { it.nativeHeapMb }, slope, list.map { it.thermal }.distinct(), dropped,
        )
    }
}
