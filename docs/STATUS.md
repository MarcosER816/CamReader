# STATUS

| Phase | Status | Proof | Known limitations |
|---|---|---|---|
| 0 — Research & device feasibility probe | **DONE** (2026-12-18, commit `7579d0a`, CI run 50359478983 green) | [proof/PHASE_0.md](proof/PHASE_0.md), [proof/phase0_probe.json](proof/phase0_probe.json) | Stills max 4096×3072 (50 MP not exposed, D-018). Lens switch ≈ 340 ms (max 379), zoom apply ≈ 250 ms (D-005). Ultrawide fixed focus, 8 MP. Tele intrinsics not published. Phone is Android 17 (app targets 36). YOLOE recall on drone/helicopter/fish/trailer unverified. Re-ID model licence unverified. Segmentation not exported yet. Probe JSON is the clipboard "compact" copy (no raw per-frame samples). Debug APK ≈ 100 MB. |
| 1 — App shell, survey preview, HUD, clip recorder | **AWAITING DEVICE VERIFICATION** (code `f215d94`, CI run 50363447796 green, 54/54 tests) | [proof/PHASE_1.md](proof/PHASE_1.md) | Portrait only (D-021). Fixed 30 fps: darker in low light (D-023). Preview letterboxed (FIT_CENTER). FULL clips are large (≈460 KB per raw frame); COMPACT is the default. Uses deprecated Camera2Interop.Extender (D-027). Device: 30.00 fps analysis, lens 3 at 0.6×, gyro 469 Hz confirmed from the first clip. Bug found: zoom fell back to 1× after the camera reopened (924 frames on lens 2), fixed in 0.1.1 (D-030), awaiting re-check. Still open: a street/park clip. |
| 2+ | TODO (prompts not yet received) | — | — |
