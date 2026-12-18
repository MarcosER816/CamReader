"""Export the LiteRT models that MotionScout ships.

Recipe only: the exported files are committed under app/src/main/assets/models/
and pinned by SHA-256 in models/manifest.json. The export embeds a timestamp in the
file's metadata, so re-running this produces a *different* hash; after re-export,
update manifest.json (run with --write-manifest) and re-run validate_models.py.

Usage (Linux x86-64 or macOS arm64, Python >= 3.10):
    pip install -r models/requirements-export.txt
    python models/export_models.py --out app/src/main/assets/models --write-manifest
"""

from __future__ import annotations

import argparse
import hashlib
import json
import shutil
from pathlib import Path

# Vocabulary baked into the YOLOE-26 export. Order defines class ids in the .tflite.
# Only classes COCO lacks: YOLO26n covers the COCO ones. A broad 20-word vocabulary was tried
# in Phase 0 and rejected (dog -> "cat" 0.77, also in PyTorch); see docs/DECISIONS.md D-007.
YOLOE_VOCAB = ["drone", "helicopter", "fish", "trailer", "floating plant"]

MODELS = {
    "yolo26n.tflite": {"source": "yolo26n.pt", "kind": "yolo", "export": {"format": "litert", "nms": False}},
    "yolo26n_w8a32.tflite": {
        "source": "yolo26n.pt",
        "kind": "yolo",
        "export": {"format": "litert", "nms": False, "quantize": "w8a32"},
    },
    "yoloe26n_seg_custom.tflite": {
        "source": "yoloe-26n-seg.pt",
        "kind": "yoloe",
        "vocab": YOLOE_VOCAB,
        "export": {"format": "litert", "nms": False},
    },
}


def sha256(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", type=Path, required=True)
    ap.add_argument("--write-manifest", action="store_true")
    args = ap.parse_args()

    import ultralytics
    from ultralytics import YOLO, YOLOE

    args.out.mkdir(parents=True, exist_ok=True)
    for name, spec in MODELS.items():
        if spec["kind"] == "yoloe":
            model = YOLOE(spec["source"])
            model.set_classes(spec["vocab"])
        else:
            model = YOLO(spec["source"])
        produced = Path(model.export(**spec["export"]))
        shutil.copyfile(produced, args.out / name)
        print(f"exported {name} <- {produced}")

    if args.write_manifest:
        manifest = {
            "ultralytics_version": ultralytics.__version__,
            "models": {
                name: {**spec, "sha256": sha256(args.out / name), "bytes": (args.out / name).stat().st_size}
                for name, spec in MODELS.items()
            },
        }
        Path(__file__).with_name("manifest.json").write_text(json.dumps(manifest, indent=2) + "\n")
        print("manifest.json updated")


if __name__ == "__main__":
    main()
