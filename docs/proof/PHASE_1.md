# PHASE 1 proof — App shell, survey preview, debug HUD, clip recorder

Status: **AWAITING DEVICE VERIFICATION** (automated proof complete; device checks below are Mark's).

## Build + CI
- Code commit `f215d94` on `claude/laughing-dirac-w066ex`.
- CI run 50363447796 (both jobs green): https://github.com/MarcosER816/CamReader/actions/runs/50363447796
  - Android build + unit tests: success. `./gradlew --no-daemon --stacktrace assembleDebug testDebugUnitTest` → `BUILD SUCCESSFUL in 2m 13s`
  - Validate shipped LiteRT models (Python): success
  - Artifacts: `motionscout-debug-apk` (52.8 MB zipped), `unit-test-results`, `model-validation-report`
- No Kotlin warnings in main or test sources. One deprecation is suppressed on purpose (D-027).

CI test summary (pasted from the job log):
```
com.motionscout.bundle.ClipBundleTest.xml tests=5 skipped=0 failures=0 errors=0
com.motionscout.core.StatsTest.xml tests=2 skipped=0 failures=0 errors=0
com.motionscout.core.YoloTest.xml tests=5 skipped=0 failures=0 errors=0
com.motionscout.core.ZoomSweepTest.xml tests=5 skipped=0 failures=0 errors=0
com.motionscout.pipeline.ClipRecorderTest.xml tests=3 skipped=0 failures=0 errors=0
com.motionscout.pipeline.GyroAlignmentTest.xml tests=7 skipped=0 failures=0 errors=0
com.motionscout.pipeline.PipelineBasicsTest.xml tests=7 skipped=0 failures=0 errors=0
com.motionscout.pipeline.ReplaySourceTest.xml tests=2 skipped=0 failures=0 errors=0
com.motionscout.probe.ModelAssetsTest.xml tests=2 skipped=0 failures=0 errors=0
com.motionscout.profile.DeviceAssetTest.xml tests=1 skipped=0 failures=0 errors=0
com.motionscout.profile.DeviceCameraProfileTest.xml tests=10 skipped=0 failures=0 errors=0
com.motionscout.profile.RealDeviceProfileTest.xml tests=5 skipped=0 failures=0 errors=0
TOTAL tests: 54
```

## Required proofs → tests
| Requirement | Test(s) | What is checked |
|---|---|---|
| Frame-timestamp ↔ gyro alignment (synthetic) | `GyroAlignmentTest` (7) | Constant rate over a 33.3 ms interval off the sample grid matches rate×dt to 1e-6 rad. A 1.5 Hz sinusoid sampled at 469 Hz with ±0.3 ms jitter matches the closed-form integral over 30 consecutive frame intervals to 2e-5 rad. Linear interpolation between samples. A camera→gyro offset moves a frame across a rate step. Returns null outside the covered range. Rejects unordered samples. Mid-exposure = ts + exposure/2. The ring buffer keeps the newest samples in order. |
| Replay bundle write → read is lossless | `ClipBundleTest` (5) | GRAY8 320×240 (30 frames) and I420 640×480 (12 frames) of random bytes: every byte, timestamp, arrival time, rotation and metadata object is identical after the round trip. Metadata includes null, all-null and extreme values (Long.MAX, Int.MIN, Float.MIN/MAX). Gyro floats are bit-exact, including -0f. The manifest is equal (counts, first/last ts, drops, Unicode notes). Also covered: an empty clip, a frame that doesn't match the bundle, an unknown version. |
| ReplaySource drives the same pipeline | `ReplaySourceTest` (2) | Every subscriber gets the frames in recorded order with identical data. Each gyro sample is delivered before the first frame whose mid-exposure is later, and none is missing. Realtime mode sleeps the recorded intervals. |
| Clip recorder | `ClipRecorderTest` (3) | Duration is measured in sensor time: 1 s at 30 fps = 31 frames (i·33.33 ms < 1 s). Gyro window is [first − 50 ms, last mid-exposure + 50 ms]. Metadata that arrives late is filled in at write time. A full queue drops frames and counts them. `stop()` keeps the frames recorded so far. A second recording can't start while one is running. |
| Pipeline pieces | `PipelineBasicsTest` (7) | Plane packing with row padding and interleaved chroma (pixelStride 2). Rounded 2×2 downscale. COMPACT/FULL presets. FrameBus keeps working when a subscriber throws, and unsubscribe works. FPS meter. Metadata LRU. SessionStats summary (hit rate, latency, per-physical-camera counts). |
| Device profile asset | `DeviceAssetTest` (1) | `assets/device/phase0_probe.json` is byte-identical to `docs/proof/phase0_probe.json`. It parses to logical camera 0, minimum zoom 0.6, ultrawide = physical camera 3. |

## Extra: public street footage (added at Mark's request, D-028)
- `PublicClipsTest` (3 tests) uses four licensed real street clips (people, cars, cyclists; 2 from a still camera, 2 from a moving one).
  - It checks each bundle's SHA-256 against the lock file and the attribution.
  - It replays each clip through the FrameBus: 120 frames, 33.33 ms steps, every frame textured (std > 20), no frozen
    frames, median frame-to-frame change > 1 grey level.
  - It replays five degraded copies of every clip: sensor noise (measured σ = 8 ± 0.4 on mid-grey pixels, mean 0 ± 0.1),
    low light (mean at 30 % ± 1.5), motion blur (horizontal detail −30 % or more), 1 % dead/hot pixels, and 10 % dropped
    frames with ±2 ms jitter.
- The bundles were written by the Python converter and read by the Kotlin reader, which also proves the two agree on the format.
- CI run 50368933089 (commit `d5a8cd6`): green, `PublicClipsTest.xml tests=3 skipped=0 failures=0 errors=0`, `TOTAL tests: 57`.

## Offline replay path
`ReplaySource(BundleReader(file), bus)` publishes a recorded bundle on the same `FrameBus` the live camera uses.
Later phases subscribe their modules to the bus and test against the clip Mark records here.

## Diagnostics
- Survey screen → **Export stats** writes `Download/MotionScout/motionscout_phase1_<time>.json`. It contains the
  PipelineSummary (analysis fps per second, latency and handle-time statistics, frame counts per physical camera,
  metadata hit rate), the analysis size, thermal statuses seen and headroom, recorded clips, the last error and the
  bus subscribers.
- **Probe** button → the Phase 0 Camera Probe (its JSON export still works).

## Device results
_Pending: Mark's paste-back goes here._
