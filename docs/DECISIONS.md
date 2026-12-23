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
- **Blocker (resolved 2026-12-21):** the licence was not stated on the official page. The model file's own metadata
  and its Hugging Face copy both say Apache-2.0 (RESEARCH.md, Phase 7). Shipped in Phase 7: D-050.
- **Alternative:** OSNet (MIT, persons only) or features from the YOLO26n-cls backbone (AGPL like the detector).
- **Status:** FINAL (D-050).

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

## D-035 Small moving objects, stable boxes, faster threshold (Phase 2, after Mark's first device check)
- **Mark's results (2026-12-18, build `3cec075`, reports `docs/proof/phase2_report_run1.json` and `run2.json`):**
  - Red boxes showed "where the objects were big, but not where they were small".
  - Walker check M2: "No, and yes, flicker" (not one stable box; flicker).
  - Motion analysis ran at 30 fps (`fpsNow` 29.7, 15 of 9,666 frames skipped). But the threshold stage took a median of
    19.4 ms of the 28.7 ms total.
  - Mark asked for small changing objects to be found "1000 % better", or for a proof that it cannot be done.
- **Why small objects were missed (measured):**
  - The flow path works at 320×240.
  - DIS at finest scale 1 measures flow on a 160×120 grid with 8 px patches, which blurs anything under about 8 px.
  - A component also needs ≥ 40 px plus 3×3 opening, and matching was by IoU only. A small object that moves more than its
    own size per frame never overlaps itself, so it never got confirmed.
  - Result in the benchmark below: objects ≤ 8 px were found on **4.3 %** of frames.
- **Change:**
  1. **Small-object path (`ChangeDetector`):** camera-compensated change detection at the frame's own resolution (live 640×480,
     4× the flow path's pixels).
     - Frames t−1, t−2, t−4 and t−8 are warped into frame t with the chained homographies.
     - A pixel changed if |I_t − W_k| > 4·s_k + ε·G.
       - s_k is the robust noise of that difference.
       - G is the local gradient.
       - ε is the registration error measured on this frame pair: 2 × RMS of D/G over edge pixels, per tile of an 8×6 grid,
         bounded to 0.25–3 px. This is what makes parallax and misregistration on edges not count.
     - Three-frame rule: a pixel must have changed against both frames of a pair, (1, 2) or (4, 8), so an object's ghost
       does not count.
     - The long pair accumulates slow motion: a walker 50 m away moves 0.26 px per frame, but 2.1 px over 8 frames.
     - Then connected components ≥ 3 px. 1-px-thin lines are rejected (edges sliding along themselves), and pieces within
       2 px are merged.
     - Change blobs are dropped where a flow blob, or the path it took over the last 8 frames, already is.
  2. **Associator:**
     - A match is now by IoU > 0.1, or containment > 0.5, or else by centre distance within max(4 px, 0.75·size) + speed.
     - Small blobs get their own motion from the tracked centroid.
     - A confirmed object that drops out of the mask is kept at its predicted position for up to 3 frames (thin box in the
       overlay), unless something seen now already covers that place.
     - Flow blobs that overlap, or are within 3 px with similar motion, are merged into one (pieces of one person).
     - Tried and reverted: a smoothed box size, and matching against the last unpredicted box. Both made the walker test
       switch ids.
  3. **Threshold stage vectorised:** the aperture-aware magnitude now runs in OpenCV ops, and the median/MAD come from
     histograms instead of sorting. The blobs are the same as before; the JVM median fell from 3.9 to 2.3 ms. The phone's
     19 ms came from per-pixel Kotlin loops on ART.
- **Benchmark (`SmallObjectBenchmarkTest`, in CI):**
  - Setup: 640×480, Mark's 300 real hand-held homographies, a textured scene, sensor noise σ 3. Dark squares of 2–24 px move
    0.5–4 px/frame at sub-pixel positions.
  - Objects ≤ 8 px: found on **4.3 % → 100 %** of frames (23×).
  - Smallest side found on ≥ 80 % of frames at every speed: **none up to 24 px → 2 px**.
  - Slow movers (0.5–1 px/frame) of 12–24 px: **0 % → 88–97 %**.
  - False blobs with camera motion only: 0 → 0.
  - Cost: total 9.7 → 19.7 ms per frame on the JVM at 640×480 (change stage 9.8 ms).
  - One cell is slightly worse: 24 px at 4 px/frame, 0.91 → 0.87.
- **Mark's question, "use the optical flow?" (`flowVariants`, run locally):** flow was already the main detector (red boxes).
  Giving it the full resolution helps, but it is the wrong tool for the smallest and slowest objects:

  | Variant | Found, objects ≤ 8 px | Found, 12–24 px | False blobs/frame with object | ms/frame |
  |---|---|---|---|---|
  | Flow at 320 (old) | 4.3 % | 27.9 % | 0.000 | 10.9 |
  | Flow at 640, finest DIS level, small-blob settings | 69.5 % | 73.3 % | 0.000 | 48.7 |
  | Change detection only | 100 % | 95.5 % | 0.030 | 18.7 |
  | Flow 320 + change (shipped) | 100 % | 94.2 % | 0.001 | 19.2 |

  - Full-resolution flow finds nothing at 0.5 px/frame: it only sees one frame step, below its noise.
  - Full-resolution flow costs 2.5× the shipped version.
  - Keeping flow alongside change detection cuts false blobs 30× and gives each big object its own-motion vector.
- **Mark's clips** (local; images not committed):
  - **Corridor** (far figure about 13×43 px at 320×240): a box on the figure on 0 → 53 of 300 frames, and boxes elsewhere on
    13 frames (mostly the ceiling lamp flickering).
  - **Arm waving:** box shown 204 → 212 of 240 frames; drop-outs 8 → 6; ids 66 → 40.
  - **Walking:**
    - Box on the legs while they are in view shown 106 → 142 of 143 frames; drop-outs 9 → 1.
    - The shoes are now also found earlier in the clip.
    - Some short false boxes appear on near furniture (parallax).
- **Limits (why it cannot get arbitrarily better):**
  - **Pixels:** at 640 px across 96.9°, one pixel is 3.5 mrad. That is 3.5 cm at 10 m, 18 cm at 50 m and 35 cm at 100 m.
    A person (0.5 × 1.7 m) is 2.8 × 9.6 px at 50 m and 1.4 × 4.8 px at 100 m.
    - Below about 2 px, and contrast under about 4× the noise, the object is simply not in the image data. No algorithm
      can recover it.
    - The analysis stream used 3.8 % of the ultrawide's pixels (640×480 of 3280×2464). That is the real lever: 1280×960
      (15 %) halves every size limit at about 3× the cost of the change stage. Done in D-036.
  - **Motion must exceed registration error:** an object is only separable if it moves relative to its background by more
    than the background's own registration error. That error is measured each frame: 0.25–0.7 px in Mark's corridor and up
    to the 3 px cap with walking parallax.
    - The corridor figure moved 0.2–0.4 px per second relative to its doorframe. The doorframe itself drifted 0.5–2 px
      against the camera model (depth parallax).
    - A practically still person can only be found by appearance, which is the object detector of a later phase, not by
      motion.
  - **Parallax:** one homography models a rotating camera or a flat scene. Near objects seen while the camera translates
    (walking, riding) move like independent objects: the pole beside the bike in `appleton_mass_ave`, the furniture in
    Mark's walking clip. Separating them needs 3D (epipolar) reasoning. Not done here.
  - **Flicker of erratic objects:** a waving arm stops at every turn, so its residual motion is 0 for a few frames and its
    mask collapses. Coasting bridges up to 3 frames; longer gaps start a new id.
- **Status:** FINAL pending device re-check (round 2).

## D-036 More pixels: 1280×960 analysis for small objects; GPU route (Phase 2, Mark's requests)
- **Mark asked:** "use more pixels to detect smaller objects, trying to lose as little time response as possible", then
  "would it help running it on the GPU", then "search a way to make it work on the GPU".
- **Change (v0.2.2, versionCode 4):**
  - The analysis stream is 1280×960 (offered by every camera of this phone, Phase 0 probe). It was 640×480.
  - Frames are packed as luma only (GRAY8). I420 is packed only while a FULL clip records (`ClipRecorder.wantsChroma`),
    which keeps the copy cost of the 4× larger frame down. COMPACT clips are 640×480 gray, downscaled from 1280×960.
  - Ego-motion and dense flow stay at 320×240. The change detector (D-035) runs at the frame's resolution, capped by
    `changeMaxWidth` = 1280.
  - The change stage now runs concurrently with the flow stage (2-thread daemon pool), joined before association.
  - The threshold is computed in 8 bit (ε in 1/16 px steps): 11.5 → 4.9 ms at 1280 on the JVM.
- **Benchmark (`SmallObjectBenchmarkTest.higherResolutionFindsSmallerObjects`, 1280×960 frames, Mark's camera motion,
  noise σ 3; recall = fraction of frames with a confirmed box on the object):**
  - Change detection at 640 → at 1280: 1 px objects 0.00 → 0.50–0.87 (at ≥ 1 px/frame); 2 px 0.00–0.88 → 0.93–1.00;
    3 px 0.60–1.00 → 0.99–1.00. Mean over 1–4 px: 0.610 → 0.873.
  - Camera-only false blobs: 0.000 at both.
  - Time (JVM, x86-64, median per frame): 17.8 ms → 35.3 ms (39.8 ms on one thread). The phone may be slower or faster;
    the HUD and the Diagnostics JSON will tell.
- **Ways tried to cut the time, measured (`splitVariants`, env-gated):**

  | Variant | ms | 1 px @ 1.0 | 2 px @ 0.5 | 3 px @ 0.5 |
  |---|---|---|---|---|
  | All four baselines at 1280, one detector (**shipped**) | 39.6 | 0.50 | 0.93 | 0.99 |
  | Long baselines (4, 8 frames) at 640 | 31.2 | 0.00 | 0.00 | 0.79 |
  | Long baselines at 1280 on their own thread | 41.9 | 0.49 | 0.93 | 0.99 |
  | Long baselines at 1280, every 2nd frame | 31.0 | 0.01 | 0.00 | 0.68 |

  Every shortcut saves about 9 ms but loses exactly the slow tiny objects Mark asked for, so none is the default
  (`splitLongPairs` = false; the options stay for the device test). Running baselines on separate threads does not help
  because OpenCV already spreads each operation over all cores (TBB), so the threads contend.
- **Latency:** the worker drops frames while busy, so the delay to a box is one processing time plus the 3-frame
  confirmation, not a growing queue. At 40 ms that is about 15–25 fps analysis; the Phase 2 target is ≥ 20 fps.
  Fallback if the phone is too slow: `changeMaxWidth` 960, or the GPU route below.
- **GPU, researched (2026-12-19):**
  - The OpenCV 4.13.0 Android AAR is built without OpenCL: its native library contains "OpenCV build without OpenCL
    support", and its Java API has no `UMat` class (checked in `classes.jar`). OpenCV's GPU path (T-API) would need a
    custom OpenCV build with `WITH_OPENCL` plus C++ (JNI) code. OpenCV's own tutorial says the Android packages ship with
    OpenCL off: https://docs.opencv.org/4.13.0/d7/dbd/tutorial_android_ocl_intro.html
  - The phone's GPU (Adreno 830) already runs compute for this app: LiteRT's GPU accelerator ran YOLO26n in 19.6 ms in
    Phase 0 (D-006). The manifest already declares `libOpenCL.so` as an optional native library, which Android 12+
    requires for vendor libraries: https://developer.android.com/guide/topics/manifest/uses-native-library-element
  - **Recommended route: OpenGL ES 3.1 compute shaders**, called from Kotlin through `android.opengl.GLES31` (no NDK,
    no custom OpenCV). The change detector is per-pixel work (4 warps with bilinear sampling, which the texture unit
    does in hardware; differences; gradient; threshold), which suits the GPU. Upload: one 1.2 MB R8 texture per frame.
    Read back: the 1.2 MB mask. Components and tracking stay on the CPU.
    https://developer.android.com/reference/android/opengl/GLES31
  - Alternatives: Vulkan compute (NDK, much more code); OpenCL through a custom OpenCV build (most work); Qualcomm's
    `VK_QCOM_image_processing` block-matching extensions (Adreno-only, driver-dependent; not needed for this).
    https://www.qualcomm.com/developer/blog/2024/02/high-order-filtering-and-block-matching-new-image-processing-extension-vulkan-optimizes
  - Not measured yet: the speed-up, and the cost of sharing the GPU with YOLO in Phase 3 (the GPU is busy ~20 ms per
    detector frame). Gate before building it: the phone's CPU timing at 1280 (round 3). The CPU path stays as the
    reference and the fallback; a GPU version must match its mask on synthetic frames in an on-device self-test.

## D-037 Change stage on the GPU (OpenGL ES 3.1 compute) (Phase 2, Mark: "First build the GPU")
- **What:** `GpuChangeDetector` runs the D-035/D-036 change detector as six compute shaders (`motion/gpu/Shaders.kt`):
  blur → gradient → dilate → per-tile statistics → noise and tolerance → per-pixel threshold and pairs → mask.
  The CPU uploads the 1280×960 luma (1.2 MB), reads back the mask (1.2 MB) and finds connected regions; ego-motion,
  flow and tracking stay on the CPU and run while the GPU works.
- **Same result as the CPU, by construction:**
  - Bit-exact 3×3 Gaussian; Sobel and |·|/8 with round-half-even; dilation; the warp with OpenCV's fixed-point bilinear
    weights (coordinates rounded to 1/32 px, which makes the weights exact integers); the 8-bit threshold with
    OpenCV's rounding (checked: the fractional K·s − 0.5 is rounded half-to-even first, then added with saturation).
  - The per-tile tolerance needs ΣD²/G² over edge pixels with G > 8s, and s is known only after the whole histogram.
    Each tile therefore keeps a count and ΣD² per G level (integers), and the next shader evaluates ΣD²/G² for the
    measured s exactly. No CPU round trip in the middle of a frame.
- **API:** `android.opengl.GLES31` + `EGL14` (pbuffer 1×1), no NDK, no custom OpenCV. A small `Gl` interface has two
  implementations: `AndroidGl` on the phone, `LwjglGl` (LWJGL 3.4.3 on Mesa llvmpipe, surfaceless EGL) in the JVM
  tests, so CI runs the exact shader text against the CPU reference.
- **Fallback:** if the GPU stage can't start (no ES 3.1, shader error) or throws on a frame, the engine switches to the
  CPU `ChangeDetector` and records why (`changeBackend`, `changeError` in the motion summary JSON and on the HUD).
  `MotionConfig.gpuChange = false` forces the CPU.
- **CPU bug found by the comparison:** the "too few edges in this tile" test compared a float mean × area with 30;
  30 edges came out as 29.999998, so such tiles got the maximum tolerance. Now the count is rounded. Effect: a few
  tiles per frame with exactly 30 edges get their measured tolerance instead of 3 px.
- **Proof (JVM, Mesa):** `GpuChangeTest`. Results in proof/PHASE_2.md, round 4.
- **Not known yet:** the time on the Adreno 830 (the Mesa numbers are a software rasteriser on the CI CPU and mean
  nothing for the phone), and how much it slows LiteRT detection in Phase 3 when both share the GPU. The probe screen's
  new `GPU_CHANGE` section runs the same CPU-vs-GPU self-test on the phone and times both.
- **Also verified:** LWJGL `eglGetPlatformDisplay` rejects native display 0, which Mesa's surfaceless platform needs; the
  test calls the function pointer directly.

## D-038 GPU change stage: review, spec limits, faster passes (Phase 2, Mark: "Can it be made even faster on the GPU? Search for bugs")
- **Bugs found and fixed:**
  1. *Outside what ES 3.1 guarantees.* The spec (tables 20.45–20.47) guarantees only 128 invocations per workgroup,
     4 storage blocks per compute shader, 4 storage-buffer bindings and 32 KB of shared memory. The shaders used
     256-invocation workgroups and bindings 0–6, so a driver at the minimum would have refused them (the app would then
     have fallen back to the CPU). Now: ≤ 128 invocations, ≤ 4 blocks, bindings 0–3 (each pass binds its own buffers).
     The limits are queried and reported (`limits` in the probe JSON).
  2. *GPU setup on the UI thread.* The engine made the GPU stage in its constructor, which runs in the survey screen's
     `remember` (main thread): EGL setup and 6 shader compiles while the screen opens. Now made on first use, on the
     motion thread.
  3. *The reason for a CPU fallback was lost.* `changeError` was assigned inside the initializer of a property declared
     before it, so its own `= null` initializer then cleared it: a GPU that failed to start showed "cpu" with no reason.
  4. *Shutdown counted as a GPU failure.* An interrupt or a closed GL thread at shutdown switched the stage to the CPU and
     reported "GPU failed". Now rethrown.
  5. A garbled doc comment in `GpuChangeDetector`.
  6. *CPU and GPU could hand the tracker blobs in different orders* (OpenCV labels regions in its own scan order). Both
     paths now sort regions by (top, left, area, cy, cx). This is the only change to the CPU path's behaviour.
- **Wasted work removed:**
  1. *Read-back.* The full 1.2 MB mask came back every frame and was copied 3 times, then the CPU scanned all
     1.2 M pixels for regions and resized the mask for the overlay. Now the final pass also appends each changed pixel
     to a list (usually a few hundred entries); the CPU reads only that and finds the 8-connected regions in time
     proportional to their number (`ChangeDetector.sparseRegions`, exactly the same regions and statistics as
     `connectedComponentsWithStats`: `SparseRegionsTest`, 9,171 regions). Above 76,800 changed pixels (1/16 of the
     frame) it reads the full mask instead (`gpuFullMaskFallbackMatchesCpu`).
  2. *Final pass:* a pair's second baseline is tested only if the first said "changed", and the noise-only bound
     D ≤ round(K·s − ½) is tested before interpolating ε (ε·G ≥ 0 can only raise the threshold); the parameters are read
     once per workgroup into shared memory. Same result, about half the per-pixel work.
  3. *Prep:* blur, gradient and dilation as one pass through shared memory (no intermediate 1.2 MB buffer, 2 fewer
     dispatches), or as three plain passes. Which is faster depends on the GPU: on Mesa's software renderer the fused one
     is 3× slower (its barriers are done in software). So both are kept, timed on the device at the first frame
     (median of 5 after 2 warm-ups) and the faster one is used. The HUD and the probe JSON say which.
  4. *Statistics pass:* each thread counts small differences (D < 8, most of them) in its own shared-memory slots instead
     of all threads hitting the same few histogram bins atomically.
  5. *Barriers:* `GL_SHADER_STORAGE_BARRIER_BIT` between passes and `GL_BUFFER_UPDATE_BARRIER_BIT` before mapping (ES 3.1
     §7.11.2), instead of `GL_ALL_BARRIER_BITS`, which flushes every cache.
  6. *Histograms* are cleared by the parameter pass after use, instead of 4 uploads from the CPU per frame.
  7. *Upload:* one native copy into a direct buffer (`Mat` wrapping it), instead of two copies through a Java array.
  8. *Engine:* the motion-arrow arrays (2 × 300 KB) are reused instead of allocated every frame (GC pressure).
- **Measured on Mesa llvmpipe (software GPU on the build machine; NOT the phone):** GPU change step per frame
  44 ms → 25 ms median (self-test). Per pass now: prep 7.9 (3-pass chosen; fused 23), sample 4.9, params 0.3, final
  11.3, read-back 0.07, upload 0.2; CPU-side regions 0.18 ms. Masks unchanged: 0 of 5,150 pixels differ from the CPU
  with either prep variant, identical blob lists in 38 of 38 frames.
- **Not done, and why:**
  - *Ring as textures with `textureGather`* (one instruction for the 4 bilinear taps, 2-D cache layout): likely faster on
    Adreno, but it can't be measured here (Mesa is no guide), and it is a larger change. Decide from the phone's
    per-pass profile: worth it if `gpu.final` dominates.
  - *Starting the prep pass before ego-motion is known* (it only needs the frame): saves at most the prep time, and only
    if the change stage is the slower branch; the phone's `change.wait` will tell.
  - *Profile on the phone:* the probe section `gpu change` now reports the time of each pass (`gpuPassesMs`), the CPU-side
    parts (`gpuStagesMs`), the prep choice and the device limits.

## D-039 Old frames as a texture array, read with `textureGather` (Phase 2, Mark: "do the textures with textureGather too")
- **What:** a second way for the statistics and final passes to read the old frames. Each warped pixel needs the 2×2
  neighbours of a sub-pixel position in an old frame. The buffer variant (D-037) loads them as 4 separate reads from
  the ring storage buffer (each read unpacks 1 byte from a 4-byte word). The texture variant keeps the 9 ring frames
  also as an R8UI 2-D texture array (1280×960 × 9 layers, NEAREST, clamped) and gets all 4 with one `textureGather`,
  through the GPU's texture cache, which is laid out in 2-D. After the prep pass the new blurred frame is copied
  from the ring buffer into its layer on the GPU (`glTexSubImage3D` from a pixel-unpack buffer, after
  `PIXEL_BUFFER_BARRIER_BIT`; ES 3.1 §7.11.2). The current frame is read with `texelFetch`.
- **Same result, by construction and by test.**
  - Gather order: the spec returns the texels in the order (i0,j1), (i1,j1), (i1,j0), (i0,j0) (§8.13, figure 8.4).
  - Position: the gather is centred on the corner (sx+1, sy+1), half-way between texels, so it picks texels sx and
    sx+1 with a margin of half a texel against rounding.
  - Edges: taps outside the frame are set to 0 in the shader. ES 3.1 has no border colour, and OpenCV's
    BORDER_CONSTANT is 0.
  - Arithmetic: the same fixed-point weights as the buffer variant.
  - Tests: CPU = GPU for all 4 variant pairs (prep fused or three_pass × warp buffer or texture), and in the
    full-mask test with both warps.
- **Chosen per device, and checked on the device.** As with prep (D-038), the first frame times both variants:
  2 warm-up rounds, then 5 rounds, median. The texture variant's time includes its copy. The faster variant is kept.
  Before trusting the texture variant, the detector also runs both variants once on a synthetic scene and compares
  them bit for bit: noise and tolerance per tile, count and full mask. The scene is smooth with light noise; the newest
  frame has a +50 block, under a 3.37 / −2.61 px warp with a 0.002 rad roll. If they differ, the buffer variant is used
  and the HUD says `(texture check failed)`.
  - The check works: on Mesa, with two gather taps swapped on purpose (one run, not committed), it reported
    "texture differs from buffer: 227 px, statistics differ; using buffer". It then fell back, and the mask still
    matched the CPU.
- **Measured on Mesa llvmpipe (software GPU, NOT the phone): the texture variant is slower there**, as expected,
  because llvmpipe does texture sampling in software.
  - Warp passes with the copy, median: buffer 14.7 ms, texture 19.2 ms.
  - The GPU step, summed over 40 frames: buffer 892 ms, texture 1025 ms (three_pass prep).
  - So on Mesa the buffer variant is chosen. Whether the texture variant wins on the Adreno 830 can only be seen on
    the phone: the HUD line `change stage:` names the chosen warp. The probe's `gpu change` JSON gives both times
    (`warpTimesMs`) and the check (`warpCheck`).
- **Limits:** ES 3.1 guarantees MAX_TEXTURE_SIZE ≥ 2048, MAX_ARRAY_TEXTURE_LAYERS ≥ 256 and
  MAX_COMPUTE_TEXTURE_IMAGE_UNITS ≥ 16 (tables 20.40, 20.45). This uses 1280×960, 9 layers and 1 unit. The storage
  bindings stay at 0–3.
- **Cost**, only when the texture variant is chosen: 11 MB of GPU memory for the texture array, next to the ring buffer
  it mirrors, and one 1.2 MB copy on the GPU per frame. If the buffer variant wins, the texture is freed after the
  first frame.

## D-040 Parallax filter from the epipole ("vanishing point") while the phone travels (Phase 2, Mark: "too much noise now … maybe use the direction of everything to find a vanishing point")
- **Mark's report (`a7cf8c3`, v0.2.5):**
  - The GPU stage runs (`warp texture` chosen on the Adreno 830, change.gpu 9.4 ms median).
  - Boxes per frame: median 4, p95 20, max 46. The 640×480 engine without the small-object path had median 0, p95 2.
  - `change.cc` p95 12 ms: more than 1/16 of the frame was often marked as changed.
  - The report doesn't say whether he was walking. His clip from that session wasn't sent, so the cause on his
    phone is not confirmed.
- **One cause, reproduced:** I built a 3-D test scene (`WalkScene`): a far wall, a floor, posts at 6–19 m, a person, a
  small object and a car moving. The camera walks forward at 1.4 m/s with sway and bob, through the POCO's 96.9° lens.
  - One homography can only align one plane. Everything nearer or farther shows **parallax**.
  - The change stage compares frames up to 8 apart, where parallax adds up. So it reported **13.1 false blobs per frame**,
    mostly the near floor and the posts.
  - While standing (sway only) the same scene gives 0.06.
- **What parallax looks like** (plane + parallax: Irani & Anandan, IEEE TPAMI 20(6), 1998): after the plane is
  aligned, a static point's leftover motion always runs along the line through that point and the **epipole**. The
  epipole is where the camera is heading, the "vanishing point" of the walk. Something that really moves leaves that
  line. Steps:
  1. **Epipole over 8 frames (`EpipoleTracker`):** frame to frame, a walk's parallax is only 0.2–0.6 work px, too little
     to measure. The corners the ego-motion stage found 8 frames ago are tracked straight into the current frame,
     seeded by the chain of homographies, and a fresh homography is fitted. RANSAC over pairs of the leftover vectors
     then finds the common point: two lines meet at a candidate. It may be at infinity when the phone moves sideways.
  2. **Accepted only when the phone really travels.** All of these must hold:
     - ≥ 10 inliers, ≥ 50 % of the parallax features, spread over ≥ 6 of the 48 grid cells (one moving object is in
       one place);
     - median inlier parallax ≥ 3 work px over the 8 frames. The walk scene has median 5.3 (p10 3.4). Mark's three
       handheld clips have 1.7–2.0 (p90 2.2–4.0).
     - the background itself moved ≥ 6 work px over the 8 frames (largest corner displacement of the homography
       chain). Without this, a fixed camera watching traffic on a straight road takes the road's vanishing point for
       an epipole: the street clip `alewife` found one on 50–79 of 119 frames and lost a car track (longest
       35 → 18 frames). Measured background motion:

       | | median | spread |
       |---|---|---|
       | Fixed street camera (alewife) | 3.0 | p90 5.7 |
       | Synthetic walk | 10.4 | p10 5.4 |
       | Riding (crosswalk) | 78 | p10 50 |
     - Features on objects already reported as moving are left out. The last epipole is tried as a hypothesis and
       held for up to 5 frames.
  3. **Flow stage:** only the residual **across** the epipolar line counts as motion, m = min(m, |r × d̂|).
  4. **Change stage:** small blobs where the dense flow shows clear motion along the epipolar lines (the "parallax zone")
     are dropped, the same way they are already dropped inside flow blobs.
  5. **Tracks:** a confirmed blob is hidden if its motion across its epipolar line, summed with sign over its last
     8 frames, is ≤ 1 px + 20 % of the distance it moved. Static things and edge jitter don't get across; a mover keeps
     going one way. The epipole must also be supported by features outside the blob.
  - No epipole means none of this applies: a still or handheld phone is unchanged.
- **Results** (proof: PHASE_2 round 7):

  | | before | after |
  |---|---|---|
  | Walking scene: false blobs per frame | 13.1 | 0.08 |
  | Walking scene: epipole found | | 50 of 50 frames, median 5.4 work px from the true heading |
  | Walking scene: car crossing the path at 7 m, found | 0.96 | 0.84 |
  | Standing scene | | identical results |
  | Public riding clips: blobs per frame, median | crosswalk 6, appleton 6 | crosswalk 3, appleton 2 |
  | Public fixed-camera clips (alewife, red_light) | | identical, except alewife with 10 % dropped frames and jitter: epipole on 7 frames, 33 → 29 tracks, longest unchanged at 39 |
  | Mark's three earlier clips | | arm and corridor identical; walking at the floor 193 → 192 frames with a box |

  - Epipole unit tests on exact geometry: forward walk 0.05 px error; sideways motion gives an epipole at infinity;
    rotation only gives none; one moving object gives none; 2 cm of sway is not walking.
- **Limits (honest):**
  - Something that moves *along* its epipolar line can't be told from parallax: something coming straight at you or
    going straight away, or a person crossing near the horizontal line through the heading point. In the scene, the
    person crossing at 9 m near that line is found on 0.12 of frames instead of 0.26, and the small object at 15 m is
    not found with or without the filter.
  - Walking past only distant things (2–30 m) leaves a median parallax under 3 px, so the filter stays off. Their
    parallax noise is small too.
  - Objects that travel *with* the phone (handlebar, a followed truck) move like parallax and are hidden while
    riding. D-034 already listed them as missed.
  - **Cost:** 8-frame LK on ~300 corners, 4.4 ms median on this machine. It runs only when the background moved, and in
    parallel with the dense flow: median wait 0.0–0.3 ms, p95 5–7 ms. On a still phone it costs ~0.1 ms. The phone's
    time is not measured yet.
  - The HUD shows `parallax filter: ON, heading x,y, hidden n` (or `off (not travelling)`), and a ring at the heading
    point when it is in view.

## D-041 Boxes that stay: stricter confirmation, keep a box while its object is in view, steady box size (Phase 2, Mark: "too much noise (maybe from the tremors in the hand) … the boxes appear and disappear constantly in a bigger or smaller target … at least not in objects that don't get out of the picture and only move")
- **Correction (D-042):** Mark's compact clips are 320×240, so the 2× replay ran the change stage at 640, not at the phone's 1280. The 1280 replay (4×) is in D-042.
- **What was measured first** (Mark's three clips replayed with frames upscaled 2×, so the change stage runs at ~~1280~~ 640, not as on
  the phone; `MOTIONSCOUT_UPSCALE=2` in `PrivateClipLocalTest`): on the walking clip, 116 of 168 change tracks lived
  ≤ 6 frames: confirmed after 3 sightings, kept 3 frames, then gone. That is the "appear and disappear" Mark saw. About
  two thirds of them sat in the outer band of the picture. The ultrawide (96.9°) has strong lens distortion there, so
  one homography fits worst there, and the hand's tremor turns that misfit into change.
  - The overlay also drew every unconfirmed candidate as a yellow box: noise that blinks by design.
  - In the small-object benchmark the same object got a new id about 3 times on average (23 ids for 7 objects at 640).
- **Change** (`BlobAssociator`, `MotionConfig`):
  1. **Confirmation:** a change blob must be seen in 5 frames (`minChangeTrackAge`, flow blobs still 3) and in ≥ 70 % of
     the frames since its track started. In the outer 6 % of the picture (`changeEdgeMarginFraction`) a change blob needs
     10 frames, unless it moves out of that band first. Once shown, a track stays shown for the rest of its life: no
     blinking at the threshold.
  2. **Keeping:** a shown object that is not seen is kept at its predicted place for clamp(seen/2, 3, 15) frames instead
     of a fixed 3, and dropped as soon as that place leaves the picture. Its own motion fades by 0.85 per unseen frame,
     and the match gate grows by 1 px per unseen frame. A kept box is covered (and ended) only by a blob of its own kind.
  3. **Pieces:** several blobs of the same kind inside a shown track's predicted box (+25 % per side) are one
     measurement of it: one box, one id, when the mask breaks up. A blob that matches another track of about its own size
     is not a piece, so a small thing passing a big one keeps its box.
  4. **Size:** the box size is smoothed (0.6 old + 0.4 new) around the measured centre, so it no longer pumps.
  5. **Overlay:** candidates are no longer drawn. Kept boxes are drawn at the same width, slightly fainter.
  - Tried and changed: absorbing pieces of any kind let a flow box grow over the small object next to it (its
    shown share fell 0.50 → 0.04 in the walking scene). Pieces are now of the track's own kind.
  - Tried and dropped: confirming a change track after 3 frames when its own motion was steady. On Mark's clips it
    doubled the change tracks (walking 30 → 68, arm 1 → 15): tremor artefacts drift steadily too.
- **Results** (proof: PHASE_2 round 8):

  | | v0.2.6 | v0.2.7 |
  |---|---|---|
  | Benchmark, 7 objects of 2–24 px, 640 / 1280: ids | 23 / 27 | 12 / 8 |
  | Benchmark: drop-outs | 2 / 5 | 0 / 0 |
  | Benchmark: frames with a box on the object | 0.996 / 0.989 | 0.992 / 0.996 |
  | Benchmark: false boxes per frame | 0.011 / 0.027 | 0.000 / 0.000 |
  | Mark's walking clip (2×, change stage at 640): change tracks | 168 | 30 |
  | Mark's walking clip: boxes per frame, p95 / max | 12 / 18 | 4 / 8 |
  | Waving arm: tracks | 42 flow + 37 change | 13 flow + 1 change |
  | Waving arm: frames with the arm's box | 272 | 259 |
  | Corridor: change tracks | 58 | 16 |
  | Corridor: boxes per frame, p95 / max | 4 / 18 | 2 / 3 |

  Recall for objects ≤ 8 px is unchanged at 0.998.
- **Costs (honest):**
  - A small change object is shown after 5 frames (~170 ms at 30 fps) instead of 3 (~100 ms), and after 10 frames
    (~330 ms) in the outer band of the picture.
  - In the walking scene, the 2 px object at 15 m is shown on 0.28 of frames instead of 0.50 (standing). Its track is cut
    each time it passes the person and car, and each restart now costs 5 frames.
  - A kept box can stay up to 15 frames (0.5 s) after its object stopped moving or was hidden behind something.

## D-042 Review round: noise at the phone's 1280, tracks that live on noise, faster pixel grouping (Phase 2, Mark: "Search for bugs, for errors and for optimizations, also search for better methods to find the boxes and maintain them")
- **Error in D-041 (mine):** Mark's compact clips are 320×240, not 640×480. The "2×" replay ran the change stage at 640.
  The 4× replay, at the phone's 1280, is a far better stand-in. With v0.2.6 it gives 9–26 boxes per frame median (p95
  38–50), close to what Mark saw on the phone (median 4, p95 20, max 46).
- **Why boxes still lived on noise at 1280** (v0.2.7, 4× replay): change tracks lived 100–268 frames while seen in only
  ~30 % of them. A shown box is kept up to 15 frames (D-041), and in that time it catches a stray noise blob nearby, which
  renews it. Both baseline pairs together gave far more boxes than each alone (arm 3 + 3 → 15 median), which fits that.
- **Bugs fixed:**
  1. Tracks seen too seldom are now dropped: a shown track must be seen in ≥ 50 % of its last 20 frames (or of its life
     if shorter): the deletion half of M-of-N logic. An object seen all along can still vanish for 10 frames (0.33 s).
  2. A blob's own motion after a gap was measured from the guessed position and divided by the gap (too slow). It is now
     measured from where it was last seen, from the last measured speed (OC-SORT's observation-centric re-update).
  3. An unconfirmed track died at its first missed frame, so D-041's "seen in ≥ 70 % of frames" rule never acted. Gaps
     are now possible (`tentativeMaxMissed`) but off: see "Tried" below.
  4. A frame without camera motion (ego NONE: 4 of 4,557 frames on the phone) wiped every box and id. Boxes are now kept.
  5. A kept box could sit under another object's box (v0.2.7 at 1280: 23 frames of the arm clip had overlapping boxes, 19
     with a kept one). A kept box now ends when a box of its own kind, or one moving the same way (within 1 px/frame),
     covers it: 0 frames with overlapping boxes on all three clips.
  6. Small native leaks (an OpenCV matrix per frame in the epipole and residual stages) and about 1.5 MB of arrays
     allocated per frame in the segmenter, now reused; the arrow list no longer boxes floats.
- **Better method adopted:** the **ε cap scales with resolution**: misregistration is geometric. The 3 px cap at 640 is
  now 6 px at 1280 (CPU, and the GPU params shader rebuilt for its resolution). At 1280 the fixed cap was half as wide.
- **Optimization:** the GPU path's pixel grouping (phone: `change.cc` p95 11.9 ms) puts the pixels in raster order
  through a bitset instead of sorting, and walks the row above with a pointer instead of 4 binary searches per pixel. At
  the cap (76,800 changed pixels at 1280): 15.8 → 4.0 ms on this machine, same regions as OpenCV.
- **Results** (proof: PHASE_2 round 9). Mark's clips replayed at 1280 (4×), boxes per frame median / p95 / max:

  | clip | v0.2.6 | v0.2.7 | v0.2.8 |
  |---|---|---|---|
  | corridor (170307) | 9 / 40 / 65 | 3 / 10 / 15 | 2 / 8 / 13 |
  | waving arm (165951) | 14 / 38 / 42 | 11 / 18 / 24 | 2 / 10 / 14 |
  | walking, phone at the floor (150938) | 26.5 / 50 / 75 | 13 / 25 / 28 | 5 / 11 / 13 |

  The arm keeps its box (frames with a flow box: 226 → 238 → 238), now about one box per arm (1.79 → 1.12 flow boxes
  when there is one). Synthetic walk scene: identical to v0.2.7. Stability benchmark: ids 12 → 13 at 640, 8 → 8 at
  1280, drop-outs 0. Public clips: appleton (riding) longest track 33 → 17 frames (same 11 tracks), crosswalk 35 → 38
  tracks (same longest, 72), alewife and red_light unchanged.
- **Tried and not adopted** (measured on Mark's clips at 1280 and the synthetic scenes; all kept as options, off):
  - Weak blobs (ByteTrack's second pass, ECCV 2022): change blobs the engine drops beside a flow object continue a shown
    track moving unlike that object; never start one. On the arm clip they kept change boxes on the arm's pieces next to
    its flow box: 84 of 300 frames with overlapping boxes (none without), boxes per frame median 4 vs 2. Synthetic: mixed
    (person shown 0.44 → 0.32, small object 0.28 → 0.34). `weakBlobs`.
  - Hungarian (optimal) matching: correct (brute-force test), but greedy best-first did as well or better (standing
    scene: person shown 0.44 greedy vs 0.36). `hungarian`.
  - Gaps for unconfirmed tracks (M-of-N, 2 frames): no gain in the synthetic scenes (faint 2 px object shown 0.28 →
    0.26), and real noise gathers sightings too (with the 3 px cap, boxes per frame median arm 4 → 6, walking 7 → 9).
    `tentativeMaxMissed`.
  - Weak blobs from the parallax zone: walking scene false boxes 0.04 → 0.46 per frame. Not used.
  - Undistorting with the ultrawide's reported lens distortion: edge residual p90 0.95 → 0.90 px; smooth correction
    fields: mixed. Direct t−8 → t homography instead of the chain: better on one clip, worse on another. See RESEARCH.

## D-043 Steps from the accelerometer and rotation from the gyro while walking (Phase 2, Mark: "Maybe you can use the information of the phone to know whether the user is moving and the direction to account for that, and also the tremors")
- **Round 9 on the phone** (v0.2.8, build `b21e0a9`): B1 walking: **many** false boxes ❌; B2 a box stays on a mover ✅;
  B3 the box goes when the mover leaves ✅ ("it slowly becomes smaller, it looks right"). The 10 s clip at 640×480
  (52 MB) was too big to send.
- **What the phone's walk showed** (report `…144245`): the epipole was found in 149 of 317 frames (47 %), so the
  parallax filter (D-040) was off half the time. Total time per frame median 38 / p95 105 ms, 161 of 480 frames skipped;
  a clip was being recorded (and compressed) during most of that session.
- **Correction:** the clip called "walking" (150938) shows feet stepping beside a table: the table stays in place for
  all 10 s, so the phone hardly travels. There is no clip yet of Mark walking with the phone.
- **Mark's idea, as built:**
  1. **Steps from the accelerometer** (`WalkDetector`, `LiveAccel`; TYPE_ACCELEROMETER at 100 Hz, no permission). Over
     2 s, |a| smoothed over 0.1 s: walking when its spread is ≥ 0.6 m/s² (Brajdic & Harle, UbiComp 2013: spread
     thresholding detects walking best) and it repeats at a step's or a stride's period (autocorrelation ≥ 0.5).
     Stopping needs spread < 0.35 or rhythm < 0.2. Tests: brisk, slow and uneven walks are walks; standing with tremor,
     one bump, rough vibration (8 random draws) and a 30 Hz buzz are not; a stop ends the walk within the window.
  2. **The direction from the gyro and the camera:** while walking, the chain of the gyro's rotations over the 8-frame
     baseline replaces the homography fitted to the tracked features. With the rotation removed, every static feature's
     remaining motion points at the epipole, not just the features off the fitted plane. In the synthetic walks, 97 %
     of the moving features agree (about 185 of 190), against about 20 features with the fitted plane. The accelerometer
     can't give the direction itself: walking at a steady speed has no mean acceleration, and integrating it drifts.
  3. **Why only while walking:** the camera alone can't tell a slow walk from a phone swaying in a still hand (median
     parallax 1.2 vs 1.4 work px). Standing, the gyro's small errors look like travel: on the table clip the gyro gave a
     heading in 39 of 300 frames, the fitted plane in none. So without steps nothing changes. Clips without
     accelerometer data (all earlier ones) give exactly v0.2.8's boxes (0 of 900 frames differ).
  4. While walking, the epipole needs a median parallax of only 0.8 work px instead of 3: the steps already say the
     camera travels.
- **Results** (proof: PHASE_2 round 10, synthetic walk scene with an exact gyro and accelerometer, 50 frames):

  | walk | fitted plane (v0.2.8): false / epipole frames / error | steps + gyro: false / epipole frames / error |
  |---|---|---|
  | 0.6 m/s, steady hand | 2.68 / 22 / 34.4 px | **1.04** / 49 / 13.4 px |
  | 0.6 m/s, shaking ≈ 40°/s | 1.56 / 45 / 25.0 px | **1.16** / 50 / 14.2 px |
  | 1.4 m/s, shaking ≈ 40°/s | 0.10 / 50 / 7.3 px | 0.10 / 50 / **2.7** px |

  False boxes are per frame; with no filter the slow walks give 4.12 and 3.88. With the gyro 4 ms late and the focal
  length 2 % off, the 1.4 m/s walk's epipole is 31 px off but false boxes stay 0.10. **Cost:** on the slow walk with a
  steady hand, the car crossing the path near the horizon is found in 0.36 of frames instead of 0.70 (no filter:
  0.96). It moves almost along its epipolar line, which parallax can't be told from, and the epipole is now there
  almost every frame. Shaking, it is the same (0.38 → 0.40). Standing: no change.
- **Tremor:** the gyro already removes the hand's rotation (D-033: seeds the features' tracking). Measured whether
  motion blur from fast rotation drives the false boxes: on the table clip, change regions per frame were 66 in the
  slowest third (2.3°/s) and 162 in the fastest (20°/s), but shown boxes did not rise with the rotation (correlation
  −0.49). The tracker already drops that noise, so no blur gate was added. Rolling-shutter correction from the gyro
  (Karpenko et al. 2011) is not done: the synthetic scenes have no rolling shutter to test it on.
- **Faster:** change pieces are merged by a sweep with union-find instead of restarting a pairwise search after every
  merge. The result is the same (proved: bounding boxes only grow, so any order ends in the same groups; tested on 60
  random frames) and 2.4× faster. While walking, the epipole needs no homography fit (phone: `epipole.h` p95 18 ms).
  New in the stats: `other` (this thread's time outside the named stages), `walk`, change regions per frame, frames
  walking, epipoles from the gyro.
- **Clips:** new default preset "gray ¼" (320×240 from 1280×960, ≈ 13–15 MB for 10 s, the size that uploaded before).
  Bundles now carry `accel.bin` (from 2 s before the first frame, so a replay has the walk detector's full window);
  older bundles read as before.
- **Not done yet** (needs Mark's walking clip with the accelerometer): telling a mover from parallax by the direction
  along the epipolar line (static things always move away from the heading point when walking forward; that needs the
  gyro-derotated flow at every pixel), rolling-shutter correction, and tuning the walk thresholds on real steps.

## D-044 Phase 3: detection, classification and scene context (Mark: "Start PHASE 3 — Detection, classification & scene context … Don't stop until done; then give me the device checklist")
- **Started before Phase 2 is DONE**, at Mark's explicit request (as D-032 did for Phase 2). Phase 2 stays AWAITING DEVICE
  VERIFICATION (round 10, v0.2.9); its code is unchanged by Phase 3 (the motion engine only gains a listener).
- **Models.** COCO: `yolo26n.tflite` (the Phase 0 export) on the GPU, with LiteRT's own silent CPU fallback switched off so
  a "GPU" time really is one (D-006); if the GPU can't compile or run a model, the app moves that model to the CPU itself
  and the HUD says why. The CPU fallback runs the **same file**, not the int8-weight `yolo26n_w8a32.tflite` that D-006
  measured as twice as fast on the CPU: on the Phase 3 check the int8 weights lose the easy boat (score 0.64 → 0.13) and
  find fewer people, cars and dogs in coco128 (157 vs 161 of 254, 6 vs 7 of 46, 7 vs 8 of 9). The int8 file stays only as
  a probe comparison, reported in CI, not failed. Open vocabulary: `yoloe26n_seg_custom.tflite` (Phase 0), its words now
  in **one config file**, `models/vocabulary.json`, read by the export recipe and checked against the shipped model and
  `Taxonomy.kt` (a vocabulary change that is not mapped fails CI). Scene: new `scene_regions.tflite`, see below.
- **Output format, verified.** YOLO26 is NMS-free end-to-end: the export's detection output is (1, 1000, 6), rows x1, y1,
  x2, y2, score, class in model-input pixels, sorted by score; YOLOE adds 32 mask coefficients per row (1, 1000, 38) and a
  (1, 32, 160, 160) prototype output, which the app does not read (boxes only). Checked with golden tensors: the shipped
  models' raw outputs, decoded by the app, give the same labels, scores (±0.01) and boxes (±1.5 px, Ultralytics clips
  boxes to the image) as Ultralytics' own predictor on the same files (`models/make_golden.py`, `GoldenDecodeTest`).
- **Preprocessing.** The frame (I420 colour: the camera now delivers chroma while detection is on; grey frames are
  repeated in R, G, B) is cropped, turned upright by the frame's rotation (the models expect upright people), and
  letterboxed with cv2 INTER_LINEAR and grey 114, as Ultralytics' LetterBox does. The app's result equals the Python
  reference bit for bit on synthetic frames (all rotations, crops, I420 and grey; `DetectPreprocessTest`, max difference 0).
- **Scene context** (MASTER_PROMPT: sky / water / ground mask at 1–2 Hz). The Phase 0 candidate (D-008) is Ultralytics'
  `yolo26n-sem-ade20k.pt` (YOLO26n semantic segmentation, ADE20K, 150 classes). Its export path upsamples the logits ×8 to
  150 × H × W (61 MB of floats for one 320 px frame), so the shipped file is a wrapper converted with litert-torch: the
  network's own 1/8-resolution logits, softmax, and a fixed 1×1 sum into sky, water, ground, object and other
  (`models/vocabulary.json` lists the ADE20K ids per group; ids not listed are "other"). Input 320 × 320, output
  (1, 5, 40, 40), 6.4 MB, 20–26 ms on the desktop CPU. It runs every 15 frames (2 Hz at 30 fps), with a detection job.
- **Region of a blob** (`SceneMap.regionOf`): sky, water or ground must hold at least 40 % of the scene cells (the object's
  own cells don't vote; walls, trees and buildings are "other") in **two** windows: around the object (box grown by half
  its larger side) and under it (from its middle to one side length below). If the two disagree it is UNSURE, which
  changes nothing. The window around alone called some cars at the horizon "sky" (street replays: 5 of 2,007 car, truck,
  person, bus and bicycle detections, and 534 unsure); the window under alone called a helicopter over the sea "water" and
  an aeroplane above an airfield "ground". With both: 0 street detections in the sky, and 7 of 8 hand-picked COCO cases
  right (airliner and birds in the sky, boats on a lake, buses, a car and a bicycle on the ground); the 8th (airliner on
  the apron) is unsure.
- **Region → class.** `Taxonomy.kt` maps all 80 COCO classes and the 5 open-vocabulary words to the app classes (§0.5):
  person, car, bicycle, motorcycle, bus, truck, trailer, dog, cat, bird, animal (horse, sheep, cow, elephant, bear, zebra,
  giraffe), airplane, helicopter, drone, boat, fish, floating plant, other (train and 61 static or household things), and
  unknown (no detector's class). Per region: a class the region lists keeps its weight; an animal on water is "animal"
  (a duck); anything else is suspicious there and counts as other (or animal) at weight 0.3: a "car" in the sky, a "fish"
  on the road.
- **When the detectors run** (`DetectScheduler`; one job at a time on its own thread, never queued, so a slow detector
  only runs less often and the motion thread never waits): a full-frame COCO pass every 3 frames; at once when a new blob
  appears; a new blob smaller than 96 px (frame px) first gets a 320 × 320 crop around it, scaled up to 640 (a 20 px object
  becomes 40 px), with both detectors; an unlabelled or unknown small track gets another crop after 15 frames. The open
  vocabulary model runs on crops and on every second full pass, and only while some track has no COCO class or is in the
  sky or on water.
- **Fusion** (`ClassFusion`): a detection counts only where a motion blob overlaps it (IoU ≥ 0.3, or ≥ 60 % of the smaller
  box inside the larger, the smaller at least 2 % of the larger: a waving arm inside a person's box, not a speck on a
  parked car), so still things the detectors see (parked cars, traffic lights) are ignored. Per track, class evidence
  (score, ×0.5 for "other") adds up over passes and fades ×0.8 per pass; a class is shown at 0.3 and replaced only by one
  with 1.3× its evidence (no flicker between two classes). A blob no detection matched for **K = 12 frames** (and at least
  2 passes looked at it, so a slow detector can't make everything unknown) is **unknown**, still tracked and shown. A
  shown class is kept 30 frames (1 s) after its last matching detection (blur, a missed pass), then the mover is unknown.
- **Not done:** instance masks (YOLOE's prototypes are not read); the scene map is not moved with the camera between
  scene passes (≤ 0.5 s old: the windows are wide); still people are never labelled (they are not movers, by design).

## D-045 Device checks deferred; the next phases go on without them (Mark, 2026-12-20: "Let's stop doing the test for now and keep doing stages, so make sure you put everything where it needs to be in case it needs to be reviewed in the future")
- **Decision:** the device checks of Phase 2 (round 10, v0.2.9) and Phase 3 (D0–D4, v0.3.0) are deferred. The next
  phases Mark sends start without waiting for them. MASTER_PROMPT §1 rule 1 says not to start phase N+1 before phase N is
  DONE; Mark lifts that for now, as he did for single phases in D-032 and D-044. Nothing is called DONE without his
  results: Phases 2 and 3, and each new phase, stay **AWAITING DEVICE VERIFICATION**.
- **Where to look when the testing restarts:** `docs/DEVICE_CHECKS.md`, section "Deferred device checks (backlog)": one
  row per phase with its open checks and a pointer to the full steps; the latest build in `docs/STATUS.md` holds every
  phase, so one install covers all of them. Each phase's automated proof (CI run, test output, numbers) is in
  `docs/proof/PHASE_N.md`, its choices here, its versions and sources in `docs/RESEARCH.md`.
- **Phases come only from Mark.** MASTER_PROMPT §3 describes phases 0–2 and Phase 3 was Mark's own prompt. A plan for
  phases 4–7 that Claude wrote from §0 and §2 (commit `da1bfbf`) was withdrawn the same day at Mark's request ("Don't
  invent more phases"); no work was done under it. The next phase starts when Mark sends its prompt.
- **Rejected:** stopping until the checks are done (Mark asked to keep going); marking phases DONE on automated proof
  alone (rule 2 needs his results); folding the deferred checks into one new list and deleting the old rounds (the round
  history explains why the code is the way it is).
- **Status:** in force until Mark restarts the device tests.

## D-046 Phase 4 tracking: OC-SORT over the motion blobs, IMM for turns, 3D motion vector and predictor (Mark's Phase 4 prompt, 2026-12-20)
- **OC-SORT, not ByteTrack.** The things tracked are Phase 2's motion blobs (Phase 3 labels them but does not make
  them). A blob has no confidence score, so ByteTrack's two passes (high-score, then low-score detections) have nothing
  to split on; its motion analogue (weak blobs) was tried in D-042 and made duplicate boxes. OC-SORT's three parts aim at
  what this task asks for: ORU (re-update from the last real observation after a gap) for short occlusions, OCM (the
  direction of the last observations in the matching cost) for crossing objects, OCR (a second match against the last
  observation) for objects whose prediction drifted. Re-implemented in Kotlin from the paper (arXiv 2203.14360) and the
  reference code's defaults (MIT; RESEARCH.md): `min_hits` 3, `delta_t` 3, `inertia` 0.2, `iou_threshold` 0.3. No code
  copied. Each part can be switched off (`TrackerConfig.oru/ocm/ocr`) and `ObjectTrackerTest` shows what each does.
- **State.** OC-SORT's [cx, cy, s, r, vx, vy, vs] as two filters: the centre [x, y, vx, vy, ω] (px, px/s, rad/s) and the
  size [ls, vls, lr] with ls = ln √(w·h) (log linear size), vls its rate and lr = ln(w/h). In OC-SORT's own Kalman model
  the position, scale and aspect blocks never couple (block-diagonal F, H, Q and initial P), so two filters give the same
  estimate; the split lets the IMM act on the centre only. The log size makes vls the relative rate (ds/dt)/s that task 3
  needs, the same for a near and a far object. Joseph-form updates. Noise is relative to the object's size (image
  speed, acceleration and noise all grow as size grows), so one tuning holds for near and far.
- **Ego warp before association.** Each frame's Phase 2 homography H moves every track before matching: the centre by H,
  the velocity by H's Jacobian at the centre, the covariance as A·P·Aᵀ; the saved state (for ORU), the last observation
  and its history (for OCM and OCR) move too. A still object seen by a panning camera then has under 10⁻¹² px/s of own
  speed (45 px/s without the warp, `ObjectTrackerTest`).
- **Size in the track's birth view.** H also scales boxes: on a pan, and from the depth along the turned optical axis
  as an object crosses, a still object's size changes with no approach. So the size filter works in the view the
  track was born in: the camera rotation since then (the gyro's `rotationH` from D-043, else the full H) is undone
  before the size update. Without it the pan scenarios showed false approaching and receding flags; with it the pan
  rows score like the still rows.
- **Association.** (0) A blob that keeps its Phase 2 id goes back to its track without any gate (the motion stage
  already linked it). If it jumped (scale ratio > 2, or d² > 4 × gate and IoU < 0.1) the track keeps its id and restarts
  its filters there. Gated, this stage split Phase 2's own links: on Mark's first clip, 197 track ids against 104 Phase 2 ids.
  (1) Hungarian on 3 − IoU − max(0, 1 − d²/χ²) − OCM, allowed if IoU ≥ 0.3 or Mahalanobis d² ≤ 11.83 (χ², 2 dof,
  99.7 %; small boxes have little IoU) and the sizes differ ≤ 2×. (2) OCR: what is left against the tracks' last
  observations (IoU ≥ 0.3 or centres ≤ 0.5 sizes apart). A new track takes its velocity from Phase 2's flow.
- **Turns: IMM of constant velocity (CV) and coordinated turn (CT).** Task 2 says to add IMM if CV alone loses turning
  objects. It does. `TrackScenarioTest.constantVelocityAloneFails` (seeds 1–20) sweeps CV's noise from 0.5 to 4: the
  90°/s arc's 0.5 s error never goes under X (best median 0.266, at q 3), and at q ≥ 2 the wider gates swap the two
  crossing objects (6 to 28 id switches). The IMM (Blom & Bar-Shalom 1988) mixes CV and CT on [x, y, vx, vy, ω]. CV
  forces ω to 0; CT is the exact constant-turn step (Pulford 2015, eq. 11), checked against numerical integration.
  Model switching follows 1 − exp(−dt / 1 s) and the model probability floor is 10⁻⁴. On the arc at 90°/s the median
  error falls from 0.305 to 0.142 (still) and from 0.305 to 0.141 (pan), with 0 switches in every scenario. OC-SORT's
  velocity-direction term and its re-update stay in.
- **Lifecycle.** TENTATIVE → CONFIRMED after 3 hits (a track born from a Phase 2 blob brings its sightings, so live
  blobs, which Phase 2 confirmed after 3–10 frames, are confirmed at once) → LOST when unseen, drawn dashed at its
  predicted place, re-found by stage 0–2 → deleted after **60 frames (2 s; OC-SORT's `max_age` is 30)**: a person
  behind a parked car at walking pace is hidden for 1–2 s. `OCCLUSION_LONG` (a 2 s gap) passes with the same id. A lost
  track also goes once it has left the picture: its predicted centre is 0.5 sizes outside AND it was last seen within
  2 sizes of the edge (so a track lost in the middle is not dropped because its prediction drifted out). A TENTATIVE
  track goes after one miss.
- **3D motion vector (camera frame: x right, y down, z forward, sensor orientation).** Angular velocity is the
  compensated (own) pixel velocity over the focal length in px, from the frame's horizontal field of view; the off-axis
  bearing rate uses the exact ray, |ṗ − n(n·ṗ)| / |p|. Radial rate Ż/Z = −vls. τ = 1 / vls (> 0 approaching, < 0
  receding). Flag: APPROACHING or RECEDING when |vls| ≥ max(0.08/s, 2σ) of the filter, kept until it falls under half of
  that (hysteresis), else LATERAL. Per Z: v/Z = (x̂ + x·Ż/Z, ŷ + y·Ż/Z, Ż/Z) with x̂, ŷ the angular rates; `Motion3d.metric(Z)`
  gives (Vx, Vy, Vz) in m/s once Phase 5 gives Z.
- **Predictor API.** `TrackFrame.predict(trackId, dtMs)` returns the box (centre, w, h) and its 4×4 covariance over (cx,
  cy, w, h), in work pixels of the current frame, with the camera assumed still from now on. The overlay's path dots are
  `predict` at 0.2, 0.4 … 1.0 s.
- **X = 25 % of the box diagonal** (0.5 s ahead, median over the scored frames after a 1 s warm-up). Shifting a square box
  by 0.25 of its diagonal (0.35 of its side) along an axis still leaves IoU ≈ 0.48, above OC-SORT's 0.3, and a capture
  crop with half-box margins on each side keeps the whole object. Worst shipped median: 0.147 (stop-and-go). Its p90 is 0.43: the start
  and stop moments, which no motion model foresees.
- **Tuning.** Seeds 101–110 were used for tuning; seeds 1–20 are only scored. Size noise 0.12 (log units) is measured:
  the white noise of Phase 2 box sizes on Mark's clips is 0.10–0.16, about 3× the synthetic scenarios'. Raising the
  centre noise to the measured level hurt the 90°/s arc, so it stays at 0.04 of the size + 0.3 px.
- **Replays (informational).** No ground truth, so "id changes" are counted the same way for the tracks and for Phase 2's
  own blob ids. An id change is a new id that appears within 1.5 sizes of an id last seen at most 15 frames ago and gone
  in this frame. On Mark's three clips the counts per minute go from 72.3 → 54.2, 108.4 → 84.3 and 54.2 → 30.1. On the
  four public clips the tracks have the same count or fewer, and also with noise or dropped frames. Tracker time per
  frame (median, desktop JVM): 0.07–0.15 ms on Mark's clips, up to 0.38 ms on the busiest public clip. The CSVs of tracks per frame are in `docs/proof/phase4_tracks/` and in
  the CI artifact `track-csv`.
- **Wiring.** The motion thread runs `TrackingStage` after each motion result; detection gets the blobs relabelled with
  track ids, so Phase 3 labels follow the track. The overlay draws the tracks: `#id class ▲ τ / ▼ (lost)`, a 0.5 s
  velocity arrow and white dots for the next second. The HUD shows the track counts and the approaching track with the
  shortest τ. Export stats has a `tracking` block. Probe → `tracker` runs the same scenarios on the phone (seeds 1–5).
- **Limitations.**
  - Real-world flag accuracy is unverified: 20–31 % of track-frames on Mark's clips are flagged approaching or receding, with no ground truth. This is device check T1.
  - The τ error is about 20–25 % (median, synthetic).
  - Stop-and-go p90 is 0.43.
  - The prediction assumes the camera is still from now on.
  - The scale rate comes from motion boxes (trailing edges, D-035), not from detector boxes.
  - m/s needs Phase 5's distance.
  - The flag is not scored for 1 s after two objects merge into one blob.
- **Review pass (D-047):**
  - ORU's virtual path is spaced by time, not by frame. A dropped frame skewed the re-found speed: 55.7 vs 45 px/s.
  - A reset also clears the recently-deleted list.
  - The field of view ignored the zoom ratio and the calibration; this goes to Phase 5 (D-048).
  - Details in PHASE_4.md.
- **Rejected:**
  - ByteTrack (above).
  - CV alone (above).
  - Per-frame size compensation by H's local scale: exact for a still object but not for one crossing a turned view, so replaced by the birth view.
  - A gated stage 0 (above).
  - OC-SORT's `max_age` 30, which lost the id in a 2 s occlusion.

## D-047 Full master prompt from Mark; phases go on one after another, each ending with a review pass (Mark, 2026-12-20)
- **What changed:** Mark uploaded the full build prompt (phases 0–9). It is now `docs/MASTER_PROMPT.md`, as the file itself
  asks. The shorter setup message he sent at the start (phases 0–2 in full, later phases from his own prompts) is kept as
  `docs/MASTER_PROMPT_SETUP.md` for history. Its rules and its Phases 0–4 match what was built. His Phase 5 prompt is the
  same text as the full file's Phase 5.
- **Mark's words:** "As you finish one stage start with the next and so on, make sure you get it right, and then when you
  finish a stage run a search for bugs and optimizations, as well as errors and misconceptions".
- **So:** phases 5–9 are built in order from the full file, without waiting for device results (D-045 still holds: each
  phase stays AWAITING DEVICE VERIFICATION and its checks go to the backlog). At the end of each phase, before the next
  starts, a review pass looks for bugs, optimizations, errors and misconceptions. Its findings and fixes are recorded in
  that phase's proof file ("Review pass"). The review of Phase 4 is the first.
- **Unchanged:** one branch (D-001), not one per phase: this session can push only `claude/laughing-dirac-w066ex`.

## D-048 Phase 5 distance: camera model from the profile, size priors, focus after AF, fusion in ln Z, a 2-state track filter (MASTER_PROMPT Phase 5, Mark's prompt of 2026-12-20)
- **Camera model (`distance/CameraModel`).** Every number comes from `DeviceCameraProfile` (Mark's probe); nothing is
  hardcoded.
  - A lens's focal length as a share of its active array: `LENS_INTRINSIC_CALIBRATION` f_x / active width when the lens
    publishes it (main and ultrawide), else f_mm / sensor width × pixel-array width / active width (the tele, whose
    calibration is all zeros: 9.0 / 5.24288 × 4096 = 7031.25 px).
  - Zoom: `CONTROL_ZOOM_RATIO` is relative to the 1.0× view, the main lens's. At zoom z the frame's focal length is
    z × the main lens's, but never less than the active lens's own: a lens can't show more than its full view. So the
    ultrawide at the 0.6× minimum shows its full 0.612× view, and the tele at 2.4× its full 2.418× view. The lens is the
    frame's `physicalCameraId`, else the one the probe's sweep saw at that zoom.
  - Stream: a stream of another aspect ratio is a centred crop of the array, so the side that fits whole sets the scale.
    The principal point's offset scales with the crop; Android's (c_x, c_y) count pixel centres at +0.5, so −0.5 for
    pixel-index coordinates.
  - Focal-length σ: 1 % calibrated (the zoom model's own error near 0.6×, up to 2 %), 3 % nominal (the ultrawide's
    nominal value is 2.0 % off its calibration).
  - At 1280 × 960: main 908.78 px, ultrawide 556.12, tele 2197.27; 320 × 240 work frame: 227.20, 139.03, 549.32.
  - Phase 4's field of view now comes from this model (calibration, lens and zoom), not the lens's nominal full view:
    the Phase 4 review finding.
- **Size priors (`assets/config/distance_priors.json`, one source each).** Height only: it changes least with the angle
  of view (a car's length in the picture depends on how it is turned; a person's width on their pose).
  - Person 1.683 ± 0.100 m: CDC/NCHS Series 3 No. 46 (adult men 175.3 cm, Table 11; women 161.3 cm, Table 9), equal mix,
    SD from the 5th–95th percentile spans. Mark's prompt said "~1.7 m ± 0.15" as an example; the cited numbers give 0.10.
  - Car 1.53 ± 0.10 m: T&E / Clean Cities, June 2026 (new cars in Europe: 1.44 m in 2000, 1.53 m in 2020, 1.57 m in
    2025); the SD is assumed.
  - Bus 3.12 ± 0.30 m: Mercedes-Benz Citaro (a standard 12 m city bus); the SD is assumed.
  - Truck 2.80 ± 0.69 m: uniform from about a car (1.6 m) to the EU legal maximum 4.00 m (Directive 96/53/EC).
  - Other classes have no prior: no size estimate (focus only).
- **Size estimate (`SizeDistance`).** Z = f·H/h along the object's height: the sensor's x axis in portrait (rotation
  90° or 270°), else y. No estimate when the box touches the frame's edge along that axis (it may be cut off).
  - σ_rel² = prior² + (box + 0.5 px / h)² + focal².
  - Box: 5 % for a detector box (the whole object), 15 % for a motion box (trailing edges, a still part, D-035). Both are
    assumed.
  - Detector boxes are used once per detection, while at most 6 frames old, their height carried to now by the track's
    scale rate. Otherwise the motion box is used, at most every 10 frames (its errors are correlated from frame to
    frame).
- **Focus estimate (`FocusDistance`).** `LENS_FOCUS_DISTANCE` in diopters → Z = 1/D.
  - Used only when all of these hold:
    - the lens can focus (the ultrawide is fixed-focus: min focus 0);
    - its calibration is APPROXIMATE or CALIBRATED (all three back lenses are APPROXIMATE);
    - AF has locked (`CONTROL_AF_STATE` FOCUSED_LOCKED) after a focus action on the object's box;
    - D is above the hyperfocal distance (beyond it everything far is sharp).
  - Each other case gives its reason, shown in the HUD and counted in the export ("say so").
  - σ_D² = D_h²/3 (AF settles anywhere inside the depth of field) + (0.5 D_h)² for APPROXIMATE (assumed). Then
    σ_ln Z = σ_D / D, plus |Ż/Z| × 0.3 s for the AF latency (assumed).
  - Tele: ±12 % at 5 m, ±24 % at 10 m, ±48 % at 20 m, nothing beyond 31.6 m. Main: ±36 % at 5 m. So focus mostly helps
    close up on the tele; whether the readings are usable at all is a device check.
- **Fusion (`DistanceFusion`).** Inverse-variance weights in ln Z: the errors are relative (a share of the distance), so
  the log keeps the weighting fair and the result unbiased in ratio.
- **Track filter (`DistanceFilter`).** A Kalman filter on [u = ln Z, v = Ż/Z, b = ln(H_true / H_prior)].
  - A size measurement sees u − b with its box and focal-length noise. b starts at 0 ± the prior's spread and never
    drifts, so repeated size measurements average their noise but not the prior's error: one person is 1.90 m tall on
    every frame.
  - A one-state filter would treat that error as noise. For 300 frames of a 1.90 m man at 10 m (each ±9.2 %) it would
    claim ±0.5 % (0.092 / √300, computed, not run) around 9.0 m, a false certainty. This filter (test) says
    8.93 m ± 6.8 %, and the truth is 1.7 σ away.
  - A focus measurement sees u alone: with both, the filter learns the object's own size (test: size factor 1.136,
    truth 1.129).
  - v is learned from the measurements (review pass: the first version followed Phase 4's motion-box scale rate, which
    drove distances far off on the public clips). u follows v between measurements; v may change by 0.1/s per √s, and
    u has a 0.05/√s random walk on top.
  - Outlier gate: a measurement more than 3 σ from the filter's expectation is left out. Exceptions:
    - a detector box starts again a track built from motion boxes alone;
    - three refused measurements in a row that are as trusted as the track's own also start it again (no lock-out);
    - a motion box never overrides detector boxes.
  - Shown when σ/Z ≤ 0.6.
  - A change of class (another prior) restarts the track's filter.
  - The overlay and the export give the range R = Z √(1 + x² + y²) (what a tape measure gives), and the metric
    velocity Z·(ẋ + x·v, ẏ + y·v, v), with Phase 4's angular velocity and this filter's v.
- **"Use the zoom to approximate distance" (task 4).** After zooming in, the object has more pixels and the next
  measurements weigh more.
  - Synthetic: one detector measurement at 10 m is ±9.3 % at 24 px on the ultrawide, ±8.7 % at 93 px on the tele (the
    prior's 5.9 % dominates both).
  - Only the zoomed lens can focus.
  - A lens switch restarts the motion engine, so the track and its distance start again on the new lens. Carrying
    tracks across a zoom or lens change is Phase 6 task 3.
  - A zoom step on the same lens is now part of the gyro homography given to the tracker (H = S·H_R, `MotionEngine.withZoom`).
    Otherwise a zoom-in would read as every object approaching, and the distance would follow it.
- **Zoom test (Phase 5 debug, until Phase 6's auto-zoom).** HUD button "Zoom 2.4×" (the probe's optical maximum) / "Back
  to survey".
  - While zoomed, every 2 s an AF action (CameraX `FocusMeteringAction`, FLAG_AF, auto-cancel 3 s) on the seen track
    nearest the centre.
  - The stage reads the focus distance once per action, on the first frame after CameraX reports focus success, and
    only if the AF point is still inside that track's box.
- **Capture metadata (task 5).** The Diagnostics export has `distanceTracks` (every confirmed track's distance with this
  frame's measurements and fusion), `distance` (counts, focus outcomes, shown ranges and σ) and `distanceFocal` (focal
  length per lens and zoom). Phase 6's photo sidecar takes the same `TrackDistance` record; there are no photos before
  Phase 6.
- **Target.** ±25 % for 5–20 m (MASTER_PROMPT), unchanged.
  - Synthetic walk (people 1.55, 1.683 and 1.90 m, 40 → 10 m, then the tele): every estimate within ±15 % and within
    2.2 σ.
  - Real accuracy is the device check (tape measure).
- **Limitations.**
  - Children, seated people and riders read as farther away (the prior is a standing adult).
  - Double-deckers read about 20 % nearer.
  - Trucks have a weak prior (±25 % alone).
  - Detector boxes are from an older frame (detection latency); they are carried forward by frames since the match, not
    since the image.
  - The AF point uses `SurfaceOrientedMeteringPointFactory` with the analysis use case: whether it lands on the object is
    a device check.
  - Focus σ values are assumptions.
  - The public-clip replay has no truth (unknown cameras): it checks the path, not the accuracy.
- **Review pass (D-047)** (details in PHASE_5.md):
  - The object's height axis and the phone's tilt now come from gravity (accelerometer, device → camera by the D-033
    gyro mapping), not from the display rotation. The app is locked to portrait, so the rotation always said 90°:
    sideways, a person at 10 m read 33 m; tilted 30°, up to +39 %. The foreshortening k = |d_a − d_z·p_a| at the box
    centre is exact for a vertical segment. No estimate when the vertical is between the image axes (30°–60° roll) or
    the camera points more than 60° up or down.
  - Frames without camera metadata keep the last focal length.
  - One detector box serves one track per frame.
  - Outlier gate: a measurement more than 3 σ from the track's filter is left out (a motion box over part of the object,
    AF on something nearer). A detector box restarts a track built from motion boxes alone; three trusted refusals in a
    row restart it too.
  - Misconception: the Phase 4 scale rate (from motion boxes, sizes compensated by the frame's homography when there
    is no gyro) as the distance's rate. On the public clips it drove a car the detector saw at 3–4 m down to 0.5 m,
    and the gate then refused every right box (up to 52 of 120). The filter now learns Ż/Z from its own measurements:
    refusals fell to 4–9 per clip (5–8 % of detector boxes), and frame-to-frame changes fell, e.g. a median 0.0171 →
    0.0043 of ln R (red light, clean, against the Phase 5 commit). Still more refusals than a 5 % box noise would give (0.3 %): real detector boxes on these clips
    are noisier. The phone's own noise is a device check.
  - `focusOn` always calls back.
  - The reported class is the one whose prior the distance uses; a class change restarts the filter.
- **Rejected.**
  - Car length or width (they change with the view).
  - Fusing in metres: with σ = r·Z the nearer estimate gets the smaller σ and more weight, so the result leans near.
  - Reading the focus distance in PASSIVE_FOCUSED: continuous AF may be on the background, not the object.
  - A one-state filter (above).

## D-049 Phase 6 auto-zoom and capture: state machine, zoom solver, still mapping, virtual zoom, files, tracks through a lens switch (MASTER_PROMPT Phase 6)
- **Layout.** The logic is pure Kotlin in `capture/`, tested on the JVM:
  - `AutoCapture` (state machine);
  - `ZoomSolver`;
  - `StillMapping` and `CropPlanner`;
  - `ExifWriter`;
  - `CaptureNames` / `CaptureSidecar`;
  - `CaptureOutputs` (everything one capture writes).

  The Android side:
  - `SurveyCamera` (ImageCapture);
  - `camera/CaptureSaver` (decode, crop, MediaStore);
  - `camera/CaptureSelfTest` (Probe → `capture`);
  - `SurveySession` (wiring).
- **Switch.** The `Auto` button turns auto-capture on (default off). It excludes the Phase 5 `Zoom 2.4×` test: only
  one of the two drives the zoom. ImageCapture is bound only while auto-capture is on, so turning it on or off rebinds
  the camera (a short restart).
- **Task 1: state machine.** SURVEY → CANDIDATE → ZOOMING → CAPTURING → COOLDOWN → SURVEY. It is driven by the
  analysed frames, on their sensor clock. Every state has a timeout. Camera callbacks carry a token, so one that
  arrives after its attempt ended (a timeout) is counted as late and ignored.
  - **SURVEY.** The next new object is a track that is all of these:
    - confirmed, seen in this frame, with ≥ 5 hits;
    - labelled by the detector (class ≠ UNKNOWN: motion alone also moves leaves and shadows). **Corrected by D-053:**
      this contradicted MASTER_PROMPT §0.5 and Phase 3 (unknown movers "still tracked & capturable") and was never
      put to Mark. UNKNOWN movers are now captured, after the labelled candidates; only a track with no verdict yet
      waits;
    - not captured yet;
    - under 2 attempts.

    **Priority (chosen; replaced by D-056: farthest from the centre first, Mark's rule):** the one that leaves the frame first. Its exit time is the time for the box centre to reach an
    edge at its own velocity. Objects not leaving within 3 s go after it, closest to the centre first. Reason: a
    leaving object has one chance, a staying one can wait.
  - **CANDIDATE.** Solves the zoom on the predicted boxes. While the plan is below the optical maximum and the object
    stays more than 2 s, it waits up to 600 ms for the prediction to settle: a young track's velocity σ shrinks over
    its first frames. Without the wait, the synthetic happy path zoomed to 1.9× instead of 2.4×.
  - **ZOOMING.** Done when all of these hold:
    - the zoom shows in the frames' metadata (3 % tolerance);
    - the frames are on the lens the probe's zoom sweep saw at that ratio. After 1 s, any lens is accepted and counted
      as a "lens fallback" (the HAL may crop the ultrawide digitally first);
    - the track is seen again.

    Timeouts: 2 s for the zoom, 1 s to be seen again.
  - **CAPTURING.**
    - AF on the object first, when the lens can focus, for at most 800 ms; a lock also feeds the Phase 5 focus
      distance.
    - Then the still: it must arrive within 3 s.
    - The object's box at the still's timestamp is the Phase 4 prediction from the last analysed frame before the
      still, mapped into the still (task 4).
    - Nothing is saved if the track was unseen for more than 3 frames, or if less than 60 % of the predicted box falls
      inside the still.
    - A still whose timestamp is more than 2 s from the frames' is taken as being on another clock: the newest frame
      is used, and the sidecar says so.
  - **COOLDOWN.** Asks for the survey zoom. It lasts until that zoom shows, at least 300 ms, at most 2 s. Then the track
    is marked captured (the in-memory gallery, until Phase 7).
- **Task 2: zoom solver.** At zoom z the frame shows the centred 1/(z/z₀) of the current one (CONTROL_ZOOM_RATIO,
  D-048).
  - Boxes: the track's boxes predicted at two times, both with their covariance:
    - zoom latency: the probe's maximum lens-switch latency, 379 ms (D-005), else 400 ms;
    - zoom latency + 150 ms capture latency (assumed until device check C2 measures it).
  - Each box grows by its margin and its uncertainty:
    e = half-size·(1 + 2·0.2) + 2·√(σ_centre² + σ_size²/4).
  - z ≤ z₀·min(W/2 / (|dx| + ex), H/2 / (|dy| + ey)); the smaller of the two boxes wins.
  - Rounded down to 0.05, clamped to [survey zoom, optical maximum].
  - A gain under 1.15× is not worth a lens switch: the capture is at the current zoom. When the position alone holds
    the zoom back (centred, it would zoom), the overlay shows an aim arrow towards the object.
  - The plan records what limited it: "optical max", "position" or "size".
- **Task 3: tracks through a zoom.**
  - **Same lens.** A zoom scales the image about its centre. The gyro's homography gets the scale (D-048 `withZoom`).
    It seeds the flow, and when the flow's estimate fails (a large zoom step can cause that), the engine uses it
    instead (EgoMethod.GYRO). TrackingStage takes it too if a result ever has no ego estimate. Without a gyro, a large
    same-lens step can lose the tracks.
  - **Lens switch.** The motion engine restarts (the two lenses' frames don't chain), but hands the tracker a bridge:
    - S = tan(hFOV₀/2) / tan(hFOV₁/2) about the centre, times the gyro's rotation over the gap;
    - only when the gap is ≤ 450 ms (the tracker's own 0.5 s limit);
    - two switches before a result are chained.

    TrackingStage moves its tracks by ego·bridge and keeps their ids.
  - Flow velocities use the pair's own time step.
  - DistanceStage ignores detector boxes measured at another focal length: the detector's latency, about 3 frames.
  - DetectionPipeline drops its scene map on a zoom or lens change.
- **Task 4: still.**
  - ImageCapture settings:
    - CAPTURE_MODE_MINIMIZE_LATENCY (JPEG quality 95 by default for that mode);
    - flash off, 4:3;
    - the profile's largest JPEG size (4096 × 3072), else 4096 × 3072;
    - added to the same SessionConfig as Preview and ImageAnalysis.
  - Mapping: both streams show the request's crop region, each cut to its own aspect about the centre and stored with
    its own rotation (`ImageInfo.getRotationDegrees`: "a clockwise rotation in degrees that needs to be applied to the
    image buffer"). So: analysis buffer → upright → shared normalised units (crop-region width 1, the aspect cut undone)
    → the still's zoom (× z_still / z_frame) → the still's upright → its buffer.
  - Analysis 1280 × 960 (work 320 × 240) to a 4096 × 3072 still, both at rotation 90: ×12.8.
  - The still's timestamp is assumed to be the sensor timestamp on the frames' clock; a 2 s guard catches a mismatch.
    The docs do not say ("Details on the timestamp depend on the source providing the image").
- **Task 5: virtual zoom.**
  - The crop is the box plus 20 % of its size on every side, moved inside the still when it fits, else cut to it
    (`clipped` in the sidecar).
  - Only that region is decoded (`BitmapRegionDecoder`), then turned upright.
  - It is upscaled only when its long side is under 640 px, by at most ×4: upscaling adds no detail, it only makes small
    crops easy to view.
  - Saved as JPEG 95 with EXIF orientation 1.
  - The full still (setting, default on) keeps the camera's JPEG bytes: no re-encoding. Only its EXIF is replaced by the
    app's, with the orientation tag.
- **Task 6: files.**
  - Name: `YYYYMMDD_HHmmss_SSS_<class>_<trackId>`, local time of the still. The still's boot-time timestamp is turned
    into wall time.
  - Photos: crop `<base>.jpg` and full `<base>_full.jpg` in `Pictures/MotionScout/`, through MediaStore with IS_PENDING
    and DATE_TAKEN. The app needs no storage permission for its own files.
  - EXIF is written by the app's own minimal writer (little-endian TIFF in an APP1 segment, read back in the tests by
    metadata-extractor 2.22.0 and on the phone by `android.media.ExifInterface`). Fields:
    - IFD0: Make, Model, Software, DateTime, ImageDescription (class, id, distance, zoom, lens), Orientation;
    - Exif IFD: ExifVersion 0232, DateTimeOriginal, OffsetTimeOriginal, SubSecTimeOriginal, ColorSpace sRGB,
      PixelX/YDimension, FocalLength (mm), FocalLengthIn35mmFilm, DigitalZoomRatio, ImageUniqueID.
  - The 35 mm equivalent is from the still's focal length in pixels over its diagonal (43.27 mm full-frame diagonal).
  - DigitalZoomRatio = zoom / the lens's own zoom (1 when the lens is used whole), × the crop's own zoom for the crop.
  - The HAL's EXIF (exposure, ISO, its GPS if any) is not kept.
  - **GPS is not written:** the app has no location permission, and the setting is Phase 9's (MASTER_PROMPT: "GPS only
    if enabled").
  - Sidecar JSON (schema `motionscout.capture/1`), `Download/MotionScout/captures/<base>.json`. Fields:
    - app version and git sha;
    - files;
    - class, its evidence and the detector's label;
    - region (GROUND/SKY/WATER/UNSURE);
    - distance ± σ, depth, 3D velocity, approaching / receding / crossing, radial rate, τ;
    - zoom planned and used, what limited it;
    - physical camera id, focal length;
    - full-image size, the box and the crop in the full image (upright px), upscale, clipped;
    - prediction time and σ, clock mismatch;
    - time per state, aimed.
  - **Not next to the photo, against the prompt:** MediaStore keeps each collection under its own top-level folders.
    Its docs: "content must be placed under a top-level directory that is relevant to the media type"; images in
    `DCIM/` and `Pictures/`, downloads in `Download/`. Whether `application/json` may go under `Pictures/` is not
    stated, so the app does not rely on it. The sidecar is found by the same base name.
- **Task 7:** COOLDOWN zooms back. The captured track's id gets a ✓ on the overlay, and the HUD shows the last save.
- **Diagnostics:** the export's `capture` block holds:
  - attempts, captures, aborts by reason, aims, lens fallbacks, late callbacks, AF outcomes and timeouts;
  - the last plans, median time per state, the median still delay;
  - `captures` (each saved file with its time to save);
  - `stillSize` and `tracksBridged`.
- **Tests.**
  - JVM: `ZoomSolverTest`, `StillMappingTest`, `CaptureFilesTest` (EXIF read back by an independent reader),
    `AutoCaptureTest` (a fake camera with the real Phase 4 tracker), `TrackThroughZoomTest`, `DistanceStageTest`.
  - Replay: `CaptureReplayTest`, the public clips with a simulated zoom.
  - Phone: Probe → `capture` self-test, EXIF and region decode on the phone's own Android.
- **Known limits.**
  - The lenses' offset from each other (parallax) is ignored in the bridge.
  - Track boxes count pixel centres (centroids) and StillMapping pixel edges: at most 0.5 work px (6.4 still px), well
    inside the margin.
  - The capture latency of 150 ms is assumed (C2).
  - Binding ImageCapture may change the streams the HAL gives (C3, C5).
  - The gallery is in memory and per session (Phase 7).
- **Review pass (2026-12-20, v0.6.1).** The public-clip replay (`CaptureReplayTest`) showed that the zoomed path did not
  work: 7 zooms reached the frames, 5 lost the object and 2 saved the wrong place. A per-frame trace
  (`MOTIONSCOUT_CAPTURE_TRACE=clip/variant`) showed why, and these changes followed:
  - **Zoom step = restart + bridge.** A same-lens zoom step was not a restart. The flow failed on the first zoomed
    pair (method GYRO, 0 inliers), Phase 2 went on comparing history taken in the old view, and the track took a
    stale blob through its Phase 2 id hint, which restarted its filter at a wrong box. Now a zoom step is handled like
    a lens switch: the engine restarts and hands the tracker the bridge, S = z₁/z₀ about the centre (or the
    tan(hFOV/2) ratio when both fields of view are known) × the gyro rotation. `MotionConfig.restartOnZoomStep`
    (default on), with a tolerance of 0.1 %.
    - On the replay it scores the same as no restart (14 vs 15 of 16 captures on the right object; one run decides
      the difference). It is kept because comparing frames across a scale step compares two levels of detail (the
      upscaled old frame against the sharper new one), which is not motion.
    - The cost is about 8–13 frames without Phase 2 blobs after each step. If C1/C4 show tracks lost after every zoom,
      `restartOnZoomStep = false` is the fallback (the zoom scale is already in the gyro prior, D-048).
  - **Re-acquisition from candidates.** After a bridge, Phase 2 confirms nothing for 4–13 frames (its change pairs
    need 8 frames of history). For 30 frames after a bridge the tracker also takes Phase 2's unconfirmed candidates,
    only to re-find tracks it carried:
    - a candidate must overlap the track's predicted box with IoU ≥ 0.3, which also keeps the two sizes within 1.83×
      of each other;
    - candidates never start tracks.

    New fields: `TrackerConfig.reacquireMinIou` and `TrackSummary.reacquired`.
  - **Re-plan while zooming.** A plan made on a young box went stale: the box grew after planning, and 2.4× put the
    object outside the view. Until the zoom shows in the frames, the plan is solved again on every frame. A fresh plan
    at least 10 % lower replaces it, at most twice. A fresh plan without zoom cancels the zoom and aims instead.
    Counted in `CaptureSummary.replans`.
  - **Size guard.** A track re-found after the zoom shrank onto fragments of the object, then moved to another
    object (red light noise8: 14×30 → 3×5 px, saved with 22 % of the object in the crop). The target's √(w·h) must
    stay within 2.5× of its size when planned, scaled by the zoom since. It is checked on entering CAPTURING and at
    the still; otherwise the attempt aborts with "size changed after zooming".
  - **Class at the still:** the job keeps the last label and distance seen during the attempt. The zoomed track could
    lose its label by the still's frame (the "?" captures).
  - **Result:** the replay saves one wrong photo fewer, and nothing reaches a good capture after a zoom yet:
    - before the changes: 18 captures, 17 on the right object; 2 captures after a zoom, both wrong;
    - after: 16 captures, 14 on the right object; 1 capture after a zoom, wrong (alewife clean, 1.95×, IoU 0.11).

    The replay's zoom upscales a 320×240 frame, which is harsher than the phone's tele lens with its real detail.
    The unzoomed reference is itself an estimate, and on alewife its velocity reverses. So the zoomed path is open
    until C1, C3 and C4 run on the phone. The next idea, not built: detector boxes as tracker observations after a
    zoom.
  - **Other fixes:**
    - `takePicture` is posted to the main thread, like zoom and AF;
    - a capture result without the zoom or lens key no longer counts as a camera change;
    - a scene pass on a frame from before a camera change no longer installs its old-view map (`staleScenes`);
    - a still timestamp off the boot clock (in the future, or older than 60 s) falls back to the save time;
    - the sidecar is written with IS_PENDING and deleted on failure, like the photos;
    - comments and KDoc corrected;
    - Kotlin warnings and lint fixed; see PHASE_6.md, "Review pass".

## D-050 Phase 7 "never check the same object twice": appearance embedder, seen gallery in Room, dedup in auto-capture (MASTER_PROMPT Phase 7)
- **Embedder.** The D-009 candidate, MediaPipe Image Embedder MobileNet-V3 small, shipped as
  `assets/models/mobilenet_v3_small_embedder.tflite`. Licence Apache-2.0, verified in the file's metadata and its
  Hugging Face copy (RESEARCH.md, Phase 7). It is the Phase 0 choice; Phase 0 had only its licence open.
  - LiteRT CompiledModel on the CPU (`gallery/LiteRtEmbedder`), on its own thread. The GPU is busy with the change
    stage and the detector, and one crop costs ~4 ms (MediaPipe's Pixel 6 CPU figure; the phone's time is device
    check G3).
  - Crop: the track's box plus 10 % per side, clamped to the frame, turned upright, stretched to 224×224 (bilinear),
    RGB in 0…1. `EmbedPreprocess.cropRect` does the same arithmetic as `models/embed_study.py`; a unit test pins them
    together.
  - The on-phone self-test (Probe → `gallery`) embeds the bundled sample and compares it with Python's embedding of the
    same crop (`assets/samples/embed_expected.json`); it passes at cosine ≥ 0.99. It also round-trips a Room row.
- **Threshold from a study, not a guess** (`models/embed_study.py`, run in CI's Python job on the 4 public clips).
  Recorded COCO detections are linked into tracks, and each track is split into two halves.
  - Vehicles: 33 tracks. Persons: 1 track only, so there is no person-specific number.
  - Averaged halves: same object median cosine 0.877. At 0.75: 78.8 % of same-object pairs pass, 1.8 % of
    different-object pairs (5.6 % within one clip).
  - The way the app checks (the mean of the first 3 crops of a new track, every 2nd detection, against the stored
    mean of the best 5): same object median 0.909. At 0.75: 93.9 % pass, 1.6 % false (5.3 % within a clip). At 0.8:
    84.8 % and 0.57 %.
  - Single crops 0.5 s apart: median 0.642, so one crop is not enough. Comparing against each stored crop (max) is no
    better than against their mean. A 5-crop query is worse at 0.75 (87.9 %) than the 3-crop one.
  - **Chosen: cosine ≥ 0.75** on a 3-crop query, checked again at 5 crops.
- **Gallery** (`gallery/SeenGallery`): one entry per captured track, saved in Room (`seen` table). An entry holds the
  session, track id, class family, class, L2-normalised mean embedding of its best 5 crops (largest boxes), last
  box, velocity and time, captured file and wall time. Writes go through one background thread
  (`AsyncGalleryStore`); the database file is `seen_gallery.db`. The session survives an app restart until
  **New session** is tapped.
- **Match** = same class family + cosine ≥ 0.75 + spatio-temporal plausibility. All three are needed.
  - **Families:** person; vehicle (car, bicycle, motorcycle, bus, truck, trailer); animal; bird; aircraft; watercraft;
    other. Unknown class: no match.
  - **Plausible:** the new track lies within 0.1 + max(0.5, 2·|v|)·Δt frame widths of where the entry was last seen.
    The position is predicted on along its velocity for at most 1 s. While out of view, entries are moved by each
    frame's camera homography (ego-motion and the lens-switch bridge), so a pan does not make a re-entry
    "impossible". After a tracking restart or an app restart the position is unknown, and only family and appearance
    decide.
  - **In view:** an entry whose own track is seen in the same frame is a different object (two lookalikes side by
    side).
  - **Links:** an entry follows its track until the track is lost for > 5 frames; the same track id seen again links
    back (ids are never reused).
- **In auto-capture** (`AutoCapture.dedup`):
  - SURVEY does not pick a track the gallery marks CAPTURED_BEFORE.
  - CANDIDATE aborts with "captured before".
  - On PENDING (an out-of-view entry of the same family could be this object, and too few crops yet), it waits up to
    1 s, then goes on unchecked (`dedupUnchecked`). An object leaving quickly is not lost to the check.
  - Budget: crops every 2nd frame, at most 2 tracks per frame, one embedding job at a time, crops ≥ 6 px a side and
    1 px from the edge.
- **Settings:** the survey screen gets **New session** (MASTER_PROMPT: session reset) and **Re-capture off / 1 / 5 /
  15 / 60 min** (MASTER_PROMPT: "allow re-capture after N minutes", default off). Both are saved in preferences. The
  full settings screen is Phase 9.
- **Proof.**
  - `SeenGalleryTest`, 14 tests, synthetic embeddings: re-entry matched; a different object of the same class not
    matched; an impossible jump not matched while the same jump later is; families; lookalikes in view; the
    re-capture timer; camera warp; a restart; Room-like store round trip; bank throttling; crop arithmetic.
  - `AutoCaptureTest`, 3 new tests: captured before → not attempted; PENDING waits, then captures unchecked; an
    answer in time is used.
  - Replay `DedupReplayTest`: the public clips played forward then backward, so objects leave and come back.
- **Replay result, and the one miss.** Object identity comes from the recorded detections linked frame to frame,
  independent of the motion tracker. The first version used the motion tracker itself as the reference: it merged two
  cars, and counted a right capture as a duplicate. A repeat counts as a **re-entry** when the object was out of view
  between the two captures, otherwise as a **split track** (the motion tracker gave a car in view a second id).
  - Without the gallery: 19 captures, 2 re-entry duplicates, 2 split-track repeats.
  - With it: 10 captures, **1 re-entry duplicate**, 0 split-track repeats. 3 captures went on unchecked after the
    1 s wait.
  - The miss: on alewife a car was first captured far away, from a 13×20 px fragment of it (frame 25). It came back
    near and 7× larger (frame 53), and the two crops do not reach 0.75.
  - So MASTER_PROMPT's "leaves and re-enters → 1 capture" holds for 1 of the 2 re-entries in the replay, not both. The
    test guards what holds (fewer re-entry duplicates than without, at most this one; no more split repeats). **This
    acceptance item is not met. It is open for Mark: not lowered, and not marked passed.**
  - The threshold was not lowered to pass: at 0.7 the study gives 12–15 % false matches between vehicles of one clip
    (averaged halves 12.1 %, the app's first check 14.6 %).
  - The gallery also costs captures in the replay (19 → 10). This is partly the replay: an embedding exists only
    where a recorded detection overlaps the track, so the 1 s waits run out more often than they would on the phone.
- **Limits.**
  - The embedder is generic (ImageNet), not person re-identification. People in similar clothes can match, and the
    same person seen from the front and then the back may not. The study has 1 person track, so device checks G1/G2
    decide for people.
  - A cyclist can be labelled person or bicycle (different families).
  - Positions are in image coordinates moved by the camera homography: no depth.
  - A big change of scale or view (far fragment → near whole) is the known miss above.
- **Review pass** (PHASE_7.md, "Review pass"). Fixed:
  - after an app restart, stored objects re-linked to whatever new track got their old id;
  - a check without a class family used up the track's check;
  - a stored row of another embedding size could crash the embed thread;
  - an entry whose track coasted unseen did not follow the camera;
  - better appearances were stored only at shutdown;
  - the Room load held the gallery lock;
  - a rejected job after shutdown threw on the motion thread;
  - the 1 s gallery wait used up auto-capture's planning time;
  - gray frames (detector off) were embedded;
  - the self-test timed the model load;
  - 3 lint hints.

## D-051 Phase 8 performance, heat and robustness: a degradation policy, soak record, NPU path with fallback, lifecycle, crash-safe log (MASTER_PROMPT Phase 8)
- **Profile first** (`perf/StageProfileTest`, 476 frames of the 4 public clips at 320×240, desktop JVM; a ranking, not
  the phone):
  - the motion engine is the cost: median 18.8 ms, p95 34.7 ms per frame;
  - inside it: change stage 8.2, epipole optical flow 7.1, dense flow 4.2, change warp 3.9, LK 3.4, threshold 3.3 ms
    (medians);
  - tracking 0.22 ms; detection's host side (schedule, preprocess, decode, fuse) 1.85 ms, p95 7.6; gallery 0.04 ms.
  - The phone's own numbers: round 9 (D-042), 28.3 fps, motion median 25.7 ms, walking p95 105 ms. The model times
    come from the probe and from the soak export.
- **No C++/NDK.** MASTER_PROMPT: only what profiling proves is hot. The hot stages are already OpenCV's native code
  (or the GPU, D-037), and the Kotlin around them is below 1 ms. Moving that glue to C++ would gain nothing
  measurable. To revisit only if the soak (P1) shows a stage hot on the phone that is Kotlin, not OpenCV.
- **Degradation policy** (`perf/DegradePolicy`, pure, unit-tested).
  - Levels and what they set (`PerfKnobs`). Detection runs every n frames (n = 3 is 10 Hz at 30 fps); the change
    stage has a width cap; appearance crops run every n frames for at most k tracks per frame:

    | Level | Detection | Scene model | Open-vocab passes | Change cap | Crops |
    |---|---|---|---|---|---|
    | FULL | every 3 | every 15 | every 2nd | 1280 | every 2, 2 per frame |
    | REDUCED | every 3 | every 30 | every 4th | 1280 | every 4, 1 per frame |
    | LOW | every 4 | every 45 | every 6th | 640 | every 6, 1 per frame |
    | MINIMAL | every 6 | every 90 | every 12th | 640 | every 10, 1 per frame |

    Motion and tracking always run on every frame: they find the objects. REDUCED keeps detection at 10 Hz
    (MASTER_PROMPT: ≥ 8–10 Hz).
  - **Heat** (PowerManager): MODERATE → REDUCED, SEVERE → LOW, CRITICAL and above → MINIMAL. The headroom forecast
    acts earlier: ≥ 0.85 → REDUCED, ≥ 1.0 → LOW.
  - **Speed:** motion FPS under 20 for 5 s → one step down, at most to LOW; ≥ 25 for 30 s → one step back.
  - Heat and speed: the lower of the two levels wins.
  - Going down is immediate. Coming back goes one level at a time, after the lower need has held 30 s, so a status
    flapping at a threshold changes the level once (test).
  - Runtime knobs: `DetectScheduler.cfg` became a `@Volatile var` (`DetectionPipeline.rates`);
    `MotionEngine.changeWidthCap` restarts the change stage when the width changes; `AppearanceBank` reads the
    gallery's current config.
  - Measured: the 640 cap halves the motion time per frame at 1280×960 (desktop, full run: 47.4 → 24.3 ms; a first run 49.7 → 23.3). Switching
    1280 → 640 → 1280 while running still finds a 4 px object in 94 % of frames, with 0 false blobs
    (`SmallObjectBenchmarkTest.changeWidthCapSwitchesWhileRunning`).
  - Shown in the HUD (`perf LEVEL (reason)`). The export's `perf.policy` holds the level changes and the time spent
    at each level.
- **Soak record** (`perf/SoakRecorder`, `PerfMonitor`): a row every 5 s (bounded to 1 h). Each row holds the motion
  FPS, motion ms median and p95, detection Hz, thermal status and headroom, battery temperature and %, the level,
  the Java and native heap, captures, gallery entries and free storage. The export's `perf.soak` sums it up: FPS
  min and median, the share of rows at ≥ 20 FPS, the heap at start and end, and the native-heap slope in MiB per
  minute (a leak shows as a climb). This is what PHASE_8.md's 15-minute soak (P1) records.
- **NPU path** (MASTER_PROMPT: "try the Qualcomm NPU … verify its status first"). Verified (RESEARCH.md, Phase 8):
  LiteRT supports the Snapdragon 8 Elite NPU through the CompiledModel API, with on-device compilation from the
  same .tflite.
  - Shipped: `litert-npu-runtime-qualcomm` 2.5.0 (Apache-2.0; LiteRT's dispatch and compiler-plugin libraries).
  - **Not shipped: Qualcomm's QNN/QAIRT runtime.** It is not in that package, and its licence is not verified. So
    whether the NPU runs on this phone is a device question. The phone may or may not let the app reach a QNN
    runtime of its own; the probe finds out.
  - `LiteRtRunner` now tries NPU → GPU → CPU. Each is compiled without LiteRT's silent CPU fallback, so the label
    says what runs. A failure on a frame moves the model to the next accelerator.
  - **The NPU is off by default:** `Det GPU` → `Det NPU` → `Det CPU` button. It becomes the default only after
    device check P3 shows it compiles, finds the same objects as the GPU (`matchesExpected`) and is faster.
  - The probe's LiteRT section now also runs every model on the NPU. It reports the provider's `deviceSupported`,
    `libraryReady`, `libraryDir` and the NPU environment's accelerators (`liteRt.npu`).
- **Lifecycle:**
  - **Background and foreground** (Home, another app, screen off: the screen's ON_STOP / ON_START). The sensors stop
    and start, a clip stops, the gallery is stored, and the event is logged. CameraX closes and reopens the camera
    with the lifecycle, and the zoom is re-applied on reopen (D-030).
  - **Permission revoked:** checked on every resume; the screen falls back to the permission request. Android also
    restarts the process when a runtime permission is revoked in Settings.
  - **Camera in use by another app,** disabled, or failed: CameraX's camera-state error is shown in the HUD
    (`⚠ camera: …`), logged, and listed in the export (`cameraError`, `cameraErrorsSeen`). CameraX retries the
    recoverable ones itself.
  - **Low storage** (`StorageGuard`): below 1 GB free the HUD shows LOW. Below 300 MB auto-capture starts no new
    attempt (`AutoCapture.hold`) and clip recording is refused. Checked every 10 s.
- **Crash-safe log** (`perf/RotatingLog`, `AppLog`): `files/logs/motionscout.log`, 512 KB × 3 files, rotating. Each
  line is written, flushed and synced at once. An uncaught exception writes its stack trace, then the previous
  handler runs (Android's crash dialog). Logged: start (version, device), foreground and background, permission,
  camera state and errors, level changes, detector accelerators, every capture and save failure. **Export logs**
  writes all files, oldest first, to `Download/MotionScout/logs/`.
- **Proof:** `DegradePolicyTest` 8, `RobustnessTest` 7 (log rotation and order, survives a new instance, the crash
  handler writes the stack and hands on, a log that cannot write does not throw, soak bounds and summary, storage
  guard, camera error words), `SmallObjectBenchmarkTest.changeWidthCapSwitchesWhileRunning`, `StageProfileTest`.
  Device: the 15-minute soak P1, with the export's `perf` block recorded in PHASE_8.md.
- **Not done:**
  - No measured phone numbers yet (P1–P3).
  - The level does not change the camera's frame rate or the analysis resolution (the camera would restart).
  - Battery % and temperature are recorded, not acted on.


## D-052 Phase 9 UI polish and settings: overlay layers, settings, gallery, About (MASTER_PROMPT Phase 9)
- **Settings** (`settings/AppSettings`, one JSON string in SharedPreferences `settings`, written at once). Missing or
  unknown fields fall back to the defaults, so builds can add settings without breaking stored ones. The defaults
  reproduce Phase 8's behaviour (`AppSettingsTest.defaultsAreTheBehaviourBeforePhase9`).
  - **Overlay layers:** mask, flow, boxes, IDs, vectors, predictions, distance (`MotionOverlay(layers)`). The mask
    bitmap is not even built when the mask is off. The `Overlay on/off` button still hides everything.
  - **Classes per region:** a switch per class of each region's list (§0.5, `Taxonomy.REGION_CLASSES`), stored as
    the disabled "REGION:CLASS" keys. An unticked class is tracked and shown but auto-capture never takes it
    (`CaptureFilter.allow` in `AutoCapture.pick`). Each region also lists **unknown** (on by default), since D-053
    (this build first had no unknown switch, because of the D-049 rule that D-053 corrects).
  - **Motion sensitivity** Low / Normal / High multiplies MotionConfig `noiseK` and `changeNoiseK` by 1.3 / 1.0 /
    0.8 (`withSensitivity`). Measured on the two still-camera public clips, clean and with σ8 noise
    (`MotionPublicClipsTest.sensitivityChangesHowMuchMotionCounts`): Low marks 4–26 % fewer motion pixels and High
    3–20 % more, and Low still tracks the moving cars. **The number of boxes does not follow monotonically:** on
    alewife with noise, Low gives 36 tracks against Normal's 29, because the stricter threshold splits objects into
    fragments. So the labels promise only the threshold ("only clear motion" / "fainter motion too"), not fewer
    false boxes. Whether it helps against the walking noise Mark saw is a device check (U3).
  - **Minimum object size:** 0 / 8 / 16 / 32 / 64 px, as the shorter box side in a 1280-wide frame (scaled to the
    analysis width), checked when auto-capture picks.
  - **Max zoom cap:** optical max / 1.0× / 1.5× / 2.0×. It replaces the optical maximum in the zoom solver and is
    clamped to survey zoom…optical max (`AutoCapture.zoomMax`).
  - **Save full still** on/off (`CaptureSaver.saveFull`).
  - **Re-capture policy:** the Phase 7 choice (never / 1 / 5 / 15 / 60 min). It moved into the settings; the old
    preference is migrated once. The survey screen's button writes the same setting.
  - **GPS in EXIF:** off by default. Turning it on asks for the location permission, fine or coarse; if refused it
    stays off. While on and the survey screen is in the foreground, `LiveLocation` takes LocationManager updates
    (the fused provider if the phone has one, else GPS) every 5 s at most. Each photo gets a GPS IFD from a fix at
    most 2 min old, with no position rather than a stale one. Altitude is written only from
    `getMslAltitudeMeters()`, because EXIF's GPSAltitude is above sea level and `getAltitude()` is above the WGS84
    ellipsoid, which can be tens of metres apart. The horizontal accuracy goes into GPSHPositioningError. The app
    still has no network permission; `ACCESS_FINE_LOCATION` and `ACCESS_COARSE_LOCATION` are added to the
    manifest, with `android.hardware.location.gps` not required.
  - **When settings apply:** leaving the survey screen closes its camera session, and coming back makes a new one
    that reads the settings. So every setting applies on return, and the camera restarts, as it did for the probe
    screen.
- **Gallery** (`gallery/CaptureIndex`, `MediaStoreCaptures`, `ui/GalleryScreen`). MediaStore is queried for the
  app's own photos in Pictures/MotionScout and sidecars in Download/MotionScout/captures; no media permission is
  needed for the app's own files. `<base>.jpg`, `<base>_full.jpg` and `<base>.json` are paired, newest first.
  - Each row shows a thumbnail (`loadThumbnail`), class #track, distance ± σ, zoom, region and time from the
    sidecar. A sidecar that does not parse still lists its photos, with the error. A sidecar whose photos are gone
    is listed, so it can be deleted.
  - Tap a row for its files. **Share** opens Android's share sheet with all the capture's files; the user picks
    the destination and the app sends nothing itself. **Delete** asks first, then removes every file.
  - Files written by an earlier install of the app (uninstalled, then installed again) belong to that install; they
    are not listed and cannot be deleted from here.
  - Deleting a capture does not remove its object from the SeenGallery: the object stays "captured" for the session.
- **About** (`settings/About`, `ui/AboutScreen`): build, library versions and model files with licences, from
  RESEARCH.md. Library versions come from `gradle/libs.versions.toml` through BuildConfig fields. `AboutTest` checks
  them against the catalog, and the model list against `models/manifest.json` and `assets/models`. Licences not
  verified are marked UNVERIFIED (MobileCLIP2 for YOLOE's export, the ADE20K terms behind the scene model).
- **Navigation:** Survey → `Settings`, `Gallery`, `About` (and `Probe`), each with Back and a `Survey` button.
- **Compose UI tests on the JVM:** Robolectric 4.18.1, which runs SDK 36 on `android-all-instrumented`
  16-robolectric-13921718-2-i7 (220 MB, downloaded at test time), plus compose `ui-test-junit4` from the BOM, and
  `unitTests.isIncludeAndroidResources = true`. The usual `ui-test-manifest` library is **not** used: its manifest
  (1.13.1 AAR) declares the host `ComponentActivity` with `exported="true"`, and as a debug dependency it would ship
  in the APK on the phone. The tests declare that activity in Robolectric's package manager instead
  (`ui/ComposeTestActivity`, a rule that runs before the compose rule).
  - `SettingsScreenTest` clicks every control of the real screen and checks the values in SharedPreferences
    through a new store, and on the reopened screen. A refused location permission keeps GPS off.
  - `GalleryScreenTest` covers the listing (newest first, sidecar facts), share and delete (asks, removes 3 files,
    list reloads), and the empty state.
- **No network permission, enforced (review pass):** CameraX `camera-view` → `camera-video` → media3-common had
  added `ACCESS_NETWORK_STATE` to every APK since Phase 1, against MASTER_PROMPT rule 7. The main manifest removes
  it at merge, and `NoNetworkPermissionTest` fails if a library brings any network permission back.
- **Not done:**
  - The overlay layers are not tested automatically (Canvas drawing): device check U1.
  - Thumbnails, MediaStore queries, share and the location permission dialog are Android-side: device checks U2, U4–U6.
  - No GPS for the clip bundles or sidecars, only the photos' EXIF.


## D-053 Review of Phases 0–9 against MASTER_PROMPT: unknown movers captured, Phase 9 self-test, detector confidence in the sidecar (Mark's request of 2026-12-21)
Mark asked for a search for "bugs, errors of decisions, and misinterpretations". The code and the decisions were read
against MASTER_PROMPT. Found, and what was done:
- **Decision error (D-049): unknown movers were never captured.** `AutoCaptureConfig.requireLabel` took only tracks
  with a detector class (not UNKNOWN), "because motion alone also moves leaves and shadows". MASTER_PROMPT says the
  opposite, three times: §0.5 "kept as unknown moving object — never silently dropped", Phase 3 task 5 "class
  `unknown` (still tracked & capturable)", and Phase 3's Don't: "the unknown-mover path must still capture them"
  (drones, fish the models miss). D-049 did not flag the conflict, and Mark was never asked (rule 6). Phase 9 then
  removed the "unknown" class switch because it "did nothing".
  - **Now:** a track with ClassFusion's UNKNOWN verdict (no detection matched it in 12 frames and 2 detection passes)
    is captured. A track with no verdict yet (null) still waits, as before. Each region's class list has an
    **unknown** switch again, on by default. The file name and the sidecar say `unknown` (the sidecar's `cls` was
    null for one before; it never happened, since none was captured).
  - **Unknown movers go after the labelled candidates** (`AutoCapture.pick` sorts by unknown, then exit time, then
    centre distance). The public-clip replay showed why: every unknown capture there is false motion.
    `CaptureReplayTest`, 4 clips × 3 variants, unknown captured with the old priority: 19 captures, 5 unknown. Drawn
    on the clips' frames (time and box now printed by the test), the 5 are the bike's own front wheel (crosswalk,
    twice), an empty crosswalk stripe (red light), and the edge of a roadside pole and a house seen with parallax
    from the moving car (appleton). One of them took a car's turn (red light drop10: a car not captured). With the
    unknown-last order: 19 captures, the 13 car captures of before all back, 3 unknown (wheel, pole, house).

    | Public-clip replay (12 runs) | Before the review | Unknown captured, old order | Unknown after labelled |
    |---|---|---|---|
    | Captures | 16 | 19 | 19 |
    | Labelled (car / person / other) | 13 / 1 / 2 | 12 / 0 / 2 | 13 / 0 / 3 |
    | Unknown | 0 | 5 | 3 |
    | Unknown on a real moving object | – | 0 of 5 | 0 of 3 |

    The clips are from cameras on a bike and in a car: the rig in view and the forward motion's parallax are what
    the unknown captures caught. A handheld phone standing still has neither, so the clips say little about the
    phone. Device check U9 asks Mark what his unknown captures show.
  - **Gallery:** an unknown capture gets the class family UNKNOWN (`ClassFamily.UNKNOWN`). Unknown movers are
    matched against each other only; a track that had a known family keeps it when its label turns unknown.
  - **Tests:** `AutoCaptureTest.unknownMoverIsCapturedUnlessItsSwitchIsOff`, `unknownMoverGoesAfterLabelledObjects`;
    `SeenGalleryTest.unknownMoversAreDeduplicatedAmongThemselves`; `AppSettingsTest.classesPerRegion` and
    `SettingsScreenTest` (the unknown chip); `CaptureFilesTest.outputsOfOneCapture` (file name and sidecar).
  - **Not done:** nothing makes unknown captures less likely to be false motion than the motion stage already does.
    If they turn out to be mostly junk on the phone, untick "unknown" per region in Settings.
- **Rule 5 gap: Phase 9 had no on-device self-test.** Every phase must ship a Diagnostics check that runs on the phone
  and exports JSON. **Now:** Probe → `ui` (`settings/UiSelfTest`), in the probe report's `ui` block:
  - settings: non-default values through a scratch SharedPreferences file, read back by a new store (the user's
    settings are reported, never written);
  - gallery: the MediaStore listing (count, sidecars that don't parse, ms) and one thumbnail;
  - GPS in EXIF: a GPS IFD written by `ExifWriter`, read back by the platform's `android.media.ExifInterface`
    (`getLatLong(float[])`: the double form is AndroidX's, not the platform's);
  - permissions: the installed package asks for no network permission; location granted or not.
  - `UiSelfTestTest` runs it on Robolectric: it passes, reads the GPS back within 1e-4°, leaves the user's settings
    alone, and a failing gallery fails it.
- **Misreading of Phase 6 task 6, "class + confidence":** the sidecar had `classEvidence`, ClassFusion's decaying
  sum of detector scores (up to ~3–5), which is not a confidence. **Now:** `detectorScore`, the detector's own score
  (0–1) of the last detection matched to the object, of class `detectorLabel` (`TrackLabel.detScore`). Null for a
  mover no detection ever matched. New field with a default, so older sidecars still parse.
- **Interpretations recorded (no change):**
  - Phase 9 "min object size" is a filter on what auto-capture takes (shorter box side in px of a 1280-wide frame).
    It does not change what counts as a moving object: the Phase 2 blob minimum (40 px² at 320×240) and the change
    stage's sizes stay fixed, since Mark asked for smaller objects to be found (D-035).
  - Phase 9 "enabled classes per region" decides what auto-capture takes; every class is still detected, tracked
    and shown.
  - Phase 8 "lower flow resolution" under heat is met by lowering the change stage's width (D-051); the DIS dense
    flow stays at 320×240.
- **Checked, no change:** the focus-distance gate uses LENS_FOCUS_DISTANCE only when FOCUS_DISTANCE_CALIBRATION is
  APPROXIMATE or CALIBRATED (Phase 5 task 3); the still uses the largest JPEG size the probe found, in
  MINIMIZE_LATENCY mode (Phase 6 task 4); the camera runs at a fixed 30 fps, so the Phase 8 speed rule that reads
  the motion stage's fps is not fooled by a camera slowing down in the dark.

## D-054 Camera settings for each object's photo: AF and AE metered on the object, a shutter for its speed, the ISO to keep the brightness (Mark's request of 2026-12-21)
Mark asked: "Make an adjustment of the settings of the camera as the focus, ISO, shutter speed etc to ensure a better
image of the object when taking it with the zoom", then "Make it automatically for each object".

**Before:** AF on a 10 % square at the object's centre (FLAG_AF only); exposure left to the camera's AE, metered on the
whole frame; the still in MINIMIZE_LATENCY.

**Now, for each capture attempt (state CAPTURING), automatically from the object's own box and speed:**
1. **Focus and metering region = the object's box:** 1.2 × its longer side as a share of the frame, 4–50 %, with
   FLAG_AF and FLAG_AE (AE meters on the region; it does not lock). The object, not the sky or road around it, sets
   the brightness. A lens without AF gets the AE region alone (`SurveyCamera.meterOn`).
2. **AE settles:** after AF, wait while the newest frame's CONTROL_AE_STATE is SEARCHING, up to 200 ms.
3. **The plan** (`capture/ExposurePlanner`, pure Kotlin):
   - blur budget = 0.5 % of the longer side of the crop that is saved (box + 2 × 20 %), and at least 1 still pixel;
   - motion limit = budget / the track's own speed (px/s at the current zoom);
   - AE's shutter within 1.25 × the limit (about 1/3 EV): nothing changes ("AE shutter sharp enough");
   - else shutter = the limit and ISO = AE's exposure × ISO / shutter (the same brightness);
   - ISO ceiling = SENSOR_MAX_ANALOG_SENSITIVITY (the largest ISO reached by analog gain alone; above it the gain is
     digital, which raises the noise with the signal), 1600 when not reported, never below AE's own ISO;
   - past the ceiling: up to 1 EV darker than AE, then a longer shutter than the motion asks;
   - clamped to the sensor's exposure and ISO ranges: the logical camera's intersected with the active physical
     camera's (the frame's LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID);
   - an object leaving the frame within 0.6 s gets no new settings ("leaving the frame": no time to wait).
4. **Mode:** MANUAL when the camera has MANUAL_SENSOR (AE off; SENSOR_EXPOSURE_TIME, SENSOR_SENSITIVITY, and
   SENSOR_FRAME_DURATION at 33.3 ms to keep 30 fps). Otherwise shutter priority (CONTROL_AE_PRIORITY_MODE
   SENSOR_EXPOSURE_TIME_PRIORITY, API 36), if CONTROL_AE_AVAILABLE_PRIORITY_MODES lists it: AE keeps the shutter and
   picks the ISO. OIS on for the attempt when the camera lists it. Manual comes first: it needs no wait for AE.
5. **How they reach the camera:** CameraControl-level Camera2 options (`applyCamera2InteropAsync`, the 1.7.0
   replacement for the deprecated `Camera2CameraControl`). They go with the repeating requests and with the still,
   until cleared. Video stabilisation stays off (set again at this level).
   - MANUAL: the still is asked for as soon as CameraX's future completes. The still request is built after that,
     so it carries the settings. Whether the sensor applies them on that very frame is not stated on the pages read
     (per-frame control); the still's own EXIF in the sidecar shows it (C8).
   - Shutter priority: the still waits for a frame that shows the shutter (within 15 %) with AE no longer searching.
   - No answer and no frame showing it within 300 ms: the still goes anyway (counted, `exposureNotSeen`). Refused:
     the still goes with AE's exposure (counted, `exposureRefused`).
6. **Back to AE** at COOLDOWN and on every abort: the keys that were set are cleared.
7. **What is saved:**
   - the plan in the sidecar (`exposurePlan`: mode, speed, budget, AE's and the plan's shutter, ISO and blur,
     `underEv`, `limitedBy`, `reason`);
   - the analysed frame's own exposure and ISO just before the still (`frameExposureMs`, `frameIso`);
   - the exposure the camera wrote into the still's own EXIF (`stillExposureMs`, `stillIso`, `stillFNumber`), read
     with the platform ExifInterface from the JPEG bytes. The app's EXIF (which replaces the camera's) now carries
     ExposureTime, FNumber and ISO (tag 0x8827), so the phone's gallery shows them. ExposureTime is written as 1/N
     when that is within 0.1 %, as cameras write it.
   - `capture.exposurePlans` (counts by mode and reason), `exposureNotSeen`, `aeNotSettled`, `exposureRefused` in
     the stats export.
8. **Setting** "Shutter and ISO for each object" (Photos section, on by default). Off: no plan; AF and AE still
   meter on the object. The HUD's `settings:` line shows it. The HUD capture note shows the plan
   (`#12 1/500 s ISO 800 (manual)`).
9. **Rule 5 on the phone:** Probe → `capture` now also reports each back camera's exposure and ISO ranges, the
   largest analog ISO, MANUAL_SENSOR, the AE priority modes and OIS (also for the physical cameras behind the logical
   one), a sample plan, and checks the exposure fields of the app's EXIF read back the way a still's are.

**The numbers are judgement, not from a source:** 0.5 % of the crop, the 1.25 × threshold, the 1600 fallback, 1 EV,
200 ms, 300 ms and 0.6 s. They trade sharpness against noise and against delay. Device check C8 asks whether the
photos are sharper and not too noisy. All are fields of `ExposureConfig`.

**Evidence (automated):**
- `ExposurePlannerTest` (6): nothing to do keeps AE; a fast object gets the motion shutter with E × ISO kept; the
  ISO ceiling and the 1 EV limit; the shortest exposure; the 1-still-pixel floor; shutter priority.
- `AutoCaptureTest` (+8): the order focus → settings → still → back to AE; shutter priority waits for the frames,
  manual goes on the camera's answer (200 vs 333 ms in CAPTURING on the fake); slow object: nothing changed; the
  setting off or no exposure control: the Phase 6 behaviour; the 300 ms timeout; AE searching; an abort after the
  settings returns to AE; a lens without AF.
- `CaptureFilesTest.exposureReadsBackAndGoesIntoTheSidecar`: ExposureTime, FNumber and ISO read back by
  metadata-extractor; the sidecar fields.
- `ExposureControlTest` (Robolectric, SDK 36): the still's exposure read from JPEG bytes by the platform
  ExifInterface, the reader the phone uses (1/72 s, f/2.6, ISO 475 back exactly; partial and missing EXIF).
- A re-bind clears any exposure options left from before (the app sent to the background mid-capture: the reset then
  found no camera).
- `CaptureReplayTest.publicClipsWithPerObjectExposure` (the 4 clean public clips; the clips carry no exposure, so
  the frames are given an assumed 1/30 s ISO 200, a dull day; the simulated camera answers at the next frame):
  - 5 manual plans on captured objects: shutters 4.1–18.5 ms, blur 1.22–6.32 px → 0.25–0.79 px (analysis px);
    2 objects about to leave got none.
  - **Captures 8 → 7** (same object 7 → 6). The extra frame per attempt (367 → 400 ms in CAPTURING) shifts the
    later attempts on the crosswalk clip: one person's still then lands 2 frames deeper into a tracking gap
    (`lost at the still`). On the phone the answer may come sooner than a frame (not measured).
- The Phase 6 replay (`publicClips`, no exposure control) is unchanged: 19 captures in 12 runs.

**Risks (device checks):**
- Whether the control-level options reach the still: C8 compares the sidecar's `stillExposureMs` / `stillIso` with
  `exposurePlan`. CameraX 1.7.0's future can complete before the repeating request's results show the options (see
  RESEARCH); the still request is built after the future completes, so it should carry them.
- During CAPTURING the analysed frames get the manual exposure too (the same brightness, or at most 1 EV darker), and
  AE restarts at COOLDOWN: a short brightness change in the motion stage is possible.
- With AE off, the logical camera's own lens choice (for example tele to main in low light) may behave differently.
  Not documented.
- A higher ISO means more noise. The trade is sharpness first, up to the analog ceiling.

**Not changed:** the JPEG capture mode (MINIMIZE_LATENCY: for a moving object the delay matters more) and the noise
reduction and edge modes (their template defaults are not documented). Focus is not moved to where the object will
be: AF locks on the box when CAPTURING starts.

**CI note (same day):** the first CI run on the D-054 commit (run 50826326966) failed before building: on the runner
image, `apt-get update` exited 100 because packages.microsoft.com answered 403, although the Ubuntu indexes were
fetched. The Mesa step now carries on after a failed update and still fails if the packages cannot be installed
(`.github/workflows/ci.yml`). Nothing in the build or tests changed. The next run (50826622066, `5e7d986`) fetched
every index (the fallback was not needed) and passed: 316 tests, 0 failures.

## D-055 Keep the box on a stopped object, show only things that really moved (Mark's request of 2026-12-21)
Mark, after using the phone: "It loses the object or person when it stops moving, also, there is too much noise and it
detects too much and don't maintain the box over the tings, if it's necessary chose precision over efficiency, make it
better at following and maintaining the object".

**Why it happened (before):**
- Tracks are fed only by Phase 2 motion boxes. A thing that stops makes no motion, so its track got no boxes: it coasted
  on at its old speed (the box slid off it), turned "lost" and was deleted after 2 s. When it moved again it got a new id.
- Every motion box that was seen 3 times became a shown track, even if it only flickered or jittered in place (sensor
  noise, leaves, tremor left-overs). Mark's three phone clips (derived boxes, D-046 fixtures) had 86, 71 and 70 ids
  in 10 s.

**Now (`track/ObjectTracker`, `track/Appearance`, all in `TrackerConfig`):**
1. **"Has it really moved?" gate.** A track is reported (shown, labelled, captured) only once it has moved:
   - the mean of its first 2 boxes and the mean of its last 2 boxes (camera-compensated) are at least 5 px and
     0.3 × its size apart, after 3 hits;
   - and its path is at least 0.5 straight (net distance / path length). The path is measured on the averaged centre
     in chords of at least max(2.5 px, 0.1 size), so box noise does not add up (a slow walker with noisy boxes still
     passes; a box jittering in place does not);
   - or, after 6 hits, it comes towards or goes away from the camera: its size changed by 1.6×, or by a quarter of that
     (in log) with the size filter's scale rate now 2 σ from 0 (the radial flag alone has hysteresis, which a long
     jittering track reaches by chance);
   - an unverified track that comes back after a gap more than 1 size away starts again (likely another blob).
   - Until then it is tracked as before but reported TENTATIVE (not drawn). Once verified, always verified.
2. **Appearance hold.** Each verified track keeps its look: the gray image inside its box (`Template`, at most 16 × 16
   cells, bilinear), taken from the motion stage's 320 × 240 work image when at least 20 % of the box is motion. When
   no motion box matches it, the tracker looks for that look (normalised cross-correlation, NCC ≥ 0.7):
   - **stopped:** within max(3 px, 0.15 size) of its last box: observed there for as long as it stays; its velocity is
     scaled by 0.3 each such frame (when it is within max(1 px, 0.05 size) of its last box), so the box stops with it;
   - **still moving, motion missed:** within 0.5 size of its prediction, for at most 5 frames in a row.
   - **Only a track whose look moved with its box is held:** after the box has moved 0.5 size, the earlier look must
     match the image at the new box (NCC ≥ 0.5) and beat the image at the old place by 0.25. A box over background
     (a flicker, a shadow edge, parallax) fails: its "look" stays where it was.
   - Held boxes are drawn solid with `(still)`; the HUD track line shows `still N` and `unverified N`. A held track gets
     a synthetic blob (source HELD) so detection labels and auto-capture follow it.
3. **Stats** (Export, `tracking`): `verified`, `verifiedByScale`, `heldFrames`, `holdMisses`, `refoundByLook`,
   `lookPassed`, `lookFailed`.
4. **Probe → tracker** (rule 5) now also runs the hold scenarios (`HoldScenarios`, same code as the JVM proof) and
   reports them in its `hold` block; `allPass` covers both.
5. **Review fix found on the way:** `ExposurePlanner` rounded the shutter to the nearest nanosecond, which could put the
   planned blur a hair (5e-9 px) over the budget; it now rounds down.

**Cost (precision over recall, as Mark asked):** a new mover is drawn about 5 frames (0.17 s) later than before, and
short tracks that never move 0.3 of their size are not drawn at all. On the public clips the track-frames on a
detector box of a moving class fell (alewife 185 → 139, red light 326 → 269, appleton 10 → 4, crosswalk 45 → 31),
while the share on a detector box rose on three of four clips. Something that never moved (a still person who was
never seen walking) is still not found by motion; that is Phase 2's limit (D-035).

**Evidence (automated):**
- `TrackHoldTest` (7, synthetic textured scene, motion boxes only while moving):
  - a person walks, stands 3 s, walks on: one id, the box on them (IoU ≥ 0.7) in 90 of 90 stop frames; without the
    hold: 0 of 90 and 2 ids;
  - the same under a 1 px/frame camera turn: 60 of 60, one id;
  - the person stops and then is gone: last held at frame 69, gone at 70 (not held on the background);
  - a box wandering over still background: look check failed 6 times, 0 held frames;
  - 6 jittering noise spots for 300 frames: 8 ids shown before the gate, 0 after;
  - a real mover (24 × 48 px at 3 px/frame) is shown from frame 5;
  - the probe's self-test passes.
- `TrackPrecisionReplayTest` (informational; before = no gate, no hold):
  - Mark's phone clips (boxes only, so the gate alone): ids 86 → 26, 71 → 11, 70 → 17; boxes per frame 2.95 → 1.35,
    2.19 → 0.73, 1.25 → 0.47;
  - public clips, share of shown, seen track-frames on a recorded detector box of a moving class (person, bicycle,
    car, motorcycle, bus, truck): alewife 92 → 95 %, red light 83 → 86 % (held frames 87 %), appleton 23 → 40 %,
    crosswalk 18 → 10 % (held frames 13 %). Crosswalk is filmed from a bicycle: most of its boxes are the
    handlebar, the rider's hand and the front wheel, which move against the stabilised background; the detector has no
    class for them, and the hold keeps them. That is the motion stage's limit for a camera fixed to a vehicle (D-034),
    not the phone in the hand.
  - a sweep of the averaging window (1–2), the jump restart and the distance (0.3 / 0.5 sizes) is printed by the local
    `sweep` test (`MOTIONSCOUT_SWEEP=1`); the shipped values are the ones above.
- Tests changed because they used still or crawling boxes (under 1 px/frame) to test other things: `ObjectTrackerTest`
  (mechanics), 3 of `AutoCaptureTest`, `TrackThroughZoomTest`'s bridge test: those run with `verify = false`, with the
  reason in the code. `DedupReplayTest`: with the shipped tracker the ping-pong replay has only the known miss left
  (1 re-entry duplicate without the gallery, 1 with), so the "gallery removes a duplicate" check runs on the tracker
  before D-055 (2 → 1, as in D-050) and a new test checks the shipped tracker (at most the known miss, no more
  split-track repeats).
- No new library and no web source: NCC template matching and the gate are written here.

**The numbers are judgement, tuned on the synthetic scenes and the replays, not from a source.** Device check H1
(DEVICE_CHECKS, Phase 4 row) asks whether a person who stops keeps the box and id, and whether the noise boxes are gone.

**Build:** 0.9.3-phase9, commit `4130c3c`, CI run [50852936972](https://github.com/MarcosER816/CamReader/actions/runs/50852936972) green, both jobs ("BUILD SUCCESSFUL in 17m 20s", 328 tests, 0 failures); local full run (assembleDebug, testDebugUnitTest, lintDebug, `--rerun-tasks`, GPU test required) BUILD SUCCESSFUL in 16 m 14 s, 328 tests, 0 failures, 5 skipped (local-only and tuning tests), lint 12 warnings (as before), 0 Kotlin warnings.

## D-056 Every object photographed once, as soon as it appears, farthest from the centre first (Mark, 2026-12-21)
Asked whether a person standing still should be photographed automatically, Mark answered: "Every object should be
photographed once at the start when it appears", and then, on the order: "Farthest to the center first".

**What already held:** once per session (the Phase 7 gallery; `Re-capture` off by default); unknown movers are
photographed (D-053, the "unknown" switch on by default); a stopped object is photographed, since a held track (D-055)
counts as seen; a new object is taken as soon as it is ready (shown by the D-055 gate, 5 hits, a class verdict).

**Changed:** (the order below was refined by D-058: about to leave first)
1. **Order** (`AutoCapture.pick`): when several objects wait, the one **farthest from the centre** of the frame goes
   first (Mark's rule; it is also the one nearest to leaving the view). Labelled objects still go before unknown
   movers (D-053: on the public clips the unknown ones were mostly false motion). Before: the one leaving the frame
   first (its exit time at its own speed, within 3 s), then the closest to the centre (D-049). The exit time is now used
   only by the exposure plan ("leaving the frame": no wait for new settings).
2. **Once, also through a zoom** (`ObjectTracker`, `zoomedIn`): building the order test showed a second photo of the
   same object. While the camera zoomed in on one object, the others fell outside the narrower view, their tracks were
   deleted as "left the picture", and back at survey zoom they got new tracks and were photographed again (the
   gallery could only catch that by appearance). Now, while the frame's zoom is above the survey zoom, a confirmed lost
   track outside the view is kept, neither deleted nor aged, for at most 180 frames (6 s; `maxOffViewFrames`), and is
   found again when the camera is back. `SurveySession` passes the frame's zoom; stats `keptOffView`.

**Evidence (`AutoCaptureTest`, 29 tests):**
- `farthestFromTheCentreFirstEachOnce`: D is alone and taken at once; A (~130 px from the centre), B (~25 px) and
  C (~100 px) appear 0.3 s later and wait. Order D, A, C, B; 4 photos of 4 different tracks.
- `keepingOffViewTracksTakesEachObjectOnce`: 3 objects from the start, 3 photos (track ids 2, 1, 3); with
  `maxOffViewFrames = 0` (the old behaviour) 4 photos (track ids 2, 5, 4, 6): one object taken twice.
- `twoNewObjectsBothCapturedInOrder` (the leaving one is also the farther one) passes unchanged.
- Device check C9.
- Public-clip replays with the new order (informational): `CaptureReplayTest` 20 captures in 12 runs, 19 on the right
  object (0.9.3: 22 and 20); with per-object exposure 5 captures, all on the right object (0.9.3: 7). `DedupReplayTest`:
  shipped tracker 1 re-entry duplicate without the gallery and 1 with (the known miss); on the tracker before D-055
  3 → 1 (was 2 → 1).
- Full local run (assembleDebug, testDebugUnitTest, lintDebug, `--rerun-tasks`): BUILD SUCCESSFUL in 16 m 14 s, 330
  tests, 0 failures, 5 skipped; lint 12 warnings (as before); 0 Kotlin warnings.

**Not changed:** something that never moved is still not found (motion only, D-035), so it is not photographed; a
parked car stays ignored (MASTER_PROMPT Phase 3 fusion rule). An object about to leave near the centre now waits for
the farther ones; Mark's order is followed as given.

**Build:** 0.9.4-phase9, `804f997`, CI run 50870377143 green, both jobs ("BUILD SUCCESSFUL in 17m 7s", 330 tests, 0 failures).

## D-057 The detector corrects the tracker; a light test bench; new clips (Mark, 2026-12-21)
Mark: "Make all the tests on something else, don't compile the entire app for that, just at the end, make adjustments
and revise with new videos".

**1. Bench (`tools/bench/`).** A separate Gradle build that compiles the app's own sources without Android (motion, track,
capture, detect, distance, gallery, … and their tests) on the plain JVM. `tools/bench/run.sh [-j N] Class Class@clip …`
runs test classes, or a replay on single clips, side by side, one JVM each. A tracking replay takes ~13 s per clip and
the synthetic tracker tests a few seconds, instead of ~16 min for the full build. The full build still runs once at the
end and in CI. Not in the bench: Compose UI and Robolectric tests. To let it compile, three pieces of plain Kotlin moved
out of Android files unchanged: `PrefsSettingsStore`, `ModelLabels`, `EmbedPreprocess`.

**2. New clips.** `arroyo_booths` and `arroyo_walk_with` (4 s each) from one video by Darren Hall, uploaded by its author
under CC0 (testdata/public/ATTRIBUTION.md): a moving camera, many people, some standing. Wikimedia Commons answered 429
again and was left alone; an Amsterdam walk marked public domain was skipped, as its uploader is not its maker.

**3. What they showed.** With a moving camera, the D-055 tracker boxed pieces of people (a shoe, a wheel): box IoU with
the detected object 0.11 and 0.03. Boxes held as "stopped" were on a person, bike or vehicle in only 44 % and 35 % of
frames. The detector saw the whole objects but only gave names; it never corrected a box.

**4. Changed: the detector's looks go back into the tracker** (`DetectorLook`, `ObjectTracker.onDetector`, fed by
`DetectionPipeline.takeLooks()` in `SurveySession` before each motion frame):
- **Whole box:** for 30 frames after a match with a named class, the shown and the predicted box are the detection's
  (offset and size, smoothed). A piece too small to match (< 2 % of the object) takes the smallest detection around it.
- **Veto:** a box held without motion is let go once 2 passes in a row found nothing around it.
- **Keep:** when a stopped object's look is lost (a person who turned round) and the detector still matches it, the track
  stays there and learns the new look, so it is held between passes too.
- **Parts:** a small track inside another's whole box is reported as part of it: not drawn, not photographed on its own.
  Auto-capture follows a target that turns out to be a part to the whole object, and counts both as photographed.
- **Late answers:** a detection is compared with where the track was in the frame the detector looked at, and boxes grow
  with zoom steps. A new look is learned only if the object cannot have moved far since that frame.
- Class names, distances and the motion filters (time to contact) are unchanged; with the detector off, so is tracking.

**Evidence, real clips** (`DetectorFeedbackReplayTest`; recorded detections, a pass every 3rd frame; D-055 → D-057):

| Clip | box IoU | boxes on a mover | held boxes on a mover | D-057 with answers 3 frames late: IoU / on a mover |
|---|---|---|---|---|
| arroyo_booths | 0.11 → 0.66 | 64 → 81 % | 44 → 100 % | 0.50 / 83 % |
| arroyo_walk_with | 0.03 → 0.67 | 46 → 61 % | 35 → 97 % | 0.61 / 62 % |
| red_light_cyclist | 0.42 → 0.79 | 82 → 89 % | 73 → 96 % | 0.65 / 89 % |
| alewife_intersection | 0.44 → 0.68 | 88 → 90 % | – → 94 % | 0.51 / 85 % |
| appleton_mass_ave | 0.08 → 0.60 | 30 → 46 % (13 boxes in all) | – → 100 % (3) | 0.45 / 50 % |
| crosswalk_close_call | 0.19 → 0.75 (1 % of boxes) | 1 → 1 % | 1 → 0 % | 0.17 / 1 % |

"Mover": a recorded detection of a person, bicycle, car, motorcycle, bus or truck, score ≥ 0.4. No hand labels, and the
same detections feed the tracker, so this shows agreement with the detector, not independent accuracy. Crosswalk is
filmed from a bicycle: its boxes are the rider's glove and front wheel, still shown while they move (held ones: 170 → 15).

**Photos** (`CaptureReplayTest`, 6 clips × 3 variants): 29 → 24 photos; centred on a mover 17 → 22; box fits it
(IoU ≥ 0.5) 5 → 19; no object twice. The "same object" count of that test says little at 1× (reference and test run are
then nearly the same computation), hence this check against the detections.

**Evidence, synthetic** (`DetectorFeedbackTest`, also in the probe's tracker self-test as `detector`): box IoU with the
whole person ≥ 0.99, also with answers 6 frames late (motion alone 0.28); a person who turns round while stopped is boxed
in 60 of 60 frames with one id (without the detector 0); a held box the detector finds nothing under is let go; a part is
hidden inside and shown again outside; the box follows a ×1.5 zoom step. `AutoCaptureTest`
`footAndBodyOfOnePersonAreOnePhoto`: 1 photo of the whole person (2 photos of parts without it).

**Costs and limits:**
- A stopped thing the detector does not know (a robot, a ball) is no longer held: Mark's "precision over efficiency".
- Later answers mean looser boxes (table: IoU falls by 0.1–0.2 at 3 frames). The phone's real delay is not measured.
- Fewer photos per clip (24 against 29), mostly because pieces and background are no longer photographed.
- A track can still jump from one car to the next when they overlap (alewife; D-055 did too).

**Checks before the push:** every bench class in its own JVM (303 tests), then `assembleDebug lintDebug` with the test
classes the bench lacks (33 tests): 0 failures, lint 12 warnings (as before), 0 Kotlin warnings. Running classes alone
exposed an old fault: `GoldenDecodeTest` passed only after another test in the same JVM had loaded OpenCV; it loads it
itself now. Three test JVMs inside the full Gradle run ran out of memory here, so that is not used. The complete standard
run is CI's.

**Build:** 0.9.5-phase9, `2047424`, CI run 50931845543 green, both jobs ("BUILD SUCCESSFUL in 16m 58s", 334 tests, 0 failures).

## D-058 About to leave goes first, then farthest from the centre (Mark, 2026-12-22)
Asked "I'd let the leaving person go first. Should I change it?", Mark answered "Yes".

**Changed** (`AutoCapture.pick`): among the waiting objects, one that will be out of the picture within 3 s
(`exitHorizonS`, at its own speed) goes first, the soonest gone before the others; among the rest the farthest from the
centre goes first (D-056). Labelled objects still go before unknown movers (D-053). One switch, `exitOrder`, for tests.

**Evidence:**
- `AutoCaptureTest.aboutToLeaveGoesBeforeFarthestFromTheCentre`: one person is being photographed while two wait, one
  hurrying out through the middle, one far out and staying. Now: photos at 1.7 s, 2.7 s (the leaving one), 4.3 s, all
  three. With D-056's order alone: two photos, the leaving one is missed.
- Real clips, 45 runs (5 clips × 9 versions with other noise and dropped frames; `tools/bench/objects.py`, objects found
  by linking the recorded detections, not by the app's tracker): different objects photographed 54 → 58, photos 74 → 81,
  repeats 2 → 4, photos on no detected object 18 → 19 (about half on the bicycle clip: the rider's own glove and wheel).
  The gain is small against the spread between runs. The replay runs without the photo gallery's look-alike check, which
  is what catches repeats on the phone.

**Tried and dropped:** one repeat came from a car whose moving piece stopped registering while another piece started a
new track. Letting a new track on the same detected object go on under the lost one's number fixed that case but
photographed fewer objects overall (53) with 5 repeats, so it is not in the app.

**Limits:** the speed is the object's own, not the phone's: when the phone turns away from someone standing still, they
do not count as leaving.

**Build:** 0.9.6-phase9, `26f3e61`, CI run 50936672052 green, both jobs ("BUILD SUCCESSFUL in 18m 28s", 335 tests, 0 failures).

## D-059 Whole objects are followed by the detector; motion proves that they move (Mark, 2026-12-22)
Mark: "Check for bugs, errors, or misconceptions, and make it follow objects better, if you need to spend more
computational power you can since it's for a good phone, and also ensure as little noice as posible on the reading, and
check the way the pictures are taken".

**A fairer judge first.** Until now the app was scored against its own detector. New: reference objects from YOLO26x, the
largest of the family, linked over time (`testdata/public/reference/`, numbers only), labelled by eye as moving, still, or
the rider's own; and 7 further stretches of 8 s from the same licensed videos, kept out of all tuning (not committed).
Against it, 0.9.6 was much worse than thought: a box on a truly moving object 25 % of the time, the same number half of the
time, almost half of all boxes on nothing or on a piece of something.

**The misconception.** Since Phase 4 a track could begin only with a moving region, and D-055 to D-057 repaired that
piece by piece. With a moving phone most people never made a clean region, so most were never followed at all.

**Changed:**
1. **`ObjectFollower`** (new): every detected person, animal, vehicle, bicycle, aircraft, boat is a track of its own
   (`ObjectTracker`, OC-SORT, now with ByteTrack's second look at weak detections, and only like matching like). It runs at
   the time of the frame the detector looked at; the result is carried to the newest frame by the object's and the phone's
   motion, so late answers leave no box behind. `TrackingStage` merges it with the motion tracker; D-057's repairs are gone.
2. **Motion proves movement** (`OwnMotion`): the motion inside the box less the motion right beside it, averaged over
   0.3 s. A walking phone shifts neighbours alike, so what is left is the object's own. On the clips: standing 0.01–0.16 px
   per frame, walking and driving mostly 0.25 and more. Living things need 0.2, vehicles and bicycles 0.35; for those,
   drifting away from the point the phone heads for does not count (parked cars do that), and after a gap they prove it again.
3. **Unknown movers** (nothing the detector names) need more: 12 sightings, 12 px and one size of way, own motion of
   0.4 px, three times that while the phone travels, and not staying put in the picture while the background moves (a
   finger, a strap, handlebars).
4. **Detector as often as it answers** (every frame instead of every 3rd; ~20 ms per pass on the phone's GPU in the Phase 0
   probe). Heat or a motion rate under 24 per second lowers it first (`PerfKnobs`, `DegradeConfig`).
5. A lost box is drawn for 0.5 s, not 2 s.

**Measured** (a pass every frame, answers 2 frames late):

| | Movers covered | Keeps its number | Number changes | Right boxes per frame | On background per frame |
|---|---|---|---|---|---|
| 6 tuning clips, 0.9.6 | 25 % | 50 % | 41 | 0.90 | 0.41 |
| 6 tuning clips, now | 78 % | 89 % | 8 | 2.88 | 0.09 |
| 7 unseen stretches, 0.9.6 | not labelled | 35 % | 69 | 0.63 | 0.26 |
| 7 unseen stretches, now | not labelled | 85 % | 46 | 2.96 | 0.09 |

Also shown per frame on the unseen stretches: 0.14 boxes on a piece of an object (0.9.6: 0.19), and 0.22 (0.9.6: 0.02) on
something the reference itself saw only weakly, under its score of 0.35: mostly small far things that may or may not be real.

Every 2nd frame with answers 3 frames late (a slow or warm phone): 73 % covered, 86 % and 84 % keep their number.
`FollowReplayTest.publicClipsAgainstTheReference` holds the first two rows in CI; `ObjectFollowerTest` (10 synthetic checks:
turning phone, answers 6 frames late, stop and go with a blinking detector, fast approach, zoom step, parked cars, ball,
strap, foot) also runs on the phone (probe → tracker self-test, block `follow`).

**Tried and left out:** YOLO26s, four times the size. At the same false-alarm rate it finds 74 % instead of 46 % of the
small people and cars (12–24 px), but following moving objects at half the rate came out the same as YOLO26n at the full
rate, it adds 38 MB, and its speed on the phone is unknown.

**Faults found on the way:** the new motion grid read past an empty array when a scene has too few features (a crash on a
blank wall, caught by `MotionSyntheticTest`); with a full pass every frame the closer look at small unknown things never
got its turn; the distance estimate would have counted three times as many alike detections as fresh evidence (now at most
10 per second, as before).

**Limits:** the reference is another detector, not people's judgement; the moving / still labels are mine. Crowds still swap
numbers (46 changes over 108 objects). A parked car next to moving ones is shown at times (0.13 per frame). A person
standing still from the start stays hidden until they move. The phone's real rate and heat are not measured (check H3).

## D-060 How the pictures are taken (Mark, 2026-12-22)
Same request: "check the way the pictures are taken".

**Found and changed** (`AutoCapture`, `CaptureSaver`, `SurveyCamera`):
1. **Zooms that change nothing:** a zoom that stays on the same lens only enlarges the same picture, as the crop does, and
   cost half a second and often the object. Now it zooms only if that switches to another lens (`longerLens`).
2. **Waiting for nothing:** an object far off-centre waited 0.6 s for a better plan that could not come. Now it waits only if
   a sure prediction would give more. No pause either after a photo without zoom or exposure change.
3. **One still, one object:** others waiting in the same still, which no longer lens would show better, are cut from it too.
4. **One try at sharpness:** while nobody else waits, up to 3 stills within 0.9 s; the one with the sharpest object is saved
   (`Sharpness`), which one and the scores are in the sidecar.
5. **Speed in the picture:** the shutter, "about to leave" and the aim used the object's speed over the ground. What blurs or
   leaves is its motion in the picture, the phone's included: someone followed with the phone stands still in it.
6. **Where the object is in the still:** between the frames before and after it, not guessed from the one before.
7. **Person and bicycle:** ridden or pushed, one photo with both, instead of one of each.
8. **Two tries, then never:** up to 4 tries, 0.7 s apart; those tried less often first.
9. **A bug since D-057:** the size check compared a foot's box with the whole person's and gave up good attempts.
10. **A photo of a piece counted for the person:** a foot photographed before the person was recognised meant the person never
    got a photo. They do now.
11. **Found in the review of this change:** if the camera failed to deliver a later still of a burst, the good first one was
    thrown away (it was 3 s old by then; only 1.5 s of frames were kept). Now 5 s are kept and the first one is saved. And a
    bicycle cut from someone else's still is filed under its rider.
12. AF and exposure let go of the spot right after the photo (they held the survey's exposure on it for up to 3 s); the crop is
    saved at JPEG quality 98 (95).

**Measured** (`CaptureReplayTest`, 45 runs: 5 clips × 9 versions; scored against the reference objects):

| | 0.9.6 | now |
|---|---|---|
| Different objects photographed | 59 | 225 |
| Photos | 81 | 266 |
| On no reference object | 21 (26 %) | 34 (13 %) |
| Same object again | 1 (1 %) | 7 (3 %) |
| Whole object inside the saved crop | 78 % | 83 % |

The replay has no look-alike check (the gallery on the phone does), no real camera delays, and cannot show sharpness.
`AutoCaptureTest` has 38 tests, 9 of them new, `SharpnessTest` 3.

**Limits:** whether the phone's main lens gives real detail from a zoom without a lens change (sensor crop) is not known; such
zooms on the ultrawide are certainly useless. Stills of a burst are 0.2–0.4 s apart (C2). A person with a bicycle counts once,
under "person".

**CI:** 0.9.7 (`a3a863b`, D-059 and D-060) run 50955584389 green, 346 tests; 0.9.8 (`e6b7fad`, item 11) run 50956757560
green, 348 tests.

## D-061 Very small people, closed spaces and a pole in the middle; why the values stay under 99 % (Mark, 2026-12-22)
Mark: "make Tests with very small people, closed spaces and try putting an artificial pole (you put it on the middle of the
camera) with different sizes to make the objects disappear from time to time, make all the values over 99% and if you can't
tell me why and tell me all the ways that didn't work and that wouldn't work and why." And "No" to boxing and photographing
people and animals who stand still from the start.

**99 % is not reached.** Over all clips every value is better than in 0.9.8, with every pole and without; split by kind of clip,
three of nine are worse. The reasons, and everything that was tried, are below.

**New tests.**
- 8 new clips of 8 s (`testdata/small_indoor`, sources and licences in its ATTRIBUTION.md): very small people (5–30 px tall in
  the 240 px high work picture) at a bus stop, a roundabout and on a lawn; closed spaces: stairwell, corridor, gym, a mall twice.
- The pole (`Pole.kt`, `tools/bench/pole.py`): a grey post over the whole height in the middle of the picture, 3, 6, 12 and
  20 % of its width, painted on what the detector sees and on what the motion stage sees. All 14 clips run with every width.
- `FollowReferenceTest` holds the 6 street clips, 3 of the new ones, and those 3 behind the 12 % pole in CI.

**The judge was corrected first.** Reference objects whose link had jumped to somebody else were cut and re-joined by eye; an
object counts from ten frames after it visibly moved; and a box on a person who never moved now counts as **wrong** (Mark's
"No"), which it did not before. D-059's numbers cannot be compared with these; 0.9.8 was run again under the same rules.

**Measured** (%, 14 clips; the app's own order of its two detectors, a full-size pass taking two frames; before → now):

| Pole | A moving object has a box | It keeps its number | Boxes that are right |
|---|---|---|---|
| none | 75.7 → **90.1** | 81.6 → **91.4** | 86.2 → **86.5** |
| 3 % | 73.4 → **86.1** | 78.4 → **84.6** | 72.9 → **84.1** |
| 6 % | 74.6 → **84.4** | 81.9 → **89.9** | 72.2 → **87.9** |
| 12 % | 77.0 → **87.5** | 85.5 → **92.5** | 73.6 → **85.4** |
| 20 % | 74.0 → **86.8** | 86.4 → **91.3** | 76.4 → **87.3** |

Without a pole, by kind of clip (before → now): street 78.4 → 81.8, 90.9 → 90.2, 81.3 → 83.8; very small people 67.3 → 91.3,
72.3 → 92.9, 86.4 → 89.6; closed spaces 94.4 → 95.3, 91.0 → 89.2, **89.8 → 83.0** (worse: in one mall clip somebody who stands is
now found and boxed, 185 boxes, and clothes in a shop are taken for people, 148 boxes).

Boxes on nothing: 0.12 per frame. On 7 stretches kept out of all tuning, the reference of which was made with less detail:
objects found per frame 2.96 → 5.75, followed under one number 85 → 82 % of the time (108 → 184 objects), changes of number
46 → 166, boxes on nothing by that reference 0.09 → 0.64 per frame; of 48 of those picked at random, 45 are people, cars or a
dog the reference missed (by eye), so about 0.03 real ones per frame, as before (10–15 of 48, 0.02–0.03).

Photos (`CaptureReplayTest`, 105 runs on 5 clips, 640 detector alone; before → now): different objects 521 → 530; photos 646 →
601; on nothing 98 (15 %) → 43 (7 %); of somebody who never moved 55 → 35; the same object again 27 → 28 (5 %).

**What changed in the app:**
1. **The detector at the phone's own picture size** (`yolo26n_960x1280.tflite`, the same YOLO26n) by turns with the 640 px one.
   Somebody 10 px tall in the work picture is 20 px tall to the network at 640 px, 40 px at full size. Only on the GPU; if it takes over
   95 ms it pauses and is tried again later. Things over half the picture's height are found better at 640 px (82–83 % against
   55–62 % on coco128), so 640 runs every 2nd time while something big is near, else every 10th.
2. **What is fixed to the camera is learnt** (`AttachedMap`): the pole, handlebars, a finger. Its corners no longer bend the
   camera's motion (drift over 90 frames with the 6 % pole 10.7 → 1.6 px), it is no background to compare with, and a box it
   cuts is measured on its free part.
3. **Found again behind it** (`refind`): where the object should come out, from its way and size while nothing covered it.
4. **Half covered is not smaller:** a lost box keeps its size, and a sliver is not continued by something far smaller.
5. **Numbers swapped in a crossing are given back** by what the two look like (`swapLooks`).
6. **More ways to prove motion** for slow and tiny things: a steady small motion over 1 s, the box itself moving away, growing or
   shrinking; a bicycle that stays with a moving person moves too.
7. **And more proof where standing things fooled it:** from a travelling camera a person needs 0.35 px per frame (standing people
   reached 0.30) or twice the way; a box is compared with its place of at most 2.5 s ago (things 1.5 s), since the camera's
   error adds up; a car's box has to go where the picture inside it goes.

**Mistakes of mine found on the way:** the bench had tested the wrong output of the network (its training head; the app's file
uses the other); the full-size detector was switched off for the whole session by one slow stretch (in the app too, and in my
measurements whenever the computer was busy, which spoilt many of them: all were run again); boxes were compared over the
last 90 passes, which with the slower detector had become the whole clip; the score did not count boxes on standing people.

### Why not over 99 %
**A moving object has a box: 90.1 %.** Of the missing 9.9 %, by cause:
- 3.9 %: found, but it has not yet shown that it moves. Showing everything at once is no way out, tried: 94.0 %, still not 99,
  and the right boxes fall from 86.5 to 56.7 % (parked cars and standing people). This is the price of Mark's rule that
  what stands stays out. Hardest: the car a cyclist follows at its own speed, and cars that come straight at the camera.
- 2.4 %: found and lost again (covered by others, or the detector blinks for longer than it is safe to guess).
- 2.0 %: the detector sees something, but too weakly to start from (score under 0.5).
- 1.1 %: neither detector sees it (mostly people of 5–15 px).

**It keeps its number: 91.4 %.** With a perfect detector (the reference's own boxes) today's tracker reaches 99.1 %; so what
is missing are the detector's gaps: whoever is not seen for a while in a group comes back looking like the others.

**Boxes that are right: 86.5 %.** Wrong ones: on people who never moved 6.2 % (7 people; a quarter of these boxes came
with the number of somebody who had walked past them), on a piece of something 2.9 %, on background 3.2 % (clothes on a rack,
reflections in an escalator's glass), on parked cars 1.2 %. Even the perfect detector gets 91.8 %.

**The limit with a perfect detector** (same tracker, clips without a pole): 97.1 / 99.1 / 91.8 %. On the new clips alone
99.5 / 99.6 / 93.0 %. So 99 % of the first two is possible only with a detector that never misses, and that does not exist: the
far larger YOLO26x that makes the reference had to be corrected by hand itself.

### Tried, did not work
The figures are from the judge and the version of the moment each was tried: compare them only within a row.

| Tried | What happened |
|---|---|
| Showing everything as soon as it is found | has a box 90 → 94 %, right boxes 86 → 57 % |
| A bigger detector (YOLO26s, YOLO26m) at the rate it could run | no better than the small one at full rate; m every 4th frame: has a box 77.5 % |
| Sharper pictures for the detector (originals at 1280×960) | no gain: 76.7 against 75.9 %, number 88.7 against 90.9 % |
| The full-size detector every 3rd frame or slower | no better than the 640 px one on street and indoor clips |
| Both detectors strictly by turns | worse with tiny people than 640 px at every 10th pass |
| Starting from weaker detections (score 0.35, or after 2 sightings) | right boxes on the street 81 → 74 % |
| Weak detections only for what was seen just before (ByteTrack's own rule) | has a box 90.0 → 88.4 %, number 92.0 → 89.8 % |
| Matching by looks as well as by place, at any weight | more changes of number: people of 10–30 px look alike |
| Asking for a like look before finding somebody again, or allowing more room | fewer found, or the wrong one |
| Holding a box by its look when the detector blinks | nothing gained at any setting |
| Ignoring all motion while a box touches the pole | street clips with the 6 % pole 80 → 68 % |
| Proof only from boxes nothing touches | cars 80 → 63 % |
| Proof for cars from their way towards or away from the camera's heading | a parked car moves as much as a driving one (1.02 against 0.41 sizes) |
| Proof for cars from the ground at their wheels | the same: driving 0.13, parked 0.38 |
| Comparing a tiny box with the motion right beside it | the flow of a 5 px person spreads into what is beside them, in the same direction: the walkers would go |
| A larger step before a person's box counts as moved (2.5 px instead of 1.5) | tiny people 91.6 → 89.3 %; the standing ones stay |
| The same step seen twice in a row | 90.5 and 87.6 %; the standing ones stay |
| Own motion as well where a moving region is the proof | right boxes +3 points indoors, but 1–6 points fewer covered behind the pole |
| Resuming an old number as soon as something appears nearby | wrong people get it (D-057, D-058) |

### Would not work, and why
| Idea | Why not |
|---|---|
| Models larger than n at full size | s needs 3.7 times the work of n (22.8 against 6.1 GFLOPs, RESEARCH.md): 4–5 passes a second if n takes 60–70 ms, and at a quarter of the rate even m gained nothing |
| Cutting the picture into tiles | each tile is a pass of its own, at the cost of one. (This row first said "the same detail as the full-size pass": never tested, and wrong. Measured in D-062: an enlarged piece shows more, but costs too many looks at the whole picture) |
| Zooming in on tiny people all the time | the app sees through one lens at a time; everybody else would be out of the picture (it zooms for the photo) |
| Training a detector of our own | needs thousands of labelled pictures of this kind, and would still miss: YOLO26x, with 23 times the parameters, does |
| Remembering faces or clothes | at 5–30 px there are none; larger ones are used already (`swapLooks`) |
| Looking through the pole | what is behind the pole is not in the picture. Only guessing where somebody comes out is left (3) |
| Guessing longer while nobody is seen | boxes on nothing: people stop and turn behind things |
| Setting the thresholds for these 14 clips | the number would be over what the phone will do; the 7 unseen stretches are there to show that |
| Leaving the hard cases out of the count | 99 % on paper |

**Limits:** the reference is a larger detector corrected by one pair of eyes (mine). The clips are not from Mark's phone. A pass of
60–70 ms for the full-size detector on the phone is an estimate; if it is slower it switches itself off and the values are
those of the 640 px detector alone: 77.5 / 80.8 / 90.7 % (check H4).

## D-062 Finding as many moving objects as possible; the review of D-061 (Mark, 2026-12-22)
Mark: "Check for bugs, errors, or misconceptions, make sure it finds as many objects as it can (close to 95%) or at least the
ones you can locate". People and animals who never moved stay out (Mark's "No", D-061): a box on one still counts as wrong.

**Where it stands** (14 clips without a pole, 80 moving objects, 0.9.9 → 0.9.10 under the same corrected replay):

| | 0.9.9 | 0.9.10 |
|---|---|---|
| Moving objects that get a box at some time | 95.0 % (76 of 80) | 95.0 % (the same 76) |
| Moving objects that have it at least half of their time | 90.0 % | 91.2 % |
| Moments (every 3rd frame of every object) with a box | 90.1 % | 91.2 % |
| ... of the moments at which a detector locates the object (98.1 % of all) | 91.8 % | 93.0 % |

So 95 % is reached for "is it found at all", also before this version, and **not** for "has it a box at every moment": 91 %, or
93 % of what can be located.

**How sure is that?** The same recordings rounded differently (0.1 px) moved a street value by up to a point. Both versions were
therefore run four times with every detector box shifted at random by up to 0.1 px (mean, range):

| | Has a box | Keeps its number | Boxes that are right |
|---|---|---|---|
| all 14, 0.9.9 | 89.3 (89.0–89.6) | 92.1 (91.1–93.0) | 89.2 (88.8–89.5) |
| all 14, 0.9.10 | **90.7** (90.5–90.8) | **92.8** (92.5–93.0) | 89.1 (88.9–89.3) |
| street | 79.9 → **85.8** | 91.6 → 92.8 | 81.1 → **82.8** |
| very small people | 90.8 → 90.8 | 91.5 → 92.3 | 90.9 → 90.2 |
| closed spaces | 95.0 → 95.2 | 93.5 → 93.7 | 92.6 → 92.2 |

- The gain is in the street clips, and there mostly in two: walking along behind people (81 → 91 %) and a busy crossing (80 → 84 %).
  The others change by at most 1.4 points.
- Behind the pole (one run each): 12 % wide 85.8 → 86.6, number 87.5 → 86.4, right 83.2 → 83.8; 20 % wide 86.5 → 87.1, 89.3 → 88.9,
  86.1 → 85.6: about what chance does. One clip is clearly worse there: walking along behind people with the 12 % pole 86.5 → 80.8 %
  have a box (right boxes 84.6 → 95.0): a camera known to travel asks people for more proof, and the pole hides the motion.
- On the 7 stretches kept out of tuning **nothing measurable changed**: boxes on objects 9742 → 9697, on a piece 633 → 654, on
  background by their coarse reference 1144 → 1143 (the 12 tracks with the most of these, by eye: 11 on people the reference
  missed, 1 unclear). None of them is filmed walking along behind somebody at a steady distance.

**Bugs found and fixed (app):**
1. **A rule that never ran.** "A box whose object is no longer in the picture there is dropped at once" (D-061, `hideNcc`) asked
   the tracker for the object's look, which it only kept when another option was on. It always answered "unknown". Found because
   six sweep rows with different settings came out identical. Now it works, both ways (`lookAtMiss`): gone from the picture, the
   box goes at the first pass that misses it; still there (likeness 0.8), it stays up to 0.5 s instead of 0.2. In the test with
   10 missed frames: box on 10 of 10 while the person is still there, 0 when not (before 6 and 6).
2. **A person walking at the same speed as the camera** was not believed to move until the epipole or the step sensor had noticed
   the camera's travel, in the clip that shows it only after a second. `TravelSense` reads it from the picture: with a travelling camera
   45–81 % of the background still moves after the camera's motion is taken off, with a standing or turning one at most 27 %.
3. **A piece at the edge of a detector's crop counted as the whole object** (box too small, and as "looked for and not found" for
   what was half inside). Such boxes are dropped, and an object is only missed by a crop that held all of it.
4. **Crops for objects already followed** took the place of whole-picture passes and found nothing new: only moving regions
   without an object get one.
5. **Dropped frames made things faster:** motion was counted per picture pair, not per time; at half the frame rate a standing
   person's noise looked twice as fast. Now per 1/30 s.
6. **A detector that gives no answer** (does not load, or fails) counted as "looked, nothing there", and every object as missed.
   Now it is no look at all; the export counts them (`unanswered`).
7. Two proofs were too strict: with a steady camera a living thing needs 0.9 px / 0.15 of its size instead of 1.5 / 0.25 (rising
   back as the camera turns, whose error is 3 % of the way it turned), and a car in a queue may prove itself by growing 1.3 times.

**Errors in my own measuring (fixed):**
- The replay cut crops for a 320 px wide picture out of clips of 640 px and more, so a "crop" was nearly the whole picture; and the
  second model of a job cost no time. D-061's first row is therefore off: 0.9.9 without a pole is 89.6 / 90.4 / 89.4 %, not
  90.1 / 91.4 / 86.5; its rows with a pole and those of 0.9.8 were measured the same way.
- D-061 said tiles would give "the same detail as the full-size pass". Not tested then, and wrong: an enlarged crop finds 152 of the 297
  moments at which both whole-picture passes miss somebody. See the first row below.

### Tried, did not pay (has a box / number / right; the base of these runs was 89.5 / 90.4 / 89.3)
| Tried | What happened |
|---|---|
| A closer look: an enlarged crop where an object was just lost or is tiny | every crop takes the turn of a whole-picture pass: 92.7 → 90.8–91.7 % on the 3 clips it should help most; only after 2–3 misses 90.8–91.6 % |
| Showing people from 0.1 or 0.2 s after they are found, unproven | 89.8 / 88.0–89.3 / 86.8–87.3 |
| Weaker detections (0.3) may start an object | 91.3 / 89.0 / 86.4: 220 more boxes on people who stand |
| Less motion as proof everywhere (own motion of 0.16 or 0.13 px per frame instead of 0.2, the other limits in step) | 90.7 / 91.8 / 89.0 and 91.6 / 91.9 / 87.4 |
| The smaller box shift of 7. without its rise when the camera turns | 91.2 / 91.9 / 88.4 |
| Confirming after 2 sightings instead of 3 | 90.7 / 90.0 / 88.2 |
| Guessing on for 0.3 s instead of 0.2, whatever the picture shows | +0.3 / +0.4 / −0.5 |
| The picture check at a likeness of 0.65, or for 0.8 s | right boxes 89.5 and 89.8 against 90.0 |

Everything left buys boxes at about one wrong box for each right one. Mark asked for little noise, so it stops here.

### What is still missing
- **4 of 80 objects never get a box:** a person 6 px tall whom no detector ever sees (13 moments); a bicycle half hidden by booths, seen
  in 10 of 21 moments and never long enough; a vehicle and a person who are due for only 6 moments before the clip or their
  way ends.
- **The other 9 % of the moments:** found but not yet shown to move (about 4 %; the largest: the car a cyclist follows at its own speed, and
  tiny people whose track starts anew), short gaps after a loss, and what neither detector sees (2 %).

**Limits:** as in D-061: the reference is a larger detector corrected by one pair of eyes, the 14 clips are also those the rules were
chosen on, none is from Mark's phone, and the full-size detector's time on the phone is an estimate (H4).

## D-063 Colour instead of grey (Mark, 2026-12-22)
Mark: "And if you use RGB instead of grey?" Three parts of the app look at the picture, so there are three answers.

| Part | Today | With colour |
|---|---|---|
| Finding things (the detector) | already colour on the phone: while the detector runs, every frame comes with its colours. (A comment in `SurveyCamera` still said grey; corrected) | nothing to change |
| Seeing that something moves | grey | **no use.** 1,889 moments of moving objects against what is right beside them: median difference 51.5 levels in brightness, 6.5 in colour. Moments with hardly any difference in grey (under 12 levels) but one in colour: 0.05 %. It would triple the work of that stage |
| Knowing who is who (`BodyLook`) | grey | **better, built in** |

**Who is who.** 54,367 pairs of the reference: is somebody 10, 20, 40 or 60 frames later more like themselves than like somebody else
in that picture? Wrong in:

| Grey | Red, green, blue apart | Brightness + colour (Y, U, V) | Colour without brightness |
|---|---|---|---|
| 4.0 % | 3.0 % | **1.5 %** | 2.5 % |

So not RGB itself: the camera's own Y, U, V is the same picture with brightness and colour kept apart, and it needs no conversion. People
under 15 px: 3.7 → 1.3 %.

**What the app does with it:**
1. The looks used for giving back swapped numbers (D-061) have colour now.
2. Somebody not found for more than two looks is matched by colour as well as by place (`lostLook`).
3. Who comes out from behind something must look at least 0.9 alike in colour (`refindLook`).
4. At every change of lens or zoom the learned colours are forgotten (the grey looks stay): the white balance may differ. Measured: 3
   levels of shift do little harm (3.7 % no longer look like themselves, 2.0 % without), 6 levels would refuse 50 % and 10 levels 99 %.

**Measured** (14 clips, four runs with boxes shifted by up to 0.1 px; mean and range):

| | Grey (0.9.10) | Colour (0.9.11) |
|---|---|---|
| Keeps its number | 92.8 % (92.5–93.0) | **93.5 %** (93.3–93.7) |
| Changes of number | 42 (40–45) | **31.5** (28–35) |
| Boxes that are right | 89.1 % (88.9–89.3) | 89.3 % (88.9–89.5) |
| A moving object has a box | 90.7 % | 90.7 % |

- By kind of clip the number is kept: street 92.8 → 92.8, very small people 92.3 → 93.6, closed spaces 93.7 → 93.8. Most of it comes from one
  clip (a lawn with many people passing each other: 86 → 90 %) and a little from the stairwell; no clip got worse.
- Behind the pole (one run each) 6 / 12 / 20 % wide: 89.3 → 90.7, 87.9 → 89.1, 90.8 → 91.3; right boxes 85.3 → 86.9, 83.8 → 83.8, 85.6 → 85.5.
- It does not find more objects: what is missing there is proof of motion and the detector, not colour.
- Cost: 0.12 ms per frame on this computer; not measured on the phone.

**Tried, did not pay** (same four runs; number kept / changes / wrong boxes; grey 92.8 / 42 / 1057, chosen 93.5 / 31.5 / 1039):

| Tried | What happened |
|---|---|
| The same matching in grey | 92.8 / 41 / 1068: it really is the colour |
| By looks also for those seen just before | 92.7–93.0 %, up to 1086 wrong boxes |
| Weight 1.5 instead of 2 | 92.8 / 39.5 / 1057: too weak for the lawn clip |
| Weight 2.5 instead of 2 | 93.5 / 33.5 / 1136: more wrong boxes, on clothes in a shop |
| Refusing any match under 0.85, 0.9 or 0.94 | 93.4 / 93.4 / 91.8 % |
| 0.94 instead of 0.9 for who comes out from behind something | 93.2 %, wrong boxes 1053 |

**Limits:** the weight works in a narrow range (1.5 gives nearly nothing, 2.5 harms one clip) and was chosen on these same 14 clips; the
unseen stretches have no colour here, so the gain is not confirmed on footage the setting has not seen. Slow changes of white balance
without a change of lens are not corrected. In CI the clips are grey (their colour would add about 1–2 MB each), so CI proves the rules on
drawn pictures; the table is a local run (`tools/bench/chroma.py`). On the phone: check H6.

## D-064 A camera that does not move (Mark, 2026-12-22)
Mark: "Make the detector detect an object 99% of the time if the camera isn't moving and change box a maximum of 1 time, and follow it
99.9% of the time."

**How it is measured.** 14 stretches of 12 s from fixed cameras (MEVA), 78 moving objects, 13,789 moments in which one should have a box. Six stretches were for tuning, eight
are of other cameras and were first looked at when the settings stood. The reference is the far larger detector, checked by eye (D-059).
The pictures lie on their side, as the phone's sensor gives them. "Has a box": from ten frames after the object has visibly moved. "Followed":
it is under its usual number, from its first box on, as long as it can be seen.

| | Mark's goal | 0.9.11 | 0.9.12 |
|---|---|---|---|
| A moving object has a box | 99 % | 92.1 % | **96.9 %** |
| … of objects of at least 9 px (of 240; 65 of the 78) | 99 % | 94.3 % | **98.1 %** |
| … of at least 30 px (20) | 99 % | 95.1 % | **99.2 %** |
| Followed | 99.9 % | 89.1 % | **96.2 %** |
| … at least 9 px / at least 30 px | 99.9 % | 91.7 / 94.1 % | **97.7 / 98.9 %** |
| Most changes of number of one object | 1 | 4 | **2** |
| Objects with more than one change | 0 | 9 of 78 | 9 of 78 |
| Changes in all / those that last half a second or more | | 28 / 13 | **21 / 7** |
| Boxes on parked cars and the like | | 918 | **0** |
| Boxes that are right | | 83.8 % | **89.2 %** |

**So the goal is reached for the box of objects of 30 px and more, and not reached for the rest.** 52 of the 78 objects have a box ≥ 99 % of
the time (before: 34), 40 are followed ≥ 99.9 % (before: 25).

- Upright (the clips as filmed): box 92.6 → 96.8 %, followed 92.0 → 96.2 %, changes 26 → 17.
- The eight unseen stretches at the very first look: box 88.9 → 95.8 %, followed 83.0 → 94.7 %, changes 8 → 2. Two repairs came from looking
  at them (parked cars in one, a standing person in another); now 96.0 and 96.3 %.
- The 14 older clips, where the camera mostly moves (upright): box 90.8 → 92.0 %, number kept 93.7 → 94.3 %, right boxes 90.0 → 89.7 %.
  On their side: 89.2 → 91.0, 90.6 → 93.8, 87.7 → 88.5 %.
- Behind the pole, 6 / 12 / 20 %: box 84.8 / 86.6 / 87.1 → 87.3 / 89.0 / 87.0, number kept 90.7 / 89.1 / 91.3 → 93.2 / 90.6 / 92.9, right
  boxes 86.9 / 83.8 / 85.5 → 86.8 / 84.4 / 85.8 %.

**Two mistakes found on the way**
1. *The picture lies on its side.* The phone's sensor gives lying pictures. Rules such as "who is lower in the picture is in front", "is it as
   tall as before", and the colours of the upper and the lower half looked at them as if they were upright; every test clip was upright, so no
   test saw it. It was in 0.9.9, 0.9.10 and 0.9.11. `Up` now turns them, and the replays and one CI test run clips on their side.
2. *"The camera travels" while it stood.* When big people walk through the picture, the flow of the picture deceived the sense for travelling
   (D-062) in 4 of 14 stretches, for 35 to 109 frames.

**What was built**
1. *The empty scene* (`StillScene`). While the camera stands, the app learns what the place looks like without the things that move. Where
   something that moved is now, the picture differs from it, also when the detector misses it or when it has stopped: the box stays. Who
   comes in is shown after three looks. What was there from the start is part of the scene and stays without a box (Mark: "No"). It
   knows by itself that the camera stands, from the picture and not from the flow. It rests when the camera walks or zooms, or when something (a pole) is
   fixed to a camera that moves.
2. *Who is who by a network* (`WhoLook`, OSNet x0.25, 1 MB, on the phone like the others): up to six people per pass, 12 ms at most. It keeps
   the numbers of people who cross.
3. *Out from behind something:* who appears as a sliver first gets their old number back once they are whole.
4. *Parked things:* the detector's box jumps between neighbouring parked cars, which looked like a car driving. What is part of the scene
   does not move before it has left 30 % of its place.
5. *Somebody lost on the spot* who was part of the scene keeps the box while nothing changes there; the empty place they leave is not taken
   for them.

**Why not 99 and 99.9 %.** 435 of the 13,789 moments are left without a box (0.9.11: 1,086). In 129 of them the detector finds nothing there, in
195 only something weak (score under 0.35), in 111 it finds the object. By cause:

| Cause | Moments |
|---|---|
| One clip with very small people (6–9 px high, so 2–3 px wide) | 177: in 153 of them the detector finds nothing or something weak |
| The object's box is somewhere else: it went with somebody close by, or stayed behind | 91 |
| The box is there, but covers it badly (somebody half hidden, or two people in one box) | 84 |
| Its place is known, but the box is not drawn, because nothing shows that it is still there | 44 |
| Seen, but not yet proven to move | 21 |
| Not tracked at all / its box counted for somebody else | 13 / 5 |

- The last 2–3 % would need another detector, or more pixels on the object. Every look already uses the whole picture at full size by turns; more
  pixels mean the camera's zoom, which shows less of the scene.
- 99.9 % of 13,789 leaves 13 moments. One swap of two people for half a second is 15. The network answers "is this the same person?" rightly in
  97 % of the questions in `models/validate_models.py`, with people it can see well; people of 10 px show less.
- Showing newcomers sooner would win some of the 21 moments and bring back noise, which Mark does not want.

**Tried, did not work**

| Tried | What happened |
|---|---|
| Only other settings of the old rules (holding longer, bridging longer gaps) | not enough: without knowing the empty scene the box stays on empty places, too |
| Zoomed looks of the detector at small people | help only the tiniest |
| The larger detector YOLO26s | no better |
| Starting new objects from weaker detections (0.10) | too much noise |
| Drawing hidden people longer | noise |
| Taking a box away at once when its place looks like the empty scene | no gain |
| Refusing the detector's boxes where the picture is like the empty scene | no gain |
| A limit for how fast somebody can walk | no gain |
| The flow of what is in front, to move hidden people along | no gain |
| Weak detections (0.1, 0.2) used more freely, or with a looser overlap | no gain |
| The network's likeness taken as it is | worse than comparing it with how alike somebody usually looks to themselves |
| "This is a stranger" after unlike looks | no gain |
| The network for 8 people per pass, or with other weights | no gain |
| Comparing every new object with the lost ones for its first half second | in a crowd it takes other people's numbers (number kept on the older clips 94.3 → 92.9 %); only slivers are compared again |
| What stood there since the start may move after 20 % of its place instead of 30 % | parked cars get boxes again (38 moments, turned 69; with 30 %: 0) |

**Limits**
- People who sit or stand and move their arms (eating, talking) get a box. They move without going anywhere; 0.9.11 did that, too (987 of the
  1,364 boxes on "standing" people are in one clip, on three people who sit on a wall). **Mark, 2026-12-23: "Yes, they get a box"**, so this is
  wanted, not noise. The tables still count these boxes as wrong ("standing"), so the share of right boxes is a little too low there.
- There are more boxes on the background and on parts of things than in 0.9.11 (362 + 326 against 290 + 168 in 14 stretches), and none on parked
  things (0 against 918).
- The clips are security cameras in daylight, 1280×960, 30 pictures a second. A phone that lies on a table is like that; one held still in the
  hand is close to it (the scene follows the picture by up to 24 px), but that is not measured on real footage.
- The gains depend on the network answering in time. On the phone its speed is not measured (check H7). Without it, people crossing on a
  staircase swap more easily than before (number kept in that clip, in grey: 91 % with it, 73 % without it, 0.9.11 89 %).
- The network's training pictures (MSMT17) are for research; fine for a private app, to be looked at again before giving it to others.

## D-065 The screens made for use, the technical part one tap away (Mark, 2026-12-23)
Mark: "Make the user experience better".

**What was wrong** (0.9.12): about 25 lines of measurements and 16 equal buttons lay over the camera picture; the main thing ("Auto off") was one
of the 16; nothing said in words what the app was doing; the last photo was not shown; the gallery could not show a photo large; opening
the gallery or the settings silently switched auto-capture off; names of objects at the right edge ran out of the picture; no app icon.

**What was built**
- *Camera screen* (`SurveyPanels.kt`): status in plain words on top (`SurveyText`: what is broken first, then what is going on), the whole 4:3
  picture, one main button (`Start photos` / `Stop photos`), the last photo (opens the photos), `Tools`, settings. On a tall phone nothing lies
  on the picture.
- *Everyday overlay*: box, name and number, distance ± σ, ▲/▼, ✓. White: followed; orange: being photographed; green: photographed. Names
  stay inside the picture and move out of each other's way.
- *Technical view* (Tools or Settings, kept): the old HUD lines, mask, flow arrows, velocity vectors, predicted paths (MASTER_PROMPT Phases 1, 2,
  4, 9), each with its switch as before. Off by default. While it is off the HUD lines are not even made.
- *Tools sheet*: every other old button, under its old name, so that DEVICE_CHECKS still holds.
- *Photos stay on* while the photos or settings are open (`MainActivity.auto`). After a fresh start they are off, as decided in D-049.
- *Photos screen*: grid by day, one kind only, hold to choose several; a photo large with swipe, pinch and double-tap, close-up or whole
  picture, facts, share, delete (asks first).
- *Settings*: grouped by question, in plain words; reset (asks first). Same stored values; `technicalView` is new.
- *Theme*: neutral greys and one orange, dark and light (the camera screen is always dark); contrast ≥ 4.5 checked by a test. App icon.

**Decided against**
- A sound or vibration for each photo: vibration would shake the phone while the next photo is being taken.
- Colours from the phone's wallpaper: the box colours have a meaning and must not depend on it.
- An icon library: a dozen icons are drawn in `Icons.kt`.
- Starting photos by itself: D-049 stands (it takes over the zoom).

**Limits**: seen only as pictures drawn on the JVM (`ScreensTest`, `MOTIONSCOUT_SCREENS=<dir>` writes them), not on the phone: check U10.

## D-066 A zoom for a photo keeps the others' boxes and numbers (Mark, 2026-12-23)
Mark: "Make sure when the picture is taken and it does a zoom it doesn't loose the boxes of the others".

**Measured first** (`ZoomOthersTest`, new). Ten public clips with a hand-checked reference; the picture is enlarged about its middle as for a photo
(4× for 45 frames, 2.4× for 30, 1.6× for 30), with 3, 0 and 10 frames missing at each switch and another lens in the metadata. Counted: everybody who
moves and had a box just before. "Box": IoU ≥ 0.4 with the reference. 150 cases (113 in the two still-camera clips of a square, 37 in the eight others).

| Frames after the first one back | 0.9.13: box / same number | 0.9.14 | the same moments without a zoom |
|---|---|---|---|
| +1 (0.03 s) | 15 / 15 % | **77 / 71 %** | 99 / 97 % |
| +5 (0.2 s) | 77 / 69 % | **89 / 83 %** | 99 / 97 % |
| +10 (0.3 s) | 87 / 77 % | **94 / 86 %** | 99 / 96 % |
| +20 (0.7 s) | 92 / 81 % | **98 / 87 %** | 99 / 96 % |
| those still inside the zoomed picture, during it | 88 / 88 % | **95 / 95 %** | 95 / 95 % |
| boxes on nothing in the first half second | 51 of 2,363 (2.2 %) | 102 of 3,136 (3.3 %) | 17 of 3,179 (0.5 %) |

**Why they were lost:** the time out of the zoomed view counted as time lost, so they came back faded, without a box, or were deleted. Vehicles were
no longer "moving" after 0.4 s. What was learned of the scene and of everybody's colours was thrown away at each lens change. Something cut in two by
the edge of the zoomed picture shrank to the part that was seen. A camera pause over 0.45 s forgot everybody.

**What was built**
- *Put aside* (`ObjectTracker.putAside`, `TrackOut.away`): with less than 70 % of its box in the zoomed picture a track is not lost and does not age.
  It goes on by its average way of the last seconds (its last moment's speed is far off after 1.5 s) and keeps its size. At most 180 frames in a row.
- *Cut boxes* (`cutByView`): a detection cut by the picture's edge belongs to the track whose box, cut the same way, it overlaps; the size is kept, or grows with
  the side that is seen whole. It starts no new object.
- *First frame back* (`ObjectFollower.back`): each one put aside is looked for by its look (NCC ≥ 0.6) within 0.7 of its size, since the detector's answer
  comes a few frames later. On the two still-camera clips that raised the boxes at +1 from 64 to 76 % and from 67 to 89 %.
- *The scene and the colours* of the survey view are kept for afterwards (`StillScene` for at most 300 frames of zoom).
- *Pauses of the camera* (> 0.15 s without a picture) do not count as time lost, and are bridged up to 0.95 s (`maxBridgeGapNs`, was 0.45 s; the tracker's
  `maxGapS` 1.0 s, was 0.5 s), also on the same lens. This replaces the 450 ms of D-049. Two clips, 0.7 s missing at each switch: 0.7 s after the zoom
  100 % and 89 % have their box, 94 % and 89 % their number (in a like test with the old limit: nobody).
- *On the screen*: while zoomed in, an arrow with name and number at the picture's edge shows where each of the others is (green ✓: photographed).

**Tried and dropped**
| What | Result |
|---|---|
| Looking for them further away on the first frame back (1.2 sizes) | takes the neighbour: +1 72 → 67 % (still), 89 → 81 % (far) |
| Letting what differs from the known scene pull the box | the same: 89 → 63–78 % (far) |
| Showing a box faintly where nothing looks like the person | 4–10 doubtful boxes fewer, but 4–5 % of the right ones too |
| Ignoring what is less than half visible, instead of a fifth | inside the zoomed picture 95 → 93 %, numbers 95 → 89 % |

**Limits**
- Out of the picture nobody is seen: whoever stops, turns or speeds up meanwhile is not where the app expects them. That is what is missing at +1.
  Two lenses at once (D-019) would let the app keep seeing them; it needs a phone test with full-size stills first, and stays open.
- Vehicles and people close by, filmed from a moving bike or on foot, are few in the test (3–12 cases a clip) and worse: one car right beside a cyclist's
  camera, whose box fills half the picture, never gets its old number back (red_light_cyclist, 0 of 3; without a zoom it keeps it).
- The zoom is simulated by enlarging the picture. The real gap at a lens change, the change of colours between lenses and the shift between them
  are not in it: check C11.
