# PHASE 9 proof — UI polish and settings

Status: **AWAITING DEVICE VERIFICATION**. The automated proof is below. The device walkthrough U1–U7 in
[DEVICE_CHECKS.md](../DEVICE_CHECKS.md) is Mark's, deferred with the Phase 2–8 checks (D-045).

- Code: commit `56380bb`, version `0.9.0-phase9` (versionCode 19).
- Full local run 2026-12-21 (`--rerun-tasks`, `MOTIONSCOUT_REQUIRE_GPU_TEST=1`):
  `./gradlew assembleDebug testDebugUnitTest lintDebug` BUILD SUCCESSFUL in 22 m 5 s. **292 tests, 0 failures, 0
  errors, 3 skipped** (the local-only private-clip tests): Phase 8's 273 and 19 new
  - `AppSettingsTest` 5, `AboutTest` 2, `CaptureIndexTest` 3;
  - `AutoCaptureTest` +3, `CaptureFilesTest` +1, `MotionPublicClipsTest` +1;
  - `SettingsScreenTest` 2, `GalleryScreenTest` 2.
- After the last review fixes (items 9–10: manifest, warnings):
  - `assembleDebug lintDebug`: lint 0 errors, 11 warnings, none in Phase 9 code;
  - the `ui.*`, `settings.*` and `CaptureIndexTest` tests: 14, 0 failures, 0 Kotlin warnings;
  - `NoNetworkPermissionTest`: 1, passes.

  The whole suite on the committed code (293 tests) runs in CI.
- CI: run 50766856236 on `56380bb` green (BUILD SUCCESSFUL in 14 m 46 s; **293 tests, 0 failures, 0 errors, 3 skipped**; Robolectric UI tests and `NoNetworkPermissionTest` included).
- Design, numbers and limits: D-052. Sources: RESEARCH.md, "Phase 9 settings, gallery, GPS EXIF and UI tests".

## What was built
| Task (MASTER_PROMPT Phase 9) | Where |
|---|---|
| Overlay toggles (mask, flow, boxes, IDs, vectors, predictions, distance) | `settings/OverlayLayers`, `ui/MotionOverlay(layers)`, Settings → Overlay |
| Gallery of captures with sidecar info, delete / share | `gallery/CaptureIndex` (pairs `<base>.jpg`, `_full.jpg`, `.json`), `gallery/MediaStoreCaptures`, `ui/GalleryScreen` |
| Settings: classes per region, motion sensitivity, min object size, max zoom cap, full still yes/no, re-capture policy, GPS in EXIF on/off | `settings/AppSettings` + `PrefsSettingsStore`, `ui/SettingsScreen`; applied in `SurveySession` (`MotionConfig.withSensitivity`, `AutoCapture.filter` = `CaptureFilter`, `CaptureSaver.saveFull` / `.location`, gallery re-capture); GPS: `camera/LiveLocation`, GPS IFD in `capture/ExifWriter` |
| About screen with model / library versions and licences (from RESEARCH.md) | `settings/About` (versions from the version catalog through BuildConfig), `ui/AboutScreen` |
| Proof: Compose UI tests for settings persistence and the gallery listing | `ui/SettingsScreenTest`, `ui/GalleryScreenTest` (Robolectric 4.18.1, SDK 36) |
| Device walkthrough by Mark | DEVICE_CHECKS.md "Phase 9", U1–U7 (pending) |

## 1. Compose UI tests (Robolectric, JVM)
`ui/SettingsScreenTest` (2 tests) and `ui/GalleryScreenTest` (2 tests) drive the real composables with clicks.

- **Settings persistence** (`everySettingPersists`): every kind of control is clicked once on the real screen.
  - Overlay mask and predicted paths off; Sky·bird and Ground·car off; sensitivity Low; smallest object 32 px;
    zoom cap 1.5×; full still off; GPS on (permission answered yes); re-capture 5 min.
  - A new `PrefsSettingsStore` over the same SharedPreferences loads exactly those values. The screen, opened
    again, shows every one of them (switches on/off, chips selected), and switching GPS off asks nothing. Stored
    string:
  ```
  {"overlay":{"mask":false,"flow":true,"boxes":true,"ids":true,"vectors":true,"predictions":false,"distance":true},"disabled":["SKY:BIRD","GROUND:CAR"],"sensitivity":"LOW","minObjectPx":32,"maxZoom":1.5,"saveFullStill":false,"recaptureAfterMin":5,"gpsInExif":true}
  ```
  - `refusedLocationPermissionKeepsGpsOff`: answering no keeps the switch and the stored value off, and the screen
    says so.
- **Gallery listing** (`listsCapturesNewestFirstWithSidecarFacts`): two captures, 3 files each, through
  `CaptureIndex`. The title reads `Captures (2)`. `bird #4` and `airplane #9` are listed with
  `42.0 ± 4.0 m · zoom 2.40× · sky`, the newer one above the older.
  - **Share** hands over the 3 files of the tapped capture.
  - **Delete** asks ("Delete this capture?"), removes `<base>.jpg`, `<base>_full.jpg` and `<base>.json`, and the
    list reloads to `Captures (1)`.
  - `emptyGallerySaysSo` covers the empty state.

## 2. Settings applied to the pipeline
`AutoCaptureTest` (Phase 6 fake camera with the real tracker), 3 new tests:
- `classTurnedOffInItsRegionIsNotAttempted`: with Ground·person off, a walking person gets no attempt and no zoom.
  With Sky·person and Ground·car off instead, the same person is captured.
- `objectsUnderTheMinimumSizeAreNotAttempted`: the 10 × 24 px person at 320 wide is 40 px of a 1280-wide frame. It
  is captured at a 32 px minimum and not attempted at 64 px.
- `zoomCapLimitsThePlan`: with a 1.5× cap the plan is 1.5 (2.4 without), every zoom asked is ≤ 1.5
  (`zooms [1.5, 0.6]`), and caps of 0.3 and 9.0 are clamped to the survey zoom (0.6) and the optical maximum (2.4).

`SurveySession` applies the settings when the survey screen opens:
- the sensitivity to `MotionConfig`;
- the filter to `AutoCapture`;
- full still and the GPS source to `CaptureSaver`;
- re-capture to the SeenGallery.

The stats export carries the settings in force (`settings`, `location`), and a HUD line shows them.

## 3. Motion sensitivity on the public clips (`MotionPublicClipsTest.sensitivityChangesHowMuchMotionCounts`)
Low / Normal / High multiply `noiseK` and `changeNoiseK` by 1.3 / 1.0 / 0.8. Motion pixels over the clip and
tracks (motion blobs by id):
```
alewife_intersection [clean] LOW: mask px 452472, blob-frames 223, tracks 12, longest 64
alewife_intersection [clean] NORMAL: mask px 474925, blob-frames 220, tracks 13, longest 57
alewife_intersection [clean] HIGH: mask px 488213, blob-frames 250, tracks 16, longest 57
alewife_intersection [noise σ8] LOW: mask px 234142, blob-frames 398, tracks 36, longest 32
alewife_intersection [noise σ8] NORMAL: mask px 263350, blob-frames 389, tracks 29, longest 40
alewife_intersection [noise σ8] HIGH: mask px 286892, blob-frames 387, tracks 29, longest 39
red_light_cyclist [clean] LOW: mask px 511210, blob-frames 459, tracks 25, longest 97
red_light_cyclist [clean] NORMAL: mask px 534789, blob-frames 451, tracks 22, longest 88
red_light_cyclist [clean] HIGH: mask px 553530, blob-frames 448, tracks 20, longest 105
red_light_cyclist [noise σ8] LOW: mask px 103857, blob-frames 683, tracks 38, longest 55
red_light_cyclist [noise σ8] NORMAL: mask px 139775, blob-frames 785, tracks 42, longest 50
red_light_cyclist [noise σ8] HIGH: mask px 167905, blob-frames 807, tracks 50, longest 58
```
- Asserted: mask pixels Low < Normal < High in all four cases (Low 4.4–25.7 % fewer, High 2.8–20.1 % more), and
  Low still tracks the cars for ≥ 20 frames.
- **Not asserted, and not promised in the labels:** fewer boxes at Low. The track count goes the other way on
  alewife with noise (36 vs 29): a stricter threshold splits objects into fragments.
- What Low does to the walking false boxes Mark saw is device check U3.

## 4. GPS in EXIF, read back with metadata-extractor (`CaptureFilesTest.gpsReadsBackWithAnIndependentReader`)
```
GPS: GPS Version ID=2.300, GPS Latitude Ref=N, GPS Latitude=47° 22' 36.88", GPS Longitude Ref=E, GPS Longitude=8° 32' 30.28", GPS Altitude Ref=Sea level, GPS Altitude=408.4 metres, GPS Time-Stamp=13:03:05.545 UTC, GPS Date Stamp=2026:12:20, GPS Horizontal Positioning Error=3.9 metres
GPS: GPS Version ID=2.300, GPS Latitude Ref=S, GPS Latitude=-33° 51' 24.42", GPS Longitude Ref=W, GPS Longitude=-151° 12' 55.07", GPS Altitude Ref=Below sea level, GPS Altitude=2.5 metres, GPS Time-Stamp=13:03:05.545 UTC, GPS Date Stamp=2026:12:20
GPS: GPS Version ID=2.300, GPS Latitude Ref=N, GPS Latitude=51° 30' 0", GPS Longitude Ref=W, GPS Longitude=0° 7' 12", GPS Time-Stamp=13:03:05.545 UTC, GPS Date Stamp=2026:12:20, GPS Horizontal Positioning Error=12 metres
```
- The reader's position matches to 1e-6°, and its date and time match the fix's UTC instant.
- The altitude and its sign match; a fix without a sea-level altitude has no altitude tag.
- IFD0 and the Exif IFD are unchanged next to the GPS IFD, and with GPS off there is no GPS directory.
- The positions are made-up test coordinates, not Mark's.

## 5. Gallery index and About (`CaptureIndexTest`, `AboutTest`, `AppSettingsTest`)
- **`CaptureIndexTest`** (3 tests):
  - photo, full still and sidecar are paired, newest first; names that are not the app's (`IMG_0001.jpg`,
    `readme.json`) are ignored;
  - a broken sidecar still lists its photo, with the error (`JsonDecodingException …`);
  - a full still stands in for a missing crop, and a sidecar without photos is listed so it can be deleted;
  - unknown sidecar fields are ignored, and a distance without σ reads "7.0 m".
- **`AboutTest`** (2 tests):
  - the 10 library versions on the About screen equal `gradle/libs.versions.toml`;
  - the 5 model files equal `models/manifest.json`'s keys and exist in `assets/models`, with their checkpoints and
    Ultralytics 8.4.247;
  - every entry names a licence and an https source.
- **`AppSettingsTest`** (5 tests):
  - the defaults equal Phase 8's behaviour;
  - JSON round trip; an extra field, a missing field, garbage and an unknown enum value all load;
  - class switches per region;
  - the sensitivity scaling;
  - the memory store.

## 6. Review pass (bugs, optimizations, errors, misconceptions)
Done after the code was written, before the final run. Found and fixed:
1. **Security:** the usual `ui-test-manifest` library declares its test host `ComponentActivity` with
   `exported="true"` (read from its 1.13.1 AAR). As a debug dependency it would have shipped in the APK on the
   phone. Removed: the tests declare the activity in Robolectric's package manager (`ui/ComposeTestActivity`).
2. **No-op setting:** the class lists had an "unknown" switch, but auto-capture never takes an object without a
   class (`requireLabel`). Removed rather than shown doing nothing. **Wrong fix, reverted in section 7 (D-053):** the
   rule that made it a no-op contradicted MASTER_PROMPT; the switch is back and on by default.
3. **Misconception in the labels:** Sensitivity Low was labelled "fewer false boxes". The replay (section 3) shows
   fewer motion pixels but not always fewer boxes. The labels now promise only the threshold; D-052 records it.
4. **Thread leak:** the permission check built a `LiveLocation`, which starts an executor thread, on every call.
   It is now a static check.
5. **Bug found by the UI test:** the gallery's title stayed "Captures" without the count after the list loaded. The
   count was read inside the top bar's slot, and the bar did not recompose when the list arrived. Two full runs
   failed on it (292 tests, 1 failure each). It looked like a timing problem at first: waiting longer did not help.
   The semantics tree printed on failure showed the list with 2 rows under a "Captures" title, and the UI tests
   alone reproduced it. The title is now computed in the screen's own scope. The test waits for what it asserts (up
   to 10 s, the listing runs on Dispatchers.IO) and prints the semantics tree if the wait fails.
6. **Fragile query:** the gallery's MediaStore query relied on RELATIVE_PATH being stored with a trailing '/'. It
   now asks for both forms.
7. **Altitude (checked against the reference):** `Location.getAltitude()` is "above the WGS84 reference
   ellipsoid"; EXIF's GPSAltitude is above sea level. Only `getMslAltitudeMeters()` (API 34, the app's minSdk) is
   written, otherwise no altitude.
8. **Claim not in the docs:** Android's media page says an app may "access and modify" its own files without a
   permission, but does not mention deleting them. Delete is therefore device check U6, not a stated fact.
9. **Rule 7 breach, there since Phase 1:** the APK requested `android.permission.ACCESS_NETWORK_STATE`. The app
   does not declare it; the manifest merge brought it in from `androidx.media3:media3-common` 1.9.0, through CameraX
   `camera-view` → `camera-video` (merger report and `:app:dependencies`). The app uses no networking. The main
   manifest now removes it (`tools:node="remove"`). `NoNetworkPermissionTest` (Robolectric, merged manifest) fails if
   any INTERNET / NETWORK / WIFI / BLUETOOTH / NEARBY permission comes back. `aapt2 dump permissions` on the new APK:
   CAMERA, HIGH_SAMPLING_RATE_SENSORS, ACCESS_FINE_LOCATION, ACCESS_COARSE_LOCATION and androidx.core's own
   DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION.
10. **Warnings:** the full run showed 2 Kotlin deprecations (`createComposeRule` → `junit4.v2.createComposeRule`,
    now used) and 4 lint `UseKtx` in `CaptureRepository` (`String.toUri`). Both are fixed: 0 Kotlin warnings, lint
    back to Phase 8's 11, none in Phase 9 code.
11. **Known cost, not changed:** Robolectric downloads a 220 MB runtime jar on every CI run; the Gradle cache does
   not cover `~/.m2`.
12. **Checked, no change:** the scaled `changeNoiseK` reaches the GPU change stage too (the shader bakes the
    engine's config); the settings are read once per survey screen and applied on return (documented on the
    Settings screen and in U2).

## 7. Review of Phases 0–9 against MASTER_PROMPT (D-053, 2026-12-21, build 0.9.1-phase9)
Mark asked for a search for bugs, wrong decisions and misinterpretations. What was found and fixed (details and
reasons in D-053):
1. **Wrong decision (D-049, never put to Mark):** auto-capture skipped unknown movers, against MASTER_PROMPT §0.5 and
   Phase 3 ("still tracked & capturable"; "the unknown-mover path must still capture them"). Now captured, after
   the labelled candidates; an "unknown" switch per region (on by default); gallery family UNKNOWN; `unknown` in the
   file name and sidecar.
2. **Rule 5 gap:** no on-device check for Phase 9. Added Probe → `ui` (settings round trip in a scratch file, gallery
   listing and thumbnail, GPS EXIF read back by `android.media.ExifInterface`, no network permission).
3. **Phase 6 "class + confidence":** the sidecar's `classEvidence` is not a confidence. Added `detectorScore` (the
   detector's own 0–1 score of the last matched detection).
4. **Interpretations written down (no change):** "min object size" and "classes per region" filter what auto-capture
   takes, not what is detected; Phase 8's "lower flow resolution" is the change stage's width.

Public-clip capture replay after the changes (`CaptureReplayTest`; the test now prints each capture's clip time and
box, unknown captures shown):
```
crosswalk_close_call   clean  frames 120 (results 119), attempts 5, captures 3, aborts {not seen while planning=1}, aimed 3, re-plans 0, zooms 1.00, bridged 0, plans 1.00 (position), 1.00 (position), 1.00 (position)
    captured #8 UNKNOWN  at 1.00× (position): IoU with the unzoomed track 1.00, same object yes, crop covers 100 % of it ; t 1433 ms box 158,158,177,208
crosswalk_close_call   noise8 frames 120 (results 119), attempts 5, captures 0, aborts {lost at the still=5}, aimed 5, re-plans 0, zooms 1.00, bridged 0, plans 1.00 (position), 1.00 (position), 1.00 (position), 1.00 (position), 1.00 (position)
crosswalk_close_call   drop10 frames 106 (results 104), attempts 4, captures 1, aborts {lost at the still=1, lost before zooming=1}, aimed 2, re-plans 0, zooms 1.00→1.20, bridged 1, plans 1.00 (position), 1.00 (position), 1.20 (position)
alewife_intersection   clean  frames 120 (results 117), attempts 5, captures 2, aborts {not seen while planning=2}, aimed 0, re-plans 0, zooms 1.00→1.95→1.00, bridged 2, plans 1.95 (position), 1.00 (size), 2.40 (optical max)
alewife_intersection   noise8 frames 120 (results 117), attempts 3, captures 1, aborts {not seen again after zooming=1, left the frame=1}, aimed 1, re-plans 0, zooms 1.00→2.40→1.00, bridged 2, plans 2.40 (optical max), 1.00 (size), 1.00 (position)
alewife_intersection   drop10 frames 106 (results 103), attempts 5, captures 2, aborts {lost at the still=2}, aimed 2, re-plans 2, zooms 1.00→1.35→1.00, bridged 2, plans 1.00 (position), 1.00 (position), 2.40 (optical max), 2.00 (position), 1.35 (position), 1.00 (size), 2.40 (optical max)
red_light_cyclist      clean  frames 120 (results 119), attempts 5, captures 3, aborts {not seen while planning=1, lost at the still=1}, aimed 3, re-plans 0, zooms 1.00, bridged 0, plans 1.00 (size), 1.00 (position), 1.00 (position), 1.00 (position)
red_light_cyclist      noise8 frames 120 (results 115), attempts 3, captures 1, aborts {not seen again after zooming=1, size changed after zooming=1}, aimed 1, re-plans 0, zooms 1.00→2.40→1.00→1.85→1.00, bridged 4, plans 2.40 (optical max), 1.00 (position), 1.85 (position)
red_light_cyclist      drop10 frames 106 (results 105), attempts 4, captures 4, aborts {}, aimed 3, re-plans 0, zooms 1.00, bridged 0, plans 1.00 (position), 1.00 (position), 1.00 (size), 1.00 (position)
appleton_mass_ave      clean  frames 120 (results 119), attempts 3, captures 0, aborts {lost at the still=1, not seen while planning=1}, aimed 1, re-plans 0, zooms 1.00, bridged 0, plans 1.00 (position)
appleton_mass_ave      noise8 frames 120 (results 119), attempts 1, captures 1, aborts {}, aimed 1, re-plans 0, zooms 1.00, bridged 0, plans 1.00 (position)
    captured #3 UNKNOWN  at 1.00× (position): IoU with the unzoomed track 1.00, same object yes, crop covers 100 % of it ; t 1967 ms box 292,80,298,100
appleton_mass_ave      drop10 frames 106 (results 105), attempts 2, captures 1, aborts {not seen while planning=1}, aimed 1, re-plans 0, zooms 1.00, bridged 0, plans 1.00 (position)
    captured #4 UNKNOWN  at 1.00× (position): IoU with the unzoomed track 1.00, same object yes, crop covers 100 % of it ; t 2165 ms box 275,119,278,126
all: 19 captures in 12 runs; same object 18; IoU median 1.00; crop covers ≥ 95 % in 14; zooms that reached the frames 6, captures after a zoom 1 (same object and IoU ≥ 0.5: 0)
```
Drawn on the clips' frames (not committed; public clips, `testdata/public/color`), the unknown captures are false
motion: the bike's own front wheel (crosswalk clean #8), a roadside pole's edge (appleton noise8 #3) and a house
edge beside it (appleton drop10 #4), both seen with the moving car's parallax. With the old priority (unknown not
last), 5 unknown captures: also the wheel again (crosswalk drop10) and an empty crosswalk stripe (red light drop10),
which took a car's turn there.

| Public-clip replay (12 runs) | Before the review | Unknown captured, old order | Unknown after labelled |
|---|---|---|---|
| Captures | 16 | 19 | 19 |
| Labelled (car / person / other) | 13 / 1 / 2 | 12 / 0 / 2 | 13 / 0 / 3 |
| Unknown | 0 | 5 | 3 |
| Unknown on a real moving object | – | 0 of 5 | 0 of 3 |

The crosswalk "person" of before was on the wrong object ("same object no", IoU 0.37 in the review pass of PHASE_6.md).

Dedup replay (`DedupReplayTest`), the Phase 7 assertions unchanged and passing:
```
crosswalk_close_call   without gallery: 11 captures of objects [null, null, null, null, null, null, null, null, null, null, null], re-entry duplicates 0, split-track repeats 0, aborts {left the frame=2, lost at the still=1}
crosswalk_close_call   with gallery:    7 captures of objects [null, null, null, null, null, null, null], re-entry duplicates 0, split-track repeats 0, unchecked 1, aborts {left the frame=2, not seen while planning=1}
alewife_intersection   without gallery: 10 captures of objects [null, 2, 15, 13, null, 13, 2, 2, 1, 1], re-entry duplicates 2, split-track repeats 2, aborts {}
alewife_intersection   with gallery:    5 captures of objects [null, 2, 15, 13, 2], re-entry duplicates 1, split-track repeats 0, unchecked 2, aborts {not seen while planning=1}
all: re-entry duplicates without gallery 2, with 1; split-track repeats without 2, with 0; distinct objects captured without 4, with 3
```
(crosswalk with gallery 5 → 7 captures: the two new ones, #8 and #48, are the bike's own front wheel when drawn on
the frames; identities there are null because the recorded detections do not cover them.)

`AutoCaptureTest.unknownMoverGoesAfterLabelledObjects` printed `labelled first: [PERSON, UNKNOWN]` (the unknown one
leaves the frame first and still goes second).

`UiSelfTestTest` (Robolectric, the merged manifest):
```
ui self-test: Result(settingsRoundTrip=true, settingsError=null, currentSettings=AppSettings(overlay=OverlayLayers(mask=true, flow=true, boxes=true, ids=true, vectors=true, predictions=true, distance=true), disabled=[], sensitivity=NORMAL, minObjectPx=64, maxZoom=null, saveFullStill=true, recaptureAfterMin=null, gpsInExif=false), captures=1, sidecarErrors=1, listMs=9.69E-4, thumbnailOk=true, galleryError=null, gpsRead=[-33.85678482055664, 151.21530151367188, 58.3], gpsMismatches=[], gpsError=null, requestedPermissions=[android.permission.CAMERA, android.permission.HIGH_SAMPLING_RATE_SENSORS, android.permission.ACCESS_FINE_LOCATION, android.permission.ACCESS_COARSE_LOCATION, com.motionscout.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION], networkPermissions=[], locationGranted=false, allPass=true)
```
Targeted runs while fixing: the 8 affected classes 59 tests, 0 failures; `UiSelfTestTest` 2 and `CaptureReplayTest`
1, 0 failures; `AutoCaptureTest` 18, `CaptureReplayTest`, `DedupReplayTest`, 0 failures.

- Full local run 2026-12-21 on version `0.9.1-phase9` (versionCode 20), `--rerun-tasks`,
  `MOTIONSCOUT_REQUIRE_GPU_TEST=1`: `./gradlew assembleDebug testDebugUnitTest lintDebug` BUILD SUCCESSFUL in
  15 m 41 s, **298 tests, 0 failures, 0 errors, 3 skipped** (the local-only private-clip tests) in 64 classes: the
  293 of v0.9.0 and 5 new (`UiSelfTestTest` 2, `AutoCaptureTest` +2, `SeenGalleryTest` +1).
- CI: run 50814506472 on `c0d213c` green (BUILD SUCCESSFUL in 18 m 42 s; **298 tests, 0 failures, 0 errors, 3
  skipped**, from the `unit-test-results` artifact). Python job green.
- `aapt2 dump permissions` on that APK: CAMERA, HIGH_SAMPLING_RATE_SENSORS, ACCESS_FINE_LOCATION,
  ACCESS_COARSE_LOCATION and androidx.core's DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION (no network permission).
- That run showed 1 Kotlin warning and 4 new lint warnings, all in `UiSelfTest` (an unused `runCatching`,
  `commit()`, two KTX helpers); fixed after it. The one left is lint's `ExifInterface` on the import: the
  platform's reader is deliberate, as in the Phase 6 self-test (D-049), so lint reports 12 (Phase 8's 11 + this).

## D-065 (0.9.13): the screens made for use
- `ScreensTest` (new, Robolectric with real drawing, 411×914 dp): on the camera screen no text or button lies on the picture, every tap target is
  ≥ 48 dp, all is on the screen; also at 360×720 dp with text 1.5 times as large; the technical view keeps its lines; each of the 14 tools and
  each button does its thing. The screens were written as pictures and looked at (frame: public clip arroyo_booths).
- `SurveyTextTest` (new): the status names what is broken first; the words for turning the phone agree with the arrow; labels stay inside the
  picture and off each other; "lowest contrast: screens 5.5, on black 11.7" (needed 4.5).
- `GalleryScreenTest`: newest first and by day; a photo opens with its sidecar's facts, close-up and whole picture; swipe; share hands over all
  three files; delete asks first, then removes all three and shows the next; several at once; one kind only; empty.
- `SettingsScreenTest`: every setting (with the technical view) is changed by a tap, stored, and shown again; reset asks, then puts all back.
- Local, version `0.9.13-phase9` (32): `assembleDebug lintDebug` and the app's UI, settings, perf and exposure tests: BUILD SUCCESSFUL in 2m 25s,
  52 tests, 0 failures; 0 Kotlin warnings; lint 11 (was 12: the app icon). CI:
  commit `0fa9499`, run [51245562842](https://github.com/MarcosER816/CamReader/actions/runs/51245562842) green ("BUILD SUCCESSFUL in 20m 44s",
  "TOTAL tests: 426").
- Not tested: the live camera screen itself (photos staying on after a visit to another screen, the last photo's picture), only its parts: U10.

## Device walkthrough
Pending (U1–U10, D-045).
