package com.motionscout.gallery

import kotlinx.serialization.Serializable

/**
 * Bench-only stand-in (tools/bench): the real GallerySelfTest needs Android. ProbeReport only names its result type; the bench
 * never runs it, and ProbeJson ignores the fields of a probe file's "gallery" block.
 */
object GallerySelfTest {
    @Serializable
    class Result
}
