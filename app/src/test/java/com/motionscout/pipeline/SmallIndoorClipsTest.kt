package com.motionscout.pipeline

import com.motionscout.bundle.BundleReader
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.security.MessageDigest

/** D-061: the clips of very small people and closed spaces (testdata/small_indoor) are the ones their lock file and their attribution name. */
class SmallIndoorClipsTest {
    private val dir = File(generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "testdata/small_indoor/sources.json").exists() }, "testdata/small_indoor")
    private fun json(name: String) = Json.parseToJsonElement(File(dir, name).readText()).jsonObject
    private fun sha(f: File) = MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString("") { "%02x".format(it) }

    @Test fun clipsMatchLockAndAttribution() {
        val lock = json("sources.lock.json").getValue("clips").jsonObject; val text = File(dir, "ATTRIBUTION.md").readText()
        val clips = json("sources.json").getValue("clips").jsonArray.map { it.jsonObject }
        assertEquals(9, clips.size); assertEquals(lock.keys, clips.map { it.id }.toSet())
        for (c in clips) {
            val l = lock.getValue(c.id).jsonObject
            assertEquals("${c.id} colour", l.getValue("colorMp4Sha256").jsonPrimitive.content, sha(File(dir, "color/${c.id}.mp4")))
            assertTrue("${c.id} in ATTRIBUTION.md", text.contains("`${c.id}`"))
            assertTrue("${c.id} reference", File(dir, "reference/${c.id}.json").exists())
            if (c.getValue("bundle").jsonPrimitive.boolean) {
                val zip = File(dir, "${c.id}.zip"); assertEquals("${c.id} bundle", l.getValue("bundleSha256").jsonPrimitive.content, sha(zip))
                BundleReader(zip).use { r -> assertEquals(320, r.manifest.width); assertEquals(240, r.manifest.height); assertEquals(l.getValue("frames").jsonPrimitive.int, r.manifest.frameCount); assertEquals(0, r.manifest.gyroCount) }
            }
        }
        for (k in listOf("CC BY 4.0", "CC0 1.0", "mevadata.org", "archive.org")) assertTrue(k, text.contains(k))
    }

    private val JsonObject.id get() = getValue("id").jsonPrimitive.content
}
