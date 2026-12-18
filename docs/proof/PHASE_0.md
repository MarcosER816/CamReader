# PROOF — Phase 0

Status: **DONE** — automated proofs pass, device checks done by Mark on 2026-12-18, probe committed.

## CI
- Run that validated the Phase 0 code (commit `b43016f`):
  https://github.com/MarcosER816/CamReader/actions/runs/50354124802 — both jobs **success**.
  - Job "Android build + unit tests": `BUILD SUCCESSFUL in 2m 18s`, APK artifact `motionscout-debug-apk`
    (51,341,898 bytes zipped), https://github.com/MarcosER816/CamReader/actions/runs/50354124802/artifacts/17253285600
  - Job "Validate shipped LiteRT models (Python)": all 3 models × 5 images passed.
- Later runs on this branch (docs and workflow tweaks) are listed at the bottom.

## Automated proof 1 — clean build + APK artifact
Local clean build in the sandbox (`./gradlew --no-daemon assembleDebug testDebugUnitTest`): `BUILD SUCCESSFUL`;
`app/build/outputs/apk/debug/app-debug.apk` 102,107,208 bytes (arm64-v8a only). Same result in CI (above).

## Automated proof 2 — sample probe JSON → DeviceCameraProfile (JVM unit tests)
`DeviceCameraProfileTest` parses `app/src/test/resources/sample_probe_synthetic.json` (SYNTHETIC data shaped like a
3-lens logical camera; not from any device) and checks lens roles, FOV/zoom-equivalent geometry, sweep-derived
switch ratios, optical-max rule (observed / computed / no tele), latency stats, sizes, timestamp source, concurrency,
forward compatibility (unknown keys ignored) and JSON round-trip. CI output:

```
[36;1m    m = re.search(r'tests="(\d+)" skipped="(\d+)" failures="(\d+)" errors="(\d+)"', s)[0m
com.motionscout.core.StatsTest.xml tests=2 skipped=0 failures=0 errors=0
com.motionscout.core.YoloTest.xml tests=5 skipped=0 failures=0 errors=0
com.motionscout.core.ZoomSweepTest.xml tests=5 skipped=0 failures=0 errors=0
com.motionscout.probe.ModelAssetsTest.xml tests=2 skipped=0 failures=0 errors=0
com.motionscout.profile.DeviceCameraProfileTest.xml tests=10 skipped=0 failures=0 errors=0
TOTAL tests: 24
```

Other suites: `ZoomSweepTest` (sweep plan + per-step analysis: switch latency, stale frames, missing ids),
`YoloTest` (letterbox spec shared with Python, NCHW conversion, NMS-free decode incl. YOLOE stride 38, IoU, matching),
`StatsTest`, `ModelAssetsTest` (shipped .tflite SHA-256 == `models/manifest.json`; labels/expectation assets parse).

## Automated proof 3 — Python: the shipped .tflite files on 5 COCO images
`python -I models/validate_models.py` (ai-edge-litert 2.4.1) on Ultralytics coco8 (SHA-256 pinned). Rules: each listed
class must be found at score ≥ 0.40; any detection ≥ 0.60 of a COCO class absent from the image's ground truth fails;
file hashes must match the manifest; baked YOLOE vocabulary must match; app assets (labels.json, sample image,
expected.json) must be in sync. CI output:

```
== yolo26n.tflite sha256=d8d022e2dadf2915… in=[[1, 3, 640, 640]] out=[[1, 1000, 6]]
   000000000036.jpg gt=['person', 'umbrella'] -> person:0.91, umbrella:0.85
   000000000042.jpg gt=['dog'] -> dog:0.68
   000000000049.jpg gt=['horse', 'person', 'potted plant'] -> horse:0.83, horse:0.68, person:0.50, person:0.36, person:0.29, horse:0.28
   000000000061.jpg gt=['elephant', 'person'] -> elephant:0.66, person:0.65, elephant:0.51
   000000000025.jpg gt=['giraffe'] -> giraffe:0.94
== yolo26n_w8a32.tflite sha256=eac6bd3c15c5d435… in=[[1, 3, 640, 640]] out=[[1, 1000, 6]]
   000000000036.jpg gt=['person', 'umbrella'] -> person:0.91, umbrella:0.85
   000000000042.jpg gt=['dog'] -> dog:0.52
   000000000049.jpg gt=['horse', 'person', 'potted plant'] -> horse:0.84, horse:0.72, person:0.47, person:0.37, person:0.27, person:0.26
   000000000061.jpg gt=['elephant', 'person'] -> elephant:0.72, person:0.63, elephant:0.45
   000000000025.jpg gt=['giraffe'] -> giraffe:0.93
== yoloe26n_seg_custom.tflite sha256=f9debfd8071f1927… in=[[1, 3, 640, 640]] out=[[1, 1000, 38], [1, 32, 160, 160]]
   000000000036.jpg gt=['person', 'umbrella'] -> 
   000000000042.jpg gt=['dog'] -> 
   000000000049.jpg gt=['horse', 'person', 'potted plant'] -> floating plant:0.67
   000000000061.jpg gt=['elephant', 'person'] -> 
   000000000025.jpg gt=['giraffe'] -> 
OK: 3 models x 5 images passed
```

Note on YOLOE: an earlier 20-word vocabulary **failed** this check (dog → "cat" 0.77, elephant → "horse" 0.60, same in
PyTorch). The vocabulary was narrowed to the non-COCO classes; see DECISIONS D-007. Its recall on real drones etc. is
not tested by this job.

## Device checks (Mark, 2026-12-18)
APK from commit `df12624` installed on the POCO F7 Ultra (`24122RKC7G`, SM8750, HyperOS OS4.0.3.0.XOMMIXM, Android 17 / SDK 37).
- Probe JSON → [`phase0_probe.json`](phase0_probe.json): **committed**. It is the clipboard "compact" copy that Mark pasted
  (per-frame `frames` and `rawCharacteristics` omitted by design; every summary field present). It is also a unit-test
  fixture (`RealDeviceProfileTest`, 5 tests, pass).
- **Q1** ultrawide visible at min zoom: **yes** (probe: physical `3`, 1.86 mm, at 0.6–0.95×).
- **Q2** visible switch to telephoto near 2.5×: **yes** (probe: switch at 2.4×, physical `4`, 9.0 mm).
- **Q3** crashes / FAILED lines: **none**; probe `errors` holds only the compact-copy note.
- **Q4** HyperOS 4.0.3.0, Android 17.

Measured on the device (from the JSON):
| Item | Result |
|---|---|
| Zoom range (CameraX and Camera2) | 0.6–10.0 on logical `0` |
| Lens switch latency (request → first frame from new lens) | 315.5, 379.4, 343.6, 342.0 ms |
| Zoom-ratio apply latency (no lens change) | 215–284 ms |
| Max still size | 4096×3072 (no max-resolution mode) |
| Two physical streams at once | all pairs OK, incl. ultrawide+tele (~20 fps each at 640×480) |
| Gyro | lsm6dsv, 469 Hz, delivery lag 3.0 ms; camera timestamps REALTIME |
| OpenCV 4.13.0 | pass; LK+homography 3.6 ms (est. shift 5.02, 3.02 vs 5, 3); DIS ULTRAFAST 320×240 0.27 ms |
| LiteRT per frame (write+run+read) | YOLO26n GPU 19.6 ms, CPU 73.9 ms; w8a32 GPU 19.6, CPU 35.9; YOLOE GPU 21.7, CPU 119.1 |
| GPU vs Python detections | all YOLO26n runs match (person 0.914, umbrella 0.854) |

## Later CI runs on this branch
- `7092bda` (docs + `upload-artifact@v6`): https://github.com/MarcosER816/CamReader/actions/runs/50354972878 — success.
- `0b6dd44` (probe hardening: detection output chosen by shape, CameraX release delay, compact clipboard JSON):
  https://github.com/MarcosER816/CamReader/actions/runs/50355172651 — both jobs success, 24/24 unit tests,
  models 3 × 5 passed. **This run's APK is the one to install:**
  https://github.com/MarcosER816/CamReader/actions/runs/50355172651/artifacts/17253385550
- `7579d0a` (Phase 0 DONE: device probe committed, `RealDeviceProfileTest`, per-frame LiteRT total):
  https://github.com/MarcosER816/CamReader/actions/runs/50359478983 — both jobs success, 29/29 unit tests.
