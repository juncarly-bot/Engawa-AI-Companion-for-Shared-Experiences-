#!/usr/bin/env python3
"""Lightweight on-device knowledge-base study: 1/5/10/25/50 MB budgets + compression + cache.

Uses REAL public resources distilled offline from temp downloads:
  ConceptNet 5.7 (CC-BY-SA-4.0), ATOMIC2020 train (CC-BY-4.0), Japanese WordNet 2.1 (NICT/WordNet).
No raw public or distilled KB files are committed; only this script and aggregate result JSON.
The capacity probe is a retention benchmark (sample of edges from the candidate pool), NOT an
unseen-generalization benchmark. Ranking is utility-first; probes are sampled per source/quartile.
"""
from __future__ import annotations

import argparse
import collections
import gzip
import io
import json
import math
import os
import random
import shutil
import sys
import time
import zlib
from pathlib import Path
from typing import Any, Dict, Iterable, List, Tuple

HERE = Path(__file__).resolve().parent
RESEARCH = HERE.parents[1]
sys.path.insert(0, str(HERE.parent))
from extkb import resources as R  # noqa: E402
from extkb.compact import CompactKB, _compact_record, _line_bytes, _write_sharded, _subject_key  # noqa: E402

MINIMAL_KEYS = ["id", "layer", "subject", "relation", "object", "provenance", "source", "license",
                "confidence", "lang", "status", "utility", "work_id", "user_id", "reveal_from"]


def r4(x: float) -> float:
    return round(float(x), 4)


def rate(a: float, b: float) -> float:
    return r4(a / b) if b else 0.0


def slim(rec: Dict[str, Any]) -> Dict[str, Any]:
    d = {k: rec[k] for k in MINIMAL_KEYS if k in rec and rec[k] not in (None, "", [], {})}
    d.setdefault("layer", "general"); d.setdefault("provenance", "external")
    return d


def load_pool(args: argparse.Namespace, pool_cache: Path) -> Tuple[List[Dict[str, Any]], Dict[str, Any]]:
    if pool_cache.exists() and not args.rebuild_pool:
        t0 = time.time()
        out: List[Dict[str, Any]] = []
        with gzip.open(pool_cache, "rt", encoding="utf-8") as f:
            for line in f:
                if line.strip():
                    out.append(json.loads(line))
        print("loaded pool cache", len(out), "in", round(time.time() - t0, 1), "s", flush=True)
        return out, {"pool_cache": str(pool_cache), "loaded_from_cache": True}
    t0 = time.time()
    cn = R.extract_conceptnet(args.conceptnet_dir)
    t_cn = time.time() - t0
    t1 = time.time()
    at = R.extract_atomic(args.atomic_dir, split="train")
    t_at = time.time() - t1
    t2 = time.time()
    parsed = R.parse_wordnet_ja(args.wnja_xml)
    wn = R.extract_wordnet_ja(parsed)
    t_wn = time.time() - t2
    pool = [slim(x) for x in (cn + at + wn)]
    meta = {
        "extraction_seconds": {"conceptnet": round(t_cn, 2), "atomic": round(t_at, 2), "wordnet_ja": round(t_wn, 2)},
        "raw_extracted_counts": {"conceptnet": len(cn), "atomic": len(at), "wordnet_ja": len(wn),
                                 "total": len(pool)},
        "wordnet_stats": parsed.get("stats", {}),
        "pool_cache": str(pool_cache), "loaded_from_cache": False,
    }
    pool_cache.parent.mkdir(parents=True, exist_ok=True)
    with gzip.open(pool_cache, "wt", encoding="utf-8", compresslevel=1) as f:
        for r in pool:
            f.write(json.dumps(r, ensure_ascii=False, separators=(",", ":")) + "\n")
    print("extracted pool", len(pool), "in", round(time.time() - t0, 1), "s", flush=True)
    return pool, meta


def pick_probes(pool: List[Dict[str, Any]], per_source: int = 100) -> List[Dict[str, Any]]:
    """Deterministic hash-stratified probes across sources and utility quartiles (retention test)."""
    by_source: Dict[str, List[Dict[str, Any]]] = collections.defaultdict(list)
    for r in pool:
        by_source[str(r.get("source", "unknown"))].append(r)
    probes = []
    for src, recs in sorted(by_source.items()):
        recs_sorted = sorted(recs, key=lambda x: zlib.crc32(str(x["id"]).encode()))
        take = min(per_source, len(recs_sorted))
        # sample evenly across hash-sorted list to cover utility spectrum
        idxs = [int(i * len(recs_sorted) / take) for i in range(take)]
        for idx in idxs:
            r = recs_sorted[idx]
            probes.append({"subject": r["subject"], "relation": r["relation"], "object": r["object"],
                           "source": r["source"], "lang": r.get("lang", ""), "utility": r.get("utility", 0.5)})
    return probes


def measure_probes(kb: CompactKB, probes: List[Dict[str, Any]]) -> Dict[str, Any]:
    lat = []
    hit_by_source: Dict[str, List[int]] = collections.defaultdict(list)
    hits = 0
    for p in probes:
        t0 = time.perf_counter()
        rows = kb.lookup(p["subject"], relation=p["relation"])
        lat.append((time.perf_counter() - t0) * 1000.0)
        ok = any(str(r.get("object", "")) == str(p["object"]) for r in rows)
        hits += int(ok)
        hit_by_source[p["source"]].append(int(ok))
    lat.sort()
    n = len(probes)
    return {
        "probe_n": n, "probe_retention_recall": rate(hits, n),
        "retention_by_source": {s: rate(sum(v), len(v)) for s, v in sorted(hit_by_source.items())},
        "p50_ms": round(lat[int(0.5 * (n - 1))], 4) if n else 0.0,
        "p95_ms": round(lat[int(0.95 * (n - 1))], 4) if n else 0.0,
        "max_ms": round(lat[-1], 4) if n else 0.0,
    }


def build_budget(records_sorted: List[Dict[str, Any]], out: Path, budget: int, shard_count: int = 64,
                 compresslevel: int = 6) -> Tuple[Dict[str, Any], int]:
    """Build max utility prefix whose actual directory bytes <= budget (2-4 builds)."""
    n_all = len(records_sorted)
    # Initial estimate from a 40k prefix compression ratio.
    sample_n = min(n_all, 40000)
    sample_raw = sum(len(_line_bytes(_compact_record(r))) for r in records_sorted[:sample_n])
    sample_gz = len(gzip.compress(b"".join(_line_bytes(_compact_record(r)) for r in records_sorted[:sample_n]), compresslevel))
    ratio = sample_gz / max(1, sample_raw)
    est_raw_total = sample_raw / sample_n * n_all
    est_full = int(est_raw_total * ratio) + 4096
    if est_full <= budget:
        probe = n_all
    else:
        probe = max(1, int(n_all * budget / est_full * 0.97))
    idx = None
    best_n, best_size, best_idx = 0, 0, None
    for it in range(5):
        meta = {"sources": {}, "licenses": {}, "layers": {}}
        idx = _write_sharded(records_sorted[:probe], out, shard_count, compresslevel, meta)
        size = sum(p.stat().st_size for p in out.iterdir() if p.is_file())
        if size <= budget:
            best_n, best_size, best_idx = probe, size, dict(idx)
            if probe == n_all or size >= budget * 0.965:
                break
            # try to use more of the budget
            next_n = min(n_all, int(probe * (budget / max(1, size)) * 0.985))
            if next_n <= probe:
                break
            probe = next_n
        else:
            if best_idx is not None:
                break
            next_n = max(1, int(probe * (budget / max(1, size)) * 0.96))
            if next_n >= probe:
                next_n = probe - 1
            probe = next_n
    if best_idx is None:
        best_n, best_size, best_idx = 0, 0, None
    result = dict(best_idx or {})
    result.update({"entries": best_n, "actual_dir_bytes": best_size, "budget_bytes": budget,
                   "candidate_entries": n_all, "selected_fraction": rate(best_n, n_all),
                   "shard_count": shard_count, "compresslevel": compresslevel})
    return result, best_n


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", default=str(RESEARCH / "results" / "knowledge" / "kb_capacity_eval.json"))
    ap.add_argument("--conceptnet-dir", default=os.path.join(os.environ.get("LOCALAPPDATA", ""), "Temp", "opencode", "kdata", "conceptnet_parquet"))
    ap.add_argument("--atomic-dir", default=os.path.join(os.environ.get("LOCALAPPDATA", ""), "Temp", "opencode", "kdata", "atomic"))
    ap.add_argument("--wnja-xml", default=os.path.join(os.environ.get("LOCALAPPDATA", ""), "Temp", "opencode", "kdata", "wnja", "wnja", "wnja-2.1.xml"))
    ap.add_argument("--work", default=os.path.join(os.environ.get("LOCALAPPDATA", ""), "Temp", "opencode", "kdata", "kb_capacity"))
    ap.add_argument("--rebuild-pool", action="store_true")
    args = ap.parse_args()
    work = Path(args.work)
    work.mkdir(parents=True, exist_ok=True)
    pool, pool_meta = load_pool(args, work / "pool_minimal.jsonl.gz")

    # Utility sort once; deterministic tie-break by id.
    t0 = time.time()
    pool.sort(key=lambda r: (-float(r.get("utility", 0.5)), str(r["id"])))
    sort_seconds = time.time() - t0
    probes = pick_probes(pool, 100)
    source_counts = collections.Counter(str(r.get("source", "")) for r in pool)
    license_counts = collections.Counter(str(r.get("license", "")) for r in pool)
    lang_counts = collections.Counter(str(r.get("lang", "")) for r in pool)
    rel_counts = collections.Counter(str(r.get("relation", "")) for r in pool)

    # Compression comparison on a deterministic 100k-utility prefix (keeps this step quick) and full pool.
    sample = pool[:100000]
    raw = b"".join(_line_bytes(_compact_record(r)) for r in sample)
    single_gz = gzip.compress(raw, 6)
    # full raw + single gzip exact (streamed)
    t_gz = time.time()
    raw_full = 0
    buf = io.BytesIO()
    with gzip.GzipFile(filename="", mode="wb", fileobj=buf, compresslevel=6, mtime=0) as gz:
        for r in pool:
            line = _line_bytes(_compact_record(r))
            raw_full += len(line)
            gz.write(line)
    single_full_gz = len(buf.getvalue())
    compression = {
        "full_pool": {"entries": len(pool), "compact_raw_bytes": raw_full,
                      "compact_single_gzip_bytes": single_full_gz,
                      "raw_mb": round(raw_full / 1048576, 2), "single_gzip_mb": round(single_full_gz / 1048576, 2),
                      "gzip_ratio": rate(single_full_gz, raw_full)},
        "top_100k": {"entries": len(sample), "compact_raw_bytes": len(raw), "compact_single_gzip_bytes": len(single_gz)},
        "compression_seconds": round(time.time() - t_gz, 1),
        "notes": "compact JSON keys, short key map, omit derived text; gzip level 6; sharded adds index.json.",
    }
    del raw, single_gz, buf

    budgets = [1, 5, 10, 25, 50]
    budget_results: Dict[str, Any] = {}
    build_records = pool
    for mb in budgets:
        out_dir = work / f"budget_{mb}mb"
        t_b = time.time()
        idx, n_sel = build_budget(build_records, out_dir, mb * 1024 * 1024)
        bsec = round(time.time() - t_b, 2)
        kb = CompactKB(out_dir, max_loaded_shards=8)
        m = measure_probes(kb, probes)
        m.update({
            "budget_mb": mb, "budget_bytes": mb * 1024 * 1024,
            "actual_dir_bytes": idx["actual_dir_bytes"], "actual_mb": round(idx["actual_dir_bytes"] / 1048576, 3),
            "entries": n_sel, "selected_fraction_of_pool": rate(n_sel, len(pool)),
            "build_seconds": bsec, "shards_present": idx.get("present_shards", 0),
            "loaded_shards": kb.stats()["loaded_shards"], "loaded_bytes": kb.loaded_bytes(),
            "loaded_fraction_of_shards": rate(kb.loaded_bytes(), max(1, idx.get("shard_bytes", 0))),
            "cache_hits": kb.cache_hits, "cache_misses": kb.cache_misses,
            "evictions": kb.evictions, "saturated_full_pool": n_sel == len(pool),
        })
        budget_results[f"{mb}MB"] = m
        print("budget", mb, "MB entries", n_sel, "actualMB", m["actual_mb"],
              "probe_recall", m["probe_retention_recall"], "p95ms", m["p95_ms"],
              "by_source", m["retention_by_source"], "build_s", bsec, flush=True)
        shutil.rmtree(out_dir, ignore_errors=True)

    out = {
        "suite": "real_public_knowledge_distillation_capacity",
        "disclosure": "Real public resources parsed offline: ConceptNet 5.7 (CC-BY-SA-4.0), ATOMIC2020 train (CC-BY-4.0), Japanese WordNet 2.1 (NICT). Capacity probes measure retention of sampled pool edges, NOT unseen generalization. Models/embeddings are evaluated separately. No paid API; CPU only.",
        "pool": {
            "entries": len(pool), "sources": dict(source_counts), "licenses": dict(license_counts),
            "languages": dict(lang_counts), "top_relations": dict(rel_counts.most_common(20)),
            "sort_seconds": round(sort_seconds, 2), **pool_meta,
        },
        "compression": compression,
        "budgets": budget_results,
        "probe_design": {"probes": len(probes), "per_source_target": 100,
                         "selection": "deterministic hash-stratified across full pool per source; retention test"},
    }
    outp = Path(args.out)
    outp.parent.mkdir(parents=True, exist_ok=True)
    outp.write_text(json.dumps(out, ensure_ascii=False, indent=2) + "\n", encoding="utf-8", newline="\n")
    print("wrote", str(outp))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
