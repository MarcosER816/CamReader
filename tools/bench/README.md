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
motion benchmarks). Local switches: `MOTIONSCOUT_DUMP=dir` (motion boxes as CSV), `MOTIONSCOUT_ORDER=farthest` (captures without "about to leave first"),
`MOTIONSCOUT_CAPTURE_SEEDS=n` (more versions of each clip), `MOTIONSCOUT_FOLLOW=dir` with `MOTIONSCOUT_RUNS="name:every:late:[suffix]:[setting=value,…]"`
(what the app shows, as CSV, for detection passes every n frames answering m frames late), `MOTIONSCOUT_SWEEP=1`.
`tools/bench/chroma.py <dir>` writes the clips' colour for replays (`MOTIONSCOUT_CHROMA=<dir>`; the bundles are grey, D-063).
`models/who_looks.py` records what the who-is-who network says about the recorded detections (`testdata/*/who`, `who_full`, D-064; FollowReferenceTest replays it).
The setting `turn=1` of a run puts the clip on its side, as the phone's sensor gives pictures.
`tools/bench/objects.py` scores photos and following against the reference objects.

Not here: Compose UI and Robolectric tests. The full app build (`assembleDebug testDebugUnitTest lintDebug`) still
decides, once at the end and in CI.
