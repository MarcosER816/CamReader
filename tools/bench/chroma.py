"""D-063: chroma.py <out dir> [clip ...] : the colour of the test clips for the bench's replays (their bundles are grey). Per frame the
U plane, then the V plane of the 320x240 work picture, one byte each: <out dir>/<clip>.uv (37 MB for 240 frames; not committed).
Then: MOTIONSCOUT_CHROMA=<out dir> tools/bench/run.sh com.motionscout.track.FollowReplayTest@<clip>"""
import pathlib
import sys

import cv2

ROOT = pathlib.Path(__file__).resolve().parents[2] / "testdata"

if __name__ == "__main__":
    out = pathlib.Path(sys.argv[1]); out.mkdir(parents=True, exist_ok=True)
    for clip in sorted(ROOT.glob("*/color/*.mp4")):
        if len(sys.argv) > 2 and clip.stem not in sys.argv[2:]:
            continue
        video = cv2.VideoCapture(str(clip)); frames = 0
        with open(out / f"{clip.stem}.uv", "wb") as f:
            while True:
                ok, bgr = video.read()
                if not ok:
                    break
                yuv = cv2.cvtColor(cv2.resize(bgr, (320, 240), interpolation=cv2.INTER_AREA), cv2.COLOR_BGR2YUV)
                f.write(yuv[..., 1].tobytes() + yuv[..., 2].tobytes()); frames += 1
        print(clip.stem, frames)
