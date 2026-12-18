"""Merge final Android lightweighting results + recovered frame-MLP weights into results/frame_s7.json.

Run AFTER results/android_lightweight_s7.json and results/frame_mlp80_recovery.json exist and
weights/s7_frame_mlp80.pt has been recovered by scripts/recover_frame_mlp_stage7.py.
Idempotent: re-running re-applies the same fields.
"""
from __future__ import annotations
import json
from pathlib import Path
import numpy as np
import torch, torch.nn as nn

HERE = Path(__file__).resolve().parent; S7 = HERE.parents[0]; R = S7 / "results"; W = S7 / "weights"


class MLP(nn.Module):
    def __init__(self): super().__init__(); self.net = nn.Sequential(nn.Linear(80, 64), nn.ReLU(), nn.Linear(64, 32), nn.ReLU(), nn.Linear(32, 1))
    def forward(self, x): return torch.sigmoid(self.net(x)).squeeze(-1)


def main():
    fs = json.loads((R / "frame_s7.json").read_text(encoding="utf-8"))
    aj = json.loads((R / "android_lightweight_s7.json").read_text(encoding="utf-8"))
    rec = json.loads((R / "frame_mlp80_recovery.json").read_text(encoding="utf-8"))
    fme = aj["frame_mlp_eval"]
    fs["note"] = fs.get("note", "").replace("spritefright,charge", "spritefright,agent327")
    fs["note_correction"] = "NEW films are sintel,spring,cosmos,spritefright,agent327 (the earlier NEW candidate 'charge' was replaced by agent327 before evaluation; all NEW-film metrics are for agent327)."
    mlp = fs["models"]["distilled_mlp_80"]
    if "export" in mlp and "ons_fp32_bytes" not in mlp["export"]:
        old_export = mlp.pop("export", {}); old_err = mlp.pop("export_error", None)
        mlp["export_original_run_invalid"] = {"old_export": old_export, "old_export_error": old_err, "note": "Original frame-run export block raised RuntimeError (torch tensor .numpy() without detach) after training/eval and BEFORE torch.save(weights). A later fix script loaded a stale pre-existing frame_mlp80.pt (near-constant outputs; held-out distill-val F1 0.035) which invalidated the first Android runs. Old ONNX parity 10.18 was raw-logit vs sigmoid mismatch. Superseded by export + weights_recovery."}
    mlp["export"] = {
        "onnx_fp32_bytes": fme["onnx_fp32"]["bytes"], "onnx_int8_dynamic_bytes": fme["int8_dynamic"]["bytes"],
        "onnx_fp32_latency_ms_ort_cpu_200row_batch": fme["onnx_fp32"]["latency_ms_b1"], "onnx_int8_dynamic_latency_ms_ort_cpu_200row_batch": fme["int8_dynamic"]["latency_ms_b1"],
        "onnx_fp32_vs_torch_max_abs_diff": fme["onnx_fp32"]["max_abs_diff_vs_torch"], "int8_dynamic_vs_fp32_max_abs_diff": fme["int8_dynamic"]["max_abs_diff_vs_fp32"],
        "state_fp32_bytes_estimate": int(rec.get("n_params", 7297) * 4), "onnx_batch": "dynamic batch (Sigmoid output); latency = per ORT call on a 200-row batch (call-overhead dominated). Evaluated on recovered weights.",
        "heldout_distill_val": rec["heldout_distill_val"], "eval_metrics_by_variant": fme, "weights_sha256": rec["weights_sha256"], "weights_recovery_json": "results/frame_mlp80_recovery.json",
    }
    mlp["weights_recovery"] = {"script": "scripts/recover_frame_mlp_stage7.py", "reason": rec["reason"], "hyperparameters": rec["hyperparameters"], "train_seconds": rec["train_seconds"], "heldout_distill_val": rec["heldout_distill_val"], "weights_sha256": rec["weights_sha256"], "weights_bytes": rec["weights_bytes"], "original_new_film_metrics_note": rec["note_original_metrics"]}
    mlp["metrics_note"] = "NEW-film metrics above (mean_new_f1 .8057, P .8807, R .7597, FA .55/min, threshold .38) were measured in the original frame run using the in-memory trained model; NEW-film features were not persisted so they are not recomputed. Shipped weights/s7_frame_mlp80.pt are a deterministic CPU re-train from saved results/frame_distill_data.npz using identical code/seed/hyperparams, verified on held-out distill-val (F1 .8136). See weights_recovery."
    m = MLP(); m.load_state_dict(torch.load(W / "s7_frame_mlp80.pt", map_location="cpu", weights_only=True)); m.eval()
    fx = fs["mlp_fixture"]; Xf = np.array(fx["inputs"], dtype=np.float32)
    dd = np.load(R / "frame_distill_data.npz")
    assert np.allclose(Xf, np.round(dd["X"][:8].astype(np.float32), 6), atol=1e-6), "mlp_fixture inputs != round(X[:8],6)"
    with torch.no_grad(): p = m(torch.tensor(Xf)).numpy()
    fx["expected_prob"] = [round(float(v), 6) for v in p]
    fx["onnx_parity_max_abs_diff"] = fme["onnx_fp32"]["max_abs_diff_vs_torch"]
    fx["expected_prob_source"] = "recovered weights (scripts/recover_frame_mlp_stage7.py) evaluated on the rounded inputs above"
    fs["weights_recovery_summary"] = {"what": "weights/s7_frame_mlp80.pt (and its ONNX/int8/Android derivatives) were recovered by deterministic re-training from results/frame_distill_data.npz because the original frame run hit an export exception before torch.save; a stale pre-existing checkpoint had been shipped and caused first Android runs with val F1 0.035", "see": ["results/frame_mlp80_recovery.json", "results/android_lightweight_s7.json", "FRAME_SELECTION_REPORT.md", "DISTILLATION_REPORT.md", "FAILURE_ANALYSIS.md"], "original_new_film_metrics_kept": True, "heldout_distill_val": rec["heldout_distill_val"]}
    (R / "frame_s7.json").write_text(json.dumps(fs, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print("frame_s7.json updated bytes", (R / "frame_s7.json").stat().st_size, "fixture probs", fx["expected_prob"])


if __name__ == "__main__":
    main()
