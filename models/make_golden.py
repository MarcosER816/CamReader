"""Write the golden tensors the Kotlin decoder tests read (Phase 3 proof, D-044).

For each case: the shipped model's raw output on an image (preprocessed with validate_models.letterbox, the app's
recipe) is saved as little-endian float32 (.bin), with the reference result in .json:
  - detectors: what Ultralytics' own predictor (its LetterBox, inference and NMS-free postprocessing of the same .tflite)
    reports, in image pixels: an implementation independent of the app's decoder;
  - scene model: votes and region of a few boxes by validate_models' mirror of the app's SceneMap rule.
validate_models.py (CI) checks that the shipped models still produce these tensors.

Usage (the export environment: needs ultralytics, see requirements-export.txt):
    python models/make_golden.py
"""

from __future__ import annotations

import json
import sys
from pathlib import Path

import numpy as np

sys.path.insert(0, str(Path(__file__).resolve().parent))
import validate_models as vm  # noqa: E402

DETECT_CASES = [
    ("yolo26n.tflite", "app/src/main/assets/samples/000000000036.jpg"),
    ("yolo26n_w8a32.tflite", "app/src/main/assets/samples/000000000036.jpg"),
    ("yoloe26n_seg_custom.tflite", "testdata/labeled/helicopter_ccoron_000069.jpg"),
    ("yoloe26n_seg_custom.tflite", "testdata/labeled/fish_propix.493829363.jpg"),
]
SCENE_CASES = [
    # image, boxes (image px: x0, y0, x1, y1) chosen to cover sky, water/ground and the picture's edge
    ("testdata/labeled/helicopter_flickr-ows-ParkPolicehelicopteroverhead-6467316443.jpg",
     [[260, 150, 380, 260], [0, 0, 40, 40], [300, 420, 340, 470], [600, 200, 640, 240], [100, 440, 140, 478]]),
    ("testdata/labeled/fish_propix.493829363.jpg", [[160, 106, 480, 320], [10, 10, 20, 20]]),
]


def main() -> None:
    from ai_edge_litert.interpreter import Interpreter
    from ultralytics import YOLO

    out = vm.GOLDEN
    out.mkdir(parents=True, exist_ok=True)
    index = []
    for model, image in DETECT_CASES:
        path = vm.ASSETS / model
        interp = Interpreter(model_path=str(path))
        interp.allocate_tensors()
        rgb = vm.read_rgb((vm.ROOT / image).read_bytes())
        x, s, px, py = vm.letterbox(rgb, vm.IMGSZ)
        raw = vm.det_rows(vm.run(interp, x))[None]
        stem = f"{model.split('.')[0]}__{Path(image).stem}"
        raw.astype("<f4").tofile(out / f"{stem}.bin")
        task = "segment" if "yoloe" in model else "detect"
        res = YOLO(str(path), task=task).predict(str(vm.ROOT / image), imgsz=vm.IMGSZ, conf=0.25, verbose=False)[0]
        ref = [{"label": res.names[int(c)], "score": round(float(p), 4), "box": [round(float(v), 2) for v in b]}
               for b, p, c in zip(res.boxes.xyxy.tolist(), res.boxes.conf.tolist(), res.boxes.cls.tolist())]
        h, w = rgb.shape[:2]
        meta = {"model": model, "kind": "detect", "image": image, "size": vm.IMGSZ, "shape": list(raw.shape),
                "image_size": [w, h], "letterbox": {"scale": s, "padX": px, "padY": py, "newW": round(w * s), "newH": round(h * s)},
                "reference_source": "Ultralytics predict() on the same .tflite (conf 0.25), boxes in image px",
                "reference": ref}
        (out / f"{stem}.json").write_text(json.dumps(meta, indent=1) + "\n")
        index.append({"json": f"{stem}.json", "bin": f"{stem}.bin"})
        print(stem, [f"{r['label']}:{r['score']:.2f}" for r in ref])

    scene = "scene_regions.tflite"
    interp = Interpreter(model_path=str(vm.ASSETS / scene))
    interp.allocate_tensors()
    size = int(interp.get_input_details()[0]["shape"][2])
    for image, boxes in SCENE_CASES:
        rgb = vm.read_rgb((vm.ROOT / image).read_bytes())
        h, w = rgb.shape[:2]
        x, s, px, py = vm.letterbox(rgb, size)
        probs = vm.run(interp, x)[0]
        pad = (px, py, round(w * s), round(h * s))
        rows = []
        for b in boxes:
            bm = [b[0] * s + px, b[1] * s + py, b[2] * s + px, b[3] * s + py]
            v = vm.scene_votes(probs[0], bm, size, pad)
            u = vm.scene_votes(probs[0], bm, size, pad, below=True)
            rows.append({"box": b, "votes": [float(t) for t in v], "votes_below": [float(t) for t in u],
                         "region": vm.scene_region_votes(probs[0], bm, size, pad)[0]})
        stem = f"scene__{Path(image).stem}"
        probs.astype("<f4").tofile(out / f"{stem}.bin")
        meta = {"model": scene, "kind": "scene", "image": image, "size": size, "shape": list(probs.shape), "image_size": [w, h],
                "letterbox": {"scale": s, "padX": px, "padY": py, "newW": pad[2], "newH": pad[3]},
                "reference_source": "validate_models.scene_votes / region_from_votes (mirror of app SceneMap)", "boxes": rows}
        (out / f"{stem}.json").write_text(json.dumps(meta, indent=1) + "\n")
        index.append({"json": f"{stem}.json", "bin": f"{stem}.bin"})
        print(stem, [r["region"] for r in rows])
    (out / "index.json").write_text(json.dumps({"goldens": index}, indent=1) + "\n")
    (out / "preprocess.json").write_text(json.dumps(vm.preprocess_golden()) + "\n")


if __name__ == "__main__":
    main()
