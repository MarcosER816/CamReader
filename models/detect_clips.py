"""Offline replay data for Phase 3 (D-044, D-061): run the shipped models on every frame of the public colour clips.

<set>/color/<id>.mp4 is the colour 640x480 version of the same excerpt as <set>/<id>.zip (grey 320x240 clip bundle, same
frames), for the sets testdata/public and testdata/small_indoor. For every frame this writes the full-frame detections of
the COCO and the open-vocabulary model (score >= 0.10, the lowest the app uses; boxes in 640x480 px), and every
SCENE_EVERY-th frame the scene model's map, to <set>/detections/<id>.json. DetectionReplayTest and FollowReplayTest replay
the grey bundle through the app's own code, with these results standing in for LiteRT (which has no JVM build).

--full MODEL: only the whole-picture COCO model, to detections_full/. The app's own file is upright (960 wide, 1280 high)
and the clips lie on their side, so MODEL is the same network exported lying:
    yolo export model=yolo26n.pt format=litert nms=False imgsz=960,1280      (ultralytics as in requirements-export.txt)
--hd DIR: the clips at the phone's size, <id>.mp4 of 1280x960 (tools/window_clips.py convert --hd DIR, tools/public_clips.py
hd --hd DIR); a clip without one there is taken from the 640x480 colour version (enlarged for --full).
--pole P: with an artificial pole of P % of the picture's width in the middle (tools/bench/pole.py), to <id>_p<P>.json.

Usage (the validate environment: pip install -r models/requirements-validate.txt):
    python -I models/detect_clips.py [--full MODEL] [--pole P] [--hd DIR] [clip ids]     (default: every clip)
"""

from __future__ import annotations

import argparse
import json
import sys
import zipfile
from pathlib import Path

import cv2
import numpy as np

sys.path.insert(0, str(Path(__file__).resolve().parent))
sys.path.insert(0, str(Path(__file__).resolve().parent.parent / "tools/bench"))
import pole as post  # noqa: E402
import validate_models as vm  # noqa: E402

SETS = ["testdata/public", "testdata/small_indoor"]
MODELS = {"COCO": "yolo26n.tflite", "OPEN_VOCAB": "yoloe26n_seg_custom.tflite"}
SCENE_EVERY = 15
MIN_SCORE = 0.10


def load(path):
    from ai_edge_litert.interpreter import Interpreter
    it = Interpreter(model_path=str(path))
    it.allocate_tensors()
    return it


def pictures(path: Path, percent: float):
    """The clip's pictures, RGB, with the pole if there is one."""
    cap = cv2.VideoCapture(str(path))
    while True:
        ok, bgr = cap.read()
        if not ok:
            return
        if percent:
            bgr = post.paint(bgr, percent)
        yield cv2.cvtColor(bgr, cv2.COLOR_BGR2RGB)


def boxes(key, interp, names, rgb, w, h, width):
    """Detections as [key, label, score, x0, y0, x1, y1], boxes in a picture [width] px wide."""
    x, s, px, py = vm.letterbox(rgb, w, h)
    k = width / rgb.shape[1]
    return [[key, d["class"], d["score"], *[round(v * k, 1) for v in vm.unmap(d["box"], s, px, py)]]
            for d in vm.detections(vm.run(interp, x), names, MIN_SCORE)]


def main() -> None:
    p = argparse.ArgumentParser()
    p.add_argument("ids", nargs="*")
    p.add_argument("--full", metavar="MODEL")
    p.add_argument("--hd", type=Path)
    p.add_argument("--pole", type=float, default=0)
    a = p.parse_args()
    models = {"COCO": a.full} if a.full else {k: vm.ASSETS / f for k, f in MODELS.items()}
    interps = {k: load(f) for k, f in models.items()}
    names = {k: json.loads(zipfile.ZipFile(f).read("metadata.json"))["names"] for k, f in models.items()}
    size = {k: [int(v) for v in it.get_input_details()[0]["shape"][:1:-1]] for k, it in interps.items()}  # width, height
    scene = None if a.full else load(vm.ASSETS / "scene_regions.tflite")
    ssize = 0 if a.full else int(scene.get_input_details()[0]["shape"][2])
    clips = [c for d in SETS for c in sorted((vm.ROOT / d / "color").glob("*.mp4")) if not a.ids or c.stem in a.ids]
    for clip in clips:
        hd = a.hd / clip.name if a.hd and (a.hd / clip.name).exists() else None
        frames, scenes, w, h = [], {}, 640, 480
        for i, rgb in enumerate(pictures(hd or clip, a.pole)):
            frames.append([b for k, it in interps.items() for b in boxes(k, it, names[k], rgb, *size[k], w)])
            if scene and i % SCENE_EVERY == 0:
                xs, *_ = vm.letterbox(rgb, ssize)
                scenes[str(i)] = np.rint(vm.run(scene, xs)[0][0] * 100).astype(int).reshape(-1).tolist()
        doc = {"_comment": "models/detect_clips.py: per frame [model, label, score, x0, y0, x1, y1] (640x480 px of the colour clip); "
                           "scene maps (5 x g x g, channel-major, in percent) every scene_every frames, from the full frame letterboxed to scene_size.",
               "clip": clip.stem, "width": w, "height": h, "frames": len(frames), "min_score": MIN_SCORE}
        if a.pole:
            doc["pole_percent"] = a.pole
        doc["pictures"] = "1280x960" if hd else "640x480"
        if not a.full:
            doc.update(scene_every=SCENE_EVERY, scene_size=ssize, scene_grid=ssize // 8)
        doc.update(detections=frames, scene=scenes)
        out = clip.parent.parent / ("detections_full" if a.full else "detections")
        out.mkdir(parents=True, exist_ok=True)
        (out / f"{clip.stem}{f'_p{a.pole:g}' if a.pole else ''}.json").write_text(json.dumps(doc, separators=(",", ":")) + "\n")
        print(f"{clip.stem}: {len(frames)} frames, {sum(len(f) for f in frames)} detections, {len(scenes)} scene maps", flush=True)


if __name__ == "__main__":
    main()
