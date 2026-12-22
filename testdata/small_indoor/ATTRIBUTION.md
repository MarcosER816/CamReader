# Clips of very small people and closed spaces — attribution

Short excerpts of openly licensed videos, test data for MotionScout (D-061). They are **not** phone footage: no gyro, no
camera metadata, synthetic 30 fps timestamps.

| Clips | Source | Author | Licence |
|---|---|---|---|
| `far_transit`, `far_roundabout`, `far_lawn`, `in_stairs`, `in_corridor`, `in_gym` | [Multiview Extended Video with Activities (MEVA), Known Facility 1](https://mevadata.org) | Kitware, Inc. / IARPA (MEVA data set) | [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/) |
| `in_mall_a`, `in_mall_b` | [Inside Look at Menlo Park Mall](https://archive.org/details/interior-mall-pan-2022) | Anonymous | [CC0 1.0](https://creativecommons.org/publicdomain/zero/1.0/) |

The people in the MEVA videos are actors who took part in the recording of a public research data set.

**Changes made** (the CC BY licence asks for this to be said): cut to 8 s; for the MEVA clips a 1280×960 window was moved over
the 1920×1080 picture as if it were filmed with a hand-held phone; scaled to 640×480 in colour (`color/<id>.mp4`, no audio)
and, for three of them, to 320×240 grey as a MotionScout clip bundle (`<id>.zip`). Files, frames and windows of every clip
are in `sources.json`, checksums in `sources.lock.json`; `tools/window_clips.py` rebuilds them.

`detections/`, `detections_full/` and `reference/` hold numbers only (boxes found by detectors), as in `testdata/public`.
`…_p12.json`: with an artificial pole of 12 % of the picture's width painted over the middle (`tools/bench/pole.py`).

No endorsement by the authors is implied.
