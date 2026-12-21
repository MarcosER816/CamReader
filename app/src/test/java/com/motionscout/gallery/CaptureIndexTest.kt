package com.motionscout.gallery

import com.motionscout.capture.CaptureNames
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** Phase 9 (D-052): the gallery pairs photos with their sidecars, newest first, from MediaStore's file lists. */
class CaptureIndexTest {
    private fun f(name: String) = SavedFile(name, "content://media/$name", 1000, 0)

    private fun sidecar(cls: String, id: Int, d: Double?, s: Double?, zoom: Double?) = """
        {"schema":"x","appVersion":"0.9","appGitSha":"abc","createdAtLocal":"2026-12-21T10:00:00+01:00","cropFile":null,"fullFile":null,
         "trackId":$id,"cls":"$cls","classEvidence":2.0,"detectorLabel":"$cls","region":"GROUND","distanceM":$d,"distanceSigmaM":$s,
         "depthM":null,"distanceShown":true,"velocityMS":null,"radial":"LATERAL","radialRatePerS":null,"ttcS":null,"zoomPlanned":2.4,
         "zoomUsed":$zoom,"zoomLimit":null,"physicalCameraId":"4","focalLengthMm":9.0,"fullWidth":4096,"fullHeight":3072,
         "boxInFull":[1.0,2.0,3.0,4.0],"cropInFull":null,"cropUpscale":null,"clipped":false,"predictedMs":340.0,"predictSigmaPx":null,"stateMs":{},"aimed":false,"futureField":7}
    """.trimIndent()

    @Test fun pairsPhotosWithSidecarsNewestFirst() {
        val a = "20261221_100000_000_person_3"; val b = "20261221_100500_123_floating-plant_12"; val c = "20261220_235959_999_car_7"
        val photos = listOf(f(CaptureNames.crop(a)), f(CaptureNames.full(a)), f(CaptureNames.crop(b)), f(CaptureNames.full(c)),
            f("IMG_0001.jpg"), f("notes.txt"))
        val sides = listOf(f(CaptureNames.sidecar(a)), f(CaptureNames.sidecar(b)), f("20261219_120000_000_dog_1.json"), f("readme.json"))
        val texts = mapOf(CaptureNames.sidecar(a) to sidecar("person", 3, 12.34, 1.5, 2.4), CaptureNames.sidecar(b) to "{broken")
        val items = CaptureIndex.build(photos, sides) { texts[it.name] }
        for (i in items) println(i)
        assertEquals(listOf(b, a, c, "20261219_120000_000_dog_1"), items.map { it.base })

        val pb = items[1]
        assertEquals("person", pb.cls); assertEquals(3, pb.trackId); assertEquals("12.3 ± 1.5 m", pb.distance)
        assertEquals(2.4, pb.zoom!!, 1e-9); assertEquals("GROUND", pb.region); assertEquals("2026-12-21T10:00:00+01:00", pb.createdAt)
        assertEquals(3, pb.files.size); assertEquals(CaptureNames.crop(a), pb.picture!!.name)

        val broken = items[0]
        assertNotNull("a sidecar that does not parse is shown, with its error", broken.sidecarError)
        assertEquals("floating-plant", broken.cls); assertEquals(12, broken.trackId)
        assertNull(broken.full); assertEquals(2, broken.files.size)

        val onlyFull = items[2]
        assertEquals("the full still stands in for a missing crop", CaptureNames.full(c), onlyFull.picture!!.name)
        assertNull(onlyFull.sidecar); assertEquals("car", onlyFull.cls)

        val orphan = items[3]
        assertNull("a sidecar whose photos are gone is listed, to be deleted", orphan.picture)
        assertEquals(1, orphan.files.size)
    }

    @Test fun distanceWithoutSigma() {
        val a = "20261221_100000_000_person_3"
        val item = CaptureIndex.build(listOf(f(CaptureNames.crop(a))), listOf(f(CaptureNames.sidecar(a)))) { sidecar("person", 3, 7.0, null, null) }.single()
        assertEquals("7.0 m", item.distance)
        assertNull(item.zoom)
    }

    @Test fun classFromName() {
        assertEquals("person", CaptureIndex.classFromName("20261221_100000_000_person_3"))
        assertEquals("floating-plant", CaptureIndex.classFromName("20261221_100000_000_floating-plant_12"))
        assertNull(CaptureIndex.classFromName("photo_1"))
    }
}
