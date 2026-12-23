package com.motionscout.gallery

import com.motionscout.capture.CaptureSidecar
import kotlinx.serialization.json.Json
import java.util.Locale

/** One file the app saved, as MediaStore lists it (the uri as text, so the index stays plain Kotlin). */
data class SavedFile(val name: String, val uri: String, val bytes: Long, val dateMs: Long)

/** One capture on the gallery screen: the crop, its full still, its sidecar and the sidecar's main facts. */
data class CaptureItem(
    val base: String,
    val crop: SavedFile?,
    val full: SavedFile?,
    val sidecar: SavedFile?,
    val cls: String?,
    val trackId: Int?,
    val distance: String?,
    val zoom: Double?,
    val region: String?,
    val createdAt: String?,
    val sidecarError: String? = null,
) {
    /** Every file of this capture (crop, full still, sidecar): what "delete" removes and "share" sends. */
    val files: List<SavedFile> get() = listOfNotNull(crop, full, sidecar)
    /** The picture the list shows: the crop, else the full still. */
    val picture: SavedFile? get() = crop ?: full
}

/**
 * Phase 9 (D-052): pairs the photos (Pictures/MotionScout: `<base>.jpg`, `<base>_full.jpg`) with their sidecars
 * (Download/MotionScout/captures: `<base>.json`), newest first (CaptureNames). A sidecar that does not parse still
 * lists its photos, with the error; a sidecar without photos (deleted in another app) is listed too, so it can be
 * deleted here.
 */
object CaptureIndex {
    private val json = Json { ignoreUnknownKeys = true }

    fun build(photos: List<SavedFile>, sidecars: List<SavedFile>, readText: (SavedFile) -> String?): List<CaptureItem> {
        val crops = HashMap<String, SavedFile>(); val fulls = HashMap<String, SavedFile>()
        for (p in photos) {
            if (!p.name.endsWith(".jpg")) continue
            val stem = p.name.removeSuffix(".jpg")
            if (stem.endsWith(FULL_SUFFIX)) fulls[stem.removeSuffix(FULL_SUFFIX)] = p else crops[stem] = p
        }
        val sides = sidecars.filter { it.name.endsWith(".json") }.associateBy { it.name.removeSuffix(".json") }
        // Only names the app makes (a timestamp first): other files in those folders are not captures.
        val bases = (crops.keys + fulls.keys + sides.keys).filter { STAMP.matches(it.take(19)) }
        return bases.map { b ->
            val side = sides[b]
            var err: String? = null
            val sc = side?.let { s ->
                try { readText(s)?.let { json.decodeFromString(CaptureSidecar.serializer(), it) } }
                catch (e: Exception) { err = "${e.javaClass.simpleName}: ${e.message?.lineSequence()?.firstOrNull()?.take(80)}"; null }
            }
            CaptureItem(
                base = b, crop = crops[b], full = fulls[b], sidecar = side,
                cls = sc?.cls ?: classFromName(b), trackId = sc?.trackId ?: b.substringAfterLast('_').toIntOrNull(),
                distance = sc?.distanceM?.let { d ->
                    sc.distanceSigmaM?.let { s -> String.format(Locale.US, "%.1f ± %.1f m", d, s) } ?: String.format(Locale.US, "%.1f m", d)
                },
                zoom = sc?.zoomUsed, region = sc?.region, createdAt = sc?.createdAtLocal, sidecarError = err,
            )
        }.sortedByDescending { it.base } // the base starts with yyyyMMdd_HHmmss_SSS: newest first
    }

    /** The newest close-up among [photos] (the whole picture is saved next to it), by name. */
    fun latest(photos: List<SavedFile>): SavedFile? =
        photos.filter { it.name.endsWith(".jpg") && STAMP.matches(it.name.take(19)) }
            .maxWithOrNull(compareBy({ it.name.take(19) }, { !it.name.endsWith("$FULL_SUFFIX.jpg") }))

    /** `<yyyyMMdd>_<HHmmss>_<SSS>_<class>_<id>` → class (CaptureNames.safeClass: no '_' in it). */
    fun classFromName(base: String): String? = base.split('_').takeIf { it.size >= 5 }?.let { it.subList(3, it.size - 1).joinToString("_") }

    private const val FULL_SUFFIX = "_full"
    private val STAMP = Regex("""\d{8}_\d{6}_\d{3}""")
}
