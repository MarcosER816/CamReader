package com.motionscout

import kotlinx.serialization.json.Json

/** One lenient Json for the tests that read the app's JSON assets (review pass: not one instance per use). */
internal val TestJson = Json { ignoreUnknownKeys = true }
