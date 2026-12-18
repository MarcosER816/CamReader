# MotionScout (CamReader)

Personal, sideloaded Android computer-vision app for one phone (POCO F7 Ultra): detect, track and photograph moving
objects, fully offline. Requirements: [docs/MASTER_PROMPT.md](docs/MASTER_PROMPT.md). Progress: [docs/STATUS.md](docs/STATUS.md).

- Build: `./gradlew assembleDebug testDebugUnitTest` (JDK 17+, Android SDK with platform 37.1).
- Install: download the `motionscout-debug-apk` artifact from the latest green CI run.
- Models: `models/` (export recipe, SHA-256 manifest, Python validator); the .tflite files live in `app/src/main/assets/models/`.
