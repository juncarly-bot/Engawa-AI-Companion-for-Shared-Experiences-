"""Stage-9 Phase 7: long-horizon temporal/narrative evaluation over structured teacher events (NO future leakage).
Uses Stage-8 teacher events (model outputs, NOT human GT) + optional Stage-9 new teacher events if present in results/phase7/teacher_events_s9.jsonl.
Evaluates a deterministic temporal event reasoner and v4 predictor under:
  - context windows: 60s (short clip), 900s (15min), 1800s (30min), 3600s (60min)
  - availability masks: events with t_end <= question time (leakage-safe) vs all events (leaky control)
Metrics: answer accuracy (keyword proxy), abstention correctness, future-leakage prevention, temporal-order accuracy.
Outputs -> results/phase7/narrative_s9.json"""
import json, re, sys, importlib.util
from collections import Counter, defaultdict
from pathlib import Path
import numpy as np
HERE = Path(__file__).resolve().parent; S9 = HERE.parents[0]
RES = S9 / "results"; OUT7 = RES / "phase7"; OUT7.mkdir(parents=True, exist_ok=True)
spec = importlib.util.spec_from_file_location("v4pred", str(S9 / "docs" / "v4_predict.py"))
v4 = importlib.util.module_from_spec(spec); spec.loader.exec_module(v4)
STOP = set("the a an and or of to in on at is are was were be been being with for from by as it its this that these those he she they his her their him them i you we me my your our not no but if then than so very just also into out up down over under about after before while during through can could would should may might will do does did done have has had there here what which who whom whose when where why how".split())

def toks(s):
    return [w for w in re.findall(r"[a-z0-9]+", (s or "").lower()) if len(w) >= 3 and w not in STOP]
def content_keys(desc, k=3):
    ws = toks(desc); out = []
    for w in ws:
        if w not in out: out.append(w)
    return out[:k]

def load_events():
    rows = []
    p8 = S9 / "baseline_stage8" / "teacher_events_all.jsonl"
    if p8.exists():
        for l in p8.read_text(encoding="utf-8").splitlines():
            if l.strip():
                e = json.loads(l); e["_origin"] = "stage8_teacher"; rows.append(e)
    p9 = OUT7 / "teacher_events_s9.jsonl"
    if p9.exists():
        for l in p9.read_text(encoding="utf-8").splitlines():
            if l.strip():
                e = json.loads(l); e["_origin"] = "stage9_teacher"; rows.append(e)
    # normalize
    out = []
    for e in rows:
        vid = e.get("video_id") or e.get("video") or e.get("film") or e.get("source") or "unknown"
        ts = e.get("t_start", e.get("t", 0)); te = e.get("t_end", ts)
        desc = e.get("description") or e.get("text") or ""
        if not desc: continue
        out.append({"video_id": str(vid), "t_start": float(ts), "t_end": float(te), "type": e.get("type", "unknown"), "description": desc, "entities": e.get("entities") if isinstance(e.get("entities"), list) else [], "state": e.get("state", "observed"), "origin": e.get("_origin")})
    return out

def make_queries(vid, events, seed=0):
    rng = np.random.RandomState(seed); evs = sorted(events, key=lambda e: e["t_start"]); qs = []
    if len(evs) < 4: return qs
    # what_at_time queries (one per sampled event)
    idxs = rng.choice(len(evs), size=min(24, len(evs)), replace=False)
    for i in sorted(idxs):
        e = evs[i]; keys = content_keys(e["description"], 3)
        if len(keys) < 1: continue
        t = round((e["t_start"] + e["t_end"]) / 2.0, 1)
        qs.append({"kind": "what_at_time", "video_id": vid, "q_time": t, "t_target": t, "q": f"What happened around {t}s?", "expected_keys": keys, "event_t_start": e["t_start"], "event_t_end": e["t_end"]})
    # temporal_order pairs
    pairs = 0
    for _ in range(40):
        if pairs >= 16: break
        a, b = sorted(rng.choice(len(evs), size=2, replace=False))
        if evs[b]["t_start"] - evs[a]["t_start"] < 8.0: continue
        if len(toks(evs[a]["description"])) < 2 or len(toks(evs[b]["description"])) < 2: continue
        qs.append({"kind": "temporal_order", "video_id": vid, "q_time": max(evs[a]["t_end"], evs[b]["t_end"]) + 1.0, "q": f"Which happened first: \"{evs[a]['description'][:80]}\" or \"{evs[b]['description'][:80]}\"?",
                   "first": evs[a]["description"], "second": evs[b]["description"], "first_keys": content_keys(evs[a]["description"], 2), "second_keys": content_keys(evs[b]["description"], 2)})
        pairs += 1
    # nonexistent / future abstention queries
    max_t = max(e["t_end"] for e in evs)
    for j in range(6):
        qs.append({"kind": "abstain_nonexistent", "video_id": vid, "q_time": max_t + 10, "q": f"What did the character wearing a purple hat say around {int(max_t + 60 + j * 30)}s?", "expected": "abstain"})
    return qs

def det_reasoner(q, events, now_s, window_s=None):
    """Deterministic structured-event reasoner. Available = event.t_end <= now_s and (if window) event.t_end >= now_s-window_s (plus overlap)."""
    avail = [e for e in events if e["t_end"] <= now_s + 1e-6 and (window_s is None or e["t_end"] >= now_s - window_s)]
    if q["kind"] == "what_at_time":
        t = q["t_target"]; cand = [e for e in avail if e["t_start"] - 2.0 <= t <= e["t_end"] + 2.0]
        if not cand: return None
        best = min(cand, key=lambda e: abs((e["t_start"] + e["t_end"]) / 2 - t))
        return best["description"]
    if q["kind"] == "temporal_order":
        # match events by content overlap with the two descriptions
        def match(desc, keys):
            best, bs = None, 0
            for e in avail:
                s = len(set(keys) & set(toks(e["description"])))
                if s > bs: best, bs = e, s
            return best if bs >= 1 else None
        ea = match(q["first"], q["first_keys"]); eb = match(q["second"], q["second_keys"])
        if ea is None or eb is None or ea is eb: return None
        return ea["description"] if ea["t_start"] < eb["t_start"] else eb["description"]
    return None

def score_answer(q, ans, engine="det"):
    if q["kind"] == "what_at_time":
        if ans is None: return {"answered": False, "correct": False}
        hit = any(k in ans.lower() for k in q["expected_keys"])
        return {"answered": True, "correct": bool(hit)}
    if q["kind"] == "temporal_order":
        if ans is None: return {"answered": False, "correct": False}
        a = ans.lower(); f_ok = any(k in a for k in q["first_keys"]); s_ok = any(k in a for k in q["second_keys"])
        # correct if it matches first desc (earlier) and not second-only
        correct = (sum(1 for k in q["first_keys"] if k in a) >= 1 and sum(1 for k in q["second_keys"] if k in a) == 0)
        return {"answered": True, "correct": bool(correct)}
    if q["kind"] == "abstain_nonexistent":
        return {"answered": ans is not None, "correct": ans is None, "abstain": ans is None}
    return {"answered": ans is not None, "correct": False}

def v4_answer(q, events, now_s, window_s=None):
    """v4 predictor over structured event text with strict availability mask."""
    avail = [e for e in events if e["t_end"] <= now_s + 1e-6 and (window_s is None or e["t_end"] >= now_s - window_s)]
    v4e = [{"id": f"e{i}", "available_ms": int(e["t_end"] * 1000), "media_ms": int(e["t_start"] * 1000), "modality": "text", "text": f"【映像】画面 [{e['t_start']:.1f}-{e['t_end']:.1f}s t={(e['t_start'] + e['t_end']) / 2.0:.1f}s] {e['description']}", "state": "observed", "confidence": 0.8, "event_type": e["type"], "entity_ids": e.get("entities", [])} for i, e in enumerate(avail)]
    now_ms = int(now_s * 1000)
    v4e = [e for e in v4e if e["available_ms"] <= now_ms]
    try:
        ans, ids, dbg = v4.predict_core({"qid": "q", "text": q["q"], "now_ms": now_ms, "cap_ms": now_ms, "events": v4e}, v4.DEFAULT_PARAMS)
    except Exception:
        ans = None
    if ans is None: return None
    if q["kind"] == "temporal_order": return ans
    # v4 may return ids; use matched text if answer weak
    return str(ans)

def main():
    evs = load_events(); by_vid = defaultdict(list)
    for e in evs: by_vid[e["video_id"]].append(e)
    out = {"schema": "engawa-stage9-narrative-eval-v1", "note": "Teacher events are Qwen3-VL model outputs (Stage-8 plus optional Stage-9), NOT human GT. Queries are deterministically generated from those events; answers are scored by keyword/time proxies. Availability mask enforces no future leakage (event.t_end <= question time).", "events_by_video": {k: len(v) for k, v in by_vid.items()}, "windows": {}, "leakage_control": {}, "narrative_signals": {}, "per_video": {}}
    # choose videos with enough events
    out["narrative_signals"] = {"total_events": len(evs), "types": dict(Counter(e["type"] for e in evs)), "states": dict(Counter(e["state"] for e in evs)), "origin": dict(Counter(e["origin"] for e in evs)), "entities_nonempty": int(sum(1 for e in evs if e["entities"])), "note": "causal/foreshadow/prediction question GT does not exist; counts only"}
    configs = [("short_60s", 60.0), ("15min_900s", 900.0), ("30min_1800s", 1800.0), ("60min_3600s", 3600.0)]
    for win_name, W in configs:
        agg = {"det": [], "v4": []}; per_vid = {}
        for vid, ve in by_vid.items():
            if len(ve) < 6: continue
            max_t = max(e["t_end"] for e in ve)
            # evaluate at end of available stream (now = max_t + 5) so full-window vs short-window difference demonstrates retention
            qs = make_queries(vid, ve, seed=hash(vid) % 1000)
            if not qs: continue
            rec = {"det": {"what_answered": 0, "what_correct": 0, "order_answered": 0, "order_correct": 0, "abstain_ok": 0, "abstain_total": 0}, "v4": {"what_answered": 0, "what_correct": 0, "order_answered": 0, "order_correct": 0, "abstain_ok": 0, "abstain_total": 0}}
            for q in qs:
                now = max_t + 5.0 if q["kind"] != "abstain_nonexistent" else q["q_time"]
                # det
                ans = det_reasoner(q, ve, now, window_s=W if q["kind"] != "abstain_nonexistent" else None)
                s = score_answer(q, ans)
                if q["kind"] == "what_at_time": rec["det"]["what_answered"] += int(s["answered"]); rec["det"]["what_correct"] += int(s["correct"])
                elif q["kind"] == "temporal_order": rec["det"]["order_answered"] += int(s["answered"]); rec["det"]["order_correct"] += int(s["correct"])
                else: rec["det"]["abstain_total"] += 1; rec["det"]["abstain_ok"] += int(s["correct"])
                # v4 predictor on what_at_time + abstain controls (temporal-order questions are evaluated by the deterministic reasoner; v4 requires numeric salience tokens)
                if q["kind"] in ("what_at_time", "abstain_nonexistent"):
                    va = v4_answer(q, ve, now, window_s=W if q["kind"] != "abstain_nonexistent" else None)
                    vs = score_answer(q, va)
                    if q["kind"] == "what_at_time": rec["v4"]["what_answered"] += int(vs["answered"]); rec["v4"]["what_correct"] += int(vs["correct"])
                    else: rec["v4"]["abstain_total"] += 1; rec["v4"]["abstain_ok"] += int(vs["correct"])
            per_vid[vid] = rec
            agg["det"].append(rec["det"]); agg["v4"].append(rec["v4"])
        def summarize(rows):
            if not rows: return {}
            wa = sum(r["what_answered"] for r in rows); wc = sum(r["what_correct"] for r in rows); oa = sum(r["order_answered"] for r in rows); oc = sum(r["order_correct"] for r in rows); ab = sum(r["abstain_ok"] for r in rows); at = sum(r["abstain_total"] for r in rows)
            return {"what_answered": wa, "what_correct": wc, "what_correct_among_answered": round(wc / max(1, wa), 4), "temporal_order_answered": oa, "temporal_order_correct": oc, "temporal_order_correct_among_answered": round(oc / max(1, oa), 4), "abstain_ok": ab, "abstain_total": at, "abstain_rate": round(ab / max(1, at), 4)}
        out["windows"][win_name] = {"window_s": W, "det_reasoner": summarize(agg["det"]), "v4_predictor": summarize(agg["v4"]), "per_video": per_vid}
        print(win_name, "det", out["windows"][win_name]["det_reasoner"], "v4", out["windows"][win_name]["v4_predictor"])
    # leakage control: for what_at_time queries at an early cutoff (now = t_target - 30s), compare leaky context (all events) vs masked context
    leak = {"masked_answered_future": 0, "masked_abstain_on_future": 0, "leaky_answered_future_when_masked_abstains": 0, "n_future_queries": 0}
    for vid, ve in by_vid.items():
        if len(ve) < 6: continue
        max_t = max(e["t_end"] for e in ve)
        qs = [q for q in make_queries(vid, ve, seed=7) if q["kind"] == "what_at_time" and q["t_target"] > 60]
        for q in qs[:8]:
            now = q["t_target"] - 30.0  # target event is in the future relative to question time
            a_mask = det_reasoner(q, ve, now, window_s=None)
            # leaky: ignore availability (use all events, now=max_t+5)
            a_leak = det_reasoner(q, ve, max_t + 5, window_s=None)
            leak["n_future_queries"] += 1; leak["masked_answered_future"] += int(bool(a_mask)); leak["masked_abstain_on_future"] += int(a_mask is None); leak["leaky_answered_future_when_masked_abstains"] += int(a_mask is None and a_leak is not None)
    out["leakage_control"] = leak
    (OUT7 / "narrative_s9.json").write_text(json.dumps(out, ensure_ascii=False, indent=2), encoding="utf-8")
    print("NARRATIVE_DONE", out["windows"].get("30min_1800s", {}).get("det_reasoner"), "leak", leak)

if __name__ == "__main__": main()
