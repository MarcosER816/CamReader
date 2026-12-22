#!/usr/bin/env python3
"""Turn openly licensed videos into MotionScout clip bundles (format v1, see bundle/ClipBundle.kt).

  python3 tools/public_clips.py fetch   [--cache DIR]        download sources (one request at a time, slow)
  python3 tools/public_clips.py convert [--cache DIR] [--sheet]  write testdata/public/<id>.zip (+ optional contact sheet)

Output per clip: 320x240 GRAY8 frames at 30 fps (centre crop to 4:3 like the phone's analysis stream), synthetic
sensor timestamps, no gyro, no camera metadata. Deterministic zip (fixed entry dates). Needs ffmpeg on PATH.
Records each source file's sha256 and each bundle's sha256 in testdata/public/sources.lock.json.
"""
import argparse, hashlib, json, os, struct, subprocess, sys, time, urllib.request, zipfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
PUB = os.path.join(ROOT, "testdata", "public")
W, H, FPS = 320, 240, 30
BASE_TS = 1_000_000_000_000  # synthetic boottime origin (ns)
UA = "TestFixtureFetcher/0.1 (one-off, low volume)"


def sha(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for b in iter(lambda: f.read(1 << 20), b""):
            h.update(b)
    return h.hexdigest()


def src_path(cache, c):
    """Cached source file; clips cut from the same video share it ("cacheName")."""
    return os.path.join(cache, c.get("cacheName", c["id"]) + os.path.splitext(c["url"])[1])


def sha1(path):
    h = hashlib.sha1()
    with open(path, "rb") as f:
        for b in iter(lambda: f.read(1 << 20), b""):
            h.update(b)
    return h.hexdigest()


def fetch(cache, clips):
    """One request at a time with a pause; each file is checked against the SHA-1 the Archive publishes."""
    os.makedirs(cache, exist_ok=True)
    for c in clips:
        p = src_path(cache, c)
        if not (os.path.exists(p) and sha1(p) == c["sourceSha1"]):
            req = urllib.request.Request(c["url"], headers={"User-Agent": UA})
            with urllib.request.urlopen(req, timeout=900) as r, open(p, "wb") as f:
                while b := r.read(1 << 20):
                    f.write(b)
            time.sleep(5)
        got = sha1(p)
        if got != c["sourceSha1"]:
            sys.exit(f"{c['id']}: sha1 {got} != published {c['sourceSha1']}")
        print("ok", c["id"], os.path.getsize(p), "sha1", got)


def probe(p):
    out = subprocess.run(["ffprobe", "-v", "error", "-select_streams", "v:0", "-show_entries", "stream=width,height",
                          "-of", "csv=p=0", p], capture_output=True, text=True, check=True).stdout.strip()
    w, h = out.split(",")[:2]
    return int(w), int(h)


def frames(p, start, dur):
    vf = f"fps={FPS},scale={W}:{H}:force_original_aspect_ratio=increase:flags=area,crop={W}:{H},format=gray"
    # Output-side seek (after -i): decodes from the start but cuts exactly, no duplicated first frame.
    raw = subprocess.run(["ffmpeg", "-v", "error", "-i", p, "-ss", str(start), "-t", str(dur), "-an", "-vf", vf,
                          "-f", "rawvideo", "-pix_fmt", "gray", "-"], capture_output=True, check=True).stdout
    n = len(raw) // (W * H)
    return [raw[i * W * H:(i + 1) * W * H] for i in range(n)]


def color_excerpt(p, start, dur, out):
    """Colour 640x480 (4:3 centre crop) 30 fps excerpt of the same segment, H.264 CRF 16 yuv420p, no audio.
    For detection / object search, which needs colour; decode with ffmpeg, OpenCV or MediaCodec."""
    vf = "fps=30,scale=640:480:force_original_aspect_ratio=increase:flags=area,crop=640:480,format=yuv420p"
    subprocess.run(["ffmpeg", "-v", "error", "-y", "-i", p, "-ss", str(start), "-t", str(dur), "-an", "-vf", vf,
                    "-c:v", "libx264", "-preset", "veryslow", "-crf", "16", "-threads", "1", "-bitexact",
                    "-map_metadata", "-1", "-movflags", "+faststart", out], check=True)


def hd_excerpt(p, start, dur, out):
    """The same excerpt at the size of the phone's analysis stream, 1280x960 (not committed): what the full-size detector sees (D-061)."""
    vf = "fps=30,scale=1280:960:force_original_aspect_ratio=increase:flags=area,crop=1280:960,format=yuv420p"
    subprocess.run(["ffmpeg", "-v", "error", "-y", "-i", p, "-ss", str(start), "-t", str(dur), "-an", "-vf", vf,
                    "-c:v", "libx264", "-preset", "fast", "-crf", "12", out], check=True)


def zinfo(name):
    zi = zipfile.ZipInfo(name, date_time=(2026, 1, 1, 0, 0, 0))
    zi.compress_type = zipfile.ZIP_DEFLATED
    return zi


def write_bundle(out, c, fs, srcw, srch):
    ts = [BASE_TS + round(i * 1e9 / FPS) for i in range(len(fs))]
    fb = bytearray()
    for t, f in zip(ts, fs):
        fb += struct.pack(">qqii", t, t, 0, len(f)) + f
    notes = (f"Public video, not from the phone. \"{c['title']}\" by {c['author']}, {c['license']} "
             f"({c['licenseUrl']}), {c['page']}. Excerpt {c['startS']}s+{c['durationS']}s, scaled and centre-cropped "
             f"to {W}x{H} 4:3 grayscale at {FPS} fps. Synthetic timestamps; no gyro; no camera metadata.")
    manifest = {
        "version": 1, "createdAtUtc": "2026-12-18T00:00:00Z", "appGitSha": "tools/public_clips.py",
        "deviceModel": "public video: " + c["id"], "preset": "PUBLIC", "width": W, "height": H, "format": "GRAY8",
        "sourceWidth": srcw, "sourceHeight": srch, "zoomRatioRequested": None, "cameraTimestampSourceRealtime": False,
        "frameCount": len(fs), "gyroCount": 0, "firstTimestampNs": ts[0], "lastTimestampNs": ts[-1],
        "droppedFrames": 0, "notes": notes,
    }
    with zipfile.ZipFile(out, "w", compresslevel=9) as z:
        z.writestr(zinfo("frames.bin"), bytes(fb))
        z.writestr(zinfo("meta.jsonl"), "null\n" * len(fs))
        z.writestr(zinfo("gyro.bin"), b"")
        z.writestr(zinfo("manifest.json"), json.dumps(manifest, ensure_ascii=False, separators=(",", ":")))


def convert(cache, clips, sheet, only=None):
    """[only]: convert just these ids and keep the other clips' lock entries (their bundles are left as they are)."""
    lock_path = os.path.join(PUB, "sources.lock.json")
    old = json.load(open(lock_path))["clips"] if only and os.path.exists(lock_path) else {}
    lock = {"tool": "tools/public_clips.py", "ffmpeg": subprocess.run(["ffmpeg", "-version"], capture_output=True,
            text=True).stdout.split("\n")[0], "clips": {}}
    for c in clips:
        if only and c["id"] not in only:
            lock["clips"][c["id"]] = old[c["id"]]
            continue
        p = src_path(cache, c)
        srcw, srch = probe(p)
        fs = frames(p, c["startS"], c["durationS"])
        if len(fs) < FPS:
            sys.exit(f"{c['id']}: only {len(fs)} frames")
        out = os.path.join(PUB, c["id"] + ".zip")
        write_bundle(out, c, fs, srcw, srch)
        os.makedirs(os.path.join(PUB, "color"), exist_ok=True)
        cout = os.path.join(PUB, "color", c["id"] + ".mp4")
        color_excerpt(p, c["startS"], c["durationS"], cout)
        lock["clips"][c["id"]] = {"sourceSha1": sha1(p), "bundleSha256": sha(out), "frames": len(fs),
                                  "bytes": os.path.getsize(out), "colorMp4Sha256": sha(cout),
                                  "colorMp4Bytes": os.path.getsize(cout)}
        print(c["id"], len(fs), "frames", os.path.getsize(out) // 1024, "KiB")
        if sheet:
            subprocess.run(["ffmpeg", "-v", "error", "-y", "-ss", str(c["startS"]), "-i", p, "-t", str(c["durationS"]),
                            "-vf", f"fps=1,scale={W}:{H}:force_original_aspect_ratio=increase,crop={W}:{H},tile=4x1",
                            "-frames:v", "1", os.path.join(sheet, c["id"] + ".png")], check=True)
    with open(lock_path, "w") as f:
        json.dump(lock, f, indent=2); f.write("\n")


if __name__ == "__main__":
    ap = argparse.ArgumentParser()
    ap.add_argument("cmd", choices=["fetch", "convert", "hd"])
    ap.add_argument("--cache", default=os.path.join(ROOT, ".cache", "public_videos"))
    ap.add_argument("--sheet", help="directory for contact-sheet PNGs (1 frame per second)")
    ap.add_argument("--hd", help="hd: directory for <id>.mp4 at 1280x960, for models/detect_clips.py --hd (not committed)")
    ap.add_argument("--only", help="comma-separated clip ids to convert (default: all)")
    a = ap.parse_args()
    clips = json.load(open(os.path.join(PUB, "sources.json")))["clips"]
    if a.cmd == "fetch":
        fetch(a.cache, clips)
    elif a.cmd == "hd":
        os.makedirs(a.hd, exist_ok=True)
        for c in clips:
            if not a.only or c["id"] in a.only.split(","):
                hd_excerpt(src_path(a.cache, c), c["startS"], c["durationS"], os.path.join(a.hd, c["id"] + ".mp4")); print("hd", c["id"])
    else:
        if a.sheet:
            os.makedirs(a.sheet, exist_ok=True)
        convert(a.cache, clips, a.sheet, set(a.only.split(",")) if a.only else None)
