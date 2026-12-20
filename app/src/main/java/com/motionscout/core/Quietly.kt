package com.motionscout.core

/**
 * Runs [block] and ignores any failure: for best-effort cleanup (close, release, warm-up) where nothing can be done
 * about one. Phase 6 review pass (D-049): replaces `runCatching { … }` with an unused result, which Kotlin 2.5 warns
 * about (12 warnings); same behaviour (every Throwable is caught, as runCatching does).
 */
inline fun ignoreFailure(block: () -> Unit) {
    try { block() } catch (e: Throwable) { /* ignored on purpose */ }
}
