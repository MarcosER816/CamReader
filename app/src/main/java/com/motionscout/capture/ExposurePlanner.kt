package com.motionscout.capture

import kotlinx.serialization.Serializable
import kotlin.math.ceil
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Per-object camera settings for the still (Mark, 2026-12-21: "adjust focus, ISO, shutter speed … for a better image of
 * the object when taking it with the zoom", "automatically for each object"; D-054). Times in ns, speeds and sizes in
 * analysis-frame px of the frame the plan is made on (the zoomed frames: tracks are carried through the zoom).
 */
@Serializable
data class ExposureConfig(
    /** Plan a shutter for each object; off: the still is taken with the camera's own AE, as before. */
    val enabled: Boolean = true,
    /**
     * Motion blur allowed in the still, as a share of the crop's longer side (the saved photo shows the crop, so blur
     * matters relative to it: 0.5 % is 3.2 px of a 640 px crop). Never below [minBlurStillPx] still pixels.
     */
    val blurFraction: Double = 0.005,
    val minBlurStillPx: Double = 1.0,
    /** ISO ceiling when the camera does not report its largest analog ISO (above that the gain is digital: it raises the noise with the signal). */
    val isoCap: Int = 1600,
    /** Darker than AE chose, at most this many EV, when the ISO ceiling stops the shutter getting short enough. */
    val maxUnderEv: Double = 1.0,
    /** Act only when AE's exposure is at least this many times the motion limit (≥ 1/3 EV: smaller is not worth a change). */
    val minGainToAct: Double = 1.25,
    /**
     * After AF: wait up to this long for AE (metering on the object) to settle before reading its exposure. AE mostly
     * settles during the AF scan already; the waits below delay the still, and a fast object may leave the zoomed view.
     */
    val aeSettleNs: Long = 200_000_000L,
    /** After asking for the settings: wait up to this long for the frames to show them (else the still is taken anyway). */
    val applyWaitNs: Long = 300_000_000L,
    /** An object leaving the frame sooner than this (s) gets no new settings: no time to wait for them. */
    val minExitS: Double = 0.6,
    /** Relative difference of a frame's exposure (and ISO, manual) to the plan's that counts as applied. */
    val applyTolerance: Double = 0.15,
)

/** What the camera allows (from CameraCharacteristics); null fields: not reported. */
@Serializable
data class SensorLimits(
    val exposureMinNs: Long,
    val exposureMaxNs: Long,
    val isoMin: Int,
    val isoMax: Int,
    /** SENSOR_MAX_ANALOG_SENSITIVITY: up to this ISO all gain is analog. */
    val maxAnalogIso: Int?,
    /** REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR: AE can be turned off and exposure and ISO set. */
    val manualSensor: Boolean,
    /** CONTROL_AE_AVAILABLE_PRIORITY_MODES lists SENSOR_EXPOSURE_TIME_PRIORITY (API 36): AE keeps a chosen shutter (used without MANUAL_SENSOR). */
    val shutterPriority: Boolean,
    /** LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION lists ON. */
    val ois: Boolean,
)

enum class ExposureMode {
    /** Nothing changed: the camera's AE (metered on the object) is already short enough, or nothing can be set. */
    AUTO,
    /** AE on, shutter fixed: the camera picks the ISO (CONTROL_AE_PRIORITY_MODE_SENSOR_EXPOSURE_TIME_PRIORITY). */
    SHUTTER_PRIORITY,
    /** AE off: shutter and ISO set by the app, frame duration kept at the survey's 30 fps. */
    MANUAL,
}

@Serializable
data class ExposurePlan(
    val mode: ExposureMode,
    /** The object's speed in the frame (px/s) and the blur allowed (px), analysis px. */
    val speedPxS: Double,
    val blurBudgetPx: Double,
    /** What AE was using (metered on the object) when the plan was made. */
    val aeExposureNs: Long?,
    val aeIso: Int?,
    /** What the still is asked for (null: left to AE). */
    val exposureNs: Long?,
    val iso: Int?,
    /** Expected blur (px, analysis) with AE's shutter and with the plan's. */
    val aeBlurPx: Double?,
    val planBlurPx: Double?,
    /** EV darker than AE's choice (only when the ISO ceiling is reached). */
    val underEv: Double = 0.0,
    /** What stopped the shutter getting as short as the motion asks: "iso ceiling", "shortest exposure"; null: nothing. */
    val limitedBy: String? = null,
    /** OIS asked for during the capture. */
    val ois: Boolean = false,
    val reason: String,
) {
    /** For the HUD: "1/1000 s ISO 800 (manual)". */
    fun describe(): String {
        val e = exposureNs ?: aeExposureNs
        val s = e?.let { if (it >= 1e9) String.format(java.util.Locale.US, "%.1f s", it / 1e9) else "1/${Math.round(1e9 / it)} s" } ?: "auto"
        val i = iso ?: if (mode == ExposureMode.SHUTTER_PRIORITY) null else aeIso // shutter priority: the camera picks it
        return "$s ISO ${i ?: "auto"} (${mode.name.lowercase().replace('_', ' ')})"
    }
}

object ExposurePlanner {
    /**
     * The settings for one object. [speedPxS]: its speed in the frame; [cropLongPx]: the longer side of the crop that
     * will be saved (box + margin); [stillPxPerPx]: still px per analysis px (for the 1-still-pixel floor; null: none);
     * [aeExposureNs] / [aeIso]: what AE uses now. Keeps AE's brightness (exposure × ISO), shortening the shutter to the
     * motion limit and raising the ISO to match, up to the analog ceiling; past it, up to [ExposureConfig.maxUnderEv]
     * darker, then a longer shutter than the motion asks.
     */
    fun plan(speedPxS: Double, cropLongPx: Double, stillPxPerPx: Double?, aeExposureNs: Long?, aeIso: Int?, limits: SensorLimits?, cfg: ExposureConfig = ExposureConfig()): ExposurePlan {
        val floor = stillPxPerPx?.takeIf { it > 0 }?.let { cfg.minBlurStillPx / it } ?: 0.0
        val budget = max(cfg.blurFraction * cropLongPx, floor)
        val aeBlur = aeExposureNs?.let { speedPxS * it / 1e9 }
        fun auto(reason: String) = ExposurePlan(ExposureMode.AUTO, speedPxS, budget, aeExposureNs, aeIso, null, null, aeBlur, aeBlur, reason = reason)
        if (!cfg.enabled) return auto("off")
        if (aeExposureNs == null || aeIso == null || aeExposureNs <= 0 || aeIso <= 0) return auto("AE values unknown")
        if (limits == null || (!limits.manualSensor && !limits.shutterPriority)) return auto("no manual exposure on this camera")
        if (speedPxS <= 1e-9 || budget <= 0) return auto("object still")
        val motionNs = budget / speedPxS * 1e9
        if (aeExposureNs <= motionNs * cfg.minGainToAct) return auto("AE shutter sharp enough")

        val product = aeExposureNs.toDouble() * aeIso // brightness to keep: exposure × ISO
        val ceiling = max(min(limits.isoMax, limits.maxAnalogIso ?: cfg.isoCap), aeIso) // never below AE's own ISO
        var limitedBy: String? = null
        var e = max(motionNs, limits.exposureMinNs.toDouble())
        if (e > motionNs) limitedBy = "shortest exposure"
        var iso = product / e
        when {
            iso < limits.isoMin -> { iso = limits.isoMin.toDouble(); e = max(product / iso, limits.exposureMinNs.toDouble()) } // bright: even shorter
            iso > ceiling -> {
                iso = ceiling.toDouble()
                // keep the brightness if the shutter allows; else darker, at most maxUnderEv; then a longer shutter
                e = max(motionNs, product / (iso * 2.0.pow(cfg.maxUnderEv)))
                limitedBy = "iso ceiling"
            }
        }
        e = e.coerceIn(limits.exposureMinNs.toDouble(), limits.exposureMaxNs.toDouble())
        val isoInt = ceil(iso - 1e-9).toInt().coerceIn(limits.isoMin, limits.isoMax)
        val under = max(0.0, ln(product / (e * isoInt)) / ln(2.0))
        val eNs = kotlin.math.floor(e).toLong() // down: rounding up could put the blur a hair over the budget (D-055 review)
        // Manual first: the still can go as soon as the camera has the settings (the still request carries them);
        // shutter priority leaves the ISO to AE, which then needs frames to converge (a longer wait).
        val mode = if (limits.manualSensor) ExposureMode.MANUAL else ExposureMode.SHUTTER_PRIORITY
        return ExposurePlan(
            mode, speedPxS, budget, aeExposureNs, aeIso, eNs, if (mode == ExposureMode.MANUAL) isoInt else null,
            aeBlur, speedPxS * eNs / 1e9, if (mode == ExposureMode.MANUAL) Math.round(under * 100) / 100.0 else 0.0,
            limitedBy, limits.ois, reason = "motion",
        )
    }
}
