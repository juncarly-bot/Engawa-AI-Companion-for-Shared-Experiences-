"""Budgeted, sharded, on-demand compressed knowledge base.

The full public resources are never shipped. A subset selected by utility is serialized into
sharded gzip JSONL blocks keyed by subject hash; an index maps subjects -> shards. At runtime only
the shards needed for a query are decompressed and cached (LRU), so RAM scales with the working
set rather than the whole KB. This module is deliberately dependency-free (stdlib only).

Format (v1):
  index.json          metadata, license/source counts, shard table, budget, sha256 of shards
  shard-XX.jsonl.gz   compact JSON records (short keys) sorted by subject key
"""
from __future__ import annotations

import gzip
import hashlib
import io
import json
import os
import shutil
import zlib
from collections import OrderedDict, Counter
from pathlib import Path
from typing import Any, Dict, Iterable, Iterator, List, Optional, Tuple

from .hierarchy import KnowledgeItem, Layer, Provenance, norm_text

FORMAT_VERSION = 1

_KEYS = {
    "id": "i", "layer": "l", "subject": "s", "relation": "r", "object": "o",
    "provenance": "p", "source": "src", "license": "lic", "confidence": "c",
    "valid_from": "vf", "valid_to": "vt", "observed_at": "oa", "work_id": "w",
    "user_id": "u", "reveal_from": "rf", "lang": "lg", "status": "st",
    "supersedes": "sup", "attrs": "a", "text": "t", "utility": "ut",
}
_EXPAND = {v: k for k, v in _KEYS.items()}


def _compact_record(rec: Dict[str, Any]) -> Dict[str, Any]:
    if "i" in rec and "s" in rec and "o" in rec and "r" in rec:
        return rec
    out: Dict[str, Any] = {}
    for long, short in _KEYS.items():
        val = rec.get(long)
        if val is None or val == "" or val == {} or val == []:
            continue
        if long == "layer" and isinstance(val, Layer):
            val = val.value
        if long == "provenance" and isinstance(val, Provenance):
            val = val.value
        # Keep text only when it differs from the derived phrase to save bytes.
        if long == "text":
            derived = f"{rec.get('subject', '')} {str(rec.get('relation', '')).replace('_', ' ')} {rec.get('object', '')}".strip()
            if str(val).strip() == derived:
                continue
        if long in ("confidence", "utility") and isinstance(val, (int, float)):
            val = round(float(val), 4)
        out[short] = val
    return out


def _expand_record(rec: Dict[str, Any]) -> Dict[str, Any]:
    out: Dict[str, Any] = {}
    for k, v in rec.items():
        out[_EXPAND.get(k, k)] = v
    out.setdefault("layer", Layer.GENERAL.value)
    out.setdefault("provenance", Provenance.EXTERNAL.value)
    out.setdefault("confidence", 0.8)
    out.setdefault("utility", 0.5)
    if not out.get("text"):
        out["text"] = f"{out.get('subject', '')} {str(out.get('relation', '')).replace('_', ' ')} {out.get('object', '')}".strip()
    return out


def _subject_key(rec: Dict[str, Any]) -> str:
    return norm_text(rec.get("subject", rec.get("s", "")))


def _shard_id(subject_key: str, shard_count: int) -> int:
    return zlib.crc32(subject_key.encode("utf-8")) % shard_count


def _line_bytes(rec: Dict[str, Any]) -> bytes:
    return (json.dumps(rec, ensure_ascii=False, separators=(",", ":")) + "\n").encode("utf-8")


def _record_utility(rec: Dict[str, Any]) -> float:
    if "utility" in rec or "ut" in rec:
        try:
            return float(rec.get("utility", rec.get("ut", 0.5)))
        except (TypeError, ValueError):
            return 0.5
    # Default utility: confidence weighted by provenance/layer prior.
    conf = float(rec.get("confidence", rec.get("c", 0.8)) or 0.8)
    layer_w = {"work": 0.96, "domain": 0.92, "general": 0.9, "shared_experience": 0.8, "personal": 0.8}
    layer = rec.get("layer", rec.get("l", "general"))
    layer = layer.value if isinstance(layer, Layer) else str(layer)
    return conf * layer_w.get(layer, 0.85)


def _write_sharded(selected: List[Dict[str, Any]], out_dir: Path, shard_count: int,
                   compresslevel: int, meta: Dict[str, Any]) -> Dict[str, Any]:
    if out_dir.exists():
        shutil.rmtree(out_dir)
    out_dir.mkdir(parents=True, exist_ok=True)
    shards: List[List[Dict[str, Any]]] = [[] for _ in range(shard_count)]
    for rec in selected:
        c = _compact_record(rec)
        shards[_shard_id(_subject_key(c), shard_count)].append(c)
    shard_meta = []
    total_entries = 0
    total_bytes = 0
    for i, rows in enumerate(shards):
        if not rows:
            continue
        rows.sort(key=lambda r: (_subject_key(r), r.get("r", ""), r.get("o", ""), r.get("i", "")))
        raw = b"".join(_line_bytes(r) for r in rows)
        buf = io.BytesIO()
        with gzip.GzipFile(filename="", mode="wb", fileobj=buf, compresslevel=compresslevel, mtime=0) as gz:
            gz.write(raw)
        blob = buf.getvalue()
        name = f"shard-{i:02d}.jsonl.gz"
        (out_dir / name).write_bytes(blob)
        total_entries += len(rows)
        total_bytes += len(blob)
        shard_meta.append({"file": name, "entries": len(rows), "bytes": len(blob),
                           "sha256": hashlib.sha256(blob).hexdigest()})
    index = {
        "format": "engawa-compact-kb", "version": FORMAT_VERSION,
        "shard_count": shard_count, "present_shards": len(shard_meta),
        "entries": total_entries, "shard_bytes": total_bytes,
        "compresslevel": compresslevel,
        "sources": meta.get("sources", {}), "licenses": meta.get("licenses", {}),
        "layers": meta.get("layers", {}),
        "notes": meta.get("notes", ""),
        "shards": shard_meta,
    }
    index_bytes = json.dumps(index, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
    (out_dir / "index.json").write_bytes(index_bytes)
    # Reserve a little room for total_bytes fields changing in index.
    total = total_bytes + len(index_bytes) + 32
    index["total_bytes"] = total
    index_bytes = json.dumps(index, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
    index["index_bytes"] = len(index_bytes)
    (out_dir / "index.json").write_bytes(index_bytes)
    index["total_bytes"] = total_bytes + len(index_bytes)
    return index


def build_sharded_kb(records: Iterable[Dict[str, Any]], out_dir: str | Path, *,
                     budget_bytes: Optional[int] = None, shard_count: int = 64,
                     compresslevel: int = 9, max_retries: int = 10) -> Dict[str, Any]:
    """Build a sharded compact KB, optionally bounded by exact on-disk bytes.

    Records are ranked by ``utility`` (desc); the highest-utility prefix that fits the budget is
    retained. Returns the final index metadata (also written to ``index.json``).
    """
    out = Path(out_dir)
    recs = [dict(r.to_dict()) if isinstance(r, KnowledgeItem) else dict(r) for r in records]
    for r in recs:
        r.setdefault("utility", _record_utility(r))
    recs.sort(key=lambda r: (-float(r.get("utility", 0.5)), str(r.get("id", "")), _subject_key(r)))
    sources = Counter(str(r.get("source", "unknown") or "unknown") for r in recs)
    licenses = Counter(str(r.get("license", "unknown") or "unknown") for r in recs)
    layers = Counter(str(r.get("layer", "general").value if isinstance(r.get("layer"), Layer) else r.get("layer", "general")) for r in recs)
    meta = {"sources": dict(sources.most_common(20)), "licenses": dict(licenses.most_common(20)),
            "layers": dict(layers), "notes": "utility-ranked prefix; sharded by subject crc32"}
    if not recs:
        idx = _write_sharded([], out, shard_count, compresslevel, meta)
        idx["selected_entries"] = 0
        idx["candidate_entries"] = 0
        idx["budget_bytes"] = budget_bytes
        (out / "index.json").write_text(json.dumps(idx, ensure_ascii=False, separators=(",", ":")), encoding="utf-8")
        return idx
    if budget_bytes is None:
        idx = _write_sharded(recs, out, shard_count, compresslevel, meta)
        idx["selected_entries"] = len(recs)
        idx["candidate_entries"] = len(recs)
        idx["budget_bytes"] = None
        (out / "index.json").write_text(json.dumps(idx, ensure_ascii=False, separators=(",", ":")), encoding="utf-8")
        return idx
    # Exact budget search over prefix length. Estimate initial N from a sample compression ratio.
    n = len(recs)
    sample = recs[:min(n, 5000)]
    raw_sample = sum(len(_line_bytes(_compact_record(r))) for r in sample)
    comp_sample = len(gzip.compress(b"".join(_line_bytes(_compact_record(r)) for r in sample), compresslevel))
    ratio = comp_sample / max(1, raw_sample)
    total_raw = sum(len(_line_bytes(_compact_record(r))) for r in recs)
    est_n = max(1, min(n, int(budget_bytes / max(1e-6, ratio * (total_raw / n)))))
    lo, hi = 1, n
    best_n = 1
    best_idx = None
    probe = est_n
    for _ in range(max_retries):
        selected = recs[:probe]
        idx = _write_sharded(selected, out, shard_count, compresslevel, meta)
        size = idx["total_bytes"]
        if size <= budget_bytes:
            best_n, best_idx = probe, idx
            lo = probe + 1
        else:
            hi = probe - 1
        if lo > hi or probe == 0:
            break
        # Interpolate next probe by byte ratio to converge quickly, clamped to [lo, hi].
        desired = int(probe * (budget_bytes / max(1, size)))
        if best_n and size <= budget_bytes:
            desired = int(probe + max(1, (hi - lo + 1) * 0.5))
        desired = max(lo, min(hi, max(desired, lo)))
        if desired == probe:
            desired = lo if size > budget_bytes else hi
            if desired < lo or desired > hi:
                break
        probe = desired
    if best_idx is None:
        # Budget smaller than one record + index: write empty KB and report.
        idx = _write_sharded([], out, shard_count, compresslevel, meta)
        best_idx, best_n = idx, 0
    idx = dict(best_idx)
    idx["selected_entries"] = best_n
    idx["candidate_entries"] = n
    idx["budget_bytes"] = budget_bytes
    (out / "index.json").write_text(json.dumps(idx, ensure_ascii=False, separators=(",", ":")), encoding="utf-8")
    return idx


class CompactKB:
    """On-demand reader for a sharded compact KB directory with LRU shard cache."""

    def __init__(self, path: str | Path, max_loaded_shards: int = 8) -> None:
        self.path = Path(path)
        self.index = json.loads((self.path / "index.json").read_text(encoding="utf-8"))
        if self.index.get("format") != "engawa-compact-kb":
            raise ValueError("not an engawa-compact-kb directory")
        self.max_loaded_shards = max(1, int(max_loaded_shards))
        self._shards: "OrderedDict[int, Dict[str, List[Dict[str, Any]]]]" = OrderedDict()
        self._shard_bytes_loaded: Dict[int, int] = {}
        self.cache_hits = 0
        self.cache_misses = 0
        self.evictions = 0
        self.lookups = 0
        self._meta_by_file = {s["file"]: s for s in self.index.get("shards", [])}
        self._id_to_shard: Dict[int, str] = {}
        for i, s in enumerate(self.index.get("shards", [])):
            # Shard number in filename is not the list index when empty shards were skipped; parse it.
            try:
                num = int(s["file"].split("-")[1].split(".")[0])
            except Exception:
                num = i
            self._id_to_shard[num] = s["file"]

    def _shard_file(self, shard_id: int) -> Optional[str]:
        return self._id_to_shard.get(shard_id)

    def _load_shard(self, shard_id: int) -> Optional[Dict[str, List[Dict[str, Any]]]]:
        if shard_id in self._shards:
            self._shards.move_to_end(shard_id)
            self.cache_hits += 1
            return self._shards[shard_id]
        fname = self._shard_file(shard_id)
        if fname is None:
            self.cache_hits += 1
            return None
        self.cache_misses += 1
        p = self.path / fname
        data: Dict[str, List[Dict[str, Any]]] = {}
        with gzip.open(p, "rt", encoding="utf-8") as f:
            for line in f:
                line = line.strip()
                if not line:
                    continue
                rec = _expand_record(json.loads(line))
                data.setdefault(norm_text(rec.get("subject", "")), []).append(rec)
        self._shards[shard_id] = data
        meta = self._meta_by_file.get(fname, {})
        self._shard_bytes_loaded[shard_id] = int(meta.get("bytes", p.stat().st_size))
        while len(self._shards) > self.max_loaded_shards:
            old, _ = self._shards.popitem(last=False)
            self.evictions += 1
            self._shard_bytes_loaded.pop(old, None)
        return data

    def lookup(self, subject: str, *, relation: Optional[str] = None,
               layer: Optional[str] = None, at: Optional[float] = None,
               provenance: Optional[str] = None, work_id: str = "",
               user_id: str = "") -> List[Dict[str, Any]]:
        self.lookups += 1
        key = norm_text(subject)
        sid = _shard_id(key, int(self.index.get("shard_count", 64)))
        shard = self._load_shard(sid)
        if not shard:
            return []
        rows = shard.get(key, [])
        out = []
        rel_want = norm_text(relation).replace("/r/", "") if relation else None
        for rec in rows:
            if rel_want is not None and norm_text(rec.get("relation", "")).replace("/r/", "") != rel_want \
                    and norm_text(rec.get("relation", "")).replace("_", "") != rel_want.replace("_", ""):
                continue
            if layer is not None and str(rec.get("layer", "")) != str(layer.value if isinstance(layer, Layer) else layer):
                continue
            if provenance is not None and str(rec.get("provenance", "")) != str(provenance.value if isinstance(provenance, Provenance) else provenance):
                continue
            if work_id and rec.get("work_id") and rec.get("work_id") != work_id:
                continue
            if user_id and rec.get("user_id") and rec.get("user_id") != user_id:
                continue
            if at is not None:
                vf, vt = rec.get("valid_from"), rec.get("valid_to")
                if vf is not None and at < float(vf):
                    continue
                if vt is not None and at >= float(vt):
                    continue
            if str(rec.get("status", "active")) in ("superseded", "expired"):
                continue
            out.append(rec)
        return out

    def loaded_bytes(self) -> int:
        return sum(self._shard_bytes_loaded.values())

    def stats(self) -> Dict[str, Any]:
        return {
            "entries": self.index.get("entries", 0),
            "disk_bytes": self.index.get("total_bytes", 0),
            "loaded_shards": len(self._shards),
            "loaded_bytes": self.loaded_bytes(),
            "cache_hits": self.cache_hits, "cache_misses": self.cache_misses,
            "evictions": self.evictions, "lookups": self.lookups,
            "max_loaded_shards": self.max_loaded_shards,
        }
