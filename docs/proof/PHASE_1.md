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

## Device results (Mark, 2026-12-18)
Mark uploaded `motionscout_clip_20261218_150938_compact_10s.zip` (sha256 `4b665e3a…bb11b78`, 15.5 MB, recorded with
app build `37bd686`, same app code as `f215d94`). His note: "2. No".

Measured from the clip, by me (manifest, frames.bin, meta.jsonl, gyro.bin):
| Check | Result | Verdict |
|---|---|---|
| C2 analysis rate | 301 frames over 9.998 s = **30.00 fps**; every step 33.328 ms; 0 gaps > 40 ms; `droppedFrames` 0 | ✅ ≥ 25 |
| C1 survey lens | `zoomRatio` 0.6, `physicalCameraId` "3" (ultrawide), focal length 1.86 mm on **301/301** frames | ✅ |
| C1 analysis size | source 640×480, rotation 90 | ✅ |
| Capture metadata | 301/301 frames have it; `frameDurationNs` 33,333,333 on all frames | ✅ |
| Gyro | 4,738 samples at 468.7 Hz; covers from first frame − 49 ms to last frame + 59 ms | ✅ |
| Latency (sensor start-of-exposure → analyzer) | median 93.7 ms, p95 100.2 ms, max 117.0 ms | recorded |
| Exposure | 20.0 ms, ISO 1,058–1,509 (indoor, dim) | recorded |
| C3 scene | indoors (floor, furniture, walking feet), **not** a street or park with people and cars | ❌ not yet |
| C1 "same wide view as the stock 0.6×" | Mark: "It looks like 1x" | ❌ → bug D-030 |
| C4 stats JSON | received: [phase1_stats_run1.json](phase1_stats_run1.json) | ✅ (see below) |

- **Stats export (run 1):**
  - 3,481 frames; 3,482 capture results; metadata hit rate 99.94 %.
  - Analysis FPS per second: median 30.02, p95 30.27, min 0 (camera closed), max 66.5 (burst on reopen).
  - Latency: median 86.1 ms, p95 98.7 ms. Handle time: median 16.6 ms, p95 25.6 ms.
  - Thermal NONE throughout, headroom 0.44. Last error none; clip recorder 0 errors.
  - **Frames per physical camera: 2 → 924, 3 → 2,555.** The survey zoom was lost after the camera reopened (D-030),
    which explains the "looks like 1x".
- **Privacy:** the clip shows the inside of a home, so it is **not** committed. `testdata/phone/phase1_clip_no_images.zip` keeps
  its timestamps, arrival times, rotation, metadata and gyro unchanged, with every frame replaced by 2×2 zeros.
- **`PhoneClipTest` (2 tests) on that file:** 301 frames at 33.333 ± 0.01 ms; zoom 0.6, lens 3 and focal length 1.86 on every frame;
  gyro at 469 ± 5 Hz; gyro covers every frame's mid-exposure; per-frame rotation < 0.1 rad with a non-zero median; frame-by-frame
  integration sums to the whole-span integral.
