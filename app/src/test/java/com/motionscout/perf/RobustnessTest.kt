package com.motionscout.perf

import com.motionscout.camera.CameraErrors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Phase 8 (D-051): the rotating crash-safe log, the soak record, the storage guard, the camera error words. */
class RobustnessTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun logRotatesAndKeepsTheNewestLines() {
        val log = RotatingLog(tmp.root, maxBytes = 2_000, keep = 3, wallMs = { 0L })
        for (i in 1..200) log.line("T", "line $i ${"x".repeat(20)}")
        val files = log.files()
        assertEquals("3 files at most", 3, files.size)
        files.forEach { assertTrue("${it.name} ${it.length()}", it.length() <= 2_000) }
        val all = log.readAll()
        assertTrue("the newest line is kept", all.trimEnd().endsWith("line 200 ${"x".repeat(20)}"))
        assertFalse("the oldest were rotated away", all.contains("line 1 x"))
        // oldest first, in order
        val nums = Regex("line (\\d+) ").findAll(all).map { it.groupValues[1].toInt() }.toList()
        assertEquals(nums.sorted(), nums)
        assertEquals(nums.last() - nums.first() + 1, nums.size)
    }

    @Test fun logSurvivesAFreshInstance() {
        RotatingLog(tmp.root).line("A", "before the crash")
        val again = RotatingLog(tmp.root)
        assertTrue(again.readAll().contains("A before the crash"))
        again.clear()
        assertEquals("", again.readAll())
    }

    @Test fun crashHandlerWritesTheStackAndCallsThePreviousOne() {
        val log = RotatingLog(tmp.root)
        val before = Thread.getDefaultUncaughtExceptionHandler()
        var handedOn: Throwable? = null
        Thread.setDefaultUncaughtExceptionHandler { _, e -> handedOn = e }
        try {
            log.installCrashHandler()
            val t = Thread({ throw IllegalStateException("boom in test") }, "worker-x")
            t.start(); t.join()
            val text = log.readAll()
            assertTrue(text, text.contains("CRASH uncaught on thread worker-x"))
            assertTrue(text.contains("IllegalStateException: boom in test"))
            assertTrue("stack frames written", text.contains("\tat "))
            assertEquals("boom in test", handedOn?.message)
        } finally { Thread.setDefaultUncaughtExceptionHandler(before) }
    }

    @Test fun logThatCannotWriteDoesNotThrow() {
        val notADir = tmp.newFile("plain")
        RotatingLog(java.io.File(notADir, "sub")).line("T", "nowhere to go") // must not throw
    }

    private fun row(t: Double, fps: Double?, native: Double, thermal: String = "NONE") =
        SoakRow(t, fps, 20.0, 30.0, 9.5, thermal, null, 31.0, 80, "FULL", 40.0, native, 0, 0, 10_000)

    @Test fun soakRecordIsBoundedAndSummarised() {
        val s = SoakRecorder(intervalMs = 5_000, maxRows = 10)
        assertTrue(s.due(0)); assertFalse(s.due(4_999)); assertTrue(s.due(5_000))
        for (i in 0 until 15) s.add(row(i * 5.0, if (i % 5 == 0) 15.0 else 28.0, 100.0 + i * 0.5, if (i > 12) "MODERATE" else "NONE"))
        val sum = s.summary()
        assertEquals(10, sum.rows.size); assertEquals(5, sum.droppedRows)
        assertEquals(45.0, sum.durationS, 1e-9)
        assertEquals(15.0, sum.fpsMin!!, 1e-9)
        assertEquals(0.8, sum.fpsAtLeast20!!, 1e-9)
        // native heap climbs 0.5 MiB per 5 s = 6 MiB per minute
        assertEquals(6.0, sum.nativeHeapSlopeMbPerMin!!, 1e-9)
        assertEquals(listOf("NONE", "MODERATE"), sum.thermalSeen)
        s.clear(); assertTrue(s.summary().rows.isEmpty()); assertNull(s.summary().fpsMedian)
    }

    @Test fun storageGuard() {
        val g = StorageGuard(lowMb = 1_024, stopMb = 300)
        val mb = StorageGuard.MB
        assertEquals(StorageGuard.State.OK, g.state(5_000 * mb))
        assertEquals(StorageGuard.State.LOW, g.state(800 * mb))
        assertEquals(StorageGuard.State.FULL, g.state(299 * mb))
        assertEquals(StorageGuard.State.UNKNOWN, g.state(null))
        assertTrue(g.mayWrite(400 * mb, 50 * mb))
        assertFalse("would go under the stop line", g.mayWrite(320 * mb, 50 * mb))
        assertTrue("unknown does not block", g.mayWrite(null, 50 * mb))
    }

    @Test fun cameraErrorsInWords() {
        val inUse = CameraErrors.describe(androidx.camera.core.CameraState.ERROR_CAMERA_IN_USE)
        assertEquals("CAMERA_IN_USE", inUse.name); assertTrue(inUse.recoverable)
        assertFalse(CameraErrors.describe(androidx.camera.core.CameraState.ERROR_CAMERA_DISABLED).recoverable)
        // every code CameraX 1.7.0 defines (1…8) has its own name
        val names = (1..8).map { CameraErrors.describe(it).name }
        assertEquals(8, names.toSet().size)
        assertTrue(names.none { it.startsWith("UNKNOWN") })
        assertEquals("UNKNOWN(99)", CameraErrors.describe(99).name)
    }
}
