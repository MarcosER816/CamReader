package com.motionscout.perf

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Debug
import android.os.StatFs
import android.os.SystemClock
import androidx.core.content.ContextCompat
import kotlinx.serialization.Serializable

/** Phase 8 (D-051): the export's `perf` block. */
@Serializable
data class PerfReport(
    val policy: DegradeSummary,
    val soak: SoakSummary,
    val storage: String,
    val freeStorageMb: Long?,
)

/**
 * Phase 8 (D-051), on the motion thread after each frame: feeds [DegradePolicy] (every 500 ms), applies its knobs when
 * the level changes, checks free storage (every 10 s) and records a [SoakRow] every 5 s. The Android reads (memory,
 * battery, storage) are cheap at those rates.
 */
class PerfMonitor(
    private val context: Context,
    private val thermalStatus: () -> Int,
    private val headroom: () -> Float,
    private val fps: () -> Double?,
    /** Detection passes so far (all kinds), for the rate between rows. */
    private val detectPasses: () -> Long?,
    private val captures: () -> Int,
    private val galleryEntries: () -> Int,
    private val apply: (PerfKnobs) -> Unit,
    val policy: DegradePolicy = DegradePolicy(),
    val soak: SoakRecorder = SoakRecorder(),
    val storage: StorageGuard = StorageGuard(),
) {
    private val startMs = SystemClock.elapsedRealtime()
    private var lastPolicyMs = Long.MIN_VALUE / 2
    private var lastStorageMs = Long.MIN_VALUE / 2
    private val totals = ArrayDeque<Double>()
    private var lastPasses: Long? = null
    private var lastRowMs: Long? = null
    @Volatile var freeBytes: Long? = null; private set
    val storageState: StorageGuard.State get() = storage.state(freeBytes)

    fun onFrame(totalMs: Double?) {
        val now = SystemClock.elapsedRealtime()
        totalMs?.let { totals.addLast(it); while (totals.size > 150) totals.removeFirst() }
        if (now - lastStorageMs >= 10_000) { lastStorageMs = now; freeBytes = readFreeBytes() }
        if (now - lastPolicyMs >= 500) {
            lastPolicyMs = now
            val before = policy.level
            val after = policy.update(DegradeInput(now - startMs, thermalStatus(), headroom(), fps())) { AppLog.i("PERF", it) }
            if (after != before) apply(policy.knobs)
        }
        if (soak.due(now)) soak.add(row(now))
    }

    private fun row(now: Long): SoakRow {
        val sorted = totals.sorted()
        val passes = detectPasses()
        val hz = if (passes != null && lastPasses != null && lastRowMs != null && now > lastRowMs!!) (passes - lastPasses!!) * 1000.0 / (now - lastRowMs!!) else null
        lastPasses = passes; lastRowMs = now
        val rt = Runtime.getRuntime()
        val battery = try { ContextCompat.registerReceiver(context, null, IntentFilter(Intent.ACTION_BATTERY_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED) } catch (_: Exception) { null }
        val tempC = battery?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)?.takeIf { it != Int.MIN_VALUE }?.let { it / 10.0 }
        val pct = try { context.getSystemService(BatteryManager::class.java)?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)?.takeIf { it in 0..100 } } catch (_: Exception) { null }
        return SoakRow(
            tS = (now - startMs) / 1000.0,
            fps = fps(),
            motionMsMedian = sorted.getOrNull(sorted.size / 2),
            motionMsP95 = if (sorted.isEmpty()) null else sorted[minOf(sorted.size - 1, (sorted.size * 0.95).toInt())],
            detectHz = hz,
            thermal = com.motionscout.camera.ThermalMonitor.name(thermalStatus()),
            headroom = headroom().takeUnless { it.isNaN() },
            batteryTempC = tempC,
            batteryPct = pct,
            level = policy.level.name,
            javaHeapMb = (rt.totalMemory() - rt.freeMemory()) / MB,
            nativeHeapMb = Debug.getNativeHeapAllocatedSize() / MB,
            captures = captures(),
            galleryEntries = galleryEntries(),
            freeStorageMb = freeBytes?.let { it / StorageGuard.MB },
        )
    }

    private fun readFreeBytes(): Long? = try {
        // Photos and clips go to shared storage (MediaStore), on the same volume as the app's external files.
        StatFs((context.getExternalFilesDir(null) ?: context.filesDir).path).availableBytes
    } catch (_: Exception) { null }

    fun report() = PerfReport(policy.summary(), soak.summary(), storageState.name, freeBytes?.let { it / StorageGuard.MB })

    private companion object { const val MB = 1024.0 * 1024.0 }
}
