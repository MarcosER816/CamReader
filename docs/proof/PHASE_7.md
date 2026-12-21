# PHASE 7 proof — Never check the same object twice (dedup and gallery)

Status: **AWAITING DEVICE VERIFICATION**. Device checks G1–G5 in [DEVICE_CHECKS.md](../DEVICE_CHECKS.md) are Mark's,
deferred with the Phase 2–6 checks (D-045). **One automated acceptance item is not met** (the replay below, 1 of 2
re-entries is captured twice). It is open for Mark and not marked passed (D-050).

- Code: commit `8c60917` (Phase 7 and its review pass), version `0.7.0-phase7` (versionCode 17).
- Full local run 2026-12-21 (`--rerun-tasks`, `MOTIONSCOUT_REQUIRE_GPU_TEST=1`), on the code before the review pass:
  `./gradlew assembleDebug testDebugUnitTest lintDebug` BUILD SUCCESSFUL in 21 m 33 s (slower than usual: the Python
  study ran beside it). **253 tests, 0 failures, 0 errors, 3 skipped** (the local-only private-clip tests): the 235 of
  Phase 6 and 18 new (`SeenGalleryTest` 14, `AutoCaptureTest` 3, `DedupReplayTest` 1). Kotlin warnings 0. Lint 0
  errors, 14 warnings: 3 new `UseKtx`, fixed in the review pass.
- After the review pass: the gallery and capture packages (54 tests) ran with every fix but the last two. The capture
  tests all passed (`CaptureReplayTest` included). Two gallery tests failed, review items 9 and 12. After those
  fixes, `--tests 'com.motionscout.gallery.*' --tests '…AutoCaptureTest'`: 31 tests, 0 failures (`SeenGalleryTest` 17,
  3 of them new in the review). The whole suite on the committed code runs in CI.
- CI: run 50747232699 on `8c60917` green. Android build + unit tests: BUILD SUCCESSFUL in 10 m 21 s, **256 tests, 0 failures, 0 errors, 3 skipped** (the 253 above + the 3 review tests; from the `unit-test-results` artifact; the replay printed `re-entry duplicates without gallery 2, with 1`). Python job green (embedder study and replay check).
- Design, numbers and limits: D-050. Sources: RESEARCH.md, "Phase 7 appearance embedder and gallery store". D-009's
  licence blocker is resolved (Apache-2.0).

## What was built
| Task (MASTER_PROMPT Phase 7) | Where |
|---|---|
| Appearance embedding per track (the Phase 0 model), averaged over its best frames | `gallery/LiteRtEmbedder` (MobileNet-V3 small, CPU), `gallery/AppearanceBank` (best 5 crops by size, L2-normalised mean), `gallery/GalleryStage` (crops off the analysis frames, one job at a time) |
| SeenGallery (Room): trackId, class, embedding, last box / position / time, captured file | `gallery/SeenStore.kt` (`SeenEntity`, `SeenDao`, `SeenDatabase`, schema in `app/schemas/`), `gallery/RoomGalleryStore.kt` (+ background writer) |
| Matching: same class family + cosine ≥ threshold + spatio-temporal plausibility | `gallery/SeenGallery.match` / `plausible`, `ClassFamily`; threshold 0.75 from `models/embed_study.py` |
| Never check the same object twice | `AutoCapture.dedup`: SURVEY skips captured objects, CANDIDATE aborts "captured before" or waits ≤ 1 s for the check |
| Settings: session reset; "allow re-capture after N minutes" (default off) | `New session` and `Re-capture off/1/5/15/60 min` on the survey screen, kept in preferences (`SurveySession`) |
| Diagnostics | HUD line `gallery: …`; export `gallery`, `galleryEmbedder`, `galleryBusyFrames`, `capture.dedupUnchecked`; Probe section `gallery` (Room round trip + embedder vs Python) |

## 1. Threshold study (Python, CI's model job; `python -I models/embed_study.py --report build/embed_study.json --check-replay`)
Recorded COCO detections of the 4 public clips (score ≥ 0.4, side ≥ 12 px at 640×480) linked into tracks (IoU ≥ 0.4,
gaps ≤ 2, ≥ 12 detections): 34 tracks (crosswalk 8, alewife 16, red light 5, appleton 5), 33 vehicles and 1 person.
Each track is split in two halves; same-object pairs are the halves of one track, different-object pairs halves of
two tracks of the same family. Local output (venv: ai-edge-litert 2.4.1, numpy 2.5.5, opencv-python-headless
4.13.0.92), 7 s:

```
person: 1 tracks; same {1: 0.898, 5: 0.898, 25: 0.898, 50: 0.898, 75: 0.898, 95: 0.898, 99: 0.898}; different {}
  cos >= 0.5: recall 1.0, false match None (same clip only: None)
  cos >= 0.6: recall 1.0, false match None (same clip only: None)
  cos >= 0.65: recall 1.0, false match None (same clip only: None)
  cos >= 0.7: recall 1.0, false match None (same clip only: None)
  cos >= 0.75: recall 1.0, false match None (same clip only: None)
  cos >= 0.8: recall 1.0, false match None (same clip only: None)
  cos >= 0.85: recall 1.0, false match None (same clip only: None)
  cos >= 0.9: recall 0.0, false match None (same clip only: None)
vehicle: 33 tracks; same {1: 0.359, 5: 0.463, 25: 0.79, 50: 0.877, 75: 0.92, 95: 0.961, 99: 0.963}; different {1: 0.082, 5: 0.171, 25: 0.329, 50: 0.445, 75: 0.552, 95: 0.692, 99: 0.78}
  cos >= 0.5: recall 0.909, false match 0.366 (same clip only: 0.5621)
  cos >= 0.6: recall 0.879, false match 0.1667 (same clip only: 0.3183)
  cos >= 0.65: recall 0.879, false match 0.0928 (same clip only: 0.2112)
  cos >= 0.7: recall 0.879, false match 0.044 (same clip only: 0.1211)
  cos >= 0.75: recall 0.788, false match 0.018 (same clip only: 0.0559)
  cos >= 0.8: recall 0.727, false match 0.0071 (same clip only: 0.0233)
  cos >= 0.85: recall 0.576, false match 0.0038 (same clip only: 0.0124)
  cos >= 0.9: recall 0.303, false match 0.0028 (same clip only: 0.0093)
app first check person mean: same 0.889 median; 0.65: recall 1.0 false None (clip None), 0.7: recall 1.0 false None (clip None), 0.75: recall 1.0 false None (clip None), 0.8: recall 1.0 false None (clip None)
app first check person max_crop: same 0.855 median; 0.65: recall 1.0 false None (clip None), 0.7: recall 1.0 false None (clip None), 0.75: recall 1.0 false None (clip None), 0.8: recall 1.0 false None (clip None)
app first check vehicle mean: same 0.909 median; 0.65: recall 0.97 false 0.1004 (clip 0.2391), 0.7: recall 0.939 false 0.0492 (clip 0.146), 0.75: recall 0.939 false 0.0161 (clip 0.0528), 0.8: recall 0.848 false 0.0057 (clip 0.0186)
app first check vehicle max_crop: same 0.903 median; 0.65: recall 0.97 false 0.1061 (clip 0.264), 0.7: recall 0.939 false 0.0492 (clip 0.146), 0.75: recall 0.939 false 0.0133 (clip 0.0404), 0.8: recall 0.848 false 0.0047 (clip 0.0155)
replay check (worst cosine per clip): {'crosswalk_close_call': 0.999543648065939, 'alewife_intersection': 0.9995331796246174, 'sample': 0.999999995947251}
```

The JSON report adds single crops of one vehicle track 0.5 s apart: 418 pairs, median 0.642 (5 % 0.288, 95 % 0.855).
One crop is not enough; the mean of several is.

**Chosen: 0.75**, checked on the mean of the first 3 crops of a new track and again at 5. The app's way (`app first
check … mean`) lets 93.9 % of same-vehicle pairs through, with 1.6 % false matches (5.3 % within one clip). Lower
thresholds add false matches fast: 0.7 gives 14.6 % within a clip. There is one person track, so no person number:
people are device checks G1/G2.

`--check-replay` recomputes the committed replay embeddings (`testdata/public/embeddings/`, int8 + scale) and the
self-test reference (`assets/samples/embed_expected.json`); worst cosine 0.99954 / 0.99953 / 0.99999999 (≥ 0.995 needed).
`models/validate_models.py` checks the embedder's shapes; a picture and its mirror image give cosine 0.9071, two
unrelated pictures 0.075.

## 2. Unit tests (synthetic embeddings)
`SeenGalleryTest`, 14 tests, 0 failures:
- `sameObjectReEnteringIsMatched`
- `differentObjectOfTheSameClassIsNotMatched`
- `impossibleJumpIsNotMatched`
- `theSameJumpLaterIsPlausible`
- `anotherFamilyIsNotMatchedButANeighbouringClassIs`
- `twoLookalikesInViewAtOnceAreTwoObjects`
- `recaptureAfterNMinutes`
- `entriesFollowTheCameraWhileOutOfView`
- `aBrokenCameraChainLeavesAppearanceToDecide`
- `statusIsNewWhenThereIsNothingToCompare`
- `storeKeepsTheSessionAcrossARestartAndResetClearsIt`
- `bankKeepsTheLargestCropsAndThrottles`
- `cropRectMatchesThePythonStudy`
- `familiesCoverEveryClass`

MASTER_PROMPT's three cases are the first three: the same object re-entering → matched; a different object of the
same class → not matched; an impossible jump in position or time → not matched (and `theSameJumpLaterIsPlausible`:
the same jump with enough time is).

`AutoCaptureTest` (13 tests, 3 new): `trackCapturedBeforeIsNotAttempted`, `pendingGalleryWaitsThenCapturesUnchecked`
(the candidate waits 1033 ms instead of 100 ms, then captures and counts it unchecked), `galleryAnswerInTimeIsChecked`.

## 3. Replay: leave and re-enter (`DedupReplayTest`)
The public clips have a fixed view and nobody comes back, so each clip plays forward and then backward: objects that
left drive or walk back in through the same edge under a new track id. Motion, tracking, detection (recorded
outputs) and auto-capture run as in the Phase 6 replay, at survey zoom. The output is from the committed code (after the review pass). Embeddings are the shipped model's, run by
`embed_study.py` on the recorded detections' crops; a track's crop takes the embedding of the recorded detection it
overlaps (IoU ≥ 0.3), else none. Object identity comes from the recorded detections linked frame to frame, not from
the motion tracker under test.

```
crosswalk_close_call   without gallery: 9 captures of objects [null, null, null, null, null, null, null, null, null], re-entry duplicates 0, split-track repeats 0, aborts {lost at the still=3}
crosswalk_close_call   with gallery:    5 captures of objects [null, null, null, null, null], re-entry duplicates 0, split-track repeats 0, unchecked 1, aborts {lost at the still=2, not seen while planning=1}
    gallery: GallerySummary(entries=5, loaded=0, embedded=13, embedMsMedian=0.011929, checks=1, matched=0, refused={}, skippedCaptured=0, bestCosines=[], recaptureAfterMin=null, lastError=null, recentChecks=[])
      check #46 PERSON n3: no entry of its family
    captured track ids with gallery: [4, 15, 19, 23, 46]  at clip frame and box (work px): [#4@15 -2,104,32,199, #15@74 17,50,50,70, #19@96 71,18,78,27, #23@114 26,159,49,194, #46@32 8,63,25,90]
alewife_intersection   without gallery: 10 captures of objects [null, 2, 15, 13, null, 13, 2, 2, 1, 1], re-entry duplicates 2, split-track repeats 2, aborts {}
alewife_intersection   with gallery:    5 captures of objects [null, 2, 15, 13, 2], re-entry duplicates 1, split-track repeats 0, unchecked 2, aborts {not seen while planning=1}
    gallery: GallerySummary(entries=5, loaded=0, embedded=71, embedMsMedian=0.010449, checks=10, matched=1, refused={in view=2, appearance=5}, skippedCaptured=1, bestCosines=[0.455, 0.662, 0.772, 0.654, 0.655, 0.695, 0.743, 0.715], recaptureAfterMin=null, lastError=null, recentChecks=[])
      check #1 VEHICLE n3: no entry of its family
      check #2 VEHICLE n3: no entry of its family
      check #7 VEHICLE n3: closest #5 cos 0.455 refused: in view
      check #10 VEHICLE n3: closest #2 cos 0.662 refused: appearance
      check #10 VEHICLE n5: matched #2 cos 0.772
      check #13 VEHICLE n3: closest #7 cos 0.654 refused: appearance
      check #13 VEHICLE n5: closest #10 cos 0.655 refused: in view
      check #18 VEHICLE n3: closest #5 cos 0.695 refused: appearance
      check #19 VEHICLE n3: closest #1 cos 0.743 refused: appearance
      check #18 VEHICLE n5: closest #5 cos 0.715 refused: appearance
    captured track ids with gallery: [2, 5, 7, 1, 13]  at clip frame and box (work px): [#2@10 214,115,257,135, #5@25 208,117,221,137, #7@40 259,105,303,146, #1@58 173,115,183,130, #13@53 211,93,299,161]
all: re-entry duplicates without gallery 2, with 1; split-track repeats without 2, with 0; distinct objects captured without 4, with 3
```

- **Without the gallery** (Phase 6): 19 captures. Alewife repeats objects 13, 2 (twice) and 1: 2 of the repeats are
  re-entry duplicates, 2 split-track repeats (the object stayed in view between the two captures).
- **Crosswalk counts for nothing either way:** none of its captures matched a linked detection (identity unknown),
  so it shows neither duplicates nor their absence. Alewife carries the result. (`embedMsMedian` here is the
  recorded-embedding lookup, not the model.)
- **With it:** 10 captures, **1 re-entry duplicate**, 0 split-track repeats. Of the 10 checks on alewife, 1 matched
  (track #10 = entry #2, cosine 0.772 at 5 crops). 5 were refused on appearance and 2 because the entry's own track was
  in view.
- **The miss:** car 2 was first captured at frame 25 as track #5, a 13×20 px piece of it (the car's box then was about
  39×26 work px). On the way back it was captured again at frame 53 as track #13, 88×68 px, most of the car. Its
  check: closest entry #7 at 0.654 (refused), and entry #5 lower still. A far fragment and a near whole car do not
  look alike to this embedder.
- **Acceptance:** MASTER_PROMPT asks for 1 capture per leave-and-re-enter. That holds for 1 of the 2 here. The test
  asserts what holds: fewer re-entry duplicates than without, at most this one, and no more split repeats. Lowering
  the threshold to catch it would let 12–15 % of different vehicles in a clip match (section 1). **Not met; open for
  Mark (D-050).**
- **Cost:** 19 → 10 captures. Partly the replay: a track has an embedding only where a recorded detection overlaps
  it, so the 1 s wait for a check often runs out (3 captures went on unchecked; 2 attempts ended "not seen while
  planning", 4 before the review fixed the planning timeout).
- **Reference fix found on the way:** the first version took identity from a forward run of the motion tracker. It
  put two cars into one "object" (at frames 40 and 53: 69 and 178 px tall, crops' cosine 0.394) and counted a correct
  capture as a duplicate. Linked detections replaced it.

## Review pass (D-047: bugs, optimizations, errors, misconceptions)
Done after the first full run, on the whole Phase 7 diff. Each item is fixed in the same commit unless marked.

1. **Bug: stored objects re-linked by an old track id after an app restart.** Track ids restart from 1 in a new
   process, so a stored entry with id 3 took the new process's track #3, another object, and auto-capture skipped it.
   Loaded entries (`Seen.fromStore`) now re-link only by a match. Test: `storeKeepsTheSession…` (an old id with
   another look stays NEW).
2. **Bug: a check without a class family used up the track's check.** A track whose label came after its 3rd and 5th
   crops was never compared, and waited 1 s at every attempt. Only a check that ran counts now. Test:
   `aTrackIsCheckedOnceItsClassIsKnown`.
3. **Crash risk: an entry of another embedding size** (a row stored by a different model) made `Vec.cosine` throw on
   the embed thread, an uncaught exception, so the app would close. Such rows are skipped. Test:
   `anEntryOfAnotherSizeIsSkipped`.
4. **Bug: an entry whose track coasted unseen** (up to 5 frames before release) stayed in an older frame's
   coordinates while the camera moved. It now follows the camera whenever its object is not seen. Test:
   `anEntryFollowsTheCameraWhileItsTrackCoasts`.
5. **Bug: better appearances were stored only at shutdown.** A killed app lost them. They are written when they
   change (a few times per object).
6. **Stall: the Room load ran inside the gallery's lock,** so the motion thread could wait on the database at start.
   It reads outside the lock now. A `New session` tapped during the load wins over it.
7. **Crash risk at shutdown:** a frame in flight could hand the closed embed executor a job; the
   `RejectedExecutionException` would be thrown on the motion thread. It is caught, and the busy flag is cleared.
8. **Bug: the 1 s gallery wait used up auto-capture's planning time** (600 ms, counted from entering CANDIDATE). After
   a wait, one unseen frame aborted at once ("not seen while planning"). The planning timeout and the settle wait now
   count from the gallery's answer. Replay: alewife's "not seen while planning" aborts 2 → 1.
9. **Misconception: gray frames.** Frames carry colour only while the detector or a colour clip needs it; gray crops
   are not what the threshold was measured on. `LiteRtEmbedder` embeds colour frames only. The first fix put this
   guard in `GalleryStage`, which the replay's gray frames use too. That emptied the replay (the test failed: "2
   with vs 2 without"), so the guard moved into the embedder.
10. **Wrong number: the self-test's `embedMs`** included loading the model. It now times a second run, on a new frame
    so that the colour conversion counts. Native load errors (`Error`, not `Exception`) are caught too.
11. **Lint:** 3 `UseKtx` (`SharedPreferences.edit { }`) fixed.
12. **Test mistake found by the new test:** `aTrackIsCheckedOnceItsClassIsKnown` first expected 0 checks, but the
    captured car is itself checked twice. It now counts from after the capture.

Considered, not changed:
- Each embedded frame converts the whole frame from I420 to RGB before cropping (1280×960 on the phone). Converting
  only the crop would be cheaper, but the phone's cost is not measured yet (G3's `embedMs` includes it). Phase 8
  profiles it.
- Lint also lists newer libraries: Gradle 9.9.4, OpenCV 5.1.0 (Android) and bytedeco OpenCV 4.14.0. The Android and
  JVM OpenCV versions must match for the replays. A major OpenCV update is not a Phase 7 change; Phase 8 checks it.

## D-055 follow-up (0.9.3)
With the shipped tracker (D-055: a stopped or briefly lost object keeps its track) the leave-and-re-enter replay has
only the known miss left: 1 re-entry duplicate without the gallery and 1 with (alewife's far-away fragment, D-050).
`leaveAndReEnterIsCapturedOnce` therefore runs on the tracker before D-055, where the gallery still shows its work
(2 → 1, as before), and the new `shippedTrackerLeavesOnlyTheKnownMiss` checks the shipped tracker (at most the known
miss; split-track repeats 1 without the gallery, 0 with). Output:

```
all (shipped tracker): re-entry duplicates without gallery 1, with 1; split-track repeats without 1, with 0; distinct objects captured without 4, with 3
all (tracker before D-055): re-entry duplicates without gallery 2, with 1; split-track repeats without 2, with 0; distinct objects captured without 4, with 3
```
