"""Stage-4 Phase 0: audit Stage-3 handoff, verify SHA256SUMS, reproduce key Stage-3
results (M_v3 retrieval, M_v1 baseline parity), inventory real-data assets."""
from __future__ import annotations
import copy, hashlib, json, platform, subprocess, sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
STAGE4 = HERE.parents[0]
LAB = HERE.parents[1]                    # real-world-cognition-lab
RESEARCH = HERE.parents[2]              # research/
# Absolute sibling Stage-3 research worktree (not the CRLF-converted copy inside this worktree)
STAGE3 = HERE.parents[4] / "Engawa-research-stage3" / "research" / "continuous-cognition-lab" / "stage3"
if not STAGE3.exists():
    STAGE3 = RESEARCH / "continuous-cognition-lab" / "stage3"
STAGE2 = HERE.parents[4] / "Engawa-research-stage3" / "research" / "continuous-cognition-lab" / "stage2"
if not STAGE2.exists():
    STAGE2 = RESEARCH / "continuous-cognition-lab" / "stage2"
STAGE3_CHECKOUT_COPY = RESEARCH / "continuous-cognition-lab" / "stage3"
sys.path.insert(0, str(STAGE3 / "scripts")); sys.path.insert(0, str(STAGE2 / "scripts")); sys.path.insert(0, str(RESEARCH / "continuous-cognition-lab" / "scripts"))
RESULTS = STAGE4 / "results"; RESULTS.mkdir(exist_ok=True)


def sha(p): return hashlib.sha256(Path(p).read_bytes()).hexdigest()


def main():
    out = {"phase": 0, "python": sys.version.split()[0], "platform": platform.platform(), "stage3_commit_expected": "4d00f9d1a2c5de7ef3b4d8bbfa7a356363af548a"}
    # 1 SHA verify Stage3 worktree
    sums = STAGE3 / "results" / "SHA256SUMS.txt"
    bad = []; n = 0
    for line in sums.read_text(encoding="utf-8").splitlines():
        if not line.strip(): continue
        h, f = line.split("  ", 1)
        p = STAGE3 / f
        n += 1
        if not p.exists() or sha(p) != h: bad.append(f)
    out["stage3_sha256_entries"] = n; out["stage3_sha256_mismatches"] = bad[:20]; out["stage3_sha256_mismatch_count"] = len(bad)
    # same check against the git-checkout copy (CRLF-converted on Windows) for audit finding
    bad2 = []; norm2 = 0
    for line in sums.read_text(encoding="utf-8").splitlines():
        if not line.strip(): continue
        h, f = line.split("  ", 1); p = STAGE3_CHECKOUT_COPY / f
        if not p.exists(): bad2.append(f); continue
        b = p.read_bytes()
        if hashlib.sha256(b).hexdigest() != h:
            bad2.append(f)
            if hashlib.sha256(b.replace(b"\r\n", b"\n")).hexdigest() == h: norm2 += 1
    out["stage3_checkout_copy_crlf_mismatch_count"] = len(bad2)
    out["stage3_checkout_copy_normalized_matches"] = norm2
    out["stage3_checkout_note"] = "core.autocrlf=true converts LF to CRLF on fresh Windows checkout, so raw-byte SHA256 differs for text files while LF-normalized content matches. Stage-4 fixes this with .gitattributes * -text."
    # 2 git info
    try:
        out["stage4_git_head"] = subprocess.run(["git", "-C", str(STAGE4), "rev-parse", "HEAD"], capture_output=True, text=True).stdout.strip()
        out["stage4_git_branch"] = subprocess.run(["git", "-C", str(STAGE4), "branch", "--show-current"], capture_output=True, text=True).stdout.strip()
    except Exception as e:
        out["git_error"] = repr(e)
    # 3 reproduce M_v1 / M_v3 on Stage-2 independent pilot
    from stage2_memory import QueryInput, load_records_jsonl, M_v1
    from stage3_memory import M_v3
    base = STAGE2 / "data" / "independent_v2"
    recs = load_records_jsonl(base / "records.jsonl")
    qs = [QueryInput(**json.loads(l)) for l in (base / "queries.jsonl").read_text(encoding="utf-8").splitlines() if l.strip()]
    ans = {json.loads(l)["id"]: json.loads(l) for l in (base / "answers.jsonl").read_text(encoding="utf-8").splitlines() if l.strip()}
    # minimal deterministic eval consistent with Stage2 (strict budget via stage2 independent script)
    from run_stage2_independent import eval_suite
    s1 = eval_suite("M_v1_lex", M_v1(copy.deepcopy(recs)), recs, qs, ans, None)
    s3 = eval_suite("M_v3_full", M_v3(copy.deepcopy(recs)), recs, qs, ans, None)
    stored_s2 = json.loads((STAGE2 / "results" / "stage2_independent.json").read_text(encoding="utf-8"))
    stored_s3 = json.loads((STAGE3 / "results" / "stage3_retrieval_eval.json").read_text(encoding="utf-8"))
    out["reproduction"] = {
        "M_v1_lex_work_equal": round(s1["work_equal_success"], 4), "M_v1_lex_stored": round(stored_s2["systems"]["M_v1_lex"]["work_equal_success"], 4),
        "M_v1_lex_all_query": round(s1["micro_all_query_success"], 4), "M_v1_lex_stored_all_query": round(stored_s2["systems"]["M_v1_lex"]["micro_all_query_success"], 4),
        "M_v3_full_work_equal": round(s3["work_equal_success"], 4), "M_v3_full_stored": round(stored_s3["systems"]["M_v3_full"]["work_equal_success"], 4),
        "M_v3_causal": round(s3["by_qtype"]["causal"]["all_query_success"], 4), "M_v3_foreshadow": round(s3["by_qtype"]["foreshadow"]["all_query_success"], 4),
        "n_queries": len(qs), "n_records": len(recs)}
    # 4 inventory of Stage-3 deliverables & data_raw
    required_stage3 = ["STAGE3_FINAL_REPORT_JA.md", "ANDROID_INTEGRATION_HANDOFF.md", "INDEPENDENT_EVALUATION_HANDOFF.md", "RESEARCH_STATE.json", "MODEL_COMPARISON.csv", "ABLATION_RESULTS.csv", "results/SHA256SUMS.txt", "independent_submission/predict.py"]
    out["stage3_handoff_files"] = {f: (STAGE3 / f).exists() for f in required_stage3}
    out["data_raw_inventory"] = {p.name: p.stat().st_size for p in sorted((STAGE4 / "data_raw").glob("*")) if p.is_file()}
    # 5 Stage-3 key numbers for comparison (from stored JSON)
    out["stage3_reference"] = json.loads((STAGE3 / "RESEARCH_STATE.json").read_text(encoding="utf-8")).get("headline_results", {})
    (RESULTS / "phase0_baseline_audit.json").write_text(json.dumps(out, ensure_ascii=False, indent=2), encoding="utf-8")
    print(json.dumps({k: v for k, v in out.items() if k not in ("stage3_reference",)}, ensure_ascii=False, indent=2)[:2200])


if __name__ == "__main__":
    main()
