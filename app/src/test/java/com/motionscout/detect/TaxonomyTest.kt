package com.motionscout.detect

import com.motionscout.probe.ModelLabels
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Phase 3 proof: the taxonomy table covers every class the shipped models can output, and the region rules. */
class TaxonomyTest {
    private val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "models/manifest.json").exists() }
    private val labels = Json { ignoreUnknownKeys = true }
        .decodeFromString(ModelLabels.serializer(), File(root, "app/src/main/assets/models/labels.json").readText()).models

    @Test fun everyModelLabelIsMapped() {
        var n = 0
        for (m in listOf(DetectModel.COCO, DetectModel.OPEN_VOCAB)) for (l in labels.getValue(m.asset)) {
            assertNotNull("${m.asset}: '$l' has no app class in Taxonomy.kt", Taxonomy.map(l)); n++
        }
        assertEquals(85, n)
        assertEquals(80, Taxonomy.COCO.size)
        assertEquals(labels.getValue(DetectModel.COCO.asset).toSet(), Taxonomy.COCO.keys)
        println("taxonomy: $n raw labels mapped; " + AppClass.entries.joinToString { c ->
            "${c.label} ← ${(Taxonomy.COCO + Taxonomy.OPEN_VOCAB).count { it.value == c }}" })
    }

    @Test fun vocabularyConfigIsTheShippedVocabulary() {
        val cfg = Json.parseToJsonElement(File(root, "models/vocabulary.json").readText()).jsonObject
        val words = cfg.getValue("yoloe").jsonArray.map { it.jsonPrimitive.content }
        assertEquals(words, labels.getValue(DetectModel.OPEN_VOCAB.asset))
        assertEquals(words.toSet(), Taxonomy.OPEN_VOCAB.keys)
        assertEquals(SceneMap.CHANNELS, labels.getValue(DetectModel.SCENE.asset))
    }

    @Test fun coreClassesMapToThemselves() {
        val core = mapOf("person" to AppClass.PERSON, "car" to AppClass.CAR, "bicycle" to AppClass.BICYCLE, "motorcycle" to AppClass.MOTORCYCLE,
            "bus" to AppClass.BUS, "truck" to AppClass.TRUCK, "dog" to AppClass.DOG, "cat" to AppClass.CAT, "bird" to AppClass.BIRD,
            "airplane" to AppClass.AIRPLANE, "boat" to AppClass.BOAT, "horse" to AppClass.OTHER_ANIMAL, "bench" to AppClass.OTHER,
            "drone" to AppClass.DRONE, "helicopter" to AppClass.HELICOPTER, "fish" to AppClass.FISH, "trailer" to AppClass.TRAILER,
            "floating plant" to AppClass.FLOATING_PLANT)
        for ((raw, c) in core) assertEquals(raw, c, Taxonomy.map(raw))
    }

    @Test fun everyClassInEveryRegionHasAnAnswer() {
        for (r in Region.entries) {
            assertTrue(AppClass.OTHER in Taxonomy.REGION_CLASSES.getValue(r))
            for (c in AppClass.entries.filter { it != AppClass.UNKNOWN }) {
                val p = Taxonomy.project(c, r)
                assertTrue("$c in $r → ${p.cls}", p.cls in Taxonomy.REGION_CLASSES.getValue(r))
                assertTrue(p.weight in 0.0..1.0)
            }
        }
        // §0.5 region lists.
        assertEquals(setOf(AppClass.BIRD, AppClass.AIRPLANE, AppClass.HELICOPTER, AppClass.DRONE, AppClass.OTHER), Taxonomy.REGION_CLASSES[Region.SKY])
        assertTrue(AppClass.FISH in Taxonomy.REGION_CLASSES.getValue(Region.WATER) && AppClass.FISH !in Taxonomy.REGION_CLASSES.getValue(Region.GROUND))
    }

    @Test fun suspiciousClassesAreProjectedAndWeightedDown() {
        assertEquals(Projected(AppClass.OTHER, Taxonomy.OUT_OF_REGION_WEIGHT), Taxonomy.project(AppClass.CAR, Region.SKY)) // a car in the sky
        assertEquals(Projected(AppClass.OTHER, Taxonomy.OUT_OF_REGION_WEIGHT), Taxonomy.project(AppClass.FISH, Region.GROUND))
        assertEquals(Projected(AppClass.OTHER, Taxonomy.OUT_OF_REGION_WEIGHT), Taxonomy.project(AppClass.DOG, Region.SKY))
        assertEquals(Projected(AppClass.OTHER_ANIMAL, 1.0), Taxonomy.project(AppClass.BIRD, Region.WATER)) // a duck
        assertEquals(Projected(AppClass.BIRD, 1.0), Taxonomy.project(AppClass.BIRD, Region.SKY))
        assertEquals(Projected(AppClass.PERSON, 1.0), Taxonomy.project(AppClass.PERSON, Region.WATER)) // a swimmer
        assertEquals(Projected(AppClass.AIRPLANE, 1.0), Taxonomy.project(AppClass.AIRPLANE, Region.UNSURE))
    }
}
