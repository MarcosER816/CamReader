package com.motionscout.settings

import com.motionscout.BuildConfig

/** One line of the About screen. [licence] as recorded in docs/RESEARCH.md (UNVERIFIED where it was not checked). */
data class Credit(val name: String, val version: String, val licence: String, val source: String)

/**
 * Phase 9 (D-052): what the app ships, for the About screen. Library versions come from gradle/libs.versions.toml
 * through BuildConfig; the models' facts mirror models/manifest.json, and AboutTest checks both against those files.
 */
object About {
    val libraries: List<Credit> = listOf(
        Credit("Kotlin standard library", BuildConfig.V_KOTLIN, "Apache-2.0", "https://kotlinlang.org"),
        Credit("Jetpack Compose (BOM)", BuildConfig.V_COMPOSE_BOM, "Apache-2.0", "https://developer.android.com/jetpack/compose/bom"),
        Credit("AndroidX Activity Compose", BuildConfig.V_ACTIVITY_COMPOSE, "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/activity"),
        Credit("AndroidX Lifecycle", BuildConfig.V_LIFECYCLE, "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/lifecycle"),
        Credit("AndroidX Core KTX", BuildConfig.V_CORE_KTX, "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/core"),
        Credit("CameraX", BuildConfig.V_CAMERAX, "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/camera"),
        Credit("LiteRT (+ GPU, Qualcomm NPU dispatch)", BuildConfig.V_LITERT, "Apache-2.0", "https://ai.google.dev/edge/litert"),
        Credit("OpenCV", BuildConfig.V_OPENCV, "Apache-2.0", "https://opencv.org"),
        Credit("kotlinx.serialization", BuildConfig.V_SERIALIZATION, "Apache-2.0", "https://github.com/Kotlin/kotlinx.serialization"),
        Credit("Room", BuildConfig.V_ROOM, "Apache-2.0", "https://developer.android.com/training/data-storage/room"),
    )

    /** Ultralytics release the YOLO files were exported with (models/manifest.json "ultralytics_version"). */
    const val ULTRALYTICS_VERSION = "8.4.247"

    /** The model files in assets/models, with the checkpoint each was made from (models/manifest.json). */
    val models: List<Credit> = listOf(
        Credit("yolo26n.tflite (COCO detector)", "yolo26n.pt, Ultralytics $ULTRALYTICS_VERSION", "AGPL-3.0", "https://docs.ultralytics.com/integrations/litert"),
        Credit("yolo26n_960x1280.tflite (COCO detector, whole picture)", "yolo26n.pt, Ultralytics $ULTRALYTICS_VERSION", "AGPL-3.0", "https://docs.ultralytics.com/integrations/litert"),
        Credit("yolo26n_w8a32.tflite (COCO detector, 8-bit weights)", "yolo26n.pt, Ultralytics $ULTRALYTICS_VERSION", "AGPL-3.0", "https://docs.ultralytics.com/integrations/litert"),
        Credit("yoloe26n_seg_custom.tflite (open vocabulary)", "yoloe-26n-seg.pt, Ultralytics $ULTRALYTICS_VERSION",
            "AGPL-3.0; the class words were encoded at export with MobileCLIP2, whose licence is UNVERIFIED", "https://docs.ultralytics.com/models/yoloe"),
        Credit("scene_regions.tflite (sky / water / ground)", "yolo26n-sem-ade20k.pt, Ultralytics $ULTRALYTICS_VERSION",
            "AGPL-3.0; trained on ADE20K, whose terms are UNVERIFIED", "https://docs.ultralytics.com/tasks/semantic"),
        Credit("mobilenet_v3_small_embedder.tflite (appearance)", "MediaPipe image embedder, float32",
            "Apache-2.0 (in the file's metadata)", "https://ai.google.dev/edge/mediapipe/solutions/vision/image_embedder"),
        Credit("osnet_x0_25_msmt17.tflite (who is who)", "OSNet x0.25, MSMT17 (K. Zhou, torchreid)",
            "MIT; trained on MSMT17, a data set for research", "https://huggingface.co/kaiyangzhou/osnet"),
    )

    const val PRIVACY = "No network permission: frames, photos and logs stay on this phone. Nothing is uploaded. " +
        "Photos go to Pictures/MotionScout, their sidecars to Download/MotionScout/captures."
}
