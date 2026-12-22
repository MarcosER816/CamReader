# Clips of very small people and closed spaces — attribution

Short excerpts of openly licensed videos, test data for MotionScout (D-061). They are **not** phone footage: no gyro, no
camera metadata, synthetic 30 fps timestamps.

| Clips | Source | Author | Licence |
|---|---|---|---|
| `far_transit`, `far_roundabout`, `far_lawn`, `in_stairs`, `in_corridor`, `in_gym`, `still_transit` | [Multiview Extended Video with Activities (MEVA), Known Facility 1](https://mevadata.org) | Kitware, Inc. / IARPA (MEVA data set) | [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/) |
| `in_mall_a`, `in_mall_b` | [Inside Look at Menlo Park Mall](https://archive.org/details/interior-mall-pan-2022) | Anonymous | [CC0 1.0](https://creativecommons.org/publicdomain/zero/1.0/) |

The people in the MEVA videos are actors who took part in the recording of a public research data set.

**Changes made** (the CC BY licence asks for this to be said): cut to 8 s; for the MEVA clips a 1280×960 window was moved over
the 1920×1080 picture as if it were filmed with a hand-held phone (`still_transit`, D-064: 12 s of a window that does not move, as filmed); scaled to 640×480 in colour (`color/<id>.mp4`, no audio)
and, for four of them, to 320×240 grey as a MotionScout clip bundle (`<id>.zip`). Files, frames and windows of every clip
are in `sources.json`, checksums in `sources.lock.json`; `tools/window_clips.py` rebuilds them.

`detections/`, `detections_full/` and `reference/` hold numbers only (boxes found by detectors), as in `testdata/public`.
`who/` and `who_full/` (D-064): for the people among those boxes, the 512 numbers by which the app's network tells people apart (`models/who_looks.py`).
`…_p12…`: with an artificial pole of 12 % of the picture's width painted over the middle (`tools/bench/pole.py`).

No endorsement by the authors is implied.
