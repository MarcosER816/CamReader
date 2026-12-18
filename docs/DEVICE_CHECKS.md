# DEVICE CHECKS — Phase 0 (Camera Probe)

No code reading needed. Takes about 10 minutes.

## 1. Get the APK
1. On GitHub open **MarcosER816/CamReader → Actions → CI**, pick the newest green run on branch
   `claude/laughing-dirac-w066ex`.
2. Under **Artifacts** download **motionscout-debug-apk** (a .zip) and unzip it → `app-debug.apk`.
3. Copy it to the phone and open it with the file manager. Allow "install unknown apps" for the file manager if HyperOS
   asks. (If HyperOS blocks it, tell me exactly what the message says.)

## 2. Set up the scene
- Daylight or a bright room, pointed **out of a window or outdoors** at things **more than 3 m away** with some detail
  (buildings, trees). The telephoto often only engages with enough light and far enough focus.
- Hold the phone **still** in portrait (rest it on something). Don't cover any lens.

## 3. Run
1. Open **MotionScout** → **Grant camera permission**.
2. Tap **Run full probe**. It takes about 2 minutes:
   - ~45 s **zoom sweep**: the preview zooms all the way in, then back out. **Watch the preview** (questions below).
   - ~20 s physical-stream trials (the preview may freeze/go black — that's expected).
   - gyro 2 s, OpenCV a few seconds, LiteRT benchmark ~1 min (screen stays on the results).
3. Wait until the log's top line says **`done: all sections`**.
4. Tap **Export JSON** → the log shows `saved Download/MotionScout/motionscout_probe_<date>.json`.

## 4. What to send back
1. **The JSON file** from `Download/MotionScout/` (attach it in the chat — it is too long to paste comfortably;
   **Share JSON** opens the Android share sheet). If attaching is impossible, use **Copy JSON** and paste.
2. A **screenshot of the "Key findings" card**.
3. Answers:
   - **Q1** At the very start of the sweep, was the view clearly **wider** than the normal Camera app at 1×
     (i.e. the ultrawide)? yes / no / unsure
   - **Q2** Somewhere around **2.5×**, did the picture visibly **jump** (perspective, sharpness or colour change — the
     telephoto taking over)? yes / no / unsure. If yes, roughly which zoom value was the log showing at the time?
   - **Q3** Did the app crash, freeze, or show any **FAILED** line in the log? Copy the line if so.
   - **Q4** Settings → About phone: the exact **HyperOS version** and **Android version**.
