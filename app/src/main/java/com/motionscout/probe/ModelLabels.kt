package com.motionscout.probe

import kotlinx.serialization.Serializable

// Moved out of LiteRtProbe.kt unchanged, so they are plain Kotlin (the JVM-only bench in tools/bench compiles them).

/** Labels per shipped model (assets/models/labels.json, written and checked by models/validate_models.py). */
@Serializable
data class ModelLabels(val models: Map<String, List<String>>)

/** Python reference detections for the bundled sample image (assets/samples/expected.json). */
@Serializable
data class SampleExpectation(val image: String, val detections: Map<String, List<Detection>>)
