"""Stage-9 Phase 0: re-audit Stage-8 final artifacts and re-verify HGB8 with FULL-PRECISION fixture inputs.
Recomputes the 8 fixture clips (Sintel, start=792, 8 important events) from the SHA-verified Sintel film using the
exact Stage-8 extraction logic, then reloads s8_vis_hgb.pkl and compares predictions with the Stage-8 recorded expected hgb8."""
import json, pickle, sys, time
from pathlib import Path
import numpy as np, torch
sys.path.insert(0, "/content/s9_code")
import s9_common as C, s9_s8_compat as S8

OUT = C.OUT / "phase0"; OUT.mkdir(parents=True, exist_ok=True)
device = "cuda" if torch.cuda.is_available() else "cpu"
t0 = time.time()
fx = json.loads((C.INPUTS / "baseline_stage8" / "visual_fixture.json").read_text(encoding="utf-8"))
keys = [tuple(k) for k in fx["keys"]]
X_round = np.asarray(fx["inputs_X8"], dtype=np.float32)
exp_h = np.asarray(fx["expected"]["hgb8"], dtype=np.float32)
hgb = pickle.load(open(C.INPUTS / "weights_baseline_s8" / "s8_vis_hgb.pkl", "rb"))

# Baseline check with rounded fixture inputs (reproduces Stage-8 fail .0296)
pr_round = hgb.predict_proba(X_round.reshape(-1, S8.D8))[:, 1].reshape(len(keys), 24).astype(np.float32)
diff_round = float(np.max(np.abs(pr_round - exp_h)))
C.log(f"rounded fixture max_abs_diff vs expected hgb8 = {diff_round:.6f}")

# Recompute the 8 clips from Sintel with full-precision features
film = C.find_media("sintel"); assert film is not None, "sintel.mp4 missing"
frames = C.frames_ffmpeg(film)
C.log(f"sintel frames {frames.shape}")
embedder = S8.make_embedder(device)
clip_meta = []
X_full = np.zeros((len(keys), 24, S8.D8), dtype=np.float32)
cnn0 = None
for i, (film_k, start, ev) in enumerate(keys):
    assert film_k == "sintel" and int(start) == 792
    clip, onset = S8.make_clip_s8(frames, None, int(start), ev)
    embs = embedder(clip)
    X7, X8, cn = S8.extract_all(clip, embs)
    X_full[i] = X8
    if i == 0: cnn0 = cn[:4]
    d = float(np.max(np.abs(X8 - X_round[i])))
    clip_meta.append({"key": [film_k, int(start), ev], "onset": int(onset), "max_abs_diff_vs_rounded_fixture": d})
    C.log(f"clip {i} {ev}: recomputed X8, max diff vs rounded fixture = {d:.6g}")
pr_full = hgb.predict_proba(X_full.reshape(-1, S8.D8))[:, 1].reshape(len(keys), 24).astype(np.float32)
diff_full = float(np.max(np.abs(pr_full - exp_h)))
C.log(f"full-precision fixture max_abs_diff vs expected hgb8 = {diff_full:.8f}")

res = {"schema": "engawa-stage9-phase0-audit-v1", "stage8_commit": "7b54684",
       "hgb8_fixture": {"rounded_inputs_max_abs_diff": diff_round, "full_precision_max_abs_diff": diff_full,
                        "tolerance": 1e-4, "rounded_pass": diff_round < 1e-4, "full_precision_pass": diff_full < 1e-4,
                        "clips": clip_meta, "note": "full-precision inputs recomputed from SHA-verified Sintel film (2fps 160x90, Stage-8 make_clip logic); expected hgb8 is the Stage-8 recorded probability (6-decimal JSON)"},
       "elapsed_s": round(time.time() - t0, 1)}
C.sj(OUT / "phase0_audit_hgb8.json", res)
# save full-precision fixture for SHA + reuse (expected hgb8 + full-precision X8 for the 8 clips + CNN first-4 frames)
np.savez_compressed(OUT / "visual_fixture_full.npz", keys=np.array(keys, dtype=object), inputs_X8=X_full, expected_hgb8=exp_h, cnn_inputs_0_4=cnn0)
C.sj(OUT / "visual_fixture_full_meta.json", {"keys": keys, "inputs_X8_sha256_note": "float32 arrays in npz", "max_abs_diff_hgb8": diff_full, "rounded_max_abs_diff_hgb8": diff_round})
print("PHASE0_DONE=" + json.dumps({"rounded_diff": round(diff_round, 6), "full_diff": diff_full, "full_pass": diff_full < 1e-4}))
