"""Scores the app on the public clips against the reference objects (testdata/public/reference, D-059): boxes of a far larger
detector linked over time, not the app's own. Two reports:

  MOTIONSCOUT_CAPTURE_SEEDS=3 tools/bench/run.sh com.motionscout.capture.CaptureReplayTest@red_light_cyclist ...
  python3 tools/bench/objects.py photos 'tools/bench/build/logs/*CaptureReplayTest@*.log' label
      per clip: different objects photographed / repeats / photos on no object

  MOTIONSCOUT_FOLLOW=dir MOTIONSCOUT_RUNS="name:1:2:" tools/bench/run.sh com.motionscout.track.FollowReplayTest@red_light_cyclist ...
  python3 tools/bench/objects.py follow dir name [name ...]
      how well moving objects are covered and keep their number, and what else is shown
"""
import collections, csv, glob, json, os, re, sys

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))


def reference(cid):
    d = json.load(open(f"{ROOT}/testdata/public/reference/{cid}.json"))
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


def follow_one(path, cid):
    ref = reference(cid); n = ref["frames"]; objs = ref["objects"]
    rows = collections.defaultdict(list)
    for r in csv.DictReader(open(path)):
        if r["seen"] == "1":
            x, y, w, h = (float(r[k]) for k in "xywh"); rows[int(r["frame"])].append((int(r["id"]), [x, y, x + w, y + h]))
    c = collections.Counter(n=n); per = collections.defaultdict(dict)
    inside = lambda q, x, y: q[0] <= x <= q[2] and q[1] <= y <= q[3]
    for f in range(n):
        here = [(i, o["boxes"][f]) for i, o in enumerate(objs) if f in o["boxes"]]
        pairs = sorted(((iou(b, q), k, i) for k, (_, b) in enumerate(rows[f]) for i, q in here), reverse=True); of, taken = {}, set()
        for s, k, i in pairs:
            if s < 0.4: break
            if k in of or i in taken: continue
            of[k] = i; taken.add(i); per[i][f] = rows[f][k][0]; c["iou"] += s; c["good"] += 1
        weak = [w[2:] for w in ref["weak"].get(str(f - f % 2), [])]
        for k, (_, b) in enumerate(rows[f]):
            x, y = (b[0] + b[2]) / 2, (b[1] + b[3]) / 2
            if k in of: c["rig" if objs[of[k]]["state"] == "camera_rig" else "still" if objs[of[k]]["state"] == "still" and objs[of[k]]["kind"] != "person" else "right"] += 1
            elif any(inside(q, x, y) for _, q in here): c["piece"] += 1
            elif any(inside(q, x, y) or iou(q, b) > 0.3 for q in weak): c["weak"] += 1
            else: c["background"] += 1
    for i, o in enumerate(objs):
        if o["state"] == "camera_rig": continue
        fs = [f for f in sorted(o["boxes"]) if min(o["boxes"][f][2] - o["boxes"][f][0], o["boxes"][f][3] - o["boxes"][f][1]) >= 6]
        if o["state"] == "moves": c["cover_of"] += max(0, len(fs) - 10); c["cover"] += sum(f in per[i] for f in fs[10:])
        if per[i]:
            rest = [f for f in fs if f >= min(per[i])]; seq = [per[i][f] for f in rest if f in per[i]]
            if len(rest) >= 10: c["follow"] += collections.Counter(seq).most_common(1)[0][1] if seq else 0; c["follow_of"] += len(rest); c["objs"] += 1
            c["switch"] += sum(a != b for a, b in zip(seq, seq[1:]))
    return c


def follow(d, names):
    for name in names:
        t = collections.Counter()
        for p in sorted(glob.glob(f"{d}/{name}@*.csv")):
            cid = re.search(r"@(.*)\.csv", p)[1]
            if os.path.exists(f"{ROOT}/testdata/public/reference/{cid}.json"): t += follow_one(p, cid)
        n = max(1, t["n"])
        print(f"{name:20s} movers covered {t['cover'] / max(1, t['cover_of']):4.0%} | keeps its number {t['follow'] / max(1, t['follow_of']):4.0%} of {t['objs']} objects, changes {t['switch']} | box IoU {t['iou'] / max(1, t['good']):.2f} | "
              f"per frame: right {t['right'] / n:.2f}, on background {t['background'] / n:.2f}, piece {t['piece'] / n:.2f}, weak {t['weak'] / n:.2f}, parked {t['still'] / n:.2f}, rider's own {t['rig'] / n:.2f}")


if __name__ == "__main__":
    if sys.argv[1] == "photos": photos(sys.argv[2], sys.argv[3])
    else: follow(sys.argv[2], sys.argv[3:])
