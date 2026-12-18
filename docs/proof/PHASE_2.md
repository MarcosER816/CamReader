# PHASE 2 proof — Ego-motion-compensated optical flow & moving-object segmentation

Status: **AWAITING DEVICE VERIFICATION** (automated proof complete; device checks M1–M4 in [DEVICE_CHECKS.md](../DEVICE_CHECKS.md) are Mark's).

- Code: commit `aa798b5`, version `0.2.0-phase2`.
- CI: run [50401764807](https://github.com/MarcosER816/CamReader/actions/runs/50401764807), green. It reports
  **81 tests, 0 failures, 0 errors, 2 skipped** (`PrivateClipLocalTest`, which needs Mark's private clip and runs only locally).
  The APK artifact is `motionscout-debug-apk`.
- `./gradlew assembleDebug testDebugUnitTest lintDebug` is clean locally: no Kotlin warnings and no new lint findings.
- Design, calibration and limitations: D-032, D-033, D-034.

## What was built (`app/src/main/java/com/motionscout/motion/`)
| Task | Where |
|---|---|
| 1. Ego-motion: GFTT corners on an 8×6 grid, pyramidal LK with a forward-backward check, RANSAC homography. The gyro rotation is the LK prior and the fallback when inliers are few. | `EgoMotionEstimator`, `GyroHomography` (`Intrinsics`, `GyroAxes`), `MotionEngine` |
| 2. Dense residual flow: DIS ULTRAFAST (finest scale 1) at 320×240, minus the homography-predicted flow | `ResidualFlow` |
| 3. Motion mask: per-frame noise floor (median + 5·MAD), aperture-aware magnitude, photometric gate, temporal support from 2 frames, morphology, connected components, area ≥ 40 px. Blobs are reported after 3 matched frames. | `MotionSegmenter`, `BlobAssociator` |
| 4. Per-blob features: bbox, centroid, area, mean residual flow, area-change rate (log-area slope over ≤ 6 frames), id, age | `Blob`, `BlobAssociator` |
| 5. Debug overlay: mask tint, flow arrows, confirmed and candidate boxes; HUD lines; per-stage ms; export | `ui/MotionOverlay.kt`, `OverlayGeometry`, `StageTimer`/`StageStats`, `MotionWorker`, `SurveySession.exportReport` (`motion`) |

The engine runs on its own thread and always takes the newest frame, so it cannot slow the camera pipeline (D-034).

## Automated proof (output from CI run 50401764807, `unit-test-results` artifact)

### Synthetic frames (JVM + OpenCV): `MotionSyntheticTest` (7 tests)
A multi-scale textured background is moved by a known homography each frame: rotation 0.3°, shift (2, 1) px, scale 1.002 and
a small perspective term. A textured 40×40 square moves by (+3, −1.5) px per frame relative to the frame.

| Requirement | Result |
|---|---|
| Homography error < 1 px RMS on the background corners | `homography corner RMS px per frame: [0.059, 0.065, 0.029, 0.021, 0.064, 0.030, 0.059, 0.029, 0.029, 0.023, 0.026]`; max 0.065 px ✅ |
| Moving blob IoU ≥ 0.8 vs ground truth | `moving square IoU per frame: [0.827, 0.846, 0.827, 0.846, 0.827, 0.846, 0.827, 0.846, 0.827, 0.846]`; exactly 1 blob per frame, the same id throughout ✅ |
| (extra) Blob flow vs the true residual | `blob flow error vs true residual (px): [0.48, 0.36, 0.51, 0.34, 0.49, 0.36, 0.56, 0.27, 0.42, 0.35]`; mean 0.42 < 0.7 ✅ |
| ZERO blobs when only the camera moves | 30 frames of rotation 0.5°/frame, shift (3, −2) px/frame and scale 1.004/frame give `camera-only blobs per frame: [0, 0, … 0]` (threshold at its 0.60 px floor) ✅. The same with Gaussian sensor noise σ = 4: 0 blobs ✅ |
| A square growing 5 %/frame reports a positive area-change rate | `area rate, growing 5%/frame: [0.109, 0.083, 0.111, 0.078, 0.103, 0.113, 0.135, 0.135, 0.143, 0.105]` (true value +0.1025) ✅. Shrinking: `[-0.117, -0.054, -0.100, -0.073, -0.076, -0.098, -0.269, -0.186, -0.114, -0.194]` ✅ |
| (extra) Gyro fallback | Sky-like scene (10 % textured): RANSAC is rejected, so every frame uses the GYRO method and reports the gyro homography (corner difference < 1e-6 px). Without a gyro the method is NONE and no false blobs are reported ✅ |
| (extra) Gyro prior never overrides a good homography | ✅ |

A blob is first reported at frame 4: frame 0 has no pair, frame 1 has no mask history, and the blob must then be matched for 3 frames.

### Replay on Mark's clip
**In CI, image-free (`MotionPhoneClipTest`, 3 tests).** The committed bundle keeps the real timestamps, metadata and gyro.
`phase1_image_homographies.txt` keeps the 300 camera homographies measured on the real images (numbers only).
- Image-free bundle replayed through `FrameBus`: 301 frames seen, no crash, nothing reported ✅.
- **Mark's real camera motion** (his 300 homographies) applied to a synthetic texture, with his real timestamps, metadata and gyro:
  ```
  walker=false frames=300 ego={HOMOGRAPHY=300} blobsPerFrame=SummaryStat(n=300, min=0.0, median=0.0, p95=0.0, max=0.0)
  walker=true frames=300 ego={HOMOGRAPHY=300} blobsPerFrame=SummaryStat(n=300, min=0.0, median=1.0, p95=1.0, max=1.0)
  walker: exactly one blob on 174 of 174 frames; ids {2=174}; blobs outside the walk 0
  ```
  Only the camera moving gives 0 blobs. A 20×40 px "walker" moving 1.5 px/frame through the scene gives one blob, with one id,
  on every frame of its walk ✅.
- Gyro calibration regression: `pairs with motion: 111; median corner error px: none 2.84, axes [2, 1, 3] +8 ms 0.82, no offset 0.99, next best [2, 1, -3] 1.60` ✅

**Locally, on the full clip with images (`PrivateClipLocalTest.replayRealClip`).** The images are not committed; the full
per-frame log is [phase2_real_clip_blobs.txt](phase2_real_clip_blobs.txt).
```
frames=300 ego={HOMOGRAPHY=300} blobsPerFrame=SummaryStat(n=300, min=0.0, median=0.0, p95=1.0, max=2.0)
```
- It runs end-to-end without a crash, and blobs are logged per frame ✅.
- Mark walks with the phone pointed at the floor. Frames 0–156 have no blobs. Every blob in frames 157–300 is on his own legs or
  feet: 12 tracks, the longest 22 frames, checked by eye on the local images.
- The first version, without the aperture-aware magnitude or 3-frame confirmation, reported a median of 2 false blobs per frame
  on floor-tile grout lines (D-034).

### Public street clips: `MotionPublicClipsTest`
These are the four clips from `testdata/public` (D-028), each run clean, with noise σ 8, darkened ×0.4, with motion blur 4, and
with 10 % drops plus jitter. Excerpt; the full output is in the CI artifact.
```
alewife_intersection [clean]: frames 119, ego {HOMOGRAPHY=119}, frames with blobs 115, blobs/frame median 2.0 max 4.0, tracks 22 (longest 49 frames), total ms median 10.37
alewife_intersection [noise σ8]: … frames with blobs 82 … tracks 28 (longest 25 frames)
red_light_cyclist [clean]: frames 119, ego {HOMOGRAPHY=119}, frames with blobs 115, blobs/frame median 3.0 max 5.0, tracks 27 (longest 68 frames), total ms median 10.36
red_light_cyclist [drops 10% + jitter]: frames 105 … tracks 23 (longest 84 frames)
crosswalk_close_call [clean]: frames 119, ego {HOMOGRAPHY=119}, frames with blobs 110, blobs/frame median 3.0 max 8.0, tracks 60 (longest 34 frames)
appleton_mass_ave [clean]: frames 119, ego {HOMOGRAPHY=119}, frames with blobs 5, blobs/frame median 0.0 max 2.0, tracks 3 (longest 3 frames)
```
- **Asserted (cameras that don't move: alewife, red_light):** every variant tracks a moving car for ≥ 20 frames ✅. I checked the
  boxes by eye on a contact sheet: they are on the moving cars.
- **Informational (filmed while riding):** crosswalk reports the rider's handlebar and hand, which do move relative to the scene.
  Appleton barely finds the truck being followed (forward-motion parallax; D-034 limitation).

### Overlay mapping: `OverlayGeometryTest` (4 tests)
Sensor → upright rotation (90/180/270), letterboxed fit, boxes, vectors and mask pixels ✅.

### Timing on replay (informational; JVM on the CI runner, x86-64; per stage, ms median / p95)
These are from Mark's real camera motion with the walker (`MotionPhoneClipTest`):

| Stage | median | p95 |
|---|---|---|
| convert (resize 320×240) | 0.01 | 0.01 |
| features (GFTT grid) | 1.07 | 1.31 |
| lk (forward + backward) | 2.37 | 2.80 |
| homography (RANSAC) | 0.25 | 0.29 |
| dis | 1.53 | 1.79 |
| residual | 0.60 | 0.76 |
| threshold (aperture + photometric gate) | 3.91 | 4.20 |
| temporal | 0.56 | 0.59 |
| morphology | 0.06 | 0.07 |
| components | 0.35 | 0.38 |
| blobs | 0.03 | 0.09 |
| arrows | 0.09 | 0.10 |
| **total** | **10.89** | **12.06** |

On the real clip locally (x86-64 sandbox) the total is median 10.65 ms and p95 18.77 ms. These are desktop numbers; the phone's
rate is device check M3 (≥ 20 fps means ≤ 50 ms per frame on the motion thread).

## Device results
Not yet: waiting for Mark (M1–M4, plus the Phase 1 re-check).
