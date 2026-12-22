package com.motionscout.settings

import kotlinx.serialization.Serializable

/**
 * Bench-only stand-in (tools/bench): the real UiSelfTest needs Android. ProbeReport only names its result type; the bench
 * never runs it, and ProbeJson ignores the fields of a probe file's "settings" block.
 */
object UiSelfTest {
    @Serializable
    class Result
}
