plugins {
    kotlin("jvm") version libs.versions.kotlin.get()
    kotlin("plugin.serialization") version libs.versions.kotlin.get()
}

kotlin { jvmToolchain(21) }

val app = rootDir.resolve("../../app/src")
/** The app packages with the algorithms (plain Kotlin + OpenCV) and the plain data types they use. */
val packages = listOf("motion", "track", "capture", "detect", "pipeline", "bundle", "core", "distance", "profile", "gallery", "probe")
/** Files in them that need Android, Room or LiteRT, found by their imports (plus files that use those, listed). */
val androidImport = Regex("^import (android|androidx|com\\.google)\\.", RegexOption.MULTILINE)
val androidOnly: List<String> = packages.flatMap { p ->
    app.resolve("main/java/com/motionscout/$p").walkTopDown().filter { it.isFile && it.extension == "kt" && androidImport.containsMatchIn(it.readText()) }
        .map { it.relativeTo(app.resolve("main/java/com/motionscout")).invariantSeparatorsPath }.toList()
} + listOf("gallery/RoomGalleryStore.kt") // Room

sourceSets {
    main {
        kotlin {
            srcDir(app.resolve("main/java"))
            // stand-ins for the three Android self-test result types ProbeReport names (files *Shim.kt)
            srcDir("src/shims/kotlin")
            include(packages.map { "com/motionscout/$it/**" } + "com/motionscout/*/*Shim.kt" + "com/motionscout/settings/AppSettings.kt")
            exclude(androidOnly.map { "com/motionscout/$it" })
        }
    }
    test {
        kotlin {
            srcDir(app.resolve("test/java"))
            include((packages + "testing").map { "com/motionscout/$it/**" } + "com/motionscout/TestJson.kt")
        }
        resources.srcDir(app.resolve("test/resources"))
    }
}

val opencvAar = configurations.create("opencvAar")
val opencvNatives = configurations.create("opencvNatives")

dependencies {
    opencvAar("org.opencv:opencv:${libs.versions.opencv.get()}@aar")
    implementation(files(layout.buildDirectory.file("opencv-classes/classes.jar")).builtBy("opencvClasses"))
    implementation(libs.kotlinx.serialization.json)
    testImplementation(libs.junit)
    testImplementation(libs.metadata.extractor)
    // DistanceTest compares two constants with the SDK's (compile-time constants, inlined: nothing of it runs)
    val sdkDir = System.getenv("ANDROID_HOME") ?: rootDir.resolve("../../local.properties").takeIf { it.isFile }
        ?.readLines()?.firstOrNull { it.startsWith("sdk.dir=") }?.substringAfter("=")
    sdkDir?.let { sdk -> File(sdk, "platforms").listFiles()?.filter { File(it, "android.jar").isFile }?.maxByOrNull { it.name } }
        ?.let { testCompileOnly(files(File(it, "android.jar"))) }
    // the GPU change stage's tests: GLES 3.1 through LWJGL on Mesa's software GPU, as in the app's unit tests
    testImplementation(libs.lwjgl); testImplementation(libs.lwjgl.opengles); testImplementation(libs.lwjgl.egl)
    testRuntimeOnly(variantOf(libs.lwjgl) { classifier("natives-linux") })
    testRuntimeOnly(variantOf(libs.lwjgl.opengles) { classifier("natives-linux") })
    opencvNatives(variantOf(libs.bytedeco.opencv.linux) { classifier("linux-x86_64") }) { isTransitive = false }
    opencvNatives(variantOf(libs.bytedeco.openblas.linux) { classifier("linux-x86_64") }) { isTransitive = false }
}

// OpenCV's Java classes from the Android AAR (the same classes the app compiles against).
tasks.register<Copy>("opencvClasses") {
    from(opencvAar.elements.map { f -> f.map { zipTree(it.asFile) } }) { include("classes.jar") }
    into(layout.buildDirectory.dir("opencv-classes"))
}

// Linux x86_64 natives, as in the app's unit tests.
val natives = tasks.register<Sync>("opencvNativesDir") {
    from(opencvNatives.elements.map { f -> f.map { zipTree(it.asFile) } }) {
        include("**/*.so", "**/*.so.*"); exclude("**/*highgui*"); eachFile { path = name }; includeEmptyDirs = false
    }
    into(layout.buildDirectory.dir("opencv-natives"))
}

tasks.test {
    dependsOn(natives)
    maxHeapSize = "1g"
    // Same working directory as the app's unit tests (some read src/main/assets/... relative to app/).
    workingDir = rootDir.resolve("../../app")
    // 4 cores here: two test JVMs halve the wall time of the slow replay classes.
    maxParallelForks = (Runtime.getRuntime().availableProcessors() / 2).coerceAtLeast(1)
    testLogging { events("failed"); exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.SHORT }
    doFirst {
        val dir = natives.get().destinationDir
        environment("LD_LIBRARY_PATH", dir.absolutePath)
        systemProperty("opencv.java.lib", dir.resolve("libopencv_java.so").absolutePath)
        // the tests' local switches (MOTIONSCOUT_SWEEP, MOTIONSCOUT_DUMP, MOTIONSCOUT_REQUIRE_GPU_TEST, MOTIONSCOUT_D057, ...)
        System.getenv().filterKeys { it.startsWith("MOTIONSCOUT_") }.forEach { (k, v) -> environment(k, v) }
    }
}

// For tools/bench/run.sh: the test classpath and native library folder, so test JVMs can be started side by side without Gradle.
tasks.register("benchClasspath") {
    dependsOn("testClasses", natives)
    val cp = sourceSets.test.get().runtimeClasspath
    val out = layout.buildDirectory.file("bench.env")
    inputs.files(cp); outputs.file(out)
    doLast { out.get().asFile.writeText("BENCH_CP='${cp.asPath}'\nBENCH_NATIVES='${natives.get().destinationDir}'\n") }
}
