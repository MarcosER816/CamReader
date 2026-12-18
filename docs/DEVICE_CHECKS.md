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
