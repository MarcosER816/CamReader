"""Validate the exact .tflite files the app ships (Phase 0 proof).

For every model in models/manifest.json:
  1. the committed file's SHA-256 matches the manifest;
  2. it loads in the LiteRT Python interpreter (ai-edge-litert) and has the expected I/O shapes;
  3. it runs on labelled COCO images (Ultralytics coco8, pinned by SHA-256) and finds the
     expected classes, using the SAME preprocessing/decoding spec as the Android app
     (letterbox to 640, pad 114, RGB, /255, NCHW; NMS-free rows x1,y1,x2,y2,score,class).

Pass/fail rules are in CASES below. Exits non-zero on any failure.
Writes a JSON report (--report) that CI uploads and docs/proof/PHASE_0.md quotes.
"""

from __future__ import annotations

import argparse
import hashlib
import io
import json
import sys
import urllib.request
import zipfile
from pathlib import Path

import numpy as np
from PIL import Image

ROOT = Path(__file__).resolve().parents[1]
ASSETS = ROOT / "app/src/main/assets/models"
MANIFEST = json.loads((ROOT / "models/manifest.json").read_text())

COCO8_URL = "https://github.com/ultralytics/assets/releases/download/v0.0.0/coco8.zip"
COCO8_SHA256 = "54c67fe9ef88313e021ec0e92b73c200167bb0a86633e8df8658d832cca828c9"

# image -> classes that MUST be found (score >= MUST_SCORE). Chosen from the image's own COCO labels:
# the large, unambiguous objects. Ground truth labels are also used to reject confident false positives.
CASES = {
    "images/val/000000000036.jpg": ["person"],
    "images/val/000000000042.jpg": ["dog"],
    "images/val/000000000049.jpg": ["person", "horse"],
    "images/val/000000000061.jpg": ["person", "elephant"],
    "images/train/000000000025.jpg": ["giraffe"],
}
MUST_SCORE = 0.40
# A detection scoring >= FP_SCORE whose class is a COCO class but not in the image's ground-truth
# labels is a failure. (YOLOE-only words such as "swimmer" or "drone" have no COCO ground truth.)
FP_SCORE = 0.60
IMGSZ = 640
LABELS_JSON = ROOT / "app/src/main/assets/models/labels.json"
SAMPLES = ROOT / "app/src/main/assets/samples"
DEVICE_SAMPLE = "images/val/000000000036.jpg"  # bundled in the APK for the on-device GPU/CPU check
DEVICE_MIN_SCORE = 0.5
# Nearest COCO concept for YOLOE-only words, used by the false-positive check. A "floating plant"
# hit on an image whose ground truth has a potted plant is a semantic near-miss, not a phantom
# object (scene-context gating handles it later). Words mapped to None have no COCO counterpart,
# so ANY confident hit of them on these COCO images is a false positive.
YOLOE_TO_COCO = {"drone": None, "helicopter": None, "fish": None, "trailer": None,
                 "floating plant": "potted plant"}


def sha256_bytes(b: bytes) -> str:
    return hashlib.sha256(b).hexdigest()


def load_coco8(cache: Path) -> zipfile.ZipFile:
    cache.mkdir(parents=True, exist_ok=True)
    path = cache / "coco8.zip"
    if not path.exists():
        with urllib.request.urlopen(COCO8_URL, timeout=60) as r:
            path.write_bytes(r.read())
    data = path.read_bytes()
    got = sha256_bytes(data)
    if got != COCO8_SHA256:
        raise SystemExit(f"coco8.zip sha256 mismatch: {got}")
    return zipfile.ZipFile(io.BytesIO(data))


def gt_classes(z: zipfile.ZipFile, img: str, names: dict[int, str]) -> set[str]:
    lbl = "coco8/" + img.replace("images/", "labels/").replace(".jpg", ".txt")
    ids = {int(line.split()[0]) for line in z.read(lbl).decode().splitlines() if line.strip()}
    return {names[i] for i in ids}


def letterbox(img: Image.Image, size: int = IMGSZ) -> tuple[np.ndarray, float, float, float]:
    """Same spec as app LetterboxSpec: scale to fit, bilinear, centre, pad value 114."""
    w, h = img.size
    s = min(size / w, size / h)
    nw, nh = round(w * s), round(h * s)
    resized = img.convert("RGB").resize((nw, nh), Image.BILINEAR)
    canvas = Image.new("RGB", (size, size), (114, 114, 114))
    px, py = (size - nw) // 2, (size - nh) // 2
    canvas.paste(resized, (px, py))
    x = np.asarray(canvas, dtype=np.float32) / 255.0
    return x.transpose(2, 0, 1)[None], s, px, py


def run(interp, x: np.ndarray) -> list[np.ndarray]:
    interp.set_tensor(interp.get_input_details()[0]["index"], x)
    interp.invoke()
    return [interp.get_tensor(d["index"]) for d in interp.get_output_details()]


def detections(outputs: list[np.ndarray], names: dict, min_score: float) -> list[dict]:
    det = next(o for o in outputs if o.ndim == 3)[0]  # (N, 6) or (N, 6+32) for seg
    det = det[det[:, 4] >= min_score]
    return [
        {"class": names[str(int(r[5]))],
         "score": round(float(r[4]), 3), "box": [round(float(v), 1) for v in r[:4]]}
        for r in det
    ]


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--report", type=Path, default=ROOT / "build/model_validation.json")
    ap.add_argument("--cache", type=Path, default=ROOT / "build/model_cache")
    ap.add_argument("--write-assets", action="store_true",
                    help="(re)write labels.json, the sample image and expected.json in app assets")
    args = ap.parse_args()

    from ai_edge_litert.interpreter import Interpreter

    z = load_coco8(args.cache)
    coco_names = {}
    report: dict = {"coco8_sha256": COCO8_SHA256, "models": {}, "failures": []}
    fail = report["failures"]
    labels: dict[str, list[str]] = {}
    device_expect: dict[str, list[dict]] = {}

    for name, spec in MANIFEST["models"].items():
        path = ASSETS / name
        blob = path.read_bytes()
        mrep: dict = {"sha256": sha256_bytes(blob), "images": {}}
        report["models"][name] = mrep
        if mrep["sha256"] != spec["sha256"]:
            fail.append(f"{name}: sha256 {mrep['sha256']} != manifest {spec['sha256']}")
            continue
        meta = json.loads(zipfile.ZipFile(path).read("metadata.json"))
        names = meta["names"]
        mrep["metadata"] = {k: meta[k] for k in ("task", "imgsz", "end2end", "version") if k in meta}
        mrep["num_classes"] = len(names)
        labels[name] = [names[str(i)] for i in range(len(names))]
        if spec["kind"] == "yolo":
            coco_names = {int(k): v for k, v in names.items()}
            if len(names) != 80:
                fail.append(f"{name}: expected 80 COCO classes, got {len(names)}")
        else:
            got_vocab = [names[str(i)] for i in range(len(names))]
            if got_vocab != spec["vocab"]:
                fail.append(f"{name}: baked vocabulary {got_vocab} != {spec['vocab']}")

        interp = Interpreter(model_path=str(path))
        interp.allocate_tensors()
        ins = [d["shape"].tolist() for d in interp.get_input_details()]
        outs = [d["shape"].tolist() for d in interp.get_output_details()]
        mrep["inputs"], mrep["outputs"] = ins, outs
        if ins != [[1, 3, IMGSZ, IMGSZ]]:
            fail.append(f"{name}: input shape {ins}")

        vocab = set(names.values())
        coco_vocab = set(coco_names.values())
        for img, must in CASES.items():
            gt = gt_classes(z, img, coco_names)
            x, s, px, py = letterbox(Image.open(io.BytesIO(z.read("coco8/" + img))))
            dets = detections(run(interp, x), names, 0.25)
            if img == DEVICE_SAMPLE and spec["kind"] == "yolo":
                device_expect[name] = [
                    {"label": d["class"], "score": d["score"],
                     "box": [round((d["box"][0] - px) / s, 1), round((d["box"][1] - py) / s, 1),
                             round((d["box"][2] - px) / s, 1), round((d["box"][3] - py) / s, 1)]}
                    for d in dets if d["score"] >= DEVICE_MIN_SCORE]
            mrep["images"][img] = {"gt": sorted(gt), "detections": dets}
            # Only judge classes this model can name.
            for cls in (c for c in must if c in vocab):
                if not any(d["class"] == cls and d["score"] >= MUST_SCORE for d in dets):
                    fail.append(f"{name} {img}: missing '{cls}' at score >= {MUST_SCORE}")
            for d in dets:
                if d["class"] in coco_vocab:
                    ok = d["class"] in gt
                else:
                    ok = YOLOE_TO_COCO.get(d["class"]) in gt
                if d["score"] >= FP_SCORE and not ok:
                    fail.append(f"{name} {img}: confident false positive {d}")

    # App assets that must stay in sync with the models: class names and the device sample expectation.
    sample_name = DEVICE_SAMPLE.split("/")[-1]
    expected = {"image": sample_name, "detections": device_expect}
    if args.write_assets:
        LABELS_JSON.write_text(json.dumps({"models": labels}, indent=1) + "\n")
        SAMPLES.mkdir(parents=True, exist_ok=True)
        (SAMPLES / sample_name).write_bytes(z.read("coco8/" + DEVICE_SAMPLE))
        (SAMPLES / "expected.json").write_text(json.dumps(expected, indent=1) + "\n")
    else:
        if json.loads(LABELS_JSON.read_text()) != {"models": labels}:
            fail.append(f"{LABELS_JSON.name} out of sync with model metadata (run with --write-assets)")
        if (SAMPLES / sample_name).read_bytes() != z.read("coco8/" + DEVICE_SAMPLE):
            fail.append(f"bundled sample {sample_name} differs from coco8")
        committed = json.loads((SAMPLES / "expected.json").read_text())
        # Tolerances: XNNPACK picks different kernels per CI CPU, so quantised models shift a little between runners
        # (seen: yolo26n_w8a32 umbrella box edge 471.9 -> 475.0 px, score 0.849 -> 0.845). 6 px ~ 1 % of the image.
        for m, dets in expected["detections"].items():
            old = committed["detections"].get(m, [])
            same = len(old) == len(dets) and all(
                a["label"] == b["label"] and abs(a["score"] - b["score"]) <= 0.02
                and max(abs(p - q) for p, q in zip(a["box"], b["box"])) <= 6.0
                for a, b in zip(old, dets))
            if not same:
                fail.append(f"expected.json for {m} out of sync: committed {old} vs now {dets}")
    report["device_expectation"] = expected

    args.report.parent.mkdir(parents=True, exist_ok=True)
    args.report.write_text(json.dumps(report, indent=2) + "\n")
    for name, m in report["models"].items():
        print(f"== {name} sha256={m['sha256'][:16]}… in={m.get('inputs')} out={m.get('outputs')}")
        for img, r in m["images"].items():
            top = ", ".join(f"{d['class']}:{d['score']:.2f}" for d in sorted(r["detections"], key=lambda d: -d["score"])[:6])
            print(f"   {img.split('/')[-1]} gt={r['gt']} -> {top}")
    if fail:
        print("FAILURES:\n  " + "\n  ".join(fail))
        return 1
    print(f"OK: {len(report['models'])} models x {len(CASES)} images passed")
    return 0


if __name__ == "__main__":
    sys.exit(main())
