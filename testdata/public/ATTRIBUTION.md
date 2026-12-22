# Public test clips — attribution

These clips are short excerpts of openly licensed videos from the Internet Archive, used as replay test data for MotionScout.
They are **not** phone footage: no gyro, no camera metadata, synthetic 30 fps timestamps.

Changes made to every clip (so the licences' "indicate changes" terms are met): cut to the excerpt given below, resampled
to 30 fps, scaled and centre-cropped to 320×240 (4:3), converted to 8-bit grayscale, re-encoded as a MotionScout clip bundle
(`app/src/main/java/com/motionscout/bundle/ClipBundle.kt`, version 1) by `tools/public_clips.py`. The audio was dropped.

Each clip exists twice, from the same excerpt:
- `<id>.zip`: grayscale 320×240 clip bundle (motion / pipeline tests, readable by the app's `BundleReader`).
- `color/<id>.mp4`: colour 640×480 (4:3 centre crop, like the phone's analysis stream), 30 fps, 120 frames, H.264
  CRF 16, no audio. For detection and object search, which need colour.

`detections/<id>.json` (Phase 3, D-044) holds no images: the shipped models' detections and scene maps for every frame of
`color/<id>.mp4`, written by `models/detect_clips.py` for the offline replay test (since D-061 from a score of 0.10, as in the
app). `detections_full/<id>.json` (D-061): the same from the app's full-size detector.
`who/` and `who_full/` (D-064): for the people among those boxes, the 512 numbers by which the app's network tells people apart
(`models/who_looks.py`).

`reference/<id>.json` (D-059) holds no images either: objects found by a far larger detector (YOLO26x), linked over time,
labelled by eye as moving or still, links that had jumped to somebody else repaired in D-061; the yardstick for tracking and photos (`tools/bench/objects.py`).

Each excerpt keeps its source's licence. The CC BY-SA excerpts are shared under the same licence.

| Bundle | Source | Author | Date | Licence | Excerpt | Source SHA-1 |
|---|---|---|---|---|---|---|
| `crosswalk_close_call.zip` | [A close call in an Arlington Heights Crosswalk](https://archive.org/details/close-call-driver-crosswalk-arlington-heights) | Steve Revilak | 2025-03-10 | [CC BY-SA 4.0](https://creativecommons.org/licenses/by-sa/4.0/) | 7.0–11.0 s | `b3251117f933cf44f182a3b6f33cc3469fb02eaa` |
| `alewife_intersection.zip` | [new-signal-at-alewife-brook-parkway-and-broadway](https://archive.org/details/new-signal-at-alewife-brook-parkway-and-broadway) | Steve Revilak | 2025-06-22 | [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/) | 22.0–26.0 s | `71994e00e92d20c824075a1f7d9ad53db8ed6afb` |
| `red_light_cyclist.zip` | [Car Blows Red Light at Mass Ave and Highland](https://archive.org/details/car-blows-red-light-at-mass-ave-and-highland) | Steve Revilak | 2021-07-28 | [Public Domain Mark 1.0](https://creativecommons.org/publicdomain/mark/1.0/) | 39.5–43.5 s | `11a45e3491b3cf60f2c9b92416d1554f741feff7` |
| `appleton_mass_ave.zip` | [Traffic at Appleton Street and Mass Ave](https://archive.org/details/appleton-mass-ave-traffic) | Steve Revilak | 2020-05-27 | [CC BY-SA 4.0](https://creativecommons.org/licenses/by-sa/4.0/) | 12.0–16.0 s | `dd4dd859fc773b6d2dcfb9b2c998160e46446b6f` |
| `arroyo_booths.zip` | [Arroyo Fest 2023 (20231024_152252.MOV)](https://archive.org/details/20231024-152552) | Darren Hall | 2023-10-24 | [CC0 1.0](https://creativecommons.org/publicdomain/zero/1.0/) | 38.0–42.0 s | `31df2daabbe93eff0d679978cefc69b6021f5c8d` |
| `arroyo_walk_with.zip` | [Arroyo Fest 2023 (20231024_152252.MOV)](https://archive.org/details/20231024-152552) | Darren Hall | 2023-10-24 | [CC0 1.0](https://creativecommons.org/publicdomain/zero/1.0/) | 80.0–84.0 s | `31df2daabbe93eff0d679978cefc69b6021f5c8d` |

What is in each excerpt:
- `crosswalk_close_call`: Pedestrians in a crosswalk and a driver who does not stop (Arlington Heights, MA).
- `alewife_intersection`: Busy signalised intersection, Somerville MA: cars turning and crossing.
- `red_light_cyclist`: Cyclist's view at a red light: cross traffic, a car running the light.
- `appleton_mass_ave`: Traffic at Appleton St and Massachusetts Ave, Arlington MA, from a moving bicycle.
- `arroyo_booths`: Moving camera past street booths: people standing, people and cyclists moving (Arroyo Fest, Los Angeles area).
- `arroyo_walk_with`: Moving camera behind two people walking their bikes, a crowd ahead (Arroyo Fest, Los Angeles area).

No endorsement by the authors is implied.
