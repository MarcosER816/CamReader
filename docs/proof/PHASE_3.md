# PHASE 3 proof — Detection, classification & scene context

Status: **AWAITING DEVICE VERIFICATION** (automated proof complete; device checks D0–D4 in
[DEVICE_CHECKS.md](../DEVICE_CHECKS.md) are Mark's). Started before Phase 2 was DONE, at Mark's request (D-044).

- Code: commit `06d2173`, version `0.3.0-phase3`.
- CI: run [50550052549](https://github.com/MarcosER816/CamReader/actions/runs/50550052549) **green, both jobs**: Android "BUILD SUCCESSFUL in 11m 27s", **155 tests,
  0 failures, 2 skipped**; the Python validation printed the same report as the local run ("OK: 4 models; 5 coco8 images;
  coco128 easy samples of 11 classes; 8 scene regions checked; goldens in sync"), and the replay test's printout on CI is
  identical to the local one. APK artifact `motionscout-debug-apk`; the model check's JSON is the artifact
  `model-validation-report`.
- Local run 2026-12-19: `./gradlew assembleDebug testDebugUnitTest lintDebug --rerun-tasks` BUILD SUCCESSFUL in 16 m 5 s;
  **155 tests, 0 failures, 0 errors, 2 skipped** (the local-only private clip tests); lint 0 errors, 10 warnings (as
  before). The Kotlin compiler reports 15 "unused return value of runCatching" warnings, 7 of them in new code, the same
  pattern as the existing code.
- Design, numbers and limitations: D-044.

## What was built (`app/src/main/java/com/motionscout/detect/`)
| Task | Where |
|---|---|
| 1. LiteRT on the GPU with LiteRT's own CPU fallback off, per-model CPU fallback by the app, HUD shows which ran and its median ms; GPU/CPU switch (`Det GPU`). Letterbox preprocessing; NMS-free decoding, format verified by golden tensors | `LiteRtRunner`, `DetectPreprocess`, `DetectView`, `core/Yolo.decode`, `DetectionPipeline.decode`, `ui/SurveyScreen` |
| 2. Detection every 3 frames, at once for a new blob; 320 px crops (×2) around small new blobs and unlabelled small tracks | `DetectScheduler` |
| 3. Open vocabulary (YOLOE-26n: drone, helicopter, fish, trailer, floating plant); words in one file | `models/vocabulary.json`, `DetectModel.OPEN_VOCAB` |
| 4. Scene context at 2 Hz: sky / water / ground / object / other at 40×40; region per blob; re-weighting; region taxonomy | `scene_regions.tflite` (`models/export_models.py`), `SceneMap`, `Taxonomy.project` |
| 5. Fusion: detections count only on motion blobs; unknown after K = 12 frames without a match | `ClassFusion` |
| 6. Raw classes → app taxonomy, incl. animal (other_animal) and other | `Taxonomy` |
| Overlay labels (amber "unknown", "· sky", "· water"), HUD lines, `detection` block in **Export stats**, probe times the scene model | `ui/MotionOverlay`, `camera/SurveySession`, `probe/LiteRtProbe` |
| Offline replay: shipped models' outputs on every frame of the public colour clips, replayed through motion + detection | `models/detect_clips.py`, `DetectionReplayTest` |

## Automated proof

### Python CI: the shipped `.tflite` files on labelled pictures (`models/validate_models.py`)
Same preprocessing as the app (cv2 4.13 INTER_LINEAR letterbox, verified below). All Phase 0 checks still pass.

**COCO detector, Ultralytics coco128 (pinned SHA-256), hit = same class, IoU ≥ 0.5, score ≥ 0.25.** Fails if a core class is
missed on its easy sample (its largest instance not cut by the picture's edge). coco128 is COCO train2017, which the
model was trained on: these rates are an upper bound and a check of the shipped file, not an accuracy figure.

| Class | `yolo26n.tflite` (app, GPU and CPU) hits | small / medium / large | easy sample: score |
|---|---|---|---|
| person | 161/254 (0.63) | 27/87, 55/82, 79/85 | 000000000395: 0.95 |
| car | 7/46 (0.15) | 2/40, 3/4, 2/2 | 000000000064: 0.53 |
| bicycle | 1/6 (0.17) | 0/4, 0/1, 1/1 | 000000000074: 0.94 |
| motorcycle | 4/5 (0.80) | –, –, 4/5 | 000000000073: 0.85 |
| bus | 5/7 (0.71) | 0/2, –, 5/5 | 000000000532: 0.94 |
| truck | 3/12 (0.25) | 0/6, 1/4, 2/2 | 000000000257: 0.31 (a food truck; the model says bus 0.52) |
| dog | 8/9 (0.89) | 0/1, 1/1, 7/7 | 000000000042: 0.76 |
| cat | 4/4 (1.00) | –, –, 4/4 | 000000000443: 0.67 |
| bird | 16/16 (1.00) | 8/8, –, 8/8 | 000000000143: 0.67 |
| airplane | 5/6 (0.83) | –, 1/1, 4/5 | 000000000081: 0.91 |
| boat | 2/6 (0.33) | 0/1, 0/3, 2/2 | 000000000404: 0.64 |

`yolo26n_w8a32.tflite` (int8 weights, not used by the app since D-044, reported only): person 157, car 6, dog 7, bird
15, motorcycle 5, airplane 6, boat 1; **misses the easy boat** (0.64 → 0.13), which is why the CPU fallback runs the full model.

**Open vocabulary, `testdata/labeled` (13 CC0 / PD / CC BY / CC BY-SA pictures, image-level labels), score ≥ 0.25 —
reported, not failed** (Mark: don't block on drone/fish accuracy):

| Class | Found | Notes |
|---|---|---|
| helicopter | 2 of 4 (0.54, 0.27) | the COCO model calls three of them airplane (0.83–0.92) |
| helicopter, tiny | 0 of 1 (0.19) | |
| drone | 0 of 1 | open vocabulary says helicopter 0.22; COCO airplane 0.51 |
| drone, tiny | 1 of 1 (0.49) | |
| fish (underwater) | 6 of 6 (0.39–0.81) | the COCO model says bird, bear, broccoli |

On coco128 (no drones, helicopters or fish), the open-vocabulary model made 9 detections ≥ 0.25: helicopter on 3
airplanes (up to 0.61), fish 3 (one on a frisbee), floating plant 3 (2 on potted plants). So it is not weighted above COCO.

**Scene regions** (the app's rule: windows around and under the object must agree; cases chosen by viewing the
pictures): airliner in the sky → sky; birds in the sky → sky; boats on a lake → water; two buses, a car, a bicycle →
ground; airliner on the apron → unsure (wanted ground; unsure changes nothing). 7 of 8 right, none wrong (CI needs ≥ 6
and no wrong region). Report only: the six underwater fish pictures read as water 1, ground 2, unsure 3 (ADE20K has no
underwater scenes).

**Goldens in sync:** the shipped models still produce the committed tensors (max difference 0.0 locally); the
preprocessing reference reproduces (max difference 0).

### Kotlin golden tensors (`GoldenDecodeTest`)
Raw outputs saved by `models/make_golden.py`; reference = Ultralytics' own `predict()` on the same `.tflite`:
```
golden yolo26n.tflite on 000000000036.jpg: app person 0.914 [172.9 155.0 479.8 638.5], umbrella 0.854 [-0.8 54.1 452.8 472.4]
  | Ultralytics person 0.9137 [172.92,155.03,479.83,638.49], umbrella 0.8543 [0.0,54.13,452.78,472.39]
golden yoloe26n_seg_custom.tflite on helicopter_ccoron_000069.jpg: app helicopter 0.543 [184.3 92.0 607.6 239.4]
  | Ultralytics helicopter 0.5426 [184.28,92.02,607.59,239.41]
golden yoloe26n_seg_custom.tflite on fish_propix.493829363.jpg: app fish 0.394 [131.8 90.7 409.7 326.0], fish 0.364 [10.2 7.6 107.2 106.8]
  | Ultralytics fish 0.3942 [131.76,90.65,409.66,325.97], fish 0.3637 [10.23,7.64,107.23,106.84]
```
(also `yolo26n_w8a32`.) Same labels, scores within 0.01, boxes within 1.5 px (Ultralytics clips the umbrella's −0.8 to
0), and no extra confident detection. Scene: the app's votes for 7 boxes on 2 pictures equal the Python mirror's for both
windows, and the regions match (sky, sky, unsure, sky, unsure; water, water).

### Preprocessing (`DetectPreprocessTest`)
```
preprocess I420 160x120 rot 90 crop [0, 0, 160, 120] → 640: 4800 samples, max diff 0
preprocess I420 160x120 rot 270 crop [40, 20, 64, 64] → 640: 4800 samples, max diff 0
preprocess GRAY8 160x120 rot 0 crop [0, 0, 160, 120] → 320: 4800 samples, max diff 0
preprocess I420 160x120 rot 180 crop [96, 50, 64, 70] → 640: 4800 samples, max diff 0
```
A dot drawn at a frame point lands where `DetectView.toModel` puts it (within 1 px) for every rotation, full frame and crop.

### Fusion (`ClassFusionTest`, 8 tests) and taxonomy (`TaxonomyTest`, 5 tests)
- **Static detection + no blob → ignored:** a parked car's detection next to the only moving blob is counted as ignored
  and labels nothing; with no blob at all nothing is created.
- **Blob + no detection → unknown after K frames:** `blob with no detection: unknown from frame 12 (K = 12)`; before
  frame 12 it has no label; it stays tracked as unknown. With a slow detector it waits for 2 passes.
- A blob outside a crop is not judged; an overlapping detection labels its blob (a moving arm inside a person's box is
  the person, a 2×2 speck on a parked car's box is not); a car in the sky becomes other at 0.3 × its score, and a bird
  then wins; one weaker different class does not flip a label; `label held for 30 frames after the last match`, then unknown.
- **Taxonomy fully covered:** all 85 raw labels of the shipped models map (`person ← 1 … animal ← 7 … other ← 62`), the
  80 COCO names equal the model's, the vocabulary file equals the shipped words, and every class in every region has an answer.

### Scheduler (`DetectSchedulerTest`, 5 tests)
```
no blobs, frames 1..30: [FULL+scene, -, -, FULL, -, -, FULL, …, FULL+scene, …]   (every 3 frames; scene every 15)
crops of an unknown small track at frames [1, 16, 31]
```
A new small blob gets a crop at once, a new large one a full pass; the open-vocabulary model runs only when a track
needs it, on every second full pass.

### End to end without LiteRT (`DetectionPipelineTest`)
Portrait frames (rotated 90°) → the app's preprocessing → a stand-in detector reporting every bright rectangle in the
model input as "car" → decoding → fusion: the moving car is labelled car (ground), the parked one is ignored in all 17
passes, the mover with nothing on it is unknown; boxes come back to the frame within 1.5 px; with the scene read as sky
the car is reported as other.

### Offline replay of the public street clips (`DetectionReplayTest`)
Motion engine + detection pipeline on the four grey clip bundles; detector and scene outputs are the shipped models'
results on the colour frames (`models/detect_clips.py`). Shown labels per track per frame, and the raw label behind them:
```
crosswalk_close_call (moving camera): matched 68 / unmatched 213 blob judgements; detections used 48, ignored 265;
  other 64 (teddy bear), unknown 105, person 28, car 17, dog 3; regions GROUND 211, UNSURE 6
alewife_intersection (fixed camera): matched 93 / 15; used 89, ignored 402; car 168, truck 30; GROUND 153, UNSURE 45
red_light_cyclist: matched 147 / 77; used 118, ignored 176; car 331, truck 6, unknown 28; GROUND 294, UNSURE 71
appleton_mass_ave (riding): matched 6 / 37; used 6, ignored 139; car 9, other 9 (a traffic light), person 1, unknown 5;
  GROUND 13, SKY 9, UNSURE 2
```
In every clip more detections are ignored (parked cars, traffic lights: no motion) than used, and no street mover is
called airplane, helicopter, drone, fish or boat. Seen: in `crosswalk` the nano model reports 75 "teddy bear"s, which
label some movers "other"; in `appleton` a traffic light against the sky labels a parallax blob "other · sky".

## D-061 (0.9.9): the same detector at the phone's own picture size
- `yolo26n_960x1280.tflite` is YOLO26n exported at 960×1280 (`models/manifest.json` has its checksum; `ModelAssetsTest`,
  `AboutTest`). `DetectSchedulerTest` (9): which detector is next, tiny things and big ones, pauses when a pass takes over 95 ms and
  tries again after 30 s, 60 s, … 8 min, never on the CPU, recorded passes are not timed.
- Its speed on the phone is an estimate (60–70 ms): device check H4.

## D-062 (0.9.10): crops, and a detector that gives no answer
- `DetectionPipelineTest.noAnswerIsNotAnEmptyPicture`: "detector works: 12 looks for the follower, 0 without an answer / detector
  gives no answer: 0 looks for the follower, 12 without an answer".
- `DetectSchedulerTest.followedObjectsNeedNoCrop`: crops go to moving regions only. `ClassFusionTest`: a region that a crop cuts is not judged.

## Device checks (Mark)
**AWAITING DEVICE VERIFICATION** — D0 start on the GPU, D1 moving people and cars labelled, D2 parked cars not labelled,
D3 sky bird/plane, D4 detector latency GPU vs CPU from the HUD (and in the export). See DEVICE_CHECKS.md, Phase 3.
