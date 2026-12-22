"""Scores the app on the public clips against the reference objects (testdata/public/reference, D-059): boxes of a far larger
detector linked over time, not the app's own. Two reports:

  MOTIONSCOUT_CAPTURE_SEEDS=3 tools/bench/run.sh com.motionscout.capture.CaptureReplayTest@red_light_cyclist ...
  python3 tools/bench/objects.py photos 'tools/bench/build/logs/*CaptureReplayTest@*.log' label
      per clip: different objects photographed / repeats / photos on no object

  MOTIONSCOUT_FOLLOW=dir MOTIONSCOUT_RUNS="name:1:2:" tools/bench/run.sh com.motionscout.track.FollowReplayTest@red_light_cyclist ...
  python3 tools/bench/objects.py values dir name [name ...]
      D-061: how much of the time a moving object has a box, keeps its number, and how many boxes are right; a name that
      ends in _p<width> was run with the artificial pole. By group: the old street clips, very small people, closed spaces
"""
import collections, csv, functools, glob, json, os, re, sys

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))


FAR = ["far_transit", "far_roundabout", "far_lawn"]
INDOOR = ["in_stairs", "in_corridor", "in_gym", "in_mall_a", "in_mall_b"]


def reference_file(cid):
    return next((p for d in ("public", "small_indoor") if os.path.exists(p := f"{ROOT}/testdata/{d}/reference/{cid}.json")), None)


@functools.lru_cache(None)
def reference(cid):
    d = json.load(open(reference_file(cid)))
    for o in d["objects"]:
        o["boxes"] = {int(f): b for f, b in o["boxes"].items()}
    return d


def iou(a, b):
    x = min(a[2], b[2]) - max(a[0], b[0]); y = min(a[3], b[3]) - max(a[1], b[1])
    if x <= 0 or y <= 0:
        return 0.0
    return x * y / ((a[2] - a[0]) * (a[3] - a[1]) + (b[2] - b[0]) * (b[3] - b[1]) - x * y)


def around(a, b):
    return [min(a[0], b[0]), min(a[1], b[1]), max(a[2], b[2]), max(a[3], b[3])]


def photos(pattern, name):
    tot = collections.Counter(); per = {}
    for p in sorted(glob.glob(pattern)):
        cid = re.search(r"@(.*)\.log", p)[1]; ref = reference(cid); v = None; runs = collections.OrderedDict()
        for l in open(p, errors="replace"):
            m = re.match(r"\.*(\w+) +(\S+) +frames +\d+ \(results", l)
            if m:
                v = m[2] if m[1] == cid and m[2] != "clean+ex" else None
                if v: runs[v] = []
            m = re.search(r"captured #(\d+) .*t (\d+) ms box ([-\d]+),([-\d]+),([-\d]+),([-\d]+)", l)
            if m and v: runs[v].append((float(m[2]), [float(x) for x in m.groups()[2:]]))
        c = collections.Counter(runs=len(runs))
        for ph in runs.values():
            seen = set()
            for t, b in ph:
                c["photos"] += 1; f = min(ref["frames"] - 1, round(t * 30 / 1000))
                here = [(o["id"], o["kind"], o["boxes"][f], o["state"]) for o in ref["objects"] if f in o["boxes"]]
                best = max(((iou(b, x), i, st) for i, _, x, st in here), default=(0, -1, None), key=lambda q: q[0])
                # a person photographed with the bicycle they ride or push: the box around both is the person's photo
                for i, k, x, st in here:
                    if k == "person":
                        for _, k2, y, _ in here:
                            if k2 in ("bicycle", "motorcycle") and iou(x, y) > 0 and iou(b, around(x, y)) > best[0]: best = (iou(b, around(x, y)), i, st)
                if best[0] < 0.4: c["none"] += 1
                elif best[1] in seen: c["repeats"] += 1
                else:
                    seen.add(best[1]); c["objects"] += 1; c["still"] += best[2] == "still"; c["rig"] += best[2] == "camera_rig"
        per[cid] = c; tot += c
    print(f"{name:28s} runs {tot['runs']:3d} photos {tot['photos']:3d} | different objects {tot['objects']:3d} (never moved {tot['still']}, the rider's own {tot['rig']}) | repeats {tot['repeats']:2d} | on no object {tot['none']:2d} ||",
          " ".join(f"{k.split('_')[0]}{'_w' if 'walk' in k else ''} {c['objects']}/{c['repeats']}/{c['none']}" for k, c in per.items()))


def visible(b, percent):
    """Share of a box's width not behind a pole of [percent] % in the middle, and the boxes that would be right: whole or one side."""
    if not percent: return 1.0, [b]
    a, z = 160 - 1.6 * percent, 160 + 1.6 * percent; hid = max(0, min(b[2], z) - max(b[0], a)); ok = [b]
    if hid > 0:
        if b[0] < a: ok.append([b[0], b[1], min(a, b[2]), b[3]])
        if b[2] > z: ok.append([max(z, b[0]), b[1], b[2], b[3]])
    return 1 - hid / max(b[2] - b[0], 1e-6), ok


def values_one(path, cid, percent=0.0, min_visible=0.5):
    ref = reference(cid); rows = collections.defaultdict(list); c = collections.Counter(); per = collections.defaultdict(dict)
    for r in csv.DictReader(open(path)):
        if r["seen"] == "1" and r["state"] != "T":
            x, y, w, h = (float(r[k]) for k in "xywh"); rows[int(r["frame"])].append((int(r["id"]), [x, y, x + w, y + h]))
    objs = [o for o in ref["objects"] if o["state"] != "drop"]; weak = {int(f): [w[2:] for w in v] for f, v in ref["weak"].items()}
    seen = [{f: visible(b, percent) for f, b in o["boxes"].items()} for o in objs]
    inside = lambda q, x, y: q[0] <= x <= q[2] and q[1] <= y <= q[3]
    for f in range(ref["frames"]):
        pairs = sorted(((max(iou(b, q) for q in seen[i][f][1]), k, i) for k, (_, b) in enumerate(rows[f]) for i in range(len(objs)) if f in seen[i] and seen[i][f][0] > 0.05), reverse=True)
        of, taken = {}, set()
        for s, k, i in pairs:
            if s < 0.4: break
            if k in of or i in taken: continue
            of[k] = i; taken.add(i); per[i][f] = rows[f][k][0]; c["iou"] += s; c["good"] += 1
        w = weak[min(weak, key=lambda q: abs(q - f))]
        for k, (_, b) in enumerate(rows[f]):
            x, y = (b[0] + b[2]) / 2, (b[1] + b[3]) / 2
            if k in of:
                o = objs[of[k]]  # a person who has not moved yet is not to be boxed (Mark, 2026-12-22)
                c["rig" if o["state"] == "camera_rig" else "unclear" if o["state"] is None else "right" if o["state"] == "moves" else "standing" if o["kind"] == "person" else "parked"] += 1
            elif any(f in o["boxes"] and inside(o["boxes"][f], x, y) for o in objs): c["piece"] += 1
            elif any(inside(q, x, y) or iou(q, b) > 0.3 for q in w): c["unclear"] += 1
            else: c["background"] += 1
    c["frames"] = ref["frames"]
    for i, o in enumerate(objs):
        if o["state"] != "moves": continue
        b = o["boxes"]; fs = [f for f in sorted(b) if seen[i][f][0] >= min_visible and b[f][2] - b[f][0] >= 1.5 and b[f][3] - b[f][1] >= 4]
        due = [f for f in fs if f >= o["due"] + 10]; c["due"] += len(due); c["covered"] += sum(f in per[i] for f in due)  # ten frames to show that it moves
        if per[i]:
            rest = [f for f in fs if f >= min(per[i])]; ids = [per[i][f] for f in rest if f in per[i]]
            if len(rest) >= 10 and ids: c["same"] += collections.Counter(ids).most_common(1)[0][1]; c["same_of"] += len(rest)
            c["switches"] += sum(p != q for p, q in zip(ids, ids[1:]))
    return c


def values(d, names):
    for name in names:
        m = re.search(r"_p([\d.]+)$", name); groups = collections.OrderedDict((g, collections.Counter()) for g in ("old", "small", "indoor", "all"))
        for p in sorted(glob.glob(f"{d}/{name}@*.csv")):
            cid = re.search(r"@(.*)\.csv", p)[1]
            if not reference_file(cid): continue
            c = values_one(p, cid, float(m[1]) if m else 0.0)
            for g in ("small" if cid in FAR else "indoor" if cid in INDOOR else "old", "all"): groups[g] += c
        for g, t in groups.items():
            if not t["frames"]: continue
            wrong = t["background"] + t["piece"] + t["parked"] + t["standing"] + t["rig"]; pc = lambda a, b: 100 * a / max(1, b)
            print(f"{name:14s} {g:6s} has a box {pc(t['covered'], t['due']):5.1f} % of {t['due']:5d} | keeps its number {pc(t['same'], t['same_of']):5.1f} %, changes {t['switches']:2d} | right boxes {pc(t['right'], t['right'] + wrong):5.1f} % "
                  f"(per frame: background {t['background'] / t['frames']:.2f}, piece {t['piece'] / t['frames']:.2f}, parked {t['parked'] / t['frames']:.2f}, rider's own {t['rig'] / t['frames']:.2f}; standing people {t['standing'] / t['frames']:.2f}, unclear {t['unclear'] / t['frames']:.2f}) | box IoU {t['iou'] / max(1, t['good']):.2f}")


if __name__ == "__main__":
    if sys.argv[1] == "photos": photos(sys.argv[2], sys.argv[3])
    else: values(sys.argv[2], sys.argv[3:])
