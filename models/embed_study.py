"""Phase 7 (D-050): how well does the shipped appearance embedder tell objects apart on the public clips?

The embedder is MediaPipe's Image Embedder MobileNet-V3 small (models/manifest.json, "embedder"): 224x224 RGB in
[0, 1], a 1024-D feature vector out. The app compares L2-normalised vectors by cosine similarity.

For each colour clip (testdata/public/color/<id>.mp4, 640x480) the recorded COCO detections
(testdata/public/detections/<id>.json, models/detect_clips.py) are linked into tracks frame to frame: same class
family, IoU >= LINK_IOU with the track's last box, at most MAX_GAP frames apart. Each detection of a long-enough track
is cropped (the app's crop: the box + CROP_MARGIN on each side, clamped, stretched to 224x224) and embedded.

The app averages a track's embedding over its best frames (largest boxes). So does the study: each track is split in
two halves of its life (first, second), each half averaged over its BEST largest crops. The question is then the
one Phase 7 asks when a track comes back: is half 2 closer to its own half 1 than to the halves of other objects of
the same family?

  same pairs:      (track A, first half) vs (track A, second half)
  different pairs: (track A, any half) vs (track B, any half), A != B, same family, the same clip or another clip

Written to the --report JSON: per family, the cosine percentiles of both and, for a set of thresholds, the share of
same pairs kept (recall) and of different pairs wrongly matched (false-match rate). Single crops (no averaging) too.

With --write-replay, the embedding of every recorded COCO detection (score >= REPLAY_MIN_SCORE, min side >=
REPLAY_MIN_SIDE px) of the clips in REPLAY_IDS is written to testdata/public/embeddings/<id>.bin (int8 per value, one
float32 scale per vector) with an index <id>.json. The JVM replay test DedupReplayTest uses them in place of LiteRT,
as DetectionReplayTest uses the recorded detections.

Usage (the validate environment: pip install -r models/requirements-validate.txt):
    python -I models/embed_study.py --report build/embed_study.json [--write-replay]
"""

from __future__ import annotations

import argparse
import json
import struct
import sys
from pathlib import Path

import cv2
import numpy as np

sys.path.insert(0, str(Path(__file__).resolve().parent))
import validate_models as vm  # noqa: E402

IDS = ["crosswalk_close_call", "alewife_intersection", "red_light_cyclist", "appleton_mass_ave"]
REPLAY_IDS = ["crosswalk_close_call", "alewife_intersection"]
MODEL = "mobilenet_v3_small_embedder.tflite"
# The app's class families (Phase 7 matching only compares within one; Taxonomy.family on the Kotlin side).
FAMILY = {"person": "person", "car": "vehicle", "truck": "vehicle", "bus": "vehicle", "motorcycle": "vehicle",
          "bicycle": "vehicle", "train": "vehicle"}
MIN_SCORE = 0.4
MIN_SIDE = 12  # px of the 640x480 clip; smaller crops are a few pixels of texture
LINK_IOU = 0.4
MAX_GAP = 2
MIN_TRACK = 12  # detections
BEST = 5
CROP_MARGIN = 0.1
REPLAY_MIN_SCORE = 0.25
REPLAY_MIN_SIDE = 8
QUERY = 3
EVERY = 2
THRESHOLDS = [0.5, 0.6, 0.65, 0.7, 0.75, 0.8, 0.85, 0.9]


def crop_input(rgb: np.ndarray, box) -> np.ndarray:
    """The app's crop (LiteRtEmbedder, EmbedPreprocess): box + 10 % per side, clamped, stretched to 224x224, RGB / 255."""
    h, w = rgb.shape[:2]
    x0, y0, x1, y1 = box
    mx, my = (x1 - x0) * CROP_MARGIN, (y1 - y0) * CROP_MARGIN
    a, b = int(max(0, np.floor(x0 - mx))), int(max(0, np.floor(y0 - my)))
    c, d = int(min(w, np.ceil(x1 + mx))), int(min(h, np.ceil(y1 + my)))
    c, d = max(c, a + 1), max(d, b + 1)
    patch = cv2.resize(rgb[b:d, a:c], (224, 224), interpolation=cv2.INTER_LINEAR)
    return (patch.astype(np.float32) / 255.0)[None]


class Embedder:
    def __init__(self):
        from ai_edge_litert.interpreter import Interpreter
        self.it = Interpreter(model_path=str(vm.ASSETS / MODEL))
        self.it.allocate_tensors()
        self.inp = self.it.get_input_details()[0]
        self.out = self.it.get_output_details()[0]

    def __call__(self, x: np.ndarray) -> np.ndarray:
        self.it.set_tensor(self.inp["index"], x)
        self.it.invoke()
        v = self.it.get_tensor(self.out["index"])[0].astype(np.float64)
        return v / max(np.linalg.norm(v), 1e-12)


def frames_rgb(cid: str) -> list[np.ndarray]:
    cap = cv2.VideoCapture(str(vm.ROOT / f"testdata/public/color/{cid}.mp4"))
    out = []
    while True:
        ok, bgr = cap.read()
        if not ok:
            break
        out.append(cv2.cvtColor(bgr, cv2.COLOR_BGR2RGB))
    cap.release()
    return out


def link(dets: list[list]) -> list[list[tuple[int, list[float]]]]:
    """Greedy frame-to-frame IoU linking within a family: list of tracks, each [(frame, box)]."""
    tracks: list[dict] = []
    for i, fr in enumerate(dets):
        cand = [(FAMILY[d[1]], d[3:7]) for d in fr if d[0] == "COCO" and d[1] in FAMILY and d[2] >= MIN_SCORE
                and min(d[5] - d[3], d[6] - d[4]) >= MIN_SIDE]
        # one box per place: COCO often gives car and truck for the same box
        uniq: list = []
        for fam, b in cand:
            if all(not (f2 == fam and vm.iou(b, b2) > 0.8) for f2, b2 in uniq):
                uniq.append((fam, b))
        used = set()
        live = [t for t in tracks if i - t["last"] <= MAX_GAP + 1]
        pairs = sorted(((vm.iou(t["box"], b), ti, bi) for ti, t in enumerate(live) for bi, (fam, b) in enumerate(uniq)
                        if fam == t["fam"]), reverse=True)
        took = set()
        for u, ti, bi in pairs:
            if u < LINK_IOU or ti in took or bi in used:
                continue
            t = live[ti]
            t["obs"].append((i, uniq[bi][1])); t["box"] = uniq[bi][1]; t["last"] = i
            took.add(ti); used.add(bi)
        for bi, (fam, b) in enumerate(uniq):
            if bi not in used:
                tracks.append({"fam": fam, "box": b, "last": i, "obs": [(i, b)]})
    return [t for t in tracks if len(t["obs"]) >= MIN_TRACK]


def half_means(embs: list[tuple[float, np.ndarray]]) -> list[np.ndarray]:
    """Two halves of a track's life, each the mean of its BEST largest crops, re-normalised."""
    n = len(embs) // 2
    out = []
    for part in (embs[:n], embs[n:]):
        best = sorted(part, key=lambda e: -e[0])[:BEST]
        m = np.mean([e[1] for e in best], axis=0)
        out.append(m / max(np.linalg.norm(m), 1e-12))
    return out


def app_check(embs: list[tuple[float, np.ndarray]]) -> tuple[np.ndarray, list[np.ndarray], np.ndarray]:
    """What the app compares at a returning track's first check (D-050): the captured entry = the mean of the BEST
    largest crops of the first half (and those crops), the query = the mean of the first QUERY crops of the second
    half, taken every EVERY-th detection (the app embeds a track every 2nd frame)."""
    n = len(embs) // 2
    best = sorted(embs[:n], key=lambda e: -e[0])[:BEST]
    m = np.mean([e[1] for e in best], axis=0)
    q = np.mean([e[1] for e in embs[n:][::EVERY][:QUERY]], axis=0)
    return m / max(np.linalg.norm(m), 1e-12), [e[1] for e in best], q / max(np.linalg.norm(q), 1e-12)


def rates(same: list[float], diff: list[float]) -> dict:
    s, d = np.array(same), np.array(diff)
    pct = lambda a: {p: round(float(np.percentile(a, p)), 3) for p in (1, 5, 25, 50, 75, 95, 99)} if len(a) else {}
    return {"same_n": len(s), "diff_n": len(d), "same_pct": pct(s), "diff_pct": pct(d),
            "at": {str(t): {"recall": round(float((s >= t).mean()), 3) if len(s) else None,
                            "false_match": round(float((d >= t).mean()), 4) if len(d) else None} for t in THRESHOLDS}}


def write_replay(emb: Embedder, cid: str, rgbs: list[np.ndarray], dets: list[list]) -> None:
    out = vm.ROOT / "testdata/public/embeddings"
    out.mkdir(parents=True, exist_ok=True)
    index, blob = [], bytearray()
    for i, fr in enumerate(dets):
        for k, d in enumerate(fr):
            if d[0] != "COCO" or d[2] < REPLAY_MIN_SCORE or min(d[5] - d[3], d[6] - d[4]) < REPLAY_MIN_SIDE:
                continue
            v = emb(crop_input(rgbs[i], d[3:7])).astype(np.float32)
            scale = float(np.abs(v).max()) / 127.0 or 1.0
            q = np.clip(np.rint(v / scale), -127, 127).astype(np.int8)
            index.append([i, k])
            blob += struct.pack("<f", scale) + q.tobytes()
    (out / f"{cid}.bin").write_bytes(bytes(blob))
    doc = {"_comment": "models/embed_study.py --write-replay: one record per [frame, index into that frame's detections in "
                       "testdata/public/detections/<id>.json]; <id>.bin holds per record a little-endian float32 scale and "
                       "1024 int8 values (vector = scale * values, L2-normalised before quantising).",
           "clip": cid, "model": MODEL, "dim": 1024, "records": index}
    (out / f"{cid}.json").write_text(json.dumps(doc, separators=(",", ":")) + "\n")
    print(f"{cid}: {len(index)} embeddings, {len(blob)} bytes")


CHECK_MIN = 0.995
SAMPLE = vm.ROOT / "app/src/main/assets/samples/000000000036.jpg"
SAMPLE_EXPECTED = vm.ROOT / "app/src/main/assets/samples/embed_expected.json"
SAMPLE_BOX = [48.0, 64.0, 432.0, 576.0]


def sample_embedding(emb: Embedder) -> np.ndarray:
    """The phone's self-test input: the sample's left 480x640 px through I420 and back (as a camera frame), then the
    app's crop of SAMPLE_BOX. GallerySelfTest compares the phone's embedding of the same with this one."""
    rgb = cv2.cvtColor(cv2.imread(str(SAMPLE)), cv2.COLOR_BGR2RGB)[:640, :480]
    yuv = cv2.cvtColor(np.ascontiguousarray(rgb), cv2.COLOR_RGB2YUV_I420)
    back = cv2.cvtColor(yuv, cv2.COLOR_YUV2RGB_I420)
    return emb(crop_input(back, SAMPLE_BOX))


def sample_reference(emb: Embedder, write: bool, failures: list[str]) -> float | None:
    v = sample_embedding(emb)
    if write:
        SAMPLE_EXPECTED.write_text(json.dumps({"_comment": "models/embed_study.py: the embedder's output for the self-test "
                                               "input (see sample_embedding), L2-normalised", "image": SAMPLE.name, "width": 480,
                                               "height": 640, "box": SAMPLE_BOX, "embedding": [round(float(x), 5) for x in v]}) + "\n")
        return None
    ref = np.array(json.loads(SAMPLE_EXPECTED.read_text())["embedding"])
    c = float(v @ (ref / np.linalg.norm(ref)))
    if c < CHECK_MIN:
        failures.append(f"samples/embed_expected.json: cosine {c:.4f} < {CHECK_MIN} (rerun --write-replay)")
    return c


def read_replay(cid: str) -> tuple[list[list[int]], np.ndarray]:
    d = vm.ROOT / "testdata/public/embeddings"
    idx = json.loads((d / f"{cid}.json").read_text())["records"]
    raw = (d / f"{cid}.bin").read_bytes()
    rec = 4 + 1024
    vs = np.empty((len(idx), 1024))
    for n in range(len(idx)):
        scale = struct.unpack_from("<f", raw, n * rec)[0]
        vs[n] = np.frombuffer(raw, dtype=np.int8, count=1024, offset=n * rec + 4).astype(np.float64) * scale
    return idx, vs


def check_replay(emb: Embedder, cid: str, rgbs: list[np.ndarray], dets: list[list]) -> float:
    idx, vs = read_replay(cid)
    worst = 1.0
    for (i, k), v in zip(idx, vs):
        e = emb(crop_input(rgbs[i], dets[i][k][3:7]))
        worst = min(worst, float(e @ (v / max(np.linalg.norm(v), 1e-12))))
    return worst


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--report", type=Path, default=vm.ROOT / "build/embed_study.json")
    ap.add_argument("--write-replay", action="store_true")
    ap.add_argument("--check-replay", action="store_true",
                    help="recompute the committed replay embeddings; fail below cosine CHECK_MIN (XNNPACK differs per CPU)")
    args = ap.parse_args()
    emb = Embedder()
    halves: list[tuple[str, str, int, list[np.ndarray]]] = []  # clip, family, track no, [h1, h2]
    single_same: dict[str, list[float]] = {}
    checks_app: list = []
    checks: dict[str, float] = {}
    failures: list[str] = []
    tracks_by_clip = {}
    for cid in IDS:
        dets = json.loads((vm.ROOT / f"testdata/public/detections/{cid}.json").read_text())["detections"]
        rgbs = frames_rgb(cid)
        tracks = link(dets)
        tracks_by_clip[cid] = len(tracks)
        for n, t in enumerate(tracks):
            embs = [((b[2] - b[0]) * (b[3] - b[1]), emb(crop_input(rgbs[i], b))) for i, b in t["obs"]]
            halves.append((cid, t["fam"], n, half_means(embs)))
            checks_app.append((cid, t["fam"], n, app_check(embs)))
            # single crops 15+ frames (0.5 s) apart, same track
            for a in range(0, len(embs), 5):
                for b in range(a + 15, len(embs), 15):
                    single_same.setdefault(t["fam"], []).append(float(embs[a][1] @ embs[b][1]))
        if args.write_replay and cid in REPLAY_IDS:
            write_replay(emb, cid, rgbs, dets)
        if args.check_replay and cid in REPLAY_IDS:
            worst = check_replay(emb, cid, rgbs, dets)
            checks[cid] = worst
            if worst < CHECK_MIN:
                failures.append(f"{cid}: committed replay embedding cosine {worst:.4f} < {CHECK_MIN} (rerun --write-replay)")
    report: dict = {"model": MODEL, "params": {"min_score": MIN_SCORE, "min_side_px": MIN_SIDE, "link_iou": LINK_IOU,
                    "min_track": MIN_TRACK, "best": BEST, "crop_margin": CROP_MARGIN}, "tracks_per_clip": tracks_by_clip,
                    "averaged_halves": {}, "single_crops_same_track": {}}
    for fam in sorted({h[1] for h in halves}):
        hs = [h for h in halves if h[1] == fam]
        same = [float(h[3][0] @ h[3][1]) for h in hs]
        diff, diff_same_clip = [], []
        for i in range(len(hs)):
            for j in range(i + 1, len(hs)):
                for a in hs[i][3]:
                    for b in hs[j][3]:
                        c = float(a @ b)
                        diff.append(c)
                        if hs[i][0] == hs[j][0]:
                            diff_same_clip.append(c)
        report["averaged_halves"][fam] = {"tracks": len(hs), **rates(same, diff),
                                          "diff_same_clip": rates(same, diff_same_clip)}
        report["single_crops_same_track"][fam] = rates(single_same.get(fam, []), [])
        # the app's first check: query (3 crops) vs entry mean, and vs the best single crop kept with the entry
        cs = [c for c in checks_app if c[1] == fam]
        for mode in ("mean", "max_crop"):
            def score(entry, query):
                return float(entry[0] @ query) if mode == "mean" else max(float(v @ query) for v in entry[1])
            same = [score(c[3], c[3][2]) for c in cs]
            diff = [score(a[3], b[3][2]) for a in cs for b in cs if a is not b]
            diff_sc = [score(a[3], b[3][2]) for a in cs for b in cs if a is not b and a[0] == b[0]]
            report.setdefault("app_first_check", {}).setdefault(fam, {})[mode] = {**rates(same, diff), "diff_same_clip": rates(same, diff_sc)}
    if args.write_replay or args.check_replay:
        c = sample_reference(emb, args.write_replay, failures)
        if c is not None:
            checks["sample"] = c
    report["replay_check_min_cosine"] = checks
    report["failures"] = failures
    args.report.parent.mkdir(parents=True, exist_ok=True)
    args.report.write_text(json.dumps(report, indent=1) + "\n")
    for fam, r in report["averaged_halves"].items():
        print(f"{fam}: {r['tracks']} tracks; same {r['same_pct']}; different {r['diff_pct']}")
        for t, v in r["at"].items():
            print(f"  cos >= {t}: recall {v['recall']}, false match {v['false_match']} "
                  f"(same clip only: {r['diff_same_clip']['at'][t]['false_match']})")
    for fam, modes in report.get("app_first_check", {}).items():
        for mode, r in modes.items():
            print(f"app first check {fam} {mode}: same {r['same_pct'].get(50)} median; " + ", ".join(
                f"{t}: recall {v['recall']} false {v['false_match']} (clip {r['diff_same_clip']['at'][t]['false_match']})"
                for t, v in r["at"].items() if t in ("0.65", "0.7", "0.75", "0.8")))
    for f in failures:
        print("FAIL", f)
    print("replay check (worst cosine per clip):", checks)
    return 1 if failures else 0


if __name__ == "__main__":
    raise SystemExit(main())
