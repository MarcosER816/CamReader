# DEVICE CHECKS

Phase 0: complete (see [proof/PHASE_0.md](proof/PHASE_0.md)).

## Phase 1 — survey preview, HUD, clip recorder

**Install**
1. Download the artifact `motionscout-debug-apk` from CI run 50363447796
   (https://github.com/MarcosER816/CamReader/actions/runs/50363447796), unzip it and install `app-debug.apk` over the
   Phase 0 build.
2. Open MotionScout. It now starts on the **Survey** screen. Grant the camera permission.

**C1 — Preview at the survey zoom**
3. The preview is full-screen with no status or navigation bars (swipe from an edge to show them briefly) and 4:3,
   letterboxed. Compare it with the stock camera at 0.6×: is it the same wide view?
4. In the HUD: `zoom` ≈ 0.60 (req 0.6), `phys 3`, `analysis 640x480`.

**C2 — Analysis rate**
5. Point the phone at a scene and wait 30 s with the screen on. Note `fps camera` and `fps analysis` (target: analysis ≥ 25),
   plus `latency`, `handle` and `thermal`.

**C3 — 10 s clip (becomes test data)**
6. Go to a street or park with people and cars. Leave the preset button on **gray ½** (COMPACT). Tap **Rec 10s**.
   Hold the phone roughly still, or pan slowly, for the 10 s.
7. Wait for the log line `clip saved Download/MotionScout/clips/… N frames, D dropped, G gyro, K KiB`.
8. Tap **Share bundle** and get the `.zip` to me. Either attach it in this chat, or upload it on GitHub with
   *Add file → Upload files* into the folder `testdata/clips/` on branch `claude/laughing-dirac-w066ex`.
   The file stays on your phone under `Download/MotionScout/clips/` either way.

**C4 — Stats**
9. Tap **Export stats**. Open `Download/MotionScout/motionscout_phase1_<time>.json` and copy its contents.

**Paste back**
- The `clip saved …` line from step 7.
- The full stats JSON from step 9.
- Yes/no: is the preview the same wide view as the stock camera at 0.6×? Any stutter, freeze or error line in the HUD?
- The zip from step 8 (attached or uploaded).

### Phase 1 re-check (build 0.1.1-phase1, zoom fix D-030)
1. Install the new `app-debug.apk` (CI artifact `motionscout-debug-apk` from the latest green run on the branch).
2. Open MotionScout. The HUD should say `phys 3`, `zoom 0.60` and show no ⚠ line. Is the preview as wide as the stock camera at 0.6×?
3. Leave the app (Home button) for 5 s and come back. Within about a second the HUD should be back at `phys 3`;
   `zoom re-applied` goes up by 1.
4. Outdoors, with people and cars: **Rec 10s** (gray ½), then **Share bundle**.
5. **Export stats** and send the JSON. Pass: `physicalCameraFrames` is (almost) all "3"; frames on "2" only for the
   ~0.3 s after each reopen.

## Phase 2 — motion segmentation (build 0.2.0-phase2; also covers the Phase 1 re-check above)

**Install**
1. Install `app-debug.apk` from the CI artifact `motionscout-debug-apk` of the run named in `docs/proof/PHASE_2.md`.
2. Open MotionScout. The HUD has two new lines:
   `motion <fps> fps  skipped <n>  <HOMOGRAPHY|GYRO|NONE> <inliers>/<tracked>  blobs <n>` and
   `motion ms <total> (lk … dis … thr …)  thr <px> px`. **Overlay on/off** toggles the overlay:
   red tint = motion mask, cyan arrows = residual flow (×4), red box = confirmed moving object (with its flow ×8),
   yellow box = candidate not yet confirmed (fewer than 3 frames).
   Also check the Phase 1 items: `phys 3`, `zoom 0.60`, no ⚠ line.

**M1 — Handheld slow pan, static scene** (pass: few or no red boxes)
3. Indoors or outdoors with nothing moving. Hold the phone in your hand and pan slowly left and right for about 10 s, then up
   and down. Count roughly how often a red box appears, and note where it was if one does.

**M2 — Person walking across** (pass: one stable red box)
4. Hold the phone as still as you can. Have someone walk across the view, 3–10 m away, from one side to the other.
   Does one red box follow them most of the way? Does it keep the same box, or does it flicker or split?
5. Optional: the same while you pan slowly to follow them.

**M3 — Analysis rate** (pass: `motion` ≥ 20 fps)
6. During M1 and M2, read the `motion … fps` value, and `fps camera` / `fps analysis` (these should stay near 30).

**M4 — Export**
7. Tap **Export stats**. The file is now `Download/MotionScout/motionscout_report_<time>.json`. It contains the Phase 1 numbers
   plus `motion` (rate, skipped frames, ego-motion methods, blobs per frame, per-stage ms).
8. Optional, useful test data: **Rec 10s** (gray ½) outdoors with people or cars, then **Share bundle**.

**Paste back**
- The report JSON from step 7.
- M1: how often red boxes appeared during the pan (never / a few blips / often) and where.
- M2: yes/no, one stable red box on the walker? Any splitting or flicker?
- M3: the `motion` fps you saw.
- The Phase 1 re-check answer: is the preview as wide as the stock camera at 0.6×?
- Optional: the clip zip from step 8.
