package com.motionscout.camera

import kotlinx.serialization.Serializable

/**
 * Bench-only stand-in (tools/bench): the real CaptureSelfTest needs Android. ProbeReport only names its result type; the bench
 * never runs it, and ProbeJson ignores the fields of a probe file's "camera" block.
 */
object CaptureSelfTest {
    @Serializable
    class Result
}
