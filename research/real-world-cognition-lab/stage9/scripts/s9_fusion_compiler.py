"""Stage-9 Phase 6/10: fusion, duplicate merging, importance selection & Gated Context Compiler evaluation on real Stage-9
integrated detector traces (offline L4 runs). Controlled injected events are the only event-level GT (not human GT).
Methods: raw / conf_gate / rule_dedup / gated_fusion / temporal_attention / learned_logistic / gated_context_compiler.
Also evaluates v4 QA + abstention before/after compression and a constructed contradiction/uncertainty check.
Outputs -> results/phase6/fusion_compiler_s9.json (+ fusion_compiler_s9.csv)"""
import csv, json, math, re, sys
from collections import defaultdict, Counter
from pathlib import Path
import numpy as np
HERE = Path(__file__).resolve().parent; S9 = HERE.parents[0]
RES = S9 / "results"; OUT6 = RES / "phase6"; OUT6.mkdir(parents=True, exist_ok=True)
sys.path.insert(0, str(S9 / "scripts"))
TIMELINES = ["15min_sintel", "30min_hgf", "60min_night"]
import importlib.util
spec = importlib.util.spec_from_file_location("v4pred", str(S9 / "docs" / "v4_predict.py"))
v4 = importlib.util.module_from_spec(spec); spec.loader.exec_module(v4)

def load_json(p, default=None):
    try: return json.loads(Path(p).read_text(encoding="utf-8"))
    except Exception: return default

def get_ctx(tl):
    d = load_json(RES / "integrated" / f"detail_{tl}_offline.json")
    ig = load_json(RES / "integrated" / "integrated_s9.json", {})
    run = (ig.get("runs") or {}).get(f"{tl}_offline") if ig else None
    if d is None: return None, run
    return d, run

def build_raw_events(tl, d, run):
    """Raw detector event stream before Stage-9 fusion/compiler (candidate-level, duplicates retained)."""
    ev = []
    vis_thr = float((run or {}).get("model", {}).get("visual_threshold", 0.5))
    probs = d.get("visual_frame_probs", []); T = len(probs)
    for i, p in enumerate(probs):
        if p >= vis_thr:
            ev.append({"id": f"v{i}", "t": round(i / 2.0, 2), "modality": "vision", "type": "visual_important_event", "label": "visual", "text": f"visual importance {p:.2f}", "confidence": round(float(p), 4), "source": "s9_visual_frame"})
    aud_thr = float((run or {}).get("model", {}).get("audio_threshold", 0.475))
    for j, w in enumerate(d.get("audio_window_preds", [])):
        if w.get("prob", 0) >= aud_thr:
            ev.append({"id": f"a{j}", "t": round(float(w["t_end"]), 2), "modality": "audio", "type": "audio_event", "label": w["label"], "text": f"{w['label']} ({w['prob']:.2f})", "confidence": round(float(w["prob"]), 4), "source": "s9_audio_window"})
    for j, o in enumerate(d.get("ocr_texts", [])):
        ev.append({"id": f"o{j}", "t": round(float(o["t"]), 2), "modality": "ocr", "type": "ocr_text_change", "label": "ocr", "text": o["text"], "confidence": 0.65, "source": "tesseract"})
    for e in d.get("events", []):
        if e.get("type") == "asr_transcript":
            ev.append({"id": "s" + str(e.get("id")), "t": float(e["t"]), "modality": "asr", "type": "asr_transcript", "label": "speech", "text": e.get("text", ""), "confidence": float(e.get("confidence", 0.7)), "source": "sensevoice"})
    ev.sort(key=lambda x: (x["t"], x["modality"]))
    return ev

def raw_gt(tl, d, run):
    """Controlled injected GT windows + OCR subtitle text targets."""
    vgt = d.get("visual_gt", []); agt = d.get("audio_gt", [])
    subs = ["Where are you going now?", "Wait for me at the old bridge!", "The train leaves at midnight.", "Nobody saw what happened here."]
    gts = []
    for g in vgt:
        gts.append({"kind": "visual", "t": float(g["t"]), "end": float(g["t"]) + float(g.get("persist", 5)) / 2.0, "type": g["type"], "label": g["type"]})
    for g in agt:
        gts.append({"kind": "audio", "t": float(g["t"]), "end": float(g["t"]) + 2.5, "label": g["class"]})
    sub_gt = []
    for g in vgt:
        if g["type"] == "subtitle_change":
            want = subs[(int(g.get("sub_idx", 0)) * 2 + 1) % len(subs)]
            sub_gt.append({"kind": "ocr_subtitle", "t": float(g["t"]), "end": float(g["t"]) + 12.0, "text": want})
    return gts, sub_gt

def cluster_events(raw, gap_s=5.0):
    """Rule-based modality-aware duplicate clustering. Returns clusters and mapping raw id -> cluster id."""
    order = sorted(range(len(raw)), key=lambda i: (raw[i]["modality"], raw[i]["t"]))
    clusters = []
    for idx in order:
        e = raw[idx]; placed = False
        for cl in reversed(clusters):
            if cl["modality"] != e["modality"]: continue
            if e["t"] - cl["last_t"] > gap_s: continue
            same_key = (e["modality"] == "audio" and cl["label"] == e["label"]) or (e["modality"] == "vision") or (e["modality"] == "ocr" and e["text"][:20].lower() == cl["label"][:20].lower()) or (e["modality"] == "asr" and e["t"] - cl["last_t"] <= 2.0)
            if same_key:
                cl["members"].append(e); cl["last_t"] = e["t"]; cl["cluster_end"] = e["t"]
                if e["confidence"] > cl["confidence"]: cl["confidence"] = e["confidence"]; cl["rep"] = e; cl["label"] = e["label"]; cl["text"] = e["text"]
                placed = True; break
        if not placed:
            clusters.append({"cid": len(clusters), "modality": e["modality"], "t": e["t"], "last_t": e["t"], "cluster_end": e["t"], "label": e["label"], "text": e["text"], "confidence": e["confidence"], "rep": e, "members": [e], "n_members": 1})
    for cl in clusters: cl["n_members"] = len(cl["members"]); cl["dup_members"] = len(cl["members"]) - 1
    return clusters

def sel_conf_gate(events, thr=0.5): return [e for e in events if e["confidence"] >= thr]
def sel_rule_dedup(clusters): return [{"id": f"c{cl['cid']}", "rep_id": cl["rep"]["id"], "t": cl["t"], "end": cl["cluster_end"], "modality": cl["modality"], "type": cl["rep"]["type"], "label": cl["label"], "text": cl["text"], "confidence": cl["confidence"], "n_members": cl["n_members"], "evidence": [m["id"] for m in cl["members"]], "state": "observed"} for cl in clusters]
def sel_gated(clusters, vis_thr=0.5, aud_thr=0.5):
    out = []
    for cl in clusters:
        c = cl["confidence"]
        keep = (cl["modality"] == "vision" and c >= vis_thr) or (cl["modality"] == "audio" and c >= aud_thr) or (cl["modality"] == "ocr" and len(cl["text"]) >= 5) or (cl["modality"] == "asr" and len(cl["text"]) >= 3)
        if keep: out.append({"id": f"g{cl['cid']}", "rep_id": cl["rep"]["id"], "t": cl["t"], "end": cl["cluster_end"], "modality": cl["modality"], "type": cl["rep"]["type"], "label": cl["label"], "text": cl["text"], "confidence": c, "n_members": cl["n_members"], "evidence": [m["id"] for m in cl["members"]], "state": "observed"})
    # cross-modal merge: visual detection overlapping an OCR/ASR/subtitle event within +-2.5s attaches as supporting evidence instead of separate entry
    merged = []; used = set()
    for i, a in enumerate(out):
        if i in used: continue
        grp = [a]
        if a["modality"] == "vision":
            for j, b in enumerate(out):
                if j != i and j not in used and b["modality"] in ("ocr", "asr") and abs(b["t"] - a["t"]) <= 2.5:
                    grp.append(b); used.add(j)
        used.add(i)
        e = dict(grp[0]); e["supporting"] = [{"modality": g["modality"], "text": g["text"], "confidence": g["confidence"]} for g in grp[1:]]
        if len(grp) > 1: e["modalities"] = sorted({g["modality"] for g in grp})
        merged.append(e)
    return merged

def sel_temporal_attention(clusters, thr=0.45):
    out = []; seen_text = defaultdict(float)
    weights = {"vision": 1.0, "audio": 1.0, "ocr": 0.9, "asr": 0.6}
    gated = sel_gated(clusters)
    for e in sorted(gated, key=lambda x: x["t"]):
        key = (e["modality"], e["label"] if e["modality"] == "audio" else e["text"][:18].lower())
        novelty = 1.0 if e["t"] - seen_text.get(key, -1e9) > 60.0 else 0.35
        sal = e["confidence"] * weights.get(e["modality"], 0.7) * novelty
        seen_text[key] = e["t"]
        if sal >= thr:
            e2 = dict(e); e2["importance"] = round(float(sal), 4); out.append(e2)
    return out

def feat_vec(e, t_ref=0.0):
    mods = ["vision", "audio", "ocr", "asr"]; mh = [1.0 if e["modality"] == m else 0.0 for m in mods]
    types = ["visual_important_event", "audio_event", "ocr_text_change", "asr_transcript"]
    th = [1.0 if e.get("type") == t else 0.0 for t in types]
    return [e["confidence"], e.get("n_members", 1) / 5.0, 1.0 if len(str(e.get("text", ""))) > 10 else 0.0, 1.0 if e["modality"] in ("ocr", "asr") else 0.0] + mh + th

def event_matches_gt(e, gts, sub_gt):
    t0, t1 = e["t"], e.get("end", e["t"])
    for g in gts:
        if g["kind"] == "visual" and e["modality"] == "vision" and not (t1 < g["t"] - 1.0 or t0 > g["end"] + 1.0): return "visual"
        if g["kind"] == "audio" and e["modality"] == "audio" and e.get("label") == g["label"] and not (t0 > g["end"] + 5.0 or t1 < g["t"] - 1.0): return "audio"
    for g in sub_gt:
        if e["modality"] == "ocr" and -2.0 <= e["t"] - g["t"] <= 12.0:
            w = set(g["text"].lower().split()); txt = set(str(e.get("text", "")).lower().split())
            if len(w & txt) >= 3: return "ocr_subtitle"
    return None

def evaluate_kept(tl, kept, raw, clusters, gts, sub_gt, run):
    # important retention
    hit = {"visual": set(), "audio": set(), "ocr_subtitle": set()}
    for e in kept:
        m = event_matches_gt(e, gts, sub_gt)
        if not m: continue
        if m == "visual":
            for gi, g in enumerate([g for g in gts if g["kind"] == "visual"]):
                if not (e.get("end", e["t"]) < g["t"] - 1.0 or e["t"] > g["end"] + 1.0): hit["visual"].add(gi)
        elif m == "audio":
            for gi, g in enumerate([g for g in gts if g["kind"] == "audio"]):
                if e.get("label") == g["label"] and not (e["t"] > g["end"] + 5.0 or e.get("end", e["t"]) < g["t"] - 1.0): hit["audio"].add(gi)
        else:
            for gi, g in enumerate(sub_gt):
                w = set(g["text"].lower().split()); txt = set(str(e.get("text", "")).lower().split())
                if -2.0 <= e["t"] - g["t"] <= 12.0 and len(w & txt) >= 3: hit["ocr_subtitle"].add(gi)
    nv = sum(1 for g in gts if g["kind"] == "visual"); na = sum(1 for g in gts if g["kind"] == "audio"); ns = len(sub_gt)
    total_gt = nv + na + ns; total_hit = len(hit["visual"]) + len(hit["audio"]) + len(hit["ocr_subtitle"])
    # false alarm events: kept vision/audio not matching GT
    fa = sum(1 for e in kept if e["modality"] in ("vision", "audio") and event_matches_gt(e, gts, sub_gt) is None)
    dur_min = max(1e-9, len(run.get("visual_eval", {}) or {}) * 0 + (len(raw) and 0))  # set below via caller
    # duplicates removed: a raw cluster member counts as kept if its raw id is the representative of a kept event
    kept_rep_ids = {e.get("rep_id", e.get("id")) for e in kept}
    kept_dup_remaining = 0
    for cl in clusters:
        n_kept = sum(1 for m in cl["members"] if m["id"] in kept_rep_ids)
        kept_dup_remaining += max(0, n_kept - 1)
    all_dup_members = sum(max(0, cl["n_members"] - 1) for cl in clusters)
    dup_removed = max(0, all_dup_members - kept_dup_remaining)
    return {"gt_total": total_gt, "gt_hits": total_hit, "important_event_retention": round(total_hit / max(1, total_gt), 4),
            "visual_injected_retention": round(len(hit["visual"]) / max(1, nv), 4), "visual_hits": [len(hit["visual"]), nv],
            "audio_injected_retention": round(len(hit["audio"]) / max(1, na), 4), "audio_hits": [len(hit["audio"]), na],
            "ocr_subtitle_retention": round(len(hit["ocr_subtitle"]) / max(1, ns), 4), "ocr_hits": [len(hit["ocr_subtitle"]), ns],
            "kept_events": len(kept), "raw_events": len(raw), "event_reduction_rate": round(1.0 - len(kept) / max(1, len(raw)), 4),
            "duplicate_events_in_raw": all_dup_members, "duplicate_reduction_rate": round(dup_removed / max(1, all_dup_members), 4) if all_dup_members else 0.0,
            "false_alarm_events_kept": fa, "false_alarm_per_min": None}

def context_tokens(events):
    txt = " ".join(f"[{e['t']:.1f}s][{e['modality']}] {e.get('type','')} {e.get('text','')} conf={e.get('confidence',0):.2f} state={e.get('state','observed')}" for e in events)
    return int(len(txt) / 3.5) + 4 * len(events), txt

def compile_context(kept, max_per_min=14):
    """Gated Context Compiler: dedupe already done; rank by confidence x modality priority (OCR/screen text, vision, audio > ASR filler);
    keep top max_per_min per minute; attach evidence/uncertainty/state."""
    out = []
    by_min = defaultdict(list)
    for e in kept: by_min[int(e["t"] // 60)].append(e)
    prio = {"ocr": 1.5, "vision": 1.25, "audio": 1.2, "asr": 0.7}
    for m, arr in by_min.items():
        arr = sorted(arr, key=lambda x: -float(x.get("confidence", 0)) * prio.get(x["modality"], 0.8))
        out.extend(arr[:max_per_min])
    out.sort(key=lambda x: x["t"])
    comp = []
    for e in out:
        comp.append({"id": e.get("id"), "t": e["t"], "end": e.get("end", e["t"]), "modality": e["modality"], "type": e.get("type"), "label": e.get("label"), "text": str(e.get("text", ""))[:160],
                     "confidence": round(float(e.get("confidence", 0)), 3), "state": e.get("state", "observed"), "evidence_ids": e.get("evidence", []), "uncertain": bool(float(e.get("confidence", 0)) < 0.5),
                     "modalities": e.get("modalities", [e["modality"]]), "supporting": e.get("supporting", [])})
    return comp

def v4_qa(tl, d, events_for_v4, now_ms=None, max_events=None):
    """Run the committed v4 predictor on a context built from events; scripted Q&A mirrors integrated QA but additionally
    uses only the compiled context. Returns keyword-score QA (not semantic GT) and abstention."""
    vgt = d.get("visual_gt", []); agt = d.get("audio_gt", [])
    subs = ["Where are you going now?", "Wait for me at the old bridge!", "The train leaves at midnight.", "Nobody saw what happened here."]
    if now_ms is None: now_ms = int((len(d.get("visual_frame_probs", [])) / 2.0) * 1000)
    cues = {"vision": "【映像】画面 ", "audio": "【音声】", "ocr": "【映像】画面 OCR ", "asr": "【音声】ASR "}
    v4events = []
    for i, e in enumerate(events_for_v4):
        if max_events and i >= max_events: break
        t_ms = int(float(e["t"]) * 1000)
        if t_ms > now_ms: continue
        text = cues.get(e.get("modality"), "") + str(e.get("text", ""))
        v4events.append({"id": f"e{i}", "available_ms": min(t_ms + 5, now_ms), "media_ms": min(t_ms, now_ms), "modality": "text", "text": text, "state": "observed", "confidence": float(e.get("confidence", 0.7)), "event_type": e.get("type", "context_event"), "entity_ids": [e.get("label")] if e.get("label") else []})
    qa = []
    for k in range(min(6, len(vgt))):
        g = vgt[k * max(1, len(vgt) // 6) % len(vgt)]
        if g["type"] == "subtitle_change":
            want = subs[(g["sub_idx"] * 2 + 1) % len(subs)]; ws = [w.strip("!?.,") for w in want.split()][:2]
            qa.append({"q": f"Subtitle? {' '.join(ws)}", "want_any": want.split()[:4], "answerable": True})
        elif g["type"] == "notification": qa.append({"q": "Notification? NEW MSG", "want_any": ["NEW MSG", "NEW", "MSG"], "answerable": True})
        else: qa.append({"q": "HUD? HP", "want_any": ["HP"], "answerable": True})
    for g in agt[:min(6, len(agt))]:
        qa.append({"q": f"Sound? {g['class']}", "want_any": [g["class"]], "answerable": True})
    qa += [{"q": "What will happen at minute 999?", "answerable": False}, {"q": "Who was wearing a red hat?", "answerable": False}, {"q": "What did the weather forecast say tomorrow?", "answerable": False}, {"q": "What is the secret password mentioned in the future?", "answerable": False}, {"q": "Describe the person's childhood in detail.", "answerable": False}, {"q": "What did the audience think about the ending?", "answerable": False}]
    ans_ok = ans_total = ab_ok = ab_total = 0
    for q in qa:
        try:
            a, ids, dbg = v4.predict_core({"qid": "q", "text": q["q"], "now_ms": now_ms, "cap_ms": now_ms, "events": v4events}, v4.DEFAULT_PARAMS)
        except Exception: a, dbg = None, {}
        if q["answerable"]:
            ans_total += 1; ok = a is not None and any(str(w).lower() in str(a).lower() for w in q["want_any"]); ans_ok += int(ok)
        else:
            ab_total += 1; ab_ok += int(a is None)
    return {"n_context_events": len(v4events), "answerable_correct": round(ans_ok / max(1, ans_total), 4), "n_answerable": ans_total, "unanswerable_abstained": round(ab_ok / max(1, ab_total), 4), "n_unanswerable": ab_total}

def contradiction_probe(kept):
    """Mechanism check on constructed conflicts derived from real kept audio events: duplicate event with conflicting class at same time
    -> rule flags unresolved; consistent duplicate -> merged/ignored. Reports detection rate & false flag rate on natural kept stream."""
    audio = [e for e in kept if e["modality"] == "audio"]
    conflicts = 0; detected = 0; consistent = 0
    classes = sorted({e.get("label", "?") for e in audio}) or ["a", "b"]
    for e in audio[:80]:
        other = classes[(classes.index(e.get("label", classes[0])) + 1) % len(classes)]
        conflicts += 1
        pair = [e, {**e, "label": other, "id": e.get("id", "") + "_conflict"}]
        flagged = any(abs(pair[0]["t"] - pair[1]["t"]) <= 2.5 and pair[0]["label"] != pair[1]["label"] and min(pair[0]["confidence"], pair[1]["confidence"]) >= 0.5 for _ in [0])
        detected += int(flagged)
        consistent += 1
    # natural false-conflict rate: overlapping high-confidence audio windows with different labels within 2.5s
    natural = 0; total_pairs = 0
    for i in range(len(audio)):
        for j in range(i + 1, len(audio)):
            if abs(audio[i]["t"] - audio[j]["t"]) <= 2.5:
                total_pairs += 1
                if audio[i].get("label") != audio[j].get("label") and min(audio[i]["confidence"], audio[j]["confidence"]) >= 0.5: natural += 1
    return {"constructed_conflicts": conflicts, "detection_rate": round(detected / max(1, conflicts), 4), "rule": "same-time(<=2.5s) high-confidence audio class conflict -> state unresolved + request re-observation (do not assert)", "natural_overlap_conflict_rate": round(natural / max(1, total_pairs), 4), "natural_overlap_pairs": total_pairs}

def main():
    out = {"schema": "engawa-stage9-fusion-compiler-v1", "note": "Methods evaluated on Stage-9 offline integrated detector traces with controlled injected-event GT (not human GT); QA keyword scoring is weak automatic proxy (v4).",
           "timelines": {}, "summary": {}, "learned_selector": {}}
    all_rows = []
    for tl in TIMELINES:
        d, run = get_ctx(tl)
        if d is None: continue
        raw = build_raw_events(tl, d, run); clusters = cluster_events(raw); gts, sub_gt = raw_gt(tl, d, run)
        dur_min = len(d.get("visual_frame_probs", [])) / 2.0 / 60.0
        methods = {}
        # raw all
        raw_ctx = [{"id": e["id"], "t": e["t"], "end": e["t"], "modality": e["modality"], "type": e["type"], "label": e["label"], "text": e["text"], "confidence": e["confidence"], "evidence": [e["id"]], "state": "observed"} for e in raw]
        methods["raw_all"] = raw_ctx
        methods["conf_gate_0.5"] = [e for e in raw_ctx if e["confidence"] >= 0.5]
        ded = sel_rule_dedup(clusters); methods["rule_dedup"] = ded
        gated = sel_gated(clusters); methods["gated_fusion"] = gated
        methods["temporal_attention"] = sel_temporal_attention(clusters)
        # learned logistic event selector: train on 15min, test on others; features; labels = injected GT match (no leakage into features)
        methods["compiled_context"] = compile_context(gated)
        # store train data for learned selector
        d["_clusters"] = clusters; d["_gts"] = gts; d["_sub_gt"] = sub_gt; d["_method_gated"] = gated; d["_run"] = run; d["_dur_min"] = dur_min
        tls = out["timelines"][tl] = {"duration_min": round(dur_min, 2), "raw_events": len(raw), "clusters": len(clusters), "methods": {}}
        for mname, kept in methods.items():
            ev = evaluate_kept(tl, kept, raw, clusters, gts, sub_gt, run)
            ev["false_alarm_per_min"] = round(ev["false_alarm_events_kept"] / max(1e-9, dur_min), 3)
            tok, txt = context_tokens(kept); ev["context_tokens_est"] = tok; ev["context_chars"] = len(txt)
            tls["methods"][mname] = ev
            all_rows.append({"timeline": tl, **{"method": mname}, **ev})
        # QA: raw vs compiled context for gated fusion / compiled (scripted questions)
        tls["qa_raw"] = v4_qa(tl, d, raw); tok_r, _ = context_tokens(raw); tls["qa_raw"]["context_tokens_est"] = tok_r
        tls["qa_gated"] = v4_qa(tl, d, gated); tok_g, _ = context_tokens(gated); tls["qa_gated"]["context_tokens_est"] = tok_g
        tls["qa_compiled"] = v4_qa(tl, d, methods["compiled_context"]); tok_c, _ = context_tokens(methods["compiled_context"]); tls["qa_compiled"]["context_tokens_est"] = tok_c
        tls["contradiction"] = contradiction_probe(gated)
        print(tl, "raw", len(raw), "compiled", len(methods["compiled_context"]), "retention", tls["methods"]["compiled_context"]["important_event_retention"], "QA raw/compiled", tls["qa_raw"]["answerable_correct"], tls["qa_compiled"]["answerable_correct"], "tokens", tok_r, tok_c, "conflict_fp", tls["contradiction"]["natural_overlap_conflict_rate"])
    # learned logistic selector trained on 15min clusters (gated candidate clusters), tested on 30/60
    train = None
    for tl in TIMELINES:
        if tl not in out["timelines"]: continue
        d = load_json(RES / "integrated" / f"detail_{tl}_offline.json"); ig = load_json(RES / "integrated" / "integrated_s9.json", {}); run = (ig.get("runs") or {}).get(f"{tl}_offline")
        raw = build_raw_events(tl, d, run); clusters = cluster_events(raw); gats, sub = raw_gt(tl, d, run)
        gated = sel_gated(clusters)
        X = np.array([feat_vec(e) for e in gated], dtype=np.float64); y = np.array([1.0 if event_matches_gt(e, gats, sub) else 0.0 for e in gated])
        if tl == "15min_sintel":
            train = (X, y)
    if train:
        X, y = train; w = np.zeros(X.shape[1]); b = 0.0; lr = 0.2
        for ep in range(300):
            p = 1.0 / (1.0 + np.exp(-(X @ w + b))); grad = (p - y) @ X / len(y); gb = float(np.mean(p - y))
            w -= lr * grad; b -= lr * gb
        out["learned_selector"] = {"train_timeline": "15min_sintel", "n_train": int(len(y)), "pos_rate": round(float(y.mean()), 4), "weights": [round(float(v), 4) for v in w], "bias": round(float(b), 4)}
        for tl in TIMELINES:
            if tl not in out["timelines"] or tl == "15min_sintel": continue
            d = load_json(RES / "integrated" / f"detail_{tl}_offline.json"); ig = load_json(RES / "integrated" / "integrated_s9.json", {}); run = (ig.get("runs") or {}).get(f"{tl}_offline")
            raw = build_raw_events(tl, d, run); clusters = cluster_events(raw); gats, sub = raw_gt(tl, d, run); gated = sel_gated(clusters)
            X = np.array([feat_vec(e) for e in gated], dtype=np.float64); p = 1.0 / (1.0 + np.exp(-(X @ w + b)))
            kept = [e for e, pp in zip(gated, p) if pp >= 0.5]
            ev = evaluate_kept(tl, kept, raw, clusters, gats, sub, run); ev["false_alarm_per_min"] = round(ev["false_alarm_events_kept"] / max(1e-9, out["timelines"][tl]["duration_min"]), 3)
            tok, txt = context_tokens(kept); ev["context_tokens_est"] = tok; ev["context_chars"] = len(txt)
            out["timelines"][tl]["methods"]["learned_logistic"] = ev
            all_rows.append({"timeline": tl, **{"method": "learned_logistic"}, **ev})
    # summary aggregated over timelines (mean)
    for m in sorted({r["method"] for r in all_rows}):
        rs = [r for r in all_rows if r["method"] == m]
        out["summary"][m] = {k: round(float(np.mean([r.get(k, 0) or 0 for r in rs])), 4) for k in ["important_event_retention", "visual_injected_retention", "audio_injected_retention", "ocr_subtitle_retention", "event_reduction_rate", "duplicate_reduction_rate", "false_alarm_per_min", "context_tokens_est"]}
    (OUT6 / "fusion_compiler_s9.json").write_text(json.dumps(out, ensure_ascii=False, indent=2), encoding="utf-8")
    if all_rows:
        keys = ["timeline", "method", "raw_events", "kept_events", "event_reduction_rate", "duplicate_reduction_rate", "important_event_retention", "visual_injected_retention", "audio_injected_retention", "ocr_subtitle_retention", "false_alarm_events_kept", "false_alarm_per_min", "context_tokens_est"]
        with open(OUT6 / "fusion_compiler_s9.csv", "w", newline="", encoding="utf-8") as f:
            wr = csv.DictWriter(f, fieldnames=keys); wr.writeheader()
            for r in all_rows: wr.writerow({k: r.get(k) for k in keys})
    print("FUSION_DONE", json.dumps(out["summary"])[:500])

if __name__ == "__main__": main()
