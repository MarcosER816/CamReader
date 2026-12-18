# DECISIONS

Format: decision · why · rejected alternatives · status. "PROVISIONAL — pending probe" means the
decision is the plan, but the device JSON (docs/proof/phase0_probe.json) decides it. After Mark's
JSON arrives, each provisional entry is updated to FINAL with the measured numbers.

## D-001 Branching
- **Decision:** all work happens on `claude/laughing-dirac-w066ex`; phases are separated by commits (and a tag per DONE phase).
- **Why:** the build session may push to that branch only. MASTER_PROMPT rule 8 asks for one branch per phase; this is the
  closest allowed. Mark can ask for per-phase branches if he wants them.
- **Status:** FINAL unless Mark objects.

## D-002 Camera API
- **Decision:** CameraX 1.7.0 (Preview + ImageAnalysis + ImageCapture, Camera2Interop for per-frame metadata) for the
  app pipeline; raw Camera2 for the Phase 0 probe and as the fallback pipeline.
- **Why:** CameraX `setZoomRatio()` maps to `CONTROL_ZOOM_RATIO` on the logical camera, which is exactly the lens-switch
  mechanism we need, with far less lifecycle code. The probe uses raw Camera2 because it needs exact per-frame
  `LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID` and timing.
- **Decision rule once the JSON arrives:** if CameraX's back camera is the same logical id as Camera2's and its
  `backZoomMin` equals Camera2's `CONTROL_ZOOM_RATIO_RANGE` min (< 1.0), use CameraX. If CameraX picks a different id or
  clamps the range, use Camera2 for the survey/capture session.
- **Rejected:** Camera2 everywhere (more code, no benefit if CameraX exposes the range); vendor SDKs / hidden Xiaomi APIs
  (forbidden by rule 7).
- **Status:** PROVISIONAL — pending probe.

## D-003 Survey zoom
- **Decision:** survey at `DeviceCameraProfile.zoomRatioMin` **only if** the sweep shows the ultrawide physical camera
  active at that ratio (`ultrawideReachableViaZoom == true`). Otherwise 1.0× main.
- **Not available plan:** (1) Camera2 + `CONTROL_ZOOM_RATIO` (the probe already uses this path); (2) a physical stream
  from the ultrawide via `OutputConfiguration.setPhysicalCameraId()` (probe trial "single physical stream" tells us
  if it works); (3) survey at 1.0× main, recorded in STATUS known limitations.
- **Status:** PROVISIONAL — pending probe.

## D-004 Optical max zoom ratio
- **Decision:** `DeviceCameraProfile.opticalMaxZoomRatio` — the zoom ratio at which the sweep first saw the telephoto
  physical camera become active (sweeping up). Never the hardcoded 2.5. Without a tele, 1.0.
- **Why:** the HAL decides when it switches to the tele; below that ratio it is digitally cropping the main sensor, so
  the switch-in ratio is the smallest ratio that actually uses tele optics. The computed value
  `tan(hFOV_main/2)/tan(hFOV_tele/2)` from focal length/sensor size is kept as a cross-check.
- **Not available plan:** optical max = 1.0× main; "zoom" = crop on the main sensor, using the maximum-resolution
  stream (`SENSOR_PIXEL_MODE_MAXIMUM_RESOLUTION`) if the probe shows `ULTRA_HIGH_RESOLUTION_SENSOR` and a
  max-res JPEG/YUV size.
- **Status:** PROVISIONAL — pending probe.

## D-005 Is lens switching automatic?
- **Decision:** treated as automatic only if the zoom sweep shows the active physical id changing with the zoom ratio
  (switch-in ratios + latency recorded per step). Capture timing (Phase "capture") will use the measured median/max
  switch latency, not a guess.
- **Not available plan:** if `CONTROL_ZOOM_RATIO` never changes the physical camera, but physical streams work, switch
  lenses by reconfiguring the session with a physical stream (slower; latency to be measured then). Physical ids used
  are only those advertised by `getPhysicalCameraIds()` (public API, allowed by rule 7).
- **Status:** PROVISIONAL — pending probe.

## D-006 Detection model and accelerator
- **Decision:** YOLO26n, LiteRT, NMS-free head (`nms=False`), FP32 file on the GPU accelerator (the GPU runs it in FP16);
  `w8a32` (INT8 weights, 2.8 MB) kept as the CPU candidate. Pick per accelerator from the on-device benchmark.
- **Why:** NMS-free output (1000×6 rows) needs no NMS code on the phone; both files pass the COCO check in CI.
- **NPU:** deferred. LiteRT's Qualcomm path lists SM8750 as supported, but needs Qualcomm runtime libraries delivered
  outside Maven; revisit only if the GPU latency is not good enough.
- **Rejected:** full INT8 (`quantize=8`) — the export disables the NMS-free head for INT8.
- **Status:** model choice FINAL (CI-validated); accelerator PROVISIONAL — pending on-device benchmark.

## D-007 Open-vocabulary classes (drone, helicopter, fish, trailer, floating plant)
- **Decision:** YOLOE-26n-seg exported with **only** the five non-COCO words; YOLO26n handles all COCO classes.
- **Why (measured here):** with a broad 20-word vocabulary, YOLOE-26n labelled a COCO dog "cat" (0.77) and an elephant
  "horse" (0.60) — identical in PyTorch, so it is the model, not the export. YOLOE-26s did not fix the dog. With the
  5-word vocabulary it fires on nothing in the 8 COCO8 images except "floating plant" 0.67 on a potted plant (a
  semantic near-miss; water-mask gating is the planned mitigation).
- **Open risk:** recall on real drones/helicopters/fish/trailers is **unverified** — no such images in the test set.
  Before the classification phase relies on it, Mark supplies ~10 test photos per class (or we find CC-licensed ones);
  if recall is poor → fine-tune YOLO26n on a small custom dataset (Colab/Kaggle), as the master prompt's fallback.
- **Status:** export GO; accuracy PROVISIONAL.

## D-008 Scene segmentation (sky / water / ground)
- **Decision:** evaluate YOLO26n semantic segmentation (ADE20K: sky 2, water 21, sea 26, river 60, lake 128; road/grass/
  earth/field/sand for ground) at a reduced input size, run ~1 Hz (scenes change slowly), argmax to a 3-class mask.
- **Why:** pretrained on the classes we need, same export path and runtime as the detector.
- **Rejected for now:** a dedicated sky/water dataset model (none found in an official LiteRT form).
- **Not available plan:** YOLOE prompts "sky"/"water"; then the heuristic (colour, position, texture, gyro horizon).
- **Status:** PROVISIONAL — not exported or measured yet; decided in the scene-context phase.

## D-009 Re-ID / appearance embedding
- **Decision:** candidate MediaPipe Image Embedder MobileNet-V3 small (1024-D, 224×224, LiteRT); used with class and
  spatio-temporal gating, not alone.
- **Blocker:** licence not stated on the official page — must be verified before it is committed to the repo.
- **Alternative:** OSNet (MIT, persons only) or features from the YOLO26n-cls backbone (AGPL like the detector).
- **Status:** PROVISIONAL.

## D-010 Tracker
- **Decision:** OC-SORT re-implemented in Kotlin, with ByteTrack's second association pass for low-score detections.
  Kalman state includes scale and scale velocity; predictions are ego-motion-compensated (homography) before association.
- **Why:** OC-SORT's observation-centric re-update handles occlusions and non-linear motion (turns) better than SORT;
  ByteTrack's low-score pass keeps small/far objects. Both MIT (OC-SORT README); we copy no code.
- **Status:** FINAL (design).

## D-011 SDK levels
- **Decision:** minSdk 34, targetSdk 36 (Android 16 = the phone), compileSdk 37.1.
- **Why:** minSdk 34 is LiteRT's Qualcomm NPU requirement and below the phone's 36, so an unexpected OS version
  doesn't block install; compileSdk 37.1 is required by Compose BOM 2026.12.00 (AAR metadata); targetSdk 36 keeps
  Android 16 runtime behaviour, matching the device.
- **Status:** FINAL.

## D-012 Build toolchain
- **Decision:** AGP 9.5.3, Gradle 9.6.1, Kotlin 2.5.0 (built-in Kotlin), JDK 21 in CI (AGP needs ≥ 17).
- **Why:** latest stable AGP; Gradle 9.6.x is AGP 9.5's documented minimum/default (9.9.4 exists, but AGP 9.5's known
  issues list deprecation noise with Gradle 9.8). Kotlin 2.5.0 is current stable and matches the compose plugin.
- **Status:** FINAL.

## D-013 OpenCV 4.13.0 (not 5.1.0)
- **Why:** 4.13.0 matches the master prompt's "4.9+" API (findHomography in `Calib3d`); 5.x renamed modules
  (`geometry`, `calib`). Both contain DIS and LK. Revisit only if 5.x brings a measured speed-up.
- **Status:** FINAL.

## D-014 Models stored in git, pinned by SHA-256
- **Decision:** the exact .tflite files live in `app/src/main/assets/models/` (24 MB total), hashed in
  `models/manifest.json`; a JVM unit test and the Python CI job both check the hash, so the APK ships what CI validated.
- **Why:** the Ultralytics export embeds a timestamp, so re-exporting in CI would never produce the shipped bytes.
- **Rejected:** Git LFS (extra CI setup, quota); exporting in CI (needs torch + 242 MB text encoder per run).
- **Status:** FINAL.

## D-015 CI actions
- **Decision:** checkout / setup-java (built-in Gradle cache) / setup-python / upload-artifact only.
- **Rejected:** `gradle/actions/setup-gradle` v6 — its caching component comes with separate terms of use; not needed.
- **Status:** FINAL.

## D-016 Distance and time-to-contact
- **Decision:** distance from the pinhole model with per-class real-size priors (`Z = f_px·H/h_px`, f_px from the
  profile's focal length and sensor width, or intrinsics if the HAL publishes them); time-to-contact from the scale rate
  `τ = s/ṡ`, which needs no distance. Both carry an uncertainty from the size prior.
- **Status:** FINAL (method); numbers validated in their phase.

## D-017 Debug APK size (~100 MB)
- **Decision:** accept for now: unminified debug dex (~40 MB), OpenCV (24 MB), models (24 MB). Sideloaded only.
- **Later:** R8 on a release build if size becomes a problem.
- **Status:** FINAL for Phase 0.
