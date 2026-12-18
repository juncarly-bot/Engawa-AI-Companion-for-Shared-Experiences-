"""Evaluate M_v3 (causal/foreshadow resolvers) on Stage-2 independent pilot and
controlled seed42 regression; compare with Stage-2 baselines stored results."""
from __future__ import annotations
import copy, json, sys
from pathlib import Path
import numpy as np

HERE = Path(__file__).resolve().parent
STAGE3 = HERE.parents[0]
COG = HERE.parents[1]
STAGE2 = COG / "stage2"
sys.path.insert(0, str(HERE)); sys.path.insert(0, str(STAGE2 / "scripts")); sys.path.insert(0, str(COG / "scripts"))
from stage2_memory import QueryInput, load_records_jsonl, M_v1  # noqa: E402
from stage3_memory import M_v3  # noqa: E402
from run_stage2_independent import eval_suite, MODALITY_VIEWS  # noqa: E402

RESULTS = STAGE3 / "results"; RESULTS.mkdir(exist_ok=True)


def main():
    base = STAGE2 / "data" / "independent_v2"
    recs = load_records_jsonl(base / "records.jsonl")
    qs = [QueryInput(**json.loads(l)) for l in (base / "queries.jsonl").read_text(encoding="utf-8").splitlines() if l.strip()]
    answers = {json.loads(l)["id"]: json.loads(l) for l in (base / "answers.jsonl").read_text(encoding="utf-8").splitlines() if l.strip()}
    configs = {
        "M_v1_lex_reproduced": lambda: M_v1(copy.deepcopy(recs)),
        "M_v3_full": lambda: M_v3(copy.deepcopy(recs)),
        "M_v3_no_causal": lambda: M_v3(copy.deepcopy(recs), use_causal=False),
        "M_v3_no_foreshadow": lambda: M_v3(copy.deepcopy(recs), use_foreshadow=False),
        "M_v3_no_goal": lambda: M_v3(copy.deepcopy(recs), use_goal=False),
        "M_v3_no_type": lambda: M_v3(copy.deepcopy(recs), use_type=False),
    }
    out = {"suite": "Stage-2 independent_v2 pilot (6 works 272 q) evaluated for Stage-3 retrieval", "systems": {}}
    for name, factory in configs.items():
        s = eval_suite(name, factory(), recs, qs, answers, None)
        out["systems"][name] = s
        print(name, "work_eq", round(s["work_equal_success"], 4), "all", round(s["micro_all_query_success"], 4),
              "causal", round(s["by_qtype"].get("causal", {}).get("all_query_success", 0), 3),
              "foreshadow", round(s["by_qtype"].get("foreshadow", {}).get("all_query_success", 0), 3), flush=True)
    # Controlled v2 seed42 regression
    sd = STAGE2 / "data" / "controlled_v2" / "seed42"
    crecs = load_records_jsonl(sd / "records.jsonl")
    cqs = [QueryInput(**json.loads(l)) for l in (sd / "queries.jsonl").read_text(encoding="utf-8").splitlines() if l.strip()]
    cans = {json.loads(l)["id"]: json.loads(l) for l in (sd / "answers.jsonl").read_text(encoding="utf-8").splitlines() if l.strip()}
    reg = {}
    for name, sysm in [("M_v1_lex", M_v1(copy.deepcopy(crecs))), ("M_v3_full", M_v3(copy.deepcopy(crecs)))]:
        s = eval_suite(name, sysm, crecs, cqs, cans, None)
        reg[name] = {"work_equal_success": s["work_equal_success"], "micro_all_query_success": s["micro_all_query_success"],
                     "by_qtype": {k: v.get("all_query_success") for k, v in s["by_qtype"].items()}}
        print("controlled seed42", name, reg[name]["micro_all_query_success"], flush=True)
    out["controlled_seed42_regression"] = reg
    # stage2 baselines reference
    s2 = json.loads((STAGE2 / "results" / "stage2_independent.json").read_text(encoding="utf-8"))
    out["stage2_reference_baselines"] = {n: {"work_equal_success": v["work_equal_success"], "micro_all_query_success": v["micro_all_query_success"]}
                                         for n, v in s2["systems"].items()}
    (RESULTS / "stage3_retrieval_eval.json").write_text(json.dumps(out, ensure_ascii=False, indent=2), encoding="utf-8")


if __name__ == "__main__":
    main()
