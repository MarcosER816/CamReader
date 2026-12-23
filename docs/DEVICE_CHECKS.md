# DEVICE CHECKS

Phase 0: complete (see [proof/PHASE_0.md](proof/PHASE_0.md)).

## Deferred device checks (backlog, D-045)
On 2026-12-20 Mark asked to stop the device tests for now and keep building the next phases. The checks below are
**pending**; nothing in them has been run on the phone. Each phase stays AWAITING DEVICE VERIFICATION until they are.
When the testing restarts, install the **latest** build named in [STATUS.md](STATUS.md) (it contains every earlier
phase) and run the open checks in this order; each line points to the full steps further down.

| Phase | Build the checks were written for | Open checks | Steps |
|---|---|---|---|
| 1 | — | none (DONE) | — |
| 2 | 0.2.9-phase2 (D-043) | W1 steps shown, B1 walking false boxes, clip while walking (gray ¼), B2 box stays on a walker | "Phase 2 round 10" below |
| 3 | 0.3.0-phase3 (D-044) | D0 models on the GPU, D1 moving street objects labelled, D2 parked things not labelled, D3 sky label, D4 GPU vs CPU latency | "Phase 3" below |
| 4 | 0.4.0-phase4 (D-046) | T1 approaching / receding and τ, T2 same id after passing behind a tree or car, T3 tracker self-test on the phone; H1 a person who stops keeps the box and id, fewer noise boxes (0.9.3, D-055); H2 whole boxes, turning round, trailing (any build from 0.9.5); H3 rate and heat of the detector; H4 full-size detector and pole; H5 finding moving things; H6 who is who in colour; H7 a camera that does not move (0.9.12, D-064: also covers H1) | "Phase 4" below |
| 5 | 0.5.0-phase5 (D-048) | Z1 tape-measure table (adult at 5, 10, 20, 40 m; survey zoom and "Zoom 2.4×"), Z2 focus readings usable?, Z3 AF lands on the person, Z4 distance self-test on the phone | "Phase 5" below |
| 6 | 0.6.1-phase6 (D-049, review pass) | C1 person walking across at ~10 m: zoom, 3 crops, back to survey (a car if possible), C2 still delay, C3 crop on the object (not shifted), C4 id kept through the lens switch, C5 the camera after `Auto` (frame rate, preview), C6 capture self-test on the phone, C7 files in the gallery and the sidecar; C8 per-object shutter / ISO (0.9.2, D-054); C9 several objects: farthest from the centre first, each photographed once (0.9.4, D-056); C11 the others keep box and number through the zoom of a photo (0.9.14, D-066) | "Phase 6" below |
| 7 | 0.7.0-phase7 (D-050) | G1 a person walks out of view and back in → one photo, G2 two different people → two photos, G3 gallery self-test on the phone (embedder + database), G4 `New session` and `Re-capture` buttons, G5 the export's gallery block | "Phase 7" below |
| 8 | 0.8.0-phase8 (D-051) | P1 15-minute street soak (export JSON), P2 heat level in the HUD, P3 NPU in the probe, P4 Home / screen off / another camera app / permission, P5 export logs | "Phase 8" below |
| 9 | 0.9.1-phase9 (D-052, review D-053) | Walkthrough: U1 overlay layers, U2 settings survive a restart, U3 sensitivity while walking, U4 capture settings (class per region, size, zoom cap, full still), U5 GPS in EXIF, U6 gallery list / share / delete, U7 About, U8 UI self-test on the phone, U9 unknown movers captured (what do those photos show?); U10 the new screens (0.9.13, D-065) | "Phase 9" below |

Later phases add their row here as they are built. Older Phase 2 rounds (1–9) below are history: they were run (or
replaced) and their results are in [proof/PHASE_2.md](proof/PHASE_2.md).

## Where things are since 0.9.13 (D-065)
The checks below were written for the older screens. Everything they name still exists:

| In the checks | Now |
|---|---|
| HUD, HUD line, the overlay's mask, arrows, vectors, dots | `Tools` → **Technical view** on (it stays on until you switch it off) |
| `Auto off` / `Auto ON` | the big button `Start photos` / `Stop photos` |
| `Overlay on/off` | `Tools` → Boxes on the picture |
| `Detect on/off`, `Det GPU` / `Det NPU` / `Det CPU` | `Tools` → Detect; Runs on |
| `Rec 10s`, `gray ¼` / `gray ½`, `Share bundle` | `Tools` → Rec 10s, Clip size, Share bundle |
| `Zoom 2.4×`, `Back to survey` | `Tools` → Zoom 2.4×; the big button then says `End zoom test` |
| `New session`, `Re-capture`, `Export stats`, `Export logs`, `Probe`, `About` | `Tools`, same names |
| `Gallery` | `Photos` (bottom left) |
| `Settings` | the sliders, top right |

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

### Phase 2 round 10 (build 0.2.9-phase2: steps from the accelerometer, rotation from the gyro while walking, D-043)
Round 9 (0.2.8): B2 and B3 passed; B1 walking gave many false boxes; the clip was too big to send.
1. Install `app-debug.apk` from the CI artifact `motionscout-debug-apk` of the run named in `docs/proof/PHASE_2.md` (round 10).
2. **W1 — Steps:** on the screen there is a new line `walking:`. Stand still for 5 s: it must say `walking: no`. Walk:
   within about 2 s it must say `walking: yes (steps)`, and `parallax filter: ON (gyro)` most of the time.
3. **B1 — Walk:** walk for 20 s, phone in hand, as before. Red boxes on things that don't move: none, a few, or many?
4. **Export stats** right after the walk (before recording: recording a clip slows the analysis).
5. **Clip:** walk again and tap **Rec 10s** (the button now says `gray ¼`: a 320×240 clip of ≈ 13–15 MB), then
   **Share bundle**.
6. **B2 — re-check:** stand still and point at someone walking. Does the box still stay on them? (Nothing changes when
   standing, this checks it.)

**Paste back:** the JSON; W1: did it say `no` standing and `yes` walking?; B1 none/few/many; B2 yes/no; the clip.

### Phase 2 round 9 (build 0.2.8-phase2: review round, D-042; replaces round 8, which was not run)
1. Install `app-debug.apk` from the CI artifact `motionscout-debug-apk` of the run named in `docs/proof/PHASE_2.md` (round 9).
   Only confirmed (red) boxes are drawn.
2. **B1 — Walk:** walk for 20 s, phone in hand, the same way as last time. Red boxes on things that don't move: none, a
   few, or many?
3. **B2 — Stand and watch a mover:** stand still and point at someone walking, or a passing car, that stays in the
   picture. Does its box stay on it the whole time, with the same size, without blinking?
4. **B3 — Mover leaves:** let them walk out of the picture. Does the box go when they leave (not before, not much later)?
5. **Export stats** and send the JSON, and a 10 s clip of B1 (Rec 10s, then Share bundle).

**Paste back:** the JSON; B1 none/few/many; B2 yes/no (and what it did if no); B3 yes/no; the B1 clip.

### Phase 2 round 8 (build 0.2.7-phase2: boxes that stay, less tremor noise, D-041)
Round 7 (0.2.6) was run while walking: too much noise, boxes blinking and changing size. This round fixes that.
1. Install `app-debug.apk` from the CI artifact `motionscout-debug-apk` of the run named in `docs/proof/PHASE_2.md` (round 8).
   Yellow candidate boxes are gone on purpose: only confirmed (red) boxes are drawn.
2. **B1 — Walk:** walk for 20 s, phone in hand, the same way as last time. Count the red boxes on things that don't
   move: none, a few, or many?
3. **B2 — Stand and watch a mover:** stand still and point at someone walking or a passing car that stays in the picture.
   Does its box stay on it the whole time, with the same size, without blinking?
4. **B3 — Mover leaves:** let them walk out of the picture. Does the box go when they leave (not before, not much later)?
5. **Export stats** and send the JSON, and a 10 s clip of B1 (Rec 10s, then Share bundle).

**Paste back:** the JSON; B1 none/few/many; B2 yes/no (and what it did if no); B3 yes/no; the B1 clip.

### Phase 2 round 7 (build 0.2.6-phase2: parallax filter while travelling, D-040)
Round 6 (0.2.5) was run: GPU OK (`warp texture`), but too many boxes. This round adds the parallax filter.
1. Install `app-debug.apk` from the CI artifact `motionscout-debug-apk` of the run named in `docs/proof/PHASE_2.md` (round 7).
2. **P1 — Walk:** walk at normal pace for 20 s, phone held up, pointing where you walk, along a street or corridor with
   things at several distances. The HUD line `parallax filter:` should say `ON, heading x,y` most of the time, and a
   teal ring should sit roughly where you are heading. How many red boxes are on things that don't move?
3. **P2 — Stand:** stand still, phone in hand, same place. `parallax filter:` should say `off (not travelling)`. Is the
   number of false boxes the same as before?
4. **P3 — Walker while you walk:** someone crosses in front of you (5–10 m) while you walk. Do they get a box?
5. **Export stats** and send the JSON, and a 10 s clip of P1 (Rec 10s, then Share bundle).

**Paste back:** the JSON; P1 the `parallax filter` line, whether the ring is near your heading, and the false boxes; P2
the same line and false boxes; P3 yes/no; the P1 clip.

### Phase 2 round 6 (build 0.2.5-phase2: small objects at 1280×960 on the GPU, stable boxes, D-035–D-039)
Round 5 (0.2.4) was never run on the phone; this round replaces it.
1. Install `app-debug.apk` from the CI artifact `motionscout-debug-apk` of the run named in `docs/proof/PHASE_2.md`.
2. Overlay: the red tint now also marks what the new small-object detector found, and every confirmed object gets a red box
   (tiny ones a box of at least 36 screen px, so they stay visible). A **thin** red box is an object
   briefly lost and kept at its predicted place (up to 3 frames).
3. **S1 — Small or far movers:** hold the phone still, and point it where something small moves: a person 20–50 m away, a
   car far down a street, a bird, a ball. Does a box follow it?
4. **S2 — Walker again (old M2):** someone walks across at 3–10 m, then again far away (20 m or more). One box that stays
   with them, without flicker?
5. **S3 — Pan over a still scene (old M1):** slow handheld pan. How many false boxes, and where?
6. **G1 — GPU:** the HUD line `change stage:` should say `gpu: Adreno …, prep fused` (or `prep three_pass`) and then
   `warp texture` or `warp buffer`, whichever this phone ran faster. It says `starting` until the first frames are
   analysed. If it says `cpu`, or `(texture check failed)`, note the text.
   Then on the Probe screen tap only the button **gpu change**, then **Copy JSON** (it compares GPU and CPU on the phone
   and times both, each GPU pass separately, about 15 s; it also has `warpTimesMs` and `warpCheck`).
7. **S4 — Rate:** `motion … fps` in the HUD (target ≥ 20; it was 30 at 640×480; analysis is now 1280×960), and the `motion ms` line.
8. **Export stats** and send the JSON. Optional: a 10 s clip of S1 (Rec 10s, Share bundle; COMPACT clips are 640×480 gray).

**Paste back:** the JSON; S1 yes/no and what the object was; S2 yes/no, any flicker; S3 how many false boxes and where;
S4 the fps and the `motion ms` line; G1 the `change stage` line and the probe JSON after **gpu change**.

## Phase 3 — detection, classification, scene context (build 0.3.0-phase3, D-044; also runs Phase 2 round 10)
The motion part is the same as 0.2.9, so the Phase 2 round 10 checks (W1, B1, B2, clip, above) can be done with this build.
1. Install `app-debug.apk` from the CI artifact `motionscout-debug-apk` of the run named in `docs/proof/PHASE_3.md`.
2. **D0 — Start:** open the survey screen and wait 10 s (the models compile for the GPU once). The HUD line `detect:` must
   show `coco GPU … ms  open GPU … ms  scene GPU … ms`, and no `⚠ … GPU failed` line. Copy the line.
3. **D1 — Street, moving:** point at a street with people walking and cars driving by. Do the red boxes on moving people
   and cars carry the right label (`person`, `car`, …)? yes / mostly / no. A mover with no name says `unknown` (amber).
4. **D2 — Parked:** parked cars and people standing still: do any of them get a box with a label? none / some / many.
5. **D3 — Sky:** if a bird or a plane passes, does its box say `bird` or `airplane` with `· sky`? yes / no / nothing passed.
6. **D4 — Latency:** with `Det GPU`, wait 10 s and copy the `detect:` line. Tap `Det GPU` (it turns to `Det CPU`), wait 10 s
   (the models reload on the CPU) and copy the line again. Then **Export stats** (it holds both: `modelMs` "COCO GPU" and
   "COCO CPU"). Tap back to `Det GPU`.
7. Phase 2 round 10: W1, B1, export stats, clip, B2 as listed in round 10 above.

**Paste back:** both JSON files; the D0 line; D1 yes/mostly/no; D2 none/some/many; D3 yes/no/nothing; the two D4 lines;
W1, B1, B2 and the clip as in round 10.

## Phase 4 — tracking, 3D motion vector, prediction (build 0.4.0-phase4, D-046; also runs the Phase 2 and 3 checks)
The motion and detection parts are the same as 0.3.0, so the Phase 2 round 10 and Phase 3 checks (D0–D4) can be done
with this build. What is new on the screen: each moving thing has a box labelled `#id class`. `▲ 3.2s` means approaching,
with the time to contact τ. `▼` means receding. A red line from its centre shows where it will be in 0.5 s, and white dots show its
predicted path for the next second. A dashed box marked `(lost)` is a track that was not seen in this frame, drawn where
it should be, waiting up to 2 s to be found again. Two new HUD lines:
`tracks N (lost M)  refound R  new-near-lost S  x.xx ms`, and for the approaching track with the shortest τ:
`#id ▲ approaching  τ … s  ω …°/s`.
1. Install `app-debug.apk` from the CI artifact `motionscout-debug-apk` of the run named in `docs/proof/PHASE_4.md`.
2. **T1 — Approaching / receding:** put the phone still (on a wall, a car roof, or held steady) at about 1.5 m height,
   pointing along a path. Ask someone to walk **toward** the phone from about 15 m to 3 m.
   - Does their box show `▲` for most of the walk? yes / partly / no.
   - Does τ (on the box and on the HUD line) go **down** as they come closer? yes / no. Write down two τ values you saw.
   - Then they walk **away**: does the box show `▼`? yes / partly / no.
   - Someone walking **across** the view (left to right) should show neither ▲ nor ▼ most of the time: yes / no.
3. **T2 — Same id after hiding:** the same person walks across the view and passes behind a tree, a pole or a parked car
   (hidden for about 1 s), then comes out. Note the `#id` before and after. Same id? yes / no (give both numbers).
   Repeat 3 times. While they are hidden, a dashed `(lost)` box should move on behind the obstacle.
4. **Export stats** after T1 and T2. The JSON has a `tracking` block: births, refound, suspected switches per minute,
   radial counts and tracker time.
5. **T3 — Self-test on the phone (optional, 1 tap):** Probe → `tracker` → Save JSON. The `tracker` block must say
   `"allPass": true`; `ms` is how long the 18 scenarios × 5 seeds took on the phone.
6. Phase 2 round 10 and Phase 3 (D0–D4) as listed above.

**Paste back:** the stats JSON (and the probe JSON if you did T3); T1: ▲ yes/partly/no, τ going down yes/no with two
values, ▼ yes/partly/no, across neither yes/no; T2: same id yes/no for each of the 3 tries, with the numbers.

**H1 — Stopped person and noise (new in 0.9.3, D-055; any build from 0.9.3 on).** Mark's request: "It loses the object
or person when it stops moving … too much noise … it detects too much".
1. Phone held still (or resting on something), 3–10 m from a person. They walk across, **stop for 5 s**, then walk on.
   - While they stand, does their box stay on them (label ends in `(still)`)? yes / for a while (how many s) / no.
   - Same `#id` before and after the stop? yes / no (both numbers).
   - Repeat once with them facing the phone while they stand, once with them turning round.
2. Point the phone at a still scene (a room, a street with nothing moving) for 20 s, then walk slowly with it for 20 s.
   - Boxes that appear on nothing: none / a few / many (fewer than before?).
   - HUD track line: write down `unverified N` and `still N` at some moment.
3. Someone walks in from the side: how long before their box shows (instant / about half a second / longer)?
4. Probe → `tracker` → the `hold` block must say `"allPass": true` (part of T3).

**Paste back (H1):** stays on the stopped person yes / for a while / no (facing, turning); same id yes / no with the
numbers; noise boxes none / a few / many while still and while walking; the delay; the stats JSON.

**H2 — Whole box and turning round (new in 0.9.5, D-057).** `Detect` on.
1. Walk with the phone past people for ~20 s. Do the boxes cover whole people, or pieces (a foot, a bag)? Any stuck to
   walls or ground?
2. Someone walks into view, stops, and slowly turns round. Does the box stay on them the whole time, without blinking?
3. Someone walks fast across the picture. Does the box sit on them, or trail behind? By about how much?
4. Probe → tracker self-test → Save JSON: `follow.allPass` must be `true` (0.9.5–0.9.6: `detector.allPass`).

**Paste back (H2):** whole / pieces; stuck boxes yes / no; box stays while turning yes / no; trails yes / no; `allPass`.

**H3 — Following and noise with the new tracking (new in 0.9.7, D-059).** `Detect` on, `Det GPU`.
1. Walk with the phone for 30 s where people and parked cars are. Is each moving person boxed whole, with one number? Are
   parked cars, walls, ground, your own hand free of boxes? Roughly how many false boxes did you see?
2. Stand still and let people pass each other. Do they keep their numbers?
3. After 2 minutes copy the HUD lines with the motion frames per second, `tracks` (its `looks` twice, 10 s apart: how often
   the detector answered), `detect:` (ms) and the level (FULL / REDUCED / …).
   Does the phone get hot?

**Paste back (H3):** whole + one number yes / mostly / no; false boxes: about how many; numbers kept when passing yes / no;
the HUD lines; hot yes / no.

**H4 — Tiny people and things that hide them (new in 0.9.9, D-061).** `Detect` on, `Det GPU`.
1. After a minute outdoors look at the HUD's `detect:` line: how many ms does `full size` take? (My estimate is 60–70 ms; over
   95 ms it pauses by itself; the export's `fullRes` says why.) Is the phone hot after 5 minutes?
2. People far away (across a square, 50 m or more): do they get boxes once they walk?
3. Stand so that a post, a tree or a door frame is in the middle of the picture. Somebody walks behind it: the same number on
   the other side? Do boxes stick to the post?
4. People who only stand: no box, and no photo?

**Paste back (H4):** full-size ms, on / paused; far walkers boxed yes / some / no; same number behind the post: how many of
how many; boxes on the post yes / no; standing people boxed yes / no.

**H5 — Finding moving things (new in 0.9.10, D-062).** `Detect` on, `Det GPU`.
1. Walk for 20 s behind somebody at their own speed. Do they get a box within about a second, and keep it?
2. Stand still while people and cars pass. Count ten that move: how many get a box at some time?
3. Somebody with a box leaves the picture or goes behind a wall: does the box go at once, or stay on the empty place?
4. Probe → Save JSON after a minute: `unanswered` must be `0`.

**Paste back (H5):** boxed while walking behind them yes / late / no; how many of ten; empty boxes yes / no; `unanswered`.

**H6 — Who is who, in colour (new in 0.9.11, D-063).** `Detect` on, `Det GPU`.
1. Two or three people in different clothes walk past each other a few times, and behind a post or a car. How often does a number go to
   somebody else, or change?
2. The same person: let the app zoom in for the photo and back. The same number afterwards?

**Paste back (H6):** changes of number: how many in how many crossings; same number after the zoom yes / no.

**H7 — A camera that does not move (new in 0.9.12, D-064).** Lean the phone against something, upright, so that it does not move. `Detect` on, `Det GPU`.
1. Let people walk past for a minute. Does everybody who moves get a box within a second, and keep it, with the same number?
2. Somebody walks in, stops for ten seconds and goes on. Does the box stay the whole time?
3. Two people cross a few times. How many times does a number change?
4. Parked cars, chairs, people who sat there from the start: no box?
5. HUD, line with the times of the models: what does it say after `who` (ms)?
6. The same as 1 for half a minute with the phone in your hand, held as still as you can.

**Paste back (H7):** box kept yes / no; stopped person kept yes / no; changes of number in how many crossings; boxes on things that stand yes / no;
`who` ms; in the hand: as good yes / no.

## Phase 5 — distance with uncertainty (build 0.5.0-phase5, D-048; also runs the Phase 2–4 checks)
What is new on the screen: a box with a known class (person, car, bus, truck) gets its distance after the label, for
example `#3 person 12.4±0.9m` (straight-line distance from the phone and 1 σ). Two HUD lines:
`distance: lens L f N px (calibrated|nominal)  #id R ± σ m (size+focus)`, and while zoomed `focus: …` (what AF did,
or why there is no focus distance). A new button `Zoom 2.4×` jumps to the telephoto (the optical maximum from the probe)
and puts autofocus on the track nearest the centre every 2 s; `Back to survey` returns to 0.6×. The ultrawide (survey)
is fixed-focus, so focus readings exist only while zoomed.
1. Install `app-debug.apk` from the CI artifact `motionscout-debug-apk` of the run named in `docs/proof/PHASE_5.md`.
2. **Z1 — Tape measure** (MASTER_PROMPT: target ±25 % for 5–20 m). Outdoors, the phone held still at chest height.
   An adult stands still, facing the phone, fully in the picture (head and feet), at **5 m, 10 m, 20 m** and, if
   possible, **40 m**, measured with a tape measure from the phone. At each distance:
   - wait until their box shows `person` and a distance; write down the distance ± σ at the survey zoom (0.6×);
   - tap `Zoom 2.4×`, keep them in the middle, wait about 3 s, and write down the distance again (after zoom). Note
     whether the HUD's `focus:` line says `AF locked on #id`;
   - tap `Back to survey`.
   Also write down the person's real height (it moves every reading the same way: a 1.90 m person reads about 11 %
   near).
   Two extra readings at 10 m, survey zoom (the app corrects both from gravity):
   - the phone tilted down about 20° (the person still in the picture, low in it);
   - the phone held sideways (landscape).
3. **Z2 — Focus readings:** while zoomed, does the `focus:` line ever say `AF locked`? Does the distance line then show
   `(size+focus)`? At which distances? (On the tele the focus can only help up to about 30 m.)
4. **Z3 — AF on the person:** while zoomed at 5 m, does the picture visibly focus on the person (the background
   blurs)? yes / no. If it focuses somewhere else, say where.
5. **Export stats** after Z1–Z3. The JSON has `distance` (size measurements, focus outcomes with their reasons, shown
   distances and σ), `distanceTracks` (each track's distance with this frame's measurements) and `distanceFocal` (the
   focal length per lens and zoom).
6. **Z4 — Self-test on the phone (optional, 1 tap):** Probe → `distance` → Save JSON. The `distance` block must say
   `"allPass": true`.
7. Phases 2–4 checks as listed above.

**Paste back:** this table, filled in (and the stats JSON, and the probe JSON if you did Z4):

| True distance (tape) | App at survey 0.6× (m ± σ) | App after Zoom 2.4× (m ± σ) | `focus:` line while zoomed | Lens shown |
|---|---|---|---|---|
| 5 m | | | | |
| 10 m | | | | |
| 20 m | | | | |
| 40 m (if possible) | | | | |
| 10 m, phone tilted down ~20° | | — | — | |
| 10 m, phone sideways | | — | — | |

Plus: the person's height; Z2 focus usable yes / no (at which distances); Z3 AF on the person yes / no.

## Phase 6 — auto-zoom and capture (build 0.6.1-phase6, the review-pass build, D-049; also runs the Phase 2–5 checks)
What is new on the screen:
- **`Auto off` / `Auto ON`** turns auto-capture on (off by default). It takes over the zoom: turning it on cancels the
  `Zoom 2.4×` test, and the camera restarts once, because the still stream is added.
- **HUD line** `capture: STATE #id → z×  captured N  still WxH  (note)`:
  - STATE is SURVEY, CANDIDATE, ZOOMING, CAPTURING or COOLDOWN;
  - the note says what happened, for example `zoom 2.40× (optical max)`, `captured #3`, `abort #3: not seen again after
    zooming`.
- **After each photo,** `saved <name> d±σ m N ms`.
- **Overlay:** the target's box is green, captured ids get a ✓, and a yellow arrow points towards an object too far
  off-centre to zoom on (it is then photographed at the survey zoom).
- **Photos** go to `Pictures/MotionScout/`: the crop `<date>_<time>_<class>_<id>.jpg` and the full still `…_full.jpg`.
  The JSON with the details is in `Download/MotionScout/captures/`.

1. Install `app-debug.apk` from the CI artifact `motionscout-debug-apk` of the run named in `docs/proof/PHASE_6.md`.
2. **C1 — Person walking across at ~10 m** (MASTER_PROMPT Phase 6). Outdoors, the phone held still (a tripod or
   leaning on something helps), survey zoom. Tap `Auto off` so it reads `Auto ON`. A person walks across the view at
   about 10 m (tape or paces), from one side to the other. Watch the HUD. Write down:
   - the states it goes through;
   - the zoom it used (`→ z×`);
   - whether it went back to survey (0.6×) afterwards.

   Repeat 3 times (3 crops). A car passing by if possible.
3. **C2 — Still delay:** after C1, Export stats. The JSON's `capture.stillDelayMedianMs` is the time from asking for the
   still to its exposure (the app assumes 150 ms). Write down the number.
4. **C3 — The crop on the object:** open the 3 crops in the gallery. For each: is the whole person (head to feet) in
   the crop? Is the person centred, or shifted to one side (which side)? Compare with the `_full.jpg` of the same name.
5. **C4 — Through the lens switch:** while zooming, does the box keep its number (the same `#id` before and after the
   zoom)?
   - The export's `tracksBridged` counts the times the tracks were carried across a lens switch or a zoom step (the
     review pass handles both the same way).
   - `capture.lensFallbacks` counts the times the zoom landed on another lens than expected.
   - `capture.aborts` lists why attempts stopped. On the public-clip replay most zoomed attempts stopped with
     `not seen again after zooming`, `lost mid-zoom` or `size changed after zooming`. Write down what the phone
     shows.
6. **C5 — The camera after `Auto`:** with `Auto ON`, does the preview still run smoothly, and does the HUD's frame rate
   stay about the same as with `Auto off`? Write down both FPS readings. Does the HUD show `still 4096x3072` (or which
   size)?
7. **C6 — Self-test on the phone (1 tap):** Probe → `capture` → Save JSON. The `capture` block must say
   `"allPass": true`. It writes a small JPEG with the app's EXIF, reads it back with Android's own ExifInterface, and
   decodes a region of it.
8. **C7 — Files:** in the phone's Gallery or Files app:
   - Do the photos show upright?
   - Does the photo's info (details) show the date, the zoom and the focal length?
   - Is there a JSON per photo in `Download/MotionScout/captures/`?
9. **C8 — Shutter and ISO for each object (new in 0.9.2, D-054).** Settings → Photos → "Shutter and ISO for each
   object" is on (default). With `Auto ON`, let a few things that move fast (a cyclist, a car, a running person, a
   bird) get photographed; in dull light if possible (late afternoon), where the camera's own shutter is long.
   - While it captures, the HUD capture note shows the settings it chose, for example `#12 1/500 s ISO 800 (manual)`,
     or `(auto)` when nothing needed changing.
   - Open 3 of those photos: is the object sharp (or less smeared than earlier photos), and how noisy (grainy) are
     they: fine / grainy / too grainy?
   - In the phone's Gallery → Details: are the exposure time and ISO shown?
   - In each photo's JSON (`Download/MotionScout/captures/`): `exposurePlan.exposureNs` and `iso` (what was asked),
     `stillExposureMs` and `stillIso` (what the camera wrote into the photo). Do they match (shutter within ~15 %)? If
     the still shows the camera's own longer shutter instead, the settings did not reach the photo.
   - Probe → `capture` → Save JSON: `exposureLimits`, `aePriorityModes`, `samplePlan` (what the phone allows), and
     `allPass`.
   - For comparison: switch the setting off and let a similar object pass. Sharper with it on?
10. **C9 — Each object once; about to leave first, then farthest from the centre (0.9.6, D-058; order of 0.9.4 before).** `Auto` on. Ask 2–3 people to walk
    into view at about the same time: one near the edge of the picture, one near the middle, and to stop for a few
    seconds before walking out.
    - Which one was photographed first? (Mark's rule: someone about to walk out first, else the one farthest from the
      centre.) Let one person hurry out through the middle: were they photographed in time?
    - Was each person photographed exactly once (Gallery)? Count the photos per person.
    - Was a person who had stopped photographed too? yes / no.
11. **C10 — How the photos come out (new in 0.9.7, D-060).** `Auto` on.
    - Two or three people walk in at the sides: does each get a photo within a second or two?
    - One person alone walks across: is the photo sharp? (Up to 3 stills are taken, the sharpest is kept: `shot` and
      `sharpness` in the JSON file next to the photo in Download/MotionScout/captures.)
    - Someone rides or pushes a bicycle: one photo, with both in it?
    - Is the whole person in the crop, not cut off or shifted?
12. **C11 — The others keep their boxes (0.9.14, D-066).** Somewhere with 3 or more people walking, `Start photos`, hold the phone still. When it zooms in on one:
    (a) do arrows with names stand at the picture's edge, pointing to where the others are? (b) When it zooms back, does each of the others have a box at
    once, with the **same number** as before? (c) The same with cars. **Paste back (C11):** (a) yes / no, (b) how many of about 10 zooms
    somebody lost box or number, (c) the same; and roughly how long the picture freezes when the lens changes.
13. Phases 2–5 checks as listed above.

**Paste back:** this table, filled in (and the stats JSON, and the probe JSON if you did C6), and for C9: who went first,
photos per person, the stopped person photographed yes / no;
for C10: everyone got one yes / no, sharp yes / no, bicycle with its rider yes / no, whole person yes / no:

| Run | What walked by | States seen | Zoom used | Back to survey? | Whole object in the crop? | Centred / shifted (side) |
|---|---|---|---|---|---|---|
| 1 | person, ~10 m | | | | | |
| 2 | person, ~10 m | | | | | |
| 3 | person, ~10 m | | | | | |
| 4 (if possible) | car | | | | | |

Plus:
- C2 `stillDelayMedianMs`;
- C4 same id through the zoom yes / no, `tracksBridged`, `lensFallbacks`, `capture.aborts`;
- C5 FPS with `Auto off` / `Auto ON`, and the still size;
- C7 upright yes / no, details shown yes / no, sidecar present yes / no;
- C8 (0.9.2): the HUD notes seen; sharp / less smeared yes / no; noise fine / grainy / too grainy; exposure and ISO in
  Details yes / no; `exposurePlan.exposureNs` vs `stillExposureMs` (and `iso` vs `stillIso`) for 2 photos; with the
  setting off, sharper or not; the probe's `capture` block.

## Phase 7 — never check the same object twice (build 0.7.0-phase7, D-050; also runs the Phase 2–6 checks)
What is new on the screen:
- **HUD line** `gallery: N seen  checks C  matched M  skipped S  re-capture off  embed X ms`:
  - N is the number of objects captured in this session;
  - C is how many new tracks were compared with them;
  - M is how many of those were found to be an object captured before;
  - S is how many times auto-capture passed over such a track.
- **`New session`** forgets every captured object (the next one of them may be captured again).
- **`Re-capture off`** cycles through 1, 5, 15 and 60 min, then off: an object captured more than that long ago may be
  captured again. Both settings stay after the app is closed.

1. Install the build named in [STATUS.md](STATUS.md) (0.7.0-phase7 or later).
2. **G1 — Out and back in** (MASTER_PROMPT Phase 7). Phone held still (tripod or leaning), survey zoom, `Auto ON`,
   tap `New session` first.
   - A person walks across the view and out of it, waits about 5 s, and walks back in through the same side.
   - Count the new photos in `Pictures/MotionScout/` (crops, not `_full`). Expected: **one**.
   - Write down the HUD's `matched` and `skipped` after the return.
   - Repeat twice.
3. **G2 — Two different people:** `New session`. Two people walk across one after the other (different clothes if
   possible). Expected: **two** photos. Then two people dressed alike, if you can: write down what happens (the
   embedder is not trained on people, D-050).
4. **G3 — Self-test on the phone (1 tap):** Probe → `gallery` → Save JSON. The `gallery` block must say
   `"allPass": true`. It writes and reads a row of the database and embeds the bundled sample. `embedCosine` (≥ 0.99)
   is its agreement with the computer's result. Write down `embedMs`, the phone's time for one crop.
5. **G4 — Buttons:**
   - Tap `Re-capture off` until it reads `Re-capture 1 min`, close the app, open it again: does it still read
     `Re-capture 1 min`?
   - With 1 min: does the same person, coming back after more than 1 minute, get a second photo?
   - Set it back to `Re-capture off`.
6. **G5 — Export:** Export stats. Write down from the JSON:
   - `gallery.entries`, `checks`, `matched`, `refused`, `skippedCaptured`, `embedMsMedian`, `lastError`;
   - `galleryEmbedder` (expected `CPU`) and `galleryBusyFrames`;
   - `capture.dedupUnchecked` (captures that went on after a 1 s wait without the check).
7. Phases 2–6 checks as listed above.

**Paste back:** this table, filled in (and the stats JSON, and the probe JSON if you did G3):

| Run | Who walked | Photos taken | Expected | HUD matched / skipped |
|---|---|---|---|---|
| G1 #1 | one person, out and back | | 1 | |
| G1 #2 | one person, out and back | | 1 | |
| G2 | two different people | | 2 | |
| G2 (optional) | two people dressed alike | | 2 | |

Plus:
- G3 `allPass`, `embedCosine`, `embedMs`;
- G4 setting kept after restart yes / no; second photo after 1 min yes / no;
- G5 the numbers listed.

## Phase 8 — performance, heat and robustness (build 0.8.0-phase8, D-051; also runs the Phase 2–7 checks)
What is new on the screen:
- **HUD line** `perf FULL  storage OK 92 GB free`. When the phone is hot or slow, FULL becomes REDUCED, LOW or
  MINIMAL with the reason, for example `perf LOW (heat: status 3)` or `perf REDUCED (slow: 17.2 fps)`. At those
  levels detection, the scene and open-vocabulary models, the small-object stage and the appearance crops run less
  often; motion and tracking never slow down. When another app holds the camera, the line ends with
  `⚠ camera: another app is using the camera: waiting for it`.
- **`Export logs`** saves the app's log to `Download/MotionScout/logs/`.
- **`Det GPU` → `Det NPU` → `Det CPU`:** `Det NPU` tries the phone's NPU first, then the GPU, then the CPU.

1. Install the build named in [STATUS.md](STATUS.md) (0.8.0-phase8 or later).
2. **P1 — 15-minute soak** (MASTER_PROMPT Phase 8). Outdoors on a street, the phone on something steady or in your
   hand, `Detect on`, `Auto ON`, `Det GPU`.
   - Run 15 minutes or more without touching the app (the screen stays on).
   - Then `Export stats` and `Export logs`.
   - Write down: did it crash or freeze? How hot did the phone feel (cool / warm / hot)? The `perf` level the HUD
     showed at the end.
   - The stats JSON's `perf.soak` has the rows (FPS, ms, detection Hz, heat, memory, captures over time). That JSON
     is what goes into PHASE_8.md.
3. **P2 — Heat:** during P1, did the `perf` level change? If it did, at which minute and to which level (the
   export's `perf.policy.changes` has the times too)? Did the boxes still follow the moving objects at that level?
4. **P3 — NPU (1 tap):** Probe → `litert` → Save JSON. In `liteRt.npu`, write down `deviceSupported`,
   `libraryReady` and `accelerators`. Then look at the runs with `"accelerator": "NPU"`: `ok`, `error`,
   `medianRunMs` and `matchesExpected`, against the same model's GPU run. Then on the survey screen tap `Det GPU`
   once (it reads `Det NPU`) and `Export stats`: `detection.backends` says what each model really runs on.
   **If the app closes during the `litert` step or after `Det NPU`:** open it again and tap `Export logs`. The last
   `PROBE` or `DETECT` lines say which model it was compiling on the NPU, and the earlier `PROBE` lines hold the GPU
   and CPU results. Then leave `Det GPU` on.
5. **P4 — Lifecycle:**
   - (a) Press Home for 10 s, then come back. Does the preview come back at 0.6×?
   - (b) Turn the screen off for 10 s, then back on and unlock. Same question.
   - (c) With MotionScout open, open the phone's own Camera app, then switch back to MotionScout. Does the HUD show
     `⚠ camera: …` while the other app has the camera, and does MotionScout recover afterwards?
   - (d) Settings → Apps → MotionScout → Permissions → Camera → Don't allow, then open MotionScout. Does it ask for
     the camera again? Allow it again.
6. **P5 — Logs:** `Export logs`. Open the text file: does it list `foreground` / `background`, the camera states from
   P4 and the `perf` changes?
7. Phases 2–7 checks as listed above.

**Paste back:** the stats JSON from P1 (it holds `perf`), the log file from P5, the probe JSON from P3, and:

| Check | Result |
|---|---|
| P1 crash or freeze? / phone feel / final level | |
| P2 level changes (minute → level) | |
| P3 NPU: deviceSupported / libraryReady / NPU runs ok? / NPU vs GPU ms / matchesExpected | |
| P4 (a) Home / (b) screen off / (c) other camera app / (d) permission | |
| P5 log shows the events? | |

## Phase 9 — UI, settings, gallery (build 0.9.1-phase9, D-052 and the review D-053; also runs the Phase 2–8 checks)
What is new on the screen: the survey screen has **`Settings`**, **`Gallery`** and **`About`** buttons. A new HUD
line shows the settings in force: `settings: sensitivity normal  min 0 px  zoom cap optical  full still on  gps off`.
Settings take effect when you come back to the survey screen (the camera restarts then).

1. Install the build named in [STATUS.md](STATUS.md) (0.9.1-phase9 or later).
2. **U1 — Overlay layers.** Settings → Overlay, switch off one layer at a time and go back to Survey with something
   moving in view: Motion mask (red tint), Flow arrows (cyan), Boxes, IDs and classes, Velocity vectors (red line
   from the centre), Predicted paths (white dots), Distance. Does exactly that part disappear each time, and the
   rest stay? Switch them all on again.
3. **U2 — Settings survive a restart.** Change three settings (for example Sensitivity Low, Smallest object 16 px,
   Highest zoom 1.5×). Close MotionScout from the recent-apps screen, open it again, open Settings: are the three
   still set? Does the HUD `settings:` line show them?
4. **U3 — Sensitivity while walking.** Walk the same 20 m as in the Phase 2 B1 check, once at Normal and once at
   Low. About how many false boxes appear on still things each time (none / few / many)? Do real moving people and
   cars still get a box at Low?
5. **U4 — Capture settings** (outdoors, `Detect on`, `Auto ON`):
   - (a) Settings → Ground: untick **person**. Does a person walking past get no zoom and no photo, while a car
     still does? Tick it again.
   - (b) Highest zoom **1.5×**: during a capture, does the HUD `zoom` stay at or below 1.50?
   - (c) Save the full still **off**: does a new capture save only `<name>.jpg` and its `.json` (no `_full.jpg`)?
   - (d) Smallest object **64 px**: are far-away people (small boxes) left alone?
6. **U5 — GPS in EXIF.** Settings → GPS position in EXIF → on. Does Android ask for the location permission (choose
   "While using the app")? Outdoors, make a capture, then open that photo in the phone's own Gallery app → Details:
   does it show the place? Then switch GPS off, make another capture: no place in its details?
7. **U6 — Gallery.** `Gallery`: are your captures listed newest first, with a picture, `class #id`, distance, zoom
   and time? Tap one: are its files listed? **Share** → is the share sheet shown with the photos and the `.json`?
   (Close it without sending if you like.) **Delete** one you don't need → it asks first, then it is gone from the
   list and from the phone's Gallery app.
   **U10 — The new screens (0.9.13, D-065).** (a) Camera screen: is the whole picture free, and is the line on top right about what happens?
   (b) `Start photos`, let two people walk by: does the small photo bottom left change, and are photos still on after you looked at `Photos`
   and came back? (c) `Photos`: open one, swipe, pinch, double-tap, `Whole picture`. Smooth? (d) Can you read everything outdoors?
   **Paste back (U10):** what you had to search for; anything cut off or hard to read; (b) and (c) yes / no.
8. **U7 — About.** Does it show the installed version (`0.9.2-phase9` or later), the libraries and the five model files with their licences?
9. **U8 — UI self-test.** `Probe` → run the **ui** section → export. Is `ui.allPass` true? If not, paste the `ui`
   block (it lists what failed: settings, gallery, GPS or a network permission).
10. **U9 — Unknown movers (new in 0.9.1, D-053).** Auto-capture now also takes moving things no detector names
    (label `unknown`), after any labelled object waiting. Outdoors with `Auto ON` for a few minutes, open `Gallery`:
    how many `unknown` photos, and what do they show (a real moving thing the models don't know, or leaves, shadows,
    reflections, nothing)? If they are mostly junk, Settings → untick **unknown** in that region and say so.
11. Phases 2–8 checks as listed above.

**Paste back:**

| Check | Result |
|---|---|
| U1 each layer switches off alone? (which not) | |
| U2 settings after the restart / HUD line | |
| U3 false boxes walking: Normal / Low; moving things still boxed at Low? | |
| U4 (a) person off / (b) zoom ≤ 1.5 / (c) no full still / (d) small ones left alone | |
| U5 permission asked? / place in the photo / none when off | |
| U6 list + pictures / share sheet / delete | |
| U7 About correct? | |
| U8 `ui.allPass` (or the `ui` block) | |
| U9 unknown photos: how many / what they show | |

