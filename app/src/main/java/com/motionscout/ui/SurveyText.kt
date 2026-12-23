package com.motionscout.ui

import com.motionscout.capture.CaptureState
import com.motionscout.motion.OverlayGeometry
import com.motionscout.perf.PerfLevel
import com.motionscout.perf.StorageGuard
import kotlin.math.abs

/** What the line above the picture is about: colours it, and picks the icon. */
enum class Tone { NORMAL, BUSY, PROBLEM }

/** D-065: the camera screen's status in plain words. */
data class SurveyMessage(val title: String, val detail: String? = null, val tone: Tone = Tone.NORMAL)

/** Everything the status depends on, as plain values (so it is tested without a camera). */
data class SurveyFacts(
    /** Pictures are arriving. */
    val running: Boolean = true,
    val cameraError: String? = null,
    /** Why the recogniser did not load; null: it did (or is switched off). */
    val recognitionError: String? = null,
    val storage: StorageGuard.State = StorageGuard.State.OK,
    val saveError: String? = null,
    /** 0..1 while a test clip is recorded. */
    val clip: Double? = null,
    val zoomTest: Boolean = false,
    val auto: Boolean = false,
    val state: CaptureState = CaptureState.SURVEY,
    /** The thing being photographed ("person"), if it has a name. */
    val target: String? = null,
    /** Which way to turn the phone ("right"), while it must be turned. */
    val turn: String? = null,
    /** Moving things on the screen now. */
    val moving: Int = 0,
    /** Objects photographed this session. */
    val photographed: Int = 0,
    val perf: PerfLevel = PerfLevel.FULL,
    val hot: Boolean = false,
)

object SurveyText {
    /** The most urgent thing first: what is broken, then what is going on, then what can be done. */
    fun message(f: SurveyFacts): SurveyMessage {
        val problem = Tone.PROBLEM
        if (f.cameraError != null) return SurveyMessage("The camera is not available", sentence(f.cameraError), problem)
        if (!f.running) return SurveyMessage("Starting the camera…")
        if (f.clip != null) return SurveyMessage("Recording a test clip, ${(f.clip * 100).toInt()} %", "Hold the phone as you normally would.", Tone.BUSY)
        if (f.zoomTest) return SurveyMessage("Zoom test", "Keep the object in the middle.", Tone.BUSY)
        if (f.auto) {
            if (f.storage == StorageGuard.State.FULL) return SurveyMessage("The storage is full", "No photos are taken until there is room.", problem)
            if (f.saveError != null) return SurveyMessage("The last photo was not saved", sentence(f.saveError), problem)
        }
        if (f.recognitionError != null) return SurveyMessage("Objects cannot be recognised", sentence(f.recognitionError), problem)
        val what = f.target?.takeIf { it != "unknown" }?.let { "the $it" } ?: "the moving object"
        if (f.auto) {
            if (f.turn != null) return SurveyMessage("Turn the phone ${f.turn}", "To get $what into the middle for the photo.", Tone.BUSY)
            when (f.state) {
                CaptureState.CANDIDATE -> return SurveyMessage("Getting ready for $what", counted(f), Tone.BUSY)
                CaptureState.ZOOMING -> return SurveyMessage("Zooming in on $what", "Hold the phone still.", Tone.BUSY)
                CaptureState.CAPTURING -> return SurveyMessage("Photographing $what", "Hold the phone still.", Tone.BUSY)
                CaptureState.SURVEY, CaptureState.COOLDOWN -> {}
            }
        }
        val title = when (f.moving) { 0 -> "Nothing is moving"; 1 -> "1 moving object"; else -> "${f.moving} moving objects" }
        val slower = when { f.perf == PerfLevel.FULL -> null; f.hot -> "The phone is hot: working slower"; else -> "Working slower than usual" }
        return SurveyMessage(title, slower ?: if (f.auto) counted(f) else "Tap Start photos: each new object once.")
    }

    private fun counted(f: SurveyFacts) = when (f.photographed) { 0 -> "Each new object is photographed once."; 1 -> "1 object photographed"; else -> "${f.photographed} objects photographed" }

    /** Which way to turn the phone for the aim arrow ([dx], [dy] in the sensor's orientation, [rotation] to upright). */
    fun turn(dx: Double, dy: Double, rotation: Int): String {
        val (x, y) = OverlayGeometry(1, 1, rotation, 1f, 1f).vectorToView(dx.toFloat(), dy.toFloat())
        return if (abs(x) >= abs(y)) (if (x > 0) "right" else "left") else (if (y > 0) "down" else "up")
    }

    private fun sentence(s: String): String = s.trim().replaceFirstChar { it.uppercase() }.let { if (it.isEmpty() || it.last() in ".!?…") it else "$it." }
}
