# PHASE 4 proof — Tracking, 3D motion vector & prediction (including turns)

Status: **AWAITING DEVICE VERIFICATION** (automated proof complete; device checks T1–T3 in
[DEVICE_CHECKS.md](../DEVICE_CHECKS.md) are Mark's, deferred with the Phase 2 and 3 checks at his request, D-045).

- Code: commit `df98f14`, version `0.4.0-phase4`; review pass `634da4e` (D-047).
- CI: run [50569884449](https://github.com/MarcosER816/CamReader/actions/runs/50569884449) (`df98f14`) **green, both jobs**, and run
  [50570622699](https://github.com/MarcosER816/CamReader/actions/runs/50570622699) (`634da4e`, review pass) **green, both jobs**:
  "BUILD SUCCESSFUL in 8m 50s", **180 tests, 0 failures, 0 errors, 3 skipped** (the local-only private-clip tests).
  Artifacts: `motionscout-debug-apk`, `unit-test-results`, `track-csv` (the replays' CSVs), `model-validation-report`.
- Local run 2026-12-20: `./gradlew assembleDebug testDebugUnitTest lintDebug --rerun-tasks` (with `MOTIONSCOUT_REQUIRE_GPU_TEST=1`) BUILD
  SUCCESSFUL in 17 m 34 s; **179 tests, 0 failures, 0 errors, 3 skipped** (the local-only private-clip tests, now including
  `TrackFixtureLocalTest`); lint 0 errors, 10 warnings (as before); 15 Kotlin compiler warnings (as before). The outputs
  below are from the track tests re-run afterwards (`--tests 'com.motionscout.track.*'`, 24 tests, 0 failures, 1 skipped; one printed
  label was reworded in between, no code change).
- Design, numbers and limitations: D-046.

## What was built (`app/src/main/java/com/motionscout/track/`)
| Task | Where |
|---|---|
| 1. OC-SORT in Kotlin (justified over ByteTrack in D-046): state [cx, cy, s, r, vx, vy, vs] as a centre filter [x, y, vx, vy, ω] and a size filter [ln size, its rate, ln aspect]; every track (state, covariance, saved state, last observations) warped by the frame's ego-motion homography **before** association; Phase 2 id hint, Hungarian on IoU + Mahalanobis + direction, OCR on the last observation | `ObjectTracker`, `MotionFilters`, `SmallMat` |
| 2. Turns: ORU re-update after a gap, OCM velocity-direction term, and IMM (CV + coordinated turn), added because CV alone fails the 90°/s arc (below) | `CentreFilter` (`imm`), `ObjectTracker.reUpdate`, `direction` |
| 3. 3D motion vector per track: angular velocity (own pixel velocity ÷ focal px, exact off-axis bearing rate), Ż/Z = −(ds/dt)/s, τ = s/(ds/dt), APPROACHING / RECEDING / LATERAL with hysteresis, v/Z and `metric(Z)` for Phase 5 | `Kinematics`, `Motion3d` |
| 4. Predictor API `predict(trackId, dtMs)` → box + 4×4 covariance over (cx, cy, w, h) | `TrackFrame.predict` |
| 5. Lifecycle tentative → confirmed (3 hits) → lost (kept 60 frames = 2 s) → deleted (or left the picture) | `ObjectTracker`, `TrackStats` |
| 6. Overlay `#id class ▲ τ / ▼ (lost)`, 0.5 s velocity arrow, predicted path dots for the next 1 s (every 0.2 s), dashed lost boxes; HUD track line and approaching track; `tracking` block in Export stats; Probe → `tracker` self-test | `ui/MotionOverlay`, `ui/SurveyScreen`, `camera/SurveySession`, `TrackingStage`, `probe/ProbeRunner` |
| Offline replay: Mark's three clips (derived tracker input in `testdata/phone/phase4_tracker_input_*.txt`, numbers only) and the four public clips, clean and degraded; CSV of tracks per frame | `TrackReplayTest`, `TrackFixtureLocalTest` |

The motion engine now passes its horizontal field of view, the gyro rotation and a restart counter with each result
(`MotionResult.hFovDeg`, `rotationH`, `segment`); detection receives the blobs relabelled with track ids.

## Automated proof

### Synthetic trajectories, no images (`TrackScenarioTest`, `TrackScenarios`)
320 × 240 work frame, 30 fps, ultrawide intrinsics (hFOV 96.9°). Object 20 × 40 px at 45 px/s. Measurement noise: centre
0.03 of the size + 0.2 px, width and height 5 %. Scenarios:
- straight line;
- constant-turn arcs at 45°/s (120 frames) and 90°/s (90 frames);
- stop-and-go (2.8 s cycle, 0.3 s ramps);
- approaching and receding between 10 m and 3 m at 1.4 m/s (the box grows or shrinks as 1/Z);
- a 10-frame occlusion (frames 60–70) and a 2 s one (frames 50–110);
- two objects crossing, which Phase 2 would see as one blob while they overlap (one union observation).

"pan" moves the camera on every frame: a rotation homography of yaw 10°·sin(2π·0.25 t), pitch 3°·sin(2π·0.5 t) and
roll 1°·sin(2π·0.3 t), plus 0.05° tremor, applied to the truth and given to the tracker as the frame's homography.

Scoring:
- Truth objects and confirmed, seen tracks are matched one to one (Hungarian). An id switch is a truth object
  whose matched track id changes.
- Scored frames come after a 1 s warm-up. Hidden frames are not scored, nor merged frames for the error, nor the flag
  for 1 s after a merge.
- err is the distance between the 0.5 s-ahead prediction and the true centre, ÷ the true box diagonal.
- flag is the share of frames with the expected APPROACHING / RECEDING / LATERAL.
- ttc err is |τ − τ_true| / |τ_true|.

**X = 0.25 of the box diagonal** (D-046): a square box shifted by 0.25 of its diagonal still overlaps its true place at
IoU ≈ 0.48 (above OC-SORT's 0.3), and a crop with half-box margins still holds the whole object.

Pass rule (asserted for every row of the shipped tracker): 0 id switches, err median < 0.25, flag ≥ 0.95, coverage ≥ 0.95.
Seeds 1–20 are scored; tuning used seeds 101–110 only. Output of the run (the CV rows are the same tracker with the IMM
off, for the decision below):

```
Phase 4 scenarios, seeds 1–20, X = 0.25 of the box diagonal
STRAIGHT  still IMM  switches 0  coverage 1.000  err median 0.045 p90 0.082  flag 1.000  ttc err –  frames 2400
STRAIGHT  still CV   switches 0  coverage 1.000  err median 0.065 p90 0.114  flag 1.000  ttc err –  frames 2400
ARC45     still IMM  switches 0  coverage 1.000  err median 0.098 p90 0.168  flag 1.000  ttc err –  frames 1800
ARC45     still CV   switches 0  coverage 1.000  err median 0.160 p90 0.231  flag 1.000  ttc err –  frames 1800
ARC90     still IMM  switches 0  coverage 1.000  err median 0.142 p90 0.224  flag 1.000  ttc err –  frames 1200
ARC90     still CV   switches 0  coverage 1.000  err median 0.305 p90 0.369  flag 1.000  ttc err –  frames 1200
STOP_GO   still IMM  switches 0  coverage 1.000  err median 0.147 p90 0.430  flag 1.000  ttc err –  frames 2700
STOP_GO   still CV   switches 0  coverage 1.000  err median 0.122 p90 0.397  flag 1.000  ttc err –  frames 2700
APPROACH  still IMM  switches 0  coverage 1.000  err median 0.035 p90 0.061  flag 0.980  ttc err 0.248  frames 2400
APPROACH  still CV   switches 0  coverage 1.000  err median 0.056 p90 0.098  flag 0.980  ttc err 0.248  frames 2400
RECEDE    still IMM  switches 0  coverage 1.000  err median 0.045 p90 0.082  flag 1.000  ttc err 0.199  frames 2400
RECEDE    still CV   switches 0  coverage 1.000  err median 0.074 p90 0.130  flag 1.000  ttc err 0.199  frames 2400
OCCLUSION still IMM  switches 0  coverage 1.000  err median 0.046 p90 0.083  flag 1.000  ttc err –  frames 2200
OCCLUSION still CV   switches 0  coverage 1.000  err median 0.065 p90 0.114  flag 1.000  ttc err –  frames 2200
CROSSING  still IMM  switches 0  coverage 1.000  err median 0.049 p90 0.107  flag 1.000  ttc err –  frames 4280
CROSSING  still CV   switches 0  coverage 1.000  err median 0.068 p90 0.138  flag 1.000  ttc err –  frames 4280
OCCLUSION_LONG still IMM  switches 0  coverage 1.000  err median 0.044 p90 0.081  flag 1.000  ttc err –  frames 1200
OCCLUSION_LONG still CV   switches 0  coverage 1.000  err median 0.063 p90 0.110  flag 1.000  ttc err –  frames 1200
STRAIGHT  pan   IMM  switches 0  coverage 1.000  err median 0.047 p90 0.086  flag 1.000  ttc err –  frames 2400
STRAIGHT  pan   CV   switches 0  coverage 1.000  err median 0.065 p90 0.117  flag 1.000  ttc err –  frames 2400
ARC45     pan   IMM  switches 0  coverage 1.000  err median 0.099 p90 0.167  flag 1.000  ttc err –  frames 1800
ARC45     pan   CV   switches 0  coverage 1.000  err median 0.159 p90 0.224  flag 1.000  ttc err –  frames 1800
ARC90     pan   IMM  switches 0  coverage 1.000  err median 0.141 p90 0.229  flag 1.000  ttc err –  frames 1200
ARC90     pan   CV   switches 0  coverage 1.000  err median 0.305 p90 0.379  flag 1.000  ttc err –  frames 1200
STOP_GO   pan   IMM  switches 0  coverage 1.000  err median 0.143 p90 0.426  flag 1.000  ttc err –  frames 2700
STOP_GO   pan   CV   switches 0  coverage 1.000  err median 0.129 p90 0.394  flag 1.000  ttc err –  frames 2700
APPROACH  pan   IMM  switches 0  coverage 1.000  err median 0.034 p90 0.061  flag 0.978  ttc err 0.252  frames 2400
APPROACH  pan   CV   switches 0  coverage 1.000  err median 0.055 p90 0.100  flag 0.978  ttc err 0.252  frames 2400
RECEDE    pan   IMM  switches 0  coverage 1.000  err median 0.044 p90 0.080  flag 1.000  ttc err 0.197  frames 2400
RECEDE    pan   CV   switches 0  coverage 1.000  err median 0.072 p90 0.130  flag 1.000  ttc err 0.197  frames 2400
OCCLUSION pan   IMM  switches 0  coverage 1.000  err median 0.048 p90 0.091  flag 1.000  ttc err –  frames 2200
OCCLUSION pan   CV   switches 0  coverage 1.000  err median 0.065 p90 0.120  flag 1.000  ttc err –  frames 2200
CROSSING  pan   IMM  switches 0  coverage 1.000  err median 0.052 p90 0.114  flag 1.000  ttc err –  frames 4280
CROSSING  pan   CV   switches 0  coverage 1.000  err median 0.069 p90 0.144  flag 1.000  ttc err –  frames 4280
OCCLUSION_LONG pan   IMM  switches 0  coverage 1.000  err median 0.047 p90 0.090  flag 1.000  ttc err –  frames 1200
OCCLUSION_LONG pan   CV   switches 0  coverage 1.000  err median 0.064 p90 0.115  flag 1.000  ttc err –  frames 1200
```

All 18 shipped rows pass (still and pan): **0 id switches** in every scenario, including the 10-frame and 2 s
occlusions and the crossing; worst err median 0.147 (stop-and-go); flags 0.978–1.000.

### IMM decision: constant velocity alone fails the turn (`constantVelocityAloneFails`)
Task 2 says to add IMM if CV alone loses turning objects. CV's process noise (sizes/s^1.5), seeds 1–20:

```
CV alone, seeds 1–20: q = singleAccel (acceleration density, sizes/s^1.5), worst median error, failing scenarios
  q 0.5  worst err median 0.356  id switches 0  ARC90 still 0.356 pan 0.355  failing: ARC90/still ARC90/pan
  q 1.0  worst err median 0.305  id switches 0  ARC90 still 0.305 pan 0.305  failing: ARC90/still ARC90/pan
  q 2.0  worst err median 0.279  id switches 6  ARC90 still 0.276 pan 0.279  failing: ARC90/still CROSSING/still ARC90/pan CROSSING/pan
  q 3.0  worst err median 0.275  id switches 26  ARC90 still 0.266 pan 0.275  failing: ARC90/still CROSSING/still ARC90/pan CROSSING/pan
  q 4.0  worst err median 0.279  id switches 28  ARC90 still 0.270 pan 0.279  failing: ARC90/still CROSSING/still ARC90/pan CROSSING/pan
```

Low noise lags the 90°/s arc (err > 0.25). High noise widens the gates until the two crossing objects swap. No CV
setting passes, so the IMM (CV + coordinated turn) is shipped: on the 90°/s arc it gives 0.142 still and 0.141 pan.

### Filters, kinematics, tracker behaviour (unit tests)
- `MotionFiltersTest` (5 tests):
  - the coordinated-turn step equals RK4 integration to 10⁻⁶, and its Jacobian matches finite differences;
  - the IMM finds the model: ω ≈ 0 on a straight path; on a 1.5 rad/s turn the turn probability rises from 0.55 to 0.76 and the turn model's rate is 1.44 rad/s;
  - warping the filter follows the camera;
  - the size rate converges (within 0.05/s), and one box of twice the size moves it by less than 0.1/s.
- `KinematicsTest` (4 tests):
  - angular velocity = pixel velocity ÷ focal length;
  - the off-centre bearing rate equals the angle between two rays;
  - τ and the flag, with hysteresis;
  - (Vx, Vy, Vz) rebuilt from v/Z and Z.
- `ObjectTrackerTest` (10 tests):
  - lifecycle (lost for exactly 60 frames, then deleted);
  - a tentative track is dropped after one miss;
  - Phase 2 sightings confirm at once;
  - an object leaving the picture is deleted in < 20 frames;
  - predictor API (box, covariance growing with dt, null for an unknown id);
  - ego warp: a still object under a pan has under 10⁻¹² px/s of own speed (45 px/s without the warp);
  - ORU after a 10-frame occlusion, and with a 0.2 s dropped frame inside the gap (review pass);
  - OCR re-finds a drifted track (with OCR off the id changes 1 → 2);
  - the Phase 2 id hint.

Printed by the unit tests (same run):

```
ObjectTrackerTest: tests="10" skipped="0" failures="0" errors="0"
  without OCR: ids 1 → 2
  re-found speed with a 0.2 s frame drop in the gap: 44.99804915172811 px/s (true 45)
  own speed of a still object under pan: with warp 1.8724202358711092E-13 px/s, without 45.1474629940691 px/s
MotionFiltersTest: tests="5" skipped="0" failures="0" errors="0"
  turn prob straight 0.5524253276554996, turning 0.756919850176857, ω estimate 1.0923031487579378
  rate before 0.19529163282276724, after one doubled box 0.21078322763323828
KinematicsTest: tests="4" skipped="0" failures="0" errors="0"
```

### Replays (informational): Mark's clips and the public clips (`TrackReplayTest`)
There is no ground truth on real clips, so "id changes" are measured the same way for the tracks and for Phase 2's own
blob ids. An id change is an id seen for the first time within 1.5 sizes of where another id was last seen, at most
15 frames earlier, that other id not being seen now. Mark's clips are the three 10 s compact clips of 2026-12-18. They
are replayed from derived tracker input: boxes, homographies, gyro rotation and time, no images (made locally with
`TrackFixtureLocalTest` from the private clips at 4× upscale, as the phone runs them). The public clips are run through
the Phase 2 engine here, clean and with `FrameAugment` noise σ 8 and 10 % dropped frames with 3 ms jitter.

```
public_crosswalk_close_call        0.07 min  frames 119  ids: tracks 30, Phase 2 blobs 38  id changes: tracks 8 (122.0/min), Phase 2 12 (183.1/min)  refound 46  restarts 20  lifetime median 29 frames  radial {APPROACHING=37, RECEDING=36, LATERAL=175}  ms median 0.184 p95 0.611
public_alewife_intersection        0.07 min  frames 119  ids: tracks 11, Phase 2 blobs 13  id changes: tracks 1 (15.3/min), Phase 2 2 (30.5/min)  refound 3  restarts 6  lifetime median 67 frames  radial {APPROACHING=88, RECEDING=11, LATERAL=102}  ms median 0.039 p95 0.095
public_red_light_cyclist           0.07 min  frames 119  ids: tracks 19, Phase 2 blobs 22  id changes: tracks 3 (45.8/min), Phase 2 5 (76.3/min)  refound 11  restarts 12  lifetime median 70 frames  radial {APPROACHING=183, RECEDING=56, LATERAL=154}  ms median 0.049 p95 0.147
public_appleton_mass_ave           0.07 min  frames 119  ids: tracks 10, Phase 2 blobs 11  id changes: tracks 0 (0.0/min), Phase 2 0 (0.0/min)  refound 20  restarts 5  lifetime median 39 frames  radial {APPROACHING=0, RECEDING=10, LATERAL=33}  ms median 0.016 p95 0.054
20261218_150938_compact_10s        0.17 min  frames 300  ids: tracks 86, Phase 2 blobs 104  id changes: tracks 9 (54.2/min), Phase 2 12 (72.3/min)  refound 252  restarts 143  lifetime median 69 frames  radial {APPROACHING=95, RECEDING=182, LATERAL=608}  ms median 0.113 p95 0.378
20261218_165951_compact_10s        0.17 min  frames 300  ids: tracks 71, Phase 2 blobs 82  id changes: tracks 14 (84.3/min), Phase 2 18 (108.4/min)  refound 173  restarts 128  lifetime median 67 frames  radial {APPROACHING=124, RECEDING=33, LATERAL=500}  ms median 0.108 p95 0.277
20261218_170307_compact_10s        0.17 min  frames 300  ids: tracks 70, Phase 2 blobs 86  id changes: tracks 5 (30.1/min), Phase 2 9 (54.2/min)  refound 79  restarts 54  lifetime median 62 frames  radial {APPROACHING=46, RECEDING=30, LATERAL=298}  ms median 0.068 p95 0.224
public_crosswalk_close_call_noise8 0.07 min  frames 119  ids: tracks 22, Phase 2 blobs 29  id changes: tracks 4 (61.0/min), Phase 2 7 (106.8/min)  refound 25  restarts 20  lifetime median 39 frames  radial {APPROACHING=12, RECEDING=36, LATERAL=172}  ms median 0.057 p95 0.169
public_crosswalk_close_call_drop10 0.06 min  frames 105  ids: tracks 28, Phase 2 blobs 37  id changes: tracks 11 (170.6/min), Phase 2 16 (248.2/min)  refound 40  restarts 22  lifetime median 26 frames  radial {APPROACHING=34, RECEDING=30, LATERAL=142}  ms median 0.029 p95 0.116
public_alewife_intersection_noise8 0.07 min  frames 119  ids: tracks 22, Phase 2 blobs 29  id changes: tracks 2 (30.5/min), Phase 2 6 (91.5/min)  refound 26  restarts 20  lifetime median 66 frames  radial {APPROACHING=97, RECEDING=17, LATERAL=168}  ms median 0.052 p95 0.188
public_alewife_intersection_drop10 0.06 min  frames 105  ids: tracks 10, Phase 2 blobs 12  id changes: tracks 3 (46.5/min), Phase 2 3 (46.5/min)  refound 5  restarts 7  lifetime median 65 frames  radial {APPROACHING=77, RECEDING=11, LATERAL=76}  ms median 0.020 p95 0.050
public_red_light_cyclist_noise8    0.07 min  frames 119  ids: tracks 31, Phase 2 blobs 42  id changes: tracks 9 (137.3/min), Phase 2 13 (198.3/min)  refound 46  restarts 28  lifetime median 70 frames  radial {APPROACHING=87, RECEDING=147, LATERAL=305}  ms median 0.068 p95 0.245
public_red_light_cyclist_drop10    0.06 min  frames 105  ids: tracks 12, Phase 2 blobs 17  id changes: tracks 2 (31.0/min), Phase 2 4 (62.0/min)  refound 22  restarts 15  lifetime median 74 frames  radial {APPROACHING=143, RECEDING=49, LATERAL=123}  ms median 0.030 p95 0.061
public_appleton_mass_ave_noise8    0.07 min  frames 119  ids: tracks 8, Phase 2 blobs 8  id changes: tracks 0 (0.0/min), Phase 2 0 (0.0/min)  refound 14  restarts 14  lifetime median 40 frames  radial {APPROACHING=0, RECEDING=1, LATERAL=45}  ms median 0.012 p95 0.079
public_appleton_mass_ave_drop10    0.06 min  frames 105  ids: tracks 11, Phase 2 blobs 12  id changes: tracks 1 (15.5/min), Phase 2 1 (15.5/min)  refound 13  restarts 8  lifetime median 16 frames  radial {APPROACHING=0, RECEDING=1, LATERAL=45}  ms median 0.010 p95 0.030
```

| Clip | ids (tracks / Phase 2) | id changes per min (tracks / Phase 2) |
|---|---|---|
| Mark 150938 | 86 / 104 | 54.2 / 72.3 |
| Mark 165951 | 71 / 82 | 84.3 / 108.4 |
| Mark 170307 | 70 / 86 | 30.1 / 54.2 |
| crosswalk_close_call | 30 / 38 | 122.0 / 183.1 |
| alewife_intersection | 11 / 13 | 15.3 / 30.5 |
| red_light_cyclist | 19 / 22 | 45.8 / 76.3 |
| appleton_mass_ave | 10 / 11 | 0 / 0 |

The tracks have fewer id changes than Phase 2's ids on every clip that has any, and the same or fewer with noise and with
dropped frames. The flags on Mark's clips (20–31 % of track-frames approaching or receding) cannot be checked without
ground truth; device check T1 does that.

**CSV of tracks** per frame (frame, t_s, id, state, seen, x, y, w, h, vx, vy, turn_rate, turn_prob, hits, lost_frames,
blob_id, scale_rate, ttc_s, radial, angular_deg_s): Mark's clips in [phase4_tracks/](phase4_tracks/) (numbers only), all
clips in the CI artifact `track-csv`.

## Review pass (D-047: bugs, optimizations, errors, misconceptions)
Done after the phase was built, at Mark's request. What was checked:
- **Filters:**
  - the IMM mixing and model-probability update against Blom & Bar-Shalom's steps;
  - the turn step and its Jacobian (already tested);
  - the Joseph-form updates;
  - the size filter's robust update.
- **Tracker:** the association stages, ORU, OCM, OCR, the lifecycle and the reset paths.
- **Kinematics:** checked against its formulas.
- **Wiring:** threads (the motion thread writes, the UI reads immutable frames and counters), the predictor's covariance indices, and the overlay.
- **Numbers in D-046:** IoU 0.4776 for a square shifted by 0.25 of its diagonal along an axis.

Found and fixed:
1. **Bug, ORU spacing.** The virtual path after a gap was spaced by frame count, as in OC-SORT, whose frames are evenly spaced. Here a dropped frame inside the gap bent the path and skewed the re-found speed. New test `reUpdateFollowsTimeNotFrameCount`, with a 0.2 s frame drop inside a 10-frame gap:
   - before the fix: 55.7 px/s for a true 45;
   - after: 45.0 px/s.
   - The path is now spaced by time.
   - Effect elsewhere: the synthetic scenarios are unchanged (even frames). On the replays, one track-frame flag changed on `red_light_cyclist_drop10`, and a few CSV values changed in the third decimal on Mark's clips (jittered timestamps).
2. **Bug, stale list after a reset.** A reset (motion restart, or a gap over 0.5 s) cleared the tracks but not the list of recently deleted ones. A new track in the new view could then count as a "suspected switch" against a box from the old view. The list is now cleared too; this only affects the diagnostics counter.
3. **Misconception (Phase 2 code, used by Phase 4).** The field of view given to the gyro model and to the angular velocity comes from the lens's nominal focal length and ignores the zoom ratio:
   - at survey zoom (0.6×, the ultrawide's full view) the focal length it implies is 2.0 % off the lens's own calibration (1453 px nominal vs 1425 px from LENS_INTRINSIC_CALIBRATION at full resolution; hFOV 96.9° vs 98.0°);
   - once the camera zooms (Phase 6) it would be wrong by the zoom factor.
   - Phase 5 replaces it with the camera model from the profile: calibration first, zoom and stream scaling included (D-048).

Checked, no change needed:
- The IMM's model probabilities: 0.55 straight is expected, because the turn model contains the straight one.
- A lost track's gate widens while it is unseen. It is still limited by the scale check (sizes within 2×) and by the 2 s age limit; `OCCLUSION_LONG` and the crossing scenario pass with it.
- Per-frame allocations: the tracker takes 0.07–0.38 ms per frame on the desktop, so there is nothing worth optimizing yet.

## D-055: box kept on a stopped object, only things that really moved shown (0.9.3-phase9, Mark's request of 2026-12-21)
Mark: "It loses the object or person when it stops moving … too much noise … it detects too much and don't maintain the
box … chose precision over efficiency". Design and numbers in D-055. New: the "has it really moved?" gate and the
appearance hold in `ObjectTracker`, `Template` (`track/Appearance.kt`), `HoldScenarios`; the motion stage now passes its
320 × 240 work image (`MotionResult.work`).

- Code and CI: commit `4130c3c`, CI run [50852936972](https://github.com/MarcosER816/CamReader/actions/runs/50852936972) green, both jobs ("BUILD SUCCESSFUL in 17m 20s", 328 tests, 0 failures); local full run (assembleDebug, testDebugUnitTest, lintDebug, `--rerun-tasks`, GPU test required) BUILD SUCCESSFUL in 16 m 14 s, 328 tests, 0 failures, 5 skipped (local-only and tuning tests), lint 12 warnings (as before), 0 Kotlin warnings.
- `TrackHoldTest` (synthetic textured scene; motion boxes only while the thing moves):

```
stop-and-go, hold on: StopAndGo(stopFrames=90, pan=0, ids=1, stopFramesOnIt=90, stopFramesShown=90); hold off: StopAndGo(stopFrames=90, pan=0, ids=2, stopFramesOnIt=0, stopFramesShown=0)
stop-and-go under a 1 px/frame pan: StopAndGo(stopFrames=60, pan=1, ids=1, stopFramesOnIt=60, stopFramesShown=60)
held until frame 69 (person gone at 70)
box over background: OverBackground(lookPassed=0, lookFailed=6, heldFrames=0)
jittering noise: shown ids before the gate 8, after 0
real mover shown from frame 5
```

- `TrackPrecisionReplayTest` (informational; before = no gate and no hold; "on a detector box" = share of shown, seen
  track-frames overlapping a recorded detector box of person, bicycle, car, motorcycle, bus or truck in that frame):

```
20261218_150938_compact_10s before: ids  86, seen track-frames  885 (2.95/frame) | after: ids  26, track-frames  405 (1.35/frame), held 0, verified 26
20261218_165951_compact_10s before: ids  71, seen track-frames  657 (2.19/frame) | after: ids  11, track-frames  219 (0.73/frame), held 0, verified 11
20261218_170307_compact_10s before: ids  70, seen track-frames  374 (1.25/frame) | after: ids  17, track-frames  140 (0.47/frame), held 0, verified 17
crosswalk_close_call       before: ids  30, seen track-frames  248 (2.08/frame), on a detector box 18 % | after: ids  12, track-frames  309 (2.60/frame), on a detector box 10 %, held 170 (on a detector box 13 %), verified 12 | gate only: track-frames 140, on a detector box 7 %
alewife_intersection       before: ids  11, seen track-frames  201 (1.69/frame), on a detector box 92 % | after: ids   6, track-frames  146 (1.23/frame), on a detector box 95 %, held 0, verified 6 | gate only: track-frames 146, on a detector box 95 %
red_light_cyclist          before: ids  19, seen track-frames  393 (3.30/frame), on a detector box 83 % | after: ids  12, track-frames  313 (2.63/frame), on a detector box 86 %, held 15 (on a detector box 87 %), verified 12 | gate only: track-frames 298, on a detector box 87 %
appleton_mass_ave          before: ids  10, seen track-frames   43 (0.36/frame), on a detector box 23 % | after: ids   4, track-frames   10 (0.08/frame), on a detector box 40 %, held 0, verified 4 | gate only: track-frames 10, on a detector box 40 %
```

  The phone clips have boxes but no images, so only the gate acts there. Crosswalk is filmed from a bicycle: its boxes
  are mostly the handlebar, the rider's hand and the wheel (seen in the frames, which are not committed), which move
  against the stabilised background and have no detector class; the hold keeps those too. Cost: track-frames on a
  detector box fell (alewife 185 → 139, red light 326 → 269, appleton 10 → 4, crosswalk 45 → 31): new movers are drawn
  ~5 frames later and short tracks that never move 0.3 of their size are not drawn.
- How the thresholds were picked: the hold first held background patches on the moving-camera clips (red light 83 →
  54 %, appleton 23 → 12 % on a detector box), so it got the look check, the stopped / moving split and the 5-frame cap
  (held frames now as precise as the observed ones). The gate's single-box version (`verifyWindow = 1`) let jittering
  noise through in the synthetic test; 2-box means, the chord path and the jump restart stopped it. A straight-path
  measure on raw boxes hid slow walkers with noisy boxes (every `AutoCaptureTest` failed); the chord path fixed that.
  The local `sweep` test prints the comparison.
- Probe → `tracker` on the phone now includes the `hold` block (device check T3 covers it).

## D-057: the detector corrects the tracker (0.9.5)
- `DetectorFeedbackTest` (synthetic, also on the phone in the probe's tracker self-test, block `detector`) output:
  `wholeBoxIou=0.999, wholeBoxLateIou=0.997, motionBoxIou=0.278, turnedKept=60 of 60 frames / 1 id, turnedWithout=0,
  vetoed=0, part: shownInside=0, partOfPerson=true, shownOutside=true, zoomIou=1.000, allPass=true`.
- `DetectorFeedbackReplayTest` (6 public clips, 2 of them new with a moving camera): table and its limits in D-057.

## Limitations (also in STATUS and D-046)
- Real-world flag accuracy is unverified (device check T1).
- The τ error is about 20–25 % (median, synthetic approach and recede).
- Stop-and-go err p90 is 0.43: starts and stops are not foreseen.
- The prediction assumes the camera is still from now on.
- The filters' sizes come from motion boxes; since D-057 the shown box is the detector's while it sees the object.
- m/s waits for Phase 5's distance.
- D-055: a thing that was never seen moving is still not found (motion only); a held box follows the look it had
  while moving, so a person who turns round while standing may be lost (NCC below 0.7); the gate draws new movers
  ~0.17 s later. Real behaviour is device check H1.
- On the phone, only the self-test (T3) measures the tracker's time; the desktop JVM takes 0.07–0.38 ms per frame
  (median).

## D-059 (0.9.7): whole objects followed by the detector
- `FollowReplayTest.publicClipsAgainstTheReference` (6 public clips, reference objects of YOLO26x, a pass every frame, answers
  2 frames late): "all: movers covered  78 %, keeps its number  89 %, changes  8, box IoU 0.82 | per frame: right 2.88, on
  background 0.09, piece 0.20, parked or the rider's own 0.13". 0.9.6 by the same measure: 25 %, 50 %, 41, 0.74 | 0.90, 0.41, 0.24.
- `ObjectFollowerTest` (synthetic, also on the phone): `allPass=true`; stop and go with a detector that misses every 4th pass:
  a box on the person in 143 of 143 frames, one number.
- Limits: see D-059.

## D-061 (0.9.9): very small people, closed spaces, a pole
- `FollowReferenceTest` (the app's order of its two detectors, a full-size pass taking two frames; rules in its header; strict: a
  box on somebody who never moved is wrong), output of the light bench:
  - "street: has a box  81.4 % of 1948, keeps its number  89.8 %, changes 7, right boxes  82.7 % of 2042"
  - "small and indoors: has a box  96.0 % of 3157, keeps its number  90.6 %, changes 12, right boxes  95.4 % of 3518"
  - "behind a pole: has a box  93.8 % of 2547, keeps its number  95.0 %, changes 2, right boxes  92.2 % of 2842"
  - its bounds: 78 / 86 / 79, 93 / 87 / 93 and 90 / 91 / 89 %. Three of the eight new clips are in it; all fourteen, with every
    pole, are in D-061's table (local sweep, `FollowReplayTest.dump` + `tools/bench/objects.py values`).
- `FollowRulesTest` (10, drawn pictures): two who meet and turn back, numbers swapped in a crossing, found again behind a pole of
  10, 20 and 38 px, covered from below, a sliver not continued by something small, a bicycle that is pushed, somebody passing a
  parked car, standing people from a travelling camera, a parked car that creeps away. Those with a rule of their own fail without it.
- `AttachedMapTest`: the camera's motion over 90 frames with a pole of 3, 6, 12, 20 %: off by 2.8, 1.6, 2.4, 3.6 px (before 10.0,
  10.7, 12.5, 15.0), without a pole 0.8.
- `SmallIndoorClipsTest`: the clips are those of their lock file and attribution.
- Code and CI: commit `ec350e9`, CI run [51011276504](https://github.com/MarcosER816/CamReader/actions/runs/51011276504) green, both jobs
  ("BUILD SUCCESSFUL in 17m 45s", "TOTAL tests: 366"; 0 failures, 7 skipped: local tools, switched on by hand).
- Not proven: anything on the phone (H4).

## D-062 (0.9.10): as many moving objects as possible
- `FollowReferenceTest` (now also counts objects with a box in at least 3 of their frames; same rules, the replay corrected):
  - "street: objects found 33 of 34, has a box  86.1 % of 1948, keeps its number  92.2 %, changes 9, right boxes  83.3 % of 2111"
  - "small and indoors: objects found 20 of 20, has a box  95.2 % of 3157, keeps its number  94.4 %, changes 11, right boxes  96.4 % of 3487"
  - "behind a pole: objects found 20 of 20, has a box  93.6 % of 2547, keeps its number  92.2 %, changes 4, right boxes  91.0 % of 2880"
  - its bounds: 33 objects and 83.5 / 89 / 80.5, 18 and 93.5 / 91 / 94.5, 15 and 91 / 91 / 89 %.
- `FollowRulesTest` (15, five new): "missed for 10 frames: box on 10 while still in the picture, 0 when gone from it; without looking
  (0.9.9) 6 and 6"; a piece at a crop's edge; a small step with a steady camera; a car that grows in a queue; dropped frames.
  `TravelSenseTest` (3).
- All 14 clips, four runs with boxes shifted by up to 0.1 px, both versions: D-062's table (local, `FollowReplayTest.dump`).
- Code and CI: commit `036eb65`, CI run [51078789396](https://github.com/MarcosER816/CamReader/actions/runs/51078789396) green, both jobs
  ("BUILD SUCCESSFUL in 21m 52s", "TOTAL tests: 376"). Before it, locally: all 64 classes of the light bench (342 tests), the app build,
  31 app tests, lint 12 (baseline), 0 Kotlin warnings.
- Not proven: anything on the phone (H5).

## D-063 (0.9.11): who is who, in colour
- `FollowRulesTest` (18, three new): "equally bright, red and blue: likeness in grey 1.00, in colour 0.33, one of each 1.00"; "found again
  by the right person: with colour true, in grey false, without the look false"; "another lens while hidden for 2.3 s, the app forgets the
  colours: #1, then #1 / … keeps the colours: #1, then #2".
- `WorkChromaTest` (3): the colour planes in their places from 1280×960, 640×480 and 320×240; none for grey frames; the motion stage hands
  them on; "colour planes of a 1280x960 frame: 0.12 ms (median, desktop JVM)".
- The comparison with grey on 14 clips is local (`tools/bench/chroma.py`, `FollowReplayTest.dump`): D-063's tables.
- Local: 65 bench classes, 348 tests, all OK; app build OK, 31 app tests, lint 12 (as before). CI: `11f8855`, run 51091721354 green
  ("BUILD SUCCESSFUL in 17m 39s", "TOTAL tests: 382").
- Not proven: anything on the phone (H6).

## D-064 (0.9.12): a camera that does not move
- `FollowReferenceTest.aCameraThatStands` (new; clip `still_transit`, 12 s from a fixed camera, 15 moving objects 9–16 px high, in grey):
  - "still_transit: objects found 15 of 15, has a box  98.6 % of 3424, keeps its number  98.4 %, changes 5 (more than one: 2 objects), right
    boxes  97.8 % of 3624 (background 49, piece 30, parked 0, standing 0, …)"
  - "still_transit, on its side: … has a box  98.7 % of 3424, keeps its number  97.8 %, changes 8 (more than one: 2 objects), right boxes  98.0 %"
  - without the network the same values; its bounds: 15 objects and 97.5 / 96 / 96.5 %. **Below Mark's 99 / 99.9 %**: D-064 says why.
- The same test's older sets, bounds unchanged, now with the who-is-who network's recorded answers (`models/who_looks.py`):
  - "street: objects found 33 of 34, has a box  85.4 % of 1948, keeps its number  92.8 %, changes 5, right boxes  87.5 % of 1996"
  - "small and indoors: objects found 20 of 20, has a box  96.5 % of 3157, keeps its number  95.9 %, changes 7, right boxes  95.4 % of 3456"
  - "behind a pole: objects found 20 of 20, has a box  96.1 % of 2547, keeps its number  93.7 %, changes 4, right boxes  90.7 % of 2996"
  - without the network "small and indoors" keeps 90.6 % of its numbers and would fail its bound of 91 (people crossing on the stairs, in grey).
- `StillCameraTest` (20, drawn pictures; each rule also fails without itself): among them "a standing camera said to travel for 80 frames: scene
  known on 80 of them; a walking one taken for standing on 0 of 120"; "part of the scene, not detected for 90 frames: box on 90 of them (without
  the rule 15); gone from the picture: 0"; "walked off from a place that was part of the scene: box on the empty place for 0 frames; without the
  rule 152"; "standing behind a pole on the camera, which turns: shown false; without the rule true; somebody who walks out from there: true";
  "the same person upright and on their side: likeness 1.000; as 0.9.11 looked at it 0.707".
- `FollowRulesTest` (19, one new): "out from behind a pillar as a sliver first: their number again true, without the rule false; somebody half as
  tall takes it: false". Three of its drawn worlds said "the camera travels" over a picture that stood; now the background goes by.
- `DetectionPipelineTest`: people are shown to the network upright, six a pass; a network that fails is asked once and the detections still come.
- `models/validate_models.py` (CI, Python): the shipped network tells 24 people of the clips apart, right in 97 % of 35 questions.
  `models/export_who.py` run once: a new export gives the same answers as the shipped file (largest difference 0.0).
- On the phone: `ObjectFollower`'s self-test (Diagnostics) has a new scene, "lost while standing", with the picture on its side.
- The tables of D-064 (14 stretches from fixed cameras, 14 older clips, poles) are local runs (`FollowReplayTest.dump`, colour and network on).
- Local: all 66 classes of the light bench (371 tests), the app build, 31 app tests, lint 12 (baseline), 0 Kotlin warnings. CI:
  commit `31b0421`, run [51162393114](https://github.com/MarcosER816/CamReader/actions/runs/51162393114) green, both jobs ("BUILD SUCCESSFUL in 20m 22s",
  "TOTAL tests: 405").
- Not proven: anything on the phone (H7), the network's speed there above all.
