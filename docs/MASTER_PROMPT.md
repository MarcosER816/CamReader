# MotionScout — Build Prompt for Claude Code

> Paste this whole file as the first message in Claude Code (or commit it to the repo as `docs/MASTER_PROMPT.md` and tell Claude Code: "Read docs/MASTER_PROMPT.md and start Phase 0").
> Working name: **MotionScout** (rename freely).

---

## 0. Who you are working for and what we are building

You are building a **personal, sideloaded Android app** for exactly one device: a **POCO F7 Ultra** (Snapdragon 8 Elite, Adreno GPU, Hexagon NPU, 12/16 GB RAM, Android 16 / HyperOS). It is a **computer-vision project**, not a store app. The owner (Mark) is a programmer comfortable with C and Python; Kotlin is fine. Hot paths may be written in C/C++ via JNI/NDK if profiling proves it is needed.

### What the app does (end-to-end behaviour)

1. **Survey mode** — open the rear camera at the **widest field of view available to third-party apps** (target: the 120° ultrawide via the logical camera's minimum zoom ratio, ~0.6×; fallback: main 24 mm camera at 1.0×).
2. **Motion detection** — compute **optical flow** between frames, **compensate for the phone's own motion** (hand shake / panning), and keep only pixels whose motion is not explained by camera ego-motion.
3. **Object separation** — group the moving pixels into individual **moving objects** (blobs/instances).
4. **3D motion vector per object** — for each object estimate its motion vector:
   - lateral/vertical motion from the image-plane flow (converted to angular velocity, then to m/s once distance is known);
   - **radial motion (approaching / receding)** from the **change in apparent size** (scale rate → time-to-contact and relative depth velocity).
5. **Classification of moving objects**, aware of scene context:
   - **Ground:** person, car, bicycle, motorcycle, bus, truck, trailer, dog, cat, bird, other animal, other.
   - **Sky:** bird, airplane, helicopter, drone, other.
   - **Water:** boat, person/swimmer, animal, fish (at surface), floating plant/debris, other.
   - Any moving blob the detector can't classify is kept as **"unknown moving object"** — never silently dropped.
6. **On a NEW object** (never captured before in this session):
   1. compute the **largest zoom** that still keeps the object inside the frame, accounting for its **position relative to the centre, its velocity and direction, the zoom transition time and pipeline latency**;
   2. cap that at the camera's **natural (optical) maximum** — the 60 mm, 2.5× telephoto — never beyond optical in this step;
   3. drive the camera to that zoom (the HAL may switch physical lenses: ultrawide → main → telephoto);
   4. take a **high-resolution still**, then apply a **virtual (digital) zoom** = crop around the object's predicted box in the still, and **save it with a timestamp** (+ metadata);
   5. use the zoom level / focal length + object pixel size to **estimate distance**;
   6. **return to survey mode**.
7. **Prediction** — from the first identification onward, run a **motion predictor** (Kalman-family) that forecasts where the object is going, handles **turns**, survives short occlusions, and is used both to aim the zoom/crop and to re-associate the object so it is **never captured twice**.
8. All processing is **on-device and offline**. No network calls at runtime. Photos stay on the phone.

---

## 1. Non-negotiable working rules (read before every phase)

1. **Work in phases, in order.** Do not start phase N+1 until phase N is **DONE** by the definition below.
2. **Definition of DONE for a phase** — all of these must be true:
   - The code builds from a clean checkout (`./gradlew assembleDebug`) **and** the GitHub Actions workflow is green.
   - Every automated test listed in the phase's **Proof** section exists, runs in CI, and passes. Paste the real test output (not a summary you invented) into `docs/proof/PHASE_N.md`.
   - Every **device check** in the phase has been performed by Mark on the real POCO F7 Ultra, and his reported results are recorded in `docs/proof/PHASE_N.md`. Until then the phase status is **"AWAITING DEVICE VERIFICATION"**, not DONE.
   - `docs/STATUS.md` is updated (phase, status, what changed, known limitations).
3. **Never claim something works because it "should".** If you couldn't run it, say so. Never fabricate numbers, benchmark results, API names, Gradle coordinates or library versions.
4. **Research before you code.** For every library, API, model or Gradle dependency: look it up in the **official docs / release notes / Maven Central** (web search + fetch), pin the exact version you verified, and record the source URL in `docs/RESEARCH.md`. If a doc contradicts this prompt, the doc wins — note the discrepancy in `docs/DECISIONS.md`.
5. **You can't run code on the phone.** So every phase must ship:
   - JVM unit tests with **synthetic data** (generated frames, generated trajectories) for all math/logic;
   - an **offline replay path**: the app can record short raw clips + sensor logs (debug mode), and the pipeline can be run on those clips in tests;
   - a **Diagnostics screen** in the app that runs the phase's checks on-device and exports a JSON report Mark can paste back to you.
6. **When stuck**, try the listed fallback, then ask Mark one concrete question. Don't loop silently and don't lower the acceptance criteria without writing why in `docs/DECISIONS.md` and getting Mark's OK.
7. **Do not**: use private/hidden Xiaomi camera APIs, root-only features, or reflection hacks; open camera IDs that are not advertised (the "probe hidden IDs" trick) unless Phase 0 proves it is necessary **and** Mark approves; add analytics, ads or network permissions; upload any image anywhere.
8. Commit at the end of each meaningful step with clear messages. One branch per phase, merged when DONE.

---

## 2. Technology baseline (verify each item in Phase 0 — do not trust blindly)

| Area | Starting choice | Why / notes to verify |
|---|---|---|
| Language/UI | Kotlin, Jetpack Compose (Material 3), minSdk 31+, target/compile = latest stable SDK that supports Android 16 | Single-device app; no need for old-API compat. |
| Camera | **CameraX** (Preview + ImageAnalysis + ImageCapture) with **Camera2Interop** for metadata; **fall back to raw Camera2** if CameraX can't expose what we need | Logical multi-camera: lens switching should happen via `setZoomRatio` / `CONTROL_ZOOM_RATIO`. Need `CONTROL_ZOOM_RATIO_RANGE`, `LENS_INFO_AVAILABLE_FOCAL_LENGTHS`, `SENSOR_INFO_PHYSICAL_SIZE`, `LENS_INTRINSIC_CALIBRATION`, `LENS_FOCUS_DISTANCE`, `LENS_INFO_FOCUS_DISTANCE_CALIBRATION`, `LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID` per frame. |
| Optical flow & geometry | **OpenCV for Android from Maven Central** (4.9+ ships there) | Sparse **pyramidal Lucas–Kanade** on a feature grid for ego-motion (homography + RANSAC); **DIS optical flow** (`org.opencv.video.DISOpticalFlow`) on a downscaled frame for dense residual motion. |
| Sensors | Gyroscope via `SensorManager` (timestamp-aligned to frames) | Ego-motion prior; helps when the background has no texture (sky, water). |
| Detection | **LiteRT** (successor to TFLite) with GPU delegate, CPU fallback; optional Qualcomm NPU path later | Baseline model: **Ultralytics YOLO26n** exported to LiteRT `.tflite`. COCO covers person, bicycle, car, motorcycle, bus, truck, train, boat, airplane, bird, cat, dog, horse, cow, etc. |
| Open-vocabulary classes | **YOLOE-26** (text-prompted, vocabulary baked in at export) — verify it exports to LiteRT and runs on Android | COCO has **no** drone, helicopter, fish, trailer, floating plant. If YOLOE export is not viable on-device, fallback = fine-tune YOLO26n on a small custom dataset (Mark can do that in Colab/Kaggle). |
| Scene context | Sky / water / ground mask: start with a lightweight segmentation model (verify a LiteRT-compatible one) **or** YOLOE "sky"/"water" prompts; fallback heuristic (colour + position + low texture) | Chooses which class vocabulary is plausible and adjusts ego-motion handling (sky/water have weak texture). |
| Tracking | **OC-SORT or ByteTrack** re-implemented in Kotlin (they are small), Kalman state includes **scale and scale velocity** | OC-SORT handles non-linear motion/turns and occlusions better; ByteTrack keeps low-confidence boxes. Add **ego-motion compensation** of predicted boxes (apply the frame homography before association). |
| Re-identification / dedup | Appearance embedding per track (small CNN embedding, verify a LiteRT model) + class + spatio-temporal gating | Prevents re-capturing the same object after occlusion or leaving/re-entering the frame. |
| Storage | `MediaStore` → `Pictures/MotionScout/`, filename `YYYYMMDD_HHmmss_SSS_<class>_<trackId>.jpg`, EXIF + JSON sidecar; Room DB for session/capture log | |
| Build/CI | Gradle Kotlin DSL, version catalog, GitHub Actions building the debug APK as a downloadable artifact, running unit tests, and running a Python job for model validation | Mark installs the APK from the Actions artifact. |

**Device facts to confirm in Phase 0** (from public spec sheets — the camera HAL may expose something different to third-party apps):
- Main: 50 MP, 24 mm equiv., f/1.6, 1/1.55", OIS.
- Telephoto: 50 MP, 60 mm equiv. (2.5× optical), f/2.0, 1/2.76", OIS, close focus from ~10 cm.
- Ultrawide: 32 MP, 15 mm equiv., 120° FOV, f/2.2, 1/3.42".
- So optical zoom span relative to main ≈ 0.6× → 2.5× (≈ 4× from ultrawide to tele). Anything beyond 2.5× is digital.

**Known risk:** many Xiaomi/POCO builds don't expose the ultrawide/telephoto to third-party apps, or only via `CONTROL_ZOOM_RATIO` on the logical camera. Phase 0 must establish what is actually reachable before anything else is designed around it.

---

## 3. Phases

Each phase lists: **Goal → Tasks → Proof (automated) → Device checks (Mark) → If it fails, try → Don't**.

---

### PHASE 0 — Research & device feasibility probe

**Goal:** Turn every assumption in Section 2 into a verified fact for *this* phone, and produce a go/no-go for each feature.

**Tasks**
1. Web research (official sources first). Fill `docs/RESEARCH.md` with, for each item: what it is, exact version, Gradle/pip coordinates, license, source URLs, and a 2-line "how we'll use it":
   CameraX + Camera2Interop zoom/lens switching; Camera2 multi-camera API; OpenCV Android Maven artifact (DIS + LK + findHomography available in Java/Kotlin bindings?); LiteRT Android + GPU delegate (+ status of Qualcomm NPU acceleration); Ultralytics YOLO26 LiteRT export; YOLOE-26 export to LiteRT with custom vocabulary; a LiteRT sky/water segmentation option; a LiteRT re-ID/embedding model; OC-SORT and ByteTrack papers/reference code; pinhole distance estimation; scale-change time-to-contact.
2. Create the Android project skeleton (just enough to run the probe) + GitHub Actions workflow that builds the APK artifact.
3. Build a **Camera Probe** diagnostics screen that dumps to JSON (and shows on screen):
   - `getCameraIdList()`, each camera's `LENS_FACING`, `REQUEST_AVAILABLE_CAPABILITIES` (look for LOGICAL_MULTI_CAMERA), `getPhysicalCameraIds()`, hardware level;
   - `CONTROL_ZOOM_RATIO_RANGE` of the back logical camera (**min < 1.0 ⇒ ultrawide reachable**);
   - focal lengths, sensor physical size, pixel array size, intrinsics/distortion if present, min focus distance, focus distance calibration type;
   - supported output sizes for YUV_420_888 and JPEG (is full 50 MP exposed?);
   - live test: sweep zoom ratio from min to max in steps, and for each step log `LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID`, actual focal length in the capture result, and switch latency (ms from request to first frame at the new physical camera);
   - concurrent camera support (`getConcurrentCameraIds`) — can we keep a wide stream while the tele streams? (expected: probably not; record the answer);
   - LiteRT smoke test: load YOLO26n `.tflite`, run 50 inferences on GPU and on CPU, report median latency.
4. Write `docs/DECISIONS.md`: camera API choice, survey zoom, optical max zoom ratio, whether physical-camera switching is automatic, detection models, segmentation choice, re-ID choice, and the plan for each "not available" result.

**Proof (automated)**
- CI green; APK artifact produced.
- Unit test that parses a sample probe JSON into the `DeviceCameraProfile` data class (this class is what later phases use instead of hardcoding numbers).
- A Python CI job that exports/loads the chosen `.tflite` model(s) and runs them on 5 sample COCO images, asserting expected classes are detected (verifies the exact model file the app ships).

**Device checks (Mark)**
- Install APK → run Camera Probe → tap "Export JSON" → paste the JSON back to Claude Code.
- Report: did the preview visibly switch to ultrawide at min zoom and to telephoto near 2.5×?

**If it fails, try**
- No ultrawide via zoom ratio → test raw Camera2 on the logical camera with `CONTROL_ZOOM_RATIO`; then check if a physical ID can be targeted via `setPhysicalCameraId`. If still no → survey at 1.0× main and record the limitation.
- No telephoto → optical max becomes 1.0× main; "zoom" becomes sensor crop on the 50 MP main.
- YOLOE won't export/run → fine-tune plan (see Section 2) and ship YOLO26n first.

**Don't** design any later phase around a capability the probe didn't confirm.

**Gate:** Phase 0 is DONE only after Mark's probe JSON is committed to `docs/proof/phase0_probe.json` and `DECISIONS.md` reflects it.

---

### PHASE 1 — App shell, camera preview at widest FOV, debug HUD, clip recorder

**Goal:** Stable full-screen preview at the survey zoom with the frame pipeline skeleton.

**Tasks**
- Compose UI: full-screen preview, edge-to-edge, keep-screen-on, landscape + portrait handled (or lock one orientation and say which).
- Camera permission flow; storage via MediaStore (no legacy storage permission).
- Pipeline skeleton: `ImageAnalysis` (KEEP_ONLY_LATEST) at a fixed analysis resolution (e.g. 640×480 or 1280×720 — pick from probe data), timestamped frames, a single-threaded analysis executor, and a `FrameBus` other modules subscribe to.
- Debug HUD: FPS (preview & analysis), analysis latency, zoom ratio, active physical camera ID, thermal status.
- **Clip recorder (debug):** record N seconds of analysis frames (grayscale or YUV downscaled) + gyro samples + capture metadata to app storage as a replayable bundle; "Share bundle" button.
- `ReplaySource` that feeds a recorded bundle through the same pipeline (used by JVM/instrumented tests).

**Proof (automated)**
- Unit tests: frame timestamp alignment with gyro samples (synthetic), replay bundle write → read round-trip is lossless.
- CI green.

**Device checks**
- Preview opens at the survey zoom decided in Phase 0; HUD shows ≥ 25 FPS analysis at the chosen resolution; record a 10 s clip of a street/park with people/cars and share it (it becomes test data).

**Don't** add detection yet.

---

### PHASE 2 — Ego-motion-compensated optical flow & moving-object segmentation

**Goal:** From two consecutive frames, output a set of **moving-object blobs** (mask, bbox, mean residual flow), robust to the phone being handheld.

**Tasks**
1. **Ego-motion:** detect features on a grid (e.g. FAST/GFTT), track with pyramidal LK, fit a **homography with RANSAC** (background model). Fuse with gyro rotation as a prior/fallback when inliers are few (sky/water).
2. **Dense residual flow:** compute DIS flow on a downscaled frame (e.g. 320×240), subtract the flow predicted by the homography → residual flow.
3. **Motion mask:** threshold residual magnitude adaptively (noise-floor estimate per frame), temporal consistency over 2–3 frames, morphology, connected components → blobs with min-area filter.
4. **Per-blob features:** bbox, centroid, mean residual flow vector, area, and **area change rate** between frames (first, rough cue of approaching/receding).
5. Debug overlay: motion mask tint + flow arrows + blob boxes. Performance counters per stage.

**Proof (automated)**
- **Synthetic frame tests** (generated in JVM with OpenCV): textured background translated/rotated by a known homography + a square moving differently →
  - homography error < 1 px RMS on background corners;
  - moving blob detected with IoU ≥ 0.8 vs. ground truth;
  - **zero** blobs when only the camera moves (false-positive test);
  - a square that grows 5%/frame is reported with positive area-change rate.
- Replay test on Mark's recorded clip: pipeline runs end-to-end without crash; log number of blobs per frame (sanity range, not a hard metric).
- Timing test on replay: report per-stage ms (informational on CI).

**Device checks**
- Handheld, slowly panning across a static scene → few/no blobs. Person walking across → one stable blob. Analysis ≥ 20 FPS.

**If it fails, try:** lower DIS resolution / preset (ULTRAFAST), compute dense flow every other frame, move the hot loop to C++ via JNI, use gyro-only compensation when RANSAC inlier ratio is low.

---

### PHASE 3 — Detection, classification & scene context

**Goal:** Label moving objects with the app's taxonomy, using scene context; keep unlabeled movers as "unknown".

**Tasks**
1. Integrate LiteRT with GPU delegate (CPU fallback; record which one ran in the HUD). Letterbox preprocessing, decode outputs (YOLO26 is NMS-free end-to-end — verify the output format of the exact export you use).
2. Run detection at a lower rate than flow (e.g. every 2–3 frames, or immediately when a new blob appears); crop-and-detect around new blobs if small.
3. **Open-vocabulary layer:** YOLOE-26 (or fine-tuned model) for drone, helicopter, fish, trailer, floating plant, etc. Keep the vocabulary in one config file.
4. **Scene context** (sky / water / ground mask) at a low rate (e.g. 1–2 Hz). Assign each blob a region by majority overlap; use it to (a) re-weight class probabilities (a "car" in the sky is suspicious) and (b) pick the region-specific taxonomy.
5. **Fusion rule:** a detection is a *moving object* only if it overlaps a motion blob (IoU or mask overlap threshold) — static parked cars are ignored. A motion blob with no matching detection for K frames → class `unknown` (still tracked & capturable).
6. Map raw model classes → app taxonomy (`Taxonomy.kt`), including `other_animal`, `other`.

**Proof (automated)**
- Python CI: run the shipped `.tflite` files on a small labeled image set (include at least: person, car, bicycle, motorcycle, bus, truck, dog, cat, bird, airplane, boat, and — for the open-vocab model — drone, helicopter, fish); report per-class hit rate; fail if any core COCO class is missed on its easy sample.
- Kotlin unit tests with **golden tensors**: feed a saved raw output tensor into the decoder and assert boxes/classes match the Python reference within tolerance (proves the Kotlin postprocessing matches the model).
- Unit tests for fusion: static detection + no blob → ignored; blob + no detection → unknown after K frames; taxonomy mapping table fully covered.

**Device checks**
- Street scene: moving people/cars labeled; parked cars not labeled as moving. Point at sky with a bird/plane if available. Report detector latency (GPU vs CPU) from the HUD.

**Don't** block on perfect drone/fish accuracy — log it as a known limitation if data is lacking; the unknown-mover path must still capture them.

---

### PHASE 4 — Tracking, 3D motion vector & prediction (including turns)

**Goal:** Stable IDs per object, a per-object **3D motion vector**, and a forecast of future position that survives turns and short occlusions.

**Tasks**
1. Implement **OC-SORT** (or ByteTrack — choose in DECISIONS.md with reasons) in Kotlin. Kalman state at minimum: `[cx, cy, s, r, vx, vy, vs]` (s = scale/area, r = aspect). Before association, **warp predicted boxes with the frame's ego-motion homography**.
2. Turn handling: OC-SORT's observation-centric re-update + velocity-direction consistency; optionally an IMM (constant-velocity + coordinated-turn) if tests show CV alone loses turning objects.
3. **3D motion vector per track** (camera frame):
   - angular velocity from compensated pixel velocity ÷ focal length in px;
   - radial component from **scale rate**: `Ż/Z ≈ −(ds/dt)/s` (for linear size); expose **time-to-contact** `τ = s / (ds/dt)` and a flag APPROACHING / RECEDING / LATERAL;
   - once distance Z is known (Phase 5) convert to metric `(Vx, Vy, Vz)` m/s.
4. **Predictor API:** `predict(trackId, dtMs) → box + covariance`. Used by zoom (Phase 6) and capture crop.
5. Track lifecycle: tentative → confirmed (≥ N hits) → lost (kept M frames for re-association) → deleted.
6. Overlay: track ID, class, arrow for 2D velocity, "▲/▼" for approaching/receding, predicted path dots for the next ~1 s.

**Proof (automated)**
- Synthetic trajectory tests (no images needed): straight line, constant-turn arc, stop-and-go, approaching (growing), receding (shrinking), 10-frame occlusion. Assert: ID kept (0 switches), 0.5 s-ahead prediction error < X% of box diagonal (pick X, justify it, record it), correct APPROACHING/RECEDING label ≥ 95% of frames after warm-up.
- Same tests with a simulated camera pan (homography applied) → still 0 ID switches.
- Replay on Mark's clips: report ID switches per minute (informational) and dump a CSV of tracks.

**Device checks**
- Person walks toward the phone → "approaching" and τ decreasing; walks away → "receding". Person walks behind a tree/car and reappears → same ID.

---

### PHASE 5 — Distance estimation

**Goal:** A distance estimate (with uncertainty) for every confirmed track.

**Tasks**
1. Per physical camera & zoom ratio, compute **focal length in pixels** of the analysis stream: from `LENS_INTRINSIC_CALIBRATION` if available, else `f_mm / sensor_width_mm × image_width_px`, adjusted for zoom ratio crop and the analysis-stream scaling. All numbers from `DeviceCameraProfile`, never hardcoded.
2. **Size-prior estimate:** `Z = f_px × H_real / h_px`, with per-class priors and spread (e.g. person height ~1.7 m ± 0.15, car height ~1.5 m, car length ~4.5 m, bus height ~3 m, etc. — put the table in config and cite sources for each prior). Use the dimension least affected by pose.
3. **Focus-distance estimate:** when zoomed (especially on the telephoto), read `LENS_FOCUS_DISTANCE` (diopters → metres) after AF settles on the object (set AF region on the object box); use only if `FOCUS_DISTANCE_CALIBRATION` is APPROXIMATE or CALIBRATED; otherwise ignore and say so.
4. **Fusion:** inverse-variance weighting of the two, then feed Z into the track's state (smooth over time). Zooming in improves `h_px` resolution → re-estimate after zoom (this is the "use the zoom to approximate distance" requirement).
5. Display distance ± uncertainty on the overlay and in capture metadata.

**Proof (automated)**
- Unit tests: focal-px computation against hand-computed values for each lens from the probe JSON; pinhole math; diopter conversion; fusion weights; zoom-ratio scaling.
- Synthetic test: render a box of known real size at known distances through the camera model → recovered Z within 2% (pure math check).

**Device checks (with a tape measure)**
- Person standing at 5 m, 10 m, 20 m (and 40 m if possible): Mark reports app distance at survey zoom and after auto-zoom. Record the table in `PHASE_5.md`. Target: within ±25% for a standing adult at 5–20 m (adjust only with a written reason). Also report whether focus-distance readings were usable.

---

### PHASE 6 — Auto-zoom, capture & virtual zoom (state machine)

**Goal:** When a new object is confirmed, zoom optimally, capture, crop, save, and return to survey.

**Key physics to respect:** camera zoom crops **around the frame centre**, so an object near the edge leaves the frame as you zoom in. The maximum safe zoom depends on the object's **predicted** position at the moment the zoomed frame arrives.

**Tasks**
1. **State machine:** `SURVEY → CANDIDATE (new confirmed track, not in seen-gallery) → ZOOMING → CAPTURING → COOLDOWN → SURVEY`. Priority queue when several new objects appear (e.g. closest-to-centre first, or fastest-leaving-frame first — choose and document). Timeout on every state.
2. **Zoom solver:** given predicted box at `t + latency + lens_switch_time` (from Phase 0 measurements), its covariance, and a safety margin, find the max zoom ratio `z` such that the predicted box (expanded by k·σ) stays inside the centred FOV of size `1/z`. Clamp to `[survey_zoom, optical_max]` where optical_max = telephoto ratio from the probe. If the object is too far off-centre for any zoom > survey, show an on-screen arrow asking Mark to aim at it (and still capture at survey zoom as fallback).
3. While ZOOMING, keep tracking (the image scale changes — re-scale track states by the zoom-ratio change and lens change so IDs are not lost).
4. **Capture:** `ImageCapture` at the largest resolution the probe confirmed, minimal-latency mode. Map the predicted object box from analysis coordinates → still coordinates (account for aspect ratio, crop region, rotation).
5. **Virtual zoom:** crop the still around the box + margin (e.g. 20%), upscale only if needed for a minimum output size; save **both** the crop and (setting) the full still.
6. **Save:** `Pictures/MotionScout/YYYYMMDD_HHmmss_SSS_<class>_<trackId>.jpg`, EXIF (timestamp, zoom ratio, focal length, GPS only if Mark enables it), JSON sidecar: class + confidence, region (ground/sky/water), distance ± σ, 3D velocity, approaching/receding, zoom used, physical camera ID, box in full image.
7. Mark track as **captured** in the seen-gallery (Phase 7) → COOLDOWN → zoom back to survey.

**Proof (automated)**
- Zoom-solver unit tests: object centred & slow → optical max; object near edge → low zoom; fast object heading out → lower zoom than same object heading in; result never exceeds optical max; never < survey zoom.
- State-machine tests with a fake camera controller: happy path, object lost mid-zoom → abort to SURVEY without saving garbage, two simultaneous new objects → both captured in order, timeouts.
- Coordinate-mapping tests: known box in analysis frame → correct box in still for each aspect ratio/rotation combo.
- Saved-file test (instrumented or Robolectric): filename format, EXIF fields, sidecar schema.

**Device checks**
- Person walking across at ~10 m: app zooms, captures, crop contains the whole person, returns to survey. Report the zoom ratio used and attach 3 example crops (or describe them). Same with a car if possible.

---

### PHASE 7 — "Never check the same object twice" (dedup & gallery)

**Goal:** Each real-world object is captured once per session, even after occlusion, leaving and re-entering the frame, or a lens switch.

**Tasks**
- Appearance embedding per track (LiteRT re-ID/embedding model chosen in Phase 0), averaged over its best frames.
- `SeenGallery` (Room): trackId, class, embedding, last box/position/time, captured file.
- Matching rule for a new track: same class family + embedding cosine similarity ≥ threshold + spatio-temporal plausibility (could it have travelled there given its last velocity?) → treat as already captured.
- Settings: session reset button; "allow re-capture after N minutes" (default off).

**Proof (automated)**
- Unit tests with synthetic embeddings: same object re-entering → matched; different object same class → not matched; impossible jump in position/time → not matched.
- Replay test on a clip where someone leaves and re-enters → 1 capture.

**Device checks**
- Person walks out of frame and back in → still only one photo. Two different people → two photos.

---

### PHASE 8 — Performance, thermal & robustness

**Goal:** Runs for 15+ minutes without crashing, overheating badly or leaking memory.

**Tasks**
- Profile each stage; target ≥ 20 FPS flow+tracking, detection ≥ 8–10 Hz. Move to C++/NDK only what profiling proves is hot.
- Try the Qualcomm NPU acceleration path in LiteRT (verify current status/docs first) with automatic fallback to GPU → CPU.
- Listen to `PowerManager` thermal status: degrade gracefully (lower detection rate, lower flow resolution) and show it in the HUD.
- Lifecycle: background/foreground, screen off, permission revoked, camera in use by another app, low storage.
- Crash-safe logging to a rotating file; Diagnostics → export logs.

**Proof**
- Unit tests for the degradation policy. CI green.
- **Device soak:** 15-minute run on a street; Mark exports the metrics JSON (FPS over time, thermal states, memory, captures). Record it in `PHASE_8.md`.

---

### PHASE 9 — UI polish & settings

**Tasks**
- Overlay toggles (mask, flow, boxes, IDs, vectors, predictions, distance).
- Gallery screen of captures with sidecar info; delete/share.
- Settings: enabled classes per region, motion sensitivity, min object size, max zoom cap, save full still yes/no, re-capture policy, GPS in EXIF on/off.
- About screen with model/library versions and licenses (from RESEARCH.md).

**Proof**
- Compose UI tests for settings persistence and gallery listing. Device walkthrough by Mark.

---

## 4. Files you must maintain

- `docs/MASTER_PROMPT.md` — this file (don't edit requirements without Mark's OK).
- `docs/RESEARCH.md` — every technology, version, source URL.
- `docs/DECISIONS.md` — every choice + reason + rejected alternatives.
- `docs/STATUS.md` — phase table: `Phase | Status (TODO / IN PROGRESS / AWAITING DEVICE VERIFICATION / DONE) | Proof link | Known limitations`.
- `docs/proof/PHASE_N.md` — real test output, CI run link, device results.
- `docs/DEVICE_CHECKS.md` — the exact checklist Mark should run for the current phase, written so he can follow it on the phone without reading code.

## 5. How to talk to Mark

- At the end of each phase: summary (≤ 10 lines), the device checklist, and exactly what to paste back (e.g. "Diagnostics → Export → paste JSON").
- Ask questions only when a decision changes the design and can't be resolved from docs or the probe. One question at a time, with your recommended answer.

**Start now with PHASE 0.**
