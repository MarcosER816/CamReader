package com.motionscout.bundle

import com.motionscout.pipeline.Frame
import com.motionscout.pipeline.FrameMeta
import com.motionscout.pipeline.GyroSample
import com.motionscout.pipeline.PixelFormat
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.OutputStream
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * Replayable clip bundle ("MotionScout bundle", a plain .zip, version [ClipBundle.VERSION]):
 *  - manifest.json  [BundleManifest]
 *  - frames.bin     per frame: i64 timestampNs, i64 arrivalNs, i32 rotationDegrees, i32 byteCount, bytes
 *                   (geometry and pixel format are fixed for the bundle, see manifest)
 *  - meta.jsonl     one [FrameMeta] JSON (or `null`) per frame, same order as frames.bin
 *  - gyro.bin       per sample: i64 timestampNs, f32 x, f32 y, f32 z (rad/s), time-ordered
 *  - accel.bin      (optional, from 0.2.9) same layout, accelerometer m/s² with gravity; [BundleManifest.accelCount] samples
 * All entries are DEFLATE-compressed (lossless). Pure JVM: written on the phone, read in tests.
 */
object ClipBundle {
    const val VERSION = 1
    const val MANIFEST = "manifest.json"
    const val FRAMES = "frames.bin"
    const val META = "meta.jsonl"
    const val GYRO = "gyro.bin"
    const val ACCEL = "accel.bin"

    internal val json = Json { encodeDefaults = true; ignoreUnknownKeys = true; prettyPrint = false }
}

@Serializable
data class BundleManifest(
    val version: Int = ClipBundle.VERSION,
    val createdAtUtc: String,
    val appGitSha: String,
    val deviceModel: String,
    val preset: String,
    val width: Int,
    val height: Int,
    val format: PixelFormat,
    /** Resolution of the camera analysis stream the frames came from (before any downscale). */
    val sourceWidth: Int,
    val sourceHeight: Int,
    val zoomRatioRequested: Float?,
    val cameraTimestampSourceRealtime: Boolean,
    val frameCount: Int = 0,
    val gyroCount: Int = 0,
    val accelCount: Int = 0,
    val firstTimestampNs: Long? = null,
    val lastTimestampNs: Long? = null,
    val droppedFrames: Int = 0,
    val notes: String = "",
)

/** Streams frames into a bundle. Not thread-safe: call from one thread. */
class BundleWriter(out: OutputStream, private val header: BundleManifest, level: Int = Deflater.BEST_SPEED) : AutoCloseable {
    private val zip = ZipOutputStream(BufferedOutputStream(out, 1 shl 16)).apply { setLevel(level) }
    private val data = DataOutputStream(zip)
    private val metas = ArrayList<FrameMeta?>()
    private var first: Long? = null
    private var last: Long? = null
    private var closed = false
    var frameCount = 0; private set

    init { zip.putNextEntry(ZipEntry(ClipBundle.FRAMES)) }

    fun writeFrame(f: Frame) {
        check(!closed)
        require(f.width == header.width && f.height == header.height && f.format == header.format) {
            "frame ${f.width}x${f.height} ${f.format} does not match bundle ${header.width}x${header.height} ${header.format}"
        }
        data.writeLong(f.timestampNs)
        data.writeLong(f.arrivalNs)
        data.writeInt(f.rotationDegrees)
        data.writeInt(f.data.size)
        data.write(f.data)
        metas += f.meta
        if (first == null) first = f.timestampNs
        last = f.timestampNs
        frameCount++
    }

    /** Finish the bundle: [gyro] and [accel] must be time-ordered. Returns the final manifest. */
    fun finish(gyro: List<GyroSample>, droppedFrames: Int = 0, notes: String = "", accel: List<GyroSample> = emptyList()): BundleManifest {
        check(!closed)
        data.flush()
        zip.closeEntry()
        zip.putNextEntry(ZipEntry(ClipBundle.META))
        val w = zip.bufferedWriter()
        for (m in metas) {
            w.write(if (m == null) "null" else ClipBundle.json.encodeToString(FrameMeta.serializer(), m))
            w.write("\n")
        }
        w.flush()
        zip.closeEntry()
        zip.putNextEntry(ZipEntry(ClipBundle.GYRO))
        for (g in gyro) { data.writeLong(g.timestampNs); data.writeFloat(g.x); data.writeFloat(g.y); data.writeFloat(g.z) }
        data.flush()
        zip.closeEntry()
        if (accel.isNotEmpty()) {
            zip.putNextEntry(ZipEntry(ClipBundle.ACCEL))
            for (g in accel) { data.writeLong(g.timestampNs); data.writeFloat(g.x); data.writeFloat(g.y); data.writeFloat(g.z) }
            data.flush()
            zip.closeEntry()
        }
        val manifest = header.copy(
            frameCount = frameCount, gyroCount = gyro.size, accelCount = accel.size, firstTimestampNs = first, lastTimestampNs = last,
            droppedFrames = droppedFrames, notes = notes,
        )
        zip.putNextEntry(ZipEntry(ClipBundle.MANIFEST))
        zip.write(ClipBundle.json.encodeToString(BundleManifest.serializer(), manifest).toByteArray())
        zip.closeEntry()
        zip.finish()
        zip.close()
        closed = true
        return manifest
    }

    override fun close() { if (!closed) { closed = true; zip.close() } }
}

/** Reads a bundle written by [BundleWriter]. */
class BundleReader(file: File) : AutoCloseable {
    private val zip = ZipFile(file)
    val manifest: BundleManifest = ClipBundle.json.decodeFromString(
        BundleManifest.serializer(), zip.getInputStream(zip.getEntry(ClipBundle.MANIFEST)).readBytes().decodeToString(),
    )
    init { require(manifest.version == ClipBundle.VERSION) { "unsupported bundle version ${manifest.version}" } }

    fun metas(): List<FrameMeta?> =
        zip.getInputStream(zip.getEntry(ClipBundle.META)).bufferedReader().readLines().filter { it.isNotBlank() }.map {
            if (it == "null") null else ClipBundle.json.decodeFromString(FrameMeta.serializer(), it)
        }

    /** Frames in recorded order, lazily decoded. */
    fun frames(): Sequence<Frame> = sequence {
        val metas = metas()
        DataInputStream(zip.getInputStream(zip.getEntry(ClipBundle.FRAMES)).buffered(1 shl 16)).use { inp ->
            var i = 0
            while (true) {
                val ts = try { inp.readLong() } catch (_: EOFException) { break }
                val arrival = inp.readLong()
                val rot = inp.readInt()
                val n = inp.readInt()
                val bytes = ByteArray(n)
                inp.readFully(bytes)
                yield(Frame(ts, manifest.width, manifest.height, manifest.format, bytes, rot, metas.getOrNull(i), arrival))
                i++
            }
        }
    }

    fun gyro(): List<GyroSample> {
        val out = ArrayList<GyroSample>(manifest.gyroCount)
        DataInputStream(zip.getInputStream(zip.getEntry(ClipBundle.GYRO)).buffered()).use { inp ->
            repeat(manifest.gyroCount) { out += GyroSample(inp.readLong(), inp.readFloat(), inp.readFloat(), inp.readFloat()) }
        }
        return out
    }

    /** Accelerometer samples (empty in bundles from before 0.2.9). */
    fun accel(): List<GyroSample> {
        val e = zip.getEntry(ClipBundle.ACCEL) ?: return emptyList()
        val out = ArrayList<GyroSample>(manifest.accelCount)
        DataInputStream(zip.getInputStream(e).buffered()).use { inp ->
            repeat(manifest.accelCount) { out += GyroSample(inp.readLong(), inp.readFloat(), inp.readFloat(), inp.readFloat()) }
        }
        return out
    }

    override fun close() = zip.close()

}
