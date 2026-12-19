package com.motionscout.detect

/**
 * The app's object classes (MASTER_PROMPT §0.5). Every raw model class maps to one of these ([Taxonomy.map]); a moving
 * object no detector names is [UNKNOWN], still tracked and capturable.
 */
enum class AppClass(val label: String) {
    PERSON("person"), CAR("car"), BICYCLE("bicycle"), MOTORCYCLE("motorcycle"), BUS("bus"), TRUCK("truck"),
    TRAILER("trailer"), DOG("dog"), CAT("cat"), BIRD("bird"), OTHER_ANIMAL("animal"),
    AIRPLANE("airplane"), HELICOPTER("helicopter"), DRONE("drone"),
    BOAT("boat"), FISH("fish"), FLOATING_PLANT("floating plant"),
    OTHER("other"), UNKNOWN("unknown"),
}

/** Where a moving object is, from the scene model (D-044): it picks the class list that applies. */
enum class Region { GROUND, SKY, WATER, UNSURE }

/** A raw class mapped into one region's list: [weight] < 1 marks a class that is suspicious there (a "car" in the sky). */
data class Projected(val cls: AppClass, val weight: Double)

object Taxonomy {
    /** Weight of a detection whose class does not belong to the object's region (it is then reported as other / animal). */
    const val OUT_OF_REGION_WEIGHT = 0.3

    /**
     * All 80 COCO classes of yolo26n (assets/models/labels.json). Static things (benches, signs, furniture…) map to
     * OTHER: a detection only counts where a motion blob overlaps it, so they only label something that moves.
     */
    val COCO: Map<String, AppClass> = buildMap {
        put("person", AppClass.PERSON); put("bicycle", AppClass.BICYCLE); put("car", AppClass.CAR)
        put("motorcycle", AppClass.MOTORCYCLE); put("airplane", AppClass.AIRPLANE); put("bus", AppClass.BUS)
        put("train", AppClass.OTHER); put("truck", AppClass.TRUCK); put("boat", AppClass.BOAT)
        put("bird", AppClass.BIRD); put("cat", AppClass.CAT); put("dog", AppClass.DOG)
        for (a in listOf("horse", "sheep", "cow", "elephant", "bear", "zebra", "giraffe")) put(a, AppClass.OTHER_ANIMAL)
        for (o in listOf(
            "traffic light", "fire hydrant", "stop sign", "parking meter", "bench",
            "backpack", "umbrella", "handbag", "tie", "suitcase", "frisbee", "skis", "snowboard", "sports ball", "kite",
            "baseball bat", "baseball glove", "skateboard", "surfboard", "tennis racket", "bottle", "wine glass", "cup",
            "fork", "knife", "spoon", "bowl", "banana", "apple", "sandwich", "orange", "broccoli", "carrot", "hot dog",
            "pizza", "donut", "cake", "chair", "couch", "potted plant", "bed", "dining table", "toilet", "tv", "laptop",
            "mouse", "remote", "keyboard", "cell phone", "microwave", "oven", "toaster", "sink", "refrigerator", "book",
            "clock", "vase", "scissors", "teddy bear", "hair drier", "toothbrush",
        )) put(o, AppClass.OTHER)
    }

    /** The open-vocabulary words (models/vocabulary.json "yoloe"). */
    val OPEN_VOCAB: Map<String, AppClass> = mapOf(
        "drone" to AppClass.DRONE, "helicopter" to AppClass.HELICOPTER, "fish" to AppClass.FISH,
        "trailer" to AppClass.TRAILER, "floating plant" to AppClass.FLOATING_PLANT,
    )

    /** App class of a raw model label; null if the label is unknown (a model/vocabulary change not mapped here). */
    fun map(rawLabel: String): AppClass? = COCO[rawLabel] ?: OPEN_VOCAB[rawLabel]

    /** Per region, the classes it can hold (§0.5). OTHER is in every list; UNKNOWN is never a detector's class. */
    val REGION_CLASSES: Map<Region, Set<AppClass>> = mapOf(
        Region.GROUND to setOf(
            AppClass.PERSON, AppClass.CAR, AppClass.BICYCLE, AppClass.MOTORCYCLE, AppClass.BUS, AppClass.TRUCK,
            AppClass.TRAILER, AppClass.DOG, AppClass.CAT, AppClass.BIRD, AppClass.OTHER_ANIMAL, AppClass.OTHER,
        ),
        Region.SKY to setOf(AppClass.BIRD, AppClass.AIRPLANE, AppClass.HELICOPTER, AppClass.DRONE, AppClass.OTHER),
        // §0.5 "animal" on water: a duck, a swimming dog… they are reported as animal, at full weight.
        Region.WATER to setOf(AppClass.BOAT, AppClass.PERSON, AppClass.OTHER_ANIMAL, AppClass.FISH, AppClass.FLOATING_PLANT, AppClass.OTHER),
        Region.UNSURE to AppClass.entries.filter { it != AppClass.UNKNOWN }.toSet(),
    )

    private val ANIMALS = setOf(AppClass.DOG, AppClass.CAT, AppClass.BIRD, AppClass.OTHER_ANIMAL)

    /**
     * [cls] as reported in [region]: itself if the region lists it; on water an animal becomes "animal" at full weight;
     * otherwise it is suspicious there (a car in the sky, a fish on the road) and becomes animal / other at
     * [OUT_OF_REGION_WEIGHT].
     */
    fun project(cls: AppClass, region: Region): Projected {
        val allowed = REGION_CLASSES.getValue(region)
        if (cls in allowed) return Projected(cls, 1.0)
        if (cls in ANIMALS) {
            if (region == Region.WATER) return Projected(AppClass.OTHER_ANIMAL, 1.0)
            if (AppClass.OTHER_ANIMAL in allowed) return Projected(AppClass.OTHER_ANIMAL, OUT_OF_REGION_WEIGHT)
        }
        return Projected(AppClass.OTHER, OUT_OF_REGION_WEIGHT)
    }
}
