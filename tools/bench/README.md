# Bench: the app's JVM tests without the app build (D-057)

Compiles the app's Android-free sources and their tests straight from `app/src`, on the plain JVM.

```bash
tools/bench/run.sh com.motionscout.track.TrackHoldTest com.motionscout.capture.AutoCaptureTest
```

A replay on single clips, side by side (`Class@clip`):

```bash
tools/bench/run.sh com.motionscout.track.DetectorFeedbackReplayTest@arroyo_booths com.motionscout.track.DetectorFeedbackReplayTest@red_light_cyclist
```

Logs: `tools/bench/build/logs/`. Everything in the bench: `./gradlew -p tools/bench test` (~18 min: it includes the slow
motion benchmarks). Local switches: `MOTIONSCOUT_DUMP=dir` (boxes as CSV), `MOTIONSCOUT_D057=0` (captures without the
detector's feedback), `MOTIONSCOUT_ORDER=farthest` (captures without "about to leave first"),
`MOTIONSCOUT_CAPTURE_SEEDS=n` (more versions of each clip; score them with `tools/bench/objects.py`), `MOTIONSCOUT_SWEEP=1`.

Not here: Compose UI and Robolectric tests. The full app build (`assembleDebug testDebugUnitTest lintDebug`) still
decides, once at the end and in CI.
