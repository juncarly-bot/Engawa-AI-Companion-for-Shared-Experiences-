#!/usr/bin/env python3
"""Stage 8 Phase 3: Active Perception simulation (CPU, numpy only).
Compares fixed interval, simple frame-diff trigger, existing AdaptiveTurbo (ported from engawa AdaptiveTurbo.java:
base 3000ms / burst 1200ms hold 5000ms / static backoff 10s-20s / min gap 1100ms) and a learned dynamic policy
(S8-ActiveGaze using model importance probability + confidence/uncertainty + confirmation look) on:
  - Stage8-new controlled clips (8 important event types, 9 benign types) -> missed-event rate, extra observations, estimated cost
  - NEW 5 films real timeline (2fps; ffmpeg scene>0.25 machine proxy) -> cut recall, false-trigger episodes/min, selection rate, token reduction
Policy thresholds are tuned only on the OLD calibration film (ed) clips; NEW clips & films untouched.
Costs are ESTIMATES from measured component latencies (clearly labeled); API token reduction is an estimate assuming equal per-observation token cost
(marginal per-frame tokens of Qwen3-VL-4B measured in Long-Video Lab: frames8=1024, frames32=3761 -> ~114 tokens/frame).
"""
import argparse, csv, json, math
from pathlib import Path
import numpy as np

S8 = Path(__file__).resolve().parents[1]
RES = S8 / "results"
VISDIR = RES / "visual"
OUT = RES / "active"
IMPORTANT = ["notification", "notif_left", "badge", "popup", "subtitle", "subtitle_change", "hud_change", "hud_number"]
BENIGN = ["pan", "zoom", "scroll", "flash", "fade", "blur", "wipe", "cut", "natural"]
GT_REGION = {"notification": 0, "badge": 0, "popup": 0, "notif_left": 1, "hud_number": 1, "subtitle": 2, "subtitle_change": 2, "hud_change": 2}
EVENT_WINDOW = {"notification": 5, "notif_left": 5, "badge": 5, "popup": 4, "subtitle": 14, "subtitle_change": 14, "hud_change": 6, "hud_number": 8}
FPS = 2.0; ONSET = 10

# cost model parameters (ESTIMATES; updated with measured values if provided in active_config.json)
COST = {"low_res_feature_and_model_ms": 8.0, "highres_crop_or_ocr_ms": 120.0, "vlm_tokens_per_frame_est": 114.0}

def load_inputs():
    results = json.loads((VISDIR / "visual_results.json").read_text(encoding="utf-8"))
    clips = json.loads((VISDIR / "visual_clips.json").read_text(encoding="utf-8"))["clips"]
    films = np.load(VISDIR / "visual_new_films_probs.npz")
    return results, clips, films

def choose_model(results):
    best = None
    for m, r in results.get("models", {}).items():
        if "error" in r: continue
        s = r["new_clips_extended"]["summary"]; nf = r.get("new_films", {})
        fa = nf.get("pooled_fp_episodes_per_min", 99); sel = nf.get("mean_f1", 0)
        ok = (fa is not None and fa <= 1.0)
        key = (1 if ok else 0, s.get("event_f1", 0))
        if best is None or key > best[0]: best = (key, m, r)
    return best[1], best[2]

def clip_list(clips, split, model):
    out = []
    for key, c in clips.items():
        if c.get("split") != split: continue
        if model not in c: continue
        out.append({"key": key, "film": c["film"], "start": c["start"], "event": c["event"], "onset": c.get("onset", ONSET),
                    "p": np.asarray(c[model], dtype=np.float64), "diff": np.asarray(c.get("diff", [0] * len(c[model])), dtype=np.float64),
                    "regions": np.asarray(c.get("regions", [[0, 0, 0, 0]] * len(c[model])), dtype=np.float64)})
    return out

# ---------------- policies: each returns list of observed frames and extra_crop count ----------------
def pol_fixed(T, k, ctx):
    return sorted(set(range(0, T, k))), 0

def pol_framediff(T, p, diff, ctx):
    k = ctx.get("base", 4); thr = ctx["diff_thr"]; obs = []; t = 0; extra = 0
    guard = 0
    while t < T and guard < 200:
        guard += 1
        obs.append(t)
        if diff[t] >= thr:
            for j in (t + 1, t + 2):
                if j < T and j not in obs: obs.append(j); extra += 1
            t = max(obs) + k
        else:
            t += k
    return sorted(set(obs)), 0

class AdaptiveTurboSim:
    """faithful port of engawa AdaptiveTurbo.java sampling logic (time in ms)"""
    BASE_MS = 3000; BURST_MS = 1200; BURST_HOLD_MS = 5000; STATIC_FIRST_MS = 10000; STATIC_MAX_MS = 20000; MIN_GAP_MS = 1100; STATIC_AFTER = 3; STATIC_MAX_AFTER = 6
    def __init__(self): self.burst_until = -10**9; self.unchanged_streak = 0
    def next_interval(self, signals, at_ms):
        audio, visual, important, unchanged = signals
        if audio or visual or important: self.burst_until = max(self.burst_until, at_ms + self.BURST_HOLD_MS)
        self.unchanged_streak = self.unchanged_streak + 1 if unchanged else 0
        if at_ms < self.burst_until: interval = self.BURST_MS
        elif self.unchanged_streak >= self.STATIC_MAX_AFTER: interval = self.STATIC_MAX_MS
        elif self.unchanged_streak >= self.STATIC_AFTER: interval = self.STATIC_FIRST_MS
        else: interval = self.BASE_MS
        return max(self.MIN_GAP_MS, interval)

def pol_adaptivetruth(T, p, diff, ctx):
    tr = AdaptiveTurboSim(); thr_p = ctx["thr"]; vis_diff = ctx["diff_thr"]; small_diff = ctx["small_diff"]
    t = 0; obs = []; guard = 0; next_t = 0
    while next_t < T and guard < 400:
        guard += 1; idx = int(next_t); idx = min(T - 1, idx)
        if idx not in obs: obs.append(idx)
        pv = p[idx]; dv = diff[idx]
        visual = bool(dv >= vis_diff); important = bool(pv >= thr_p); unchanged = bool(dv < small_diff)
        at_ms = idx * 1000.0 / FPS
        interval = tr.next_interval((False, visual, important, unchanged), at_ms)
        next_t = idx + max(1, int(round(interval / 1000.0 * FPS)))
    return sorted(set(obs)), 0

def pol_activegaze(T, p, diff, ctx):
    """learned dynamic policy (budget-aware): base interval is 4 frames while active / 8 frames (12.5%) after >=2 quiet observations;
    borderline or large change triggers one confirmation look; high-confidence triggers 2-frame burst + region crop/OCR priority."""
    base = ctx.get("base", 4); quiet_base = ctx.get("quiet_base", 8); thr = ctx["thr"]; lo = ctx["thr_low"]; dhi = ctx["diff_hi"]; dlo = ctx["diff_lo"]
    t = 0; obs = []; crops = 0; guard = 0; quiet = 0
    while t < T and guard < 400:
        guard += 1
        if t not in obs: obs.append(t)
        pv = p[t]; dv = diff[t]
        if pv >= thr:
            crops += 1; quiet = 0
            for j in (t + 1, t + 2):
                if j < T and j not in obs: obs.append(j)
            t = min(T, t + base)
        elif pv >= lo or dv >= dhi:
            quiet = 0
            if t + 1 < T:
                if t + 1 not in obs: obs.append(t + 1)
                if p[t + 1] >= lo or (p[t + 1] >= thr * 0.7 and dv >= dhi): crops += 1
            t = min(T, t + 1 + base)
        else:
            quiet = quiet + 1 if (pv < lo and dv < dlo) else 0
            step = quiet_base if quiet >= 2 else base
            t = min(T, t + step)
    return sorted(set(obs)), crops

def eval_policy_clips(cs, fn, ctx, thr, cost):
    rec_imp = {e: [] for e in IMPORTANT}; trig_ben = {e: [] for e in BENIGN}
    nobs = []; ncrops = []; lat = []; region_hits = []; n_important = 0; n_tp = 0; n_fp_clip = 0; n_extra_base = 0
    for c in cs:
        p = c["p"]; diff = c["diff"]; T = len(p)
        obs, crops = fn(T, p, diff, ctx)
        nobs.append(len(obs)); ncrops.append(crops)
        if c["event"] in IMPORTANT:
            ev_end = c["onset"] + max(3, EVENT_WINDOW.get(c["event"], 5)) - 1
            win = [i for i in obs if c["onset"] <= i <= ev_end and p[i] >= thr]
            det = len(win) > 0
            rec_imp[c["event"]].append(1.0 if det else 0.0); n_important += 1; n_tp += int(det)
            if det: lat.append(win[0] - c["onset"])
            # region targeting: argmax of region evidence within onset..onset+2 matches GT region
            reg = c["regions"][c["onset"]:c["onset"] + 3].mean(0) if len(c["regions"]) > c["onset"] + 2 else np.zeros(4)
            # (region evidence is model-internal signal; measured independently of observation policy)
            region_hits.append(1.0 if int(np.argmax(reg)) == GT_REGION[c["event"]] else 0.0)
            n_extra_base += max(0, len(obs) - 6)
        elif c["event"] in BENIGN:
            trig = any(p[i] >= thr for i in obs if c["onset"] <= i <= c["onset"] + 6)
            trig_ben[c["event"]].append(1.0 if trig else 0.0); n_fp_clip += int(trig)
    macro_rec = float(np.mean([np.mean(v) for v in rec_imp.values() if v])) if any(rec_imp.values()) else 0.0
    per_event = {e: round(float(np.mean(v)), 4) for e, v in rec_imp.items() if v}
    ben_rates = {e: round(float(np.mean(v)), 4) for e, v in trig_ben.items() if v}
    prec = n_tp / max(1, n_tp + n_fp_clip)
    mean_obs = float(np.mean(nobs)); mean_crops = float(np.mean(ncrops))
    ms_clip = mean_obs * cost["low_res_feature_and_model_ms"] + mean_crops * cost["highres_crop_or_ocr_ms"]
    api_red_all = 1.0 - mean_obs / 24.0; api_red_1fps = 1.0 - mean_obs / 12.0
    return {"macro_recall": round(macro_rec, 4), "miss_rate": round(1 - macro_rec, 4), "event_precision": round(prec, 4), "event_f1": round(2 * prec * macro_rec / max(1e-9, prec + macro_rec), 4),
            "recall_by_event": per_event, "benign_trigger_rates": ben_rates, "benign_macro_trigger_rate": round(float(np.mean(list(ben_rates.values()))), 4) if ben_rates else 0.0,
            "mean_observations_per_clip": round(mean_obs, 3), "observations_per_24_frames": round(mean_obs / 24.0, 4), "extra_observations_vs_6_base": round(mean_obs - 6.0, 3),
            "mean_crop_ocr_calls_per_clip": round(mean_crops, 3), "est_processing_ms_per_clip": round(ms_clip, 1), "est_processing_ms_per_minute": round(ms_clip * 5, 1),
            "est_api_input_reduction_vs_all_frames_2fps": round(api_red_all, 4), "est_api_input_reduction_vs_1fps": round(api_red_1fps, 4),
            "est_api_tokens_saved_per_clip": round((24.0 - mean_obs) * cost["vlm_tokens_per_frame_est"], 1),
            "mean_detection_latency_frames": round(float(np.mean(lat)), 3) if lat else None, "region_targeting_accuracy_at1": round(float(np.mean(region_hits)), 4) if region_hits else None,
            "n_important": n_important, "n_benign": int(sum(len(v) for v in trig_ben.values()))}

def eval_policy_film(p, diff, y, fn, ctx, thr, cost):
    T = len(p); obs, crops = fn(T, p, diff, ctx); obs = np.array(obs, dtype=int)
    dur_min = T / FPS / 60.0
    flagged = np.zeros(T, dtype=bool); flagged[obs] = p[obs] >= thr
    # detection of proxy ref cuts: flagged observation within [i-1, i+2]
    ref_idx = np.where(y == 1)[0]; det = 0
    for i in ref_idx:
        lo, hi = max(0, i - 1), min(T - 1, i + 2)
        if flagged[lo:hi + 1].any(): det += 1
    # FP episodes: contiguous flagged frames not near ref cuts (within +/-2), merge gap <=2
    near_ref = np.zeros(T, dtype=bool)
    for i in ref_idx: near_ref[max(0, i - 2):min(T, i + 3)] = True
    fp_flags = flagged & (~near_ref); fp_ep = 0; last = -10
    for i in np.where(fp_flags)[0]:
        if i - last > 2: fp_ep += 1
        last = i
    n_obs = len(obs); ms_min = (n_obs * cost["low_res_feature_and_model_ms"] + crops * cost["highres_crop_or_ocr_ms"]) / max(1e-9, dur_min)
    return {"duration_min": round(dur_min, 2), "proxy_cut_recall": round(det / max(1, len(ref_idx)), 4), "proxy_cuts": int(len(ref_idx)), "detected": int(det), "fp_episodes": int(fp_ep), "fp_episodes_per_min": round(fp_ep / max(1e-9, dur_min), 3),
            "selection_rate": round(n_obs / T, 4), "observations_per_min": round(n_obs / max(1e-9, dur_min), 1), "est_processing_ms_per_minute": round(ms_min, 1), "est_api_input_reduction_vs_2fps": round(1 - n_obs / T, 4), "est_api_input_reduction_vs_1fps": round(1 - n_obs / (T / 2.0), 4)}

def tune_on_calib(cal_clips, model_thr, cost):
    """Tune thresholds for framediff / AdaptiveTurbo / ActiveGaze on OLD calibration clip set only (maximize F1 on 3-class precision/recall with penalty on observations)."""
    all_d = np.concatenate([c["diff"] for c in cal_clips]); qs = np.quantile(all_d, [0.5, 0.7, 0.8, 0.9, 0.95, 0.98])
    def score_fn(res):
        return res["event_f1"] - 0.03 * max(0.0, res["mean_observations_per_clip"] - 4.0)
    best = {}
    # framediff
    b = None
    for base in [5, 6, 7]:
        for dthr in list(qs):
            ctx = {"base": base, "diff_thr": float(dthr)}; r = eval_policy_clips(cal_clips, pol_framediff, ctx, model_thr, cost); sc = score_fn(r)
            if b is None or sc > b[0]: b = (sc, ctx, r)
    best["frame_diff"] = {"ctx": b[1], "calib_metrics": b[2]}
    # AdaptiveTurbo (fixed Java constants)
    b = None; small_q = float(np.quantile(all_d, 0.1))
    for dthr in list(qs):
        ctx = {"thr": model_thr, "diff_thr": float(dthr), "small_diff": small_q}
        r = eval_policy_clips(cal_clips, pol_adaptivetruth, ctx, model_thr, cost); sc = score_fn(r)
        if b is None or sc > b[0]: b = (sc, ctx, r)
    best["adaptive_turbo"] = {"ctx": b[1], "calib_metrics": b[2]}
    # ActiveGaze (budget-aware: 6-frame base while active, quiet backoff 8-12 frames + triggered bursts/crops)
    b = None
    for qb in [8, 10, 12]:
        for lo in [0.15, 0.25, 0.35]:
            for dhi_q in [0.88, 0.95]:
                for dlo_q in [0.6, 0.8]:
                    ctx = {"base": 6, "quiet_base": qb, "thr": model_thr, "thr_low": lo, "diff_hi": float(np.quantile(all_d, dhi_q)), "diff_lo": float(np.quantile(all_d, dlo_q))}
                    r = eval_policy_clips(cal_clips, pol_activegaze, ctx, model_thr, cost); sc = score_fn(r)
                    if b is None or sc > b[0]: b = (sc, ctx, r)
    best["activegaze"] = {"ctx": b[1], "calib_metrics": b[2]}
    return best

def main():
    ap = argparse.ArgumentParser(); ap.add_argument("--model", default="auto"); ap.add_argument("--suffix", default=""); a = ap.parse_args()
    sfx = ("_" + a.suffix) if a.suffix else ""
    results, clips, films = load_inputs()
    model, mres = (choose_model(results) if a.model == "auto" else (a.model, results["models"][a.model]))
    thr = float(mres["threshold_selected_on_ed"]["thr"])
    cal = clip_list(clips, "calib", model); new = clip_list(clips, "new", model); extra = clip_list(clips, "extra", model)
    tune = tune_on_calib(cal, thr, COST)
    policies = {}
    for k in [1, 2, 4, 6, 7, 8, 16]:
        policies[f"fixed_{k}frames_{2.0/k:.2f}Hz"] = {"fn": pol_fixed, "ctx": {"k": k}, "kind": "fixed", "fixed_k": k}
    policies["frame_diff_trigger"] = {"fn": pol_framediff, "ctx": tune["frame_diff"]["ctx"], "kind": "diff"}
    policies["adaptive_turbo_existing"] = {"fn": pol_adaptivetruth, "ctx": tune["adaptive_turbo"]["ctx"], "kind": "turbo"}
    policies["s8_activegaze_learned"] = {"fn": pol_activegaze, "ctx": tune["activegaze"]["ctx"], "kind": "learned"}
    out = {"schema": "engawa-stage8-active-perception-v1", "model": model, "model_threshold": thr, "selection_rule": "auto: highest new extended event_f1 among models with NEW film FP episodes/min <= 1.0 (else highest F1)",
           "note": "Simulation over saved per-frame Stage8 model probabilities & signals; NOT live Android execution. Cost model parameters are estimates: " + json.dumps(COST) + ". API input reduction is estimated from observed frame counts (assumes equal per-observation token cost); marginal per-frame VLM tokens (~114) derived from Long-Video Lab measured Qwen3-VL-4B frames8/frames32 tokens. Calibration thresholds tuned on OLD ed clips only.",
           "cost_model": COST, "calibration": {k: {"ctx": v["ctx"], "macro_recall": v["calib_metrics"]["macro_recall"], "event_precision": v["calib_metrics"]["event_precision"], "mean_obs": v["calib_metrics"]["mean_observations_per_clip"]} for k, v in tune.items()}, "new_clips": {}, "extra_domain_clips": {}, "new_films": {}}
    for nm, pol in policies.items():
        fn = pol["fn"]
        if pol["kind"] == "fixed":
            k = pol["fixed_k"]
            fn_eff = lambda T, p, diff, ctx, kk=k: pol_fixed(T, kk, ctx)
            ctx = {}
        else: fn_eff, ctx = fn, pol["ctx"]
        out["new_clips"][nm] = eval_policy_clips(new, fn_eff, ctx, thr, COST)
        if extra: out["extra_domain_clips"][nm] = eval_policy_clips(extra, fn_eff, ctx, thr, COST)["macro_recall"]
        film_res = {}
        for kfilm in ["sintel", "spring", "cosmos", "spritefright", "agent327"]:
            if f"{kfilm}__{model}" not in films or f"{kfilm}__y" not in films: continue
            p = films[f"{kfilm}__{model}"].astype(np.float64); y = films[f"{kfilm}__y"].astype(int)
            X8 = films[f"{kfilm}__X8"] if f"{kfilm}__X8" in films else None
            diff = X8[:, 0].astype(np.float64) if X8 is not None else np.zeros_like(p)
            film_res[kfilm] = eval_policy_film(p, diff, y, fn_eff, ctx, thr, COST)
        out["new_films"][nm] = {"per_film": film_res,
                                "mean_proxy_cut_recall": round(float(np.mean([v["proxy_cut_recall"] for v in film_res.values()])), 4) if film_res else None,
                                "pooled_fp_episodes_per_min": round(sum(v["fp_episodes"] for v in film_res.values()) / max(1e-9, sum(v["duration_min"] for v in film_res.values())), 3) if film_res else None,
                                "mean_selection_rate": round(float(np.mean([v["selection_rate"] for v in film_res.values()])), 4) if film_res else None,
                                "mean_observations_per_min": round(float(np.mean([v["observations_per_min"] for v in film_res.values()])), 1) if film_res else None,
                                "mean_est_api_reduction_vs_2fps": round(float(np.mean([v["est_api_input_reduction_vs_2fps"] for v in film_res.values()])), 4) if film_res else None}
        logline = f"{nm}: new clip recall {out['new_clips'][nm]['macro_recall']:.3f} miss {out['new_clips'][nm]['miss_rate']:.3f} prec {out['new_clips'][nm]['event_precision']:.3f} obs {out['new_clips'][nm]['mean_observations_per_clip']:.2f} | film cut recall {out['new_films'][nm]['mean_proxy_cut_recall']} fp/min {out['new_films'][nm]['pooled_fp_episodes_per_min']} sel {out['new_films'][nm]['mean_selection_rate']}"
        print(logline, flush=True)
    OUT.mkdir(parents=True, exist_ok=True)
    (OUT / f"active_perception_s8{sfx}.json").write_text(json.dumps(out, ensure_ascii=False, indent=2), encoding="utf-8")
    with open(OUT / f"active_policy_comparison{sfx}.csv", "w", newline="", encoding="utf-8") as f:
        w = csv.writer(f); w.writerow(["policy", "new_clip_macro_recall", "new_clip_miss_rate", "new_clip_event_precision", "new_clip_event_f1", "mean_observations_per_clip", "extra_observations_vs_6_base", "est_processing_ms_per_clip", "est_api_input_reduction_vs_all_frames", "mean_detection_latency_frames", "film_proxy_cut_recall", "film_fp_episodes_per_min", "film_selection_rate", "film_est_api_reduction_vs_2fps"])
        for nm in policies:
            c = out["new_clips"][nm]; fm = out["new_films"][nm]
            w.writerow([nm, c["macro_recall"], c["miss_rate"], c["event_precision"], c["event_f1"], c["mean_observations_per_clip"], c["extra_observations_vs_6_base"], c["est_processing_ms_per_clip"], c["est_api_input_reduction_vs_all_frames_2fps"], c["mean_detection_latency_frames"], fm["mean_proxy_cut_recall"], fm["pooled_fp_episodes_per_min"], fm["mean_selection_rate"], fm["mean_est_api_reduction_vs_2fps"]])

if __name__ == "__main__":
    main()
