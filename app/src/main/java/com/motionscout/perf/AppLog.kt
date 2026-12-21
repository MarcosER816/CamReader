package com.motionscout.perf

import android.content.Context
import android.util.Log
import java.io.File

/**
 * Phase 8 (D-051): the app's event log, in `files/logs/` (private to the app; exported on request from the survey
 * screen). Initialised once per process by MainActivity, which also installs the crash handler. Before that (or in
 * JVM tests) the calls only reach logcat, or nothing.
 */
object AppLog {
    @Volatile var file: RotatingLog? = null; private set

    @Synchronized fun init(context: Context, header: String) {
        if (file != null) return
        file = RotatingLog(File(context.filesDir, "logs")).also { it.installCrashHandler(); it.line("APP", header) }
    }

    fun i(tag: String, msg: String) {
        ignoreLogcat { Log.i(TAG, "$tag $msg") }
        file?.line(tag, msg)
    }

    fun e(tag: String, msg: String, t: Throwable? = null) {
        ignoreLogcat { Log.e(TAG, "$tag $msg", t) }
        val f = file ?: return
        if (t != null) f.error(tag, msg, t) else f.line(tag, "ERROR $msg")
    }

    private inline fun ignoreLogcat(block: () -> Unit) { try { block() } catch (_: Throwable) {} }

    private const val TAG = "MotionScout"
}
