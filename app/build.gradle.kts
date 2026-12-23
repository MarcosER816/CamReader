plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

val gitSha: String = providers.exec { commandLine("git", "rev-parse", "--short=12", "HEAD"); isIgnoreExitValue = true }
    .standardOutput.asText.map { it.trim().ifEmpty { "unknown" } }.getOrElse("unknown")

android {
    namespace = "com.motionscout"
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }

    defaultConfig {
        applicationId = "com.motionscout"
        minSdk = 34
        targetSdk = 36
        versionCode = 33
        versionName = "0.9.14-phase9"
        ndk { abiFilters += "arm64-v8a" } // one device: POCO F7 Ultra (arm64)
        buildConfigField("String", "GIT_SHA", "\"$gitSha\"")
        // Phase 9 (D-052): the About screen's library versions, straight from gradle/libs.versions.toml.
        mapOf(
            "KOTLIN" to libs.versions.kotlin, "COMPOSE_BOM" to libs.versions.composeBom, "ACTIVITY_COMPOSE" to libs.versions.activityCompose,
            "LIFECYCLE" to libs.versions.lifecycle, "CORE_KTX" to libs.versions.coreKtx, "CAMERAX" to libs.versions.camerax,
            "LITERT" to libs.versions.litert, "OPENCV" to libs.versions.opencv, "SERIALIZATION" to libs.versions.serialization,
            "ROOM" to libs.versions.room,
        ).forEach { (k, v) -> buildConfigField("String", "V_$k", "\"${v.get()}\"") }
    }

    buildTypes {
        debug { isMinifyEnabled = false }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    androidResources {
        // .tflite files are memory-mapped by LiteRT; keep them uncompressed.
        noCompress += "tflite"
    }

    testOptions {
        unitTests.isReturnDefaultValues = false
        // Phase 9 (D-052): the Compose UI tests run on Robolectric, which needs the merged resources and manifest.
        unitTests.isIncludeAndroidResources = true
        // D-066: all test classes run in one JVM; Gradle's 512 MB were used up by the video replays (CI run 51268244263)
        unitTests.all { it.maxHeapSize = "2g" }
    }
}

val opencvTestNatives = configurations.create("opencvTestNatives")

// Room writes its schema here (committed: a later schema change needs a migration, D-050).
ksp { arg("room.schemaLocation", "$projectDir/schemas") }

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.camerax.core)
    implementation(libs.camerax.camera2)
    implementation(libs.camerax.lifecycle)
    implementation(libs.camerax.view)
    implementation(libs.litert)
    implementation(libs.litert.gpu)
    implementation(libs.litert.npu.qualcomm)
    implementation(libs.opencv)
    implementation(libs.kotlinx.serialization.json)
    // Phase 7 (D-050): the SeenGallery's store.
    implementation(libs.room.runtime)
    ksp(libs.room.compiler)

    testImplementation(libs.junit)
    testImplementation(libs.metadata.extractor)
    // Phase 9 (D-052): Compose UI tests on the JVM (Robolectric). The activity they host is declared by the tests
    // (ComposeTestActivity), not by ui-test-manifest, which would put an exported activity into the phone's APK.
    testImplementation(libs.robolectric)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
    // D-037: the GPU change stage's shaders run in the JVM tests through LWJGL on Mesa's software GPU (EGL, GLES 3.1).
    testImplementation(libs.lwjgl)
    testImplementation(libs.lwjgl.opengles)
    testImplementation(libs.lwjgl.egl)
    testRuntimeOnly(variantOf(libs.lwjgl) { classifier("natives-linux") })
    testRuntimeOnly(variantOf(libs.lwjgl.opengles) { classifier("natives-linux") })

    // Linux x86_64 OpenCV 4.13.0 natives so JVM unit tests can run the real vision code (the Android AAR has only
    // Android .so files). Java classes come from the AAR; only the native libraries are taken from these jars.
    opencvTestNatives(variantOf(libs.bytedeco.opencv.linux) { classifier("linux-x86_64") }) { isTransitive = false }
    opencvTestNatives(variantOf(libs.bytedeco.openblas.linux) { classifier("linux-x86_64") }) { isTransitive = false }
}

// Extract the .so files into one directory. They carry build-machine RUNPATHs, so the test JVM gets LD_LIBRARY_PATH.
val extractOpencvTestNatives = tasks.register<Sync>("extractOpencvTestNatives") {
    from(opencvTestNatives.elements.map { files -> files.map { zipTree(it.asFile) } }) {
        include("**/*.so", "**/*.so.*")
        exclude("**/*highgui*") // GUI module needs GTK; not used
        eachFile { path = name }
        includeEmptyDirs = false
    }
    into(layout.buildDirectory.dir("opencv-test-natives"))
}

tasks.withType<Test>().configureEach {
    val dir = extractOpencvTestNatives.map { it.destinationDir }
    dependsOn(extractOpencvTestNatives)
    doFirst {
        environment("LD_LIBRARY_PATH", dir.get().absolutePath)
        systemProperty("opencv.java.lib", dir.get().resolve("libopencv_java.so").absolutePath)
        System.getenv("MOTIONSCOUT_REQUIRE_GPU_TEST")?.let { environment("MOTIONSCOUT_REQUIRE_GPU_TEST", it) }
    }
}
