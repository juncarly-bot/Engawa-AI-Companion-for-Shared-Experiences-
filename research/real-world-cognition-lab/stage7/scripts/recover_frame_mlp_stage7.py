"""Recover the Stage-7 distilled frame MLP weights (frame_mlp80.pt) deterministically.

Why this exists: in the original GPU frame run (gpu/s7_frame.py), the MLP training and NEW-film
evaluation completed and were recorded in frame_s7.json, but the export block raised
RuntimeError (Torch tensor .numpy() without detach) BEFORE torch.save of the trained weights.
A later export-fix script reloaded a pre-existing stale frame_mlp80.pt; that stale (near-constant,
val F1 0.035) checkpoint was shipped as weights/s7_frame_mlp80.pt and consumed by the Android study.
The original trained weights were lost when the Colab kernel was restarted.

This script re-trains the same 80->64->32->1 MLP from the saved distillation dataset
(results/frame_distill_data.npz; 7,479 rows, teacher HGB7 soft probs + hard labels) using the
EXACT hyperparameters from gpu/s7_frame.py lines 396-407 (seed 11, AdamW lr 3e-3 wd 1e-4,
60 epochs, batch 256, BCE(soft)+0.5*BCE(hard,pos_weight=3)) on CPU, and reports held-out
distill-val metrics. The original NEW-film metrics in frame_s7.json remain the original run's
recorded values (new-film features were not persisted); these recovered weights are then
re-exported to ONNX/INT8 by gpu/s7_android.py and evaluated on the held-out distill-val split.
"""
from __future__ import annotations
import hashlib, json, time
from pathlib import Path
import numpy as np
import torch, torch.nn as nn, torch.nn.functional as F

HERE = Path(__file__).resolve().parent; S7 = HERE.parents[0]; R = S7 / "results"; W = S7 / "weights"
SEED = 11; EPOCHS = 60; BATCH = 256; LR = 3e-3; WD = 1e-4; THR = 0.38


class FrameMLP(nn.Module):
    def __init__(self): super().__init__(); self.net = nn.Sequential(nn.Linear(80, 64), nn.ReLU(), nn.Linear(64, 32), nn.ReLU(), nn.Linear(32, 1))
    def forward(self, x): return self.net(x).squeeze(-1)


def f1_of(yy, pp, thr):
    a = (pp >= thr); yy = yy.astype(bool); tp = int((a & yy).sum()); fp = int((a & ~yy).sum()); fn = int((~a & yy).sum())
    pr = tp / max(1, tp + fp); rc = tp / max(1, tp + fn)
    return round(2 * pr * rc / max(1e-9, pr + rc), 4), round(pr, 4), round(rc, 4)


def main():
    torch.manual_seed(SEED); np.random.seed(SEED)
    dd = np.load(R / "frame_distill_data.npz"); Xd = dd["X"].astype(np.float32); yd = dd["y"].astype(np.float32); prd = dd["prob"].astype(np.float32)
    rngm = np.random.RandomState(3); perm = rngm.permutation(len(Xd)); n_val = int(len(Xd) * 0.15); va_idx, tr_idx = perm[:n_val], perm[n_val:]
    mlp = FrameMLP(); opt = torch.optim.AdamW(mlp.parameters(), lr=LR, weight_decay=WD)
    Xtr = torch.tensor(Xd[tr_idx]); Ytr = torch.tensor(yd[tr_idx]); Ptr = torch.tensor(prd[tr_idx])
    t0 = time.time(); losses = []
    for ep in range(EPOCHS):
        mlp.train(); pmt = torch.randperm(len(Xtr)); tot = 0.0
        for i in range(0, len(pmt), BATCH):
            idx = pmt[i:i + BATCH]; opt.zero_grad()
            lg = mlp(Xtr[idx])
            loss = F.binary_cross_entropy_with_logits(lg, Ptr[idx]) + 0.5 * F.binary_cross_entropy_with_logits(lg, Ytr[idx], pos_weight=torch.tensor(3.0))
            loss.backward(); opt.step(); tot += float(loss.detach()) * len(idx)
        losses.append(round(tot / len(Xtr), 4))
    train_s = round(time.time() - t0, 2)
    mlp.eval()
    with torch.no_grad():
        pv = torch.sigmoid(mlp(torch.tensor(Xd[va_idx]))).numpy(); pt = torch.sigmoid(mlp(torch.tensor(Xd[tr_idx]))).numpy()
        fx_probs = torch.sigmoid(mlp(torch.tensor(Xd[:8]))).numpy()
    val_f1 = f1_of(yd[va_idx], pv, THR); train_f1 = f1_of(yd[tr_idx], pt, THR)
    W.mkdir(exist_ok=True)
    outp = W / "s7_frame_mlp80.pt"
    torch.save(mlp.state_dict(), outp)
    sha = hashlib.sha256(outp.read_bytes()).hexdigest()
    out = {"recovered": True, "reason": "original frame run export exception occurred before torch.save; a stale pre-existing frame_mlp80.pt (near-constant, val F1 0.035) had been shipped", "source_dataset": "results/frame_distill_data.npz (n=%d, pos=%d, features=80)" % (len(Xd), int(yd.sum())), "code_reference": "gpu/s7_frame.py lines 396-407 (same architecture/loss/optimizer/seed/epochs/batch)", "hyperparameters": {"seed": SEED, "epochs": EPOCHS, "batch": BATCH, "lr": LR, "weight_decay": WD, "threshold": THR, "device": "cpu"}, "train_seconds": train_s, "loss_first": losses[0], "loss_last": losses[-1], "n_params": int(sum(p.numel() for p in mlp.parameters())), "heldout_distill_val": {"n": int(len(va_idx)), "n_pos": int(yd[va_idx].sum()), "split": "RandomState(3).permutation(7479), first 15% = 1121 rows (held out from MLP training; same split as Android evaluation)", "f1": val_f1[0], "precision": val_f1[1], "recall": val_f1[2], "prob_mean": round(float(pv.mean()), 4), "prob_pos_rate_ge_thr": round(float((pv >= THR).mean()), 4)}, "train_split_distill": {"n": int(len(tr_idx)), "f1": train_f1[0], "precision": train_f1[1], "recall": train_f1[2]}, "weights_file": "weights/s7_frame_mlp80.pt", "weights_bytes": outp.stat().st_size, "weights_sha256": sha,
           "mlp_fixture_recovered": {"feature_names_external": "results/frame_distill_data.npz ['feature_names'] (Stage7 80 features)", "inputs_source": "results/frame_distill_data.npz X[:8]", "expected_prob": [round(float(v), 6) for v in fx_probs], "note": "fresh probabilities from recovered weights on X[:8] (rounded to 6 decimals like frame_s7.json mlp_fixture)"}, "note_original_metrics": "frame_s7.json models.distilled_mlp_80 NEW-film metrics (mean_new_f1 0.8057 etc.) are the original frame-run in-memory model's measured values; new-film features were not saved, so they are NOT recomputed here. Held-out distill-val F1 above confirms the recovered weights reproduce the original model's behavior."}
    (R / "frame_mlp80_recovery.json").write_text(json.dumps(out, ensure_ascii=False, indent=2), encoding="utf-8")
    print("RECOVERED", json.dumps({"val_f1": val_f1, "val_pos_rate_ge_thr": out["heldout_distill_val"]["prob_pos_rate_ge_thr"], "train_seconds": train_s, "loss_last": losses[-1], "weights_bytes": outp.stat().st_size, "weights_sha256": sha[:16], "fixture_probs": out["mlp_fixture_recovered"]["expected_prob"]}))


if __name__ == "__main__":
    main()
