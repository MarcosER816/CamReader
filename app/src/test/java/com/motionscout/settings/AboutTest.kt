package com.motionscout.settings

import com.motionscout.BuildConfig
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Phase 9 (D-052): the About screen states what the APK really holds: the library versions are those of
 * gradle/libs.versions.toml, the models are those of models/manifest.json and assets/models, and every entry names a
 * licence.
 */
class AboutTest {
    private val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "gradle/libs.versions.toml").exists() }

    @Test fun libraryVersionsAreTheCatalogs() {
        val catalog = File(root, "gradle/libs.versions.toml").readLines()
            .mapNotNull { Regex("""^(\w+)\s*=\s*"([^"]+)"""").find(it)?.destructured?.let { (k, v) -> k to v } }.toMap()
        val expect = mapOf(
            BuildConfig.V_KOTLIN to "kotlin", BuildConfig.V_COMPOSE_BOM to "composeBom", BuildConfig.V_CAMERAX to "camerax",
            BuildConfig.V_LITERT to "litert", BuildConfig.V_OPENCV to "opencv", BuildConfig.V_ROOM to "room",
            BuildConfig.V_SERIALIZATION to "serialization", BuildConfig.V_LIFECYCLE to "lifecycle", BuildConfig.V_CORE_KTX to "coreKtx",
            BuildConfig.V_ACTIVITY_COMPOSE to "activityCompose",
        )
        for ((v, key) in expect) assertEquals(key, catalog.getValue(key), v)
        assertEquals(expect.keys, About.libraries.map { it.version }.toSet())
        for (c in About.libraries + About.models) assertTrue(c.toString(), c.licence.isNotBlank() && c.source.startsWith("https://"))
    }

    @Test fun modelsAreTheManifestsAndTheAssets() {
        val manifest = Json.parseToJsonElement(File(root, "models/manifest.json").readText()).jsonObject
        assertEquals(manifest.getValue("ultralytics_version").jsonPrimitive.content, About.ULTRALYTICS_VERSION)
        val models = manifest.getValue("models") as JsonObject
        val files = About.models.map { it.name.substringBefore(' ') }
        assertEquals(models.keys, files.toSet())
        for (f in files) {
            assertTrue("$f in assets", File(root, "app/src/main/assets/models/$f").isFile)
            val src = models.getValue(f).jsonObject.getValue("source").jsonPrimitive.content
            val credit = About.models.first { it.name.startsWith(f) }
            if (src.endsWith(".pt")) assertTrue("$f: ${credit.version} names $src", credit.version.startsWith(src))
        }
    }
}
