# STATUS

| Phase | Status | Proof | Known limitations |
|---|---|---|---|
| 0 — Research & device feasibility probe | **DONE** (2026-12-18, commit `7579d0a`, CI run 50359478983 green) | [proof/PHASE_0.md](proof/PHASE_0.md), [proof/phase0_probe.json](proof/phase0_probe.json) | Stills max 4096×3072 (50 MP not exposed, D-018). Lens switch ≈ 340 ms (max 379), zoom apply ≈ 250 ms (D-005). Ultrawide fixed focus, 8 MP. Tele intrinsics not published. Phone is Android 17 (app targets 36). YOLOE recall on drone/helicopter/fish/trailer unverified. Re-ID model licence unverified. Segmentation not exported yet. Probe JSON is the clipboard "compact" copy (no raw per-frame samples). Debug APK ≈ 100 MB. |
| 1+ | TODO (prompts not yet received) | — | Must only rely on capabilities confirmed in phase0_probe.json. |
