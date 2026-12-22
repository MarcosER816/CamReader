"""Offline replay data for Phase 3 (D-044): run the shipped models on every frame of the public colour clips.

testdata/public/color/<id>.mp4 is the colour 640x480 version of the same excerpt as testdata/public/<id>.zip (grey
320x240 clip bundle, same frames). For every frame this writes the full-frame detections of the COCO and the
open-vocabulary model (score >= 0.25, boxes in 640x480 px), and every SCENE_EVERY-th frame the scene model's map,
to testdata/public/detections/<id>.json. The JVM test DetectionReplayTest replays the grey bundle through the motion
engine and the app's detection pipeline, with these results standing in for LiteRT (which has no JVM build).

Usage (the validate environment: pip install -r models/requirements-validate.txt):
    python -I models/detect_clips.py [clip ids]     (default: the first four clips)
"""

from __future__ import annotations

import json
import sys
from pathlib import Path

import cv2
import numpy as np

sys.path.insert(0, str(Path(__file__).resolve().parent))
import validate_models as vm  # noqa: E402

IDS = ["crosswalk_close_call", "alewife_intersection", "red_light_cyclist", "appleton_mass_ave"]
MODELS = {"COCO": "yolo26n.tflite", "OPEN_VOCAB": "yoloe26n_seg_custom.tflite"}
SCENE_EVERY = 15
MIN_SCORE = 0.25


def main() -> None:
    import zipfile
    from ai_edge_litert.interpreter import Interpreter

    out_dir = vm.ROOT / "testdata/public/detections"
    out_dir.mkdir(parents=True, exist_ok=True)
    interps, names = {}, {}
    for k, f in MODELS.items():
        interps[k] = Interpreter(model_path=str(vm.ASSETS / f))
        interps[k].allocate_tensors()
        names[k] = json.loads(zipfile.ZipFile(vm.ASSETS / f).read("metadata.json"))["names"]
    scene = Interpreter(model_path=str(vm.ASSETS / "scene_regions.tflite"))
    scene.allocate_tensors()
    ssize = int(scene.get_input_details()[0]["shape"][2])
    for cid in sys.argv[1:] or IDS:
        cap = cv2.VideoCapture(str(vm.ROOT / f"testdata/public/color/{cid}.mp4"))
        frames, scenes = [], {}
        i = 0
        while True:
            ok, bgr = cap.read()
            if not ok:
                break
            rgb = cv2.cvtColor(bgr, cv2.COLOR_BGR2RGB)
            h, w = rgb.shape[:2]
            x, s, px, py = vm.letterbox(rgb)
            dets = []
            for k, it in interps.items():
                for d in vm.detections(vm.run(it, x), names[k], MIN_SCORE):
                    b = vm.unmap(d["box"], s, px, py)
                    dets.append([k, d["class"], d["score"], *[round(v, 1) for v in b]])
            frames.append(dets)
            if i % SCENE_EVERY == 0:
                xs, *_ = vm.letterbox(rgb, ssize)
                probs = vm.run(scene, xs)[0][0]
                scenes[str(i)] = np.rint(probs * 100).astype(int).reshape(-1).tolist()
            i += 1
        cap.release()
        doc = {"_comment": "models/detect_clips.py: per frame [model, label, score, x0, y0, x1, y1] (640x480 px of the colour clip); "
                           "scene maps (5 x g x g, channel-major, in percent) every scene_every frames, from the full frame letterboxed to scene_size.",
               "clip": cid, "width": w, "height": h, "frames": len(frames), "min_score": MIN_SCORE,
               "scene_every": SCENE_EVERY, "scene_size": ssize, "scene_grid": ssize // 8, "detections": frames, "scene": scenes}
        (out_dir / f"{cid}.json").write_text(json.dumps(doc, separators=(",", ":")) + "\n")
        n = sum(len(f) for f in frames)
        print(f"{cid}: {len(frames)} frames {w}x{h}, {n} detections, {len(scenes)} scene maps")


if __name__ == "__main__":
    main()
