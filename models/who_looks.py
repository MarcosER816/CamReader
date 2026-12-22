"""Offline replay data for D-064: what the people in the recorded detections look like to the who-is-who network.

For every detection of a person in <set>/detections/<id>.json and <set>/detections_full/<id>.json (models/detect_clips.py) that the
app would show to the network (score and size as in DetectionPipeline.WHO_*), the network of the app (osnet_x0_25_msmt17.tflite) is
run on its part of the colour picture. The answers stand in for LiteRT, which has no JVM build, in FollowReferenceTest. How many people
a pass asks about is up to the test (the app: DetectionPipeline.whoPeople).

Written to <set>/who/<id>.bin.gz and <set>/who_full/<id>.bin.gz: for each frame, for each of its detections in the file's order, one
byte 0 (not asked), or 1 and the 512 numbers of the look as int8 (their length does not matter).

--hd DIR, --pole P: as in models/detect_clips.py; give what the detections were made with.

Usage (the validate environment: pip install -r models/requirements-validate.txt):
    python -I models/who_looks.py [--pole P] [--hd DIR] clip ids
"""

from __future__ import annotations

import argparse
import gzip
import json
import sys
from pathlib import Path

import cv2
import numpy as np

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "models"))
from detect_clips import SETS, load, pictures  # noqa: E402

NETWORK = "osnet_x0_25_msmt17.tflite"
MIN_SCORE = 0.15            # DetectionPipeline.WHO_MIN_SCORE
MIN_SIDE, MIN_LONG = 6, 16  # ... WHO_MIN_SIDE and WHO_MIN_LONG, px of a picture 1280 px wide
SCALE = 3 * 127             # the numbers of a look of length 1 are mostly below 1/3


def look(net, rgb, box):
    """The network's 512 numbers for the box (px of [rgb]), stretched to 128 x 256 as in EmbedPreprocess; None: nothing left of it."""
    h, w = rgb.shape[:2]
    x0, y0, x1, y1 = (int(round(v)) for v in box)
    x0, y0, x1, y1 = max(0, x0), max(0, y0), min(w, x1), min(h, y1)
    if x1 - x0 < 2 or y1 - y0 < 2:
        return None
    part = cv2.resize(rgb[y0:y1, x0:x1], (128, 256), interpolation=cv2.INTER_LINEAR)
    net.set_tensor(net.get_input_details()[0]["index"], part[None].astype(np.float32) / 255)
    net.invoke()
    return np.clip(np.round(net.get_tensor(net.get_output_details()[0]["index"])[0] * SCALE), -127, 127).astype(np.int8)


def record(net, video: Path, detections: Path, out: Path, pole: float):
    doc = json.loads(detections.read_text())
    data = bytearray()
    asked = 0
    frames = 0
    for rgb, dets in zip(pictures(video, pole), doc["detections"]):
        frames += 1
        to_picture = rgb.shape[1] / doc["width"]
        to_phone = 1280 / doc["width"]
        for _, kind, score, x0, y0, x1, y1 in (d[:7] for d in dets):
            sides = sorted(((x1 - x0) * to_phone, (y1 - y0) * to_phone))
            v = None
            if kind == "person" and score >= MIN_SCORE and sides[0] >= MIN_SIDE and sides[1] >= MIN_LONG:
                v = look(net, rgb, [q * to_picture for q in (x0, y0, x1, y1)])
            data += b"\0" if v is None else b"\1" + v.tobytes()
            asked += v is not None
    if frames != len(doc["detections"]):
        raise SystemExit(f"{video}: {frames} frames, {detections} has {len(doc['detections'])}")
    out.parent.mkdir(exist_ok=True)
    out.write_bytes(gzip.compress(bytes(data), 9, mtime=0))
    print(f"{out.relative_to(ROOT)}: {asked} looks, {out.stat().st_size / 1e6:.2f} MB", flush=True)


def main():
    p = argparse.ArgumentParser()
    p.add_argument("--hd", type=Path)
    p.add_argument("--pole", type=float, default=0.0)
    p.add_argument("clips", nargs="+")
    a = p.parse_args()
    net = load(ROOT / "app/src/main/assets/models" / NETWORK)
    net.allocate_tensors()
    for clip in a.clips:
        folder = next(ROOT / s for s in SETS if (ROOT / s / "detections" / f"{clip}.json").exists())
        name = clip + (f"_p{a.pole:g}" if a.pole else "")
        video = a.hd / f"{clip}.mp4" if a.hd and (a.hd / f"{clip}.mp4").exists() else folder / "color" / f"{clip}.mp4"
        for kind in ("", "_full"):
            record(net, video, folder / f"detections{kind}" / f"{name}.json", folder / f"who{kind}" / f"{name}.bin.gz", a.pole)


if __name__ == "__main__":
    main()
