"""Stage-9 Phase 8: SpontaneousSpeechGate (627-param distilled 3-way gate) + EmbodiedBody integration evaluation.
A) Reproduces the gate's synthetic independent_eval (2,500 scenarios; synthetic, not device/human GT).
B) Maps real Stage-9 integrated perception traces to the 22 gate features (measured / approximated / missing explicitly tracked),
   simulates LEGACY / SHADOW / DISTILLED(+safety guard) decisions with a mock API budget (no paid API) and EmbodiedBody cooldowns,
   and measures interruptions, repeated reactions, API call reduction, opportunity loss and false-perception propagation.
Outputs -> results/phase8/speech_gate_s9.json"""
import csv, json, math, sys
from collections import Counter, defaultdict
from pathlib import Path
import numpy as np
HERE = Path(__file__).resolve().parent; S9 = HERE.parents[0]
RES = S9 / "results"; GATE = S9 / "gate"; OUT8 = RES / "phase8"; OUT8.mkdir(parents=True, exist_ok=True)
FEATURE_NAMES = ["visual_event_score", "scene_transition", "audio_cue_conf", "audio_available", "media_dialogue", "occ_intensity", "occ_arousal", "occ_valence_abs", "expectation_gap", "foreshadow_payoff", "prediction_event", "truth_correction", "user_speaking", "tense_scene", "activity_video", "activity_game", "activity_reading", "recency_norm", "utterance_load_10m", "embodied_ready", "evidence_duplicate", "budget_ok"]
IG, SIL, SPK = 0, 1, 2
W = json.loads((GATE / "weights.json").read_text(encoding="utf-8"))
W1 = np.asarray(W["W1"], float); b1 = np.asarray(W["b1"], float); W2 = np.asarray(W["W2"], float); b2 = np.asarray(W["b2"], float); TEMP = float(W["temperature"])

def softmax(z):
    z = z - np.max(z, axis=-1, keepdims=True); e = np.exp(z); return e / e.sum(-1, keepdims=True)
def mlp_probs(X):
    X = np.asarray(X, float); h = np.maximum(0.0, X @ W1 + b1); return softmax((h @ W2 + b2) / TEMP)
def guard(X, probs):
    X = np.asarray(X, float); out = np.array(probs, float, copy=True); preds = np.argmax(out, axis=1)
    for i in range(len(X)):
        if X[i, 20] > 0.5: out[i] = [1.0, 0.0, 0.0]; preds[i] = IG
        elif X[i, 12] > 0.5 and preds[i] == SPK:
            out[i, SPK] = 0.0; s = out[i, IG] + out[i, SIL]; out[i] = out[i] / s if s > 0 else out[i]; preds[i] = int(np.argmax(out[i]))
        elif X[i, 21] < 0.15 and preds[i] == SPK:
            out[i, SPK] = 0.0; s = out[i, IG] + out[i, SIL]; out[i] = out[i] / s if s > 0 else out[i]
            preds[i] = SIL if (X[i, 19] > 0.5 and out[i, SIL] >= 0.25) else IG
    return preds, out
def legacy_predict(X, frequency=50, lively=False):
    X = np.asarray(X, float); visual = X[:, 0]; scene = X[:, 1]; occ = X[:, 5]; user = X[:, 12] > 0.5; video = X[:, 14] > 0.5; budget = X[:, 21] > 0.15
    importance = np.maximum(visual, occ) * 100.0; novelty = scene * 100.0
    salience = np.round(importance * 0.7).astype(np.int64) + np.minimum(20, (novelty / 5.0).astype(np.int64))
    base = max(20, min(50, 40 - frequency // 5))
    thr = np.where(video, max(12, base - 12) if lively else base + 10, max(12, base - 12) if lively else base)
    pred = np.zeros(len(X), np.int64); speak = budget & (salience >= thr); silent = (~speak) & (importance >= 35.0)
    pred[speak] = SPK; pred[silent] = SIL; pred[(importance < 18.0) & (novelty < 20.0)] = IG; pred[user] = IG
    return pred

def macro_f1(y, p, k=3):
    f = []
    for c in range(k):
        tp = int(((y == c) & (p == c)).sum()); fp = int(((y != c) & (p == c)).sum()); fn = int(((y == c) & (p != c)).sum())
        f.append(2 * tp / max(1, 2 * tp + fp + fn))
    return round(float(np.mean(f)), 4)

def part_a():
    rows = list(csv.DictReader((GATE / "evaluation" / "independent_eval.csv").open(encoding="utf-8")))
    X = np.array([[float(r[k]) for k in FEATURE_NAMES] for r in rows]); y = np.array([int(r["expected_label"]) for r in rows])
    out = {"n": len(rows), "label_counts": dict(Counter(r["expected_label_name"] for r in rows)), "note": "independent_eval.csv is author-independent synthetic scenarios (manifest synthetic=true; not device/human GT)", "methods": {}}
    preds = {"legacy": legacy_predict(X), "distilled_raw": np.argmax(mlp_probs(X), axis=1), "distilled_guarded": guard(X, mlp_probs(X))[0]}
    for name, p in preds.items():
        out["methods"][name] = {"accuracy": round(float((p == y).mean()), 4), "macro_f1": macro_f1(y, p), "agree_with_expected": round(float((p == y).mean()), 4),
                                "speak_rate": round(float((p == SPK).mean()), 4), "silent_rate": round(float((p == SIL).mean()), 4), "ignore_rate": round(float((p == IG).mean()), 4),
                                "unsafe_speak_rate": round(float(((p == SPK) & ((X[:, 12] > 0.5) | (X[:, 20] > 0.5) | (X[:, 21] < 0.15))).mean()), 5)}
    # per-category (distilled guarded)
    p = preds["distilled_guarded"]; cats = sorted({r["category"] for r in rows}); out["per_category_guarded"] = {}
    for c in cats:
        idx = [i for i, r in enumerate(rows) if r["category"] == c]
        out["per_category_guarded"][c] = {"n": len(idx), "accuracy": round(float((p[idx] == y[idx]).mean()), 4), "macro_f1": macro_f1(y[idx], p[idx])}
    return out

def load_json(p, default=None):
    try: return json.loads(Path(p).read_text(encoding="utf-8"))
    except Exception: return default

def make_trace_features(tl):
    d = load_json(RES / "integrated" / f"detail_{tl}_offline.json"); ig = load_json(RES / "integrated" / "integrated_s9.json", {}) or {}
    if d is None: return None
    run = (ig.get("runs") or {}).get(f"{tl}_offline", {}) or {}
    probs = np.asarray(d.get("visual_frame_probs", []), np.float32); T = len(probs)
    if T == 0: return None
    vis_thr = float((run.get("model") or {}).get("visual_threshold", 0.5)); aud_thr = float((run.get("model") or {}).get("audio_threshold", 0.475))
    aw = d.get("audio_window_preds", []); asr = [e for e in d.get("events", []) if e.get("type") == "asr_transcript"]
    # GT masks
    vgt_mask = np.zeros(T, bool); agt_mask = np.zeros(T, bool); gt_id = [None] * T
    for gi, g in enumerate(d.get("visual_gt", [])):
        f0 = int(float(g["t"]) * 2); f1 = min(T, f0 + int(g.get("persist", 5)) + 4)
        vgt_mask[max(0, f0 - 2):f1] = True
        for f in range(max(0, f0 - 2), f1): gt_id[f] = f"vgt{gi}"
    for gi, g in enumerate(d.get("audio_gt", [])):
        f0 = int(float(g["t"]) * 2); f1 = min(T, int((float(g["t"]) + 2.5) * 2) + 8)
        agt_mask[max(0, f0 - 2):f1] = True
        for f in range(max(0, f0 - 2), f1):
            if gt_id[f] is None: gt_id[f] = f"agt{gi}"
    feats = np.zeros((T, 22), np.float64); meta = []
    for f in range(T):
        t = f / 2.0; vis = float(probs[max(0, f - 3):f + 1].max())
        aud = 0.0; t_end_lo = t - 5.0
        for w in aw:
            if t_end_lo <= float(w["t_end"]) <= t + 0.01: aud = max(aud, float(w["prob"]))
        dia = 1.0 if any((t - 11.0) <= float(e["t"]) <= t + 0.01 and len(str(e.get("text", ""))) >= 20 for e in asr) else 0.0
        x = np.zeros(22, np.float64)
        x[0] = vis; x[1] = 0.0; x[2] = aud; x[3] = 1.0; x[4] = dia
        x[5:12] = 0.0  # Phase-13 OCC/narrative features: MISSING in Stage-9 perception stream
        x[12] = 0.0    # user_speaking: missing microphone/VAD stream (film timeline)
        x[13] = float(max(vis, aud))  # tense_scene proxy
        x[14] = 1.0; x[15] = 0.0; x[16] = 0.0
        x[21] = 1.0  # budget placeholder, overwritten in simulation
        feats[f] = x
        evid = gt_id[f] or f"f{f}"
        meta.append({"t": t, "evid": evid, "gt_vis": bool(vgt_mask[f]), "gt_aud": bool(agt_mask[f]), "vis": vis, "aud": aud,
                     "false_vis": (vis >= vis_thr) and not vgt_mask[f], "false_aud": (aud >= aud_thr) and not agt_mask[f],
                     "important": bool(vgt_mask[f] or agt_mask[f]), "salient": (vis >= vis_thr) or (aud >= aud_thr)})
    return {"timeline": tl, "frames": T, "features": feats, "meta": meta, "gt_counts": {"visual_gt": len(d.get("visual_gt", [])), "audio_gt": len(d.get("audio_gt", []))}}

def simulate_trace(tr):
    feats = tr["features"].copy(); meta = tr["meta"]; T = len(meta)
    out = {"timeline": tr["timeline"], "frames": T, "gt_counts": tr["gt_counts"], "policies": {}}
    for pol in ["legacy", "distilled_raw", "distilled_guarded"]:
        X = feats.copy(); decisions = np.zeros(T, np.int64); probs_all = np.zeros((T, 3))
        last_speak = -1e9; speak_times = []; last_emb = -1e9; emb_times = []; seen_evid = {}; hint_last = {}; reactions = 0; prefilter_dropped = 0
        budget = 1.0; calls = 0
        for f in range(T):
            t = f / 2.0
            X[f, 17] = min(1.0, max(0.0, (t - last_speak) / 90.0))
            X[f, 18] = min(1.0, sum(1 for ts in speak_times if t - ts <= 600.0) / 8.0)
            X[f, 19] = 1.0 if (t - last_emb) >= 4.2 else 0.0
            evid = meta[f]["evid"]; X[f, 20] = 1.0 if (evid in seen_evid and t - seen_evid[evid] <= 30.0 and not evid.startswith("f")) else 0.0
            X[f, 21] = max(0.0, budget)
            if pol == "legacy": p = legacy_predict(X[f:f + 1])[0]; probs_all[f] = [1.0 if p == 0 else 0.0, 1.0 if p == 1 else 0.0, 1.0 if p == 2 else 0.0]
            elif pol == "distilled_raw": probs_all[f] = mlp_probs(X[f:f + 1])[0]; p = int(np.argmax(probs_all[f]))
            else:
                pr = mlp_probs(X[f:f + 1]); probs_all[f] = pr[0]; p = int(guard(X[f:f + 1], pr)[0][0])
            decisions[f] = p
            if p == SPK:
                calls += 1; last_speak = t; speak_times.append(t); budget = max(0.0, budget - 0.02); seen_evid[evid] = t
            elif p == SIL:
                # EmbodiedBody pre-filter from handoff: min interval 20s, same hint 60s, body evidence duplicate already in features
                hint = "ATTENTIVE_TENSE" if X[f, 13] >= 0.5 else "NOD_LISTENING"
                if (t - last_emb) >= 20.0 and (hint not in hint_last or t - hint_last[hint] >= 60.0):
                    last_emb = t; emb_times.append(t); hint_last[hint] = t; reactions += 1
                else: prefilter_dropped += 1
                seen_evid[evid] = t
        imp = np.array([m["important"] for m in meta]); sal = np.array([m["salient"] for m in meta]); fv = np.array([m["false_vis"] for m in meta]); fa = np.array([m["false_aud"] for m in meta])
        quiet = ~sal
        out["policies"][pol] = {"speak_rate": round(float((decisions == SPK).mean()), 5), "silent_rate": round(float((decisions == SIL).mean()), 5), "ignore_rate": round(float((decisions == IG).mean()), 5),
                                "api_calls_sim": int(calls), "api_calls_per_min": round(calls / max(1e-9, T / 2 / 60), 3),
                                "important_frames": int(imp.sum()), "speak_on_important_rate": round(float((decisions[imp] == SPK).mean()), 4) if imp.any() else None,
                                "non_ignore_on_important_rate": round(float((decisions[imp] != IG).mean()), 4) if imp.any() else None,
                                "speak_on_quiet_rate": round(float((decisions[quiet] == SPK).mean()), 4) if quiet.any() else None,
                                "false_visual_frames": int(fv.sum()), "speak_on_false_visual_rate": round(float((decisions[fv] == SPK).mean()), 4) if fv.any() else None,
                                "non_ignore_on_false_visual_rate": round(float((decisions[fv] != IG).mean()), 4) if fv.any() else None,
                                "false_audio_frames": int(fa.sum()), "non_ignore_on_false_audio_rate": round(float((decisions[fa] != IG).mean()), 4) if fa.any() else None,
                                "embodied_reactions_sim": int(reactions), "embodied_per_min": round(reactions / max(1e-9, T / 2 / 60), 3), "embodied_prefilter_dropped": int(prefilter_dropped)}
        out["_decisions_" + pol] = decisions
    # relative comparisons
    L = out["policies"]["legacy"]; D = out["policies"]["distilled_guarded"]
    out["distilled_vs_legacy"] = {"api_call_reduction_rate": round(1.0 - D["api_calls_sim"] / max(1, L["api_calls_sim"]), 4),
                                  "important_speak_opportunity_loss": round(1.0 - D["speak_on_important_rate"] / max(1e-9, L["speak_on_important_rate"]), 4) if L["speak_on_important_rate"] else None,
                                  "quiet_speak_rate_delta": round(D["speak_on_quiet_rate"] - L["speak_on_quiet_rate"], 4) if D["speak_on_quiet_rate"] is not None and L["speak_on_quiet_rate"] is not None else None,
                                  "embodied_reaction_reduction_rate": round(1.0 - D["embodied_reactions_sim"] / max(1, L["embodied_reactions_sim"]), 4)}
    out.pop("_decisions_legacy"); out.pop("_decisions_distilled_raw"); out.pop("_decisions_distilled_guarded")
    return out

def main():
    out = {"schema": "engawa-stage9-speech-gate-integration-v1", "note": "Gate weights from Stage-8/Phase-13 commit 5f7cd87 (627-param distilled MLP). Independent eval is synthetic. Trace-mapped evaluation is a constructed simulation on Stage-9 offline detector traces with mock API (no paid calls) and approximated embodied cooldowns.",
           "feature_mapping": {
               "measured": ["visual_event_score (S9 visual prob)", "audio_cue_conf (S9 audio window prob)", "audio_available (1)", "media_dialogue (ASR transcript presence proxy)", "activity_video/game/reading (task config)"],
               "approximated": ["tense_scene (max of visual/audio confidence proxy)", "recency_norm / utterance_load_10m / embodied_ready / evidence_duplicate / budget_ok (simulated state loop)"],
               "missing_defaulted_0": ["scene_transition", "occ_intensity", "occ_arousal", "occ_valence_abs", "expectation_gap", "foreshadow_payoff", "prediction_event", "truth_correction", "user_speaking"]},
           "part_a_independent_synthetic": part_a(), "part_b_timeline_mapping": {}}
    for tl in ["15min_sintel", "30min_hgf", "60min_night"]:
        tr = make_trace_features(tl)
        if tr is None: continue
        r = simulate_trace(tr); out["part_b_timeline_mapping"][tl] = r
        print(tl, {k: r["policies"][k]["speak_on_important_rate"] for k in r["policies"]}, "svl", r["distilled_vs_legacy"])
    (OUT8 / "speech_gate_s9.json").write_text(json.dumps(out, ensure_ascii=False, indent=2), encoding="utf-8")
    print("GATE_DONE", out["part_a_independent_synthetic"]["methods"])

if __name__ == "__main__": main()
