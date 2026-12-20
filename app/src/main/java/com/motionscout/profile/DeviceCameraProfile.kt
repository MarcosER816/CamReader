package com.motionscout.profile

import com.motionscout.core.Stats
import com.motionscout.probe.CameraInfoReport
import com.motionscout.probe.ProbeJson
import com.motionscout.probe.ProbeReport
import kotlin.math.atan
import kotlin.math.tan

/**
 * Everything later phases need to know about this phone's cameras, derived ONLY from a probe JSON
 * (docs/proof/phase0_probe.json). No camera number is hardcoded anywhere else in the app.
 */
data class DeviceCameraProfile(
    val logicalCameraId: String,
    val zoomRatioMin: Float,
    val zoomRatioMax: Float,
    val lenses: List<LensProfile>,
    /** Advertised min zoom < 1.0. */
    val ultrawideAdvertised: Boolean,
    /** Live sweep: the ultrawide physical camera was active at the minimum zoom. Null without a sweep. */
    val ultrawideReachableViaZoom: Boolean?,
    /** Live sweep: the telephoto physical camera became active at some zoom. Null without a sweep. */
    val teleReachableViaZoom: Boolean?,
    /** Zoom ratio at which each physical id first became active, sweeping upwards. */
    val switchUpRatios: Map<String, Float>,
    /** Zoom ratio at which each physical id first became active, sweeping downwards. */
    val switchDownRatios: Map<String, Float>,
    /**
     * Largest zoom that still uses optics only (no digital crop beyond what the HAL applies on the
     * longest lens it switched to). Observed tele switch-in ratio if the sweep saw one, else the
     * computed angular ratio of the longest physical lens, else 1.0.
     */
    val opticalMaxZoomRatio: Float,
    val opticalMaxSource: String,
    val medianSwitchLatencyMs: Double?,
    val maxSwitchLatencyMs: Double?,
    val maxJpegSize: Pair<Int, Int>?,
    val maxYuvSize: Pair<Int, Int>?,
    val maxResolutionJpegSize: Pair<Int, Int>?,
    /** SENSOR_INFO_TIMESTAMP_SOURCE == REALTIME: camera timestamps share the gyro clock. */
    val timestampRealtime: Boolean,
    /** A session with two physical streams (ultrawide + tele) configured and delivered frames. */
    val concurrentPhysicalStreams: Boolean?,
) {
    fun lens(role: LensRole): LensProfile? = lenses.firstOrNull { it.role == role }

    companion object {
        fun fromJson(json: String): DeviceCameraProfile = from(ProbeJson.decodeFromString(ProbeReport.serializer(), json))

        fun from(report: ProbeReport): DeviceCameraProfile {
            val cams = requireNotNull(report.cameras) { "probe has no camera section" }
            val logical = pickBackLogical(cams.cameras)
            val zr = logical.zoomRatioRange ?: listOf(1f, logical.maxDigitalZoom ?: 1f)
            val physical = logical.physicalCameraIds.mapNotNull { id -> cams.cameras.firstOrNull { it.id == id } }
                .ifEmpty { listOf(logical) }

            val sweep = report.zoomSweep?.takeIf { it.steps.isNotEmpty() && it.cameraId == logical.id }
            val up = sweep?.steps?.filter { it.direction == "UP" }.orEmpty()
            val down = sweep?.steps?.filter { it.direction == "DOWN" }.orEmpty()
            val firstSeenUp = LinkedHashMap<String, Float>()
            up.forEach { s -> s.settledPhysicalId?.let { firstSeenUp.putIfAbsent(it, s.requestedRatio) } }
            val firstSeenDown = LinkedHashMap<String, Float>()
            down.forEach { s -> s.settledPhysicalId?.let { firstSeenDown.putIfAbsent(it, s.requestedRatio) } }

            // The main lens is the physical camera active at 1.0x; without a sweep, the one whose
            // field of view matches the logical camera's default (1.0x) field of view.
            val atOne = up.firstOrNull { it.requestedRatio == 1.0f }?.settledPhysicalId
            val logicalFov = fovDeg(logical)
            val mainId = atOne
                ?: physical.minByOrNull { p -> val f = fovDeg(p); if (f == null || logicalFov == null) Double.MAX_VALUE else kotlin.math.abs(f.first - logicalFov.first) }?.id
                ?: logical.id
            val main = physical.firstOrNull { it.id == mainId } ?: logical
            val mainTan = fovDeg(main)?.let { tan(Math.toRadians(it.first / 2)) }

            val lenses = physical.map { p ->
                val fov = fovDeg(p)
                val eq = if (fov != null && mainTan != null) (mainTan / tan(Math.toRadians(fov.first / 2))).toFloat() else null
                val role = when {
                    p.id == main.id -> LensRole.MAIN
                    eq == null -> LensRole.OTHER
                    eq < 0.95f -> LensRole.ULTRAWIDE
                    eq > 1.05f -> LensRole.TELE
                    else -> LensRole.OTHER
                }
                LensProfile(
                    id = p.id,
                    role = role,
                    focalLengthMm = p.focalLengthsMm.firstOrNull(),
                    sensorWidthMm = p.sensorPhysicalSizeMm?.getOrNull(0),
                    sensorHeightMm = p.sensorPhysicalSizeMm?.getOrNull(1),
                    pixelArrayWidth = p.pixelArraySize?.getOrNull(0),
                    pixelArrayHeight = p.pixelArraySize?.getOrNull(1),
                    hFovDeg = fov?.first,
                    vFovDeg = fov?.second,
                    zoomEquivalent = eq,
                    intrinsics = p.intrinsicCalibration,
                    minFocusDistanceM = p.minFocusDistanceDiopters?.takeIf { it > 0f }?.let { 1f / it },
                    activeArrayWidth = p.activeArraySize?.let { it[2] - it[0] },
                    activeArrayHeight = p.activeArraySize?.let { it[3] - it[1] },
                    minFocusDiopters = p.minFocusDistanceDiopters,
                    hyperfocalDiopters = p.hyperfocalDistanceDiopters,
                    focusDistanceCalibration = p.focusDistanceCalibration,
                )
            }.sortedBy { it.zoomEquivalent ?: 1f }

            val uw = lenses.firstOrNull { it.role == LensRole.ULTRAWIDE }
            val tele = lenses.lastOrNull { it.role == LensRole.TELE }
            val minStep = up.firstOrNull()
            val uwReach = if (sweep == null) null else uw != null && minStep?.settledPhysicalId == uw.id
            val teleReach = if (sweep == null) null else tele != null && firstSeenUp.containsKey(tele.id)

            val (optMax, optSrc) = when {
                teleReach == true -> firstSeenUp.getValue(tele!!.id) to "observed tele switch-in ratio (sweep)"
                tele?.zoomEquivalent != null && sweep == null -> tele.zoomEquivalent to "computed from tele focal length/sensor (no sweep)"
                else -> 1.0f to "no telephoto reachable: main 1.0x"
            }

            val latencies = sweep?.steps?.mapNotNull { it.switchLatencyMs }.orEmpty()
            val ps = report.physicalStreams
            val concurrent = ps?.let { r ->
                val ids = setOfNotNull(uw?.id, tele?.id)
                if (ids.size < 2) null else r.trials.any { t -> t.physicalIds.toSet() == ids && t.configured && t.framesPerStream.values.all { it > 0 } }
            }

            return DeviceCameraProfile(
                logicalCameraId = logical.id,
                zoomRatioMin = zr[0],
                zoomRatioMax = zr[1],
                lenses = lenses,
                ultrawideAdvertised = zr[0] < 1.0f,
                ultrawideReachableViaZoom = uwReach,
                teleReachableViaZoom = teleReach,
                switchUpRatios = firstSeenUp,
                switchDownRatios = firstSeenDown,
                opticalMaxZoomRatio = optMax,
                opticalMaxSource = optSrc,
                medianSwitchLatencyMs = Stats.median(latencies),
                maxSwitchLatencyMs = latencies.maxOrNull(),
                maxJpegSize = largest(logical.jpegSizes),
                maxYuvSize = largest(logical.yuvSizes),
                maxResolutionJpegSize = largest(logical.jpegSizesMaxRes),
                timestampRealtime = logical.timestampSource == "REALTIME",
                concurrentPhysicalStreams = concurrent,
            )
        }

        /** The back camera with the widest zoom range; logical multi-cameras win ties. */
        internal fun pickBackLogical(cams: List<CameraInfoReport>): CameraInfoReport =
            cams.filter { it.listedInCameraIdList && it.lensFacing == "BACK" }
                .maxWithOrNull(
                    compareBy<CameraInfoReport>(
                        { (it.zoomRatioRange?.let { r -> r[1] / r[0] }) ?: 1f },
                        { if ("LOGICAL_MULTI_CAMERA" in it.capabilities) 1 else 0 },
                    ),
                ) ?: error("no back camera in probe")

        /** Horizontal and vertical field of view in degrees of the ACTIVE array. */
        internal fun fovDeg(c: CameraInfoReport): Pair<Double, Double>? {
            val f = c.focalLengthsMm.firstOrNull() ?: return null
            val phys = c.sensorPhysicalSizeMm ?: return null
            val pa = c.pixelArraySize
            val aa = c.activeArraySize
            val (wFrac, hFrac) = if (pa != null && aa != null) {
                (aa[2] - aa[0]).toDouble() / pa[0] to (aa[3] - aa[1]).toDouble() / pa[1]
            } else 1.0 to 1.0
            val w = phys[0] * wFrac
            val h = phys[1] * hFrac
            return Math.toDegrees(2 * atan(w / (2 * f))) to Math.toDegrees(2 * atan(h / (2 * f)))
        }

        internal fun largest(sizes: List<String>): Pair<Int, Int>? =
            sizes.mapNotNull { s -> s.split('x').takeIf { it.size == 2 }?.let { (w, h) -> w.toIntOrNull()?.let { a -> h.toIntOrNull()?.let { b -> a to b } } } }
                .maxByOrNull { it.first.toLong() * it.second }
    }
}

enum class LensRole { ULTRAWIDE, MAIN, TELE, OTHER }

data class LensProfile(
    val id: String,
    val role: LensRole,
    val focalLengthMm: Float?,
    val sensorWidthMm: Float?,
    val sensorHeightMm: Float?,
    val pixelArrayWidth: Int?,
    val pixelArrayHeight: Int?,
    val hFovDeg: Double?,
    val vFovDeg: Double?,
    /** Zoom ratio that frames like this lens: tan(hFOV_main/2) / tan(hFOV_lens/2). */
    val zoomEquivalent: Float?,
    val intrinsics: List<Float>?,
    val minFocusDistanceM: Float?,
    /** Active array (px): the coordinate system of [intrinsics] when it equals the pre-correction array (D-048). */
    val activeArrayWidth: Int? = null,
    val activeArrayHeight: Int? = null,
    /** LENS_INFO_MINIMUM_FOCUS_DISTANCE (diopters for APPROXIMATE / CALIBRATED); 0 = fixed focus. */
    val minFocusDiopters: Float? = null,
    /** LENS_INFO_HYPERFOCAL_DISTANCE, same units. */
    val hyperfocalDiopters: Float? = null,
    /** LENS_INFO_FOCUS_DISTANCE_CALIBRATION: UNCALIBRATED, APPROXIMATE or CALIBRATED. */
    val focusDistanceCalibration: String? = null,
) {
    /** A lens that can focus (not fixed focus). */
    val hasAutofocus: Boolean get() = (minFocusDiopters ?: 0f) > 0f
}
