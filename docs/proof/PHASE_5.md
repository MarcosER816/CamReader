# PHASE 5 proof — Distance estimation

Status: **AWAITING DEVICE VERIFICATION** (automated proof complete; device checks Z1–Z4 in
[DEVICE_CHECKS.md](../DEVICE_CHECKS.md) are Mark's, deferred with the Phase 2–4 checks at his request, D-045).

- Code: commit `2921b0e`; review pass: see "Review pass" below, version `0.5.0-phase5`.
- CI: run [50575615484](https://github.com/MarcosER816/CamReader/actions/runs/50575615484) (`2921b0e`) **green, both jobs**:
  "BUILD SUCCESSFUL in 15m 13s", **195 tests, 0 failures, 0 errors, 3 skipped** (the local-only private-clip tests).
  Artifacts: `motionscout-debug-apk`, `unit-test-results`, `track-csv`, `distance-csv` (new: the distance replays' CSVs),
  `model-validation-report`.
- Local run 2026-12-20: `./gradlew assembleDebug testDebugUnitTest lintDebug --rerun-tasks` (with `MOTIONSCOUT_REQUIRE_GPU_TEST=1`)
  BUILD SUCCESSFUL in 18 m 38 s. **195 tests, 0 failures, 0 errors, 3 skipped** (the local-only private-clip tests).
  Lint: 0 errors, 10 warnings (as before). Kotlin compiler: 23 warnings, 8 of them new in the Phase 5 test files
  (cleaned up in the review pass). The outputs below are from that run.
- Design, numbers and limitations: D-048. Sources: RESEARCH.md, "Phase 5 distance".

## What was built (`app/src/main/java/com/motionscout/distance/`)
| Task | Where |
|---|---|
| 1. Focal length in pixels per physical lens and zoom ratio for any stream: `LENS_INTRINSIC_CALIBRATION` if published, else f_mm / sensor width × image width; zoom crop (relative to the main lens's 1.0× view, never wider than the lens's own view); stream aspect and scaling; principal point; all from `DeviceCameraProfile` | `CameraModel`, `FocalPx` |
| 2. Size prior Z = f·H/h on the height (least affected by pose), per-class priors with spread and one source each, in config | `SizeDistance`, `SizePriorTable`, `assets/config/distance_priors.json` |
| 3. Focus distance: AF region on the track's box while zoomed, `LENS_FOCUS_DISTANCE` read once AF has locked, diopters → metres; only for APPROXIMATE or CALIBRATED focus calibration, otherwise ignored with the reason | `FocusDistance`, `SurveyCamera.focusOn`, `SurveySession.maybeFocus`, `DistanceStage` |
| 4. Inverse-variance fusion (in ln Z), then a per-track filter (ln Z, its rate Ż/Z, and the object's size against its prior) with an outlier gate; re-estimated after zooming in (more pixels, focus on the zoomed lens) | `DistanceFusion`, `DistanceFilter`, `DistanceStage` |
| 5. Distance ± σ on the overlay and HUD; in the export (`distanceTracks`, `distance`, `distanceFocal`), the record Phase 6's photo sidecar takes | `ui/MotionOverlay`, `ui/SurveyScreen`, `camera/SurveySession` |
| Zoom test (until Phase 6's auto-zoom): `Zoom 2.4×` / `Back to survey`, AF every 2 s on the track nearest the centre | `SurveySession.toggleZoomTest`, `SurveyCamera.setZoom` |
| On-device self-test: Probe → `distance` (focal table and the 2 % check on the phone) | `DistanceSelfTest`, `probe/ProbeRunner` |
| Offline replay: the four public clips (clean, noise8, drop10) through motion → tracking → recorded detections → distance; CSV per frame | `DistanceReplayTest` |

Also changed:
- Phase 4's field of view now comes from the camera model: calibration, lens and zoom (the Phase 4 review finding).
- A zoom step on the same lens is part of the gyro homography the tracker compensates sizes with
  (`MotionEngine.withZoom`). Otherwise a zoom-in reads as every object approaching.
- The frame metadata carries `CONTROL_AF_STATE`; the lens profile carries the active array, focus range, hyperfocal
  distance and focus calibration.
- Detection labels carry the last matching detector box and class (the size estimate prefers it to the motion box).

## Automated proof

### Focal length, pinhole, diopters, fusion, zoom scaling (`DistanceTest`)
Every expected number is hand-computed from Mark's probe in the test's comments. For example:
- main 2908.0981 / 4096 × 1280 = 908.7807 px;
- ultrawide 1425.0677 / 3280 × 1280 = 556.1240 px;
- tele 9.0 / 5.24288 × 4096 × 1280 / 4096 = 2197.2656 px;
- the ultrawide at 0.9× is cropped to 0.9 × 908.7807 px;
- 16:9 keeps the full width.

The tests also cover:
- σ = √(prior² + box² + focal²);
- the focus reasons ("say so");
- inverse-variance weights 0.8 / 0.2;
- the track filter keeping the prior's bias and learning the rate;
- the AF state values against the SDK's own constants;
- the shipped priors table.
```
DistanceTest: 11 tests, 0 failures, 0 errors
focal px (1280×960): lens 2 908.7807×909.2815 c(646.2886, 469.0644) calibration hFOV 70.31°, lens 3 556.1240×556.2111 c(637.3291, 472.5239) calibration hFOV 98.02°, lens 4 2197.2657×2197.2657 c(639.5000, 479.5000) focal length / sensor width hFOV 32.48°
zoom: 0.6× 556.12 px (UW full view), 0.9× 817.90 (UW crop 1.471), 2.0× 1817.56, 2.4× 2197.27 (tele full view), 2.5× 2271.95, 10× 9087.81
filter, a 1.90 m man at 10 m with the 1.683 m prior: size only (300 frames) → 9.00 m ± 6.4 % (truth 10 m, 1.6 σ away); after 40 focus readings → 10.11 m ± 1.8 %, size factor 1.136 (truth 1.129)
focus σ (ln Z): tele 5 m 0.121, 10 m 0.241, 20 m 0.483; main 5 m 0.360, 10 m 0.720 (hyperfocal: tele 31.6 m, main 10.6 m, UW fixed focus)
```

### Known size at known distances through the camera model, within 2 % (`DistanceStageTest.knownSizeAtKnownDistancesWithin2Percent`)
A 1.683 m object is projected through the phone's camera model and measured back through `SizeDistance`. It is placed
at 5, 10, 20 and 40 m, on the axis and 40 % of the half field of view off it, on every lens and zoom: ultrawide 0.6×,
main 1.0×, 1.2× and 2.0×, tele 2.4× and 4.8×, on the 1280 × 960 stream.
- Exact boxes give Z (and the range off-axis) back to 3 × 10⁻¹⁵.
- Boxes rounded to whole pixels: the error is at most 1 / (box − 1) on every row, and under 2 % for every box of 51 px or more.
- The same check runs on the phone (Probe → `distance`).
```
DistanceStageTest: 3 tests, 0 failures, 0 errors
self-test 1280×960: 46 rows, worst exact error 2.84e-15 (limit 0.02), all pass true
lens  zoom  fx(px)   Z(m)  off(°)  box(px)  Z exact      err      err rounded  range  range back
3     0.60   556.12    5.0    0.0   187.19    5.0000   1.8e-16    0.1023 %    5.00   5.00
3     0.60   556.12    5.0   19.6   187.19    5.0000   1.8e-16    0.1023 %    5.31   5.31
3     0.60   556.12   10.0    0.0    93.60   10.0000   1.8e-16    0.6405 %   10.00  10.00
3     0.60   556.12   10.0   19.6    93.60   10.0000   1.8e-16    0.6405 %   10.62  10.62
3     0.60   556.12   20.0    0.0    46.80   20.0000   2.3e-15    0.4301 %   20.00  20.00
3     0.60   556.12   20.0   19.6    46.80   20.0000   2.3e-15    0.4301 %   21.23  21.23
3     0.60   556.12   40.0    0.0    23.40   40.0000   2.3e-15    1.7344 %   40.00  40.00
3     0.60   556.12   40.0   19.6    23.40   40.0000   2.3e-15    1.7344 %   42.46  42.46
2     1.00   908.78    5.0    0.0   305.90    5.0000   1.8e-16    0.0341 %    5.00   5.00
2     1.00   908.78    5.0   14.1   305.90    5.0000   1.8e-16    0.0341 %    5.15   5.15
2     1.00   908.78   10.0    0.0   152.95   10.0000   1.8e-16    0.0341 %   10.00  10.00
2     1.00   908.78   10.0   14.1   152.95   10.0000   1.8e-16    0.0341 %   10.31  10.31
2     1.00   908.78   20.0    0.0    76.47   20.0000   1.8e-16    0.6833 %   20.00  20.00
2     1.00   908.78   20.0   14.1    76.47   20.0000   1.8e-16    0.6833 %   20.62  20.62
2     1.00   908.78   40.0    0.0    38.24   40.0000   2.8e-15    0.6235 %   40.00  40.00
2     1.00   908.78   40.0   14.1    38.24   40.0000   2.8e-15    0.6235 %   41.24  41.24
2     1.20  1090.54    5.0    0.0   367.07    5.0000   1.8e-16    0.0204 %    5.00   5.00
2     1.20  1090.54    5.0   12.2   367.07    5.0000   1.8e-16    0.0204 %    5.11   5.11
2     1.20  1090.54   10.0    0.0   183.54   10.0000   1.8e-16    0.2936 %   10.00  10.00
2     1.20  1090.54   10.0   12.2   183.54   10.0000   1.8e-16    0.2936 %   10.23  10.23
2     1.20  1090.54   20.0    0.0    91.77   20.0000   1.1e-15    0.2514 %   20.00  20.00
2     1.20  1090.54   20.0   12.2    91.77   20.0000   1.1e-15    0.2514 %   20.46  20.46
2     1.20  1090.54   40.0    0.0    45.88   40.0000   1.4e-15    0.2514 %   40.00  40.00
2     1.20  1090.54   40.0   12.2    45.88   40.0000   1.4e-15    0.2514 %   40.92  40.92
2     2.00  1817.56    5.0    0.0   611.79    5.0000   1.8e-16    0.0341 %    5.00   5.00
2     2.00  1817.56    5.0    7.8   611.79    5.0000   1.8e-16    0.0341 %    5.05   5.05
2     2.00  1817.56   10.0    0.0   305.90   10.0000   1.8e-16    0.0341 %   10.00  10.00
2     2.00  1817.56   10.0    7.8   305.90   10.0000   1.8e-16    0.0341 %   10.09  10.09
2     2.00  1817.56   20.0    0.0   152.95   20.0000   1.8e-16    0.0341 %   20.00  20.00
2     2.00  1817.56   20.0    7.8   152.95   20.0000   1.8e-16    0.0341 %   20.18  20.18
2     2.00  1817.56   40.0    0.0    76.47   40.0000   1.8e-16    0.6235 %   40.00  40.00
2     2.00  1817.56   40.0    7.8    76.47   40.0000   1.8e-16    0.6235 %   40.37  40.37
4     2.40  2197.27    5.0    0.0   739.60    5.0000   0.0e+00    0.0811 %    5.00   5.00
4     2.40  2197.27    5.0    6.5   739.60    5.0000   0.0e+00    0.0811 %    5.03   5.03
4     2.40  2197.27   10.0    0.0   369.80   10.0000   1.8e-16    0.2168 %   10.00  10.00
4     2.40  2197.27   10.0    6.5   369.80   10.0000   1.8e-16    0.2168 %   10.06  10.06
4     2.40  2197.27   20.0    0.0   184.90   20.0000   3.6e-16    0.0541 %   20.00  20.00
4     2.40  2197.27   20.0    6.5   184.90   20.0000   3.6e-16    0.0541 %   20.13  20.13
4     2.40  2197.27   40.0    0.0    92.45   40.0000   8.9e-16    0.5914 %   40.00  40.00
4     2.40  2197.27   40.0    6.5    92.45   40.0000   8.9e-16    0.5914 %   40.26  40.26
4     4.80  4362.15   10.0    0.0   734.15   10.0000   0.0e+00    0.1157 %   10.00  10.00
4     4.80  4362.15   10.0    3.3   734.15   10.0000   0.0e+00    0.1157 %   10.02  10.02
4     4.80  4362.15   20.0    0.0   367.07   20.0000   1.8e-16    0.0204 %   20.00  20.00
4     4.80  4362.15   20.0    3.3   367.07   20.0000   1.8e-16    0.0204 %   20.03  20.03
4     4.80  4362.15   40.0    0.0   183.54   40.0000   1.8e-16    0.2936 %   40.00  40.00
4     4.80  4362.15   40.0    3.3   183.54   40.0000   1.8e-16    0.2936 %   40.07  40.07
```

### The whole stage on a synthetic walk (`DistanceStageTest.walkZoomAndFocusThroughTheStage`)
A person (1.683 m, then 1.90 m and 1.55 m to show the prior's error) is set up as follows:
- **Survey:** 3 s at 40 m on the ultrawide at 0.6× (5.9 px: motion boxes only), then walking to 10 m at 2 m/s.
  Detector boxes come every 3 frames with 3 % noise; motion boxes have 10 % noise.
- **AF on the ultrawide:** refused ("fixed-focus").
- **Zoom 2.4×:** the tele; a new track, as the motion engine restarts on a lens change.
- **AF on the tele:** locks; the reading is 10.4 m for a true 10 m.

Required: every estimate within ±25 % and within 3 σ; the focus read once; a single tele measurement less noisy than a
single ultrawide one; the focus narrowing the track's σ.
```
walk: a 1.683 m person, survey zoom 0.6× (UW, fixed focus): 3 s standing at 40 m, then to 10 m at 2 m/s; then zoom 2.4× (tele) and AF
  UW 0.6× at 40 m (motion box) truth 40.00 m  → 39.05 ± 4.33 m ( -2.4 %, σ 11.1 %, 0.22 σ)  size 9 focus 0 factor 1.000
  UW 0.6× at 20 m (walking)  truth 20.00 m  → 20.14 ± 1.41 m ( +0.7 %, σ  7.0 %, 0.10 σ)  size 52 focus 0 factor 1.000
  UW 0.6× at 10 m (walking)  truth 10.00 m  →  9.81 ± 0.66 m ( -1.9 %, σ  6.7 %, 0.28 σ)  size 102 focus 0 factor 1.000
  tele 2.4× at 10 m, size    truth 10.00 m  →  9.95 ± 0.67 m ( -0.5 %, σ  6.7 %, 0.07 σ)  size 16 focus 0 factor 1.000
  tele 2.4× at 10 m, + focus truth 10.00 m  →  9.98 ± 0.65 m ( -0.2 %, σ  6.5 %, 0.03 σ)  size 16 focus 1 factor 1.002
  one detector measurement at 10 m: UW 24.0 px → σ 9.3 %; tele 93.4 px → σ 8.7 %
  summary: detector sizes 85, motion sizes 34, focus {ok=1, lens 3 is fixed-focus=1}
walk: a 1.900 m person, survey zoom 0.6× (UW, fixed focus): 3 s standing at 40 m, then to 10 m at 2 m/s; then zoom 2.4× (tele) and AF
  UW 0.6× at 40 m (motion box) truth 40.00 m  → 35.26 ± 3.84 m (-11.9 %, σ 10.9 %, 1.16 σ)  size 9 focus 0 factor 1.000
  UW 0.6× at 20 m (walking)  truth 20.00 m  → 18.12 ± 1.26 m ( -9.4 %, σ  7.0 %, 1.42 σ)  size 63 focus 0 factor 1.000
  UW 0.6× at 10 m (walking)  truth 10.00 m  →  9.00 ± 0.61 m (-10.0 %, σ  6.7 %, 1.57 σ)  size 113 focus 0 factor 1.000
  tele 2.4× at 10 m, size    truth 10.00 m  →  8.64 ± 0.58 m (-13.6 %, σ  6.7 %, 2.18 σ)  size 16 focus 0 factor 1.000
  tele 2.4× at 10 m, + focus truth 10.00 m  →  8.75 ± 0.57 m (-12.5 %, σ  6.5 %, 2.05 σ)  size 16 focus 1 factor 1.010
  one detector measurement at 10 m: UW 25.1 px → σ 9.2 %; tele 104.9 px → σ 8.6 %
  summary: detector sizes 100, motion sizes 30, focus {ok=1, lens 3 is fixed-focus=1}
walk: a 1.550 m person, survey zoom 0.6× (UW, fixed focus): 3 s standing at 40 m, then to 10 m at 2 m/s; then zoom 2.4× (tele) and AF
  UW 0.6× at 40 m (motion box) truth 40.00 m  → 44.88 ± 5.11 m (+12.2 %, σ 11.4 %, 1.01 σ)  size 9 focus 0 factor 1.000
  UW 0.6× at 20 m (walking)  truth 20.00 m  → 21.28 ± 1.51 m ( +6.4 %, σ  7.1 %, 0.87 σ)  size 46 focus 0 factor 1.000
  UW 0.6× at 10 m (walking)  truth 10.00 m  → 11.06 ± 0.75 m (+10.6 %, σ  6.8 %, 1.48 σ)  size 96 focus 0 factor 1.000
  tele 2.4× at 10 m, size    truth 10.00 m  → 10.77 ± 0.72 m ( +7.7 %, σ  6.7 %, 1.11 σ)  size 16 focus 0 factor 1.000
  tele 2.4× at 10 m, + focus truth 10.00 m  → 10.75 ± 0.70 m ( +7.5 %, σ  6.5 %, 1.10 σ)  size 16 focus 1 factor 0.998
  one detector measurement at 10 m: UW 21.0 px → σ 9.5 %; tele 84.6 px → σ 8.7 %
  summary: detector sizes 76, motion sizes 37, focus {ok=1, lens 3 is fixed-focus=1}
```

### Replay of the public clips (informational, `DistanceReplayTest`)
The four public street clips run clean and degraded (Gaussian noise σ 8, 10 % dropped frames with ±3 ms jitter), through
motion → tracking → the shipped models' recorded detections → distance. The clips are from unknown cameras without
metadata, so the stage is given the phone's main lens at 1.0× (hFOV 70°): the distances are not checked against truth
(there is none). Checked: every distance is finite, and every track with a distance has had a measurement. Printed:
how far, how sure and how steady (median frame-to-frame change of ln R). CSV per frame: CI artifact `distance-csv`.
```
DistanceReplayTest: 1 tests, 0 failures, 0 errors
crosswalk_close_call   clean  tracks with a distance  5, shown track-frames  160 of  160; range by class (median m) {car=9.6 (n 46), person=13.9 (n 114)}; σ/Z median 0.122; frame-to-frame |Δ ln R| median 0.0128 (p90 0.0405); size measurements detector 5 / motion 2
crosswalk_close_call   noise8 tracks with a distance  2, shown track-frames   95 of   95; range by class (median m) {car=10.6 (n 92), person=2.4 (n 3)}; σ/Z median 0.110; frame-to-frame |Δ ln R| median 0.0161 (p90 0.0305); size measurements detector 10 / motion 0
crosswalk_close_call   drop10 tracks with a distance  7, shown track-frames  144 of  144; range by class (median m) {car=12.5 (n 34), person=2.8 (n 110)}; σ/Z median 0.102; frame-to-frame |Δ ln R| median 0.0083 (p90 0.0438); size measurements detector 9 / motion 2
alewife_intersection   clean  tracks with a distance 11, shown track-frames  621 of  621; range by class (median m) {car=20.0 (n 475), truck=26.6 (n 146)}; σ/Z median 0.113; frame-to-frame |Δ ln R| median 0.0061 (p90 0.0632); size measurements detector 70 / motion 2
alewife_intersection   noise8 tracks with a distance 14, shown track-frames  823 of  823; range by class (median m) {car=14.0 (n 750), truck=14.9 (n 73)}; σ/Z median 0.119; frame-to-frame |Δ ln R| median 0.0081 (p90 0.0332); size measurements detector 86 / motion 6
alewife_intersection   drop10 tracks with a distance 10, shown track-frames  469 of  469; range by class (median m) {car=15.6 (n 362), truck=24.7 (n 107)}; σ/Z median 0.116; frame-to-frame |Δ ln R| median 0.0138 (p90 0.0689); size measurements detector 60 / motion 2
red_light_cyclist      clean  tracks with a distance 13, shown track-frames  626 of  626; range by class (median m) {car=12.5 (n 620), truck=37.7 (n 6)}; σ/Z median 0.084; frame-to-frame |Δ ln R| median 0.0171 (p90 0.0523); size measurements detector 124 / motion 3
red_light_cyclist      noise8 tracks with a distance 18, shown track-frames 1141 of 1141; range by class (median m) {car=7.4 (n 1136), truck=38.3 (n 5)}; σ/Z median 0.099; frame-to-frame |Δ ln R| median 0.0141 (p90 0.0583); size measurements detector 144 / motion 14
red_light_cyclist      drop10 tracks with a distance  9, shown track-frames  512 of  512; range by class (median m) {car=11.0 (n 506), truck=39.4 (n 6)}; σ/Z median 0.087; frame-to-frame |Δ ln R| median 0.0242 (p90 0.0711); size measurements detector 97 / motion 4
appleton_mass_ave      clean  tracks with a distance  3, shown track-frames   39 of   39; range by class (median m) {car=22.8 (n 18), person=79.1 (n 21)}; σ/Z median 0.235; frame-to-frame |Δ ln R| median 0.0165 (p90 0.0216); size measurements detector 2 / motion 1
appleton_mass_ave      noise8 tracks with a distance  0, shown track-frames    0 of    0; range by class (median m) {}; σ/Z median NaN; frame-to-frame |Δ ln R| median NaN (p90 NaN); size measurements detector 0 / motion 0
appleton_mass_ave      drop10 tracks with a distance  1, shown track-frames   29 of   29; range by class (median m) {person=20.1 (n 29)}; σ/Z median 0.094; frame-to-frame |Δ ln R| median 0.0077 (p90 0.0121); size measurements detector 2 / motion 0
```

## Review pass (D-047: bugs, optimizations, errors, misconceptions)
Done after the Phase 5 commit, before Phase 6. Found and fixed:
1. **Misconception: the display rotation says how the phone is held.** The app is locked to portrait, so CameraX always
   reports 90°.
   - Held sideways, a person's height runs along the image's y axis, but the estimate measured x, their width. A
     person at 10 m read 33.3 m.
   - Tilted up or down, the height is foreshortened: +15 % at the centre and up to +39 % off-centre at 30°.
   - Fix (`Upright`): the world's vertical from the accelerometer's gravity (1 s mean, rejected if it is more than 25 %
     away from 1 g), carried into camera axes by the gyro mapping calibrated on this phone (D-033).
   - The height is measured along the image axis the vertical is within 30° of, with no estimate in between or when the
     camera points more than 60° up or down.
   - Foreshortening k = |d_a − d_z·p_a| at the box's centre. That is exact for a vertical segment, perspective
     included: the box centre's shift cancels the finite-size term.
   - The roll is left out of k: the width fills in what a roll takes from the height (2 % at 30°, where cos 30° would
     say 13 %).
   - Test `UprightTest`: every case exact with gravity, and unchanged for a level phone. Without gravity (replays) the
     old rule stays.
2. **Bug: a frame whose capture result had not arrived yet** (no zoom, no lens) got the survey zoom's focal length: 4×
   wrong while zoomed in. Such a frame now keeps the last frame's focal length.
3. **Bug: one detector box, two tracks.** Fusion can match a detection to two blobs, and both tracks then took the same
   box (seen in the public-clip replay: tracks 21 and 22 at 2.88 and 2.84 m on one frame). The box now goes to the
   first track; the other uses its own motion box.
4. **Misconception: the tracker's scale rate is the distance's rate.**
   - The first version predicted ln Z between measurements by Phase 4's scale rate. That rate comes from motion boxes,
     with sizes compensated by the frame's homography when there is no gyro.
   - On the public clips it was badly off. On red_light_cyclist, track #9's detector boxes said 3.3–3.8 m while the
     prediction drove it to 0.5 m; track #6's said 14 m while it fell to 5.5 m.
   - Once the outlier gate (below) was in, the gate refused the right boxes: up to 52 of 120 detector boxes per clip.
   - Fix: the filter has a third state, v = Ż/Z, learned from the measurements themselves (random walk 0.1/s per √s;
     0.3 left the rate at ±0.19/s). The detector box's carry-forward uses it too. Test
     `DistanceTest.filterLearnsTheRate`: after 3 s of a 2 m/s approach, Ż/Z −0.081 ± 0.087 /s (truth −0.142).
   - Replays after the fix: refusals 4–9 per clip (5–8 % of detector boxes, 0–1 on the person clips). The frame-to-frame
     change of ln R fell: median 0.0128 → 0.0018 (crosswalk), 0.0061 → 0.0042 (alewife), 0.0171 → 0.0043 (red light), clean clips, against
     the Phase 5 commit.
   - The σ between measurements is now larger and honest about the unknown rate: median σ/Z 0.10–0.24 on the clean clips (was 0.08–0.24),
     so fewer track-frames are shown.
   - 5–8 % refusals is more than a 5 % detector-box noise would give (0.3 %): real detector boxes on these 320 px street
     clips are noisier than assumed. The phone's own value is a device check (Z1).
5. **Bug: one bad measurement could pull a distance far off.**
   - The case: the box-sharing fix above gave track 22 its own motion box, which covered only part of the person. It said
     55 ± 12 m for someone at about 3 m, and the filter took it.
   - Fix: a measurement more than 3 σ (its own and the filter's) from what the track's filter expects is left out
     (`DistanceFilter.innovationSigmas`). A detector box that disagrees with a track built from motion boxes alone
     starts it again, because the motion boxes were the outliers.
   - No lock-out: three refused measurements in a row that are as trusted as the track's own also start it again.
     That means a detector box, or a motion box on a track without detector boxes; a motion box never overrides
     detector boxes. Test: an object that really moved to 5 m is refused twice, then taken.
   - Focus is gated the same way: AF locked on a fence at 3 m in front of a person at 10 m (±7 %) is left out, and the
     HUD says so. AF on the far background is ±72 % at 30 m: within the gate, and it barely moves the distance.
   - Counted in the export (`distance.rejectedMeasurements`, `distanceTracks[].rejected`).
   - Test: `DistanceStageTest.outlierGate`.
6. **Bug: `focusOn` could leave the zoom test waiting forever.** With no camera or analysis use case yet, or an
   exception while building the action, it returned without calling back, so no further AF action was ever started.
   Every path now calls back. (Found while checking the CameraX docs: a cancelled action completes as a failure,
   which was already handled.)
7. **Reporting:** a track whose label faded between detector passes showed its distance with no class (most of the
   replay's shown frames). It now reports the class whose prior the distance uses. A change of class restarts the
   track's filter (another prior).
8. **Errors in the first draft of D-048, corrected before the commit.**
   - "Fusing in metres leans far": it leans near.
   - A one-state filter's "±0.5 %" was presented like a run; it is computed.
   - A comment said the AF point's orientation is the analysis buffer's; the docs only say "surface orientation"
     (device check Z3).
   - The AF state values are now pinned to the SDK's own constants.
9. **Clean-up:** the 8 new compiler warnings in the Phase 5 test files are gone. The export counts how each frame's
   height axis was chosen (`distance.uprightFrames`).

Checked and left as they are:
- **Detection latency:** a detector box is from the frame the job ran on, carried forward by frames since the match.
  At 0.2/s scale rate and about 50 ms of latency that is 1 %.
- **Cost per frame:** about 100 accelerometer samples are averaged and the focal length is computed per frame.
  Negligible next to the tracker's 0.07–0.38 ms.
- **Range is measured at the box centre:** the tape measure goes to the body too.
- **The zoom compensation in `MotionEngine.withZoom` needs both frames' zoom from their capture results.** Phase 6
  zooms continuously and must check how often the result arrives before the frame (the HUD's "meta hit").

### Results after the review pass
- CI: run [50632614475](https://github.com/MarcosER816/CamReader/actions/runs/50632614475) (`7554656`) **green, both jobs**:
  "BUILD SUCCESSFUL in 12m 8s", **198 tests, 0 failures, 0 errors, 3 skipped** (counted from its `unit-test-results`).
- Local run 2026-12-20: `./gradlew assembleDebug testDebugUnitTest lintDebug` (with `MOTIONSCOUT_REQUIRE_GPU_TEST=1`)
  BUILD SUCCESSFUL. **198 tests, 0 failures, 0 errors, 3 skipped** (the local-only private-clip tests): the 195 of
  `2921b0e`, `UprightTest` (2) and `DistanceStageTest.outlierGate`. Lint: 0 errors, 10 warnings (unchanged). Kotlin
  compiler: 0 warnings in the files this pass compiled.
- The output blocks above are from `2921b0e`. The tests whose numbers changed print, after the review pass:
```
DistanceTest: 11 tests, 0 failures, 0 errors
filter, a 1.90 m man at 10 m with the 1.683 m prior: size only (300 frames) → 8.99 m ± 6.6 % (truth 10 m, 1.6 σ away); after 40 focus readings → 10.11 m ± 1.8 %, size factor 1.136 (truth 1.129)
rate: walking 2 m/s from 20 m, after 3 s at 14.1 m: filter 14.78 m, Ż/Z -0.081 ± 0.087 /s (truth -0.142)
DistanceStageTest: 4 tests, 0 failures, 0 errors
walk: a 1.683 m person, survey zoom 0.6× (UW, fixed focus): 3 s standing at 40 m, then to 10 m at 2 m/s; then zoom 2.4× (tele) and AF
  UW 0.6× at 40 m (motion box) truth 40.00 m  → 40.04 ± 7.62 m ( +0.1 %, σ 19.0 %, 0.00 σ)  size 9 focus 0 factor 1.000
  UW 0.6× at 20 m (walking)  truth 20.00 m  → 20.23 ± 1.56 m ( +1.2 %, σ  7.7 %, 0.15 σ)  size 52 focus 0 factor 1.000
  UW 0.6× at 10 m (walking)  truth 10.00 m  →  9.78 ± 0.70 m ( -2.2 %, σ  7.2 %, 0.31 σ)  size 102 focus 0 factor 1.000
  tele 2.4× at 10 m, size    truth 10.00 m  →  9.93 ± 0.71 m ( -0.7 %, σ  7.1 %, 0.09 σ)  size 16 focus 0 factor 1.000
  tele 2.4× at 10 m, + focus truth 10.00 m  →  9.97 ± 0.70 m ( -0.3 %, σ  7.0 %, 0.05 σ)  size 16 focus 1 factor 1.002
  one detector measurement at 10 m: UW 24.0 px → σ 9.3 %; tele 93.4 px → σ 8.7 %
  summary: detector sizes 85, motion sizes 34, focus {ok=1, lens 3 is fixed-focus=1}
walk: a 1.900 m person, survey zoom 0.6× (UW, fixed focus): 3 s standing at 40 m, then to 10 m at 2 m/s; then zoom 2.4× (tele) and AF
  UW 0.6× at 40 m (motion box) truth 40.00 m  → 34.35 ± 6.37 m (-14.1 %, σ 18.5 %, 0.82 σ)  size 9 focus 0 factor 1.000
  UW 0.6× at 20 m (walking)  truth 20.00 m  → 18.34 ± 1.39 m ( -8.3 %, σ  7.6 %, 1.15 σ)  size 63 focus 0 factor 1.000
  UW 0.6× at 10 m (walking)  truth 10.00 m  →  9.08 ± 0.65 m ( -9.2 %, σ  7.1 %, 1.35 σ)  size 113 focus 0 factor 1.000
  tele 2.4× at 10 m, size    truth 10.00 m  →  8.56 ± 0.61 m (-14.4 %, σ  7.1 %, 2.19 σ)  size 16 focus 0 factor 1.000
  tele 2.4× at 10 m, + focus truth 10.00 m  →  8.68 ± 0.61 m (-13.2 %, σ  7.0 %, 2.02 σ)  size 16 focus 1 factor 1.010
  one detector measurement at 10 m: UW 25.1 px → σ 9.2 %; tele 104.9 px → σ 8.6 %
  summary: detector sizes 100, motion sizes 30, focus {ok=1, lens 3 is fixed-focus=1}
walk: a 1.550 m person, survey zoom 0.6× (UW, fixed focus): 3 s standing at 40 m, then to 10 m at 2 m/s; then zoom 2.4× (tele) and AF
  UW 0.6× at 40 m (motion box) truth 40.00 m  → 45.92 ± 9.14 m (+14.8 %, σ 19.9 %, 0.69 σ)  size 9 focus 0 factor 1.000
  UW 0.6× at 20 m (walking)  truth 20.00 m  → 21.30 ± 1.66 m ( +6.5 %, σ  7.8 %, 0.81 σ)  size 46 focus 0 factor 1.000
  UW 0.6× at 10 m (walking)  truth 10.00 m  → 11.20 ± 0.81 m (+12.0 %, σ  7.2 %, 1.57 σ)  size 96 focus 0 factor 1.000
  tele 2.4× at 10 m, size    truth 10.00 m  → 10.81 ± 0.77 m ( +8.1 %, σ  7.1 %, 1.09 σ)  size 16 focus 0 factor 1.000
  tele 2.4× at 10 m, + focus truth 10.00 m  → 10.78 ± 0.76 m ( +7.8 %, σ  7.0 %, 1.07 σ)  size 16 focus 1 factor 0.998
  one detector measurement at 10 m: UW 21.0 px → σ 9.5 %; tele 84.6 px → σ 8.7 %
  summary: detector sizes 76, motion sizes 37, focus {ok=1, lens 3 is fixed-focus=1}
outlier gate: {motion box=4} (bad motion boxes; distance stays 10.00 m), restart on the first detector box → 10.00 m, AF on a fence at 3 m: {focus=1}, AF at 30 m: moved 10.00 → 10.17 m
UprightTest: 2 tests, 0 failures, 0 errors (all 27 rows exact with gravity; a few rows here)
tilt  0.0° at p +0.0, 10.0 m: with gravity 10.000 m (-0.00 %), without 10.000 m (-0.00 %)
tilt  0.0° at p +0.3, 10.0 m: with gravity 10.000 m (-0.00 %), without 10.000 m (-0.00 %)
tilt 15.0° at p +0.0, 10.0 m: with gravity 10.000 m (-0.00 %), without 10.348 m (+3.48 %)
tilt 15.0° at p +0.3, 10.0 m: with gravity 10.000 m (+0.00 %), without 11.252 m (+12.52 %)
tilt 30.0° at p +0.0, 10.0 m: with gravity 10.000 m (+0.00 %), without 11.527 m (+15.27 %)
tilt 30.0° at p +0.3, 10.0 m: with gravity 10.000 m (-0.00 %), without 13.941 m (+39.41 %)
sideways at 10 m: with gravity 10.000 m, by the display rotation 33.315 m (measures the width)
DistanceReplayTest: 1 tests, 0 failures, 0 errors
crosswalk_close_call   clean  tracks with a distance  5, shown track-frames  119 of  160; range by class (median m) {car=9.8 (n 46), person=14.3 (n 73)}; σ/Z median 0.237; frame-to-frame |Δ ln R| median 0.0018 (p90 0.0110); size measurements detector 5 / motion 2; gated out {motion box=1}
crosswalk_close_call   noise8 tracks with a distance  2, shown track-frames   83 of   95; range by class (median m) {car=9.1 (n 80), person=2.3 (n 3)}; σ/Z median 0.207; frame-to-frame |Δ ln R| median 0.0389 (p90 0.0443); size measurements detector 10 / motion 0; gated out {}
crosswalk_close_call   drop10 tracks with a distance  7, shown track-frames  137 of  144; range by class (median m) {car=9.0 (n 34), person=2.7 (n 103)}; σ/Z median 0.189; frame-to-frame |Δ ln R| median 0.0052 (p90 0.0233); size measurements detector 9 / motion 3; gated out {motion box=1}
alewife_intersection   clean  tracks with a distance 11, shown track-frames  485 of  621; range by class (median m) {car=17.8 (n 392), truck=26.3 (n 93)}; σ/Z median 0.193; frame-to-frame |Δ ln R| median 0.0042 (p90 0.0383); size measurements detector 67 / motion 2; gated out {detector box=8}
alewife_intersection   noise8 tracks with a distance 14, shown track-frames  708 of  823; range by class (median m) {car=19.9 (n 640), truck=18.2 (n 68)}; σ/Z median 0.231; frame-to-frame |Δ ln R| median 0.0086 (p90 0.0309); size measurements detector 79 / motion 11; gated out {detector box=9, motion box=3}
alewife_intersection   drop10 tracks with a distance 10, shown track-frames  378 of  469; range by class (median m) {car=15.3 (n 307), truck=25.8 (n 71)}; σ/Z median 0.184; frame-to-frame |Δ ln R| median 0.0053 (p90 0.0483); size measurements detector 57 / motion 3; gated out {detector box=8}
red_light_cyclist      clean  tracks with a distance 13, shown track-frames  560 of  626; range by class (median m) {car=14.2 (n 554), truck=38.9 (n 6)}; σ/Z median 0.096; frame-to-frame |Δ ln R| median 0.0043 (p90 0.0282); size measurements detector 120 / motion 6; gated out {detector box=6}
red_light_cyclist      noise8 tracks with a distance 18, shown track-frames 1002 of 1141; range by class (median m) {car=7.0 (n 997), truck=39.1 (n 5)}; σ/Z median 0.154; frame-to-frame |Δ ln R| median 0.0108 (p90 0.0401); size measurements detector 116 / motion 24; gated out {detector box=4, motion box=12}
red_light_cyclist      drop10 tracks with a distance  9, shown track-frames  468 of  512; range by class (median m) {car=13.2 (n 462), truck=39.0 (n 6)}; σ/Z median 0.103; frame-to-frame |Δ ln R| median 0.0092 (p90 0.0438); size measurements detector 95 / motion 8; gated out {detector box=9}
appleton_mass_ave      clean  tracks with a distance  3, shown track-frames   39 of   39; range by class (median m) {car=24.0 (n 18), person=67.6 (n 21)}; σ/Z median 0.240; frame-to-frame |Δ ln R| median 0.0014 (p90 0.0058); size measurements detector 2 / motion 1; gated out {}
appleton_mass_ave      noise8 tracks with a distance  0, shown track-frames    0 of    0; range by class (median m) {}; σ/Z median NaN; frame-to-frame |Δ ln R| median NaN (p90 NaN); size measurements detector 0 / motion 0; gated out {}
appleton_mass_ave      drop10 tracks with a distance  1, shown track-frames   29 of   29; range by class (median m) {person=21.2 (n 29)}; σ/Z median 0.224; frame-to-frame |Δ ln R| median 0.0015 (p90 0.0040); size measurements detector 2 / motion 0; gated out {}
```
- The known-size table (`knownSizeAtKnownDistancesWithin2Percent`) is unchanged: 46 rows, worst exact error 2.84e-15.
- Walk: every estimate is still within ±25 % and 3 σ. The widest is the 1.90 m person on the tele, −14.4 % at 2.19 σ:
  the prior's own bias (1.683 m for a 1.90 m man), which only a focus reading or the person's real height removes.
  The σ grew a little (6.5–7.0 % → 7.0–7.2 % at 10 m): the unknown rate adds to it between measurements.

## Device checks (Mark, tape measure) — deferred (D-045)
Z1–Z4 in [DEVICE_CHECKS.md](../DEVICE_CHECKS.md), "Phase 5". Target ±25 % for 5–20 m (MASTER_PROMPT), unchanged.

| True distance (tape) | App at survey 0.6× (m ± σ) | App after Zoom 2.4× (m ± σ) | Focus reading usable? | Error |
|---|---|---|---|---|
| 5 m | pending | pending | pending | pending |
| 10 m | pending | pending | pending | pending |
| 20 m | pending | pending | pending | pending |
| 40 m | pending | pending | pending | pending |

## Limitations (also in STATUS and D-048)
- Real accuracy is unmeasured: tape-measure check Z1.
- The prior is a standing adult: children, seated people and riders read too far.
- The phone's tilt is corrected from gravity (review pass). The device-to-camera axes come from the gyro calibration
  (D-033), not from a measured tilt (device check Z1's tilted reading).
- Double-deckers read about 20 % near; trucks have a weak prior (±25 % alone); classes without a prior get no size
  estimate.
- The survey lens (ultrawide) is fixed-focus, so focus exists only after zooming. On the tele it is ±12 % at 5 m and ±24 % at
  10 m, with nothing beyond 31.6 m. Its σ is an assumption.
- Whether CameraX's AF point lands on the object (`SurfaceOrientedMeteringPointFactory` with the analysis use case) is
  device check Z3.
- A lens switch restarts the track and its distance. Carrying tracks across a zoom or lens change is Phase 6 task 3.
- Detector boxes come from an older frame (detection latency); they are carried forward by frames since the match.
- There are no photos before Phase 6: "capture metadata" is the Diagnostics export's `distanceTracks`.
