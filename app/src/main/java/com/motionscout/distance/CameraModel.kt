package com.motionscout.distance

import com.motionscout.motion.Intrinsics
import com.motionscout.profile.DeviceCameraProfile
import com.motionscout.profile.LensProfile
import com.motionscout.profile.LensRole
import kotlinx.serialization.Serializable
import kotlin.math.atan
import kotlin.math.max

/**
 * Focal length in pixels of one stream frame (D-048): which physical lens made it, at which zoom ratio, scaled to the
 * frame's size. [fx], [fy] px; [cx], [cy] the principal point in pixel-index coordinates (pixel centres at integers, as
 * [Intrinsics.fromHfov]); [crop] the zoom crop on the lens (1 = its full view); [relSigma] the relative uncertainty of
 * the focal length.
 */
@Serializable
data class FocalPx(
    val lensId: String,
    val zoomRatio: Double,
    val width: Int,
    val height: Int,
    val fx: Double,
    val fy: Double,
    val cx: Double,
    val cy: Double,
    val crop: Double,
    /** "calibration" (LENS_INTRINSIC_CALIBRATION) or "focal length / sensor width" (the nominal fallback). */
    val source: String,
    val relSigma: Double,
) {
    val hFovDeg: Double get() = Math.toDegrees(2 * atan(width / 2.0 / fx))
    fun intrinsics() = Intrinsics(fx, fy, cx, cy)
}

/**
 * The phone's cameras as a pinhole model, all numbers from [DeviceCameraProfile] (MASTER_PROMPT Phase 5 task 1, D-048).
 *  - A lens's own focal length, as a share of its active array: LENS_INTRINSIC_CALIBRATION (f_x / active width) if the
 *    lens publishes it, else f_mm / sensor width (mm) × pixel-array width / active width.
 *  - Zoom: CONTROL_ZOOM_RATIO is relative to the 1.0× field of view, the main lens's (a 2.0× frame shows half the
 *    width). So at zoom z the frame's normalised focal length is z × the main lens's, but never less than the active
 *    lens's own (a lens can't show more than its full view: the ultrawide at the minimum zoom 0.6×).
 *  - Stream: the frame shows that view scaled to its size; a stream of another aspect ratio than the array is a centred
 *    crop of it, so the side that fits whole sets the scale.
 */
class CameraModel(val profile: DeviceCameraProfile) {
    private val main: LensProfile? = profile.lens(LensRole.MAIN) ?: profile.lenses.firstOrNull()

    /** Lens [id] if the frame says which; else the lens the zoom sweep saw active at [zoomRatio]; else the main lens. */
    fun lensFor(id: String?, zoomRatio: Double?): LensProfile? {
        id?.let { want -> profile.lenses.firstOrNull { it.id == want }?.let { return it } }
        if (zoomRatio != null) {
            val byZoom = profile.switchUpRatios.entries.filter { it.value <= zoomRatio + 1e-6 }.maxByOrNull { it.value }?.key
            byZoom?.let { k -> profile.lenses.firstOrNull { it.id == k }?.let { return it } }
        }
        return main
    }

    /** f / active width of [l] (x) and f / active height (y), and whether they come from the calibration. */
    fun normalisedFocal(l: LensProfile): Triple<Double, Double, Boolean>? {
        val aw = l.activeArrayWidth ?: l.pixelArrayWidth ?: return null
        val ah = l.activeArrayHeight ?: l.pixelArrayHeight ?: return null
        val k = l.intrinsics
        if (k != null && k.size >= 2 && k[0] > 0f && k[1] > 0f) return Triple(k[0].toDouble() / aw, k[1].toDouble() / ah, true)
        val f = l.focalLengthMm ?: return null
        val sw = l.sensorWidthMm ?: return null; val sh = l.sensorHeightMm ?: return null
        val pw = l.pixelArrayWidth ?: aw; val ph = l.pixelArrayHeight ?: ah
        // f in pixels of the pixel array (pitch = sensor size / pixel count), as a share of the active array
        return Triple(f.toDouble() / sw * pw / aw, f.toDouble() / sh * ph / ah, false)
    }

    /** Focal length of a [width] × [height] frame from lens [lensId] (or by zoom) at [zoomRatio] (null: the survey zoom). */
    fun focalPx(lensId: String?, zoomRatio: Double?, width: Int, height: Int): FocalPx? {
        val z = zoomRatio ?: profile.zoomRatioMin.toDouble()
        val l = lensFor(lensId, z) ?: return null
        val (nx, ny, calibrated) = normalisedFocal(l) ?: return null
        val ref = main?.let { normalisedFocal(it) }?.first ?: nx
        val nEff = max(nx, z * ref)
        val crop = nEff / nx
        val aw = (l.activeArrayWidth ?: l.pixelArrayWidth)!!.toDouble(); val ah = (l.activeArrayHeight ?: l.pixelArrayHeight)!!.toDouble()
        val aspect = aw / ah
        // The whole array's width and height in frame pixels: the side that fits whole sets the scale.
        val wEq = max(width.toDouble(), height * aspect); val hEq = max(height.toDouble(), width / aspect)
        val fx = nEff * wEq; val fy = ny * crop * hEq
        // Principal point: its offset from the array centre scales with the magnification. Android's (c_x, c_y) put
        // pixel centres at +0.5, so subtract 0.5 for pixel-index coordinates.
        val k = l.intrinsics
        val (ox, oy) = if (calibrated && k != null && k.size >= 4) (k[2] - aw / 2) / aw * crop * wEq to (k[3] - ah / 2) / ah * crop * hEq else 0.0 to 0.0
        return FocalPx(l.id, z, width, height, fx, fy, width / 2.0 + ox - 0.5, height / 2.0 + oy - 0.5, crop,
            if (calibrated) "calibration" else "focal length / sensor width", if (calibrated) CALIBRATED_REL_SIGMA else NOMINAL_REL_SIGMA)
    }

    /** Diagnostics: the focal length of each lens at its own full view and at a few zoom ratios. */
    fun table(width: Int, height: Int, ratios: List<Double>): List<FocalPx> = ratios.mapNotNull { focalPx(null, it, width, height) }

    companion object {
        /**
         * Relative uncertainty of the focal length. Calibrated: the zoom model's own error, up to 2 % on the ultrawide
         * between 0.6× and 1.0× (the HAL's 0.6× is not exactly the lens's 0.612× view, D-048), taken as 1 σ = 1 %.
         * Nominal: the ultrawide's nominal focal length is 2.0 % off its calibration (1453 vs 1425 px), so 3 %.
         */
        const val CALIBRATED_REL_SIGMA = 0.01
        const val NOMINAL_REL_SIGMA = 0.03
    }
}
