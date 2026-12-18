# MotionScout — Build Prompt for Claude Code (SETUP — read fully, then wait for the phase prompt)

Save this message as docs/MASTER_PROMPT.md in the repo. Working name: MotionScout.

## 0. What we are building
A personal, sideloaded Android app for exactly one device: a POCO F7 Ultra (Snapdragon 8 Elite, Adreno GPU, Hexagon NPU, 12/16 GB RAM, Android 16 / HyperOS). It is a computer-vision project, not a store app. The owner (Mark) is a programmer comfortable with C and Python; Kotlin is fine. Hot paths may be written in C/C++ via JNI/NDK if profiling proves it is needed.

End-to-end behaviour:
1. Survey mode — open the rear camera at the widest field of view available to third-party apps (target: the 120° ultrawide via the logical camera's minimum zoom ratio, ~0.6×; fallback: main 24 mm camera at 1.0×).
2. Motion detection — optical flow between frames, compensating for the phone's own motion (hand shake / panning); keep only motion not explained by camera ego-motion.
3. Object separation — group moving pixels into individual moving objects.
4. 3D motion vector per object — lateral/vertical motion from image-plane flow (angular velocity → m/s once distance is known); radial motion (approaching/receding) from the change in apparent size (scale rate → time-to-contact).
5. Classification of moving objects, aware of scene context:
   - Ground: person, car, bicycle, motorcycle, bus, truck, trailer, dog, cat, bird, other animal, other.
   - Sky: bird, airplane, helicopter, drone, other.
   - Water: boat, person/swimmer, animal, fish (at surface), floating plant/debris, other.
   - Any unclassified moving blob is kept as "unknown moving object" — never dropped.
6. On a NEW object (never captured in this session):
   1. compute the largest zoom that keeps the object in frame, given its position relative to centre, velocity, direction, zoom transition time and latency;
   2. cap at the optical maximum (60 mm, 2.5× telephoto) — never beyond optical in this step;
   3. drive the camera to that zoom (HAL may switch ultrawide → main → tele);
   4. take a high-resolution still, apply virtual (digital) zoom = crop around the predicted box, save with timestamp + metadata;
   5. use zoom/focal length + object pixel size to estimate distance;
   6. return to survey mode.
7. Prediction — from first identification, a Kalman-family predictor forecasts motion, handles turns, survives short occlusions; used to aim zoom/crop and to re-associate so no object is captured twice.
8. All processing on-device and offline. No network at runtime. Photos stay on the phone.

## 1. Non-negotiable working rules
1. Work in phases, in order. Don't start phase N+1 until phase N is DONE.
2. DONE means ALL of:
   - Clean checkout builds (./gradlew assembleDebug) AND the GitHub Actions workflow is green.
   - Every automated test in the phase's Proof section exists, runs in CI, passes. Paste real output into docs/proof/PHASE_N.md.
   - Every device check was performed by Mark on the real phone and his results are recorded in docs/proof/PHASE_N.md. Until then status = "AWAITING DEVICE VERIFICATION", not DONE.
   - docs/STATUS.md updated.
3. Never claim something works because it "should". Never fabricate numbers, benchmarks, API names, Gradle coordinates or versions.
4. Research before coding: for every library/API/model/dependency, check official docs / release notes / Maven Central, pin the verified version, record the URL in docs/RESEARCH.md. If docs contradict this prompt, docs win — note it in docs/DECISIONS.md.
5. You can't run code on the phone, so every phase ships: JVM unit tests with synthetic data; an offline replay path (app records clips + sensor logs; tests replay them); a Diagnostics screen that runs the phase checks on-device and exports JSON for Mark to paste back.
6. When stuck: try the listed fallback, then ask Mark ONE concrete question. Don't lower acceptance criteria without writing why in DECISIONS.md and getting Mark's OK.
7. Do NOT: use private/hidden Xiaomi camera APIs, root-only features or reflection hacks; open non-advertised camera IDs unless Phase 0 proves it necessary AND Mark approves; add analytics, ads or network permissions; upload any image.
8. Commit after each meaningful step. One branch per phase, merged when DONE.

## 2. Technology baseline (verify in Phase 0 — don't trust blindly)
- Language/UI: Kotlin, Jetpack Compose (Material 3), minSdk 31+, target/compile = latest stable SDK supporting Android 16.
- Camera: CameraX (Preview + ImageAnalysis + ImageCapture) with Camera2Interop for metadata; fall back to raw Camera2 if needed. Lens switching via setZoomRatio / CONTROL_ZOOM_RATIO on the logical camera. Needed metadata: CONTROL_ZOOM_RATIO_RANGE, LENS_INFO_AVAILABLE_FOCAL_LENGTHS, SENSOR_INFO_PHYSICAL_SIZE, LENS_INTRINSIC_CALIBRATION, LENS_FOCUS_DISTANCE, LENS_INFO_FOCUS_DISTANCE_CALIBRATION, LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID per frame.
- Optical flow & geometry: OpenCV for Android from Maven Central (4.9+). Sparse pyramidal Lucas–Kanade on a feature grid for ego-motion (homography + RANSAC); DIS optical flow (org.opencv.video.DISOpticalFlow) on a downscaled frame for dense residual motion.
- Sensors: gyroscope via SensorManager, timestamp-aligned to frames (ego-motion prior; important for textureless sky/water).
- Detection: LiteRT (successor to TFLite), GPU delegate, CPU fallback; optional Qualcomm NPU later. Baseline: Ultralytics YOLO26n exported to LiteRT .tflite (COCO: person, bicycle, car, motorcycle, bus, truck, train, boat, airplane, bird, cat, dog, horse, cow…).
- Open-vocabulary: YOLOE-26 (text-prompted, vocabulary baked in at export) for drone, helicopter, fish, trailer, floating plant (not in COCO). Fallback: fine-tune YOLO26n on a small custom dataset (Mark can do it in Colab/Kaggle).
- Scene context: sky/water/ground mask via a lightweight LiteRT segmentation model or YOLOE "sky"/"water" prompts; fallback heuristic (colour + position + low texture).
- Tracking: OC-SORT or ByteTrack re-implemented in Kotlin; Kalman state includes scale and scale velocity; ego-motion-compensate predicted boxes before association.
- Re-ID / dedup: appearance embedding per track (small LiteRT embedding model) + class + spatio-temporal gating.
- Storage: MediaStore → Pictures/MotionScout/, filename YYYYMMDD_HHmmss_SSS_<class>_<trackId>.jpg, EXIF + JSON sidecar; Room DB for session/capture log.
- Build/CI: Gradle Kotlin DSL, version catalog, GitHub Actions building the debug APK as an artifact, running unit tests, plus a Python job for model validation. Mark installs the APK from the Actions artifact.

Device facts to confirm in Phase 0 (public specs — the HAL may expose something different):
- Main: 50 MP, 24 mm, f/1.6, 1/1.55", OIS.
- Telephoto: 50 MP, 60 mm (2.5× optical), f/2.0, 1/2.76", OIS, close focus ~10 cm.
- Ultrawide: 32 MP, 15 mm, 120° FOV, f/2.2, 1/3.42".
- Optical span ≈ 0.6× → 2.5× relative to main. Beyond 2.5× is digital.
Known risk: many Xiaomi/POCO builds don't expose ultrawide/tele to third-party apps, or only via CONTROL_ZOOM_RATIO. Phase 0 must establish what's reachable before anything is designed around it.

## 3. Phases

Each phase lists: Goal → Tasks → Proof (automated) → Device checks (Mark) → If it fails, try → Don't.

### PHASE 0 — Research & device feasibility probe

GOAL: Turn every assumption in Section 2 into a verified fact for THIS phone, and produce a go/no-go per feature.

TASKS
1. Web research (official sources first). Fill docs/RESEARCH.md — for each: what it is, exact version, Gradle/pip coordinates, license, source URLs, 2-line "how we'll use it":
   CameraX + Camera2Interop zoom/lens switching; Camera2 multi-camera API; OpenCV Android Maven artifact (DIS + LK + findHomography in Java/Kotlin bindings?); LiteRT Android + GPU delegate (+ status of Qualcomm NPU); Ultralytics YOLO26 LiteRT export; YOLOE-26 export to LiteRT with custom vocabulary; a LiteRT sky/water segmentation option; a LiteRT re-ID/embedding model; OC-SORT and ByteTrack papers/reference code; pinhole distance estimation; scale-change time-to-contact.
2. Android project skeleton (enough to run the probe) + GitHub Actions workflow producing the APK artifact.
3. Camera Probe diagnostics screen that dumps to JSON (and shows on screen):
   - getCameraIdList(), each camera's LENS_FACING, REQUEST_AVAILABLE_CAPABILITIES (LOGICAL_MULTI_CAMERA?), getPhysicalCameraIds(), hardware level;
   - CONTROL_ZOOM_RATIO_RANGE of the back logical camera (min < 1.0 ⇒ ultrawide reachable);
   - focal lengths, sensor physical size, pixel array size, intrinsics/distortion if present, min focus distance, focus distance calibration type;
   - supported YUV_420_888 and JPEG output sizes (is full 50 MP exposed?);
   - live test: sweep zoom ratio min→max in steps; per step log LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID, actual focal length in the capture result, and switch latency (ms from request to first frame from the new physical camera);
   - concurrent camera support (getConcurrentCameraIds) — can a wide stream stay open while tele streams? Record the answer;
   - LiteRT smoke test: load YOLO26n .tflite, 50 inferences on GPU and on CPU, report median latency.
4. docs/DECISIONS.md: camera API choice, survey zoom, optical max zoom ratio, whether lens switching is automatic, detection models, segmentation choice, re-ID choice, plan for each "not available" result.

PROOF (automated)
- CI green; APK artifact produced.
- Unit test parsing a sample probe JSON into a DeviceCameraProfile data class (later phases use this, never hardcoded numbers).
- Python CI job that exports/loads the chosen .tflite model(s) and runs them on 5 sample COCO images, asserting expected classes (verifies the exact file the app ships).

DEVICE CHECKS (Mark)
- Install APK → Camera Probe → "Export JSON" → paste it back.
- Report: did the preview visibly switch to ultrawide at min zoom and to telephoto near 2.5×?

IF IT FAILS, TRY
- No ultrawide via zoom ratio → raw Camera2 on the logical camera with CONTROL_ZOOM_RATIO; then setPhysicalCameraId. Still no → survey at 1.0× main, record the limitation.
- No telephoto → optical max = 1.0× main; "zoom" = sensor crop on the 50 MP main.
- YOLOE won't export/run → fine-tune plan; ship YOLO26n first.

DON'T design any later phase around a capability the probe didn't confirm.

GATE: DONE only after Mark's probe JSON is committed to docs/proof/phase0_probe.json and DECISIONS.md reflects it.

### PHASE 1 — App shell, camera preview at widest FOV, debug HUD, clip recorder

GOAL: Stable full-screen preview at the survey zoom with the frame-pipeline skeleton.

TASKS
- Compose UI: full-screen preview, edge-to-edge, keep-screen-on; handle portrait + landscape (or lock one and say which).
- Camera permission flow; storage via MediaStore (no legacy storage permission).
- Pipeline skeleton: ImageAnalysis (KEEP_ONLY_LATEST) at a fixed analysis resolution chosen from probe data (e.g. 640×480 or 1280×720), timestamped frames, single-threaded analysis executor, a FrameBus other modules subscribe to.
- Debug HUD: FPS (preview & analysis), analysis latency, zoom ratio, active physical camera ID, thermal status.
- Clip recorder (debug): record N seconds of analysis frames (grayscale or downscaled YUV) + gyro samples + capture metadata as a replayable bundle; "Share bundle" button.
- ReplaySource that feeds a recorded bundle through the same pipeline (used by tests).

PROOF (automated)
- Unit tests: frame-timestamp ↔ gyro alignment (synthetic); replay bundle write → read round-trip is lossless.
- CI green.

DEVICE CHECKS (Mark)
- Preview opens at the survey zoom from Phase 0; HUD shows ≥25 FPS analysis; record a 10 s clip of a street/park with people/cars and share it (becomes test data).

DON'T add detection yet.

### PHASE 2 — Ego-motion-compensated optical flow & moving-object segmentation

GOAL: From consecutive frames, output moving-object blobs (mask, bbox, mean residual flow), robust to handheld use.

TASKS
1. Ego-motion: features on a grid (FAST/GFTT), pyramidal LK tracking, homography with RANSAC (background model). Fuse gyro rotation as prior/fallback when inliers are few (sky/water).
2. Dense residual flow: DIS flow on a downscaled frame (e.g. 320×240), minus homography-predicted flow → residual flow.
3. Motion mask: adaptive threshold on residual magnitude (per-frame noise floor), temporal consistency over 2–3 frames, morphology, connected components → blobs with min-area filter.
4. Per-blob features: bbox, centroid, mean residual flow vector, area, area change rate (first approaching/receding cue).
5. Debug overlay: mask tint + flow arrows + blob boxes. Per-stage performance counters.

PROOF (automated)
- Synthetic frame tests (JVM + OpenCV): textured background moved by a known homography + a square moving differently →
  - homography error < 1 px RMS on background corners;
  - moving blob IoU ≥ 0.8 vs ground truth;
  - ZERO blobs when only the camera moves;
  - a square growing 5%/frame reports positive area-change rate.
- Replay test on Mark's clip: runs end-to-end without crash; log blobs per frame.
- Timing test on replay: per-stage ms (informational).

DEVICE CHECKS (Mark)
- Handheld slow pan over a static scene → few/no blobs. Person walking across → one stable blob. Analysis ≥20 FPS.

IF IT FAILS, TRY: lower DIS resolution / ULTRAFAST preset; dense flow every other frame; hot loop in C++ via JNI; gyro-only compensation when RANSAC inlier ratio is low.

Don't stop until done; then give me the device checklist.

## 4. Files you must maintain
- docs/MASTER_PROMPT.md — this file (don't change requirements without Mark's OK).
- docs/RESEARCH.md — every technology, version, source URL.
- docs/DECISIONS.md — every choice + reason + rejected alternatives.
- docs/STATUS.md — table: Phase | Status (TODO / IN PROGRESS / AWAITING DEVICE VERIFICATION / DONE) | Proof link | Known limitations.
- docs/proof/PHASE_N.md — real test output, CI run link, device results.
- docs/DEVICE_CHECKS.md — exact checklist for the current phase, followable on the phone without reading code.

## 5. How to talk to Mark
- End of each phase: summary (≤10 lines), the device checklist, and exactly what to paste back.
- Ask only when a decision changes the design and can't be resolved from docs or the probe. One question at a time, with your recommended answer.

Acknowledge you've saved this, then wait for the PHASE 0 prompt.
