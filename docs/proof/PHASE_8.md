# PHASE 8 proof — Performance, heat and robustness

Status: **AWAITING DEVICE VERIFICATION**. The automated proof is below. Device checks P1–P5 in
[DEVICE_CHECKS.md](../DEVICE_CHECKS.md) are Mark's, deferred with the Phase 2–7 checks (D-045). **The 15-minute soak
(P1) is MASTER_PROMPT's device proof: its metrics JSON goes into the "Device soak" section below when Mark runs it.**

- Code: commit `65327ec`, version `0.8.0-phase8` (versionCode 18).
- Full local run 2026-12-21 (`--rerun-tasks`, `MOTIONSCOUT_REQUIRE_GPU_TEST=1`), on the code before the review pass:
  `./gradlew assembleDebug testDebugUnitTest lintDebug` BUILD SUCCESSFUL in 23 m 1 s. **273 tests, 0 failures, 0
  errors, 3 skipped** (the local-only private-clip tests): Phase 7's 256 and 17 new (`DegradePolicyTest` 8,
  `RobustnessTest` 7, `SmallObjectBenchmarkTest.changeWidthCapSwitchesWhileRunning`, `StageProfileTest`). Kotlin
  warnings 0. Lint 0 errors, 11 warnings (Phase 7's 3 `UseKtx` fixed; none in the new code).
- After the review pass: `assembleDebug` + `testDebugUnitTest --tests 'com.motionscout.perf.*'`: 16 tests, 0
  failures, 0 Kotlin warnings. The whole suite on the committed code runs in CI.
- CI: run 50752910095 on `65327ec` green (BUILD SUCCESSFUL in 17 m 36 s; 273 tests, 0 failures, 0 errors, 3 skipped).
- Design, numbers and limits: D-051. Sources: RESEARCH.md, "Phase 8 NPU, thermal and lifecycle".

## What was built
| Task (MASTER_PROMPT Phase 8) | Where |
|---|---|
| Profile each stage; C++/NDK only where profiling proves it | `perf/StageProfileTest` (below); the soak rows on the phone; no NDK (D-051: the hot stages are already native OpenCV / GPU) |
| Qualcomm NPU path in LiteRT (status verified) with fallback NPU → GPU → CPU | `detect/LiteRtRunner.setAccelerators`, `Det NPU` button, `litert-npu-runtime-qualcomm` 2.5.0; probe `litert` runs every model on the NPU and reports `liteRt.npu` |
| Thermal degradation shown in the HUD | `perf/DegradePolicy` + `PerfKnobs`, `perf/PerfMonitor` (applies the knobs: `DetectionPipeline.rates`, `MotionEngine.changeWidthCap`, gallery crop rate); HUD `perf LEVEL (reason)` |
| Lifecycle: background/foreground, screen off, permission revoked, camera in use, low storage | `SurveySession.start/stop` on ON_START/ON_STOP; permission re-check on resume; `camera/CameraErrors` + `SurveyCamera.cameraError`; `perf/StorageGuard` + `AutoCapture.hold`, clip refusal |
| Crash-safe rotating log; Diagnostics exports the logs | `perf/RotatingLog` (+ crash handler), `perf/AppLog`, `Export logs` → `Download/MotionScout/logs/` |
| Device soak metrics JSON | `perf/SoakRecorder`: export `perf.soak` (a row every 5 s, summary) |

## 1. Profile (`StageProfileTest`, desktop JVM, the 4 public clips)
```
Per-frame stage times on this JVM over 476 frames of the 4 public clips (320×240), median / p95 ms:
  detect.onFrame                                                  0.00 /    0.01
  motion (engine total)                                          18.82 /   34.68
  tracking                                                        0.22 /    0.79
  detect.onMotion (host: schedule, preprocess, decode, fuse)      1.85 /    7.56
  gallery.onTracks (no embedder)                                  0.04 /    0.12
Inside the motion engine (its own stage timers), by median:
  change                                      8.23 /   12.65
  change.baselines                            7.12 /   10.33
  epipole.lk                                  7.11 /   13.89
  epipole                                     5.41 /   17.77
  dis                                         4.23 /    8.39
  change.warp                                 3.94 /    5.95
  epipole.h                                   3.37 /    8.66
  lk                                          3.35 /    5.94
  threshold                                   3.29 /    4.68
  change.stats                                2.46 /    3.82
  features                                    1.31 /    2.01
  temporal                                    1.21 /    1.39
```
Motion is the cost; its largest parts (the change stage, the epipole's and the dense optical flow) are OpenCV's native
code, and on the phone the change stage runs on the GPU (D-037). Tracking, the gallery and the detection host code
are each below 2 ms median. Phone numbers come from the soak (P1); the last phone measurement (round 9, D-042) was
28.3 fps with a motion median of 25.7 ms.

## 2. Degradation policy (unit tests) and the change-stage knob
`DegradePolicyTest`, 8 tests, 0 failures (synthetic inputs, a fake clock):
- `heatMapsToLevels`: NONE/LIGHT → FULL, MODERATE → REDUCED, SEVERE → LOW, CRITICAL and above → MINIMAL; the
  headroom forecast 0.9 → REDUCED, 1.05 → LOW.
- `heatingStepsDownAtOnceAndComesBackSlowly`: SEVERE → LOW in the same update. Once cool it holds 30 s, then
  REDUCED, 30 s more, then FULL: 3 changes.
- `flappingAtAThresholdDoesNotFlap`: MODERATE / LIGHT alternating every 2 s for 2 min → 1 change.
- `slowFramesStepDownButNotPastLow`: 15 fps for < 5 s nothing, then REDUCED; at 12 fps it stops at LOW; at 29 fps it
  comes back one step at a time.
- `inBetweenSpeedKeepsTheLevel` (20–25 fps, or no frames: no change), `heatAndSpeedTakeTheLowerLevel`,
  `knobsKeepDetectionUpWhileTheyCan` (REDUCED keeps 10 Hz; each level costs no more than the one above),
  `summaryCountsTimeAtEachLevel`.

`RobustnessTest`, 7 tests, 0 failures:
- the log rotates at its size, keeps 3 files and the newest lines, in order;
- it survives a new instance (a restart);
- the crash handler writes the stack trace of an uncaught exception on another thread, then hands the exception to
  the previous handler;
- a log that cannot write does not throw;
- the soak record stays bounded (720 rows; here 10, with 5 dropped and counted) and sums up FPS min, the share at
  ≥ 20 FPS and the native-heap slope (6.0 MiB per minute from synthetic rows);
- the storage guard's lines (LOW < 1 GB, FULL < 300 MB, unknown does not block);
- CameraX's 8 camera-state errors in words, and which are recoverable.

The change-stage knob, switched while running (`SmallObjectBenchmarkTest`, from the full run):
```
4 px object at 2 px/frame, 1280×960: recall 1280 1.000, capped 640 1.000, switching 0.941; total ms median 47.4 / 24.3 / 46.2; camera-only false blobs while switching 0.000
```
The 640 cap halves the motion time per frame on this machine. While it switches (1280 → 640 at frame 30, back at 55)
the object is found in 94 % of frames (the restarts cost a few), with no false blobs.

## 3. NPU path
Verified status, packages and API: RESEARCH.md, Phase 8. The app ships LiteRT's Qualcomm dispatch library, not
Qualcomm's QNN runtime. Whether the NPU runs here is device check P3: the probe's `litert` section runs every model on
the NPU (last, in its own environment) and reports `liteRt.npu`. The detectors use the NPU only with `Det NPU`, then
fall back to the GPU, then the CPU. No phone result yet.

## 4. Device soak (P1)
Not run yet: device checks are deferred (D-045). When Mark runs P1, the export's `perf` block (policy changes, soak
rows and summary) goes here.

## Review pass (D-047: bugs, optimizations, errors, misconceptions)
Done after the full run, on the whole Phase 8 diff.

1. **Crash risk in the probe:** the NPU attempts ran first, inside the main LiteRT loop. A native crash in
   Qualcomm's code would have closed the app before the GPU and CPU results existed. The NPU now runs last, in its
   own environment, after a log line that names the model. Every run's result is written to the crash-safe log
   too: the in-memory report is lost with the process, the log is not. DEVICE_CHECKS P3 says what to do if the app
   closes.
2. **Same for the detectors:** `Det NPU` now logs `loading the detectors: npu=…` before compiling, not only after.
3. **Wrong number: the soak's detection rate** counted the scene-only passes (the small scene model at 2 Hz) as
   detections. It counts full-frame and crop passes only now.
4. **Misconception checked: at the 640 cap, does the change stage leave the GPU?** No. The split path, which uses
   the CPU detectors, needs `splitLongPairs`, which is off by default (D-036), so the GPU stage just runs at 640.
5. **Checked: the sensors restart after a background trip.** `LiveGyro`/`LiveAccel` unregister and re-register,
   `ThermalMonitor` removes and re-adds its listener, and the session's start and stop are idempotent (the lifecycle
   observer and `onDispose` may both stop it).
6. **Checked: thread safety.** The policy is fed on the motion thread and read by the HUD and the export:
   `update`/`summary` are synchronised. The gallery config is copied under a lock from both the policy and the
   re-capture setting.

Considered, not changed:
- The level does not lower the camera's frame rate or the analysis resolution: both would restart the camera, and
  the knobs above come first.
- Lint lists newer Gradle (9.9.4), OpenCV (5.1.0) and bytedeco OpenCV (4.14.0-1.5.14). A major OpenCV update changes
  the motion stage under every earlier phase's proof. It is not part of a heat and robustness phase, so it is left
  for Mark to decide when the device checks restart.

