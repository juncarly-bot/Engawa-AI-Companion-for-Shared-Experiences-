"""Assemble DATASET_MANIFEST.json / manifest.csv and license ledger for Stage 2.
Honest status: 6 exploratory works / 272 questions (not 64 works / 32 sealed works of v1.0 target)."""
from __future__ import annotations
import csv, hashlib, json
from collections import defaultdict
from pathlib import Path

HERE = Path(__file__).resolve().parent
STAGE2 = HERE.parents[0]
DATA = STAGE2 / "data"


def sha(path):
    return hashlib.sha256(Path(path).read_bytes()).hexdigest()


def main():
    ind = DATA / "independent_v2"
    recs = [json.loads(l) for l in (ind / "records.jsonl").read_text(encoding="utf-8").splitlines() if l.strip()]
    qs = [json.loads(l) for l in (ind / "queries.jsonl").read_text(encoding="utf-8").splitlines() if l.strip()]
    ans = {json.loads(l)["id"]: json.loads(l) for l in (ind / "answers.jsonl").read_text(encoding="utf-8").splitlines() if l.strip()}
    by_work = defaultdict(list)
    for r in recs:
        by_work[r["work"]].append(r)
    meta = {
        "蒼穹レース Skyline Sprint": ("skyline", "unseen_game_racing", "self_authored", "CC0-like self-authored research material"),
        "霧の遺跡 Mist Relic": ("mist", "unseen_game_puzzle", "self_authored", "CC0-like self-authored research material"),
        "ピクセルキッチン Pixel Kitchen": ("kitchen", "unseen_game_cooking", "self_authored", "CC0-like self-authored research material"),
        "放課後のカフェ After-School Cafe": ("cafe", "conversation_video", "self_authored", "CC0-like self-authored research material"),
        "一次関数と二次方程式の10分レッスン": ("math", "educational_slides", "self_authored", "CC0-like self-authored research material"),
        "FLEURS dev 日本語講義ストリーム": ("fleurs_dev", "real_japanese_speech", "google/fleurs ja_jp dev.tsv", "CC-BY-4.0"),
    }
    manifest_rows = []
    for wi, (title, rows) in enumerate(by_work.items()):
        key, genre, source, lic = meta[title]
        wqs = [q for q in qs if q["work"] == title]
        people = sorted({p.split("/")[-1] for r in rows for p in r.get("entities", []) if "/" in p})[:20]
        h = hashlib.sha256(("\n".join(sorted(r["id"] + ":" + str(len(r["text"])) for r in rows))).encode()).hexdigest()
        manifest_rows.append({
            "split": "sealed_pilot", "genre": genre, "work": title, "work_key": key, "series": key + "_series",
            "people": "|".join(people) if people else "anonymous_speakers", "layouts": key + "_layout_v1",
            "hashes": h, "n_records": len(rows), "n_questions": len(wqs), "source": source, "license": lic,
            "sessions": 1, "duration_minutes": "approx_10" if key != "fleurs_dev" else "approx_15_audio",
            "status": "exploratory_pilot_not_64work_target",
        })
    manifest_rows.append({
        "split": "train_dev_regression", "genre": "controlled_synthetic", "work": "controlled_v2_seeds_42_101_202_303_404",
        "work_key": "controlled_v2", "series": "controlled_generator", "people": "synthetic", "layouts": "synthetic_text",
        "hashes": sha(DATA / "controlled_v2" / "MANIFEST.json"), "n_records": "5 seeds x ~835", "n_questions": "5 seeds x ~598",
        "source": "self-authored generator", "license": "self-authored research material", "sessions": 1, "duration_minutes": "synthetic_12_episodes",
        "status": "regression_and_dev_only",
    })
    manifest_rows.append({
        "split": "train_dev_distill_pool", "genre": "mixed_controlled_and_tos_regression", "work": "distill_train_pool_254",
        "work_key": "distill_train_pool", "series": "regression_only", "people": "synthetic+tos_characters", "layouts": "text_only",
        "hashes": sha(DATA / "distill_train_pool.jsonl"), "n_records": 254, "n_questions": 0,
        "source": "controlled_v2 seeds 42/101/202 + Tears of Steel Japanese subtitles (CC-BY 3.0 Blender Foundation)",
        "license": "self-authored + CC-BY 3.0 (Tears of Steel subtitles)", "sessions": 1, "duration_minutes": "text_pool",
        "status": "distillation_train_pool_NOT_sealed_test",
    })
    out = {
        "suite": "Engawa Stage 2 continuous-cognition-stage2",
        "target_spec_v1": {"works": 64, "genres": 16, "sealed_works": 32, "questions_per_work": 40, "sealed_questions": 1280},
        "target_met": False,
        "target_gap_reason": "This session built a 6-work/6-genre exploratory pilot (272 questions, 5 authored visual works + FLEURS dev real-speech split; heterogeneous hard-negative human annotation/adjudication and 64-work collection were not feasible without human annotators; no fabricated works were added to claim completion).",
        "independent_suite": {
            "manifest_sha256": sha(ind / "MANIFEST.json"),
            "records_sha256": sha(ind / "records.jsonl"),
            "queries_sha256": sha(ind / "queries.jsonl"),
            "answers_sha256": sha(ind / "answers.jsonl"),
            "teacher_visual_qa_sha256": sha(ind / "teacher_visual_qa.jsonl"),
            "pre_gpu_freeze": str(STAGE2 / "results" / "PRE_GPU_FREEZE_v1.json"),
            "post_freeze_amendment": "FLEURS dev duplicate transcripts removed after duplicate audit; visual QA/frames unchanged; teacher outputs only visual QA frames; see LEAKAGE_AUDIT.md",
            "works": len(by_work), "genres": len(set(r["genre"] for r in manifest_rows if r["split"] == "sealed_pilot")),
            "questions": len(qs), "answerable": sum(1 for a in ans.values() if a.get("correct")),
            "rejection_or_unknown": sum(1 for a in ans.values() if not a.get("correct")),
            "human_independent_annotation": "not performed (single-author ground truth from authored scripts; no second/third annotators or Cohen kappa)",
            "freshness": "no pre-training contamination guarantee; newly authored structured materials; FLEURS dev is official public split but cannot guarantee foundation-model non-memorization",
        },
        "manifest_rows": manifest_rows,
        "sources_ledger": [
            {"source": "Tears of Steel (Blender Foundation)", "license": "CC-BY 3.0", "use": "stage-1 regression / ToS dev; not in independent_v2"},
            {"source": "google/fleurs ja_jp dev.tsv", "license": "CC-BY 4.0", "use": "90 unique real Japanese speech transcripts in independent_v2 (no raw audio stored in git)"},
            {"source": "Aozora Bunko こころ/坊っちゃん", "license": "public domain", "use": "stage-1 only; not in independent_v2"},
            {"source": "self-authored games/conversation/math frames and scripts", "license": "self-authored research material", "use": "independent_v2 exploratory sealed pilot"},
            {"source": "Qwen/Qwen3-VL-8B-Instruct", "license": "Apache-2.0", "use": "teacher labels/captions (outputs stored, weights not stored)"},
        ],
    }
    (STAGE2 / "DATASET_MANIFEST.json").write_text(json.dumps(out, ensure_ascii=False, indent=2), encoding="utf-8")
    csv_keys = ["split", "genre", "work", "series", "people", "layouts", "hashes", "n_records", "n_questions", "source", "license", "sessions", "duration_minutes", "status"]
    with (STAGE2 / "manifest.csv").open("w", newline="", encoding="utf-8-sig") as f:
        w = csv.DictWriter(f, fieldnames=csv_keys, extrasaction="ignore"); w.writeheader(); w.writerows(manifest_rows)
    print(json.dumps(out["independent_suite"], ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
