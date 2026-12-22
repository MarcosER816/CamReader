#!/usr/bin/env python3
"""Clips of very small people and closed spaces (D-061): testdata/small_indoor/, described in its sources.json.

  python3 tools/window_clips.py fetch   [--cache DIR]                 download the sources (one request at a time)
  python3 tools/window_clips.py convert [--cache DIR] [--hd DIR] [id ...]

Fixed 1080p cameras, seen as a hand-held phone would: a 1280x960 window (the size of the phone's analysis stream) moves
over the picture with the sway and tremor of a hand and a slow turn; the hand-held mall video keeps its own motion.
D-064: a clip with "window": [x, y] is as filmed, by a camera that stands still ("frames": how many).
Output per clip: color/<id>.mp4 (640x480, 30 fps, no audio), <id>.zip (320x240 GRAY8 bundle, for clips with "bundle") and,
with --hd, <id>.mp4 at 1280x960 (what the full-size detector saw: models/detect_clips.py --full). Needs ffmpeg and OpenCV.
"""
import argparse, json, os, subprocess, sys, time, urllib.request
import cv2, numpy as np
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import public_clips as pc

OUT = os.path.join(pc.ROOT, "testdata", "small_indoor"); N = 240


def source(doc, c):
    key = "mall" if c["video"] == "mall" else "meva"; s = doc["sources"][key]
    return s, s["url"].replace("{video}", c["video"]), os.path.basename(s["url"].replace("{video}", c["video"]))


def sway(seed, pan):
    """Hand sway and tremor plus a slow turn, px of 1280 per frame."""
    r = np.random.default_rng(seed); t = np.arange(N) / 30; o = np.zeros((N, 2))
    for f, a in ((.35, 7), (.8, 4), (1.7, 2.2), (3.1, 1.2), (6.5, .5)):
        o += a * np.sin(2 * np.pi * (f * r.uniform(.8, 1.2) * t[:, None] + r.uniform(0, 1, 2)))
    o[:, 0] += pan * np.sin(2 * np.pi * (t / 16 + r.uniform(0, 1)))
    return o


def frames(c, path):
    cap = cv2.VideoCapture(path); out = []
    if c["video"] == "mall":  # 60 fps, hand-held: every second frame, the right-hand 4:3
        k = 0
        while len(out) < N:
            ok, im = cap.read()
            if not ok: break
            if k % 2 == 0 and k // 2 >= c["startFrame"]: out.append(im[60:1020, 640:1920])
            k += 1
        return out
    cap.set(cv2.CAP_PROP_POS_FRAMES, c["startFrame"])
    if "window" in c:
        x, y = c["window"]
        while len(out) < c["frames"]:
            ok, im = cap.read()
            if not ok: break
            out.append(im[y:y + 960, x:x + 1280].copy())
        return out
    o = sway(c["seed"], c["panPx"]); cx, cy = c["centre"]
    x = np.clip(cx - 640 + o[:, 0], 0, 639); y = np.clip(cy - 480 + o[:, 1], 0, 119)
    for i in range(N):
        ok, im = cap.read()
        if not ok: break
        out.append(cv2.getRectSubPix(im, (1280, 960), (float(x[i] + 639.5), float(y[i] + 479.5))))
    return out


def video(fs, path, size, crf, preset):
    scale = [] if size == "1280:960" else ["-vf", f"scale={size}:flags=area"]
    p = subprocess.Popen(["ffmpeg", "-v", "error", "-y", "-f", "rawvideo", "-pix_fmt", "bgr24", "-s", "1280x960", "-r", "30", "-i", "-", *scale, "-c:v", "libx264",
                          "-preset", preset, "-crf", str(crf), "-pix_fmt", "yuv420p", "-threads", "1", "-bitexact", "-movflags", "+faststart", path], stdin=subprocess.PIPE)
    for im in fs: p.stdin.write(im.tobytes())
    p.stdin.close()
    if p.wait(): sys.exit(f"ffmpeg failed on {path}")


def main():
    a = argparse.ArgumentParser(); a.add_argument("cmd", choices=["fetch", "convert"]); a.add_argument("ids", nargs="*")
    a.add_argument("--cache", default="/tmp/window_clips"); a.add_argument("--hd"); a = a.parse_args()
    doc = json.load(open(os.path.join(OUT, "sources.json"))); os.makedirs(a.cache, exist_ok=True)
    lock_path = os.path.join(OUT, "sources.lock.json"); lock = json.load(open(lock_path)) if os.path.exists(lock_path) else {"clips": {}}
    for c in doc["clips"]:
        if a.ids and c["id"] not in a.ids: continue
        s, url, name = source(doc, c); path = os.path.join(a.cache, name)
        if a.cmd == "fetch":
            if not os.path.exists(path):
                with urllib.request.urlopen(urllib.request.Request(url, headers={"User-Agent": pc.UA}), timeout=900) as r, open(path, "wb") as f:
                    while b := r.read(1 << 20): f.write(b)
                time.sleep(5)
            print("ok", c["id"], os.path.getsize(path)); continue
        fs = frames(c, path)
        if len(fs) != c.get("frames", N): sys.exit(f"{c['id']}: {len(fs)} frames")
        entry = {"sourceSha1": pc.sha1(path), "frames": len(fs)}
        color = os.path.join(OUT, "color", c["id"] + ".mp4"); video(fs, color, "640:480", 16, "slow")
        entry.update(colorMp4Sha256=pc.sha(color), colorMp4Bytes=os.path.getsize(color))
        if a.hd: os.makedirs(a.hd, exist_ok=True); video(fs, os.path.join(a.hd, c["id"] + ".mp4"), "1280:960", 12, "fast")
        if c["bundle"]:
            grey = [cv2.cvtColor(cv2.resize(im, (pc.W, pc.H), interpolation=cv2.INTER_AREA), cv2.COLOR_BGR2GRAY).tobytes() for im in fs]
            z = os.path.join(OUT, c["id"] + ".zip")
            pc.write_bundle(z, dict(id=c["id"], title=s["title"], author=s["author"], license=s["license"], licenseUrl=s["licenseUrl"], page=s["page"],
                                    startS=round(c["startFrame"] / 30, 1), durationS=len(fs) / 30), grey, 1920, 1080)
            entry.update(bundleSha256=pc.sha(z), bytes=os.path.getsize(z))
        lock["clips"][c["id"]] = entry; print(c["id"], entry)
    if a.cmd == "convert":
        lock["tool"] = "tools/window_clips.py"; json.dump(lock, open(lock_path, "w"), indent=2); open(lock_path, "a").write("\n")


if __name__ == "__main__":
    main()
