"""Local exploratory test/calibration for Stage-5 independent submission v2.
Uses public Stage-2 pilot converted to protocol requests + constructed pseudo-reject
(evidence-withdrawn) queries + synthetic PNG/WAV/corrupt base64 stress cases.
This is NOT the sealed Astra evaluation."""
from __future__ import annotations
import base64, io, json, math, re, struct, subprocess, sys, time, wave
from pathlib import Path
import numpy as np
from PIL import Image

HERE = Path(__file__).resolve().parent
STAGE5 = HERE.parents[0]
ROOT = STAGE5.parents[1] / "continuous-cognition-lab"
STAGE2 = ROOT / "stage2"
SUB = STAGE5 / "independent_submission_v2"
sys.path.insert(0, str(SUB))
import predict as P

RESULTS = STAGE5 / "results"; RESULTS.mkdir(exist_ok=True)


def load_pilot():
    base = STAGE2 / "data" / "independent_v2"
    recs = [json.loads(l) for l in (base / "records.jsonl").read_text(encoding="utf-8").splitlines() if l.strip()]
    qs = [json.loads(l) for l in (base / "queries.jsonl").read_text(encoding="utf-8").splitlines() if l.strip()]
    ans = {json.loads(l)["id"]: json.loads(l) for l in (base / "answers.jsonl").read_text(encoding="utf-8").splitlines() if l.strip()}
    by_work = {}
    for r in recs:
        by_work.setdefault(r["work"], []).append({"id": r["id"], "available_ms": int(r["recorded_at"]), "media_ms": int(r["pos"]) if int(r["pos"]) >= 0 else 0, "modality": "text", "text": r["text"]})
    reqs = []
    for i, q in enumerate(qs):
        reqs.append({"qid": q["id"], "text": q["text"], "now_ms": int(q["now_ms"]), "cap_ms": int(q["cap_pos"]), "events": [dict(e) for e in by_work.get(q["work"], [])], "work": q["work"], "qtype": ans[q["id"]].get("qtype")})
    # pseudo-reject: hide correct evidence by future available_ms (evidence-absent-at-now)
    rejects = []
    for i in range(0, len(reqs), 3):
        if len(rejects) >= 80: break
        q = reqs[i]; a = ans[q["qid"]]; correct = set(a.get("correct", []))
        if not correct: continue
        r = {"qid": q["qid"] + "_reject", "text": q["text"], "now_ms": q["now_ms"], "cap_ms": q["cap_ms"], "events": [], "work": q["work"], "qtype": q["qtype"]}
        for e in q["events"]:
            e2 = dict(e)
            if e2["id"] in correct: e2["available_ms"] = q["now_ms"] + 10 ** 9
            r["events"].append(e2)
        rejects.append(r)
    return reqs, rejects, ans


def evaluate(reqs, rejects, params):
    def run(reqs):
        outs = []
        for r in reqs:
            ans, ids, diag = P.predict_core(r, params)
            outs.append((ans, ids, diag))
        return outs
    ao = run(reqs); ro = run(rejects)
    schema = 0; ans_answered = 0; idhit = 0; n_ans = 0
    for r, (ans, ids, diag) in zip(reqs, ao):
        if len(ids) <= 6 and (ans is None or isinstance(ans, str)): schema += 1
        if ans is not None: ans_answered += 1
        a = ans.get("id", "") if False else None
        # id hit requires answers file; pass ans separately below
    return ao, ro


def metrics(reqs, rejects, ans_map, params):
    ao = []; ro = []
    for r in reqs:
        a, ids, d = P.predict_core(r, params); ao.append((a, ids, d))
    for r in rejects:
        a, ids, d = P.predict_core(r, params); ro.append((a, ids, d))
    schema = sum(1 for a, ids, d in ao + ro if len(ids) <= 6 and (a is None or isinstance(a, str)))
    ans_answered = sum(1 for a, ids, d in ao if a is not None)
    idhit = sum(1 for r, (a, ids, d) in zip(reqs, ao) if a is not None and any(c in ids for c in ans_map[r["qid"]].get("correct", [])))
    reject_abstain = sum(1 for a, ids, d in ro if a is None and len(ids) == 0)
    answerable_abstain = len(ao) - ans_answered
    p_rej = reject_abstain; p_ans = ans_answered
    precision_abstain = p_rej / max(1, p_rej + answerable_abstain)
    recall_abstain = reject_abstain / max(1, len(ro))
    balanced = 0.5 * (ans_answered / max(1, len(ao)) + reject_abstain / max(1, len(ro)))
    return {"n_answerable": len(ao), "n_reject": len(ro), "schema_valid_rate": round(schema / max(1, len(ao) + len(ro)), 4),
            "answerable_answered_rate": round(ans_answered / max(1, len(ao)), 4), "answerable_id_hit@6_rate": round(idhit / max(1, len(ao)), 4),
            "reject_abstain_recall": round(recall_abstain, 4), "reject_over_answer_rate": round(1 - recall_abstain, 4),
            "abstain_precision": round(precision_abstain, 4), "balanced_answer_abstain_accuracy": round(balanced, 4)}


def make_wav_bytes(silence=True, sr=16000, dur=1.0):
    buf = io.BytesIO()
    with wave.open(buf, "wb") as w:
        w.setnchannels(1); w.setsampwidth(2); w.setframerate(sr)
        n = int(sr * dur)
        if silence: frames = struct.pack("<" + "h" * n, *([0] * n))
        else: frames = struct.pack("<" + "h" * n, *[int(12000 * math.sin(2 * math.pi * 440 * i / sr)) for i in range(n)])
        w.writeframes(frames)
    return buf.getvalue()


def main():
    reqs, rejects, ans_map = load_pilot()
    works = sorted({r["work"] for r in reqs})
    cal_works = set(works[:3]); test_works = set(works[3:])
    cal_a = [r for r in reqs if r["work"] in cal_works]; cal_r = [r for r in rejects if r["work"] in cal_works]
    test_a = [r for r in reqs if r["work"] in test_works]; test_r = [r for r in rejects if r["work"] in test_works]
    sweep = []
    for cov in [0.20, 0.25, 0.30, 0.34, 0.40, 0.45, 0.50, 0.60]:
        for mar in [0.0, 0.05, 0.10, 0.20]:
            for sal in [True, False]:
                p = {"cov_thr": cov, "margin_thr": mar, "salient_required": sal, "max_b64_len": 3_000_000}
                m = metrics(cal_a, cal_r, ans_map, p)
                sweep.append({"params": p, "calib": m})
    best = max(sweep, key=lambda x: (x["calib"]["balanced_answer_abstain_accuracy"], x["calib"]["reject_abstain_recall"], x["calib"]["answerable_id_hit@6_rate"]))
    best_params = best["params"]
    test_m = metrics(test_a, test_r, ans_map, best_params)
    all_m = metrics(reqs, rejects, ans_map, best_params)
    # default params (current predict.py) on all
    def_m = metrics(reqs, rejects, ans_map, P.DEFAULT_PARAMS)
    # latency
    t0 = time.time()
    for r in reqs: P.predict_core(r, best_params)
    lat_ans = (time.time() - t0) * 1000 / len(reqs)
    # PNG/WAV stress
    imgs = {"white": Image.new("RGB", (64, 64), (245, 245, 245)), "black": Image.new("RGB", (64, 64), (10, 10, 10)), "red": Image.new("RGB", (64, 64), (220, 20, 20))}
    media_cases = []
    for name, im in imgs.items():
        b = io.BytesIO(); im.save(b, format="PNG"); b64 = base64.b64encode(b.getvalue()).decode()
        for q in ["画面は明るい？", "画面は暗い？"]:
            x = {"qid": f"png_{name}", "text": q, "now_ms": 1000, "cap_ms": 1000, "events": [{"id": "img", "available_ms": 1, "media_ms": 1, "modality": "png", "text": b64}]}
            a, ids, d = P.predict_core(x, best_params)
            media_cases.append({"case": f"png_{name}", "query": q, "answer": a, "ids": ids, "diag": d})
    wavs = {"silence": make_wav_bytes(True), "tone": make_wav_bytes(False)}
    for name, wb in wavs.items():
        b64 = base64.b64encode(wb).decode()
        for q in ["無音ですか？静か？", "大きい音？"]:
            x = {"qid": f"wav_{name}", "text": q, "now_ms": 1000, "cap_ms": 1000, "events": [{"id": "snd", "available_ms": 1, "media_ms": 1, "modality": "wav", "text": b64}]}
            a, ids, d = P.predict_core(x, best_params)
            media_cases.append({"case": f"wav_{name}", "query": q, "answer": a, "ids": ids, "diag": d})
    corrupt_cases = []
    for label, mod, txt in [("invalid_b64", "png", "!!!not-base64@@@"), ("truncated_png", "png", base64.b64encode(b"\x89PNG\r\n\x1a\nshort").decode()),
                            ("empty", "wav", ""), ("huge_len", "png", "A" * 3_500_000), ("bad_wav", "wav", base64.b64encode(b"RIFFxxxxWAVE").decode())]:
        x = {"qid": label, "text": "これは何？", "now_ms": 1000, "cap_ms": 1000, "events": [{"id": "e", "available_ms": 1, "media_ms": 1, "modality": mod, "text": txt}]}
        try:
            a, ids, d = P.predict_core(x, best_params); corrupt_cases.append({"case": label, "ok": True, "answer": a, "ids": ids, "diag": d})
        except Exception as e:
            corrupt_cases.append({"case": label, "ok": False, "error": repr(e)})
    # schema subprocess run.py on mixture
    reqs_out = []
    for r in (test_a[:20] + test_r[:6]):
        reqs_out.append({"qid": r["qid"], "text": r["text"], "now_ms": r["now_ms"], "cap_ms": r["cap_ms"], "events": r["events"]})
    inp = "\n".join(json.dumps(x, ensure_ascii=False) for x in reqs_out) + "\n"
    t0 = time.time(); pr = subprocess.run([sys.executable, "run.py"], input=inp, text=True, capture_output=True, encoding="utf-8", cwd=str(SUB)); dt = time.time() - t0
    out_lines = [json.loads(l) for l in pr.stdout.splitlines() if l.strip()]
    sub_schema = sum(1 for o in out_lines if set(o.keys()) == {"qid", "answer", "ids"} and len(o["ids"]) <= 6 and (o["answer"] is None or isinstance(o["answer"], str)))
    out = {"note": "Local exploratory test on public Stage-2 independent pilot (272 answerable) + 80 evidence-withdrawn pseudo-reject queries; NOT sealed evaluation. Split calibration=3 works / held-out=3 works.",
           "data": {"n_answerable": len(reqs), "n_pseudo_reject": len(rejects), "reject_fraction": round(len(rejects) / (len(reqs) + len(rejects)), 3), "works": works, "cal_works": sorted(cal_works), "test_works": sorted(test_works)},
           "selected_params": best_params, "calibration_best": best["calib"], "heldout_test": test_m, "all_data": all_m, "default_params_in_predict_py": P.DEFAULT_PARAMS, "default_params_all_data": def_m,
           "latency_ms_per_query": round(lat_ans, 3), "sweep": sweep, "media_stress": media_cases, "corrupt_safe_fallback": corrupt_cases,
           "subprocess_run_py": {"n": len(reqs_out), "n_outputs": len(out_lines), "schema_valid": sub_schema, "stderr_tail": pr.stderr[-200:], "latency_ms_per_query": round(1000 * dt / max(1, len(reqs_out)), 2)}}
    (RESULTS / "independent_submission_v2_local_test.json").write_text(json.dumps(out, ensure_ascii=False, indent=2), encoding="utf-8")
    print(json.dumps({k: out[k] for k in ("selected_params", "calibration_best", "heldout_test", "all_data", "default_params_all_data", "latency_ms_per_query", "subprocess_run_py")}, ensure_ascii=False, indent=1))
    print("corrupt ok:", all(c["ok"] for c in corrupt_cases), "media sample:", [(c["case"], c["query"], c["answer"]) for c in media_cases[:8]])


if __name__ == "__main__":
    main()
