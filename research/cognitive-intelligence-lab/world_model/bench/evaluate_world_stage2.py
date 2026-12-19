"""Stage 2 Dynamic World Model evaluation (structured-oracle vs raw multimodal extraction).

Runs on CPU with stdlib only:
1. Raw multimodal suite (dev/test): rule-based extraction metrics, pronoun resolution, modality breakdown,
   causal-vs-correlation trap checks, and downstream state QA with the oracle structured events vs raw-extracted
   events kept strictly separate.
2. Public-domain Aozora annotation sentences: raw extraction probe against single-annotator structured labels.
3. Long-Video Teacher Lab narrative events: raw evidence-quote extraction probe (teacher labels are a weak proxy).
4. Re-runs existing structured-oracle evaluations (synthetic test, Stage7, Aozora, long-video) as reference,
   clearly labelled as structured-input performance.
"""
from __future__ import annotations

import argparse
import json
import sys
import time
from collections import Counter, defaultdict
from pathlib import Path
from typing import Any

ROOT = Path(__file__).resolve().parent.parent
for p in (ROOT, ROOT / "bench"):
    if str(p) not in sys.path:
        sys.path.insert(0, str(p))

from dwb.raw_extract import RawEventExtractor
from dwb.schema import event_from_dict, from_narrative_event
from dwb.text import canonical_value, normalize
from dwb.engine import WorldModelEngine
from dwb.query import option_match

RAW_DIR = ROOT / "data" / "raw_suite"
TARGET_TYPES = {"location", "possession", "emotion", "relation", "causal_claim", "prediction", "foreshadow_hint", "payoff"}


def _norm(v: Any) -> str:
    return canonical_value(str(v or "")).lower().strip()


def event_matches_atom(e: Any, atom: dict[str, Any]) -> bool:
    if e.event_type != atom["event_type"]:
        return False
    a = atom.get("attrs") or {}
    x = e.attrs or {}
    et = e.event_type
    if et == "location":
        return _norm(x.get("person")) == _norm(a.get("person")) and _norm(x.get("place")) == _norm(a.get("place"))
    if et == "possession":
        return _norm(x.get("owner")) == _norm(a.get("owner")) and _norm(x.get("object")) == _norm(a.get("object"))
    if et == "emotion":
        return _norm(x.get("person")) == _norm(a.get("person")) and _norm(x.get("emotion")) == _norm(a.get("emotion"))
    if et == "relation":
        p1 = sorted([_norm(x.get("a")), _norm(x.get("b"))])
        p2 = sorted([_norm(a.get("a")), _norm(a.get("b"))])
        return p1 == p2 and _norm(x.get("relation")) == _norm(a.get("relation"))
    return True


def prf(tp: int, fp: int, fn: int) -> dict[str, float]:
    p = tp / (tp + fp) if tp + fp else 0.0
    r = tp / (tp + fn) if tp + fn else 0.0
    f = 2 * p * r / (p + r) if p + r else 0.0
    return {"precision": round(p, 4), "recall": round(r, 4), "f1": round(f, 4), "tp": tp, "fp": fp, "fn": fn}


def eval_raw_scenario(sc: dict[str, Any]) -> dict[str, Any]:
    obs = sc["observations"]
    obs_by_id = {o["id"]: o for o in obs}
    ex = RawEventExtractor()
    res = ex.extract_stream(obs)
    events = res["events"]
    target_events = [e for e in events if e.event_type in TARGET_TYPES]
    # per-obs extracted events for atoms
    obs_of_event: dict[str, str] = {}
    for e in events:
        parts = e.event_id.split(":")
        # id format raw:source:obsid:si:suffix -> obs id is second from end? source may contain ':' so parse via raw.obs_id
        obs_of_event[e.event_id] = str((e.raw or {}).get("obs_id", ""))
    used_ext = set()
    tp = fp = fn = 0
    type_counts = defaultdict(lambda: {"tp": 0, "fp": 0, "fn": 0})
    modality_counts = defaultdict(lambda: {"tp": 0, "fp": 0, "fn": 0})
    pronoun_total = 0
    pronoun_correct = 0
    trap_false_causal = 0
    trap_sentences = 0
    gold_atoms = sc.get("gold_atoms", [])
    gold_keys = set()
    for atom in gold_atoms:
        oid = atom["obs_id"]
        modality = atom.get("modality", "text")
        gold_keys.add((oid, atom["event_type"]))
        match = None
        for e in target_events:
            if e.event_id in used_ext:
                continue
            if obs_of_event.get(e.event_id) == oid and event_matches_atom(e, atom):
                match = e
                break
        if match is not None:
            used_ext.add(match.event_id)
            tp += 1
            type_counts[atom["event_type"]]["tp"] += 1
            modality_counts[modality]["tp"] += 1
        else:
            fn += 1
            type_counts[atom["event_type"]]["fn"] += 1
            modality_counts[modality]["fn"] += 1
        if atom.get("pronoun_used"):
            pronoun_total += 1
            if match is not None:
                person = match.attrs.get("owner") or match.attrs.get("person") or match.attrs.get("a")
                if _norm(person) == _norm(atom.get("expected_person")):
                    pronoun_correct += 1
    for e in target_events:
        if e.event_id in used_ext:
            continue
        # attribute to source observation modality
        oid = obs_of_event.get(e.event_id, "")
        modality = (obs_by_id.get(oid) or {}).get("modality", "text")
        key = (oid, e.event_type)
        # gold atom exists but attribute mismatch counts as FP for same obs (and FN already counted)
        fp += 1
        type_counts[e.event_type]["fp"] += 1
        modality_counts[modality]["fp"] += 1
        if oid.endswith("corr_trap") and e.event_type == "causal_claim":
            trap_false_causal += 1
    for o in obs:
        if o["id"].endswith("corr_trap"):
            trap_sentences += 1
            if any(obs_of_event.get(e.event_id) == o["id"] and e.event_type == "causal_claim" for e in events):
                pass  # counted above
    # correlation trap FP also count non-target? causal_claim is target
    return {
        "scenario_id": sc["scenario_id"],
        "events_total": len(events),
        "target_events": len(target_events),
        "tp": tp, "fp": fp, "fn": fn,
        "type_breakdown": {k: dict(v) for k, v in type_counts.items()},
        "modality_breakdown": {k: dict(v) for k, v in modality_counts.items()},
        "pronoun_total": pronoun_total, "pronoun_correct": pronoun_correct,
        "trap_false_causal": trap_false_causal, "trap_sentences": trap_sentences,
        "pronoun_log": res["pronoun_log"],
    }


def qa_accuracy(eng: WorldModelEngine, sc: dict[str, Any]) -> dict[str, Any]:
    total = 0
    correct = 0
    abst_total = 0
    abst_hit = 0
    over = 0
    per_kind = defaultdict(lambda: {"n": 0, "correct": 0, "abstained": 0})
    errors = []
    for qa in sc["qas"]:
        ans = eng.answer_question(qa["question"], qa["options"], qa["now_ms"], 10 ** 15)
        pred = option_match(ans.text, qa["options"])
        ok = (pred == qa["gold_index"]) or (qa.get("abstain_gold") and bool(ans.abstained))
        total += 1
        if ok:
            correct += 1
        if qa.get("abstain_gold"):
            abst_total += 1
            if ans.abstained:
                abst_hit += 1
        else:
            if ans.abstained:
                over += 1
        pk = per_kind[qa["kind"]]
        pk["n"] += 1
        pk["correct"] += int(ok)
        pk["abstained"] += int(bool(ans.abstained))
        if not ok and len(errors) < 3:
            errors.append({"qid": qa["qid"], "kind": qa["kind"], "answer": ans.text, "abstained": ans.abstained,
                           "pred": pred, "gold": qa["gold_answer"], "reason": ans.details.get("abstain_reason")})
    return {"n": total, "correct": correct, "accuracy": round(correct / max(1, total), 4),
            "abstain_gold_n": abst_total, "abstain_hit": abst_hit, "over": over, "answerable": total - abst_total,
            "abstain_recall": round(abst_hit / max(1, abst_total), 4),
            "over_abstention": round(over / max(1, total - abst_total), 4),
            "per_kind": {k: dict(v) for k, v in per_kind.items()}, "errors": errors}


def build_engine(events: list[Any], variant: str = "full") -> WorldModelEngine:
    eng = WorldModelEngine(variant)
    ordered = sorted(events, key=lambda e: (e.available_time, e.media_ms, e.event_id))
    for ev in ordered:
        eng.ingest(ev)
    return eng


def evaluate_raw_split(split: str, scenarios: list[dict[str, Any]]) -> dict[str, Any]:
    t0 = time.process_time()
    agg = {"tp": 0, "fp": 0, "fn": 0}
    type_agg = defaultdict(lambda: {"tp": 0, "fp": 0, "fn": 0})
    mod_agg = defaultdict(lambda: {"tp": 0, "fp": 0, "fn": 0})
    pronoun_total = pronoun_correct = trap_fp = trap_n = 0
    oracle_qa = {"n": 0, "correct": 0, "abstain_gold_n": 0, "abstain_hit": 0, "over": 0, "answerable": 0}
    raw_qa = {"n": 0, "correct": 0, "abstain_gold_n": 0, "abstain_hit": 0, "over": 0, "answerable": 0}
    per_kind_oracle = defaultdict(lambda: [0, 0])
    per_kind_raw = defaultdict(lambda: [0, 0])
    extraction_rows = []
    qa_errors_raw = []
    n_events_extracted = 0
    for sc in scenarios:
        r = eval_raw_scenario(sc)
        extraction_rows.append(r)
        agg["tp"] += r["tp"]; agg["fp"] += r["fp"]; agg["fn"] += r["fn"]
        n_events_extracted += r["target_events"]
        for k, v in r["type_breakdown"].items():
            for kk in ("tp", "fp", "fn"):
                type_agg[k][kk] += v[kk]
        for k, v in r["modality_breakdown"].items():
            for kk in ("tp", "fp", "fn"):
                mod_agg[k][kk] += v[kk]
        pronoun_total += r["pronoun_total"]; pronoun_correct += r["pronoun_correct"]
        trap_fp += r["trap_false_causal"]; trap_n += r["trap_sentences"]
        # oracle pipeline: structured gold events directly to engine
        gold_obs = [event_from_dict(e) for e in sc["gold_events"]]
        oracle_eng = build_engine(gold_obs, "full")
        oq = qa_accuracy(oracle_eng, sc)
        # raw pipeline: extracted events from raw observations
        extracted = RawEventExtractor().extract_stream(sc["observations"])["events"]
        raw_eng = build_engine(extracted, "full")
        rq = qa_accuracy(raw_eng, sc)
        for acc, q in ((oracle_qa, oq), (raw_qa, rq)):
            acc["n"] += q["n"]; acc["correct"] += q["correct"]
            acc["abstain_gold_n"] += q["abstain_gold_n"]; acc["abstain_hit"] += q["abstain_hit"]
            acc["over"] += q["over"]; acc["answerable"] += q["n"] - q["abstain_gold_n"]
        for k, v in oq["per_kind"].items():
            per_kind_oracle[k][0] += v["correct"]; per_kind_oracle[k][1] += v["n"]
        for k, v in rq["per_kind"].items():
            per_kind_raw[k][0] += v["correct"]; per_kind_raw[k][1] += v["n"]
        for err in rq["errors"][:1]:
            if len(qa_errors_raw) < 12:
                qa_errors_raw.append({"scenario": sc["scenario_id"], **err})

    def qa_sum(a):
        return {"n": a["n"], "accuracy": round(a["correct"] / max(1, a["n"]), 4),
                "abstain_gold_n": a["abstain_gold_n"],
                "abstain_recall": round(a["abstain_hit"] / max(1, a["abstain_gold_n"]), 4),
                "over_abstention": round(a["over"] / max(1, a["answerable"]), 4),
                "per_kind": {k: {"n": v[1], "accuracy": round(v[0] / max(1, v[1]), 4)} for k, v in sorted(
                    (per_kind_oracle if a is oracle_qa else per_kind_raw).items())}}

    cpu = time.process_time() - t0
    return {
        "split": split, "scenarios": len(scenarios), "target_events_extracted": n_events_extracted,
        "extraction": {**prf(agg["tp"], agg["fp"], agg["fn"]),
                       "by_type": {k: prf(v["tp"], v["fp"], v["fn"]) for k, v in sorted(type_agg.items())},
                       "by_modality": {k: prf(v["tp"], v["fp"], v["fn"]) for k, v in sorted(mod_agg.items())}},
        "pronoun_resolution": {"n": pronoun_total, "correct": pronoun_correct,
                               "accuracy": round(pronoun_correct / max(1, pronoun_total), 4)},
        "causal_vs_correlation": {"correlation_trap_sentences": trap_n, "false_causal_on_traps": trap_fp,
                                  "spurious_causal_rate": round(trap_fp / max(1, trap_n), 4)},
        "downstream_qa": {"oracle_structured": qa_sum(oracle_qa), "raw_pipeline": qa_sum(raw_qa),
                          "gap_accuracy": round(qa_sum(oracle_qa)["accuracy"] - qa_sum(raw_qa)["accuracy"], 4)},
        "raw_qa_error_samples": qa_errors_raw,
        "cpu_time_s": round(cpu, 3),
        "per_scenario_extraction_sample": extraction_rows[:2],
    }


def evaluate_aozora_raw() -> dict[str, Any]:
    base = ROOT / "data" / "aozora"
    manifest = json.loads((base / "aozora_manifest.json").read_text(encoding="utf-8"))
    total_events = 0
    type_hits = 0
    slot_hits = 0
    rows = []
    type_total = Counter()
    type_hit = Counter()
    for w in manifest["works"]:
        work = json.loads((base / w["annotation_file"]).read_text(encoding="utf-8"))
        for ev in work["events"]:
            et = ev.get("event_type")
            if et not in ("location", "possession", "emotion", "relation"):
                continue
            text = ev.get("text", "")
            if not text:
                continue
            total_events += 1
            type_total[et] += 1
            attrs = ev.get("attrs") or {}
            obs = {"id": ev["event_id"], "modality": "text", "text": text, "time_ms": ev.get("media_ms", 0),
                   "source": "aozora_raw_probe"}
            ex = RawEventExtractor(source_prefix="aozora_raw", known_people=[attrs.get("person") or attrs.get("owner") or attrs.get("a") or ""])
            res = ex.extract_stream([obs])
            ok_type = False
            ok_slot = False
            for e in res["events"]:
                if e.event_type != et:
                    continue
                ok_type = True
                x = e.attrs or {}
                if et == "location":
                    slot_ok = _norm(x.get("person")) == _norm(attrs.get("person")) and _norm(x.get("place")) == _norm(attrs.get("place"))
                elif et == "possession":
                    slot_ok = _norm(x.get("owner")) == _norm(attrs.get("owner") or attrs.get("person")) and _norm(x.get("object")) == _norm(attrs.get("object"))
                elif et == "emotion":
                    slot_ok = _norm(x.get("person")) == _norm(attrs.get("person")) and _norm(x.get("emotion")) == _norm(attrs.get("emotion"))
                else:
                    pair_ok = sorted([_norm(x.get("a")), _norm(x.get("b"))]) == sorted([_norm(attrs.get("a")), _norm(attrs.get("b"))])
                    slot_ok = pair_ok and _norm(x.get("relation")) == _norm(attrs.get("relation"))
                if slot_ok:
                    ok_slot = True
                    break
            type_hits += int(ok_type)
            slot_hits += int(ok_slot)
            type_hit[et] += int(ok_type)
            if len(rows) < 20:
                rows.append({"work": work["work_id"], "event_id": ev["event_id"], "type": et, "text": text[:100],
                             "type_hit": ok_type, "slot_hit": ok_slot})
    return {"source": "Aozora Bunko structured annotations (single annotator) -> raw sentence probe",
            "state_events": total_events, "event_type_recall": round(type_hits / max(1, total_events), 4),
            "slot_match_recall": round(slot_hits / max(1, total_events), 4),
            "by_type_recall": {k: {"n": type_total[k], "type_recall": round(type_hit[k] / max(1, type_total[k]), 4)}
                               for k in sorted(type_total)}, "samples": rows[:12]}


def evaluate_longvideo_raw() -> dict[str, Any]:
    lv_dir = ROOT / "data" / "long_video"
    n_quotes = 0
    target = 0
    type_hit = 0
    slot_hit = 0
    extracted_total = 0
    per_type = Counter()
    hit_type = Counter()
    samples = []
    for p in sorted(lv_dir.glob("*.narrative.jsonl")):
        for line in p.open(encoding="utf-8"):
            if not line.strip():
                continue
            raw = json.loads(line)
            attrs = raw.get("attributes") or {}
            quote = attrs.get("evidence_quote")
            if not quote:
                continue
            n_quotes += 1
            ev = from_narrative_event(raw)
            modality = "subtitle"
            q = str(quote)
            if q.lower().startswith("ocr"):
                modality = "ocr"
            elif q.lower().startswith("asr"):
                modality = "asr"
            q = q.split(":", 1)[1].strip() if ":" in q else q
            obs = {"id": raw["event_id"], "modality": modality, "text": q, "time_ms": raw.get("media_ms", 0),
                   "source": f"longvideo_raw:{p.name}"}
            ex = RawEventExtractor(source_prefix="longvideo_raw")
            res = ex.extract_stream([obs])
            extracted_total += len(res["events"])
            et = ev.event_type
            if et in ("location", "possession", "emotion", "relation", "causal_claim", "prediction", "foreshadow_hint"):
                target += 1
                per_type[et] += 1
                matched = [e for e in res["events"] if e.event_type == et]
                if matched:
                    type_hit += 1
                    hit_type[et] += 1
                if len(samples) < 12 and et in ("location", "possession", "emotion", "relation"):
                    samples.append({"event_id": raw["event_id"], "type": et, "quote": q[:120],
                                    "teacher_attrs_keys": sorted((attrs or {}).keys())[:8],
                                    "extracted_types": sorted({e.event_type for e in res["events"]})})
    return {"source": "Long-Video Teacher Lab narrative events evidence_quote (teacher labels = weak proxy)",
            "quotes": n_quotes, "extracted_events": extracted_total,
            "state_relevant_teacher_events": target,
            "event_type_recall": round(type_hit / max(1, target), 4),
            "by_type": {k: {"n": per_type[k], "type_hit": hit_type[k]} for k in sorted(per_type)},
            "samples": samples}


def run_structured_reference() -> dict[str, Any]:
    """Structured-input reference metrics using the bundled evaluation modules (no raw extraction)."""
    out: dict[str, Any] = {}
    try:
        from evaluate_synth import evaluate_split, load_calibrators
        scenarios = [json.loads(l) for l in (ROOT / "data" / "synth" / "synth_test.jsonl").open(encoding="utf-8") if l.strip()]
        cals = None
        try:
            from evaluate_synth import fit_calibrators_for_variant  # type: ignore
        except Exception:
            pass
        s, _ = evaluate_split(scenarios, "full", "test", cals)
        keep = {}
        for k in ("qa", "calibration", "forecast", "causal", "retrieval", "contradiction", "duplicate_evidence", "future_leak", "deliberation", "recovery"):
            if k in s:
                keep[k] = s[k]
        out["synthetic_test_full_structured"] = keep
    except Exception as e:  # pragma: no cover
        out["synthetic_test_full_structured"] = {"error": f"{type(e).__name__}: {e}"}
    try:
        from evaluate_stage7 import evaluate_stage7_variant
        r = evaluate_stage7_variant("full", None, guard_audit=True)
        out["stage7_full_structured"] = {
            "dev": {k: r["dev"][k] for k in ("accuracy", "paraphrase_accuracy", "ece", "future_leak_count") if k in r["dev"]},
            "test": {k: r["test"][k] for k in ("accuracy", "paraphrase_accuracy", "ece", "future_leak_count", "guard_audit_n", "guard_audit_failures") if k in r["test"]},
        }
    except Exception as e:
        out["stage7_full_structured"] = {"error": f"{type(e).__name__}: {e}"}
    try:
        from evaluate_aozora import evaluate_aozora
        s, _ = evaluate_aozora("full", None)
        out["aozora_full_structured"] = {k: s[k] for k in ("qa", "retrieval", "future_leak", "resources") if k in s}
    except Exception as e:
        out["aozora_full_structured"] = {"error": f"{type(e).__name__}: {e}"}
    try:
        from evaluate_longvideo import evaluate_longvideo
        s = evaluate_longvideo("full")
        out["longvideo_full_structured"] = {k: s[k] for k in s if k not in ("fixtures_detail",)}
    except Exception as e:
        out["longvideo_full_structured"] = {"error": f"{type(e).__name__}: {e}"}
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", default=str(ROOT.parent / "results" / "world" / "world_stage2_eval.json"))
    ap.add_argument("--skip-structured-reference", action="store_true")
    args = ap.parse_args()
    t0 = time.process_time()
    dev = [json.loads(l) for l in (RAW_DIR / "dev.jsonl").open(encoding="utf-8") if l.strip()]
    test = [json.loads(l) for l in (RAW_DIR / "test.jsonl").open(encoding="utf-8") if l.strip()]
    result = {
        "synthetic_raw_suite": {
            "note": "synthetic artificial observations; dev/test disjoint vocabularies; oracle structured events vs raw extraction strictly separated",
            "dev": evaluate_raw_split("dev", dev),
            "test": evaluate_raw_split("test", test),
        },
        "aozora_raw_probe": evaluate_aozora_raw(),
        "longvideo_raw_probe": evaluate_longvideo_raw(),
    }
    if not args.skip_structured_reference:
        result["structured_reference"] = run_structured_reference()
    result["wall_seconds"] = round(time.process_time() - t0, 2)
    out = Path(args.out)
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text(json.dumps(result, ensure_ascii=False, indent=2), encoding="utf-8")
    print("wrote", out)
    for split in ("dev", "test"):
        r = result["synthetic_raw_suite"][split]
        print(split, "extraction", r["extraction"]["f1"], r["extraction"]["precision"], r["extraction"]["recall"],
              "pron", r["pronoun_resolution"]["accuracy"], "trap_fp", r["causal_vs_correlation"]["false_causal_on_traps"],
              "qa oracle/raw", r["downstream_qa"]["oracle_structured"]["accuracy"], r["downstream_qa"]["raw_pipeline"]["accuracy"],
              "abst", r["downstream_qa"]["oracle_structured"]["abstain_recall"], r["downstream_qa"]["raw_pipeline"]["abstain_recall"])
    print("aozora raw type/slot recall", result["aozora_raw_probe"]["event_type_recall"], result["aozora_raw_probe"]["slot_match_recall"])
    print("longvideo raw type recall", result["longvideo_raw_probe"]["event_type_recall"], "n", result["longvideo_raw_probe"]["state_relevant_teacher_events"])
    if "structured_reference" in result:
        for k, v in result["structured_reference"].items():
            print("structured", k, "error" if isinstance(v, dict) and "error" in v else "ok")


if __name__ == "__main__":
    main()
