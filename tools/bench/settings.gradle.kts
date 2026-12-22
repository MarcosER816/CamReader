// Light JVM-only build (Mark, 2026-12-21: "Make all the tests on something else, don't compile the entire app for
// that, just at the end"). It compiles the app's algorithm sources (motion, tracking, capture logic, detection fusion,
// distance) straight from app/src on the plain JVM, with no Android toolchain, and runs their JVM tests and replays.
// The full app build (assembleDebug testDebugUnitTest lintDebug) stays the final check before a commit.
pluginManagement {
    repositories {
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
    }
    versionCatalogs { create("libs") { from(files("../../gradle/libs.versions.toml")) } }
}
rootProject.name = "motionscout-bench"
