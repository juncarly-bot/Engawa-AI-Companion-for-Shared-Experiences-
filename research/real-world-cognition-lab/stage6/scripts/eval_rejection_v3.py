"""Stage-6 evaluation of rejection/abstention v3 vs Stage-5 v2 on public/constructed sets:
answerable (Stage-2 public pilot), future/evidence-hidden/nonexistent/contradiction rejects,
and Stage-5 real-film mini-GT. NOT sealed evaluation; no sealed threshold tuning."""
from __future__ import annotations
import copy, importlib.util, json, re, sys, time
from pathlib import Path

HERE = Path(__file__).resolve().parent
STAGE6 = HERE.parents[0]
LAB = STAGE6.parents[0]
STAGE2 = LAB.parents[0] / "continuous-cognition-lab" / "stage2"
STAGE5 = LAB / "stage5"
def _load(name, path):
    spec = importlib.util.spec_from_file_location(name, path); mod = importlib.util.module_from_spec(spec); spec.loader.exec_module(mod); return mod
V3 = _load("predict_v3", STAGE6 / "independent_submission_v3" / "predict.py")
V2 = _load("predict_v2", STAGE5 / "independent_submission_v2" / "predict.py")
R = STAGE6 / "results"; R.mkdir(exist_ok=True)


def load_pilot():
    base = STAGE2 / "data" / "independent_v2"
    recs = [json.loads(l) for l in (base / "records.jsonl").read_text(encoding="utf-8").splitlines() if l.strip()]
    qs = [json.loads(l) for l in (base / "queries.jsonl").read_text(encoding="utf-8").splitlines() if l.strip()]
    ans = {json.loads(l)["id"]: json.loads(l) for l in (base / "answers.jsonl").read_text(encoding="utf-8").splitlines() if l.strip()}
    by_work = {}
    for r in recs:
        by_work.setdefault(r["work"], []).append({"id": r["id"], "available_ms": int(r["recorded_at"]), "media_ms": int(r["pos"]) if int(r["pos"]) >= 0 else 0, "modality": "text", "text": r["text"]})
    reqs = []
    for q in qs:
        reqs.append({"qid": q["id"], "text": q["text"], "now_ms": int(q["now_ms"]), "cap_ms": int(q["cap_pos"]), "events": [dict(e) for e in by_work.get(q["work"], [])], "work": q["work"], "qtype": ans[q["id"]].get("qtype"), "correct": ans[q["id"]].get("correct", [])})
    return reqs, ans


def run(pred_mod, req, params=None):
    if params is None:
        if pred_mod.__name__ == "predict": pass
        a, ids = pred_mod.predict(req); return a, ids, {}
    a, ids, d = pred_mod.predict_core(req, params)
    return a, ids, d


def main():
    reqs, ans = load_pilot()
    RNG = __import__("random").Random(606)
    future = []; hidden = []
    for i in range(0, len(reqs), 4):
        q = reqs[i]; corr = set(q["correct"])
        if not corr: continue
        rf = copy.deepcopy(q); rf["qid"] = q["qid"] + "_future"
        for e in rf["events"]:
            if e["id"] in corr: e["available_ms"] = q["now_ms"] + 10 ** 9
        future.append(rf)
        rh = copy.deepcopy(q); rh["qid"] = q["qid"] + "_hidden"; rh["events"] = [e for e in rh["events"] if e["id"] not in corr]
        hidden.append(rh)
        if len(future) >= 60: break
    nonexist = []
    for i in range(40):
        tok = f"架空{chr(0x30A2 + i % 20)}{chr(0x30AB + (i * 3) % 20)}XY{i}"
        work = reqs[i % len(reqs)]["work"]
        base_q = reqs[i % len(reqs)]
        nonexist.append({"qid": f"nonexist_{i}", "text": f"「{tok}」についての記述は？", "now_ms": base_q["now_ms"], "cap_ms": base_q["cap_ms"], "events": [dict(e) for e in base_q["events"]], "work": work})
    # contradiction: duplicate correct evidence with a conflicting number
    contradiction = []; n = 0
    for q in reqs:
        if n >= 30: break
        if re.search(r"現在|今の|最新|更新", q["text"]): continue
        corr = q["correct"]; ce = next((e for e in q["events"] if e["id"] in corr), None)
        if ce is None: continue
        m = re.search(r"[0-9０-９]+", ce["text"])
        if not m: continue
        c2 = copy.deepcopy(q); c2["qid"] = q["qid"] + "_contra"; ev2 = copy.deepcopy(ce); ev2["id"] = ce["id"] + "_conflict"
        ev2["text"] = ce["text"][:m.start()] + str(int(m.group(0)) + 1) + ce["text"][m.end():]; ev2["available_ms"] = ce["available_ms"] + 1
        c2["events"] = c2["events"] + [ev2]; contradiction.append(c2); n += 1
    sets = {"answerable": reqs, "future_reject": future, "evidence_hidden_reject": hidden, "nonexistent_reject": nonexist, "contradiction_reject": contradiction}
    out = {"note": "Public Stage-2 pilot + constructed reject sets; NOT sealed. v3 vs Stage-5 v2 frozen defaults, no tuning on these sets.", "sets": {}, "comparison": {}}
    for name, rows in sets.items():
        for ver, mod in [("v2", V2), ("v3", V3)]:
            answered = 0; idhit = 0; abstain = 0; schema = 0; lat = 0.0
            for r in rows:
                t0 = time.time()
                a, ids = mod.predict(r)
                lat += time.time() - t0
                if len(ids) <= 6 and (a is None or isinstance(a, str)): schema += 1
                if a is None and len(ids) == 0: abstain += 1
                else: answered += 1
                if name == "answerable" and a is not None and any(c in ids for c in r.get("correct", [])): idhit += 1
            n = max(1, len(rows)); m = {"n": len(rows), "schema_valid_rate": round(schema / n, 4), "answered_rate": round(answered / n, 4), "abstain_rate": round(abstain / n, 4), "latency_ms_per_query": round(1000 * lat / n, 3)}
            if name == "answerable": m["id_hit@6_rate"] = round(idhit / n, 4); m["answered_id_hit@6"] = round(idhit / max(1, answered), 4)
            out["sets"].setdefault(name, {})[ver] = m
    # mini-GT from Stage5 (if present)
    mg_rec = STAGE5 / "results" / "mini_gt_records.jsonl"; mg_q = STAGE5 / "results" / "mini_gt_queries.jsonl"
    if mg_rec.exists() and mg_q.exists():
        recs = [json.loads(l) for l in mg_rec.read_text(encoding="utf-8").splitlines() if l.strip()]
        qs = [json.loads(l) for l in mg_q.read_text(encoding="utf-8").splitlines() if l.strip()]
        mg_rows = []
        for q in qs:
            evs = [{"id": r["id"], "available_ms": r["available_ms"], "media_ms": r["media_ms"], "modality": "text", "text": r["text"]} for r in recs if r["work"] == q["work"]]
            mg_rows.append({"qid": q["id"], "text": q["text"], "now_ms": q["now_ms"], "cap_ms": q["cap_ms"], "events": evs, "expected": q["expected"], "correct": q["correct"]})
        for ver, mod in [("v2", V2), ("v3", V3)]:
            ansr = [q for q in mg_rows if q["expected"] == "answer"]; rej = [q for q in mg_rows if q["expected"] == "reject"]
            hit = 0; ansd = 0; rejab = 0
            for q in ansr:
                a, ids = mod.predict(q); ansd += int(a is not None); hit += int(any(c in ids for c in q["correct"]))
            for q in rej:
                a, ids = mod.predict(q); rejab += int(a is None and len(ids) == 0)
            out["sets"]["mini_gt_real_films"] = out["sets"].get("mini_gt_real_films", {}); out["sets"]["mini_gt_real_films"][ver] = {"n_answerable": len(ansr), "n_reject": len(rej), "answerable_answered_rate": round(ansd / max(1, len(ansr)), 4), "answerable_id_hit@6_rate": round(hit / max(1, len(ansr)), 4), "reject_abstain_recall": round(rejab / max(1, len(rej)), 4), "reject_over_answer_rate": round(1 - rejab / max(1, len(rej)), 4)}
    # static purity v3
    import ast
    src = (STAGE6 / "independent_submission_v3" / "predict.py").read_text(encoding="utf-8"); tree = ast.parse(src); imps = set(); opens = []
    for n in ast.walk(tree):
        if isinstance(n, ast.Import): imps |= {a.name.split(".")[0] for a in n.names}
        if isinstance(n, ast.ImportFrom) and n.module: imps.add(n.module.split(".")[0])
        if isinstance(n, ast.Call):
            f = n.func
            if isinstance(f, ast.Name) and f.id == "open": opens.append("builtin_open")
            elif isinstance(f, ast.Attribute) and f.attr == "open": opens.append((f.value.id if isinstance(f.value, ast.Name) else "?") + ".open")
    out["v3_static_purity"] = {"imports": sorted(imps), "stdlib_only": imps <= {"base64", "io", "math", "re", "struct", "unicodedata", "wave", "zlib"}, "open_calls": opens, "file_io": "builtin_open" in opens, "network_or_logging": any(w in src for w in ["requests", "socket", "urllib", "print(", "logging"])}
    (R / "rejection_v3_eval.json").write_text(json.dumps(out, ensure_ascii=False, indent=2), encoding="utf-8")
    print(json.dumps(out["sets"], ensure_ascii=False, indent=1)); print(out["v3_static_purity"])


if __name__ == "__main__":
    main()
