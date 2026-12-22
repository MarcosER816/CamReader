"""Export the LiteRT models that MotionScout ships.

Recipe only: the exported files are committed under app/src/main/assets/models/
and pinned by SHA-256 in models/manifest.json. The export embeds a timestamp in the
file's metadata, so re-running this produces a *different* hash; after re-export,
update manifest.json (run with --write-manifest) and re-run validate_models.py.

Usage (Linux x86-64 or macOS arm64, Python >= 3.10):
    pip install -r models/requirements-export.txt
    python models/export_models.py --out app/src/main/assets/models --write-manifest
    python models/export_models.py --out app/src/main/assets/models --write-manifest --only scene_regions.tflite
"""

from __future__ import annotations

import argparse
import hashlib
import json
import shutil
from pathlib import Path

# The single vocabulary config (Phase 3, D-044): open-vocabulary words and the scene model's region groups.
VOCAB = json.loads(Path(__file__).with_name("vocabulary.json").read_text())

# Vocabulary baked into the YOLOE-26 export. Order defines class ids in the .tflite.
# Only classes COCO lacks: YOLO26n covers the COCO ones. A broad 20-word vocabulary was tried
# in Phase 0 and rejected (dog -> "cat" 0.77, also in PyTorch); see docs/DECISIONS.md D-007.
YOLOE_VOCAB = VOCAB["yoloe"]

# Scene context (Phase 3, D-044): ADE20K semantic segmentation, reduced on the model to region probabilities.
SCENE_CHANNELS = ["sky", "water", "ground", "object", "other"]

MODELS = {
    "yolo26n.tflite": {"source": "yolo26n.pt", "kind": "yolo", "export": {"format": "litert", "nms": False}},
    # D-061: the whole upright 960x1280 analysis picture (height, width), for people of 7-15 px (of 320).
    "yolo26n_960x1280.tflite": {
        "source": "yolo26n.pt",
        "kind": "yolo",
        "imgsz": [1280, 960],
        "export": {"format": "litert", "nms": False, "imgsz": [1280, 960]},
    },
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
    "scene_regions.tflite": {
        "source": VOCAB["scene_model"],
        "kind": "scene",
        "imgsz": VOCAB["scene_imgsz"],
        "channels": SCENE_CHANNELS,
        "export": {"format": "litert-torch", "wrapper": "softmax over the 150 ADE20K classes, summed per group, at 1/8 resolution"},
    },
}


def export_scene(spec: dict, path: Path) -> None:
    """The semantic model's own logits come at 1/8 of the input (the Ultralytics export path upsamples them x8 to
    150 x H x W, 61 MB of floats per 320 px frame). The app only needs where sky, water and ground are, so the
    exported graph ends in softmax + a fixed 1x1 sum per group: output (1, 5, imgsz/8, imgsz/8)."""
    import torch
    import torch.nn.functional as F
    import litert_torch
    from ultralytics import YOLO

    yolo = YOLO(spec["source"])
    net = yolo.model.eval()
    net = net.fuse() if hasattr(net, "fuse") else net
    nc = len(yolo.names)
    groups = VOCAB["scene_groups"]
    weight = torch.zeros(len(SCENE_CHANNELS), nc)
    seen: set[int] = set()
    for gi, g in enumerate(SCENE_CHANNELS[:-1]):
        for c in groups[g]:
            if c in seen or not 0 <= c < nc:
                raise SystemExit(f"scene group {g}: class id {c} repeated or out of range")
            seen.add(c)
            weight[gi, c] = 1.0
    for c in range(nc):
        if c not in seen:
            weight[-1, c] = 1.0

    class SceneGroups(torch.nn.Module):
        def __init__(self):
            super().__init__()
            self.net = net
            self.register_buffer("w", weight[:, :, None, None])

        def forward(self, x):
            y = self.net(x)
            if isinstance(y, (list, tuple)):
                y = y[0]
            return F.conv2d(torch.softmax(y, dim=1), self.w)

    module = SceneGroups().eval()
    for p in module.parameters():
        p.requires_grad_(False)
    sample = torch.zeros(1, 3, spec["imgsz"], spec["imgsz"])
    with torch.no_grad():
        edge = litert_torch.convert(module, (sample,))
    edge.export(str(path))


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
    ap.add_argument("--only", nargs="*", help="export only these files (the others in --out are kept as they are)")
    args = ap.parse_args()

    import ultralytics
    from ultralytics import YOLO, YOLOE

    args.out.mkdir(parents=True, exist_ok=True)
    for name, spec in MODELS.items():
        if args.only and name not in args.only:
            continue
        if spec["kind"] == "scene":
            export_scene(spec, args.out / name)
            print(f"exported {name} <- {spec['source']}")
            continue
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
