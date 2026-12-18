"""Evaluate Stage-2 L4 teacher trial: visual QA accuracy + retrieval with teacher captions
vs oracle visual observations (separation of perception error and retrieval)."""
from __future__ import annotations
import copy, json, sys
from pathlib import Path
import numpy as np

HERE = Path(__file__).resolve().parent
STAGE2 = HERE.parents[0]
sys.path.insert(0, str(HERE))
sys.path.insert(0, str(HERE.parents[1] / "scripts"))
from stage2_memory import Record, QueryInput, load_records_jsonl, M_v1
from run_stage2_independent import eval_suite, budget, strict_hit

OUT = STAGE2 / "gpu" / "outputs"
DATA = STAGE2 / "data" / "independent_v2"
RESULTS = STAGE2 / "results"
T0 = 1_800_000_000_000
DAY = 86_400_000
WORK_MAP = {"skyline": ("蒼穹レース Skyline Sprint", 1), "mist": ("霧の遺跡 Mist Relic", 2),
            "kitchen": ("ピクセルキッチン Pixel Kitchen", 3), "cafe": ("放課後のカフェ After-School Cafe", 4),
            "math": ("一次関数と二次方程式の10分レッスン", 5)}


def main():
    # Use the balanced-option re-evaluation (the first pass had all correct answers at A and is invalid).
    qa_path = OUT / "qa_results_balanced.jsonl"
    if not qa_path.exists():
        qa_path = OUT / "qa_results.jsonl"
    qa_rows = [json.loads(l) for l in qa_path.read_text(encoding="utf-8").splitlines() if l.strip()]
    qa_by_work = {}
    for r in qa_rows:
        qa_by_work.setdefault(r["work"], []).append(r["correct"])
    metrics_path = OUT / "qa_balanced_metrics.json"
    if not metrics_path.exists():
        metrics_path = OUT / "qa_metrics.json"
    qa_metrics = json.loads(metrics_path.read_text(encoding="utf-8")) if metrics_path.exists() else {}
    # strip error entries from initial failed run
    valid_qa = [r for r in qa_rows if "error" not in r]
    teacher_acc = float(np.mean([r["correct"] for r in valid_qa])) if valid_qa else None
    # captions: 70 extra + 30 QA frames
    obs = []
    for fn in ("teacher_obs_raw.jsonl", "teacher_obs_qa_frames.jsonl"):
        p = OUT / fn
        if p.exists():
            for l in p.read_text(encoding="utf-8").splitlines():
                if l.strip():
                    obs.append(json.loads(l))
    # dedupe by (work_key,t_ms)
    seen = {}
    for o in obs:
        seen[(o["work_key"], int(o["t_ms"]))] = o
    obs = list(seen.values())
    # build teacher records
    base = load_records_jsonl(DATA / "records.jsonl")
    queries = [QueryInput(**json.loads(l)) for l in (DATA / "queries.jsonl").read_text(encoding="utf-8").splitlines() if l.strip()]
    answers = {json.loads(l)["id"]: json.loads(l) for l in (DATA / "answers.jsonl").read_text(encoding="utf-8").splitlines() if l.strip()}
    teacher_recs = []
    for o in obs:
        if o["work_key"] not in WORK_MAP:
            continue
        title, day = WORK_MAP[o["work_key"]]
        t = int(o["t_ms"])
        teacher_recs.append(Record(
            id=f"teacher/{o['work_key']}/{t:06d}", text=f"【映像 {t//60000:02d}:{t//1000%60:02d}】{o['text']}",
            kind="episode", work=title, episode=1, pos=t, recorded_at=T0 - day * DAY + t,
            valid_from=t, valid_to=-1, importance=65, emotion=45, confidence=65, source="ai",
            approved=False, entities=[f"{title}/teacher_observation"], modality="teacher_visual",
        ))
    # oracle corpus without oracle visual + with teacher visual
    no_oracle_visual = [r for r in base if r.modality != "visual"]
    corpus_teacher = no_oracle_visual + teacher_recs
    corpus_oracle = copy.deepcopy(base)
    # For the teacher-observation corpus, an oracle visual evidence ID must be substituted by
    # the nearest teacher caption record of the same work (evidence is the teacher's own output,
    # not the oracle text). Queries are unchanged; only evidence IDs are mapped.
    oracle_visual = [r for r in base if r.modality == "visual"]
    vmap = {}
    for r in oracle_visual:
        cands = [t for t in teacher_recs if t.work == r.work]
        if cands:
            best = min(cands, key=lambda t: abs(t.pos - r.pos))
            vmap[r.id] = best.id
    answers_teacher = copy.deepcopy(answers)
    for a in answers_teacher.values():
        a["correct"] = [vmap.get(c, c) for c in a.get("correct", [])]
        a["wrong"] = [vmap.get(c, c) for c in a.get("wrong", [])]
    res = {"teacher_qa": {"n_valid": len(valid_qa), "accuracy": teacher_acc,
                          "by_work": {w: {"n": len(v), "acc": float(np.mean(v))} for w, v in qa_by_work.items() if any("error" not in r for r in qa_rows)},
                          "error_entries": len(qa_rows) - len(valid_qa),
                          "qa_metrics": qa_metrics},
           "teacher_observations": {"n_captions": len(teacher_recs),
                                    "by_work": {k: sum(1 for r in teacher_recs if r.work == WORK_MAP[k][0]) for k in WORK_MAP},
                                    "caption_latency_mean_s": float(np.mean([o.get("latency_s", 0) for o in obs if o.get("latency_s")])) if obs else None},
           "retrieval": {}}
    for label, corpus in [("oracle_visual", corpus_oracle), ("teacher_visual", corpus_teacher),
                          ("oracle_audio_text_no_visual", [r for r in base if r.modality != "visual"])]:
        ans_for = answers_teacher if label == "teacher_visual" else answers
        sysm = M_v1(copy.deepcopy(corpus))
        s = eval_suite("M_v1_lex", sysm, corpus, queries, ans_for, None)
        avq = [q for q in queries if answers[q.id]["qtype"] == "av_visual"]
        avs = eval_suite("M_v1_lex", sysm, corpus, avq, ans_for, None)
        res.setdefault("mapped_visual_evidence", {})[label] = len(vmap) if label == "teacher_visual" else None
        res["retrieval"][label] = {"work_equal_success": s["work_equal_success"],
                                   "micro_all_query_success": s["micro_all_query_success"],
                                   "av_visual_n": len(avq), "av_visual_work_equal_success": avs["work_equal_success"],
                                   "av_visual_micro_success": avs["micro_all_query_success"],
                                   "av_visual_by_qtype": avs["by_qtype"]}
        print(label, res["retrieval"][label], flush=True)
    # caption lexical overlap diagnostic with authored ground-truth visual descriptions at same timestamp/work
    vis_by_work = {}
    for r in base:
        if r.modality == "visual":
            vis_by_work.setdefault(r.work, []).append(r)
    overlaps = []
    for o in obs:
        if o["work_key"] not in WORK_MAP:
            continue
        title, _ = WORK_MAP[o["work_key"]]
        # nearest oracle visual record within 2.5 s
        cand = sorted(vis_by_work.get(title, []), key=lambda r: abs(r.pos - int(o["t_ms"])))
        if cand and abs(cand[0].pos - int(o["t_ms"])) <= 2500:
            a = set(o["text"]) ; b = set(cand[0].text)
            if a and b:
                overlaps.append(len(a & b) / len(a | b))
    res["caption_char_overlap_with_oracle_nearby"] = float(np.mean(overlaps)) if overlaps else None
    res["caption_overlap_n_pairs"] = len(overlaps)
    (RESULTS / "teacher_eval.json").write_text(json.dumps(res, ensure_ascii=False, indent=2), encoding="utf-8")
    print(json.dumps({k: v for k, v in res.items() if k != "teacher_qa"}, ensure_ascii=False, indent=2)[:3000])
    print("QA accuracy", teacher_acc)


if __name__ == "__main__":
    main()
