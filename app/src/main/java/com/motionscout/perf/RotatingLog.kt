package com.motionscout.perf

import java.io.File
import java.io.FileOutputStream
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Phase 8 (D-051): an app log that survives a crash. Each line is appended and flushed to `<name>.log` in [dir] at
 * once (the file is closed after every line, so nothing waits in a buffer when the process dies). Past [maxBytes] the
 * file rotates: `<name>.log` → `<name>.1.log` → … → `<name>.<keep-1>.log`, the oldest is deleted. Lines are events
 * (start, stop, errors, level changes, captures), not per frame, so the cost per line does not matter.
 */
class RotatingLog(
    val dir: File,
    val name: String = "motionscout",
    val maxBytes: Long = 512 * 1024,
    val keep: Int = 3,
    private val wallMs: () -> Long = System::currentTimeMillis,
) {
    init { require(keep >= 1) }
    private val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)

    fun file(i: Int): File = File(dir, if (i == 0) "$name.log" else "$name.$i.log")

    /** The log files from oldest to newest (only those that exist). */
    fun files(): List<File> = (keep - 1 downTo 0).map(::file).filter { it.exists() }

    @Synchronized fun line(tag: String, msg: String) {
        try {
            dir.mkdirs()
            val text = "${fmt.format(Date(wallMs()))} $tag $msg\n".toByteArray()
            val f = file(0)
            if (f.exists() && f.length() + text.size > maxBytes) rotate()
            FileOutputStream(f, true).use { it.write(text); it.fd.sync() }
        } catch (_: Exception) {
            // A log that cannot write must not take the app down (full disk, removed storage).
        }
    }

    /** A throwable with its stack trace, as lines. */
    fun error(tag: String, msg: String, t: Throwable) {
        val sw = StringWriter(); t.printStackTrace(PrintWriter(sw))
        line(tag, "$msg\n$sw".trimEnd())
    }

    private fun rotate() {
        file(keep - 1).delete()
        for (i in keep - 2 downTo 0) { val f = file(i); if (f.exists()) f.renameTo(file(i + 1)) }
    }

    /** Every file's text, oldest first (for the export). */
    @Synchronized fun readAll(): String = files().joinToString("") { it.readText() }

    @Synchronized fun clear() { for (i in 0 until keep) file(i).delete() }

    /**
     * Writes uncaught exceptions to the log (synchronously, before the process dies) and then hands them to the
     * handler that was there before (Android's, which shows the crash dialog and ends the process).
     */
    fun installCrashHandler() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { th, e ->
            error("CRASH", "uncaught on thread ${th.name}", e)
            previous?.uncaughtException(th, e)
        }
    }
}
