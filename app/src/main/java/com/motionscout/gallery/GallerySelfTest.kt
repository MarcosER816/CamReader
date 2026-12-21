package com.motionscout.gallery

import android.content.Context
import android.graphics.BitmapFactory
import androidx.room.Room
import com.motionscout.detect.AppClass
import com.motionscout.pipeline.Frame
import com.motionscout.pipeline.PixelFormat
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.opencv.android.Utils
import org.opencv.core.Mat
import org.opencv.core.Rect
import org.opencv.imgproc.Imgproc

/**
 * Phase 7 on-device check (D-050, Probe → gallery):
 * - a SeenGallery entry through Room (in memory) and back;
 * - the embedder on the bundled sample, prepared as a camera frame (I420), against the embedding the Python
 *   reference computed for the same input (assets/samples/embed_expected.json, models/embed_study.py).
 * Writes nothing to storage.
 */
object GallerySelfTest {
    /** The phone's float kernels differ a little from the CI's XNNPACK; the replay data itself is checked at 0.995. */
    const val MIN_COSINE = 0.99

    @Serializable
    data class Result(
        val roomRoundTrip: Boolean,
        val roomError: String? = null,
        val embedCosine: Double? = null,
        val embedMs: Double? = null,
        val embedError: String? = null,
        val allPass: Boolean,
    )

    fun run(context: Context): Result {
        var roomOk = false; var roomErr: String? = null
        try {
            val db = Room.inMemoryDatabaseBuilder(context, SeenDatabase::class.java).build()
            try {
                val store = RoomGalleryStore(db)
                val v = Vec.normalized(FloatArray(1024) { (it % 7 - 3).toFloat() })
                val s = Seen("k1", 42L, 7, ClassFamily.VEHICLE, AppClass.CAR, v, 5, 0.25, 0.5, 0.1, 0.05, 0.02, 0.0, 123L, true, "f.jpg", 99L)
                store.save(s)
                val back = store.load(42L).single()
                roomOk = back.key == "k1" && back.family == ClassFamily.VEHICLE && back.cls == AppClass.CAR && back.capturedFile == "f.jpg" &&
                    back.embedding!!.contentEquals(v) && back.cx == 0.25 && !back.positionKnown && store.load(41L).isEmpty()
                store.clear(42L)
                roomOk = roomOk && store.load(42L).isEmpty()
            } finally { db.close() }
        } catch (e: Exception) { roomErr = "${e.javaClass.simpleName}: ${e.message}" }

        var cos: Double? = null; var ms: Double? = null; var embErr: String? = null
        try {
            if (!org.opencv.android.OpenCVLoader.initLocal()) error("OpenCV failed to load")
            val ref = Json.parseToJsonElement(context.assets.open("samples/embed_expected.json").bufferedReader().use { it.readText() }).jsonObject
            val w = ref.getValue("width").jsonPrimitive.double.toInt(); val h = ref.getValue("height").jsonPrimitive.double.toInt()
            val box = ref.getValue("box").jsonArray.map { it.jsonPrimitive.double }.toDoubleArray()
            val expected = ref.getValue("embedding").jsonArray.map { it.jsonPrimitive.double.toFloat() }.toFloatArray()
            val bmp = context.assets.open("samples/${ref.getValue("image").jsonPrimitive.content}").use { BitmapFactory.decodeStream(it) }
            val rgba = Mat(); Utils.bitmapToMat(bmp, rgba); bmp.recycle()
            val rgb = Mat(); Imgproc.cvtColor(rgba.submat(Rect(0, 0, w, h)), rgb, Imgproc.COLOR_RGBA2RGB)
            val yuv = Mat(); Imgproc.cvtColor(rgb, yuv, Imgproc.COLOR_RGB2YUV_I420)
            val data = ByteArray(w * h * 3 / 2); yuv.get(0, 0, data)
            listOf(rgba, rgb, yuv).forEach { it.release() }
            val frame = Frame(0L, w, h, PixelFormat.I420, data, 0, null, 0L)
            LiteRtEmbedder(context).use { e ->
                // Review: the first call loads the model; embedMs is the time of one crop, so it times the second.
                e.embed(frame, box) ?: error(e.loadError ?: "no output")
                val again = Frame(1L, w, h, PixelFormat.I420, data, 0, null, 1L) // another frame: the colour conversion is timed too
                val t0 = System.nanoTime()
                val v = e.embed(again, box) ?: error(e.loadError ?: "no output")
                ms = (System.nanoTime() - t0) / 1e6
                cos = Vec.cosine(Vec.normalized(v), Vec.normalized(expected))
            }
        } catch (e: Throwable) { embErr = "${e.javaClass.simpleName}: ${e.message}" } // native load errors are Errors
        return Result(roomOk, roomErr, cos, ms, embErr, roomOk && (cos ?: 0.0) >= MIN_COSINE)
    }
}
