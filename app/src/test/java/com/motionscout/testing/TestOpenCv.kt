package com.motionscout.testing

import org.opencv.core.Core

/** Loads desktop OpenCV 4.13.0 natives (extracted by the Gradle test setup) once per test JVM. */
object TestOpenCv {
    @Volatile private var loaded = false

    @Synchronized fun load() {
        if (loaded) return
        val lib = System.getProperty("opencv.java.lib") ?: error("opencv.java.lib not set: run tests through Gradle")
        System.load(lib)
        check(Core.VERSION == "4.13.0") { "OpenCV ${Core.VERSION}, expected 4.13.0" }
        loaded = true
    }
}
