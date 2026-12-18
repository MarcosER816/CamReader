package com.motionscout.profile

import com.motionscout.probe.ProbeReport

/** Human-readable key findings for the Diagnostics screen. Pure Kotlin. */
object ProfileSummary {
    fun lines(r: ProbeReport): List<String> {
        val out = ArrayList<String>()
        out += "${r.device.manufacturer} ${r.device.model} (${r.device.device}) · Android ${r.device.release} / SDK ${r.device.sdkInt} · SoC ${r.device.socModel}"
        if (r.cameras != null) {
            val p = runCatching { DeviceCameraProfile.from(r) }.getOrElse { out += "profile error: ${it.message}"; return out }
            out += "cameraIdList=${r.cameras.cameraIdList}  back logical=${p.logicalCameraId}"
            out += "zoom range ${p.zoomRatioMin}…${p.zoomRatioMax} (ultrawide advertised: ${yn(p.ultrawideAdvertised)})"
            p.lenses.forEach { l ->
                out += "  ${l.role} id=${l.id} f=${l.focalLengthMm}mm hFOV=${l.hFovDeg?.let { "%.1f°".format(it) }} ≈${l.zoomEquivalent?.let { "%.2f×".format(it) }} " +
                    "${l.pixelArrayWidth}x${l.pixelArrayHeight} minFocus=${l.minFocusDistanceM?.let { "%.2fm".format(it) }}"
            }
            out += "ultrawide via zoom: ${yn(p.ultrawideReachableViaZoom)} · tele via zoom: ${yn(p.teleReachableViaZoom)}"
            if (p.switchUpRatios.isNotEmpty()) out += "switch-in ratios up=${p.switchUpRatios} down=${p.switchDownRatios}"
            out += "optical max zoom = ${"%.2f".format(p.opticalMaxZoomRatio)}× (${p.opticalMaxSource})"
            p.medianSwitchLatencyMs?.let { out += "lens switch latency median ${"%.0f".format(it)} ms, max ${"%.0f".format(p.maxSwitchLatencyMs)} ms" }
            out += "max JPEG ${p.maxJpegSize?.let { "${it.first}x${it.second}" }} · max YUV ${p.maxYuvSize?.let { "${it.first}x${it.second}" }} · max-res JPEG ${p.maxResolutionJpegSize?.let { "${it.first}x${it.second}" } ?: "none"}"
            out += "timestamps REALTIME: ${yn(p.timestampRealtime)} · uw+tele concurrent physical streams: ${yn(p.concurrentPhysicalStreams)}"
            out += "concurrent camera id sets: ${r.cameras.concurrentCameraIdSets}"
        }
        r.cameraX?.let { out += "CameraX back id=${it.backCameraIdUsedByCameraX} zoom ${it.backZoomMin}…${it.backZoomMax}${it.error?.let { e -> " ERR $e" } ?: ""}" }
        r.gyro?.let { out += "gyro ${it.name}: ${it.measuredRateHz?.let { h -> "%.0f Hz".format(h) }}, arrival-timestamp ${it.medianArrivalMinusTimestampMs?.let { d -> "%.1f ms".format(d) }}" }
        r.openCv?.let { out += "OpenCV ${it.version}: pass=${it.pass} LK+H ${it.lkHomographyMedianMs?.let { m -> "%.1f".format(m) }} ms, DIS320 ${it.disUltrafast320MedianMs?.let { m -> "%.1f".format(m) }} ms${it.error?.let { e -> " ERR $e" } ?: ""}" }
        r.liteRt?.let { lr ->
            out += "LiteRT accelerators: ${lr.availableAccelerators}${lr.error?.let { " ERR $it" } ?: ""}"
            lr.runs.forEach { run ->
                out += if (run.ok) "  ${run.model} ${run.accelerator}: ${"%.1f".format(LiteRtTiming.endToEndMs(run))} ms/frame (write+run+read), full accel=${run.fullyAccelerated}, matches Python=${run.matchesExpected}"
                else "  ${run.model} ${run.accelerator}: FAILED ${run.error}"
            }
        }
        r.errors.forEach { out += "ERROR $it" }
        return out
    }

    private fun yn(b: Boolean?) = when (b) { true -> "YES"; false -> "NO"; null -> "not measured" }
}

object LiteRtTiming {
    /** Per-frame cost; probes from before medianTotalMs existed fall back to the sum of the medians. */
    fun endToEndMs(r: com.motionscout.probe.LiteRtRun): Double? =
        r.medianTotalMs ?: if (r.medianWriteMs != null && r.medianRunMs != null && r.medianReadMs != null)
            r.medianWriteMs + r.medianRunMs + r.medianReadMs else null
}
