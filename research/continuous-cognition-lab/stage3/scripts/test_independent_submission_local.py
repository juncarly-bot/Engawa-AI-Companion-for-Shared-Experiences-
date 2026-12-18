"""Local-only protocol/schema smoke test for the Stage-3 independent submission.
Converts the *public* Stage-2 independent pilot into protocol requests and measures
schema compliance and a proxy id-hit. This is NOT the sealed independent evaluation."""
from __future__ import annotations
import json, subprocess, sys, time
from pathlib import Path

HERE = Path(__file__).resolve().parent
STAGE3 = HERE.parents[0]; COG = HERE.parents[1]; STAGE2 = COG / "stage2"
SUB = STAGE3 / "independent_submission"
R = STAGE3 / "results"


def main():
    base = STAGE2 / "data" / "independent_v2"
    recs = [json.loads(l) for l in (base / "records.jsonl").read_text(encoding="utf-8").splitlines() if l.strip()]
    qs = [json.loads(l) for l in (base / "queries.jsonl").read_text(encoding="utf-8").splitlines() if l.strip()]
    ans = {json.loads(l)["id"]: json.loads(l) for l in (base / "answers.jsonl").read_text(encoding="utf-8").splitlines() if l.strip()}
    by_work = {}
    for r in recs:
        ev = {"id": r["id"], "available_ms": int(r["recorded_at"]), "media_ms": int(r["pos"]) if int(r["pos"]) >= 0 else 0,
              "modality": "text", "text": r["text"]}
        by_work.setdefault(r["work"], []).append(ev)
    reqs = []
    for q in qs:
        reqs.append({"qid": q["id"], "text": q["text"], "now_ms": int(q["now_ms"]), "cap_ms": int(q["cap_pos"]), "events": by_work.get(q["work"], [])})
    inp = "\n".join(json.dumps(x, ensure_ascii=False) for x in reqs) + "\n"
    t0 = time.time()
    p = subprocess.run([sys.executable, "run.py"], input=inp, text=True, capture_output=True, encoding="utf-8", cwd=str(SUB))
    dt = time.time() - t0
    outs = [json.loads(l) for l in p.stdout.splitlines() if l.strip()] if p.stdout.strip() else []
    schema_ok = 0; id_hit = 0; answered = 0; ids_le6 = 0
    answ_by_qtype = {}
    for o in outs:
        qid = o.get("qid"); a = ans.get(qid, {})
        if set(o.keys()) == {"qid", "answer", "ids"} and isinstance(o["ids"], list) and (o["answer"] is None or isinstance(o["answer"], str)) and all(isinstance(i, str) for i in o["ids"]):
            schema_ok += 1
        if len(o["ids"]) <= 6: ids_le6 += 1
        if o["answer"] is not None: answered += 1
        correct = a.get("correct", [])
        hit = int(any(c in o["ids"] for c in correct))
        if a.get("qtype") != "order": id_hit += hit
        qt = a.get("qtype", "?")
        answ_by_qtype.setdefault(qt, []).append(hit)
    summary = {
        "note": "Local protocol conversion test on public Stage-2 independent pilot; NOT sealed independent evaluation.",
        "n_requests": len(reqs), "n_outputs": len(outs), "schema_valid_rate": round(schema_ok / max(1, len(reqs)), 4),
        "ids_le6_rate": round(ids_le6 / max(1, len(reqs)), 4), "answered_rate": round(answered / max(1, len(reqs)), 4),
        "answered_n": answered, "id_hit_at_6_rate_non_order": round(id_hit / max(1, sum(1 for q in qs if ans[q["id"]].get("qtype") != "order")), 4),
        "by_qtype_id_hit": {k: round(float(sum(v) / len(v)), 4) for k, v in answ_by_qtype.items()},
        "total_latency_s": round(dt, 3), "mean_latency_ms_per_query": round(1000 * dt / max(1, len(reqs)), 2),
        "stderr_tail": p.stderr[-300:] if p.stderr else ""}
    (R / "independent_submission_local_test.json").write_text(json.dumps(summary, ensure_ascii=False, indent=2), encoding="utf-8")
    print(json.dumps(summary, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
