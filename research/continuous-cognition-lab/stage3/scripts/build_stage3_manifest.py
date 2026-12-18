"""Build Stage-3 DATASET_MANIFEST.json with hashes, counts, provenance and leakage audit."""
from __future__ import annotations
import gzip, hashlib, json, re, unicodedata
from collections import Counter, defaultdict
from pathlib import Path

HERE = Path(__file__).resolve().parent
STAGE3 = HERE.parents[0]; COG = HERE.parents[1]; STAGE2 = COG / "stage2"


def sha(p):
    h = hashlib.sha256(); h.update(Path(p).read_bytes()); return h.hexdigest()


def norm(s): return re.sub(r"\s+", "", unicodedata.normalize("NFKC", s or ""))


def main():
    manifest = {"suite": "Engawa Stage 3 continuous-cognition-stage3", "synthetic_vs_real": {}, "datasets": {}, "leakage_audit": {}}
    # 1) Stage2 independent pilot (exploratory, treated as held-out; not used for training claims)
    ind = STAGE2 / "data" / "independent_v2"
    ind_files = {n: {"sha256": sha(ind / n), "bytes": (ind / n).stat().st_size} for n in ["records.jsonl", "queries.jsonl", "answers.jsonl", "MANIFEST.json", "teacher_visual_qa.jsonl"] if (ind / n).exists()}
    recs = [json.loads(l) for l in (ind / "records.jsonl").read_text(encoding="utf-8").splitlines() if l.strip()]
    qs = [json.loads(l) for l in (ind / "queries.jsonl").read_text(encoding="utf-8").splitlines() if l.strip()]
    manifest["datasets"]["stage2_independent_pilot"] = {
        "kind": "real_mixed_self_authored_visual_frames+text_events+curated_real_FLEURS_audio_descriptions", "role": "held_out_exploratory_eval_NOT_TRAINING",
        "license": "self-authored research material (CC0-like) + FLEURS dev CC-BY-4.0 derived descriptions; see DATASET_LICENSE_AUDIT.md",
        "n_records": len(recs), "n_queries": len(qs), "works": len(set(r["work"] for r in recs)),
        "files": ind_files, "status": "Stage-2 pilot; not the 64-work sealed target; queried for Stage-3 regression and retrieval eval"}
    ind_texts = {norm(r.get("text", "")) for r in recs if r.get("text")}
    ind_q = {norm(q.get("text", "")) for q in qs}

    # 2) Stage2 controlled_v2 (synthetic QA corpus, 5 seeds)
    ctrl = {}
    for seed in [42, 101, 202, 303, 404]:
        sd = STAGE2 / "data" / "controlled_v2" / f"seed{seed}"
        if sd.exists():
            ctrl[f"seed{seed}"] = {"records_sha256": sha(sd / "records.jsonl"), "queries_sha256": sha(sd / "queries.jsonl"), "answers_sha256": sha(sd / "answers.jsonl"),
                                   "n_records": sum(1 for l in (sd / "records.jsonl").open(encoding="utf-8") if l.strip()),
                                   "n_queries": sum(1 for l in (sd / "queries.jsonl").open(encoding="utf-8") if l.strip())}
    manifest["datasets"]["stage2_controlled_v2"] = {"kind": "synthetic_procedural_authored", "role": "regression_retrieval_memory_autonomy_development",
                                                    "license": "self-authored synthetic research material", "seeds": ctrl}

    # 3) Stage3 dev worlds (synthetic)
    dw = STAGE3 / "data" / "dev_worlds"
    dm = json.loads((dw / "manifest.json").read_text(encoding="utf-8"))
    with gzip.open(dw / "records.jsonl.gz", "rt", encoding="utf-8") as f:
        drecs = [json.loads(l) for l in f]
    dev_texts = {norm(r.get("text", "")) for r in drecs if r.get("text")}
    split_counter = Counter(r.get("split", "?") for r in drecs)
    src_counter = Counter(r.get("source", "?") for r in drecs)
    mod_counter = Counter(r.get("modality", r.get("kind", "?")) for r in drecs)
    manifest["datasets"]["stage3_dev_worlds"] = {
        "kind": "synthetic_procedural_oracle_worlds", "role": "development_corpus_for_tracking_world_model_audio_timing_manifest_tests",
        "license": "self-authored synthetic research material (no real media, no third-party content)",
        "counts": dm["counts"], "files": {n: {"sha256": sha(dw / n), "bytes": (dw / n).stat().st_size} for n in ["manifest.csv", "manifest.json", "worlds.json", "records.jsonl.gz", "events.jsonl.gz"]},
        "record_splits": dict(split_counter), "record_sources": dict(src_counter), "record_modalities": dict(mod_counter),
        "synthetic_notice": dm["synthetic_notice"]}
    # 4) Teacher quality pool (500 items: 314 old unique + 186 new synthetic)
    tq = STAGE3 / "data" / "teacher_quality_items.jsonl"
    items = [json.loads(l) for l in tq.read_text(encoding="utf-8").splitlines() if l.strip()]
    src = Counter("stage2_existing_unique" if i["source"] == "stage2_existing_unique" else "stage3_dev_synthetic" for i in items)
    old_texts = {norm(i["text"]) for i in items if i["source"] == "stage2_existing_unique"}
    new_texts = {norm(i["text"]) for i in items if i["source"] != "stage2_existing_unique"}
    manifest["datasets"]["stage3_teacher_quality_pool"] = {
        "kind": "mixed_development_teacher_prompts", "role": "teacher_label_quality_audit_and_distillation_development_NOT_SEALED_EVAL",
        "license": "derived from self-authored Stage-2/Stage-3 research materials and FLEURS-derived descriptions where applicable; no sealed test data",
        "n_items": len(items), "sources": dict(src), "sha256": sha(tq),
        "leakage_flags": {"old_items_exact_text_in_stage2_independent_records": len(old_texts & ind_texts),
                          "old_items_exact_text_in_stage2_independent_questions": len(old_texts & ind_q),
                          "new_items_exact_text_in_stage2_independent_records": len(new_texts & ind_texts)}}
    # 5) FLEURS dev real audio clips used for Qwen2-Audio check (audio itself downloaded on Colab, not stored in git)
    ac = json.loads((STAGE3 / "data" / "audio_clips.json").read_text(encoding="utf-8"))
    manifest["datasets"]["fleurs_ja_dev_audio_subset"] = {
        "kind": "real_speech_audio_public_benchmark_subset", "source": "google/fleurs ja_jp dev (HuggingFace, CC-BY-4.0)",
        "role": "audio_model_latency_and_caption_quality_check_only", "n_clips_described": len(ac),
        "raw_audio_in_repo": False, "raw_audio_note": "179,387,192-byte official dev tar downloaded on ephemeral Colab VM at evaluation time; not committed",
        "clip_descriptors_sha256": sha(STAGE3 / "data" / "audio_clips.json")}
    # 6) Leakage checks
    leak = {"dev_worlds_vs_stage2_independent_exact_text_overlap": len(dev_texts & ind_texts),
            "teacher_new_vs_dev_worlds_exact_overlap": len(new_texts & dev_texts),
            "teacher_old_in_independent_texts": len(old_texts & ind_texts),
            "notes": [
                "Stage-3 synthetic procedural dev worlds are fully synthetic and share no media/text files with Stage-2 independent pilot (exact overlap reported above).",
                "The 314 'old' teacher-label items come from Stage-2 GPU teacher/distill label dumps, which were produced on Stage-2 development/independent-frame captions; exact-text overlap with the Stage-2 independent records is reported above. Any distilled model trained on these items is therefore NOT claimed to be evaluated independently on the Stage-2 pilot.",
                "No sealed test set, answer keys, or Astra private materials were accessed in Stage 3.",
                "Qwen3-VL-8B and Qwen2-Audio-7B outputs are model-generated teacher outputs, not human gold labels."]}
    manifest["leakage_audit"] = leak
    (STAGE3 / "DATASET_MANIFEST.json").write_text(json.dumps(manifest, ensure_ascii=False, indent=2), encoding="utf-8")
    print(json.dumps(manifest["datasets"]["stage3_teacher_quality_pool"], ensure_ascii=False, indent=2))
    print("leak", json.dumps(leak, ensure_ascii=False))
    print("dev records", len(drecs), "splits", dict(split_counter), "sources(top)", src_counter.most_common(3), "mods", dict(mod_counter))


if __name__ == "__main__":
    main()
