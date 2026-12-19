# Labeled images for the open-vocabulary check — attribution

Openly licensed photos from the Internet Archive, used by `models/validate_models.py` (Phase 3 proof, D-044) to report
how often the shipped open-vocabulary model names a drone, a helicopter or a fish. Labels are per image (the class is in
the picture), chosen by viewing each picture; there are no boxes. "hard" marks pictures where the object is only a few
pixels wide. Licences that forbid commercial use or changes were left out.

Changes made to every image (so the licences' "indicate changes" terms are met): scaled down to at most 640 px on the
longer side (Lanczos) where larger, and re-encoded as JPEG quality 90. The CC BY-SA picture is shared under the same
licence. No endorsement by the authors is implied.

| File | Class | Source | Author | Licence | Size | Source SHA-1 |
|---|---|---|---|---|---|---|
| `helicopter_flickr-ows-ParkPolicehelicopteroverhead-6467316443.jpg` | helicopter | [Park Police helicopter overhead](https://archive.org/details/flickr-ows-ParkPolicehelicopteroverhead-6467316443) | JBrazito | [CC BY 2.0](http://creativecommons.org/licenses/by/2.0/) | 3072×2304 → 640×480 | `15d9d10c8cd48e22e684d939ed9a4b085aaf7b1b` |
| `helicopter_ccoron_000069.jpg` | helicopter | [HC-1 Sea King Helicopter in Flight over Coronado](https://archive.org/details/ccoron_000069) | U. S. Navy | [Public Domain Mark 1.0](http://creativecommons.org/publicdomain/mark/1.0/) | 4112×3332 → 640×519 | `2b56e27d47f982e1ba90376f3659497e092cff2a` |
| `helicopter_propix.493884626.jpg` | helicopter | [Huey Helicopter](https://archive.org/details/propix.493884626) | not given (Internet Archive item, uploader "propix") | [CC0 1.0](https://creativecommons.org/publicdomain/zero/1.0/) | 499×640 → 499×640 | `96c070b993ae19037d30b8bd44f77c310b75aff3` |
| `helicopter_propix.493995804.jpg` | helicopter | [MIL Mi-6 HOOK HELICOPTER](https://archive.org/details/propix.493995804) | not given (Internet Archive item, uploader "propix") | [CC0 1.0](https://creativecommons.org/publicdomain/zero/1.0/) | 640×437 → 640×437 | `be8e6ffbc1ee091e771ad4e7d96ff28fa1c685ba` |
| `helicopter_helicopter-in-the-sky.jpg` | helicopter (hard: tiny) | [Helicopter in the sky](https://archive.org/details/helicopter-in-the-sky) | Matthew Paul Argall | [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/) | 6000×4000 → 640×427 | `28e453a84c42eb9d3925cf578ae08952c6a67602` |
| `drone_emfcamp_photo_7924981082.jpg` | drone | [emf camp - Aircraft Quadcopter](https://archive.org/details/emfcamp_photo_7924981082) | Mr ATM | [CC BY 2.0](https://creativecommons.org/licenses/by/2.0/) | 2276×1432 → 640×403 | `6837f4c2340974b4dca3e9277b1f88eb701952a1` |
| `drone_dsc-7423_drone-watcher.jpg` | drone (hard: tiny) | [Drone Watcher](https://archive.org/details/dsc-7423_drone-watcher) | Enoch Leung | [CC BY-SA 4.0](https://creativecommons.org/licenses/by-sa/4.0/) | 180×120 → 180×120 | `d8f14eec11183d41cdfddb5609dbb122710e1c9b` |
| `fish_propix.493829363.jpg` | fish | [Angel Fish](https://archive.org/details/propix.493829363) | not given (Internet Archive item, uploader "propix") | [CC0 1.0](https://creativecommons.org/publicdomain/zero/1.0/) | 640×426 → 640×426 | `fc09dba6c97707b24b89ff58ec161a02382ed68f` |
| `fish_propix.493830649.jpg` | fish | [Butterfly Fish](https://archive.org/details/propix.493830649) | not given (Internet Archive item, uploader "propix") | [CC0 1.0](https://creativecommons.org/publicdomain/zero/1.0/) | 640×411 → 640×411 | `6bab980e4d474be14c6e6075d09f2bbb16d8ca33` |
| `fish_propix.493831937.jpg` | fish | [Surgeon Fish](https://archive.org/details/propix.493831937) | not given (Internet Archive item, uploader "propix") | [CC0 1.0](https://creativecommons.org/publicdomain/zero/1.0/) | 640×426 → 640×426 | `881934e064b088690e070cbc439b6c0bf155b9aa` |
| `fish_propix.493878199.jpg` | fish | [Trumpet Fish, Underwater](https://archive.org/details/propix.493878199) | not given (Internet Archive item, uploader "propix") | [CC0 1.0](https://creativecommons.org/publicdomain/zero/1.0/) | 640×418 → 640×418 | `74e62c93bc50ae1e0627f02f3bf6de3f77db2ddd` |
| `fish_propix.493809864.jpg` | fish | [Wrasse Fish](https://archive.org/details/propix.493809864) | not given (Internet Archive item, uploader "propix") | [CC0 1.0](https://creativecommons.org/publicdomain/zero/1.0/) | 640×426 → 640×426 | `e18313d022c0444586683e5f146fbadde8b2e0af` |
| `fish_propix.493838953.jpg` | fish | [Puffer, Panamanian Reef, Underwater](https://archive.org/details/propix.493838953) | not given (Internet Archive item, uploader "propix") | [CC0 1.0](https://creativecommons.org/publicdomain/zero/1.0/) | 640×418 → 640×418 | `7a483a8545f9b48bffcd4645d8f9a02050ddc643` |
