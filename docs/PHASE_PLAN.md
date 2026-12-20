# PHASE PLAN — phases 4 to 7

Written by Claude on 2026-12-20, when Mark asked to stop the device tests for now and keep building the next phases
("Let's stop doing the test for now and keep doing stages", D-045). MASTER_PROMPT §3 describes phases 0–2; Phase 3 came
from Mark's own prompt; for the later phases no prompt was received. So this plan splits what MASTER_PROMPT §0 (what we are
building) and §2 (technology baseline) still ask for into phases, in the same form as §3. It adds no requirement and
drops none: every line below points back to §0 or §2. **Mark can replace any phase here with his own prompt**; his prompt
then wins, and this file is updated to match.

What §0 asks for, and where it is done:

| §0 item | Phase |
|---|---|
| 1 Survey mode at the widest FOV | 0–1 (done) |
| 2 Ego-motion-compensated motion detection | 2 |
| 3 Object separation | 2 |
| 4 3D motion vector per object: image-plane flow → angular velocity (→ m/s once distance is known); scale rate → time-to-contact | 4 (angular velocity, scale rate, TTC); 6 (m/s, with the distance) |
| 5 Classification with scene context, unknown movers kept | 3 |
| 6 New object → zoom planning, optical cap, zoom, high-res still, virtual zoom crop, save with metadata, distance, back to survey | 6 |
| 7 Kalman-family prediction, turns, short occlusions, aim zoom/crop, re-association so nothing is captured twice | 4 (prediction, turns, occlusions), 5 (re-association, "never captured in this session") |
| 8 On-device, offline, photos stay on the phone | all |
| §2 Tracking: OC-SORT or ByteTrack in Kotlin, Kalman state with scale and scale velocity, ego-motion-compensated predictions | 4 |
| §2 Re-ID / dedup: appearance embedding (small LiteRT model) + class + spatio-temporal gating | 5 |
| §2 Storage: MediaStore Pictures/MotionScout/, `YYYYMMDD_HHmmss_SSS_<class>_<trackId>.jpg`, EXIF + JSON sidecar, Room DB | 6 |

Rules from MASTER_PROMPT §1 still hold for every phase (research first with versions in RESEARCH.md, JVM tests on
synthetic data, an offline replay path, a Diagnostics export, CI green, proof in docs/proof/PHASE_N.md). Device checks are
written into DEVICE_CHECKS.md as before, but are deferred (D-045): a phase stays AWAITING DEVICE VERIFICATION until Mark
has run them.

### PHASE 4 — Multi-object tracking, prediction & image-plane motion vectors

GOAL: every moving object keeps one track id while it is in view, through turns and short occlusions, with a predicted
path, an angular velocity and an approach/recede rate (time-to-contact).

TASKS
1. A tracker re-implemented in Kotlin from OC-SORT / ByteTrack (choose and justify in DECISIONS): Kalman state with centre,
   scale and aspect, and their velocities (scale velocity included), over the Phase 2 motion blobs and the Phase 3
   detections that matched them.
2. Ego-motion compensation: predicted track boxes are moved by the camera homography (Phase 2) before association.
3. Turns and occlusions: a model that follows a turning object and a track that coasts through a short occlusion and is
   re-found by position, size and class, without a new id.
4. Per track: angular velocity (deg/s, from the camera intrinsics of the active lens and zoom, with the camera's own
   rotation removed), scale rate and time-to-contact (approaching / receding), and the predicted position for a given
   time ahead (used in Phase 6 to aim the zoom and the crop).
5. Class labels (Phase 3) and region follow the track id.
6. Overlay: track id, predicted path, approach/recede and TTC. Diagnostics export: tracks, lifetimes, coasting, id changes.

PROOF (automated)
- Synthetic sequences with ground truth: crossing objects (no id switch), an occlusion behind a bar (same id after), a
  90° turn (track kept, prediction error bounded), camera pan (compensated), an object growing at a known rate (TTC within
  10 %), a receding one; MOT metrics (id switches, IDF1/MOTA) computed in the test.
- Kalman and kinematics unit tests (angular velocity from a known focal length; TTC).
- Replay on the 4 public clips (clean and degraded): track counts, lifetimes, fragmentation, compared with Phase 2's
  association; no crash.

DEVICE CHECKS (Mark, deferred): a person walking behind a parked car or a tree keeps the same id; a car turning keeps its
id; someone walking toward the phone shows "approaching" with a falling TTC; the predicted path leads the object.

IF IT FAILS, TRY: ByteTrack's two-stage association; an interacting-multiple-model filter (constant velocity + turn);
longer coasting with a stricter gate.

DON'T zoom or capture yet; don't drop unknown movers.

### PHASE 5 — Re-identification & the "new object" decision

GOAL: decide for each confirmed track whether it is a NEW object (never captured in this session), also when an object
leaves the view and comes back.

TASKS
1. Research and pin a small LiteRT appearance-embedding model whose licence allows this use (Phase 0 left the licence
   unverified); export it in the Python job; GPU with CPU fallback as in Phase 3.
2. Embedding per track from crops of the analysis frame, averaged over good views (sharp, unoccluded, not at the edge).
3. Session gallery: match a new track against earlier ones by class + appearance + spatio-temporal gating (where and when
   it left, how fast it was moving); a match inherits the old object's "captured" state.
4. "New object" event for Phase 6, at most once per object per session; diagnostics export of matches and rejections.

PROOF (automated): Python CI runs the shipped embedding model on a labelled re-id set (same vs different identity
separation, e.g. AUC / rank-1) and fails below a threshold; Kotlin golden tensors; unit tests of the gating and gallery
(re-entry matched, a different object of the same class not matched, nothing announced twice); replay on the public clips
(new-object events per clip).

DEVICE CHECKS (Mark, deferred): someone walks out of view and back in: "seen before", no second "new"; two people of
similar look: two objects.

IF IT FAILS, TRY: class + colour histogram + gating only; a general image embedding model.

DON'T store or upload embeddings or images beyond the session.

### PHASE 6 — Zoom-and-capture of new objects, distance and speed

GOAL: on a NEW object, zoom as far as keeps it in frame (never beyond optical), take a high-resolution still, crop it
around the predicted box, save it with metadata and a distance estimate, and return to survey mode.

TASKS
1. Zoom planner: the largest zoom ratio that keeps the predicted box (Phase 4) inside the frame at exposure time, given its
   position, velocity and direction, the zoom transition time (D-005: lens switch ≈ 340 ms, zoom apply ≈ 250 ms) and the
   capture latency; capped at the optical maximum (Phase 0: 2.5×, D-018 for the stills size).
2. Drive the zoom (CameraX), capture the still (ImageCapture at the largest JPEG size, 4096 × 3072 on this phone), crop
   around the predicted box (virtual zoom), return to the survey zoom; one capture at a time; a busy/cool-down policy.
3. Storage: MediaStore `Pictures/MotionScout/`, `YYYYMMDD_HHmmss_SSS_<class>_<trackId>.jpg`, EXIF + JSON sidecar (class,
   region, track, zoom, lens, focal length, box, predicted vs found box, distance, motion vector), Room DB session and
   capture log.
4. Distance from focal length + object pixel size + a class size prior (with its uncertainty); angular velocity → m/s and
   TTC → approach speed once the distance is known.

PROOF (automated): zoom-planner unit tests (slow centred object → optical max; fast or off-centre → lower; never above
optical; never a zoom that loses it on the synthetic path); prediction to exposure time; crop math; file naming and
sidecar schema; Room DB tests on the JVM; distance from a synthetic pinhole case; a replay simulation of capture
decisions on the public clips (one capture per object).

DEVICE CHECKS (Mark, deferred): a person walking across is captured once, framed, photo and sidecar in the gallery; time
from "new" to photo; survey zoom restored; distance plausible for a person at a known distance.

IF IT FAILS, TRY: capture at the survey zoom and crop only; fixed zoom steps (0.6×, 1×, 2.5×).

DON'T zoom beyond optical in the capture step; don't upload anything.

### PHASE 7 — Integration, performance and field test

GOAL: the whole chain (survey → motion → detection → tracking → re-id → capture) runs handheld for 10+ minutes without
dropping below the frame-rate targets or overheating, with a session log to review the captures.

TASKS: per-stage time and thermal budget (the GPU is shared by the change stage and the detectors); scheduling that backs
off under thermal pressure; a session/capture log screen from the Room DB; settings for the vocabulary and the main
thresholds; deprecated API clean-up; an end-to-end replay test; a field-test checklist.

PROOF (automated): end-to-end replay of the public clips through the whole chain (captures simulated); budget test on the
desktop (informational); CI green.

DEVICE CHECKS (Mark, deferred): a 10-minute street session: fps, thermal status, captures, false captures, missed movers.
