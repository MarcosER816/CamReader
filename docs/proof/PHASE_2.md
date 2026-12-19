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

## Device results, round 1 (Mark, 2026-12-18, build `3cec075`)
Reports: [phase2_report_run1.json](phase2_report_run1.json), [phase2_report_run2.json](phase2_report_run2.json). Two
10 s indoor clips were also recorded; they show the inside of a home, so they are not committed.

| Check | Result |
|---|---|
| M1 handheld pan | Mark: red boxes "where the objects were big, but not where they were small" |
| M2 walker, one stable box | Mark: "No, and yes, flicker" ❌ |
| M3 motion ≥ 20 fps | Mark: 30. Report: `fpsNow` 29.7, 9,651 frames analysed, 15 skipped, 0 errors ✅ |
| Ego-motion | HOMOGRAPHY on 9,271 frames, GYRO fallback on 371 (3.8 %) |
| Motion time on the phone | total median 28.7 ms, p95 34.0 ms; **threshold stage median 19.4 ms** (now vectorised, D-035) |
| Phase 1 re-check | Mark: "yes, it's done". Lens 3 on 9,640 of 9,663 frames (23 frames on lens 2 right after reopening; zoom re-applied 5×) ✅ |

## Round 2: small objects and stable boxes (D-035; code `8c25ce1`, version `0.2.1-phase2`)
Mark asked for small changing objects to be found "1000 % better", or for a proof that it can't be done, and for the
flicker to be fixed.

**What changed:** a small-object change detector at the full analysis resolution; distance gating, coasting and merging in the
association; the threshold stage vectorised (D-035).

### `SmallObjectBenchmarkTest` (CI)
Setup: 640×480, Mark's real hand-held camera motion, sensor noise σ 3, dark squares at sub-pixel positions. Recall is the
fraction of frames 12–79 with a confirmed box on the object; each cell reads old → new.
```
side  | 0.5 px/f    | 1.0 px/f    | 2.0 px/f    | 4.0 px/f
   2  | 0.00 → 1.00  | 0.00 → 1.00  | 0.00 → 1.00  | 0.00 → 1.00
   3  | 0.00 → 1.00  | 0.00 → 1.00  | 0.00 → 1.00  | 0.00 → 1.00
   4  | 0.00 → 1.00  | 0.00 → 1.00  | 0.00 → 1.00  | 0.00 → 1.00
   6  | 0.00 → 1.00  | 0.00 → 1.00  | 0.00 → 1.00  | 0.09 → 1.00
   8  | 0.00 → 1.00  | 0.00 → 1.00  | 0.00 → 1.00  | 0.76 → 1.00
  12  | 0.00 → 0.88  | 0.00 → 0.94  | 0.06 → 1.00  | 0.94 → 1.00
  16  | 0.00 → 0.96  | 0.00 → 0.90  | 0.32 → 0.99  | 1.00 → 1.00
  24  | 0.00 → 0.97  | 0.00 → 0.94  | 0.12 → 0.91  | 0.91 → 0.87
False blobs per frame, camera motion only: OLD 0.000, NEW 0.000
False blobs per frame with an object, mean over all runs: OLD 0.000, NEW 0.000
Total ms per frame (median, JVM): OLD 9.7, NEW 19.7
Smallest side found on ≥ 80 % of frames at every speed: OLD null px, NEW 2 px
Objects ≤ 8 px: mean recall OLD 0.043 → NEW 1.000
```
The test asserts:
- the mean over objects ≤ 8 px is ≥ 10× the old value (it is 23×);
- every cell ≤ 8 px is ≥ 0.85;
- no cell is worse than the old version by more than 0.06;
- there are 0 false blobs with only the camera moving.

**Optical-flow variants (Mark's question):** the table is in D-035. Flow at the full 640×480 resolution reaches 69.5 % on
objects ≤ 8 px at 48.7 ms per frame. Flow at 320 plus change detection reaches 100 % at 19.2 ms.

All earlier proofs still pass unchanged: homography RMS ≤ 0.065 px, IoU 0.827/0.846, 0 camera-only blobs, area rate, and
walker 174/174 frames with one id.

### Mark's clips (local)
Old engine vs new; the clips themselves are not committed.

| Clip | Old | New |
|---|---|---|
| Corridor, far figure | box on the figure on 0 frames | box on the figure on 53 of 300 frames (when its hands move); 13 frames with a box elsewhere (lamp flicker) |
| Waving arm, frames 60–299 | shown 204/240, 8 drop-outs, 66 ids | shown 212/240, 6 drop-outs, 40 ids |
| Walking, legs (frames 157–299) | shown 106/143, 9 drop-outs | shown 142/143, 1 drop-out |

### Timing at 640×480 (JVM, per-stage median ms)
convert 0.07, features 1.24, lk 2.15, homography 0.27, dis 1.58, residual 0.99, threshold 2.33, temporal 0.73,
morphology 0.08, components 0.23, change 9.76 (prep 1.00, warp 3.57, valid 0.17, stats 2.22, thr 1.95, cc 0.56),
blobs 0.01, arrows 0.12, **total 19.74**.

### What can't be improved further, and why
These are in D-035 with numbers:
- **Pixel size:** at 100 m a person is 1.4 × 4.8 px.
- **Motion has to exceed the registration error:** the corridor figure moves 0.2–0.4 px/s, while the doorframe around it
  drifts 0.5–2 px/s.
- **Parallax** from near objects while the camera translates.
- **The analysis stream** used 3.8 % of the ultrawide's pixels (640×480 of 3280×2464). Raised to 1280×960 (15 %) in round 3 (D-036).

## Round 3: 1280×960 analysis (D-036; version `0.2.2-phase2`)
### `SmallObjectBenchmarkTest.higherResolutionFindsSmallerObjects` (CI; real output, local run 2026-12-19)
```
1280×960 frames. Recall, side px at 1280 × speed px/frame at 1280; change detection at 640 → at 1280
   1  | 0.00 → 0.00  | 0.00 → 0.50  | 0.00 → 0.71  | 0.00 → 0.87
   2  | 0.00 → 0.93  | 0.43 → 1.00  | 0.87 → 1.00  | 0.88 → 1.00
   3  | 0.60 → 0.99  | 1.00 → 1.00  | 1.00 → 1.00  | 1.00 → 1.00
   4  | 0.99 → 0.99  | 1.00 → 1.00  | 1.00 → 1.00  | 1.00 → 1.00
False blobs per frame, camera motion only: change at 640 0.000, at 1280 0.000
Mean recall, objects 1–4 px at 1280: change at 640 0.610 → at 1280 0.873
```
Columns are speeds 0.5, 1, 2, 4 px/frame. Assertions: mean recall improves; 2 px objects ≥ 0.85 at every speed;
camera-only false blobs ≤ 0.02.

### Time at 1280 (JVM, x86-64, median ms per frame)
All four baselines at 1280: **35–40 ms** (change concurrent with flow), 39.8 ms on one thread; at 640: 17.8 ms.
Stages: change.warp 10.8, change.stats 6.5, change.thr 4.8, change.prep 3.6, change.cc 1.9; the flow stage (≈ 12 ms)
runs during the change stage.

### Shortcuts measured and rejected (`splitVariants`, `MOTIONSCOUT_SPLIT_EXPERIMENT=1`)
```
== all baselines at 1280, one detector: total ms median 39.6, camera-only false blobs 0.000; 1px@0.5: 0.00, 1px@1.0: 0.50, 2px@0.5: 0.93, 2px@1.0: 1.00, 3px@0.5: 0.99, 2px@4.0: 1.00
== split, long pairs at 640: total ms median 31.2, camera-only false blobs 0.000; 1px@0.5: 0.00, 1px@1.0: 0.00, 2px@0.5: 0.00, 2px@1.0: 0.99, 3px@0.5: 0.79, 2px@4.0: 1.00
== split, long pairs at 1280 (own thread): total ms median 41.9, camera-only false blobs 0.000; 1px@0.5: 0.00, 1px@1.0: 0.49, 2px@0.5: 0.93, 2px@1.0: 1.00, 3px@0.5: 0.99, 2px@4.0: 1.00
== split, long pairs at 1280 every 2nd frame: total ms median 31.0, camera-only false blobs 0.000; 1px@0.5: 0.00, 1px@1.0: 0.01, 2px@0.5: 0.00, 2px@1.0: 0.97, 3px@0.5: 0.68, 2px@4.0: 1.00
```
Full suite: 86 tests, 0 failures, lint clean. CI run 50422573099 green on `e190537`; APK artifact `motionscout-debug-apk` of that run.

## Round 4: change stage on the GPU (D-037; version `0.2.3-phase2`)
### `GpuChangeTest` (CI; shaders on Mesa llvmpipe through LWJGL; real output, local run 2026-12-19)
```
GPU: gpu: llvmpipe (LLVM 20.1.2, 256 bits) | OpenGL ES 3.2 Mesa 25.2.8-0ubuntu0.24.04.5
changed px: CPU 5150, union 5150, differing 0 (0.000 % of union)
noise s: max relative difference 0.0000; tolerance ε per tile: max difference 0.0149 px
blobs: CPU 121, GPU 121, CPU blobs with a GPU blob within 1 work px: 121
1 px @ 1.0 px/f: recall CPU 0.50, GPU 0.50; false blobs/frame CPU 0.000, GPU 0.000
2 px @ 0.5 px/f: recall CPU 0.93, GPU 0.93; false blobs/frame CPU 0.000, GPU 0.000
2 px @ 2.0 px/f: recall CPU 1.00, GPU 1.00; false blobs/frame CPU 0.000, GPU 0.000
3 px @ 0.5 px/f: recall CPU 0.99, GPU 0.99; false blobs/frame CPU 0.000, GPU 0.000
4 px @ 4.0 px/f: recall CPU 1.00, GPU 1.00; false blobs/frame CPU 0.000, GPU 0.000
camera only, GPU: false blobs/frame 0.000
self-test: ... frames=40, changedPxCpu=4129, changedPxUnion=4129, differingPx=1, blobsCpu=138, blobsGpu=138, blobsMatched=138, pass=true
```
- `gpuMaskMatchesCpu`: 40 frames at 1280×960, handheld-like camera, two small movers. Asserts ≤ 1 % differing mask
  pixels, noise within 1 %, tile tolerance within 0.02 px, ≥ 97 % of blobs matched.
- `gpuEngineFindsSameSmallObjects`: the whole engine with the GPU stage vs the CPU stage on the D-036 benchmark.
- `selfTestPasses`: the self-test the phone runs (probe section `GPU_CHANGE`).
- The Mesa times (GPU ≈ 1.5× the CPU) are a software rasteriser on the build machine's CPU and say nothing about the
  Adreno 830. The phone's own times come from the probe section and the HUD.
- The comparison found a CPU rounding bug (30 edges read as 29.999998; D-037), fixed; the benchmark results above are
  unchanged by the fix.

Full suite: 89 tests, 0 failures, 2 skipped (local-only clip tests), lint clean. CI run 50430263310 green on `b766f5b` (GpuChangeTest: 3 tests, 0 skipped, on Mesa in CI); APK artifact `motionscout-debug-apk` of that run.

## Round 5: GPU review and faster passes (D-038; version `0.2.4-phase2`)
### Exactness (CI; Mesa llvmpipe; real output, local run 2026-12-19)
```
GPU: gpu: llvmpipe (LLVM 20.1.2, 256 bits) | OpenGL ES 3.2 Mesa 25.2.8-0ubuntu0.24.04.5, prep fused
changed px: CPU 5150, union 5150, differing 0 (0.000 % of union)
blobs: CPU 121, GPU 121, ...; frames with an identical blob list (same order): 38 of 38
GPU: gpu: llvmpipe ..., prep three_pass
changed px: CPU 5150, union 5150, differing 0 (0.000 % of union)
blobs: CPU 121, GPU 121, ...; frames with an identical blob list (same order): 38 of 38
44 % of the view changed: 118422 changed px (list holds 76800): full-mask path, same mask and blobs as the CPU
sparse regions = OpenCV regions on 30 random masks (9171 regions)
```
Engine benchmark with the GPU stage: recall CPU = GPU in every cell (1 px @ 1.0: 0.50; 2 px @ 0.5: 0.93; …), 0 false
blobs. The CPU benchmarks (640 and 1280) are unchanged by the fixed blob order.

### Time on Mesa (software GPU on the build machine, idle machine; says nothing certain about the Adreno 830)
| | before (0.2.3) | after (0.2.4) |
|---|---|---|
| GPU change step, median per frame (self-test) | 44 ms | 25 ms |
| per pass | not measured | prep 7.9 (3-pass; fused 23.3), sample 4.9, params 0.3, final 11.3, read-back 0.07 |
| CPU side: regions | ≈ 2 ms (full-frame scan) | 0.18 ms (list of changed pixels) |

Full suite: 91 tests, 0 failures, 2 skipped (local-only clip tests), lint clean. CI run 50436906112 green on `40b3595` (GpuChangeTest 4 tests and SparseRegionsTest ran, 0 skipped); APK artifact `motionscout-debug-apk` of that run.

## Round 6: old frames as a texture array read with `textureGather` (D-039; version `0.2.5-phase2`)
### Exactness (Mesa llvmpipe; real output, local run 2026-12-19)
```
GPU: gpu: llvmpipe (LLVM 20.1.2, 256 bits) | OpenGL ES 3.2 Mesa 25.2.8-0ubuntu0.24.04.5, prep fused, warp buffer
changed px: CPU 5150, union 5150, differing 0 (0.000 % of union)
blobs: CPU 121, GPU 121, CPU blobs with a GPU blob within 1 work px: 121; frames with an identical blob list (same order): 38 of 38
GPU: gpu: llvmpipe ..., prep fused, warp texture
changed px: CPU 5150, union 5150, differing 0 (0.000 % of union)
blobs: CPU 121, GPU 121, CPU blobs with a GPU blob within 1 work px: 121; frames with an identical blob list (same order): 38 of 38
GPU: gpu: llvmpipe ..., prep three_pass, warp buffer
changed px: CPU 5150, union 5150, differing 0 (0.000 % of union)
blobs: CPU 121, GPU 121, ...; frames with an identical blob list (same order): 38 of 38
GPU: gpu: llvmpipe ..., prep three_pass, warp texture
changed px: CPU 5150, union 5150, differing 0 (0.000 % of union)
blobs: CPU 121, GPU 121, ...; frames with an identical blob list (same order): 38 of 38
gpu: llvmpipe ..., prep three_pass, warp buffer: 44 % of the view changed: 118422 changed px (list holds 76800): full-mask path, same mask and blobs as the CPU
gpu: llvmpipe ..., prep three_pass, warp texture: 44 % of the view changed: 118422 changed px (list holds 76800): full-mask path, same mask and blobs as the CPU
self-test: ... prep three_pass, warp buffer ... warpTimesMs={BUFFER=14.655653, TEXTURE=19.171201}, warpCheck=texture = buffer (75996 of 1228800 px changed in the check), pass=true
```
First-frame check, shown to work: with two gather taps swapped on purpose (one local run, not committed), the check
said `texture differs from buffer: 227 px, statistics differ; using buffer`, the stage reported
`warp buffer (texture check failed)` and its mask still matched the CPU (1 px differs, as before).

### Time on Mesa (software GPU; texture sampling is done in software there, so this says nothing about the Adreno 830)
| | warp buffer | warp texture |
|---|---|---|
| first-frame timing, warp passes (+ copy for texture), median | 14.7 ms | 19.2 ms |
| GPU change step, summed over 40 frames, prep three_pass | 892 ms | 1025 ms |
| GPU change step, summed over 40 frames, prep fused | 1434 ms | 1544 ms |

So Mesa keeps the buffer variant. On the phone the HUD line `change stage:` says which variant the Adreno chose. The
probe's `gpu change` JSON has both timings (`warpTimesMs`) and the check (`warpCheck`).

Full suite: 91 tests, 0 failures, 2 skipped (local-only clip tests); GpuChangeTest 4 tests (now covering all prep × warp
pairs) and SparseRegionsTest ran, 0 skipped; lint 0 errors (10 warnings, all about versions or the manifest, none in
the GPU code). CI run 50442161449 green on `892ecec` (GpuChangeTest 4 tests ran on Mesa, 0 skipped; there
`warpTimesMs={BUFFER=11.677775, TEXTURE=13.526245}`, `warpCheck=texture = buffer (75996 of 1228800 px changed in the
check)`); APK artifact `motionscout-debug-apk` of that run.

## Round 7: parallax filter from the epipole while the phone travels (D-040; version `0.2.6-phase2`)
Mark's report on v0.2.5 (`a7cf8c3`): `warp texture` on the Adreno 830, change.gpu 9.4 ms median, but boxes per frame
median 4, p95 20, max 46. His clip from that session was not sent.

### Walking scene (`ParallaxTest`, `WalkScene`: camera walking 1.4 m/s through a 3-D scene; real output, local run 2026-12-19)
```
walking, parallax filter off: false blobs/frame 13.14, mover recall 0.00, 0.26, 0.96, frames with an epipole 0 of 50, epipole error median - work px
walking, parallax filter on:  false blobs/frame 0.08, mover recall 0.00, 0.12, 0.84, frames with an epipole 50 of 50, epipole error median 5.4 work px
standing (handheld sway), parallax filter off: false blobs/frame 0.06, mover recall 0.30, 0.42, 0.98, frames with an epipole 0 of 50, epipole error median - work px
standing (handheld sway), parallax filter on:  false blobs/frame 0.06, mover recall 0.30, 0.42, 0.98, frames with an epipole 0 of 50, epipole error median - work px
```
Movers: person at 9 m, small object at 15 m (both cross near the horizontal line through the heading point, nearly
along their epipolar lines: the limit of the method), and a car crossing the walking path at 7 m.

### Epipole on exact geometry (`EpipoleTest`, 7 tests)
```
forward walk: epipole 181.5, 112.9; true 181.5, 112.9; error 0.05 px; inliers 268 of 268
sideways: e = 1.000, 0.004, 0.0000          (at infinity, horizontal lines)
walking past 2–30 m: median inlier parallax 2.69   (below the 3 px gate: filter stays off)
```
Rotation only gives no epipole. One moving object gives none. 2 cm of sway gives none. An epipole is not supported
without the features outside a blob.

### Public street clips (`MotionPublicClipsTest`; boxes per frame, median; off → on)
| clip | camera | clean | noise σ8 | dark ×0.4 | blur 4 | drops + jitter |
|---|---|---|---|---|---|---|
| crosswalk_close_call | riding | 6 → 3 | 5 → 3 | 6 → 2 | 4 → 3 | 6 → 3 |
| appleton_mass_ave | riding | 6 → 2 | 3 → 1 | 6 → 1 | 4 → 1 | 6 → 2 |
| alewife_intersection | fixed | 3 → 3 | 3 → 3 | 3 → 3 | 3 → 3 | 2 → 2 (epipole on 7 frames) |
| red_light_cyclist | fixed | identical in every variant | | | | |

Without the background-motion gate, alewife (fixed camera, traffic converging on the road's vanishing point) found an
"epipole" on 50–79 frames and its longest car track fell 35 → 18 frames (test failed). With the gate it passes.

### Mark's three earlier clips (local, images not committed; frames with a box, off → on)
| clip | off | on | epipole frames |
|---|---|---|---|
| walking, phone at the floor (150938) | 193 | 192 | 18 |
| waving arm (165951) | 223 | 223 | 0 |
| corridor (170307) | 81 | 81 | 18 |

Timing (this machine): epipole 4.4 ms median when the background moves, ~0.1 ms when it doesn't. It runs in
parallel with the dense flow: median wait 0.0–0.3 ms, p95 5–7 ms.

Full suite: 100 tests, 0 failures, 2 skipped (local-only clip tests); EpipoleTest 7, ParallaxTest 2, GpuChangeTest 4 ran;
lint 0 errors (10 warnings, same as before). CI run 50504940632 green on `097228e`; APK artifact `motionscout-debug-apk`
of that run.

## Round 8: boxes that stay; less tremor noise (D-041; version `0.2.7-phase2`)
Mark's report on v0.2.6 (walking, no JSON or clip sent): "too much noise (maybe from the tremors in the hand) … the boxes
appear and disappear constantly in a bigger or smaller target".

### What the noise was (Mark's earlier clips upscaled 2×)
**Correction (D-042):** Mark's compact clips are 320×240, so the 2× replay ran the change stage at 640, not at the phone's 1280. The 1280 replay (4×) is in D-042.
On the walking clip, 116 of 168 change tracks lived ≤ 6 frames: confirmed after 3 sightings, kept 3, then gone. About
two thirds of them were in the outer band of the picture, where the ultrawide's distortion makes the homography fit
worst. The overlay also drew every unconfirmed candidate.

### Stability benchmark (`SmallObjectBenchmarkTest.stableBoxes`, asserted at 640; 7 objects of 2–24 px at 0.5–4 px/frame on Mark's real handheld motion; real output, local run 2026-12-19)
```
stability at 640, v0.2.6 tracker: shown 0.996, dropouts 2, ids 23 (of 7 objects), false boxes/frame with object 0.011, camera only 0.000
stability at 640, D-041 tracker: shown 0.992, dropouts 0, ids 12 (of 7 objects), false boxes/frame with object 0.000, camera only 0.000
stability at 1280, v0.2.6 tracker: shown 0.989, dropouts 5, ids 27 (of 7 objects), false boxes/frame with object 0.027, camera only 0.000
stability at 1280, D-041 tracker: shown 0.996, dropouts 0, ids 8 (of 7 objects), false boxes/frame with object 0.000, camera only 0.000
Objects ≤ 8 px: mean recall OLD 0.043 → NEW 0.998
Mean recall, objects 1–4 px at 1280: change at 640 0.583 → at 1280 0.855
```
"shown" counts kept boxes too (what the screen shows); "dropouts" counts a box going away while its object is still in
view; "ids" counts different ids on the objects (7 = never lost).

### Tracker rules (`BlobAssociatorTest`, 7 tests)
- A 4-frame tremor flash is never shown.
- Change blobs are shown at their 5th sighting and flow blobs at their 3rd; in the edge band, at the 10th.
- An object unseen for 8 frames keeps its box and id, and comes back with the same id.
- A box goes within 3 frames once its object's predicted place leaves the picture.
- Two pieces inside one object's box give one box.
- Masks alternating 16 ↔ 24 px give a box that swings < 4 px.

### Mark's three earlier clips (local, 2× upscaled: change stage at 640; images not committed; v0.2.6 → v0.2.7)
| clip | boxes per frame, median / p95 / max | change tracks (of them ≤ 6 frames) | change box-frames | flow tracks, box-frames |
|---|---|---|---|---|
| walking, phone at the floor (150938) | 3 / 12 / 18 → 2 / 4 / 8 | 168 (116) → 30 (20) | 1015 → 229 | 21, 242 → 16, 293 |
| waving arm (165951) | 1 / 4 / 9 → 1 / 2 / 2 | 37 (28) → 1 (0) | 206 → 10 | 42, 272 → 13, 259 |
| corridor (170307) | 1 / 4 / 18 → 1 / 2 / 3 | 58 (36) → 16 (10) | 434 → 294 | — |

Tried and dropped: confirming a steadily moving change blob after 3 frames brought the change tracks back to
35 / 15 / 68 (corridor / arm / walking): tremor artefacts drift steadily too.

### Walking scene (`ParallaxTest`; recall counts boxes seen this frame, "shown" counts kept boxes too)
```
standing (handheld sway), parallax filter on:  false blobs/frame 0.00, mover recall 0.28, 0.26, 0.96 (shown 0.44, 0.28, 0.98)
walking, parallax filter on:  false blobs/frame 0.04, mover recall 0.00, 0.10, 0.96 (shown 0.00, 0.10, 0.98), frames with an epipole 50 of 50, epipole error median 5.3 work px
```
Round 7 (v0.2.6) for comparison: standing 0.06 false, recall 0.30, 0.42, 0.98 (shown 0.34, 0.50, 0.96); walking 0.08
false, recall 0.00, 0.12–0.16, 0.82–0.84. The cost is the 2 px object at 15 m (D-041, "Costs").

### Public street clips (`MotionPublicClipsTest`, clean; boxes per frame median, tracks, longest)
| clip | v0.2.7 |
|---|---|
| crosswalk_close_call (riding) | 3, 35 tracks, longest 72 |
| appleton_mass_ave (riding) | 1, 11 tracks, longest 33 |
| alewife_intersection (fixed) | 2, 13 tracks, longest 57 |
| red_light_cyclist (fixed) | 4, 22 tracks, longest 88 |

Full suite: 110 tests, 0 failures, 2 skipped (local-only clip tests); lint 0 errors (10 warnings, same as before).
CI run 50520839107 green on `e5480d6` (same 110 tests and the same stability numbers); APK artifact `motionscout-debug-apk`
of that run.

## Round 9: review: noise at the phone's 1280, tracks living on noise, faster pixel grouping (D-042; version `0.2.8-phase2`)
Mark's request: "Search for bugs, for errors and for optimizations, also search for better methods to find the boxes and
maintain them". v0.2.7 was not tested on the phone before this round.

### Correction to round 8
Mark's compact clips are 320×240. The round 8 replay (2×) ran the change stage at 640, not at the phone's 1280. Below,
the clips are upscaled 4× (`MOTIONSCOUT_UPSCALE=4`), so the change stage runs at 1280.

### Mark's three clips at 1280 (local, images not committed; boxes per frame median / p95 / max)
| clip | v0.2.6 | v0.2.7 | v0.2.8 |
|---|---|---|---|
| corridor (170307) | 9 / 40 / 65 | 3 / 10 / 15 | 2 / 8 / 13 |
| waving arm (165951) | 14 / 38 / 42 | 11 / 18 / 24 | 2 / 10 / 14 |
| walking, phone at the floor (150938) | 26.5 / 50 / 75 | 13 / 25 / 28 | 5 / 11 / 13 |

- Waving arm, frames with its (flow) box: 226 → 238 → 238; flow boxes when there is one: 1.79 (v0.2.7) → 1.12.
- Frames with two overlapping boxes: v0.2.7 3 / 23 / 4 (corridor / arm / walking) → v0.2.8 0 / 0 / 0.
- Why: in v0.2.7 at 1280, change tracks lived 100–268 frames while seen in ~30 % of them: kept boxes caught stray noise.

What each change did (arm / walking, median boxes per frame, 1280):

| variant | arm | walking |
|---|---|---|
| D-042 work in progress (gaps 2, weak blobs, 3 px cap) | 15 | 14 |
| + deletion of seldom-seen tracks | 6 | 9 |
| + ε cap 6 px at 1280 | 6 | 8 |
| deletion, no gaps (3 px cap) | 4 | 7 |
| v0.2.8 with weak blobs (deletion, no gaps, scaled cap) | 4 | 5 |
| **v0.2.8** (weak blobs off) | **2** | **5** |
| only the short baselines (1, 2) / only the long ones (4, 8), work in progress | 3 / 3 | 4 / 6 |

### Synthetic scenes and benchmarks (CI; real output, local run 2026-12-19)
```
standing (handheld sway), parallax filter on:  false blobs/frame 0.00, mover recall 0.28, 0.26, 0.96 (shown 0.44, 0.28, 0.98)
walking, parallax filter on:  false blobs/frame 0.04, mover recall 0.00, 0.12, 0.94 (shown 0.00, 0.12, 0.96), frames with an epipole 50 of 50, epipole error median 5.1 work px
variant v0.2.7: standing … (shown 0.44, 0.28, 0.98); walking false 0.04 … (shown 0.00, 0.12, 0.96)          (identical)
variant gaps 2 (M-of-N): standing … (shown 0.46, 0.26, 1.00)
variant Hungarian: standing … (shown 0.36, 0.28, 1.00)
variant weak blobs: standing … (shown 0.32, 0.34, 1.00)
stability at 640, v0.2.7 tracker: shown 0.992, dropouts 0, ids 12 (of 7 objects), false boxes/frame with object 0.000
stability at 640, D-042 tracker: shown 0.992, dropouts 0, ids 13 (of 7 objects), false boxes/frame with object 0.000
stability at 1280, v0.2.7 tracker: shown 0.996, dropouts 0, ids 8 (of 7 objects), false boxes/frame with object 0.000
stability at 1280, D-042 tracker: shown 0.996, dropouts 0, ids 8 (of 7 objects), false boxes/frame with object 0.000
Objects ≤ 8 px: mean recall OLD 0.043 → NEW 0.998
Mean recall, objects 1–4 px at 1280: change at 640 0.583 → at 1280 0.854
sparse regions, 76800 changed pixels: D-038 14.18 ms → D-042 6.48 ms (median of 15, this machine), 24552 regions
sparse regions = OpenCV regions on 30 random masks (9171 regions)
```
The pixel-grouping timing varies with the machine's load: 15.8 → 4.0 ms (idle), 18.2 → 4.8 ms and 14.2 → 6.5 ms (during
other runs). The phone's `change.cc` p95 was 11.9 ms.

### Public street clips (`MotionPublicClipsTest`, clean; boxes per frame median, tracks, longest)
| clip | v0.2.7 | v0.2.8 |
|---|---|---|
| crosswalk_close_call (riding) | 3, 35, 72 | 3, 38, 72 |
| appleton_mass_ave (riding) | 1, 11, 33 | 1, 11, 17 |
| alewife_intersection (fixed) | 2, 13, 57 | 2, 13, 57 |
| red_light_cyclist (fixed) | 4, 22, 88 | 4, 22, 88 |

### Tracker tests (`BlobAssociatorTest`, 13 tests, 6 new)
Hungarian = brute force on 300 random cost matrices. A new track survives a short gap when gaps are allowed. Speed after
a gap is measured from the last sighting (2.0 px/frame, was 1.6). A weak blob continues a shown track and starts none.
A weak trail of the same object keeps no second box. A track seen every third frame is dropped (v0.2.7 kept it).

Full suite: 117 tests, 0 failures, 2 skipped (local-only clip tests); lint 0 errors (10 warnings, same as before).
CI run 50532764220 green on `33bf288` (same 117 tests, 0 failures, 2 skipped); APK artifact `motionscout-debug-apk` of
that run.

### Device results, round 9 (Mark, 2026-12-19, build `b21e0a9`: CI run 50534333565 green, same code as `33bf288`)
Mark: "It works". B1–B3 not answered yet. Report `motionscout_report_20261219_143003.json`:

| item | value |
|---|---|
| frames | 1698 analysed by the pipeline; motion processed 1440, skipped 257, 0 errors; motion fps 28.3 |
| camera | physical 3 (ultrawide) 1606 frames, 2: 1 frame; analysis 1280×960; 30.0 fps |
| ego-motion | HOMOGRAPHY 1436 of 1436 (no GYRO or NONE frames this time) |
| boxes shown per frame | median 5, p95 12, max 22 (scene not known yet; B1–B3 will say) |
| parallax-hidden per frame | median 0, p95 5, max 11; frames with an epipole 430 |
| change stage | `gpu: Adreno (TM) 830 … prep three_pass, warp texture`; change.gpu median 9.0 / p95 12.2 ms; change.cc median 2.6 / p95 9.5 ms (v0.2.5: p95 11.9) |
| epipole (first phone run, D-040) | epipole median 5.6 / p95 19.4 / max 44.1 ms; the flow stage waited for it (epipole.wait) median 2.7 / p95 18.1 ms |
| total per frame | median 25.7 / p95 70.3 / max 651.6 ms (v0.2.5, without the epipole: 17.3 / 48.8) |
| thermal | NONE throughout; headroom 0.52 |
| clip | `…142949_compact_10s.zip`: 301 frames, 0 dropped, 640×480 GRAY8 (compact = half of 1280×960; earlier clips were 320×240) |

Answers (Mark, 2026-12-19, second report `motionscout_report_20261219_144245.json`, a walk while recording a clip):

| check | result |
|---|---|
| B1 walk: false boxes | **many** ❌ |
| B2 box stays on a mover | **yes** ✅ |
| B3 box goes when the mover leaves | **yes** ✅ ("it slowly becomes smaller, it looks right") |
| clip | 640×480, 52 MB: too big to send |
| walk report | 481 frames; motion processed 319, skipped 161; fps 24.5; boxes per frame median 5 / p95 14 / max 18; epipole in 149 of 317 frames; parallax-hidden p95 7; total median 38.4 / p95 104.8 ms; epipole median 9.3 / p95 23.6 ms (`epipole.h` p95 18.1 ms); a 10 s clip was recorded during the session |

Next: D-043 (round 10).

## Round 10: steps from the accelerometer, rotation from the gyro while walking (D-043; version `0.2.9-phase2`)
Mark's request: "Maybe you can use the information of the phone to know whether the user is moving and the direction to
account for that, and also the tremors".

### Walking scene with an exact gyro and accelerometer (`ParallaxTest.walkingWithStepsAndTheGyro`, CI; real output, local run 2026-12-19)
```
slow walk, shake 1.0, no filter:              false blobs/frame 4.12, mover recall 0.16, 0.10, 0.96 (shown 0.28, 0.14, 1.00), frames with an epipole 0 of 50, epipole error median - work px
slow walk, shake 1.0, fitted plane (v0.2.8):  false blobs/frame 2.68, mover recall 0.16, 0.14, 0.70 (shown 0.28, 0.20, 0.72), frames with an epipole 22 of 50, epipole error median 34.4 work px
slow walk, shake 1.0, steps + gyro (D-043):   false blobs/frame 1.04, mover recall 0.00, 0.28, 0.36 (shown 0.00, 0.34, 0.46), frames with an epipole 49 of 50, epipole error median 13.4 work px
slow walk, shake 6.0, no filter:              false blobs/frame 3.88, mover recall 0.20, 0.12, 0.98 (shown 0.34, 0.12, 0.98), frames with an epipole 0 of 50, epipole error median - work px
slow walk, shake 6.0, fitted plane (v0.2.8):  false blobs/frame 1.56, mover recall 0.00, 0.16, 0.38 (shown 0.04, 0.38, 0.52), frames with an epipole 45 of 50, epipole error median 25.0 work px
slow walk, shake 6.0, steps + gyro (D-043):   false blobs/frame 1.16, mover recall 0.00, 0.18, 0.40 (shown 0.00, 0.32, 0.54), frames with an epipole 50 of 50, epipole error median 14.2 work px
walk 1.4 m/s, shake 6, steps + gyro:                    false blobs/frame 0.10, mover recall 0.00, 0.06, 0.90 (shown 0.00, 0.12, 0.94), frames with an epipole 50 of 50, epipole error median 2.7 work px
walk 1.4 m/s, shake 6, steps + gyro, 4 ms late, fov +2 %: false blobs/frame 0.10, mover recall 0.02, 0.04, 0.88 (shown 0.02, 0.16, 0.94), frames with an epipole 50 of 50, epipole error median 31.2 work px
standing, shake 6, steps + gyro: false blobs/frame 0.00, mover recall 0.30, 0.06, 0.96 (shown 0.46, 0.08, 0.98), frames with an epipole 0 of 50, epipole error median - work px
```
Movers: person at 9 m, small object at 15 m, car at 7 m crossing the path. Slow walk = 0.6 m/s; shake 6 ≈ 40°/s at most
(the phone's walk: p95 ≈ 30°/s). The same scene at 1.4 m/s without the gyro (fitted plane): 0.10 false, epipole error
7.3 px (shake 6); 0.04 and 5.6 px (shake 1). The car's lower recall on the steady slow walk is the cost (D-043).

Exploration (`gyroEpipoleExplore`, before the walking gate): with the gyro, ≈ 97 % of the parallax features agreed on
one epipole while walking (≈ 185 of 190) and ≈ 67 % standing; median parallax 1.8 (1.4 m/s), 1.2 (0.6 m/s), 1.4
(standing) work px: the camera alone can't tell a slow walk from standing. On Mark's table clip (real gyro, standing)
the gyro gave an epipole in 39 frames (fitted plane: 0): hence only while the accelerometer shows steps.

### Walk detector (`WalkDetectorTest`, 9 tests)
Walking: 1.9 steps/s ±2 m/s² with a stride harmonic (seen within 2.5 s), slow 1.4 steps/s ±1 m/s², uneven steps (±8 %).
Not walking: standing with tremor (9 Hz, 0.1 m/s²), one 0.3 s bump of 5 m/s², random vibration σ 1.5 m/s² (8 draws), a
30 Hz buzz of 2 m/s², 10 Hz sampling. A stop ends the walk within the 2 s window.

### Mark's three clips (no accelerometer in them; 4× replay, change stage at 1280)
v0.2.9 gives exactly the boxes of the committed v0.2.8 (`b21e0a9`, replayed now): 0 of 300 frames differ on each clip.
(The log first compared against was from an earlier, uncommitted state; the round 9 figures hold for the committed
code: boxes per frame 2 / 8 / 13, 2 / 10 / 14, 5 / 11 / 13; arm flow box on 238 frames, 1.12 when there is one;
0 / 0 / 0 frames with overlapping boxes.)

Blur check on the table clip (gyro rate per frame vs change regions): slowest third 2.3°/s → 66 regions median, fastest
third 20°/s → 162; shown boxes vs rate: correlation −0.49 (corridor: 15 → 27 regions, 0.01). Not adopted (D-043).

### Merging change pieces (`BlobAssociatorTest.mergeByGapMatchesPairwiseMerge`)
```
merge of change pieces, 60 random frames (10667 boxes, all equal): pairwise 118.6 ms, linear 49.6 ms in total
```
(A second run: 74.1 → 28.6 ms.) On the clips at 1280: `merge` median 0.07–0.17 ms, p95 0.30–0.48 ms.

### Clips and bundles
`ClipRecorderTest.smallPresetRecordsAccelerometer`: the "gray ¼" preset writes 1280×960 → 320×240 (here 8×8 → 2×2) and
`accel.bin` from 2 s before the first frame. `ClipBundleTest`: accelerometer round trip; bundles without it read as before.

Full suite: 130 tests, 0 failures, 2 skipped (local-only clip tests); GpuChangeTest ran (Mesa); lint 0 errors (10
warnings, same as before). Local run 2026-12-19: `assembleDebug testDebugUnitTest lintDebug --rerun-tasks`, 15 m 55 s.
CI run 50543764536 on `9c0d46d`: both jobs green, 130 tests (BUILD SUCCESSFUL in 16 m 41 s).
