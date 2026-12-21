package com.motionscout.probe

import android.content.Context
import android.graphics.SurfaceTexture
import android.hardware.SensorManager
import android.hardware.camera2.CameraManager
import android.os.Build
import androidx.lifecycle.LifecycleOwner
import com.motionscout.BuildConfig
import com.motionscout.motion.gpu.AndroidGl
import com.motionscout.motion.gpu.GpuSelfTest
import com.motionscout.motion.gpu.GpuSelfTestReport
import com.motionscout.profile.DeviceCameraProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.time.Instant

/** Runs the probe sections and accumulates one [ProbeReport]. Each section is independent. */
class ProbeRunner(private val context: Context, private val owner: LifecycleOwner, private val log: (String) -> Unit) {
    private val cm = context.getSystemService(CameraManager::class.java)
    var report: ProbeReport = newReport()
        private set

    enum class Section { CHARACTERISTICS, CAMERAX, ZOOM_SWEEP, PHYSICAL_STREAMS, GYRO, OPENCV, LITERT, GPU_CHANGE, TRACKER, DISTANCE, CAPTURE, GALLERY, UI }

    suspend fun runAll(preview: SurfaceTexture?) {
        report = newReport()
        Section.entries.forEach { run(it, preview) }
        log("done: all sections")
    }

    suspend fun run(section: Section, preview: SurfaceTexture?) {
        log("start: $section")
        try {
            when (section) {
                Section.CHARACTERISTICS -> report = report.copy(cameras = withContext(Dispatchers.IO) { CharacteristicsProbe(cm).run() })
                Section.CAMERAX -> {
                    report = report.copy(cameraX = CameraXProbe(context, owner).run())
                    delay(1500) // CameraX closes the camera asynchronously; let it go before Camera2 opens it
                }
                Section.ZOOM_SWEEP -> {
                    val id = backLogicalId()
                    report = report.copy(zoomSweep = ZoomSweepProbe(cm, onProgress = log).run(id, preview))
                }
                Section.PHYSICAL_STREAMS -> report = report.copy(physicalStreams = PhysicalStreamProbe(cm, onProgress = log).run(backLogicalId()))
                Section.GYRO -> report = report.copy(gyro = GyroProbe(context.getSystemService(SensorManager::class.java)).run())
                Section.OPENCV -> report = report.copy(openCv = withContext(Dispatchers.Default) { OpenCvProbe().run() })
                Section.GPU_CHANGE -> report = report.copy(gpuChange = withContext(Dispatchers.Default) {
                    if (!org.opencv.android.OpenCVLoader.initLocal()) GpuSelfTestReport(error = "OpenCV failed to load")
                    else GpuSelfTest.run({ AndroidGl() })
                })
                Section.LITERT -> report = report.copy(liteRt = withContext(Dispatchers.Default) { LiteRtProbe(context, onProgress = log).run() })
                // Phase 4 (D-046): the synthetic tracking scenarios, on the phone (same code and pass rule as the JVM proof).
                Section.TRACKER -> report = report.copy(tracker = withContext(Dispatchers.Default) { com.motionscout.track.TrackSelfTest.run() })
                // Phase 5 (D-048): the camera model of the shipped profile and the 2 % distance check, on the phone.
                Section.DISTANCE -> report = report.copy(distance = withContext(Dispatchers.Default) {
                    com.motionscout.distance.DistanceSelfTest.run(com.motionscout.camera.DeviceProfileProvider.get(context))
                })
                // Phase 6 (D-049): the app's EXIF read back by the platform's ExifInterface; region decoding.
                Section.CAPTURE -> report = report.copy(capture = withContext(Dispatchers.IO) { com.motionscout.camera.CaptureSelfTest.run(context) })
                // Phase 7 (D-050): the gallery's Room store and the embedder against the Python reference.
                Section.GALLERY -> report = report.copy(gallery = withContext(Dispatchers.IO) { com.motionscout.gallery.GallerySelfTest.run(context) })
                // Phase 9 (review D-053): settings store, gallery listing, GPS EXIF read back, no network permission.
                Section.UI -> report = report.copy(ui = withContext(Dispatchers.IO) { com.motionscout.settings.UiSelfTest.run(context) })
            }
            log("ok: $section")
        } catch (e: Throwable) {
            val msg = "$section: ${e.javaClass.simpleName}: ${e.message}"
            report = report.copy(errors = report.errors + msg)
            log("FAILED $msg")
        }
    }

    fun json(): String = ProbeJson.encodeToString(ProbeReport.serializer(), report)

    /**
     * Same report without the bulky parts (raw per-frame samples, raw characteristics dump), for the
     * clipboard: Android's clipboard goes through Binder, which fails above ~1 MB.
     */
    fun compactJson(): String = ProbeJson.encodeToString(
        ProbeReport.serializer(),
        report.copy(
            zoomSweep = report.zoomSweep?.copy(frames = emptyList()),
            cameras = report.cameras?.copy(cameras = report.cameras!!.cameras.map { it.copy(rawCharacteristics = emptyMap()) }),
            errors = report.errors + "COMPACT COPY: frames and rawCharacteristics omitted; the exported file has them",
        ),
    )

    private suspend fun backLogicalId(): String {
        if (report.cameras == null) run(Section.CHARACTERISTICS, null)
        return DeviceCameraProfile.pickBackLogical(report.cameras!!.cameras).id
    }

    private fun newReport() = ProbeReport(
        createdAtUtc = Instant.now().toString(),
        app = AppInfo(BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE.toLong(), BuildConfig.GIT_SHA),
        device = DeviceInfo(
            manufacturer = Build.MANUFACTURER, brand = Build.BRAND, model = Build.MODEL, device = Build.DEVICE,
            product = Build.PRODUCT, hardware = Build.HARDWARE, socManufacturer = Build.SOC_MANUFACTURER,
            socModel = Build.SOC_MODEL, sdkInt = Build.VERSION.SDK_INT, release = Build.VERSION.RELEASE,
            incremental = Build.VERSION.INCREMENTAL, securityPatch = Build.VERSION.SECURITY_PATCH, fingerprint = Build.FINGERPRINT,
        ),
    )
}
