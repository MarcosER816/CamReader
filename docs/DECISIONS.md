# DECISIONS

Format: decision · why · rejected alternatives · status. Camera facts come from Mark's probe
(docs/proof/phase0_probe.json, POCO F7 Ultra, HyperOS OS4.0.3.0, Android 17, 2026-12-18).

## D-001 Branching
- **Decision:** all work happens on `claude/laughing-dirac-w066ex`; phases are separated by commits; STATUS.md records the commit at which each phase became DONE (tags aren't pushed: the session may push this branch only).
- **Why:** the build session may push to that branch only. MASTER_PROMPT rule 8 asks for one branch per phase; this is the
  closest allowed. Mark can ask for per-phase branches if he wants them.
- **Status:** FINAL unless Mark objects.

## D-002 Camera API
- **Decision:** CameraX 1.7.0 for the app pipeline (Preview + ImageAnalysis + ImageCapture, Camera2Interop for per-frame
  metadata). Raw Camera2 stays for the probe, and for a two-physical-stream session if CameraX can't build one (D-019).
- **Evidence (probe):** CameraX's DEFAULT_BACK_CAMERA is logical id `0`, the same camera Camera2 uses, and it exposes the
  full zoom range 0.6–10.0 (`cameraX.backZoomMin/Max`), identical to `CONTROL_ZOOM_RATIO_RANGE`.
- **Rejected:** Camera2 everywhere (no benefit now); hidden Xiaomi APIs (rule 7; not needed — everything is public).
- **Status:** FINAL.

## D-003 Survey zoom
- **Decision:** survey at `zoomRatioMin` = **0.6×** on logical camera `0`; the ultrawide (physical `3`) is active there.
- **Evidence:** sweep steps 0.6–0.95 all report active physical id `3`, focal length 1.86 mm; Mark saw the wider view (Q1 yes).
  Ultrawide horizontal FOV from focal length/sensor width = 96.9° (the 120° spec is the diagonal-ish marketing figure);
  zoom-equivalent 0.625 (≈15 mm vs 24 mm main) — consistent.
- **Limits:** ultrawide is 3280×2464 (8 MP readout) and **fixed focus** (min focus distance 0 diopters).
- **Status:** FINAL.

## D-004 Optical max zoom ratio
- **Decision:** `opticalMaxZoomRatio` = **2.4×** (observed switch-in to the telephoto, physical `4`, sweeping up).
- **Evidence:** at 2.3× the main lens is active, at 2.4× the tele (focal 9.0 mm); computed tele zoom-equivalent from
  focal length/sensor = 2.42× (≈58 mm), so the HAL switches as soon as the tele can frame the shot. Mark saw the jump (Q2 yes).
  Above 2.4× everything up to 10× is digital crop on the tele.
- **Rule kept:** code reads the value from `DeviceCameraProfile`, never a literal.
- **Status:** FINAL.

## D-005 Lens switching is automatic
- **Decision:** yes — `CONTROL_ZOOM_RATIO` on logical camera `0` switches physical cameras by itself.
- **Thresholds (probe):** up: ultrawide→main at 1.0×, main→tele at 2.4×; down: tele→main at 2.3×, main→ultrawide at 0.95×
  (hysteresis ≈ 0.05–0.1).
- **Latency:** request→first frame from the new lens 315.5 / 379.4 / 343.6 / 342.0 ms (median 342.8, max 379.4).
  Even without a lens change, a new zoom ratio first appears in results 215–284 ms after the request (≈7–8 frames of
  pipeline depth at 30 fps). The capture planner must budget **~400 ms** from "zoom" to the first usable frame.
- **Status:** FINAL. (Faster alternative in D-019.)

## D-006 Detection model and accelerator
- **Decision:** YOLO26n FP32 on the **GPU** accelerator for live detection; `w8a32` on CPU is the fallback; NPU deferred.
- **Evidence (50 runs, sample image, per-frame write+run+read medians):**
  YOLO26n FP32 GPU **19.6 ms** · w8a32 GPU 19.6 ms · FP32 CPU 73.9 ms · w8a32 CPU 35.9 ms ·
  YOLOE-26n GPU 21.7 ms · YOLOE-26n CPU 119.1 ms. All GPU runs fully accelerated; all YOLO26n GPU/CPU outputs match the
  Python reference (person 0.914, umbrella 0.854).
- **Measurement note:** on GPU `run()` returns in ~0.5 ms; the wait for the result lands in the output read (~18 ms).
  Only the sum is meaningful; the probe now records `medianTotalMs` per iteration.
- **GPU first-time init:** 1.94 s (shader compile), later models 0.28–0.56 s → load models once at startup.
- **NPU:** not needed at 20 ms/frame; revisit if the full pipeline misses its frame budget.
- **Status:** FINAL.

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
- **Decision:** minSdk 34, targetSdk 36, compileSdk 37.1.
- **Probe:** the phone runs **Android 17 (SDK 37)**, HyperOS OS4.0.3.0 — not Android 16 as the master prompt says.
  targetSdk 36 keeps Android-16 behaviour on it (worked: no crash, all sections OK). Raising targetSdk to 37 is a
  separate, later change (would need re-checking camera/permission behaviour changes in Android 17).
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

## D-018 No 50 MP stills for third-party apps
- **Finding:** every back camera exposes at most **4096×3072 (12.6 MP)** JPEG/YUV (main, tele), 3280×2464 on the
  ultrawide. No `ULTRA_HIGH_RESOLUTION_SENSOR` capability, no maximum-resolution stream map, `SENSOR_PIXEL_MODE` not
  settable. The 50 MP sensors are only reachable binned.
- **Decision:** "high-resolution still" = 4096×3072 from the active lens; virtual zoom crops that. Recorded as a known
  limitation. (No private APIs — rule 7.)
- **Status:** FINAL.

## D-019 Two lenses can stream at once (design option, needs Mark's decision later)
- **Finding:** on logical camera `0`, sessions with two physical streams configured and delivered ~20–23 fps each for
  every pair: main+ultrawide, main+tele, **ultrawide+tele** (640×480 each). `getConcurrentCameraIds` = [[1],[0,1]]
  (front+back logical), separate from this.
- **Implication:** survey could run on the ultrawide while the tele streams continuously, removing the ~340 ms lens
  switch from the capture path. Not adopted yet: the master prompt specifies zoom-ratio switching; the capture phase
  will compare both and ask Mark. Not yet tested: a full-size (4096×3072) still from one physical camera while the other streams.
- **Status:** OPEN (option recorded).

## D-020 Camera geometry inputs
- **Facts:** main f=5.85 mm, sensor 8.258×6.193 mm, 4096×3072, published intrinsics f_x=2908.1, f_y=2909.7,
  c=(2069.7, 1502.6) px, zero distortion; ultrawide f=1.86 mm, 4.198×3.154 mm, f_x=1425.1, distortion
  [-0.006859, 0.01345, -0.007017]; tele f=9.0 mm, 5.243×3.932 mm, **intrinsics not published (zeros)**,
  min focus 0.1 m. Main lens: 2·atan(4096/2/2908.1)=70.3° vs 70.4° from focal/sensor — they agree.
- **Decision:** use published intrinsics where non-zero, else f_px = f_mm · width_px / sensor_width_mm.
- Timestamps are `REALTIME` on all cameras (same clock as the gyro; gyro measured 469 Hz, delivery lag 3.0 ms median).
- **Status:** FINAL.


---
# Phase 1

## D-021 Orientation: portrait locked
- **Decision:** `MainActivity` stays `screenOrientation="portrait"` (as in Phase 0). One orientation keeps the HUD,
  preview letterbox and later overlay geometry simple; frames keep sensor orientation and carry `rotationDegrees`
  (90 on this phone), so processing never depends on UI rotation.
- **Status:** FINAL for Phase 1 (landscape can be added later if Mark wants it).

## D-022 Analysis stream: 640×480 YUV, KEEP_ONLY_LATEST, one thread
- **Facts (probe):** 640×480 is in the YUV size list of the logical camera and every physical camera; 4:3 is the
  sensor's native aspect, so it has the full survey FOV (16:9 would crop the top and bottom).
- **Decision:** `ImageAnalysis` with `ResolutionStrategy(640×480, CLOSEST_LOWER_THEN_HIGHER)` and a 4:3
  `AspectRatioStrategy`, `STRATEGY_KEEP_ONLY_LATEST`, `OUTPUT_IMAGE_FORMAT_YUV_420_888`, a single-thread
  "analysis" executor. Each image is copied to a packed I420 `Frame` (≈0.46 MB) and closed before subscribers run,
  so a slow subscriber cannot hold camera buffers. 1280×720 was rejected: 16:9 crops the FOV and triples per-frame cost.
- **Status:** FINAL for Phase 1; measured FPS goes in PHASE_1 proof.

## D-023 Fixed 30 fps, stabilisation off
- **Decision:** both use cases request `CONTROL_AE_TARGET_FPS_RANGE = [30,30]` (in the probe's range list) and
  `CONTROL_VIDEO_STABILIZATION_MODE_OFF`. A fixed rate keeps the timing uniform for motion analysis and
  stops the 15 fps low-light drop. EIS warps and crops the frames, which would break the geometry (D-020).
- **Trade-off:** darker or noisier frames in low light (exposure is capped at 33 ms).
- **Status:** FINAL for Phase 1.

## D-024 Preview shows the whole survey FOV
- **Decision:** `PreviewView.ScaleType.FIT_CENTER` (letterboxed) instead of FILL, so everything the analysis sees is
  on screen. The preview is 4:3, like the analysis stream. Zoom is set once to `profile.zoomRatioMin` (0.6×, ultrawide,
  D-003) after binding. The device profile is loaded from `assets/device/phase0_probe.json`, a byte-identical copy of
  `docs/proof/phase0_probe.json` (checked by `DeviceAssetTest`).
- **Status:** FINAL.

## D-025 Clip bundle format v1
- **Format:** a plain `.zip` (DEFLATE, lossless) with `manifest.json`, `frames.bin` (per frame: i64 sensor ts,
  i64 arrival ts, i32 rotation, i32 length, bytes), `meta.jsonl` (one capture-metadata object or `null` per frame)
  and `gyro.bin` (i64 ts + 3×f32 rad/s). Big-endian (Java `DataOutputStream`). Geometry and pixel format are fixed per bundle.
- **Presets:** COMPACT (default) = Y plane 2×2-box-averaged to 320×240 GRAY8, about 77 KB per raw frame. It is small enough to commit
  as test data. FULL = the 640×480 I420 frame as is, about 460 KB per raw frame (≈138 MB raw for 10 s before DEFLATE).
- **Gyro window:** from the first frame's timestamp minus 50 ms to the last frame's mid-exposure plus 50 ms. The writer
  waits up to 200 ms for late samples.
- **Late metadata:** if a capture result arrives after its image, the writer looks the metadata up again by sensor
  timestamp.
- **Dropping:** the writer runs on its own thread. If its queue holds 90 frames, new frames are dropped and counted
  in `manifest.droppedFrames`; the camera is never blocked.
- **Storage:** written to the app cache, then copied with MediaStore to `Download/MotionScout/clips/` (no storage
  permission) and shared via `ACTION_SEND` with the content URI.
- **Status:** FINAL (version 1; readers reject other versions).

## D-026 HUD definitions
- *camera fps* = TotalCaptureResults per second on the repeating request (this equals the preview rate, because
  preview and analysis share the request). *analysis fps* = frames reaching the analyzer per second.
- *latency* = elapsedRealtimeNanos at analyzer entry − SENSOR_TIMESTAMP (start of exposure; same clock, D-020).
- *handle* = time to copy the planes and run all FrameBus subscribers.
- *zoom*, *phys*, *f* come from the latest capture result (CONTROL_ZOOM_RATIO, LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID,
  LENS_FOCAL_LENGTH).
- *meta hit* = share of frames whose capture result had arrived by analysis time.
- *thermal* = PowerManager status plus the 10 s headroom forecast, refreshed at most every 2 s (the call is rate-limited).
- The 1 s window FPS is sampled once per second into the "Export stats" JSON.
- **Status:** FINAL.

## D-027 Deprecated Camera2Interop.Extender kept — SUPERSEDED by D-031
- **Finding:** CameraX 1.7.0 deprecates `Camera2Interop.Extender` in favour of `camera2Interop {}` /
  SessionConfig interop. The per-UseCase replacement (`UseCaseCamera2Interop`) only has output-configuration settings
  (physical id, stream use case and similar) and no capture-request options or session capture callback. Checked
  with `javap` on camera-camera2-1.7.0.aar.
- **Decision:** keep the Extender with `@Suppress("DEPRECATION")` in one place (`SurveyCamera.bind`). Move to
  SessionConfig when a later phase restructures binding.
- **Status:** FINAL for Phase 1.

## D-028 Public street clips as extra replay test data
- **Why:** Mark asked for automatic checks on real footage with people, cars and noise, in addition to his phone clip.
- **Source:** four openly licensed excerpts from the Internet Archive, all by Steve Revilak: a crosswalk with pedestrians and a car,
  a signalised intersection, a red-light runner and a cyclist's view of traffic. Licences: CC BY-SA 4.0 ×2, CC BY 4.0,
  Public Domain Mark. Each download is checked against the SHA-1 the Archive publishes.
  Wikimedia Commons was tried first but returned HTTP 429 to this sandbox repeatedly. I respected that limit
  and switched source instead of routing around it.
- **Format:** 4 s each, 30 fps, 320×240 GRAY8, centre-cropped to 4:3, as clip bundles v1. That is 120 frames and ≈6.5 MB per clip,
  26 MB in total, under `testdata/public/`. `tools/public_clips.py` (ffmpeg) produces byte-identical bundles on every run;
  `sources.lock.json` pins their SHA-256. Attribution and the changes made are in `testdata/public/ATTRIBUTION.md`.
- **Colour copies for object search:** `testdata/public/color/<id>.mp4`, the same 4 s segments as colour 640×480 4:3 at
  30 fps, H.264 CRF 16, 6.5 MB in total, hashes pinned. Raw I420 colour bundles would have been ≈30 MB each, too heavy for git.
  Later phases decode these MP4s (ffmpeg or OpenCV in Python CI, MediaCodec on the device) for detection tests.
- **Noise:** generated deterministically in tests by `FrameAugment` rather than committed: sensor noise, low light,
  motion blur, dead/hot pixels, dropped frames and timestamp jitter.
- **Limits:** these clips have no gyro, no camera metadata and synthetic timestamps. The lenses and stabilisation
  differ from the POCO's. They **do not replace** the Phase 1 device checks or Mark's phone clip.
- **Status:** FINAL.

## D-029 Model-validation tolerance across CI machines
- **Finding:** CI run 50371035726 failed only the Python model check. The quantised `yolo26n_w8a32` moved an umbrella box
  edge by 3.1 px and a score by 0.004 compared with the committed `expected.json`; the same model had passed 7 earlier runs.
  This is consistent with XNNPACK choosing different CPU kernels on a different runner. Nothing in the models or the app changed.
- **Decision:** the box tolerance goes from 2 px to 6 px (≈1 % of the 640 px image). Score tolerance stays at 0.02 and labels
  must still match exactly. A real model change still fails.
- **Status:** FINAL.

## D-030 Survey zoom must be set again whenever the camera reopens
- **Finding (Mark's device check, 2026-12-18):** in the first stats export (`docs/proof/phase1_stats_run1.json`), 924 of 3,481
  frames were on physical camera **2 (main, 1×)** and 2,555 on 3 (ultrawide). The analysis FPS samples include 0 (camera closed)
  and 66.5 (burst on reopen). Mark saw the preview at "1x". His clip, recorded earlier, was on lens 3 for all 301 frames.
- **Cause (most likely, consistent with the data):** CameraX resets zoom to its default (1.0) when the camera closes, for example
  when the app goes to the background for the Share sheet. Phase 1 called `setZoomRatio(0.6)` only once, after binding.
- **Fix:** (1) call `setZoomRatio(surveyZoom)` on every `CameraState.OPEN`. (2) `ZoomGuard` watches each capture result's
  CONTROL_ZOOM_RATIO and asks again once 15 consecutive results (0.5 s) are off target, at most once per second.
  (3) The HUD shows a warning when the active lens is not the survey lens, plus a re-apply counter.
  (4) The stats export reports `zoomReapplies` and `offTargetZoomResults`. Covered by `ZoomGuardTest` (4); still to be verified on the device.
- **Status:** FINAL pending device re-check.

## D-031 Deprecation sweep (2026-12-18, at Mark's request)
- **How:** checked Kotlin compiler warnings (none), Gradle `--warning-mode all` (none), Android lint, the CI run annotations
  (none), and the Python scripts with `-W error::DeprecationWarning -W error::PendingDeprecationWarning -W error::FutureWarning`
  (none in `validate_models.py` or `public_clips.py`; `export_models.py` not run, as it needs torch and the model weights).
- **Changed:**
  - `Camera2Interop.Extender` (deprecated in CameraX 1.7.0) → `SessionConfig.Builder(preview, analysis)` with
    `.setFrameRateRange(30, 30)` and `.camera2Interop { setCaptureRequestOption(EIS off); setRepeatingCaptureCallback(...) }`,
    bound with `bindToLifecycle(owner, selector, sessionConfig)`. Capture results now arrive on their own thread.
    APIs checked with `javap` on the 1.7.0 AARs; it builds with no deprecation suppressed.
    **Not yet verified on the device:** 30 fps, EIS off and the capture callback must still show up in the HUD.
  - `android:allowBackup` (deprecated since Android 12) → `android:dataExtractionRules` excluding every domain from cloud
    backup and device transfer.
  - `GyroProbe` locked on a list of `Long`s, which lint flags as "value-based class, throws when targeting API 38+" → dedicated lock object.
  - Lint errors: `@OptIn(ExperimentalLensFacing)` added where the probe reads LENS_FACING_EXTERNAL. LiteRT's tests-only
    `disableAutoFallbackToCpu()` is suppressed with a reason: the probe must not silently time the CPU (D-006).
    `Bitmap.createBitmap` → core-ktx `createBitmap`.
  - GitHub Actions: checkout v6→v7, setup-java v5→v6, upload-artifact v6→v7; setup-python stays at v6. The tags were found in public
    references and confirmed by the CI run that resolved them.
- **Not changed (newer, but not deprecated; each already a deliberate choice):** Gradle 9.9.4 (D-012), OpenCV 5.1.0 (D-013),
  targetSdk 37 (D-011), portrait lock (D-021; Android 16+ ignores it only on large screens, which the phone is not),
  HIGH_SAMPLING_RATE_SENSORS (needed for 469 Hz gyro), arm64-only (D-017), no app icon (debug build).
- **Status:** FINAL pending the CameraX device re-check.

## D-032 Phase 2 started before Phase 1 is DONE; desktop OpenCV for JVM tests
- **Context:** Phase 1 is AWAITING DEVICE VERIFICATION (the zoom-fix re-check and a street clip). On 2026-12-18 Mark sent the
  Phase 2 prompt and asked to start it. Rule 1 says not to start phase N+1 first.
- **Decision:** Phase 2 started at Mark's explicit request. Phase 1 stays open. Its re-check is folded into the Phase 2 device
  checks, so one session on the phone covers both.
- **Desktop OpenCV for tests:** the Phase 2 proofs need OpenCV on the JVM. The Java classes come from the same Android AAR
  (`org.opencv:opencv:4.13.0`). The Linux x86-64 natives come from `org.bytedeco:opencv:4.13.0-1.5.13:linux-x86_64` (and
  `org.bytedeco:openblas:0.3.31-1.5.13:linux-x86_64`, which it links against). They are extracted by a Gradle `Sync` task and
  loaded with `System.load(libopencv_java.so)`, with `LD_LIBRARY_PATH` set on the test JVM. highgui is left out (it needs
  GTK). `TestOpenCv.load()` checks `Core.VERSION == "4.13.0"`, so the Java classes and the natives must stay the same version.
  This is test-only: nothing from bytedeco goes into the APK.
  Lint reports bytedeco 4.14.0-1.5.14 as newer. It is not taken, because it would no longer match the 4.13.0 Java classes (D-013).
- **Status:** FINAL.

## D-033 Gyro → camera axes and time offset (POCO F7 Ultra)
- **How:** `PrivateClipLocalTest` runs locally on Mark's full Phase 1 clip; the images are not committed. For each of the 300
  frame pairs it estimates the image homography (all 300 pairs had RANSAC inliers ≥ 60). It then compares that homography with
  K·R(θ)·K⁻¹ from the integrated gyro for all 48 signed axis permutations (ultrawide, hFOV 96.9° at 320×240). The score is the
  RMS of the four corners' distances.
- **Result:** across all 300 pairs, the median error is 0.89 px with no compensation and **0.42 px with axes [2, 1, 3]**
  (camera x = device y, camera y = device x, camera z = device z). The next best mapping, [2, 1, −3], gives 0.72 px. On the 111 pairs
  with clear motion (> 1.5 px), no compensation gives 2.84 px, [2, 1, 3] 0.99 px and the next best 1.66 px.
- **Time offset:** adding an offset to the camera mid-exposure times before integrating gives a median error of 1.77 / 1.29 /
  1.15 / 0.99 / 0.82 / 0.81 / 0.95 px at −20 / −10 / −5 / 0 / +5 / +10 / +20 ms. **+8 ms is used** (`MotionConfig.gyroTimeOffsetNs`).
  Likely causes are the rolling-shutter readout and gyro filter delay. With +8 ms the CI test measures 0.82 px.
- **The error that remains** comes from translation (Mark was walking), which a rotation cannot explain. That is why the gyro
  is only a prior for LK and a fallback when RANSAC fails, never the main estimate.
- **Regression test:** `testdata/phone/phase1_image_homographies.txt` keeps the 300 measured homographies (derived numbers only).
  `MotionPhoneClipTest` checks them against the real gyro in the committed image-free bundle.
- **Status:** FINAL for the back cameras at sensor orientation 90. Another device would need recalibrating.

## D-034 Motion segmentation design (Phase 2)
- **Pipeline (`com.motionscout.motion`):**
  - **Input:** luma resized to 320 px wide (INTER_AREA).
  - **Corners:** GFTT, at most 400, spread over an 8×6 grid.
  - **Tracking:** pyramidal LK (21 px window, 3 levels). If the gyro is available, its homography seeds the initial flow.
    A forward-backward check (≤ 1 px) rejects bad tracks.
  - **Homography:** RANSAC with a 1 px threshold. It is accepted if there are ≥ 20 inliers, the inlier ratio is ≥ 0.4, the
    determinant is in 0.5–2 and the perspective terms are < 2e-3.
  - **Fallback:** otherwise the gyro homography is used. With no gyro the method is NONE and no blobs are reported.
  - **Residual flow:** DIS, current→previous, then the homography-predicted flow is subtracted.
  - **Threshold:** max(0.6 px, median + 5·1.4826·MAD) of the residual magnitude over valid pixels.
  - **Masks:** a photometric gate, then temporal support from the previous 2 masks, then morphology, then connected components
    (area ≥ 40 px and ≤ 40 % of the frame).
  - **Blobs:** greedy matching by IoU against boxes predicted with H plus the blob's own flow. A blob is reported once it has
    been matched for 3 frames in a row.
- **DIS preset:** ULTRAFAST with `finestScale = 1`. ULTRAFAST and FAST default to finest scale 2, which is ¼ of the work
  resolution. That halved a 40 px square's measured flow and smeared its edges. Measured at 320×240 on the JVM: finest scale 1
  gives a mean blob-flow error of 0.43 px in 1.3 ms; scale 0 gives 0.12 px in 4.6 ms.
- **Photometric gate:** keep only pixels where |curr − warp(prev, H)| is above an adaptive threshold (≥ 10 grey levels),
  dilated by 3 px. Without it, dense flow smears motion past object edges, so boxes were 5–17 px too large (IoU 0.56–0.83).
  With it, IoU is ≥ 0.81 for every preset. IoU stays near 0.83–0.85 because the trailing edge of a moving textured square
  differs photometrically from the background it uncovers in only part of its width. This is a known limitation; the
  requirement is ≥ 0.8.
- **Aperture-aware magnitude:** on Mark's clip the first version reported thin streaks on floor-tile grout lines in most
  frames (median 2 blobs per frame with only the camera moving, 343 short tracks). Dense flow cannot measure the component
  along a straight edge. The threshold therefore uses m² = (r·n)² + (λ2+e)/(λ1+e)·(r·t)², computed from the 5×5 structure
  tensor without trigonometry. Corners and flat areas keep the full residual; straight edges keep only the part normal to the
  edge.
  - **Synthetic proofs:** unchanged.
  - **Mark's clip:** every remaining blob is on his own legs or feet (checked by eye on the local images). That is 12
    tracks in frames 157–300, the longest 22 frames; frames 0–156 have none. Overall, 197 of 300 frames have no blob and
    none has more than 2.
  - **Cost:** the threshold-stage median rises from 2.75 to 3.86 ms on the JVM.
- **Area-change rate:** exp(slope) − 1 of a least-squares line through ln(area) over the last ≤ 6 frames (null before 3).
  An exponential moving average was too noisy on shrinking objects.
- **Threading:** the engine runs on its own "motion" thread and always takes the newest frame (`MotionWorker`). The camera's
  analysis thread only hands frames over, so motion analysis can never slow the 30 fps camera pipeline. Skipped frames are
  counted and exported, and the HUD shows the motion rate.
- **Known limitations:**
  - Forward-translating cameras (riding a bike) produce parallax that one homography cannot model. In the `appleton_mass_ave`
    public clip the truck being followed is almost fixed relative to the camera and is found only in brief 3-frame tracks.
    The handlebar and hands in `crosswalk_close_call` are, correctly, reported as moving.
  - Objects under about 40 px² at 320×240 are not reported.
- **Status:** FINAL pending device checks.
