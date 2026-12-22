# RESEARCH — technologies, versions, sources

Checked on 2026-12-18. "Verified" means checked against the artifact itself (Maven/PyPI metadata,
the published AAR/JAR inspected with `javap`, or the model actually exported and run here), not
only against a web page. Anything not verified is marked **UNVERIFIED**.

## Build toolchain

| Item | Version / coordinates | Licence | Verified how | Source |
|---|---|---|---|---|
| Android Gradle Plugin | `com.android.application` **9.5.3** | Apache-2.0 | Google Maven metadata (latest stable); compat table: Gradle ≥ 9.6.0, JDK 17, max API 37, built-in Kotlin | https://developer.android.com/build/releases/agp-9-5-0-release-notes |
| Gradle wrapper | **9.6.1** (distribution SHA-256 pinned in `gradle-wrapper.properties`) | Apache-2.0 | services.gradle.org version list + .sha256 | https://services.gradle.org/versions/all |
| Kotlin (KGP / compiler) | **2.5.0** (via `org.jetbrains.kotlin.plugin.compose` / `.serialization`) | Apache-2.0 | Maven Central; build log shows `kotlin-compiler-embeddable 2.5.0` | https://developer.android.com/build/migrate-to-built-in-kotlin |
| Compose BOM | `androidx.compose:compose-bom:2026.12.00` | Apache-2.0 | Google Maven; its AAR metadata **requires compileSdk ≥ 37.1** (found by `checkAarMetadata`) | https://developer.android.com/jetpack/compose/bom |
| compileSdk / targetSdk / minSdk | 37.1 / 36 / 34 | — | SDK repository listing (`platforms;android-37.1`) | https://dl.google.com/android/repository/repository2-3.xml |
| kotlinx-serialization-json | **1.13.0** | Apache-2.0 | Maven Central | https://github.com/Kotlin/kotlinx.serialization |

How we use it: AGP 9 compiles Kotlin itself (no `kotlin-android` plugin); the declared compose and
serialization plugins put KGP 2.5.0 on the classpath (AGP 9.5's own default KGP is 2.2.10).

## Camera

### CameraX + Camera2Interop
- **Coordinates:** `androidx.camera:camera-core|camera-camera2|camera-lifecycle:1.7.0` (latest stable; 1.8.0-alpha01 exists). Apache-2.0.
- **Verified APIs (javap on the 1.7.0 AARs):** `CameraControl.setZoomRatio(float)`, `CameraInfo.getZoomState()` (min/max ratio),
  `CameraInfo.getIntrinsicZoomRatio()`, `CameraInfo.getPhysicalCameraInfos()`, `CameraSelector.Builder.setPhysicalCameraId()`,
  `Camera2Interop.Extender.setPhysicalCameraId()/setSessionCaptureCallback()/setCaptureRequestOption()`, and the Kotlin
  extension `CameraInfo.cameraId` / `.cameraCharacteristics` in `Camera2InteropEx` (`Camera2CameraInfo` is deprecated in 1.7).
- **Docs:** zoom: https://developer.android.com/media/camera/camerax/configuration (setZoomRatio must be within ZoomState min..max).
- **How we'll use it:** Preview + ImageAnalysis + ImageCapture; `setZoomRatio()` for lens changes on the logical camera
  (CameraX maps it to `CONTROL_ZOOM_RATIO` on API 30+); the session capture callback reads per-frame metadata.

### Camera2 multi-camera
- Platform API (no artifact). Keys: `CONTROL_ZOOM_RATIO` / `CONTROL_ZOOM_RATIO_RANGE` (API 30),
  `LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID` (API 29), `OutputConfiguration.setPhysicalCameraId()` (API 28),
  `CameraManager.getConcurrentCameraIds()` (API 30), `SCALER_STREAM_CONFIGURATION_MAP_MAXIMUM_RESOLUTION` and
  `SENSOR_PIXEL_MODE` (API 31) for 50 MP "maximum resolution" streams.
- **Docs:** https://developer.android.com/media/camera/camera2/multi-camera (physical streams via
  `OutputConfiguration.setPhysicalCameraId`), https://developer.android.com/reference/android/hardware/camera2/CaptureRequest#CONTROL_ZOOM_RATIO,
  https://developer.android.com/reference/android/hardware/camera2/CaptureResult#LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID
- **How we'll use it:** the Phase 0 probe uses raw Camera2 for exact per-frame metadata and timing; it is also the fallback
  if CameraX does not expose the full zoom range. Physical ids are only those returned by `getPhysicalCameraIds()`.

### Device facts — confirmed by Mark's probe (docs/proof/phase0_probe.json)
| Lens (physical id) | Public spec | Probe result (public Camera2 API) |
|---|---|---|
| Main (`2`) | 50 MP, 24 mm eq., f/1.6, 1/1.55", OIS | f=5.85 mm, f/1.6, sensor 8.26×6.19 mm, **4096×3072 max**, OIS, hFOV 70.4°, min focus 0.1 m, intrinsics published |
| Telephoto (`4`) | 50 MP, 60 mm eq. (2.5×), f/2.0, OIS | f=9.0 mm, f/2.0, 5.24×3.93 mm, **4096×3072 max**, OIS, hFOV 32.5° (≈2.42× → 58 mm eq.), min focus 0.1 m, no intrinsics |
| Ultrawide (`3`) | 32 MP, 15 mm eq., 120°, f/2.2 | f=1.86 mm, f/2.2, 4.20×3.15 mm, **3280×2464 max**, no OIS, hFOV 96.9° (0.625×), fixed focus |
| Logical back (`0`) | — | LOGICAL_MULTI_CAMERA, LEVEL_3, zoom 0.6–10.0; auto lens switch at 1.0× and 2.4× (down: 2.3×, 0.95×); REALTIME timestamps |
| Third-party access | unknown on HyperOS | **all three lenses reachable** via `CONTROL_ZOOM_RATIO` and via physical streams; 50 MP modes **not** exposed |

## Optical flow & geometry — OpenCV
- **Coordinates:** `org.opencv:opencv:4.13.0` (Maven Central; AAR with `jni/arm64-v8a/libopencv_java4.so`, 24 MB). Apache-2.0 (POM).
- **Verified (javap on the AAR):** `org.opencv.video.DISOpticalFlow.create(PRESET_ULTRAFAST|FAST|MEDIUM)` + `calc()`,
  `org.opencv.video.Video.calcOpticalFlowPyrLK(...)`, `org.opencv.calib3d.Calib3d.findHomography(..., RANSAC, ...)`,
  `Imgproc.goodFeaturesToTrack`, `Imgproc.connectedComponentsWithStats`, `OpenCVLoader.initLocal()`.
- 5.1.0 also exists; there `findHomography` moved to `org.opencv.geometry.Geometry` (and `calib3d` → `calib`). See D-013.
- All shipped native libs (OpenCV, LiteRT) have 16 KB-aligned LOAD segments (`readelf`: 0x4000).
- **Docs:** https://opencv.org/ , https://central.sonatype.com/artifact/org.opencv/opencv ,
  https://docs.opencv.org/4.x/de/d4f/classcv_1_1DISOpticalFlow.html
- **How we'll use it:** LK on a feature grid + RANSAC homography = camera ego-motion; DIS ULTRAFAST on a ~320 px frame,
  warped by the homography, = residual (independent) motion. The on-device probe checks both on a synthetic shift.

## Inference — LiteRT
- **Coordinates:** `com.google.ai.edge.litert:litert:2.5.0` + `com.google.ai.edge.litert:litert-gpu:2.5.0` (Google Maven). Apache-2.0 (POM).
  `litert` pulls `litert-api` (Kotlin API + `liblitert_jni.so`); `litert-gpu` bundles `libLiteRtClGlAccelerator.so`.
- **Verified API (javap):** `CompiledModel.create(AssetManager, path, CompiledModel.Options(Accelerator.GPU|CPU|NPU), Environment)`,
  `Options.disableAutoFallbackToCpu()`, `createInputBuffers()/createOutputBuffers()`, `run(in, out)`,
  `isFullyAccelerated()`, `getLastNativeInferenceDurationNanoseconds()`, `TensorBuffer.writeFloat/readFloat`,
  `Environment.getAvailableAccelerators()`. The legacy `org.tensorflow.lite.Interpreter` is still in the AAR.
- **Docs:** https://ai.google.dev/edge/litert/android (CompiledModel quick start), https://ai.google.dev/edge/litert/next/gpu
  (add `litert-gpu`; GPU runs FP32 models in FP16 by default per Ultralytics' LiteRT page).
- **Manifest:** apps targeting API 31+ must declare vendor native libs they load:
  `<uses-native-library android:name="libOpenCL.so" android:required="false"/>` —
  https://developer.android.com/guide/topics/manifest/uses-native-library-element
- **Qualcomm NPU status:** LiteRT supports Qualcomm AI Engine Direct (QNN) through CompiledModel, AOT or on-device
  compilation; **Snapdragon 8 Elite (SM8750) is on the supported-SoC list**; needs Qualcomm runtime libraries
  (delivered as Play feature modules / fetch script) — https://ai.google.dev/edge/litert/next/qualcomm ,
  https://ai.google.dev/edge/litert/next/npu . Not used in Phase 0 (see D-006).
- **How we'll use it:** CompiledModel on GPU, CPU as fallback; the probe benchmarks both (50 runs, median, p90)
  and checks GPU/CPU detections against the Python result for the same image.

## Detection — Ultralytics YOLO26n (LiteRT)
- **Package:** `ultralytics==8.4.247` (PyPI), **AGPL-3.0** (also written into the model metadata). Export extras:
  `pip install "ultralytics[export-litert]"` → `litert-torch 0.11.1`, `ai-edge-litert 2.4.1`, `torch 2.14.1+cpu`.
- **Export (done here, Linux x86-64):** `YOLO("yolo26n.pt").export(format="litert", nms=False)` → `yolo26n.tflite` 9.9 MB;
  `quantize="w8a32"` → 2.8 MB. Input `(1,3,640,640)` float32 RGB **NCHW** 0..1; output `(1,1000,6)` rows
  `x1,y1,x2,y2,score,class` in input pixels (NMS-free head). Class names in an appended `metadata.json`.
- **Docs:** https://docs.ultralytics.com/integrations/litert (format="tflite" is now a deprecated alias of "litert").
- **Validation:** `models/validate_models.py` runs the committed files with `ai-edge-litert` on 5 COCO images; CI job green.
- **How we'll use it:** primary detector for the COCO classes in the brief (person, car, bicycle, motorcycle, bus, truck,
  dog, cat, bird, airplane, boat, horse…), run on crops/regions flagged by the motion stage.
- **Licence note:** AGPL-3.0 — fine for a personal, non-distributed app whose source is this repo; matters if ever distributed.

## Open vocabulary — YOLOE-26
- **Checkpoint:** `yoloe-26n-seg.pt` (text/visual prompt; `-pf` variants are prompt-free and reject `set_classes`).
  `set_classes([...])` downloads `mobileclip2_b.ts` (242 MB) **only at export time**; classes are baked into the exported weights.
- **Export (done here):** `YOLOE(...).set_classes(["drone","helicopter","fish","trailer","floating plant"]); export(format="litert", nms=False)`
  → 11.2 MB, outputs `(1,1000,38)` (box, score, class, 32 mask coeffs) + `(1,32,160,160)` mask prototypes.
- **Finding:** with a broad 20-word vocabulary YOLOE-26n mislabelled a COCO dog as "cat" (0.77) and an elephant as "horse";
  identical in PyTorch, so it's the model not the export. YOLOE-26s did not fix the dog. → D-007.
- **Docs:** https://docs.ultralytics.com/models/yoloe , paper https://arxiv.org/abs/2602.00168 (YOLOE-26).

## Scene context (sky / water / ground)
- **Option A (chosen to evaluate):** Ultralytics YOLO26 semantic segmentation pretrained on ADE20K (`yolo26n-sem` ADE20K
  checkpoint; docs report ~38.8 mIoU for nano at 640). ADE20K ids from `ultralytics/cfg/datasets/ade20k.yaml` (8.4.247):
  building 1, **sky 2**, tree 4, road 6, grass 9, earth 13, mountain 16, **water 21**, field 29, **sea 26**, sand 46,
  **river 60**, **lake 128**. LiteRT export supports the semantic task; output is per-class scores `(1,150,H,W)`
  (argmax is ours) — large, so run small and slow (~1 Hz). **Not exported or measured yet.**
  https://docs.ultralytics.com/tasks/semantic , https://docs.ultralytics.com/datasets/semantic/ade20k
- **Option B:** YOLOE prompts "sky"/"water" (instance masks via the 160×160 prototypes).
- **Option C (fallback):** heuristic — colour + image position + low texture + gyro horizon.

## Re-ID / appearance embedding
- **Candidate:** MediaPipe Image Embedder `mobilenet_v3_small.tflite` (MobileNet-V3 small, ImageNet, 224×224, float32,
  1024-D; Pixel 6 benchmark 3.94 ms CPU). URL reachable:
  https://storage.googleapis.com/mediapipe-models/image_embedder/mobilenet_v3_small/float32/latest/mobilenet_v3_small.tflite —
  docs https://ai.google.dev/edge/mediapipe/solutions/vision/image_embedder . Licence first UNVERIFIED (the page does not
  state it); **verified 2026-12-21: Apache-2.0** (Phase 7, below). Shipped since Phase 7 (D-050).
- **Alternative:** OSNet (torchreid, MIT) — persons only; or the YOLO26n-cls backbone features (AGPL, same as detector).
- **How we'll use it:** one embedding per track crop; cosine similarity + class + spatio-temporal gate for "already captured?".

## Tracking
- **OC-SORT:** Cao et al., "Observation-Centric SORT", arXiv https://arxiv.org/abs/2203.14360 ; code https://github.com/noahcao/OC_SORT
  (README states MIT for OC-SORT, filterpy and ByteTrack).
- **ByteTrack:** Zhang et al., arXiv https://arxiv.org/abs/2110.06864 ; code https://github.com/ifzhang/ByteTrack .
  Licence taken from OC-SORT's README (MIT); ByteTrack's own LICENSE file **UNVERIFIED** (github.com pages are blocked
  from the build sandbox). We re-implement from the papers in Kotlin; no code is copied.
- **How we'll use it:** Kalman box tracker with state (cx, cy, scale, aspect + velocities, incl. scale velocity); predicted
  boxes are warped by the ego-motion homography before association; ByteTrack's two-stage (high/low score) association;
  OC-SORT's observation-centric re-update after occlusion.

## Tracking additions (checked 2026-12-19, D-042)
Applied now to the motion boxes (no detector yet). Checked from the abstracts and arXiv/venue pages, not the full papers.
- **SORT:** Bewley, Ge, Ott, Ramos, Upcroft, "Simple Online and Realtime Tracking", ICIP 2016, arXiv
  https://arxiv.org/abs/1602.00763 . Kalman filter in image space plus frame-to-frame Hungarian assignment on box overlap.
- **Hungarian method:** H. W. Kuhn, "The Hungarian method for the assignment problem", Naval Research Logistics Quarterly
  2(1–2):83–97, 1955 (https://ideas.repec.org/a/wly/navlog/v2y1955i1-2p83-97.html); Munkres' 1957 variant (NIST DADS:
  https://xlinux.nist.gov/dads/HTML/munkresAssignment.html). D-042 uses the potentials form, O(n²·m), on at most a few
  dozen blobs and tracks. Greedy best-first did as well or better on our scenes, so it is off; kept for Phase 3.
- **ByteTrack** (above; ECCV 2022, https://www.ecva.net/papers/eccv_2022/papers_ECCV/papers/136820001.pdf): unmatched
  tracks get a second chance against low-score detections, which are never used to start tracks. D-042 tried the motion
  analogue ("weak blobs": change blobs the engine would drop beside a flow object); it made duplicate boxes on Mark's
  clips, so it is off.
- **OC-SORT** (above; CVPR 2023): observation-centric re-update. After a track is re-found, its state is re-estimated
  from the last real observation and the new one, not from the drifted prediction. D-042 measures a blob's own motion after
  a gap from its last sighting.
- **BoT-SORT:** Aharon, Orfaig, Bobrovsky, arXiv https://arxiv.org/abs/2206.14651 . Camera-motion compensation of the
  Kalman state from image registration. MotionScout already moves every prediction with the ego-motion homography (D-035).
- **M-of-N confirmation:** a tentative track is confirmed once it has at least M detections in its last N updates
  (MathWorks radarTracker documentation: https://www.mathworks.com/help/radar/ref/radartracker-system-object.html , and
  multiObjectTracker: https://www.mathworks.com/help/driving/ref/multiobjecttracker.html); and a confirmed track is
  deleted when it was not assigned P times in its last Q updates. D-042 uses the deletion rule (seen in ≥ 50 % of the
  last 20 frames). Gaps before confirmation were tried and are off (they let tremor noise gather sightings).

## Phase 4 tracking (checked 2026-12-20, D-046)
- **OC-SORT reference code** (read, not copied; re-implemented in Kotlin):
  https://raw.githubusercontent.com/noahcao/OC_SORT/master/trackers/ocsort_tracker/ocsort.py and
  https://raw.githubusercontent.com/noahcao/OC_SORT/master/trackers/ocsort_tracker/kalmanfilter.py .
  `OCSort.__init__(det_thresh, max_age=30, min_hits=3, iou_threshold=0.3, delta_t=3, asso_func="iou", inertia=0.2,
  use_byte=False)`; `KalmanBoxTracker` has `dim_x=7, dim_z=4`, state [x, y, s, r, vx, vy, vs] (s = area, r = aspect).
  ORU is `unfreeze`: after a gap it interpolates linearly between the last two real observations and runs
  update/predict along the gap. OCR matches the detections still unmatched against `last_boxes` of the unmatched tracks,
  by IoU at the same 0.3 threshold. Licence: https://raw.githubusercontent.com/noahcao/OC_SORT/master/LICENSE , MIT,
  "Copyright (c) 2021 Yifu Zhang" (README: https://raw.githubusercontent.com/noahcao/OC_SORT/master/README.md).
- **OC-SORT paper:** Cao et al., arXiv https://arxiv.org/abs/2203.14360 (CVPR 2023): state
  [u, v, s, r, u̇, v̇, ṡ]; association cost C_IoU + λ·C_v (the velocity-direction term, OCM).
- **IMM:** H. A. P. Blom, Y. Bar-Shalom, "The interacting multiple model algorithm for systems with Markovian switching
  coefficients", IEEE Trans. Automatic Control 33(8):780–783, Aug. 1988, DOI https://doi.org/10.1109/9.1299 . The
  citation was checked in search results and reference lists, not in the paper itself.
- **Manoeuvre models:** X. R. Li, V. P. Jilkov, "Survey of maneuvering target tracking. Part I: Dynamic models", IEEE
  Trans. Aerospace and Electronic Systems 39(4):1333–1364, 2003, DOI https://doi.org/10.1109/TAES.2003.1261132 (checked
  the same way). It covers the coordinated-turn model.
- **Coordinated turn:** G. W. Pulford, "A Survey of Manoeuvring Target Tracking Methods", arXiv
  https://arxiv.org/abs/1503.07828 (2015), eq. 11: the velocity turns at a constant rate ω (ẍ₁ = −ω ẋ₂, ẍ₂ = ω ẋ₁). The
  discrete step the app uses (sin ωT/ω, (1 − cos ωT)/ω terms) is the exact solution of that equation. It was derived
  here, not quoted, and checked against RK4 to 10⁻⁶ in `MotionFiltersTest`.
- **Time to contact from scale:** for an object of fixed size, image size s ∝ 1/Z, so Ż/Z = −ṡ/s and τ = s/ṡ (as the
  Phase 4 prompt states). This is a standard result; the app measures ṡ/s directly as the rate of ln s.

## Phase 5 distance (checked 2026-12-20, D-048)
Quotes marked "verbatim" were returned word for word by the fetch; "summary" ones came from the fetch tool's summary of a
part of the page it shortened, so their wording is not checked against the page.
- **Intrinsics:** https://developer.android.com/reference/android/hardware/camera2/CameraCharacteristics
  (LENS_INTRINSIC_CALIBRATION). Summary: in "the `android.sensor.info.preCorrectionActiveArraySize` system, where `(0,0)`
  is the top-left of the preCorrectionActiveArraySize rectangle", and "the center of pixel `(x,y)` is located at coordinate
  `(x + 0.5, y + 0.5)`". So the app subtracts 0.5 for pixel-index coordinates. On this phone the pre-correction array is
  the whole pixel array (probe), and the tele publishes all zeros (so the nominal f / sensor width is used).
- **Zoom ratio:** https://developer.android.com/reference/android/hardware/camera2/CaptureRequest (CONTROL_ZOOM_RATIO),
  verbatim: "Case #1: 4:3 crop region with 2.0x zoom ratio" … "Zoomed field of view: 1/4 of original field of view"
  (area: half the width), and "If the application doesn't explicitly set `android.control.zoomRatio`, its value defaults
  to 1.0." The page does not use the words "1.0× field of view"; the ratio is relative to the unzoomed view.
- **Focus distance calibration:** https://developer.android.com/reference/android/hardware/camera2/CameraMetadata ,
  verbatim: UNCALIBRATED "The lens focus distance is not accurate, and the units used for `android.lens.focusDistance` do
  not correspond to any physical units."; APPROXIMATE "The lens focus distance is measured in diopters."; CALIBRATED "The
  lens focus distance is measured in diopters, and is calibrated." The app uses focus only for the last two (all three
  back lenses report APPROXIMATE).
- **Focus distance:** https://developer.android.com/reference/android/hardware/camera2/CaptureRequest
  (LENS_FOCUS_DISTANCE), verbatim: "Desired distance to plane of sharpest focus, measured from frontmost surface of the
  lens.", "A value of `0.0f` means infinity focus."; units: see the calibration above. Minimum focus distance
  (CameraCharacteristics, summary): "If the lens is fixed-focus, this will be 0." (the ultrawide). Hyperfocal distance
  (summary): "Hyperfocal distance for this lens.", in the same units; no further definition.
- **AF state:** https://developer.android.com/reference/android/hardware/camera2/CameraMetadata , verbatim:
  FOCUSED_LOCKED "AF believes it is focused correctly and has locked focus."; PASSIVE_FOCUSED "AF currently believes it is
  in focus, but may restart scanning at any time."; NOT_FOCUSED_LOCKED "AF has failed to focus successfully and has
  locked focus." The values (2, 4, 5) are pinned against the SDK's own constants in `DistanceTest.afStateConstantsMatchTheSdk`.
- **CameraX focus:** https://developer.android.com/reference/androidx/camera/core/FocusMeteringAction and
  https://developer.android.com/reference/androidx/camera/core/FocusMeteringAction.Builder , verbatim: "By default, the
  auto-cancel duration is 5 seconds." (the app sets 3 s); FLAG_AF: "In the locking mode (see `setLockingMode`), it
  indicates that an autofocus scan is triggered and focus is locked, if the action has AF points and the camera supports
  it."; "Use `isFocusSuccessful` to check whether focus is locked."
  https://developer.android.com/reference/androidx/camera/core/CameraControl (startFocusAndMetering), verbatim: "Only one
  `FocusMeteringAction` is allowed to run at a time. If multiple `FocusMeteringAction` are executed in a row, only the
  latest one will work and other actions will be cancelled."; "When autofocus completes and AF/AE/AWB regions are
  updated, the returned `ListenableFuture` completes with `FocusMeteringResult`."; "If autofocus does not converge
  within a time limit, the future completes with `isFocusSuccessful` set to `false`"; the future fails with
  `OperationCanceledException` "if a newer action is started, `cancelFocusAndMetering` is called, the auto-cancel duration
  elapses, or the camera is closed before completion".
  https://developer.android.com/reference/androidx/camera/core/SurfaceOrientedMeteringPointFactory , verbatim: "Apps can
  pass the `ImageAnalysis` instance for useCaseForSurface argument and CameraX will then adjust the final sensor
  coordinates by aspect ratio of ImageAnalysis."; "The width/height is the width/height in surface orientation which
  defines an area (0, 0) - (width, height)." Whether "surface orientation" is the analysis buffer before rotation is not
  stated: device check.
- **Size priors** (the sources are also in `assets/config/distance_priors.json`; the PDFs were read with pdftotext):
  - Person: CDC/NCHS, Fryar CD et al., "Anthropometric Reference Data for Children and Adults: United States,
    2015–2018", Vital Health Stat 3(46), 2021, https://www.cdc.gov/nchs/data/series/sr_03/sr03-046-508.pdf : height of
    adults 20 and over, men mean 175.3 cm (5th–95th percentile 162.8–187.4, Table 11, p. 22), women 161.3 cm
    (149.8–172.5, Table 9, p. 20).
  - Car: Transport & Environment / Clean Cities, "Ever-bigger? Car size at a crossroads" (June 2026), p. 26,
    https://italy.cleancitiescampaign.org/wp-content/uploads/2026/06/2026-06_Ever_Bigger_slide_deck-1.pdf : average
    height of new cars sold in Europe 1.44 m (2000), 1.50 m (2010), 1.53 m (2020), 1.57 m (2025); length 4.38 m (2025).
  - Bus: Daimler Buses, Mercedes-Benz Citaro technical data,
    https://www.mercedes-benz-bus.com/en_DE/models/citaro/technology/technical-data.html : "12.14 m long, 2.55 m wide
    and 3.12 m high".
  - Truck: Council Directive 96/53/EC (consolidated 2019-08-14), Annex I 1.3,
    https://eur-lex.europa.eu/legal-content/EN/TXT/HTML/?uri=CELEX:01996L0053-20190814 : "Maximum height (any vehicle)
    4,00 m".
- **Depth of field in diopters:** focused at distance s with hyperfocal distance H, the near and far limits are about
  1/s ± 1/H in diopters (thin-lens approximation, for s much larger than the focal length). The app takes AF's error as
  uniform over that span (σ = D_h/√3). This is a textbook result, derived here, not quoted.

## Phase 6 capture (checked 2026-12-20, D-049)
These were read with the web-fetch agent. "Verbatim" quotes came back word for word. "Summary" ones came from the fetch
tool's summary of a page it shortened, so their wording is not checked against the page.
- **ImageCapture:** https://developer.android.com/reference/androidx/camera/core/ImageCapture . Verbatim:
  - CAPTURE_MODE_MINIMIZE_LATENCY: "Optimizes capture pipeline to prioritize latency over image quality. When the
    capture mode is set to MIN_LATENCY, images may capture faster but the image quality may be reduced."
  - getJpegQuality: "JPEG compression quality 95 is set for `CAPTURE_MODE_MINIMIZE_LATENCY` and 100 is set for
    `CAPTURE_MODE_MAXIMIZE_QUALITY`."
  - getOutputFormat: "If the output format was not provided to `setOutputFormat`, this will return the default of
    `OUTPUT_FORMAT_JPEG`." The app checks the format of every image it receives.
  - getResolutionInfo: "the received image might have been rotated to the upright orientation using the target rotation
    setting by the device". So the mapping uses each image's own size and rotation, never the bound resolution.
  - The page does not say which clock `takePicture`'s timestamp uses: the app guards it (D-049).
- **Rotation:** https://developer.android.com/reference/androidx/camera/core/ImageInfo . Verbatim, getRotationDegrees:
  "This is a clockwise rotation in degrees that needs to be applied to the image buffer. Note that for images that are
  in `JPEG` this value will match the rotation defined in the EXIF." getTimestamp: "Details on the timestamp depend on the
  source providing the image".
- **MediaStore:**
  - https://developer.android.com/reference/android/provider/MediaStore.MediaColumns (RELATIVE_PATH), verbatim:
    "content must be placed under a top-level directory that is relevant to the media type. For example, attempting to
    place a `audio/mpeg` file under `Environment.DIRECTORY_PICTURES` will be rejected."
  - DATE_TAKEN, verbatim: "Note that images must define both `ExifInterface.TAG_DATETIME_ORIGINAL` and
    `ExifInterface#TAG_OFFSET_TIME_ORIGINAL` to reliably determine this value in relation to the epoch." The app writes
    both, and sets DATE_TAKEN itself.
  - https://developer.android.com/training/data-storage/shared/media , verbatim:
    - images are "stored in the `DCIM/` and `Pictures/` directories", downloads are "stored in the `Download/` directory";
    - "you don't need storage-related permissions to access and modify media files that your app owns, including files
      in the `MediaStore.Downloads` collection".
- **BitmapRegionDecoder:** https://developer.android.com/reference/android/graphics/BitmapRegionDecoder .
  `newInstance(byte[] data, int offset, int length)` was "Added in API level 31" and is not deprecated; the boolean
  overloads are deprecated "In favor of `newInstance(byte[], int, int)`". decodeRegion "Decodes a rectangle region in
  the image specified by rect" and returns "null if the image data could not be decoded" (the saver checks for null).
- **EXIF tags:**
  - https://developer.android.com/reference/androidx/exifinterface/media/ExifInterface . Verbatim:
    - OffsetTimeOriginal: tag 36881, format "±HH:MM", "7 Bytes including NULL for termination";
    - SubSecTimeOriginal: tag 37521;
    - Orientation: tag 274, unsigned short; ORIENTATION_ROTATE_90 = 6 "Indicates the image is rotated by 90 degree
      clockwise", ROTATE_180 = 3, ROTATE_270 = 8;
    - PixelXDimension: tag 40962, "Unsigned short or Unsigned long".
  - From the same page, summary:
    - DateTimeOriginal "YYYY:MM:DD HH:MM:SS";
    - DigitalZoomRatio: tag 41988, "If the numerator of the recorded value is 0, this indicates that digital zoom was
      not used";
    - FocalLength: tag 37386, mm;
    - FocalLengthIn35mmFilm: tag 41989, "0 means the focal length is unknown";
    - ImageUniqueID: tag 42016, 32 hex characters;
    - ExifVersion: tag 36864, 4 bytes, undefined;
    - ColorSpace: tag 40961, sRGB = 1.
  - IFDs and types: https://exiftool.org/TagNames/EXIF.html (secondary source, "Last revised Dec 12, 2026"):
    - Make, Model, Orientation, Software, DateTime (0x0132) and the ExifOffset pointer (0x8769) are in IFD0;
    - the other tags are in the Exif IFD.

    The CIPA DC-008 standard itself could not be read (HTTP 503). So the TIFF/APP1 layout ("II", 42, "Exif\0\0") is
    the long-standing format the app's writer follows, checked by two independent readers:
    - metadata-extractor in the JVM tests;
    - `android.media.ExifInterface` in the on-phone self-test.
- **metadata-extractor** (test only): `com.drewnoakes:metadata-extractor:2.22.0`, the latest on Maven Central
  (maven-metadata.xml: release 2.22.0, lastUpdated 2026-10-21). Apache-2.0 (POM). Depends on `com.adobe.xmp:xmpcore:6.1.11`.
  https://repo1.maven.org/maven2/com/drewnoakes/metadata-extractor/2.22.0/
- **35 mm equivalent focal length:** f₃₅ = f_px × 43.27 mm / image diagonal in px (the full-frame diagonal
  √(36² + 24²) = 43.27 mm). This is the usual diagonal convention, derived here, not quoted.

## Lens distortion on the ultrawide (measured 2026-12-19, D-042)
- Camera 3 reports LENS_DISTORTION (−0.006859, 0.01345, −0.007017, 0, 0) (Phase 0 probe). A homography fitted in
  undistorted coordinates (Android's radial model, either sign) changed the edge residual of Mark's three clips by
  ≤ 5 % (p90 0.95 → 0.90 px over 4 frames). Smooth correction fields on top of the homography (row-quadratic, full
  quadratic, cubic) gained 0–25 % on one clip and lost on another. So the edge misfit is not a smooth lens or
  rolling-shutter effect, and neither model was adopted. Script: scratch only (reads Mark's clips, which are not committed).

## Geometry formulas
- **Pinhole distance:** `Z = f_px · H_real / h_px`, `f_px = f_mm · W_px / W_sensor_mm` (or `f_x` from
  `LENS_INTRINSIC_CALIBRATION` when published). Needs a real-size prior per class (e.g. person height), so distance error
  ≈ prior spread. Hartley & Zisserman, *Multiple View Geometry*, 2nd ed., ch. 6;
  https://developer.android.com/reference/android/hardware/camera2/CameraCharacteristics#LENS_INTRINSIC_CALIBRATION
- **Time-to-contact from scale:** `τ = s / (ds/dt)` where s is the apparent size (e.g. √box area); valid for an object
  approaching along the line of sight at constant speed, no distance needed. Lee 1976, "A theory of visual control of
  braking based on information about time-to-collision", *Perception* 5:437–459; Horn, Fang, Masaki 2007,
  "Time to Contact Relative to a Planar Surface", IEEE IV.
- **Angular → metric lateral speed:** `v ≈ ω · Z` with ω from image-plane flow divided by `f_px` (after ego-motion removal).

## Sensors
- Gyroscope via `SensorManager` (`TYPE_GYROSCOPE`); rates above 200 Hz need `HIGH_SAMPLING_RATE_SENSORS` on Android 12+.
  Camera timestamps share the gyro clock only if `SENSOR_INFO_TIMESTAMP_SOURCE == REALTIME` (probe records both).
  https://developer.android.com/reference/android/hardware/camera2/CameraCharacteristics#SENSOR_INFO_TIMESTAMP_SOURCE

## Phase 1 additions (verified 2026-12-18)
| Item | Version / API | Source |
|---|---|---|
| CameraX `camera-view` (PreviewView) | `androidx.camera:camera-view:1.7.0` (same release train as core) | https://dl.google.com/android/maven2/androidx/camera/camera-view/maven-metadata.xml, https://developer.android.com/jetpack/androidx/releases/camera |
| `PreviewView.ScaleType.FIT_CENTER`, `surfaceProvider` | camera-view 1.7.0 (compiled) | https://developer.android.com/reference/androidx/camera/view/PreviewView.ScaleType |
| ImageAnalysis `STRATEGY_KEEP_ONLY_LATEST`, `ResolutionSelector` | camera-core 1.7.0 | https://developer.android.com/media/camera/camerax/analyze |
| Camera2 interop (`Camera2Interop.Extender`, deprecated in 1.7.0; see D-027) | camera-camera2 1.7.0; checked with `javap` | https://developer.android.com/reference/androidx/camera/camera2/interop/Camera2Interop.Extender |
| MediaStore `Downloads` + `RELATIVE_PATH` (API 29+, no storage permission for own files) | platform | https://developer.android.com/training/data-storage/shared/media |
| Sharing a content URI (`ACTION_SEND`, `EXTRA_STREAM`, `FLAG_GRANT_READ_URI_PERMISSION`) | platform | https://developer.android.com/training/sharing/send |
| Thermal: `PowerManager.getCurrentThermalStatus`, `addThermalStatusListener`, `getThermalHeadroom(forecastSeconds)` (NaN if unsupported or called too often) | API 29 / 30 | https://developer.android.com/reference/android/os/PowerManager#getThermalHeadroom(int) |
| Immersive mode: `WindowInsetsControllerCompat.hide(systemBars())`, `BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE` | core-ktx 1.20.0 | https://developer.android.com/develop/ui/views/layout/immersive |
| Gyro at full rate: `SENSOR_DELAY_FASTEST` needs `HIGH_SAMPLING_RATE_SENSORS` (API 31+) | platform | https://developer.android.com/develop/sensors-and-location/sensors/sensors_overview#sensors-rate-limiting |

## Phase 2 additions (verified 2026-12-18)
| Item | Version / API | Source |
|---|---|---|
| Desktop OpenCV natives for JVM tests (test only, D-032) | `org.bytedeco:opencv:4.13.0-1.5.13:linux-x86_64` (`libopencv_java.so` and modules) | https://repo1.maven.org/maven2/org/bytedeco/opencv/4.13.0-1.5.13/opencv-4.13.0-1.5.13-linux-x86_64.jar |
| Its BLAS dependency | `org.bytedeco:openblas:0.3.31-1.5.13:linux-x86_64` | https://repo1.maven.org/maven2/org/bytedeco/openblas/0.3.31-1.5.13/openblas-0.3.31-1.5.13-linux-x86_64.jar |
| On the device: `OpenCVLoader.initLocal()` (bundled natives of `org.opencv:opencv:4.13.0`) | OpenCV 4.13.0 Android | already used by the Phase 0 probe (D-013) |
| `cv::goodFeaturesToTrack`, `calcOpticalFlowPyrLK` (`OPTFLOW_USE_INITIAL_FLOW`), `findHomography(RANSAC, thr, mask, maxIters, confidence)` | OpenCV 4.13.0 (compiled + tests) | https://docs.opencv.org/4.x/dc/d6b/group__video__track.html, https://docs.opencv.org/4.x/d9/d0c/group__calib3d.html |
| `DISOpticalFlow.create(PRESET_ULTRAFAST)` then `setFinestScale(1)`. In the source, ULTRAFAST and FAST set finest scale 2 (¼ resolution), patch stride 4 and 12 or 16 gradient-descent iterations; ULTRAFAST does no variational refinement; MEDIUM sets finest scale 1. | OpenCV 4.13.0 `modules/video/src/dis_flow.cpp`, `DISOpticalFlow::create` | https://github.com/opencv/opencv/blob/4.13.0/modules/video/src/dis_flow.cpp, https://docs.opencv.org/4.x/de/d4f/classcv_1_1DISOpticalFlow.html |
| `connectedComponentsWithStats`, `warpPerspective`, `morphologyEx` with `BORDER_REPLICATE` | OpenCV 4.13.0 | https://docs.opencv.org/4.x/d3/dc0/group__imgproc__shape.html |
| Rotation homography H = K·R·K⁻¹ for a purely rotating camera | standard result (conjugate rotation; Hartley & Zisserman, *Multiple View Geometry*); checked numerically by `gyroTakesOverWhenTheSceneHasTooFewFeatures` | (textbook) |

## GPU compute (verified 2026-12-19, D-036)
- OpenCV 4.13.0 Android AAR (`org.opencv:opencv:4.13.0`): native library contains "OpenCV build without OpenCL support";
  parallel framework TBB; `classes.jar` has no `UMat`. OpenCL needs a custom build:
  https://docs.opencv.org/4.13.0/d7/dbd/tutorial_android_ocl_intro.html
- Vendor libraries such as `libOpenCL.so` must be declared with `<uses-native-library>` for targetSdk ≥ 31:
  https://developer.android.com/guide/topics/manifest/uses-native-library-element
- GLES 3.1 compute from Java/Kotlin: `android.opengl.GLES31` (`glDispatchCompute`), API 21+:
  https://developer.android.com/reference/android/opengl/GLES31
- Qualcomm Adreno image-processing (block match, weighted sampling) Vulkan extensions:
  https://www.qualcomm.com/developer/blog/2024/02/high-order-filtering-and-block-matching-new-image-processing-extension-vulkan-optimizes
- Vulkan/OpenCL sharing on Adreno (device- and driver-dependent):
  https://www.qualcomm.com/developer/blog/2026/10/how-to-share-vulkan-opencl-workloads-android-adreno-gpus

## GPU tests on the JVM (verified 2026-12-19, D-037)
- LWJGL 3.4.3 (`org.lwjgl:lwjgl`, `lwjgl-opengles`, `lwjgl-egl`; natives classifier `natives-linux`), Maven Central:
  https://repo1.maven.org/maven2/org/lwjgl/lwjgl/3.4.3/ (metadata: latest = release = 3.4.3).
- Mesa 25.2.8 (Ubuntu 24.04 packages `libegl1 libgles2 libegl-mesa0 libgl1-mesa-dri`): renderer "llvmpipe (LLVM 20.1.2,
  256 bits)", "OpenGL ES 3.2 Mesa 25.2.8", surfaceless platform `EGL_PLATFORM_SURFACELESS_MESA` = 0x31DD.

## OpenGL ES 3.1 compute limits (verified 2026-12-19, D-038)
- Spec: OpenGL ES 3.1 (March 17, 2014), copy at
  https://developer.nvidia.com/docs/drive/drive-os/archives/6.0.3/linux/sdk/api_reference/es_spec_3.1.pdf (the Khronos
  registry copy returned a bot challenge to automated download). Minimums: MAX_COMPUTE_WORK_GROUP_INVOCATIONS 128,
  MAX_COMPUTE_WORK_GROUP_SIZE 128 (x, y) / 64 (z), MAX_COMPUTE_SHARED_MEMORY_SIZE 32768, MAX_COMPUTE_SHADER_STORAGE_BLOCKS 4,
  MAX_SHADER_STORAGE_BUFFER_BINDINGS 4, MAX_COMBINED_SHADER_STORAGE_BLOCKS 4, MAX_SHADER_STORAGE_BLOCK_SIZE 2^27,
  MAX_COMPUTE_UNIFORM_COMPONENTS 512 (tables 20.45–20.47).
- §7.11.2: SHADER_STORAGE_BARRIER_BIT orders shader buffer accesses; BUFFER_UPDATE_BARRIER_BIT makes shader writes
  visible to buffer commands of §6.2, 6.3 (mapping) and 6.5.
- Also confirmed by Arm's compute guide (https://arm-software.github.io/opengl-es-sdk-for-android/compute_intro.html):
  at least 128 invocations per workgroup.
- Mesa llvmpipe 25.2.8 reports 1024 invocations, 16 compute storage blocks, 80 bindings, 32 KB shared memory.

## Texture gather (verified 2026-12-19, D-039)
- Same ES 3.1 spec copy (above; the Khronos refpages returned HTTP 403 to automated fetch). §8.13 (p. 180):
  `textureGather` picks the 2×2 texels by the LINEAR minification rules and returns one component of each "in the
  order τi0j1, τi1j1, τi1j0, τi0j0" (x, y, z, w; figure 8.4); `comp` omitted means R. For 2-D array textures the layer is
  l = clamp(⌊r + 0.5⌋, 0, d − 1). Incomplete textures return (0, 0, 0, 1).
- §7.11.2 (p. 116): `PIXEL_BUFFER_BARRIER_BIT`: "Reads/writes of buffer objects via the PIXEL_PACK_BUFFER and
  PIXEL_UNPACK_BUFFER bindings (ReadPixels, TexSubImage, etc.) after the barrier will reflect data written by shaders
  prior to the barrier." Used before copying the blurred frame (written by a compute shader) into the texture.
  `TEXTURE_FETCH_BARRIER_BIT` is only for data written by shaders; a texture written by TexSubImage needs no barrier
  before shaders fetch from it.
- Khronos reference page: textureGather is in GLSL ES 3.10, not 1.00 or 3.00
  (https://registry.khronos.org/OpenGL-Refpages/es3/html/textureGather.xhtml, seen in search results only).
- Limits (tables 20.40 and 20.45): MAX_TEXTURE_SIZE ≥ 2048, MAX_ARRAY_TEXTURE_LAYERS ≥ 256,
  MAX_COMPUTE_TEXTURE_IMAGE_UNITS ≥ 16. The ring texture is 1280×960 × 9 layers on 1 unit: inside every ES 3.1 device.
- Integer textures (R8UI) are not filterable: NEAREST filters keep the texture complete; gather only uses the LINEAR
  rules to choose texels, so it works on `usampler2DArray` (Mesa test: same masks as the CPU, D-039).
- GL_R8UI with `glTexStorage3D`, filled by `glTexSubImage3D` from a buffer bound to GL_PIXEL_UNPACK_BUFFER (the data
  argument is then a byte offset): https://registry.khronos.org/OpenGL-Refpages/es3/html/glTexSubImage3D.xhtml (search
  result summary; the page itself refused automated fetch).

## Plane + parallax (checked 2026-12-19, D-040)
- M. Irani, P. Anandan, "A unified approach to moving object detection in 2D and 3D scenes", IEEE TPAMI 20(6):577–589,
  1998 (dblp: https://dblp.uni-trier.de/rec/journals/pami/IraniA98.html). After a dominant plane is aligned, the leftover
  motion is camera-translation parallax or independent motion. Parallax lies on an epipolar flow field (lines through
  the epipole), so motion off those lines is independent motion. Checked from the abstract and summaries, not the full
  paper.
- The same work's patent text (US6049619, https://patents.google.com/patent/US6049619) notes that with few parallax
  vectors, moving objects bias the epipole estimate. That is why D-040 leaves out features on reported movers, and
  requires spread, a minimum parallax and background motion.

## Motion sensors for walking (checked 2026-12-19, D-043)
- Android `Sensor.TYPE_ACCELEROMETER` measures the acceleration in m/s² on the device's x, y, z axes, including gravity
  (sensor overview, https://developer.android.com/develop/sensors-and-location/sensors/sensors_overview; motion sensors,
  https://developer.android.com/develop/sensors-and-location/sensors/sensors_motion). The app reads it at 100 Hz
  (`samplingPeriodUs` 10,000), below the 200 Hz that needs `HIGH_SAMPLING_RATE_SENSORS` (already declared for the gyro).
  The magnitude |a| is used, so the phone's orientation doesn't matter.
- A. Brajdic, R. Harle, "Walk detection and step counting on unconstrained smartphones", UbiComp 2013, pp. 225–234
  (https://doi.org/10.1145/2493432.2493449; summary on the authors' page,
  https://www.cl.cam.ac.uk/~rkh23/site/publication/pub37). They compared walk detectors and found thresholding the
  standard deviation of the acceleration works best for detecting walking. Checked from the abstract and summaries,
  not the full paper. D-043 adds a step-rhythm check (autocorrelation at a step's or a stride's period), so a single
  bump or an irregular vibration is not a walk.
- A. Karpenko, D. Jacobs, J. Baek, M. Levoy, "Digital Video Stabilization and Rolling Shutter Correction using
  Gyroscopes", Stanford CSTR 2011-03 (https://graphics.stanford.edu/papers/stabilization/). The gyro gives the camera's
  rotation; they also correct the rolling shutter from it, and calibrate the gyro/camera time offset and focal length
  from one video. D-043 uses only the rotation (rolling-shutter correction: not done yet). Checked from the summary page.

## Phase 3 models and data (checked 2026-12-19, D-044)
- **YOLO26 detection output.** The NMS-free (end-to-end) export of `yolo26n.tflite` has one detection output (1, 1000, 6):
  rows x1, y1, x2, y2, score, class in model-input pixels, sorted by score (Phase 0 metadata: `end2end: true`). YOLOE-26-seg
  adds 32 mask coefficients per row (1, 1000, 38) and a (1, 32, 160, 160) prototype output. Verified, not assumed: the
  committed golden tensors decode in the app exactly as Ultralytics 8.4.247's own `predict()` reports them on the same
  `.tflite` (it loads them with `ai_edge_litert`), see `docs/proof/PHASE_3.md`.
- **Ultralytics LetterBox** resizes with `cv2.INTER_LINEAR`, centres the image and pads with 114; the app does the same
  with OpenCV 4.13 (validation now uses `opencv-python-headless==4.13.0.92`, the app's OpenCV version).
- **Scene model:** `yolo26n-sem-ade20k.pt`, https://github.com/ultralytics/assets/releases/download/v8.4.0/yolo26n-sem-ade20k.pt
  (3.3 MB, task "semantic", 150 ADE20K classes; names read from the checkpoint). In Ultralytics 8.4.247
  `ultralytics/nn/modules/head.py`, class `SemanticSegment`: in eval mode `forward` returns logits [B, nc, H/8, W/8]; with
  `export = True` it upsamples them ×8 (`F.interpolate(..., scale_factor=8, mode="bilinear")`) and, for some formats,
  bakes an argmax. The app's wrapper keeps the 1/8 logits, applies softmax and a fixed group sum, and is converted with
  `litert-torch` 0.11.1 (`litert_torch.convert(module, (sample,))`, then `.export(path)`); two exports gave the same
  SHA-256 (the conversion is deterministic). ADE20K has no underwater scenes: the labelled underwater fish pictures read as
  ground or other (report in the proof).
- **COCO128** (https://github.com/ultralytics/assets/releases/download/v0.0.0/coco128.zip, SHA-256
  `61e5e302…aeb8e`): the first 128 images of COCO train2017 with labels (126 have both image and label). The models were
  trained on COCO train2017, so its hit rates are an upper bound: a check of the shipped files, preprocessing and
  decoding, not an accuracy measurement.
- **Open-vocabulary pictures** (`testdata/labeled/`): found with the Internet Archive search API
  (`https://archive.org/advancedsearch.php`, `licenseurl:*creativecommons*`), licences and SHA-1 from the item metadata;
  CC BY-NC and ND items left out. Only two usable drone pictures were found. Wikimedia Commons was tried again
  (category "Quadcopters in flight") and answered HTTP 429, so it was not used.
- **LiteRT CompiledModel** (`com.google.ai.edge.litert` 2.5.0, as D-006): `CompiledModel.create(assets, path,
  Options(Accelerator.GPU).disableAutoFallbackToCpu(), env)`; the app picks the output it needs by size, as the probe does.

## Public test footage (verified 2026-12-18)
- Internet Archive item metadata (`https://archive.org/metadata/<id>`) gives the licence URL, creator and per-file SHA-1.
  Used for the four clips in `testdata/public/sources.json` (see D-028).
- Wikimedia Commons file pages state their licences (for example the Shibuya Crossing video is CC BY-SA 4.0), but the API and
  upload.wikimedia.org returned HTTP 429 to this sandbox, so Commons was not used.
- MOT17 (https://motchallenge.net/data/MOT17) has ground-truth boxes, but its terms were not confirmed. Not used; it may be
  considered for scoring in a later phase after its licence has been read.

- `actions/checkout@v6`, `actions/setup-java@v5` (Temurin 21, Gradle cache), `actions/setup-python@v6`, `actions/upload-artifact@v6` (v5 ran but warned: Node 20 deprecated).
  Latest tags could not be read from github.com in the sandbox; these majors are confirmed by the CI run itself (see proof).
- Python validation deps: `ai-edge-litert==2.4.1`, `numpy==2.5.5`, `pillow==13.0.0`, `opencv-python-headless==4.13.0.92` (D-044).

## Test data
- Ultralytics `coco8.zip` (https://github.com/ultralytics/assets/releases/download/v0.0.0/coco8.zip, SHA-256
  `54c67fe9…28c9`): 8 COCO images + YOLO labels. Bundled sample `000000000036.jpg` (person + umbrella) comes from it;
  the zip ships a GPL-3.0 LICENSE; COCO images carry their own Flickr licences. Personal use only.

## Phase 7 appearance embedder and gallery store (checked 2026-12-21, D-050)
- **Embedder file:** https://storage.googleapis.com/mediapipe-models/image_embedder/mobilenet_v3_small/float32/latest/mobilenet_v3_small.tflite
  (HTTP Last-Modified 26 Apr 2023), 4,117,670 bytes, SHA-256 `bbbb4c51a55a53905af1daec995ca1aae355046f8839bb8c9f5ce9271394bc40`;
  shipped as `app/src/main/assets/models/mobilenet_v3_small_embedder.tflite` (entry in `models/manifest.json`).
  - **Licence: Apache-2.0**, from two sources: the file's own TFLITE_METADATA reads "Apache License. Version 2.0
    http://www.apache.org/licenses/LICENSE-2.0." (`strings` on the file), and the byte-identical copy on Hugging Face,
    https://huggingface.co/litert-community/MediaPipe-ImageEmbedder-MobileNet-V3-Small (model card `license: apache-2.0`).
  - Input `[1,224,224,3]` float32 RGB in 0…1 (checked with ai-edge-litert 2.4.1 in `models/validate_models.py`);
    output `[1,1024]`. Sanity check in CI: an image and its mirror image cosine 0.9071, two unrelated images 0.075.
- **Room** `androidx.room:room-runtime` / `room-compiler` **2.8.5**, the latest 2.x in Google Maven:
  https://dl.google.com/android/maven2/androidx/room/room-runtime/maven-metadata.xml . Room 3 (`androidx.room3`, 3.1.0-rc01
  at that time) is a new package name with a new API; 2.8.5 is the stable line the docs still describe
  (https://developer.android.com/training/data-storage/room). Schema exported to `app/schemas/`.
- **KSP** `com.google.devtools.ksp` **2.3.16** (latest and release in Maven Central:
  https://repo1.maven.org/maven2/com/google/devtools/ksp/symbol-processing-gradle-plugin/maven-metadata.xml). Checked
  by building: the Room compiler runs under it with AGP 9.5.3's built-in Kotlin 2.5.0 (full run in PHASE_7.md).

## Phase 8 NPU, thermal and lifecycle (checked 2026-12-21, D-051)
- **LiteRT on the Qualcomm NPU** (https://ai.google.dev/edge/litert/next/npu, which redirects to
  https://developers.google.com/edge/litert/next/npu, and …/next/qualcomm; read 2026-12-21):
  - "Support AOT and on-device compilation execution through the CompiledModel API" for Qualcomm. On-device (JIT):
    "add the original .tflite model file directly into your app's assets/ directory".
  - The supported SoCs list includes **Snapdragon 8 Elite (SM8750)**, this phone's chip.
  - "API level 31+ is required for NPU support"; "NPU only supports arm64-v8a" (this app: minSdk 34, arm64 only).
  - Fallback: "you can specify CPU, GPU, or both as options, and LiteRT will automatically use them if the NPU is
    unavailable".
  - "Starting from release 2.3.0, NPU libraries are available in Maven packages." The page names only the Google
    Tensor artifact. Google Maven's group index
    (https://dl.google.com/android/maven2/com/google/ai/edge/litert/group-index.xml) lists
    **`litert-npu-runtime-qualcomm`** (2.3.0 … 2.5.0). 2.5.0's POM states Apache-2.0. Its AAR (625,000 bytes) holds
    LICENSE (Apache-2.0), THIRD_PARTY_NOTICE.txt, `libLiteRtCompilerPlugin_Qualcomm.so` and
    `libLiteRtDispatch_Qualcomm.so`, and declares `uses-native-library libcdsprpc.so` (required=false).
  - **Qualcomm's own runtime (QNN / QAIRT: `libQnnHtp.so`, `libQnnHtpPrepare.so`, `libQnnHtpV79Skel.so` in the C++
    example) is not in that AAR.** The docs' sample fetches it with `fetch_qualcomm_library.sh`. Its licence is not
    stated on the pages read; not verified. Not shipped.
  - Kotlin API in litert-api 2.5.0 (read with `javap`): `BuiltinNpuAcceleratorProvider(Context)` with
    `isDeviceSupported()`, `isLibraryReady()`, `getLibraryDir()`; `Environment.create(Context, NpuAcceleratorProvider)`;
    `Accelerator.NPU`; `NpuCompatibilityChecker.Qualcomm`.
  - Not found on the pages: whether float32 models run on the Qualcomm NPU or need quantization.
- **Thermal:** PowerManager `getCurrentThermalStatus` / `addThermalStatusListener` (THERMAL_STATUS_NONE 0 … SHUTDOWN
  6) and `getThermalHeadroom(forecastSeconds)` (1.0 = severe throttling), already used since Phase 1 (`ThermalMonitor`):
  https://developer.android.com/reference/android/os/PowerManager .
- **CameraX camera-state errors** (camera-core 1.7.0, read with `javap -constants`): ERROR_MAX_CAMERAS_IN_USE 1,
  ERROR_CAMERA_IN_USE 2, ERROR_OTHER_RECOVERABLE_ERROR 3, ERROR_STREAM_CONFIG 4, ERROR_CAMERA_DISABLED 5,
  ERROR_CAMERA_FATAL_ERROR 6, ERROR_DO_NOT_DISTURB_MODE_ENABLED 7, ERROR_CAMERA_REMOVED 8.
  https://developer.android.com/reference/androidx/camera/core/CameraState


## Phase 9 settings, gallery, GPS EXIF and UI tests (checked 2026-12-21, D-052)
- **Robolectric** `org.robolectric:robolectric` **4.18.1**, the latest stable on Maven Central (4.19-beta-1 also
  exists); POM licence MIT; POM last-modified 2026-11-18.
  https://repo1.maven.org/maven2/org/robolectric/robolectric/maven-metadata.xml
  - For SDK 36 it fetches `org.robolectric:android-all-instrumented:16-robolectric-13921718-2-i7` (219,890,011
    bytes) at test time; seen in `~/.m2` after the first run.
  - `17-robolectric-*` jars (API 37) exist too. The tests pin `@Config(sdk = [36])`, the app's targetSdk.
- **Compose UI test** `androidx.compose.ui:ui-test-junit4` **1.13.1**, from the Compose BOM 2026.12.00 (its POM
  lists it). https://dl.google.com/android/maven2/androidx/compose/compose-bom/2026.12.00/compose-bom-2026.12.00.pom
  - `ui-test-manifest` 1.13.1 was read and not used: its AndroidManifest.xml declares
    `androidx.activity.ComponentActivity` with `android:exported="true"` (D-052).
- **Platform APIs**, all present in the platform android.jar (javap). Lint's NewApi check runs on them at minSdk 34.
  - **Location:** `LocationManager.FUSED_PROVIDER`, `hasProvider(String)`,
    `requestLocationUpdates(String, long, float, Executor, LocationListener)`; `Location.hasMslAltitude()` and
    `getMslAltitudeMeters()` ("Mean Sea Level altitude", API 34), separate from `getAltitude()` ("above the WGS84
    reference ellipsoid") — both quoted from the reference page.
  - **Thumbnails:** `ContentResolver.loadThumbnail(Uri, Size, CancellationSignal)`.
  - Docs: https://developer.android.com/reference/android/location/Location#getMslAltitudeMeters() ,
    https://developer.android.com/reference/android/location/LocationManager ,
    https://developer.android.com/training/data-storage/shared/media : "you don't need storage-related permissions
    to access and modify media files that [your app owns]"; after an uninstall and reinstall "the system considers
    the file to be attributed to the previously installed version of the app". The page does not mention deleting;
    deleting the app's own captures is device check U6.
- **EXIF GPS IFD:** EXIF 2.32 / CIPA DC-008 tags 0x0000 GPSVersionID (BYTE ×4, 2.3.0.0), 0x0001/0x0003 latitude and
  longitude refs (ASCII N/S, E/W), 0x0002/0x0004 (RATIONAL ×3, d/m/s), 0x0005 GPSAltitudeRef (BYTE, 0 above / 1 below
  sea level), 0x0006 GPSAltitude, 0x0007 GPSTimeStamp (RATIONAL ×3, UTC), 0x001D GPSDateStamp (ASCII
  "YYYY:MM:DD"), 0x001F GPSHPositioningError (RATIONAL, m). IFD0 points to the GPS IFD with tag 0x8825. Checked by
  reading the result back with metadata-extractor 2.22.0 (`CaptureFilesTest.gpsReadsBackWithAnIndependentReader`:
  position to 1e-6°, date and time, altitude ref, accuracy).

## Per-object exposure for the still (checked 2026-12-21, D-054)
Quotes marked **(verbatim, re-read)** were read word for word on the page on 2026-12-21 for this note. The others
come from an earlier reading the same day and the pages' summaries; the long Camera2 reference pages (over 200k
characters) were not re-read in full.
- **Camera2 keys** (all present in the platform android.jar 37.1, checked with `javap`):
  - `CaptureRequest.SENSOR_EXPOSURE_TIME` (ns), `SENSOR_SENSITIVITY` (ISO), `SENSOR_FRAME_DURATION` (ns): used when AE
    is off (CONTROL_AE_MODE OFF or CONTROL_MODE OFF), or the matching AE priority mode. Not re-read.
  - `CaptureRequest.CONTROL_AE_PRIORITY_MODE` (API 36): OFF "Disable AE priority mode."; SENSOR_EXPOSURE_TIME_PRIORITY
    "The camera device's auto-exposure routine is active and prioritizes the application-selected exposure time
    (`android.sensor.exposureTime`)." **(verbatim, re-read)**. Effective only with CONTROL_MODE AUTO and an AE ON
    mode (page summary).
  - `CameraCharacteristics.CONTROL_AE_AVAILABLE_PRIORITY_MODES` (API 36): "If no AE priority modes are available for
    a device, this will only list OFF." (page summary).
  - `SENSOR_INFO_EXPOSURE_TIME_RANGE`, `SENSOR_INFO_SENSITIVITY_RANGE`, `SENSOR_MAX_ANALOG_SENSITIVITY` ("Maximum
    sensitivity that is implemented purely through analog gain", the page's table row), `LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION`,
    `LENS_OPTICAL_STABILIZATION_MODE_ON`.
  - MANUAL_SENSOR: "The camera device can be manually controlled (3A algorithms such as auto-exposure, and auto-focus
    can be bypassed)." **(verbatim, re-read)**
  - Not found on the pages read: whether a FULL / LEVEL_3 camera applies a request's manual exposure on that
    request's own frame (per-frame control). The app does not rely on it: the sidecar records the still's own EXIF.
  - https://developer.android.com/reference/android/hardware/camera2/CaptureRequest ,
    https://developer.android.com/reference/android/hardware/camera2/CameraCharacteristics ,
    https://developer.android.com/reference/android/hardware/camera2/CameraMetadata
- **CameraX 1.7.0 Camera2 interop** (https://developer.android.com/jetpack/androidx/releases/camera , 1.7.0 of
  November 18, 2026):
  - "Deprecated legacy Camera2Interop V1 classes (`Camera2Interop.Extender`, `Camera2CameraControl`,
    `Camera2CameraInfo`, and `CaptureRequestOptions`)." Replacements include "`CameraControl.applyCamera2Interop()`
    (suspend) and `CameraControl.applyCamera2InteropAsync()`" and "`Camera2Interop.getCameraCharacteristics(CameraInfo)`
    (`CameraInfo.cameraCharacteristics`)" **(verbatim, re-read)**.
  - 1.8.0-alpha01 (December 16, 2026): "Fixed an issue where `Camera2CameraControl` and `applyInteropAsync` returned
    `ListenableFuture`s could complete before repeating `CaptureCallback`s invoked for the same frame."
    **(verbatim, re-read)**. So in 1.7.0 the future completing does not prove the frames show the options yet; the
    app waits for the frames only in shutter-priority mode and records the still's own EXIF.
  - `applyCamera2InteropAsync` (https://developer.android.com/reference/kotlin/androidx/camera/camera2/interop/package-summary):
    "This overwrites options set with `SessionConfigCamera2Interop` via
    `androidx.camera.core.SessionConfig.Builder.setInterop` (or `SessionConfig.Builder.camera2Interop`)." "Subsequent
    calls to `applyCamera2InteropAsync` update parameters incrementally without clearing previously set keys, unless
    explicitly cleared using `CameraControlCamera2Interop.clearCaptureRequestOption` or
    `CameraControlCamera2Interop.clearAllCaptureRequestOptions`." "Options configured within a single `block` are
    applied atomically in a single repeating capture request update." **(verbatim, re-read)**
  - The options reach the still: `Camera2CameraControl.addCaptureRequestOptions`: "The values will be submitted with
    every repeating and single capture requests issued by CameraX, which may result in unexpected behavior depends on
    the values being applied." **(verbatim, re-read)**
    https://developer.android.com/reference/androidx/camera/camera2/interop/Camera2CameraControl . The bytecode of
    camera-camera2 1.7.0 (`javap`): `CameraControlCamera2Configurator` writes into the same interop config as
    `Camera2CameraControl`; `Camera2InteropEx.applyCamera2InteropAsync(CameraControl, Function1)` and
    `getCameraCharacteristics(CameraInfo)` are the Kotlin extensions; neither carries an opt-in annotation.
- **FocusMeteringAction:** FLAG_AF, FLAG_AE, FLAG_AWB; `MeteringPointFactory.createPoint(x, y, size)`, size "the
  (normalized) percentage of the sensor width/height" (earlier reading).
  https://developer.android.com/reference/androidx/camera/core/FocusMeteringAction ,
  https://developer.android.com/reference/androidx/camera/core/MeteringPointFactory
- **Reading the still's EXIF:** the platform `android.media.ExifInterface(InputStream)` with `TAG_EXPOSURE_TIME`
  (seconds), `TAG_F_NUMBER` and `TAG_ISO_SPEED_RATINGS` (tag 0x8827; the platform android.jar 37.1 has no
  `TAG_PHOTOGRAPHIC_SENSITIVITY`, which is AndroidX's name for the same tag). EXIF 0x829A ExposureTime and 0x829D
  FNumber are RATIONAL, 0x8827 SHORT; read back with metadata-extractor 2.22.0 in `CaptureFilesTest`.

## Following by detection (checked 2026-12-22, D-059)
- ByteTrack (Zhang et al., ECCV 2022, https://arxiv.org/abs/2110.06864): matches the confident detections first, then lets
  the weak ones continue tracks that are left ("associating every detection box"). Used here with the app's own OC-SORT core
  (D-046): start at a score of 0.5, match from 0.35, weaker ones only continue a confirmed object they overlap.
- Models compared on 13 stretches (1 200 looked-at frames in all, reference YOLO26x at a score ≥ 0.5, ultralytics 8.4.247, weights
  from its v8.4.0 assets), at a score of 0.4: YOLO26n finds 28 / 46 / 82 / 83 % of objects under 12 / 12–24 / 24–48 / over
  48 px (work px, √area), YOLO26s 59 / 74 / 93 / 96 %; false detections 2.0 % for both.

## Very small people, closed spaces, a pole (checked 2026-12-22, D-061)
- **Test videos:** MEVA (https://mevadata.org): "All MEVA data is available for use under a CC BY-4.0 license"; KF1 was filmed "with
  a team of over 100 actors performing in various scenarios". Mall: https://archive.org/details/interior-mall-pan-2022 , CC0 1.0.
- **Model sizes** (ultralytics 8.4.247, `cfg/models/26/yolo26.yaml`, at 640 px): n 2.57 M parameters, 6.1 GFLOPs; s 10.0 M, 22.8;
  m 21.9 M, 75.4; l 26.3 M, 93.8; x 59.0 M, 209.5. 960×1280 has three times the pixels of 640×640: about 18 GFLOPs for n.
- **YOLO26 has two heads** (`end2end: True`): the export with `nms=False` that the app uses gives the one-to-one head's boxes, not
  those of the one-to-many head. The two score small objects differently, so tests have to use the exported file
  (`models/detect_clips.py` does).

## Telling people apart; a camera that stands still (checked 2026-12-22, D-064)
- **OSNet** ("Omni-Scale Feature Learning for Person Re-Identification", Zhou, Yang, Cavallaro, Xiang, https://arxiv.org/abs/1905.00953):
  a small network made to recognise a person again in another security camera. Used here: width ×0.25. Weights
  https://huggingface.co/kaiyangzhou/osnet , file `osnet_x0_25_msmt17_combineall_256x128_…_flip_jitter.pth`, SHA-256 `cf55163d…a84aa6e18`
  (whole in `models/export_who.py`); licence there: MIT. Network code: `torchreid` 0.2.5 from PyPI (MIT), only `osnet.py`.
- **Trained on MSMT17** (https://arxiv.org/abs/1711.08565), a research data set of people in security cameras. The weights' licence says
  MIT; that data set's own terms are for research. Fine for a private app; to be looked at again before giving the app to others.
- **Exported** with litert-torch 0.11.1: input 1×256×128×3 (RGB 0..1, means inside), output 512 numbers of length 1, 1,036,688 bytes,
  84.7 million multiplications per person, 3.3 ms on one CPU thread of this computer. The phone's time is not measured (check H7).
- **Test videos:** 14 stretches of 12 s from fixed MEVA cameras (https://mevadata.org , CC BY 4.0), as filmed, a 1280×960 window that
  does not move: 6 for tuning, 8 of other cameras kept apart.
