package com.motionscout.capture

import kotlinx.serialization.Serializable
import java.time.ZonedDateTime
import java.util.Locale
import java.util.UUID
import kotlin.math.max
import kotlin.math.min

/** What the camera knows of the lens that took a still (from the profile, D-048). */
data class StillLens(
    val id: String?,
    /** Physical focal length (mm). */
    val focalLengthMm: Double?,
    /** The zoom ratio that frames like this lens (its full view): digital zoom = zoom / this. */
    val zoomEquivalent: Double?,
)

/** Everything one capture writes, worked out from the job (pure: the JVM tests check it; CaptureSaver does the I/O). */
class CaptureOutputs(
    val base: String,
    val crop: CropPlan,
    val cropExif: ExifFields,
    val fullExif: ExifFields,
    val sidecar: CaptureSidecar,
) {
    companion object {
        /**
         * [sensorAspect]: width / height of the sensor's crop region in sensor orientation (4:3). [time]: wall-clock time
         * of the still. [saveFull]: the full still is saved too (the setting, default on).
         */
        fun of(job: CaptureJob, sensorAspect: Double, lens: StillLens, time: ZonedDateTime, make: String, model: String, software: String,
               appVersion: String, gitSha: String, saveFull: Boolean, margin: Double = 0.2): CaptureOutputs {
            val s = job.still
            val fr = job.frame
            val zoom = fr.zoom ?: job.plan?.zoom ?: 1.0
            val upright = uprightAspect(sensorAspect, fr.rotationDegrees)
            val analysis = StreamGeom(fr.tracks.width, fr.tracks.height, fr.rotationDegrees, zoom)
            val still = StreamGeom(s.width, s.height, s.rotationDegrees, zoom)
            val crop = CropPlanner.plan(job.boxInStill, s.width, s.height, s.rotationDegrees, margin)
            val label = job.label
            val dist = job.distance
            // an unknown mover is "unknown" in the file name and the sidecar (MASTER_PROMPT §0.5; review D-053)
            val cls = dist?.cls ?: label?.cls?.label
            val base = CaptureNames.base(time, cls, job.trackId)
            // focal length of the still in its own px: the analysis frame's (work px) × the analysis → still scale
            val fxStill = fr.tracks.intrinsics?.fx?.let { it * StillMapping.unitsPerPx(analysis, upright) / StillMapping.unitsPerPx(still, upright) }
            val digital = lens.zoomEquivalent?.takeIf { it > 0 }?.let { max(1.0, zoom / it) }
            val cropZoom = min(s.width.toDouble() / crop.width, s.height.toDouble() / crop.height)
            val description = buildString {
                append("MotionScout ").append(cls ?: "object").append(" #").append(job.trackId)
                dist?.let { append(String.format(Locale.US, " %.1f+-%.1f m", it.rangeM, it.rangeSigmaM)) }
                append(String.format(Locale.US, " zoom %.2fx", zoom))
                lens.id?.let { append(" lens ").append(it) }
            }
            val cam = s.camera
            fun exif(orientation: Int, w: Int, h: Int, f35: Int?, dz: Double?) = ExifFields(make, model, software, time, orientation, w, h,
                lens.focalLengthMm, f35, dz, UUID.randomUUID().toString().replace("-", ""), description,
                exposureTimeNs = cam?.exposureTimeNs, fNumber = cam?.fNumber, iso = cam?.iso)
            // The crop's field of view: same focal length in px over a smaller image (upscaling scales both alike).
            val cropExif = exif(1, crop.outWidth, crop.outHeight, fxStill?.let { CaptureNames.focal35mm(it, crop.width, crop.height) }, digital?.let { it * cropZoom })
            val fullExif = exif(ExifWriter.orientationFor(s.rotationDegrees), s.width, s.height, fxStill?.let { CaptureNames.focal35mm(it, s.width, s.height) }, digital)
            val boxUp = StillMapping.upright(job.boxInStill, still)
            val cropUp = StillMapping.upright(RectD(crop.left.toDouble(), crop.top.toDouble(), crop.right.toDouble(), crop.bottom.toDouble()), still)
            val sidecar = CaptureSidecar(
                appVersion = appVersion, appGitSha = gitSha, createdAtLocal = time.toOffsetDateTime().toString(),
                cropFile = CaptureNames.crop(base), fullFile = if (saveFull) CaptureNames.full(base) else null, trackId = job.trackId,
                cls = cls, classEvidence = label?.evidence, detectorLabel = label?.rawLabel, detectorScore = label?.detScore, region = label?.region?.name,
                distanceM = dist?.rangeM, distanceSigmaM = dist?.rangeSigmaM, depthM = dist?.depthM, distanceShown = dist?.shown ?: false,
                velocityMS = dist?.velocityMS, radial = job.track.motion.radial.name, radialRatePerS = dist?.radialRate, ttcS = job.track.motion.ttcS,
                zoomPlanned = job.plan?.zoom, zoomUsed = fr.zoom, zoomLimit = job.plan?.limit, physicalCameraId = fr.lensId ?: lens.id,
                focalLengthMm = lens.focalLengthMm, fullWidth = still.uprightWidth, fullHeight = still.uprightHeight,
                boxInFull = listOf(boxUp.left, boxUp.top, boxUp.right, boxUp.bottom),
                cropInFull = listOf(cropUp.left, cropUp.top, cropUp.right, cropUp.bottom).map { Math.round(it).toInt() },
                cropUpscale = crop.upscale, clipped = crop.clipped, predictedMs = job.predictedMs, predictSigmaPx = job.predictSigmaPx,
                stillClockMismatch = job.clockMismatch, stateMs = job.stateMs, aimed = job.aimed,
                exposurePlan = job.exposure, frameExposureMs = fr.exposureNs?.let { it / 1e6 }, frameIso = fr.iso,
                stillExposureMs = cam?.exposureTimeNs?.let { it / 1e6 }, stillIso = cam?.iso, stillFNumber = cam?.fNumber,
                shot = job.shot, sharpness = job.sharpness, sharedStill = job.sharedStill, togetherWith = job.with?.let { fr.labels[it.id]?.cls?.label },
            )
            return CaptureOutputs(base, crop, cropExif, fullExif, sidecar)
        }

        /** Width / height of the crop region seen upright: a sensor mounted at 90° or 270° turns 4:3 into 3:4. */
        fun uprightAspect(sensorAspect: Double, rotationDegrees: Int) = if (rotationDegrees % 180 == 0) sensorAspect else 1 / sensorAspect
    }
}

/** One saved capture, for the HUD, the export and (Phase 7) the seen-gallery. */
@Serializable
data class CaptureRecord(
    val base: String,
    val trackId: Int,
    val cls: String?,
    val distanceM: Double?,
    val distanceSigmaM: Double?,
    val zoom: Double?,
    val physicalCameraId: String?,
    val cropUri: String?,
    val fullUri: String?,
    val sidecarUri: String?,
    val cropPx: List<Int>,
    val saveMs: Double,
    val error: String? = null,
)
