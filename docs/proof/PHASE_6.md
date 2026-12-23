# PHASE 6 proof — Auto-zoom, capture and virtual zoom

Status: **AWAITING DEVICE VERIFICATION** (automated proof complete; device checks C1–C7 in
[DEVICE_CHECKS.md](../DEVICE_CHECKS.md) are Mark's, deferred with the Phase 2–5 checks at his request, D-045).

- Code: commit `2b8c5cc`, version `0.6.0-phase6` (versionCode 15). The review pass is the next commit (below).
- CI run 50636185272 on `2b8c5cc`: green (Android build + unit tests; Python model validation). BUILD SUCCESSFUL in 14 m 29 s, 231 tests, 0 failures, 3 skipped (the 230 below + `CaptureReplayTest`, which printed the same replay as below).
- Local run 2026-12-20: `./gradlew assembleDebug testDebugUnitTest lintDebug` (with `MOTIONSCOUT_REQUIRE_GPU_TEST=1`)
  BUILD SUCCESSFUL in 13 m 59 s. **230 tests, 0 failures, 0 errors, 3 skipped** (the local-only private-clip tests):
  the 198 of Phase 5 and 32 new. Lint: 0 errors, 13 warnings. 3 of them are new, all in the on-phone self-test:
  - `android.media.ExifInterface` (2): deliberate, the platform's reader is the independent check;
  - one KTX hint.

  See the review pass. The outputs below are from that run.
- Replay (`CaptureReplayTest`, new after that run), with every Kotlin file recompiled (`--rerun-tasks`): BUILD SUCCESSFUL in 1 m 27 s, 1 test, 0 failures. The full recompile shows 22 Kotlin warnings, not 0: see the review pass.
- Design, numbers and limitations: D-049. Sources: RESEARCH.md, "Phase 6 capture".

## What was built
| Task (MASTER_PROMPT Phase 6) | Where |
|---|---|
| 1. State machine SURVEY → CANDIDATE → ZOOMING → CAPTURING → COOLDOWN → SURVEY, a timeout on every state. Priority: the object leaving the frame first (exit time at its own velocity), then the one closest to the centre | `capture/AutoCapture` |
| 2. Zoom solver: the predicted boxes at the zoomed frame's arrival (lens-switch latency) and at the still (+150 ms), grown by 2 σ and the crop margin, inside the centred 1/z view; clamped to [survey, optical max]; off-centre → aim arrow and capture at survey zoom | `capture/ZoomSolver`, `ui/MotionOverlay` |
| 3. Tracking through the zoom: same lens, the zoom scale in the gyro prior (D-048); lens switch, the motion engine's bridge (focal-length ratio × gyro rotation) moves the tracks, ids kept | `motion/MotionEngine`, `track/TrackingStage`, `distance/DistanceStage`, `detect/DetectionPipeline` |
| 4. ImageCapture at the largest JPEG size, CAPTURE_MODE_MINIMIZE_LATENCY, bound with Preview + ImageAnalysis while auto-capture is on; the analysis box → the still (aspect, crop, rotation, zoom) | `camera/SurveyCamera`, `capture/StillMapping` |
| 5. Virtual zoom: crop with 20 % margin, upscaled only below 640 px (≤ ×4), upright; the full still too (setting, default on) | `capture/CropPlanner`, `camera/CaptureSaver` |
| 6. Files `Pictures/MotionScout/YYYYMMDD_HHmmss_SSS_<class>_<trackId>.jpg` (+ `_full.jpg`), EXIF (time with offset and sub-seconds, zoom, focal length, 35 mm equivalent, orientation, unique id, description), JSON sidecar in `Download/MotionScout/captures/` | `capture/ExifWriter`, `capture/CaptureFiles`, `capture/CaptureOutputs`, `camera/CaptureSaver` |
| 7. COOLDOWN back to the survey zoom; the track marked captured (✓ on the overlay) | `capture/AutoCapture`, `ui/MotionOverlay` |
| `Auto` button (off by default), HUD `capture:` and `saved` lines, export `capture`, `captures`, `stillSize`, `tracksBridged` | `ui/SurveyScreen`, `camera/SurveySession` |
| On-phone self-test: Probe → `capture` (the app's EXIF read back by `android.media.ExifInterface`; BitmapRegionDecoder on a known region) | `camera/CaptureSelfTest`, `probe/ProbeRunner` |

## Automated proof

### Zoom solver (`ZoomSolverTest`, 5 tests)
MASTER_PROMPT: "centred & slow → optical max; near edge → low zoom; heading out < heading in; never > optical max; never
< survey". Survey 0.6×, optical max 2.4×, 320 × 240 work frame.
- `handComputedBound`: three bounds worked out by hand in the test (1.75, 1.5, 1.65) to 1e-9.
- `neverAboveOpticalMaxNorBelowSurvey`: 2000 random positions (also partly outside the frame), sizes and σ; every
  plan within [0.6, 2.4].
```
centred: ZoomPlan(zoom=2.4, fromZoom=0.6, maxByPosition=3.6363636363636367, maxBySize=3.8297872340425534, limit=optical max, aimX=null, aimY=null)
near edge: ZoomPlan(zoom=0.8, fromZoom=0.6, maxByPosition=0.8205128205128205, maxBySize=4.2857142857142865, limit=position, aimX=null, aimY=null)
at edge: ZoomPlan(zoom=0.6, fromZoom=0.6, maxByPosition=0.631578947368421, maxBySize=4.2857142857142865, limit=position, aimX=0.9240168324218909, aimY=-0.38235179272629966)
heading out: ZoomPlan(zoom=0.8, fromZoom=0.6, maxByPosition=0.8494858443876195, maxBySize=2.4784183651165503, limit=position, aimX=null, aimY=null)
heading in: ZoomPlan(zoom=2.15, fromZoom=0.6, maxByPosition=2.178465630338441, maxBySize=2.4784183651165494, limit=position, aimX=null, aimY=null)
```
"At edge": the position allows only 0.63× (gain under 1.15×), but centred it would zoom: the aim arrow points to the
object, and the capture is at the survey zoom.

### Coordinate mapping and the crop (`StillMappingTest`, 9 tests)
Every expected box is worked out by hand in the test's comments. The phone's case: a 4:3 sensor mounted at 90°,
analysis 1280 × 960 at rotation 90.
- the 4096 × 3072 still (same aspect and rotation): × 3.2;
- a still the HAL stored upright (3072 × 4096, rotation 0);
- a 16:9 still (a centred cut of the 4:3 crop region);
- a sensor at 270°;
- a box seen at 0.6× into a still at 2.4×: 4× about the centre;
- round trips through 5 geometries are the identity (1e-6);
- the upright box for the sidecar;
- the crop: 20 % margin, upscaled to a 640 px long side only when smaller, moved inside near an edge, `clipped` only when
  the box itself is cut or the crop is larger than the still.

### Files: names, EXIF, sidecar (`CaptureFilesTest`, 6 tests)
The EXIF is read back by an independent reader, metadata-extractor 2.22.0 (Maven Central). The pixels are unchanged by
the EXIF swap, and `getDateOriginal` gives the instant back. An existing EXIF (the HAL's) is replaced, never doubled,
and a JFIF APP0 stays first. The orientation follows the rotation. The sidecar decodes with every documented field.
The outputs of one capture (`outputsOfOneCapture`): 59 mm equivalent, digital zoom 1.0 on the tele at 2.4×, the box
upright in the sidecar.
```
IFD0: Image Description=MotionScout person #12 10.3+-1.1 m zoom 2.40x, Make=TestMake, Model=Test Model, Orientation=Right side, top (Rotate 90 CW), Software=MotionScout 0.6.0, Date/Time=2026:12:20 14:03:07
Exif: Exif Version=2.32, Date/Time Original=2026:12:20 14:03:07, Time Zone Original=+01:00, Focal Length=9 mm, Sub-Sec Time Original=045, Color Space=sRGB, Exif Image Width=64 pixels, Exif Image Height=48 pixels, Digital Zoom Ratio=1.2, Focal Length 35=59 mm, Unique Image ID=0123456789abcdef0123456789abcdef
```

### State machine with a fake camera (`AutoCaptureTest`, 9 tests)
The real Phase 4 tracker runs on a simulated scene. The survey view is 320 × 240 at 0.6×; a frame at zoom z shows the
scene × z/0.6 about the centre. The motion boxes have 0.7 px of noise per edge and their own velocity, as Phase 2's
blobs do. The fake camera answers after a set number of frames:
- the zoom after 10 frames;
- AF after 3;
- the still after 4.

A zoom step hands the tracker the scale homography, as the motion stage does. Stills are 4096 × 3072 at rotation 90, so
the true box in the still is the true box × 12.8, independently of StillMapping.

MASTER_PROMPT's cases:
- `happyPath`: one walker, zoomed to the optical max, captured, back to survey. The captured box against the truth: IoU
  0.906; the crop (with margin) contains the true box.
  ```
  states [SURVEY, CANDIDATE, ZOOMING, CAPTURING, COOLDOWN, SURVEY]  zooms [2.4, 0.6]  summary CaptureSummary(attempts=1, captures=1, aborts={}, aimed=0, lensFallbacks=0, lateCallbacks=0, focus={locked=1}, focusTimeouts=0, recentPlans=[ZoomPlan(zoom=2.4, fromZoom=0.6, maxByPosition=2.482143766800485, maxBySize=2.701559613073559, limit=optical max, aimX=null, aimY=null)], stateMedianMs={CANDIDATE=99.999999, ZOOMING=399.999996, CAPTURING=166.666665, COOLDOWN=333.33333}, stillDelayMedianMs=99.999999)
  still box RectD(left=2558.4486565300786, top=785.5265862679171, right=3039.6885521986464, bottom=2063.4022630854956)  truth RectD(left=2539.519995084801, top=819.2, right=3051.519995084801, bottom=2048.0)  IoU 0.9059149935035234  σ 25.494835899140185 px  crop CropPlan(left=2462, top=529, right=3136, bottom=2319, outWidth=1790, outHeight=674, upscale=1.0, clipped=false)
  ```
- `objectLostMidZoomSavesNothing`: the object vanishes when the zoom arrives. It aborts ("not seen again after
  zooming"), asks for no still and zooms back.
  ```
  states [SURVEY, CANDIDATE, ZOOMING, COOLDOWN, SURVEY]  summary CaptureSummary(attempts=1, captures=0, aborts={not seen again after zooming=1}, aimed=0, lensFallbacks=0, lateCallbacks=0, focus={}, focusTimeouts=0, recentPlans=[ZoomPlan(zoom=2.4, fromZoom=0.6, maxByPosition=2.482143766800485, maxBySize=2.701559613073559, limit=optical max, aimX=null, aimY=null)], stateMedianMs={CANDIDATE=99.999999, ZOOMING=1366.666653, COOLDOWN=333.33333}, stillDelayMedianMs=null)
  ```
- `twoNewObjectsBothCapturedInOrder`: B is heading for the edge, so it goes first, at 0.9× (its position limits the
  zoom). Then A at 2.4×. Each is captured once.
  ```
  states [SURVEY, CANDIDATE, ZOOMING, CAPTURING, COOLDOWN, SURVEY, CANDIDATE, ZOOMING, CAPTURING, COOLDOWN, SURVEY]  zooms [0.9, 0.6, 2.4, 0.6]  plans [ZoomPlan(zoom=0.9, fromZoom=0.6, maxByPosition=0.9131270690879115, maxBySize=2.9712313744343057, limit=position, aimX=null, aimY=null), ZoomPlan(zoom=2.4, fromZoom=0.6, maxByPosition=2.7428400016920667, maxBySize=3.3219948693080616, limit=optical max, aimX=null, aimY=null)]
  ```
- Timeouts:
  - `zoomThatNeverArrivesTimesOut` ("zoom did not arrive");
  - `stillThatNeverComesTimesOutAndALateOneIsIgnored`: the still comes after the 3 s timeout, is counted as late and
    saves nothing;
  - `focusThatNeverAnswersStillCaptures`: AF timeout 800 ms, then the still.
  ```
  summary CaptureSummary(attempts=1, captures=0, aborts={no still within 3000 ms=1}, aimed=0, lensFallbacks=0, lateCallbacks=1, focus={locked=1}, focusTimeouts=0, recentPlans=[ZoomPlan(zoom=2.4, fromZoom=0.6, maxByPosition=2.482143766800485, maxBySize=2.701559613073559, limit=optical max, aimX=null, aimY=null)], stateMedianMs={CANDIDATE=99.999999, ZOOMING=399.999996, CAPTURING=3099.999969, COOLDOWN=333.33333}, stillDelayMedianMs=null)
  ```
- Also:
  - `objectAtTheEdgeShowsTheArrowAndCapturesAtSurveyZoom`;
  - `disabledOrUnlabelledDoesNothing`;
  - `exitTimePriority`.
  ```
  plan ZoomPlan(zoom=0.6, fromZoom=0.6, maxByPosition=0.6127949384839355, maxBySize=3.318273973422086, limit=position, aimX=0.8729411376477967, aimY=-0.4878255530434731)  states [SURVEY, CANDIDATE, CAPTURING, COOLDOWN, SURVEY]
  ```

### Tracks through a lens switch (`TrackThroughZoomTest`, 2 tests; `DistanceStageTest.detectorBoxFromBeforeAZoomIsNotUsed`)
- The motion engine on synthetic frames switching from the ultrawide (98.02°) to the tele (32.48°). The bridge's scale
  equals the focal ratio tan(49.01°)/tan(16.24°) to 1e-9. It is handed over once, from the last segment to the new one.
  A gap over 450 ms gives no bridge (since D-066: over 950 ms).
- The tracker keeps the id through the bridge and starts a new one without it.
- The distance stage leaves out a detector box measured before a zoom step (in the other view's pixels).
```
bridge scale 3.9507 (focal ratio 3.9507), from segment 1 to 2
bridged: id before 1, after 1, box 40.0×96.0 at (221.5, 161.5), bridges 1
not bridged: id before 1, after 2, box 40.0×96.0 at (221.5, 161.5), bridges 0
```
Effect on the Phase 5 synthetic walk: after the zoom to 2.4×, one detector box from before the zoom is no longer used
(size measurements 16 → 15 on the tele). The tele readings moved by at most 0.2 %, for example the 1.683 m person
9.93 → 9.91 m at 10 m. The public-clip replays of Phases 4 and 5 print the same numbers as before.

### Replay of the public clips with a simulated zoom (informational, `CaptureReplayTest`)
The four public clips (clean, noise8, drop10) through motion → tracking → auto-capture. A simulated camera zooms
digitally: a frame at zoom z is the clip frame × z about its centre. It has the phone's lens map: the main lens "2"
below 2.4×, the tele "4" from 2.4×, a lens switch with the motion engine's bridge. The phone is held still (the gyro
reports no rotation, so a same-lens zoom reaches the engine as its prior). Latencies: zoom 100 ms on the same lens,
340 ms for a switch, AF 200 ms, still 150 ms.

Survey 1.0×, optical max 2.4×. Classes come from a run without zoom (the recorded detections exist only for the
clip's own frames): each zoomed track takes the label of the unzoomed track it overlaps most (IoU ≥ 0.3, in the
unzoomed view).

Each capture is checked against the unzoomed run at the still's time:
- the IoU of the captured box, mapped back to the unzoomed view, with the best unzoomed track;
- whether that track is the one that gave the label when the attempt started;
- how much of its box the saved crop covers.

The unzoomed boxes are estimates too, not ground truth. CSV: CI artifact `capture-csv`.
```
crosswalk_close_call   clean  frames 120 (results 119), attempts 4, captures 2, aborts {not seen while planning=2}, aimed 2, zooms 1.00, bridged 0, plans 1.00 (position), 1.00 (position)
    captured #4 ?        at 1.00× (position): IoU with the unzoomed track 1.00, same object yes, crop covers 73 % of it; ms {CANDIDATE=0, CAPTURING=367}
    captured #15 OTHER    at 1.00× (position): IoU with the unzoomed track 1.00, same object yes, crop covers 100 % of it; ms {CANDIDATE=0, CAPTURING=367}
crosswalk_close_call   noise8 frames 120 (results 119), attempts 3, captures 0, aborts {lost at the still=3}, aimed 3, zooms 1.00, bridged 0, plans 1.00 (position), 1.00 (position), 1.00 (position)
crosswalk_close_call   drop10 frames 106 (results 105), attempts 3, captures 2, aborts {lost mid-zoom=1}, aimed 0, zooms 1.00→1.15→1.00, bridged 0, plans 1.15 (position), 1.00 (size), 1.00 (size)
    captured #8 OTHER    at 1.00× (size): IoU with the unzoomed track 0.44, same object yes, crop covers 69 % of it; ms {CANDIDATE=0, CAPTURING=399}
    captured #1 OTHER    at 1.00× (size): IoU with the unzoomed track 1.00, same object yes, crop covers 100 % of it; ms {CANDIDATE=0, CAPTURING=396}
alewife_intersection   clean  frames 120 (results 117), attempts 5, captures 2, aborts {not seen while planning=1, lost mid-zoom=1}, aimed 0, zooms 1.00→1.95→1.00→2.40→1.00, bridged 2, plans 1.95 (position), 2.40 (optical max), 1.00 (size), 2.40 (optical max)
    captured #2 ?        at 1.95× (position): IoU with the unzoomed track 0.11, same object no, crop covers 100 % of it; ms {CANDIDATE=0, ZOOMING=100, CAPTURING=367}
    captured #8 CAR      at 1.00× (size): IoU with the unzoomed track 0.40, same object yes, crop covers 97 % of it; ms {CANDIDATE=0, CAPTURING=367}
alewife_intersection   noise8 frames 120 (results 117), attempts 3, captures 1, aborts {not seen again after zooming=1, left the frame=1}, aimed 1, zooms 1.00→2.40→1.00, bridged 2, plans 2.40 (optical max), 1.00 (size), 1.00 (position)
    captured #20 CAR      at 1.00× (size): IoU with the unzoomed track 0.94, same object yes, crop covers 88 % of it; ms {CANDIDATE=0, CAPTURING=367}
alewife_intersection   drop10 frames 106 (results 103), attempts 5, captures 2, aborts {lost at the still=1, lost mid-zoom=1}, aimed 3, zooms 1.00→2.40→1.00, bridged 2, plans 1.00 (position), 1.00 (position), 2.40 (optical max), 1.00 (position), 2.40 (optical max)
    captured #4 CAR      at 1.00× (position): IoU with the unzoomed track 1.00, same object yes, crop covers 100 % of it; ms {CANDIDATE=0, CAPTURING=365}
    captured #3 CAR      at 1.00× (position): IoU with the unzoomed track 0.95, same object yes, crop covers 100 % of it; ms {CANDIDATE=30, CAPTURING=370}
red_light_cyclist      clean  frames 120 (results 119), attempts 5, captures 3, aborts {not seen while planning=1, lost at the still=1}, aimed 3, zooms 1.00, bridged 0, plans 1.00 (size), 1.00 (position), 1.00 (position), 1.00 (position)
    captured #9 CAR      at 1.00× (size): IoU with the unzoomed track 1.00, same object yes, crop covers 98 % of it; ms {CANDIDATE=0, CAPTURING=367}
    captured #12 CAR      at 1.00× (position): IoU with the unzoomed track 1.00, same object yes, crop covers 100 % of it; ms {CANDIDATE=0, CAPTURING=367}
    captured #10 CAR      at 1.00× (position): IoU with the unzoomed track 1.00, same object yes, crop covers 100 % of it; ms {CANDIDATE=0, CAPTURING=367}
red_light_cyclist      noise8 frames 120 (results 117), attempts 4, captures 2, aborts {not seen again after zooming=1}, aimed 1, zooms 1.00→2.40→1.00→1.85→1.00, bridged 2, plans 2.40 (optical max), 1.00 (position), 1.85 (position), 2.40 (optical max)
    captured #10 CAR      at 1.00× (position): IoU with the unzoomed track 0.81, same object yes, crop covers 100 % of it; ms {CANDIDATE=0, CAPTURING=367}
    captured #18 ?        at 1.85× (position): IoU with the unzoomed track 0.02, same object yes, crop covers 22 % of it; ms {CANDIDATE=0, ZOOMING=100, CAPTURING=367}
red_light_cyclist      drop10 frames 106 (results 105), attempts 4, captures 4, aborts {}, aimed 3, zooms 1.00, bridged 0, plans 1.00 (position), 1.00 (position), 1.00 (size), 1.00 (position)
    captured #1 CAR      at 1.00× (position): IoU with the unzoomed track 1.00, same object yes, crop covers 100 % of it; ms {CANDIDATE=66, CAPTURING=431}
    captured #5 CAR      at 1.00× (position): IoU with the unzoomed track 1.00, same object yes, crop covers 100 % of it; ms {CANDIDATE=501, CAPTURING=401}
    captured #2 CAR      at 1.00× (size): IoU with the unzoomed track 1.00, same object yes, crop covers 92 % of it; ms {CANDIDATE=0, CAPTURING=369}
    captured #8 CAR      at 1.00× (position): IoU with the unzoomed track 1.00, same object yes, crop covers 100 % of it; ms {CANDIDATE=229, CAPTURING=366}
appleton_mass_ave      clean  frames 120 (results 119), attempts 2, captures 0, aborts {lost at the still=1, not seen while planning=1}, aimed 1, zooms 1.00, bridged 0, plans 1.00 (position)
appleton_mass_ave      noise8 frames 120 (results 119), attempts 0, captures 0, aborts {}, aimed 0, zooms 1.00, bridged 0, plans 
appleton_mass_ave      drop10 frames 106 (results 105), attempts 1, captures 0, aborts {not seen while planning=1}, aimed 0, zooms 1.00, bridged 0, plans 
all: 18 captures in 12 runs; same object 17; IoU median 1.00; crop covers ≥ 95 % in 13
```
What it shows:
- **At the survey zoom the path works:** 18 captures. In 17 the box is on the object that started the attempt
  (median IoU 1.00 with the unzoomed track), and 13 crops cover ≥ 95 % of the object's unzoomed box. Most captures
  are at 1.00×: on these clips the objects are mostly near the edges, so the plan aims (arrow) or finds no gain.
- **The zoomed path does not work yet on real footage.** 7 zooms reached the frames: 5 lost the object ("lost
  mid-zoom", "not seen again after zooming"), and 2 captured the wrong place:
  - alewife clean at 1.95×: IoU 0.11, another object;
  - red light noise8 at 1.85×: IoU 0.02, the crop covers 22 % of the object.

  The synthetic proof above (`AutoCaptureTest`) passes because its boxes come straight from the scene. On real frames,
  the motion stage after a zoom step does not hand the tracker the object again in time, or hands it a wrong box. This
  is the review pass's first item.
- Some captures have no class (`?`): the zoomed track had lost its label from the unzoomed run by the still's frame
  (a replay artefact, but the sidecar should keep the class the attempt started with: review pass).

## Review pass (D-047: bugs, optimizations, errors, misconceptions)
- Code: commit `4353ad0`, version `0.6.1-phase6` (versionCode 16).
- Local run 2026-12-20 with every task re-run (`--rerun-tasks`), `MOTIONSCOUT_REQUIRE_GPU_TEST=1`:
  - `./gradlew assembleDebug testDebugUnitTest lintDebug` BUILD SUCCESSFUL in 14 m 27 s;
  - **235 tests, 0 failures, 0 errors, 3 skipped (the local-only private-clip tests)**;
  - Kotlin warnings 22 → 2 on that full recompile, both in `PrivateClipLocalTest` (a `!!` removed from the wrong line); fixed and recompiled: 0;
  - lint 0 errors, 11 warnings (was 13).
- CI: run 50640882564 on `4353ad0` green: Android build + unit tests BUILD SUCCESSFUL in 14 m 25 s, 235 tests, 0 failures, 0 errors, 3 skipped (from the `unit-test-results` artifact); Python model validation green.

### 1. The zoomed path on real footage (the first item)
A trace of every frame of an attempt (`MOTIONSCOUT_CAPTURE_TRACE=clip/variant`, e.g. `red_light_cyclist/noise8`) prints:
- the zoom, the lens, the ego method and its inliers, the number of blobs;
- the capture state;
- the target's state, seen or not, frames lost, hits and velocity;
- its box mapped back to the unzoomed view, and the best unzoomed track with its IoU;
- the unzoomed track the label came from.

It showed four causes, and one more appeared once they were fixed:

| What the trace showed | Change |
|---|---|
| A same-lens zoom step was no restart. The first zoomed pair's flow failed (GYRO, 0 inliers), Phase 2 went on comparing history taken in the old view, and the track took a stale blob through its Phase 2 id hint, which restarted its filter at a wrong box | A zoom step is handled like a lens switch: restart + bridge (S = z₁/z₀ about the centre × gyro rotation). `MotionConfig.restartOnZoomStep` (on) |
| After a bridge Phase 2 confirms nothing for 4–13 frames (change pairs need 8 frames of history); the prediction drifts and the object is not found again | For 30 frames after a bridge, Phase 2's unconfirmed candidates may re-find carried tracks: IoU ≥ 0.3 with the predicted box, never a new track. `TrackSummary.reacquired` |
| A plan made on a young box: the box grew after planning, 2.4× put the object outside the view | ZOOMING re-plans every frame until the zoom arrives (a plan ≥ 10 % lower replaces it, at most 2×; no zoom gain cancels it). `CaptureSummary.replans` |
| Captures without a class (`?`): the zoomed track had lost its label by the still's frame | The job keeps the last label and distance seen during the attempt |
| (after the above) red light noise8 at 1.85×: re-found on the object (IoU 0.84–0.87), then its box shrank onto fragments (14×30 → 3×5 px) and another object; saved with 22 % of the object in the crop | Size guard: √(w·h) within 2.5× of the planned size (× the zoom since), on entering CAPTURING and at the still; else abort "size changed after zooming" |

Replay after the changes:
```
crosswalk_close_call   clean  frames 120 (results 119), attempts 4, captures 2, aborts {not seen while planning=2}, aimed 2, re-plans 0, zooms 1.00, bridged 0, plans 1.00 (position), 1.00 (position)
    captured #4 OTHER    at 1.00× (position): IoU with the unzoomed track 1.00, same object yes, crop covers 73 % of it; ms {CANDIDATE=0, CAPTURING=367}
    captured #15 OTHER    at 1.00× (position): IoU with the unzoomed track 1.00, same object yes, crop covers 100 % of it; ms {CANDIDATE=0, CAPTURING=367}
crosswalk_close_call   noise8 frames 120 (results 119), attempts 3, captures 0, aborts {lost at the still=3}, aimed 3, re-plans 0, zooms 1.00, bridged 0, plans 1.00 (position), 1.00 (position), 1.00 (position)
crosswalk_close_call   drop10 frames 106 (results 103), attempts 3, captures 1, aborts {lost at the still=2}, aimed 1, re-plans 0, zooms 1.00→1.15→1.00, bridged 2, plans 1.15 (position), 1.00 (position), 1.00 (size)
    captured #21 PERSON   at 1.00× (size): IoU with the unzoomed track 0.37, same object no, crop covers 97 % of it; ms {CANDIDATE=0, CAPTURING=396}
alewife_intersection   clean  frames 120 (results 117), attempts 5, captures 2, aborts {not seen while planning=2}, aimed 0, re-plans 0, zooms 1.00→1.95→1.00, bridged 2, plans 1.95 (position), 1.00 (size), 2.40 (optical max)
    captured #2 CAR      at 1.95× (position): IoU with the unzoomed track 0.11, same object no, crop covers 100 % of it; ms {CANDIDATE=0, ZOOMING=167, CAPTURING=367}
    captured #3 CAR      at 1.00× (size): IoU with the unzoomed track 0.60, same object yes, crop covers 94 % of it; ms {CANDIDATE=0, CAPTURING=367}
alewife_intersection   noise8 frames 120 (results 117), attempts 3, captures 1, aborts {not seen again after zooming=1, left the frame=1}, aimed 1, re-plans 0, zooms 1.00→2.40→1.00, bridged 2, plans 2.40 (optical max), 1.00 (size), 1.00 (position)
    captured #20 CAR      at 1.00× (size): IoU with the unzoomed track 0.94, same object yes, crop covers 88 % of it; ms {CANDIDATE=0, CAPTURING=367}
alewife_intersection   drop10 frames 106 (results 103), attempts 5, captures 2, aborts {lost at the still=2}, aimed 2, re-plans 2, zooms 1.00→1.35→1.00, bridged 2, plans 1.00 (position), 1.00 (position), 2.40 (optical max), 2.00 (position), 1.35 (position), 1.00 (size), 2.40 (optical max)
    captured #4 CAR      at 1.00× (position): IoU with the unzoomed track 1.00, same object yes, crop covers 100 % of it; ms {CANDIDATE=0, CAPTURING=365}
    captured #3 CAR      at 1.00× (size): IoU with the unzoomed track 0.91, same object yes, crop covers 88 % of it; ms {CANDIDATE=0, CAPTURING=401}
red_light_cyclist      clean  frames 120 (results 119), attempts 5, captures 3, aborts {not seen while planning=1, lost at the still=1}, aimed 3, re-plans 0, zooms 1.00, bridged 0, plans 1.00 (size), 1.00 (position), 1.00 (position), 1.00 (position)
    captured #9 CAR      at 1.00× (size): IoU with the unzoomed track 1.00, same object yes, crop covers 98 % of it; ms {CANDIDATE=0, CAPTURING=367}
    captured #12 CAR      at 1.00× (position): IoU with the unzoomed track 1.00, same object yes, crop covers 100 % of it; ms {CANDIDATE=0, CAPTURING=367}
    captured #10 CAR      at 1.00× (position): IoU with the unzoomed track 1.00, same object yes, crop covers 100 % of it; ms {CANDIDATE=0, CAPTURING=367}
red_light_cyclist      noise8 frames 120 (results 115), attempts 3, captures 1, aborts {not seen again after zooming=1, size changed after zooming=1}, aimed 1, re-plans 0, zooms 1.00→2.40→1.00→1.85→1.00, bridged 4, plans 2.40 (optical max), 1.00 (position), 1.85 (position)
    captured #10 CAR      at 1.00× (position): IoU with the unzoomed track 0.81, same object yes, crop covers 100 % of it; ms {CANDIDATE=0, CAPTURING=367}
red_light_cyclist      drop10 frames 106 (results 105), attempts 4, captures 4, aborts {}, aimed 3, re-plans 0, zooms 1.00, bridged 0, plans 1.00 (position), 1.00 (position), 1.00 (size), 1.00 (position)
    captured #1 CAR      at 1.00× (position): IoU with the unzoomed track 1.00, same object yes, crop covers 100 % of it; ms {CANDIDATE=66, CAPTURING=431}
    captured #5 CAR      at 1.00× (position): IoU with the unzoomed track 1.00, same object yes, crop covers 100 % of it; ms {CANDIDATE=501, CAPTURING=401}
    captured #2 CAR      at 1.00× (size): IoU with the unzoomed track 1.00, same object yes, crop covers 92 % of it; ms {CANDIDATE=0, CAPTURING=369}
    captured #8 CAR      at 1.00× (position): IoU with the unzoomed track 1.00, same object yes, crop covers 100 % of it; ms {CANDIDATE=229, CAPTURING=366}
appleton_mass_ave      clean  frames 120 (results 119), attempts 2, captures 0, aborts {lost at the still=1, not seen while planning=1}, aimed 1, re-plans 0, zooms 1.00, bridged 0, plans 1.00 (position)
appleton_mass_ave      noise8 frames 120 (results 119), attempts 0, captures 0, aborts {}, aimed 0, re-plans 0, zooms 1.00, bridged 0, plans 
appleton_mass_ave      drop10 frames 106 (results 105), attempts 1, captures 0, aborts {not seen while planning=1}, aimed 0, re-plans 0, zooms 1.00, bridged 0, plans 
all: 16 captures in 12 runs; same object 14; IoU median 1.00; crop covers ≥ 95 % in 11; zooms that reached the frames 6, captures after a zoom 1 (same object and IoU ≥ 0.5: 0)
```
Before → after (the same clips and simulated camera):

| | Before | After | After, without the zoom-step restart |
|---|---|---|---|
| Captures | 18 | 16 | 16 |
| On the object that started the attempt | 17 | 14 | 15 |
| Zooms that reached the frames | 7 | 6 | 7 |
| Captures after a zoom (good: same object, IoU ≥ 0.5) | 2 (0) | 1 (0) | 1 (0) |
| Wrong place saved after a zoom | 2 (alewife 1.95× IoU 0.11; red light 1.85× IoU 0.02, 22 % crop) | 1 (alewife 1.95×, IoU 0.11) | 1 (the same) |

What this means:
- **One wrong photo fewer.** The size guard turns red light noise8 from a wrong photo into an abort.
- **No good zoomed capture on the replay yet.** The remaining wrong one, alewife clean at 1.95×, re-finds a car of
  the same size 40 px from the source track. That source track's own velocity reverses (−165 → +61 px/s), so the
  unzoomed reference is unsure there as well.
- **The change at the survey zoom is one run:** crosswalk drop10. After a 1.15× step and back, the zoomed run's
  tracks differ from the unzoomed ones, and one capture at 1.00× is on another track (IoU 0.37).
- **Restart or not.** Without the zoom-step restart (column 3), the replay scores about the same. The restart is kept
  because comparing frames across a scale step compares two levels of detail, which is not motion (D-049). The
  fallback is `restartOnZoomStep = false`, if C1/C4 show tracks lost after every zoom.
- **The replay is harsher than the phone.** Its zoom upscales a 320×240 frame. The tele lens gives real detail, and
  the phone has a gyro.
- **Still open, and the next idea.** The zoomed path stays open until C1, C3 and C4 run on the phone. Not built:
  detector boxes as tracker observations after a zoom.

### 2. Other findings (code read)
| # | Finding | Fix |
|---|---|---|
| R1 | `takePicture` was called from the analysis thread (zoom and AF already went to the main thread) | Posted to the main thread |
| R2 | A capture result without the zoom or lens key counted as a camera change (the scene map was dropped) | Only non-null values are compared; the last known one is kept |
| R3 | The still's wall time assumed the boot-time clock without a check | Outside 0–60 s old: the save time |
| R4 | The sidecar was written without IS_PENDING; a failed write left an empty entry | IS_PENDING, deleted on failure (as the photos) |
| R5 | A crop of the whole still decodes 4096×3072 ARGB (48 MB) plus its upright copy | Noted only: one capture at a time, on its own thread |
| R6 | TrackingStage's comment said it falls back to the gyro; the engine already does (method GYRO) | Comment corrected (the `?:` stays as a guard) |
| R7 | DistanceStage: `sameFocalSince`'s KDoc was put between `sizeMeasurement`'s KDoc and its function | Moved above |
| R8 | DetectionPipeline: a scene pass started before a camera change installed its old-view map after the change had cleared it | Results from frames before the last change are dropped (`staleScenes`) |
| R9 | 22 Kotlin warnings on a full recompile. **Correction:** the Phase 5 review's "0 warnings" covered only the test compile (main was up to date) | `ignoreFailure {}` for best-effort cleanup (12 `runCatching` results unused); smart-cast safe calls (5); one shared test `Json`; `!!`; an always-true check → 0 |
| R10 | Lint: `android.media.ExifInterface` ×2 in the self-test (deliberate), a KTX hint | `@SuppressLint` with the reason; `bitmap[x, y]` |

Also seen:
- The re-acquisition's scale gate is implied by IoU ≥ 0.3 (the sizes are then within 1.83×). It is kept as a guard,
  and `ReacquireTest` says so.
- **Considered, not changed:** OTHER-class tracks are captured, because `requireLabel` only excludes UNKNOWN. The
  classes setting of Phase 9 decides that.
- **Corrected later (D-053, 2026-12-21):** excluding UNKNOWN went against MASTER_PROMPT §0.5 and Phase 3 ("still
  tracked & capturable"). Unknown movers are now captured, after the labelled candidates; the replay above then
  gives 19 captures (13 car, 3 other, 3 unknown, all three false motion). See PHASE_9.md section 7.

### 3. Tests added
- `AutoCaptureTest.targetThatShrinksAfterTheZoomSavesNothing`: the target's blob shrinks by 12 % a frame after the
  zoom (to 20 %), and nothing is saved; the same run without the shrink captures.
- `ReacquireTest` (3): a candidate near the prediction re-finds the track; one elsewhere starts nothing; a fragment
  is refused.

The Phase 4 and 5 replays (`TrackReplayTest`, `DistanceReplayTest`) and `DetectionReplayTest` print the same
numbers as before the review. No bridge happens there, so the new paths stay off.

## Camera settings for each object's photo (D-054, build 0.9.2-phase9, Mark's request of 2026-12-21)
Mark asked for focus, ISO and shutter adjusted for a better photo of the zoomed object, automatically for each object.
Design and reasons: [D-054](../DECISIONS.md). In short: AF and AE metered on the object's box; after AE settles, a
shutter short enough for the object's speed (blur ≤ 0.5 % of the saved crop) with the ISO raised to keep the
brightness (up to the largest analog ISO, then at most 1 EV darker); manual exposure (or shutter priority); back to AE
after the photo. The still's own exposure goes into the app's EXIF and the sidecar.

### Tests (JVM, synthetic)
- `ExposurePlannerTest` (6). Output of the fast-object case (500 px/s, 200 px crop, AE 1/50 s ISO 100, analog up to 800):
  ```
  ExposurePlan(mode=MANUAL, speedPxS=500.0, blurBudgetPx=1.0, aeExposureNs=20000000, aeIso=100, exposureNs=2000000, iso=800, aeBlurPx=10.0, planBlurPx=1.0, underEv=0.32, limitedBy=iso ceiling, ois=true, reason=motion)  1/500 s ISO 800 (manual)
  ```
- `AutoCaptureTest` (+8), a walker at 2.4× (AE 1/30 s ISO 200 in the fake camera):
  ```
  plan ExposurePlan(mode=MANUAL, speedPxS=49.326240761984366, blurBudgetPx=0.7003132086161566, aeExposureNs=33000000, aeIso=200, exposureNs=14197579, iso=465, aeBlurPx=1.627765945145484, planBlurPx=0.7003131999912932, underEv=0.0, limitedBy=null, ois=true, reason=motion)  1/70 s ISO 465 (manual)  events [focus, exposure, still, reset]
  CAPTURING: shutter priority 333.33333 ms, manual 199.999998 ms
  ```
- `CaptureFilesTest.exposureReadsBackAndGoesIntoTheSidecar`, metadata-extractor reading the app's EXIF:
  ```
  Exif: Exposure Time=1/500 sec, F-Number=f/2.6, ISO Speed Ratings=800
  Exif: Exposure Time=1/30 sec, F-Number=f/2.6, ISO Speed Ratings=800
  Exif: Exposure Time=1/8000 sec, F-Number=f/2.6, ISO Speed Ratings=800
  ```
- `ExposureControlTest` (Robolectric, the platform ExifInterface the phone uses to read the still's EXIF):
  ```
  written 13888889 ns → read StillExposure(exposureTimeNs=13888889, fNumber=2.6, iso=475)
  written 2000000 ns → read StillExposure(exposureTimeNs=2000000, fNumber=2.6, iso=475)
  written 600000000 ns → read StillExposure(exposureTimeNs=600000000, fNumber=2.6, iso=475)
  ```
- Settings: `AppSettingsTest`, `SettingsScreenTest` (the new switch persists), `UiSelfTestTest`.

### Full run
- Local: `assembleDebug testDebugUnitTest lintDebug`, BUILD SUCCESSFUL in 15 m 18 s, 315 tests, 0 failures, 3 skipped,
  65 classes. Then two lint warnings it found (InlinedApi, UseKtx) and one Kotlin warning were fixed: lint is back to
  12, the same as 0.9.1, with 0 Kotlin warnings; `ExposureControlTest` was added (316 tests) and the re-bind clean-up.
  The CI run on the commit is the proof of the final state.
- **CI run 50826622066 on `5e7d986`** (the D-054 commit `0ea7ef7` plus the CI apt fix): success, BUILD SUCCESSFUL in
  16 m 40 s, 316 tests, 0 failures, 3 skipped, 66 classes.

### Public clips with per-object exposure (`CaptureReplayTest.publicClipsWithPerObjectExposure`, informational)
The 4 clean clips, with and without exposure control. The clips carry no exposure metadata: the frames are given an
assumed 1/30 s at ISO 200 (a dull day), and the simulated camera answers the settings at the next frame (33 ms).
Blur in analysis px (320 × 240 work frame), before → after:

```
exposure off: 8 captures (same object 7); on: 7 captures (same object 6); plans {MANUAL motion=5, AUTO leaving the frame=2}; manual shutters [6.9, 7.1, 4.1, 18.5, 16.3] ms; blur [3.28, 1.52, 6.32, 1.22, 0.50] → [0.69, 0.33, 0.79, 0.68, 0.25] px
```

| Clip | Object | Speed (px/s) | Settings | Blur (px) |
|---|---|---|---|---|
| crosswalk | #4 other | 99 | 1/144 s ISO 800 (iso ceiling) | 3.28 → 0.69 |
| crosswalk | #8 unknown | 46 | 1/141 s ISO 800 (iso ceiling) | 1.52 → 0.33 |
| alewife | #2 car at 1.95× | 192 | 1/242 s ISO 800 (iso ceiling, 1 EV under) | 6.32 → 0.79 |
| alewife | #3 car | 109 | AE kept (leaving the frame) | 3.58 |
| red light | #9 car | 139 | AE kept (leaving the frame) | 4.60 |
| red light | #12 car | 37 | 1/54 s ISO 358 | 1.22 → 0.68 |
| red light | #10 car | 15 | 1/61 s ISO 404 | 0.50 → 0.25 |

- **One capture fewer (8 → 7).** Each planned attempt spends one more frame in CAPTURING (367 → 400 ms). On the
  crosswalk clip that shifts the later attempts: a person's still then lands 2 frames deeper into a tracking gap
  (`lost at the still`; traced with `MOTIONSCOUT_CAPTURE_TRACE`). The other three clips capture the same objects.
- The Phase 6 replay without exposure control (`publicClips`) is unchanged: 19 captures in 12 runs.

### On the phone (rule 5)
Probe → `capture` adds `exposureLimits` (each back camera, and each physical camera behind a logical one: exposure and
ISO ranges, largest analog ISO, MANUAL_SENSOR, shutter priority, OIS), `aePriorityModes`, `samplePlan`, and
`exposureReadBack` (the app's ExposureTime, FNumber and ISO read back the way a still's are; part of `allPass`).
Device check C8 in [DEVICE_CHECKS.md](../DEVICE_CHECKS.md).

## Device checks (Mark) — deferred (D-045)
C1–C7 in [DEVICE_CHECKS.md](../DEVICE_CHECKS.md), "Phase 6":
- C1 a person walking across at ~10 m, 3 crops, the zoom used, back to survey (a car if possible);
- C2 still delay;
- C3 the crop on the object;
- C4 id through the lens switch;
- C5 the camera with the still stream bound;
- C6 self-test;
- C7 files in the gallery.

## Limitations (also in STATUS and D-048/D-049)
- Nothing here has run on the phone yet. The camera's real behaviour, whether the crop lands on the object, and the
  still's latency and clock are all device checks.
- The capture latency (150 ms) is assumed. The still's timestamp is assumed to be on the frames' clock (2 s guard).
- The lenses' offset from each other is ignored in the bridge (parallax, small beyond a few metres).
- After every zoom step or lens switch Phase 2 gives no confirmed blobs for about 8–13 frames. The tracks are
  carried by the bridge and Phase 2's candidates. On the replay no capture after a zoom was good yet (review pass).
- The gallery is in memory, per session: Phase 7 adds the persistent one and the re-identification.
- No GPS in EXIF (Phase 9 setting). The HAL's own EXIF (exposure, ISO) is not kept. (0.9.2, D-054: the still's
  exposure time, f-number and ISO are now carried over.)
- The sidecar is in `Download/MotionScout/captures/`, not next to the photo (MediaStore rule).

## D-055 follow-up (0.9.3)
- `ExposurePlanner` rounded the shutter to the nearest nanosecond, which could put the planned blur 5e-9 px over the
  budget (`AutoCaptureTest.movingObjectGetsAShorterShutterBeforeTheStill` caught it once the tracker's timing changed);
  it now rounds down.
- The tracker's "has it really moved?" gate (D-055) hides still and crawling boxes (under ~1 px/frame). Three
  `AutoCaptureTest` cases that use such boxes to test other things (`objectAtTheEdgeShowsTheArrowAndCapturesAtSurveyZoom`,
  `slowObjectKeepsTheCamerasExposure`, `unknownMoverGoesAfterLabelledObjects`) and `TrackThroughZoomTest`'s bridge test
  run with the gate off; every other capture test runs with the shipped tracker and passes unchanged.
- Public-clip capture replay with the D-055 tracker (`CaptureReplayTest`, 0.9.3 full run):

```
all: 22 captures in 12 runs; same object 20; IoU median 1.00; crop covers ≥ 95 % in 13; zooms that reached the frames 6, captures after a zoom 2 (same object and IoU ≥ 0.5: 0)
exposure off: 8 captures (same object 7); on: 7 captures (same object 7); plans {MANUAL motion=3, AUTO leaving the frame=3, AUTO AE shutter sharp enough=1}; manual shutters [4.1, 20.6, 4.9] ms; blur [10.96, 0.53, 3.70] → [1.37, 0.33, 0.55] px
```

  After the review (0.6.1) it was 16 captures, 14 on the right object; now 22 and 20. The zoomed path is still not
  proven (0 of 2 captures after a zoom on the right object with IoU ≥ 0.5).

## D-056 (0.9.4): farthest from the centre first, each object once through a zoom
Mark: "Every object should be photographed once at the start when it appears", "Farthest to the center first". Design in
D-056. `AutoCaptureTest` (29): `farthestFromTheCentreFirstEachOnce` (order D, A, C, B; 4 photos, 4 tracks) and
`keepingOffViewTracksTakesEachObjectOnce` (3 objects: 3 photos; without keeping off-view tracks 4). Replays:

```
all: 20 captures in 12 runs; same object 19; IoU median 1.00; crop covers ≥ 95 % in 13; zooms that reached the frames 4, captures after a zoom 1 (same object and IoU ≥ 0.5: 0)
exposure off: 7 captures (same object 7); on: 5 captures (same object 5); plans {MANUAL motion=3, AUTO leaving the frame=2}; manual shutters [4.1, 4.9, 7.0] ms; blur [10.96, 3.70, 2.92] → [1.37, 0.55, 0.62] px
```

Code and CI: `804f997`, CI run 50870377143 green, both jobs ("BUILD SUCCESSFUL in 17m 7s", 330 tests, 0 failures).

## D-057 (0.9.5): photos of whole objects
- `CaptureReplayTest`, 6 clips × 3 variants, D-055/056 tracker → D-057: 29 → 24 photos, centred on a detected person,
  bike or vehicle 17 → 22, box fits it (IoU ≥ 0.5) 5 → 19, no object photographed twice.
- `AutoCaptureTest.footAndBodyOfOnePersonAreOnePhoto`: "with the detector: 1 photos, tracks [2], followed to the whole 1";
  "without: 2 photos, tracks [1, 2]".

## D-058 (0.9.6): about to leave first
- `AutoCaptureTest` output: "about to leave first (0 = D alone, 1 = L leaving, 2 = F far, staying): [0, 1, 2] at [1.7 s,
  2.7 s, 4.3 s], aborts {}; farthest first only: [0, 2] at [1.7 s, 3.3 s], aborts {}".
- `tools/bench/objects.py`, 45 replays: farthest first 54 different objects, 2 repeats; about to leave first 58 and 4.

## D-060 (0.9.7): how the pictures are taken
- `tools/bench/objects.py photos`, 45 replays: 0.9.6 "photos 81 | different objects 59 | repeats 1 | on no object 21"; now
  "photos 266 | different objects 225 (never moved 19, the rider's own 0) | repeats 7 | on no object 34".
- `AutoCaptureTest` 38 tests: among the new ones "second still never came: photos 1, stills asked 2, box overlap 0.95",
  "two far off-centre: photos 2, stills 1, zooms [], from the same still 1",
  "one object: stills 3, others in the job 2", "person and bicycle: 1 photo, of PERSON with #2".
- `SharpnessTest`: sharpness at 1, 2, 4, 8 px of smear 0.0752, 0.0620, 0.0445, 0.0289.

## D-061 (0.9.9): what the better following does for the photos
`CaptureReplayTest`, 105 runs (5 clips × 21 versions), the 640 px detector alone, scored by `tools/bench/objects.py photos` against the
repaired reference, 0.9.8 → 0.9.9: photos 646 → 601, different objects 521 → 530, on no object 98 → 43 (15 → 7 %), of somebody
who never moved 55 → 35, the same object again 27 → 28 (5 %). Nothing in how a photo is taken was changed.

## D-066 (0.9.14): the others through the zoom of a photo
- `ZoomOthersTest.theOthersKeepTheirBoxes` (new; 10 public clips × 3 zooms; per clip, all three zooms together; box / same number of so many):

```
SUM crosswalk_close_call with    +1: 100/100 % of 1  +5:   0/  0 % of 0  +10:   0/  0 % of 0  +20:   0/  0 % of 0  | boxes after 29, on nothing 3 | in the zoomed picture 100/100 % of 1
SUM alewife_intersection with    +1:  60/ 60 % of 5  +5:  83/ 50 % of 6  +10:  80/ 40 % of 5  +20:  75/ 25 % of 4  | boxes after 181, on nothing 5 | in the zoomed picture  90/ 90 % of 132
SUM red_light_cyclist with    +1:  33/  0 % of 3  +5:  67/  0 % of 3  +10: 100/  0 % of 3  +20: 100/  0 % of 3  | boxes after 141, on nothing 5 | in the zoomed picture   6/  6 % of 16
SUM appleton_mass_ave with    +1:  67/ 67 % of 3  +5:  67/ 67 % of 3  +10: 100/100 % of 3  +20: 100/100 % of 3  | boxes after 63, on nothing 3 | in the zoomed picture 100/100 % of 15
SUM arroyo_booths with    +1:  71/ 29 % of 7  +5:  83/ 67 % of 6  +10: 100/ 80 % of 5  +20: 100/ 50 % of 4  | boxes after 332, on nothing 0 | in the zoomed picture  95/ 95 % of 19
SUM arroyo_walk_with with    +1:  67/ 58 % of 12  +5:  75/ 75 % of 12  +10:  75/ 75 % of 12  +20:  83/ 67 % of 12  | boxes after 314, on nothing 10 | in the zoomed picture 100/100 % of 93
SUM far_transit with    +1:  85/ 85 % of 27  +5:  93/ 93 % of 27  +10: 100/ 96 % of 27  +20: 100/ 96 % of 26  | boxes after 447, on nothing 16 | in the zoomed picture 100/100 % of 89
SUM in_stairs with    +1:  83/ 67 % of 6  +5:  83/ 50 % of 6  +10:  80/ 60 % of 5  +20: 100/100 % of 4  | boxes after 158, on nothing 2 | in the zoomed picture 100/100 % of 117
SUM in_mall_b with    +1:   0/  0 % of 0  +5:   0/  0 % of 0  +10:   0/  0 % of 0  +20:   0/  0 % of 0  | boxes after 13, on nothing 0 | in the zoomed picture   0/  0 % of 0
SUM still_transit with    +1:  78/ 76 % of 86  +5:  92/ 90 % of 86  +10:  95/ 91 % of 85  +20: 100/ 95 % of 76  | boxes after 1458, on nothing 58 | in the zoomed picture  97/ 97 % of 238
ALL without +1:  99/ 97 % of 148  +5:  99/ 97 % of 147  +10:  99/ 96 % of 143  +20:  99/ 95 % of 131  | boxes after 3179, on nothing 17 | in the zoomed picture  96/ 95 % of 720
ALL with    +1:  77/ 71 % of 150  +5:  89/ 83 % of 149  +10:  94/ 86 % of 145  +20:  98/ 87 % of 132  | boxes after 3136, on nothing 102 | in the zoomed picture  95/ 95 % of 720
```
  All together, 0.9.13 → 0.9.14: +1 15.2 / 14.6 → 76.7 / 71.5 %, +5 77.4 / 69.2 → 88.7 / 82.9 %, +10 87.1 / 76.5 → 93.6 / 85.7 %, +20 91.9 / 80.5 → 97.7 / 87.3 %;
  in the zoomed picture 87.7 / 87.7 → 95.0 / 95.0 % (without a zoom 95.4 / 94.9 %).
- `ZoomOthersTest.aLongPauseAtTheSwitch`, 20 frames missing at each switch:

```
PAUSE still_transit without +1: 100/100 % of 18  +5: 100/100 % of 17  +10: 100/100 % of 17  +20: 100/100 % of 18  | boxes after 345, on nothing 11 | in the zoomed picture   0/  0 % of 0
PAUSE still_transit with    +1:  61/ 56 % of 18  +5: 100/100 % of 17  +10: 100/100 % of 17  +20: 100/ 94 % of 18  | boxes after 308, on nothing 19 | in the zoomed picture   0/  0 % of 0
PAUSE far_transit without +1: 100/100 % of 8  +5: 100/100 % of 8  +10: 100/100 % of 8  +20:  89/ 89 % of 9  | boxes after 153, on nothing 3 | in the zoomed picture   0/  0 % of 0
PAUSE far_transit with    +1:  50/ 50 % of 8  +5:  88/ 88 % of 8  +10: 100/100 % of 8  +20:  89/ 89 % of 9  | boxes after 145, on nothing 18 | in the zoomed picture   0/  0 % of 0
```
- `ObjectFollowerTest.aPhotoOfOneKeepsTheOthers` (new, synthetic; one in the middle, a walker and a car out of the zoomed view; 0, 3, 10 and 20 frames
  missing): a box on each of the three on every frame from the first one back, the numbers unchanged:

```
0 frames missing: numbers [1, 2, 3], zoomed in [0: #1, 1: #2 away, 2: #3 away], first frame back [1, 2, 3]
3 frames missing: numbers [1, 2, 3], zoomed in [0: #1, 1: #2 away, 2: #3 away], first frame back [1, 2, 3]
10 frames missing: numbers [1, 2, 3], zoomed in [0: #1, 1: #2 away, 2: #3 away], first frame back [1, 2, 3]
20 frames missing: numbers [1, 2, 3], zoomed in [0: #1, 1: #2 away, 2: #3 away], first frame back [1, 2, 3]
```
- `StillCameraTest.aZoomDoesNotForgetTheScene` (new): "first frame after the zoom, the hand 2 px off: the empty wall differs by 0.082, who came by 1.00".
- `TrackThroughZoomTest`: a gap of 1.0 s gives no bridge; one of 0.7 s on the same lens gives one without a scale.
- `ScreensTest.cameraZoomedInOnOne`, `SurveyTextTest.whereTheOthersAre` (new): the arrows stand inside the picture, point outward, in the colour of the box.
- Local, version `0.9.14-phase9` (33): all 67 Android-free test classes pass on the light bench (14m 52s); `assembleDebug lintDebug` and the app's UI,
  settings, perf and exposure tests: BUILD SUCCESSFUL in 2m 24s, 54 tests, 0 failures; 0 Kotlin warnings; lint 11 (unchanged). CI: commit
  `1074f9b`, run [51268244263](https://github.com/MarcosER816/CamReader/actions/runs/51268244263) failed: the test JVM ran out of its 512 MB (the new test kept all ten clips), no test had failed until then;
  with the clips let go and 2 GB, commit `70631d9`, run [51273294355](https://github.com/MarcosER816/CamReader/actions/runs/51273294355) green ("BUILD SUCCESSFUL in 20m 35s", "TOTAL tests: 432").
- Not tested: a real lens change on the phone: C11.
