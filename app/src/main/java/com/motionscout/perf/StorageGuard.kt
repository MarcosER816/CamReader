package com.motionscout.perf

/**
 * Phase 8 (D-051): free space before writing photos and clips. A capture writes a crop and the full 4096×3072 still
 * (a few MB); a FULL clip ≈ 460 KB per frame (Phase 1). Below [lowMb] the HUD warns; below [stopMb] auto-capture holds
 * and clip recording is refused, so the phone is never filled up by the app.
 */
data class StorageGuard(val lowMb: Long = 1_024, val stopMb: Long = 300) {
    enum class State { OK, LOW, FULL, UNKNOWN }

    fun state(freeBytes: Long?): State = when {
        freeBytes == null || freeBytes < 0 -> State.UNKNOWN
        freeBytes < stopMb * MB -> State.FULL
        freeBytes < lowMb * MB -> State.LOW
        else -> State.OK
    }

    /** May the app write [needBytes] more now? Unknown free space does not block (the write itself reports errors). */
    fun mayWrite(freeBytes: Long?, needBytes: Long = 0): Boolean = freeBytes == null || freeBytes < 0 || freeBytes - needBytes >= stopMb * MB

    companion object { const val MB = 1024L * 1024L }
}
