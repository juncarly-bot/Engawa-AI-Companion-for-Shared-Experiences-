"""Stage-5 Phase 0 (0 CU): real-book 730d memory residual-number failure audit,
storage/index-size breakdown & 10k extrapolation, and Stage-4 CU 0.13 diff reconciliation."""
from __future__ import annotations
import json, math, pickle, sys
from collections import defaultdict
from pathlib import Path
import numpy as np

HERE = Path(__file__).resolve().parent
STAGE5 = HERE.parents[0]
LAB = STAGE5.parents[0]
STAGE4 = LAB / "stage4"
sys.path.insert(0, str(STAGE4 / "scripts"))
from stage4_memory import (DAY_MS, Record, FastRanker, QueryInput, build_archive_index, stats_storage,
                           build_real_active_archive, clean_book, chunk_book, build_real_queries, salient_tokens, ser, terms)
from stage4_memory import M_v1
RESULTS = STAGE5 / "results"; RESULTS.mkdir(exist_ok=True)


def deep_size(obj, seen=None):
    if seen is None: seen = set()
    oid = id(obj)
    if oid in seen: return 0
    seen.add(oid)
    size = sys.getsizeof(obj)
    if isinstance(obj, dict):
        for k, v in obj.items(): size += deep_size(k, seen) + deep_size(v, seen)
    elif isinstance(obj, (list, tuple, set)):
        for x in obj: size += deep_size(x, seen)
    return size


def main():
    out = {"phase": 0, "cu_audit": {}}
    # ---------- 1) real-book 730d memory residual audit ----------
    rawdir = STAGE4 / "data_raw"
    all_recs = []
    for work, fn in [("botchan", "botchan.txt"), ("kokoro", "kokoro.txt")]:
        rs = chunk_book(clean_book(rawdir / fn), work, chunk_chars=220)
        all_recs.extend(rs)
    queries = build_real_queries(all_recs, seed=404)
    base_t0 = min(r.recorded_at for r in all_recs)
    now = base_t0 + 730 * DAY_MS
    corpus = [r for r in all_recs if r.recorded_at <= now]
    cmap = {r.id: r for r in corpus}
    active, archived = build_real_active_archive(corpus, now)
    fr = FastRanker(corpus)
    corpus_ids = [r.id for r in corpus]
    # count query qtypes
    number_qs = [q for q in queries if q["qtype"] == "number_span" and q["correct"][0] in cmap]
    ok = 0; fails = []
    for q in number_qs:
        top = fr.rank(q["text"], corpus_ids, work=q["work"], cap_pos=10**15, now_ms=now, include_summary=True, top_k=10)
        span = q["span"]; target = q["correct"][0]
        hit = any(span in cmap[rid].text for rid in top if rid in cmap)
        ok += int(hit)
        if not hit:
            # full ranking position of target
            full = fr.rank(q["text"], corpus_ids, work=q["work"], cap_pos=10**15, now_ms=now, include_summary=True, top_k=len(corpus_ids))
            trank = full.index(target) + 1 if target in full else None
            # records containing exact span (substring) and term-level
            substr = [r.id for r in corpus if r.work == q["work"] and span in r.text]
            qt = terms(q["text"])
            tspan = terms(span)
            fails.append({"id": q["id"], "work": q["work"], "query": q["text"], "span": span, "target_id": target,
                          "target_text": cmap[target].text, "target_rank_full": trank,
                          "top10_ids": top, "top10_texts": [cmap[i].text[:60] for i in top[:3] if i in cmap],
                          "n_substring_containing_in_work": len(substr), "substring_ids": substr[:8],
                          "terms_of_span": tspan, "terms_of_query": qt,
                          "n_records_with_span_substring_any": sum(1 for r in corpus if span in r.text),
                          "note": "target rank / competing substring matches explain top-10 push-out"})
    out["number_audit"] = {"n_number_queries": len(number_qs), "full_raw_hits": ok, "full_raw_fails": len(fails), "failure_details": fails}
    # ---------- index + storage breakdown at 730d ----------
    st = stats_storage(corpus, active, archived)
    idx = build_archive_index(archived)
    idx_json = json.dumps({k: v for k, v in idx.items()}, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
    # compact binary index: token utf8 + count + uint32 ids
    import struct
    compact = bytearray()
    for tok, ids in idx.items():
        tb = tok.encode("utf-8"); compact += struct.pack("<H", len(tb)) + tb + struct.pack("<H", len(ids))
        for i in ids: compact += struct.pack("<I", int.from_bytes(__import__("hashlib").sha256(i.encode()).digest()[:4], "big"))
    idx_mem = deep_size(idx)
    idx_pickle = len(pickle.dumps(idx, protocol=4))
    # metadata vs text of active/archived (serialized JSON)
    import gzip
    active_text_bytes = sum(len(r.text.encode("utf-8")) for r in active)
    archive_text_bytes = sum(len(r.text.encode("utf-8")) for r in archived)
    active_json_bytes = len("\n".join(ser(r) for r in active).encode("utf-8"))
    archive_json_bytes = len("\n".join(ser(r) for r in archived).encode("utf-8"))
    archive_gz_bytes = len(gzip.compress("\n".join(ser(r) for r in archived).encode("utf-8"), compresslevel=9))
    total_without_index = active_json_bytes + archive_gz_bytes
    total_with_index = total_without_index + len(idx_json)
    raw_all_json_bytes = len("\n".join(ser(r) for r in corpus).encode("utf-8"))
    scale = 10000.0 / max(1, len(corpus))
    breakdown = {
        "corpus_records": len(corpus), "active_records": len(active), "archived_records": len(archived),
        "raw_all_json_bytes": raw_all_json_bytes,
        "active_json_bytes": active_json_bytes, "active_text_bytes": active_text_bytes,
        "archive_raw_json_bytes": archive_json_bytes, "archive_text_bytes": archive_text_bytes,
        "archive_gzip_bytes": archive_gz_bytes,
        "stage4_reported_total_bytes": total_without_index,
        "stage4_reported_storage_ratio_vs_raw": round(total_without_index / max(1, raw_all_json_bytes), 4),
        "index_entries_unique_tokens": len(idx), "index_postings_total": sum(len(v) for v in idx.values()),
        "index_json_bytes": len(idx_json), "index_json_gzip_bytes": len(gzip.compress(idx_json, compresslevel=9)),
        "index_compact_binary_bytes": len(compact), "index_pickle_bytes": idx_pickle, "index_python_memory_estimate_bytes": idx_mem,
        "index_included_in_stage4_storage_ratio": False,
        "stage4_note": "Stage4's .524 = (active JSON + archive gzip) / raw_all_json; it excluded index and all metadata outside serialized records? No - active/archive JSON includes metadata; index excluded.",
        "total_with_index_json_bytes": total_with_index,
        "storage_ratio_with_index_json_vs_raw": round(total_with_index / max(1, raw_all_json_bytes), 4),
        "storage_ratio_with_index_compact_vs_raw": round((total_without_index + len(compact)) / max(1, raw_all_json_bytes), 4),
        "extrapolate_10000_chunks": {
            "scale_factor": round(scale, 3),
            "raw_all_json_bytes": int(raw_all_json_bytes * scale),
            "active_plus_archive_gzip_bytes": int(total_without_index * scale),
            "index_json_bytes": int(len(idx_json) * scale), "index_compact_bytes": int(len(compact) * scale),
            "total_with_index_compact_bytes": int((total_without_index + len(compact)) * scale),
            "index_python_memory_estimate_bytes": int(idx_mem * scale),
            "index_python_memory_estimate_mb": round(idx_mem * scale / 1024**2, 2),
            "index_json_gzip_bytes": int(len(gzip.compress(idx_json, compresslevel=9)) * scale),
            "note": "linear extrapolation in record count (1252 -> 10000); duplicates/zipf may change index growth (sub-linear for repeated tokens, linear for unique numbers/names). Measured only at 1252; extrapolation is an estimate."},
        "active_metadata_overhead_bytes": active_json_bytes - active_text_bytes,
        "archive_metadata_overhead_bytes": archive_json_bytes - archive_text_bytes}
    out["storage_and_index_breakdown"] = breakdown
    # ---------- 3) CU diff reconciliation ----------
    out["cu_audit"] = {
        "stage4_reported_total_cu": 1.58, "stage4_start": 124.03, "stage4_final": 122.45,
        "stage4_documented_buckets_sum": round(0.31 + 1.05 + 0.13 + 0.22, 3),
        "difference": round((0.31 + 1.05 + 0.13 + 0.22) - 1.58, 3),
        "explanation": "0.13 CU was double-counted: 'initial CLI trouble/orphan cleanup ~0.31' already equals 0.18 (124.03->123.85) + 0.13 (122.80->122.67); the same 0.13 was also listed separately as 'L4 reallocation failure/orphan stop 0.13'. Correct unique milestone deltas: 0.18 + 1.05 + 0.13 + 0.22 = 1.58 = 124.03-122.45.",
        "unique_buckets_corrected": {"early_cli_trouble_124.03_to_123.85": 0.18, "l4_audio_eval_and_loss_123.85_to_122.80": 1.05, "l4_realloc_fail_orphan_stop_122.80_to_122.67": 0.13, "t4_esc_coco_eval_122.67_to_122.45": 0.22, "sum": 1.58}}
    (RESULTS / "phase0_audit.json").write_text(json.dumps(out, ensure_ascii=False, indent=2), encoding="utf-8")
    print(json.dumps({"number": {k: v for k, v in out["number_audit"].items() if k != "failure_details"}, "fails": [{k: f[k] for k in ("id", "query", "span", "target_rank_full", "n_substring_containing_in_work", "terms_of_span")} for f in fails],
                      "storage": {k: breakdown[k] for k in ("raw_all_json_bytes", "active_json_bytes", "archive_gzip_bytes", "stage4_reported_storage_ratio_vs_raw", "index_json_bytes", "index_compact_binary_bytes", "index_python_memory_estimate_bytes", "storage_ratio_with_index_json_vs_raw", "storage_ratio_with_index_compact_vs_raw", "extrapolate_10000_chunks")},
                      "cu": out["cu_audit"]}, ensure_ascii=False, indent=1))


if __name__ == "__main__":
    main()
