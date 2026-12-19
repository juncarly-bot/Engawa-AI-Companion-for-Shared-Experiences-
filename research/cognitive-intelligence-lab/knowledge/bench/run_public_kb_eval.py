#!/usr/bin/env python3
"""Actual public knowledge resource experiments: CommonsenseQA + ConceptNet expansion + Wikidata.

- CommonsenseQA validation (tau/commonsense_qa, MIT; 1,221 five-way questions) zero-shot multiple
  choice with local static embeddings (existing potion-base-8M, MIT) vs custom hashed embeddings,
  with/without ConceptNet 5.7 expansion (real distilled edges). No fine-tuned QA model; this is a
  probe of whether KB expansion helps a lightweight local encoder, not a SOTA claim.
- Wikidata: fetch a small pinned metadata snapshot of 8 works via the public live API (CC0),
  count actual HTTP API calls, measure local lookup speed/size and call reduction vs querying per
  question. Only aggregate facts/revisions are written to results; raw responses stay in temp.
"""
from __future__ import annotations

import argparse
import collections
import gzip
import json
import math
import os
import sys
import time
from datetime import datetime, timezone
from pathlib import Path
from typing import Any, Dict, List, Tuple

import numpy as np
import pyarrow.parquet as pq
import requests

HERE = Path(__file__).resolve().parent
RESEARCH = HERE.parents[1]
sys.path.insert(0, str(HERE.parent))
sys.path.insert(0, str(HERE))
from extkb.hierarchy import norm_text  # noqa: E402
from run_embedding_eval import HashModel, PotionModel, l2norm, r4  # noqa: E402


def softmax(x: np.ndarray) -> np.ndarray:
    x = x - x.max()
    e = np.exp(x)
    return e / e.sum()


def load_csqa(path: str) -> List[Dict[str, Any]]:
    tbl = pq.read_table(path)
    out = []
    for row in tbl.to_pylist():
        choices = row["choices"]
        if isinstance(choices, str):
            choices = eval(choices)  # parquet stores python-dict literal from HF conversion
        texts = list(choices["text"]); labels = list(choices["label"])
        out.append({"id": row["id"], "question": row["question"], "concept": row["question_concept"],
                    "choices": texts, "labels": labels, "answer": row["answerKey"]})
    return out


def load_conceptnet_index(pool_cache: Path, max_edges: int = 120000) -> Dict[str, List[Tuple[str, str, float]]]:
    idx: Dict[str, List[Tuple[str, str, float]]] = collections.defaultdict(list)
    if not pool_cache.exists():
        return idx
    # Only English ConceptNet facts; high-utility relations.
    allowed = {"is_a", "part_of", "used_for", "at_location", "capable_of", "causes", "has_property",
               "motivated_by_goal", "has_prerequisite", "has_subevent", "related_to", "similar_to",
               "antonym", "synonym", "desires", "receives_action", "created_by", "made_of"}
    with gzip.open(pool_cache, "rt", encoding="utf-8") as f:
        for line in f:
            if not line.strip():
                continue
            r = json.loads(line)
            if r.get("source") != "ConceptNet 5.7" or r.get("lang") != "en":
                continue
            rel = r.get("relation", "")
            if rel not in allowed:
                continue
            subj = norm_text(r.get("subject", ""))
            idx[subj].append((rel, str(r.get("object", "")), float(r.get("utility", 0.5))))
            if len(idx) > max_edges:
                break
    for k in idx:
        idx[k].sort(key=lambda x: (-x[2], x[1]))
    return idx


def csqa_eval(models: Dict[str, Any], data: List[Dict[str, Any]], cn_idx: Dict[str, List[Tuple[str, str, float]]]) -> Dict[str, Any]:
    out: Dict[str, Any] = {}
    queries = [d["question"] for d in data]
    concepts = [d["concept"] for d in data]
    # Build expansion strings once (independent of model).
    expanded = []
    expanded_used = 0
    for d in data:
        key = norm_text(d["concept"])
        edges = cn_idx.get(key, [])
        if not edges:
            # also try tokens of the question for simple key matches
            keys = [w for w in norm_text(d["question"]).replace("?", "").split() if len(w) >= 4]
            for k in keys:
                if k in cn_idx:
                    edges = cn_idx[k][:2]
                    break
        if edges:
            objs = [o for _, o, _ in edges[:4]]
            expanded.append(d["question"] + " " + " ".join(objs))
            expanded_used += 1
        else:
            expanded.append(d["question"])
    for name, model in models.items():
        print("csqa encoding", name, flush=True)
        qv = model.encode(queries)
        cv = model.encode(concepts)
        eqv = model.encode(expanded)
        # choice embeddings: flatten batches
        flat_choices = [c for d in data for c in d["choices"]]
        chv = model.encode(flat_choices)
        dim = qv.shape[1]
        chv_r = chv.reshape(len(data), 5, dim)
        acc_q, acc_c, acc_exp, acc_exp_c = 0, 0, 0, 0
        nll_q = nll_c = 0.0
        margins = {"question": [], "concept": [], "expanded": []}
        for i, d in enumerate(data):
            ans = d["labels"].index(d["answer"])
            def score(key: str, qvec: np.ndarray, temp: float = 0.05) -> Tuple[np.ndarray, int, float]:
                s = (chv_r[i] @ qvec)
                probs = softmax(s / temp)
                return probs, int(np.argmax(s)), float(s[ans] - np.max(np.delete(s, ans)))
            pq_, pi_q, mq = score("q", qv[i]); margins["question"].append(mq)
            pc_, pi_c, mc = score("c", cv[i]); margins["concept"].append(mc)
            pe_, pi_e, me = score("e", eqv[i]); margins["expanded"].append(me)
            acc_q += int(pi_q == ans); acc_c += int(pi_c == ans); acc_exp += int(pi_e == ans)
            comb = l2norm((0.5 * qv[i] + 0.5 * cv[i] + 0.7 * eqv[i]).reshape(1, -1))[0]
            pi_ec = int(np.argmax(chv_r[i] @ comb))
            acc_exp_c += int(pi_ec == ans)
            nll_q += -math.log(max(1e-9, float(pq_[ans])))
            nll_c += -math.log(max(1e-9, float(pc_[ans])))
        n = len(data)
        out[name] = {
            "n_questions": n,
            "question_only_acc": r4(acc_q / n),
            "question_concept_acc": r4(acc_c / n),
            "conceptnet_expanded_question_acc": r4(acc_exp / n),
            "combined_q_concept_expanded_acc": r4(acc_exp_c / n),
            "delta_conceptnet_expansion_vs_question_only": r4((acc_exp - acc_q) / n),
            "delta_combined_vs_question_only": r4((acc_exp_c - acc_q) / n),
            "question_only_nll": round(nll_q / n, 4),
            "concept_only_nll": round(nll_c / n, 4),
            "conceptnet_expansion_coverage": r4(expanded_used / n),
        }
    out["_meta"] = {"conceptnet_en_edges_indexed": sum(len(v) for v in cn_idx.values()),
                    "conceptnet_index_subjects": len(cn_idx),
                    "question_concept_matches_with_expansion": expanded_used,
                    "random_chance": 0.2,
                    "embedding_options": list(models.keys())}
    return out


# --------------------------------------------------------------------------- Wikidata live snapshot

WORKS = ["Spirited Away", "My Neighbor Totoro", "Princess Mononoke", "The Tale of Genji",
         "Kokoro", "Night on the Galactic Railroad", "Rashomon", "Norwegian Wood"]
PROPS = {
    "P31": "instance_of", "P57": "director", "P50": "author", "P577": "publication_date",
    "P495": "country", "P136": "genre", "P58": "screenwriter", "P86": "composer",
    "P123": "publisher", "P161": "cast_member", "P840": "narrative_location",
}
PROP_IDS = "|".join(PROPS.keys())
WD_API = "https://www.wikidata.org/w/api.php"
WD_HEADERS = {"User-Agent": "EngawaResearch/1.0 (research; no personal data)"}


class WdClient:
    def __init__(self) -> None:
        self.s = requests.Session()
        self.s.headers.update(WD_HEADERS)
        self.calls: List[Dict[str, Any]] = []
        self.seconds = 0.0

    def get(self, params: Dict[str, Any]) -> Dict[str, Any]:
        t0 = time.perf_counter()
        r = self.s.get(WD_API, params=params, timeout=30)
        dt = time.perf_counter() - t0
        r.raise_for_status()
        self.seconds += dt
        self.calls.append({"params_action": params.get("action"), "seconds": round(dt, 3)})
        return r.json()


def fetch_wikidata_snapshot(cache_path: Path) -> Dict[str, Any]:
    if cache_path.exists():
        return json.loads(cache_path.read_text(encoding="utf-8"))
    client = WdClient()
    works = []
    for title in WORKS:
        js = client.get({"action": "wbsearchentities", "search": title, "language": "en",
                         "uselang": "en", "format": "json", "limit": 4})
        hits = js.get("search", [])
        chosen = None
        for h in hits:
            desc = str((h.get("description") or "")).lower()
            if any(k in desc for k in ("film", "novel", "book", "anime", "manga", "story", "poem", "written work", "literary")):
                chosen = h; break
        if chosen is None and hits:
            chosen = hits[0]
        if chosen:
            works.append({"query_title": title, "qid": chosen["id"], "api_label": chosen.get("label", ""),
                          "api_description": chosen.get("description", "")})
    qids = [w["qid"] for w in works]
    ent = client.get({"action": "wbgetentities", "ids": "|".join(qids), "props": "labels|descriptions|claims|info",
                      "languages": "en|ja", "format": "json"})
    entities = ent.get("entities", {})
    # Collect referenced entity QIDs for one extra label-resolution call.
    ref_ids = set()
    for qid in qids:
        ent_d = entities.get(qid, {})
        for pid in PROPS:
            for claim in ent_d.get("claims", {}).get(pid, []):
                dv = claim.get("mainsnak", {}).get("datavalue", {})
                if dv.get("type") == "wikibase-entityid":
                    ref_ids.add(dv["value"]["id"])
    ref_labels: Dict[str, str] = {}
    if ref_ids:
        ref_ent = client.get({"action": "wbgetentities", "ids": "|".join(sorted(ref_ids)[:50]),
                              "props": "labels", "languages": "en|ja", "format": "json"})
        for rid, rd in ref_ent.get("entities", {}).items():
            labs = rd.get("labels", {})
            ref_labels[rid] = (labs.get("en") or labs.get("ja") or {}).get("value", rid)
    facts = []
    work_meta = []
    for w in works:
        qid = w["qid"]; ed = entities.get(qid, {})
        labels = ed.get("labels", {})
        label = (labels.get("en") or labels.get("ja") or {}).get("value", w["query_title"])
        desc = (ed.get("descriptions", {}).get("en") or {}).get("value", "")
        work_meta.append({"query_title": w["query_title"], "qid": qid, "label": label, "description": desc,
                          "lastrevid": ed.get("lastrevid"), "fact_count": 0})
        for pid, rel in PROPS.items():
            for claim in ed.get("claims", {}).get(pid, []):
                snak = claim.get("mainsnak", {})
                dv = snak.get("datavalue", {})
                if snak.get("snaktype") != "value" or not dv:
                    continue
                val = dv.get("value")
                if dv.get("type") == "wikibase-entityid":
                    obj = ref_labels.get(val.get("id", ""), val.get("id", ""))
                elif dv.get("type") == "time":
                    obj = str(val.get("time", ""))[:11].replace("+", "")
                    obj = obj[:4] if len(obj) >= 4 else obj
                elif dv.get("type") == "monolingualtext":
                    obj = val.get("text", "")
                else:
                    obj = str(val)
                if not obj:
                    continue
                facts.append({"subject": label, "relation": rel, "object": obj, "qid": qid,
                              "source": "Wikidata", "license": "CC0-1.0"})
                work_meta[-1]["fact_count"] += 1
    snap = {
        "retrieved_utc": datetime.now(timezone.utc).isoformat(),
        "source": "Wikidata live wbsearchentities/wbgetentities",
        "license": "CC0-1.0",
        "works": work_meta,
        "facts": facts,
        "api_calls": len(client.calls),
        "api_call_details": client.calls,
        "api_seconds": round(client.seconds, 3),
        "snapshot_json_bytes": 0,
    }
    snap["snapshot_json_bytes"] = len(json.dumps(snap, ensure_ascii=False).encode("utf-8"))
    import os as _os
    cache_path.parent.mkdir(parents=True, exist_ok=True)
    cache_path.write_text(json.dumps(snap, ensure_ascii=False, indent=2) + "\n", encoding="utf-8", newline="\n")
    return snap


def wikidata_eval(cache_path: Path) -> Dict[str, Any]:
    snap = fetch_wikidata_snapshot(cache_path)
    facts = snap["facts"]
    # Local compact JSONL snapshot (temp) + lookup audit over every retained fact.
    from extkb.compact import CompactKB
    from extkb.compact import build_sharded_kb
    kdir = cache_path.parent / "wikidata_compact"
    recs = [{"id": f"wd:{i}", "layer": "work", "subject": f["subject"], "relation": f["relation"],
             "object": f["object"], "provenance": "external", "source": "Wikidata", "license": "CC0-1.0",
             "confidence": 0.95, "lang": "en", "status": "active", "utility": 0.95,
             "attrs": {"qid": f["qid"]}} for i, f in enumerate(facts)]
    idx = build_sharded_kb(recs, kdir, shard_count=8, compresslevel=6)
    kb = CompactKB(kdir)
    # Query each fact via exact lookup; also run a second repeated-query pass for cache hit/latency.
    lat = []
    correct = 0
    subjects = sorted({f["subject"] for f in facts})
    for f in facts:
        t0 = time.perf_counter()
        rows = kb.lookup(f["subject"], relation=f["relation"])
        lat.append((time.perf_counter() - t0) * 1000)
        if any(str(r.get("object")) == str(f["object"]) for r in rows):
            correct += 1
    for f in facts[:min(40, len(facts))]:
        t0 = time.perf_counter(); kb.lookup(f["subject"], relation=f["relation"]); lat.append((time.perf_counter() - t0) * 1000)
    lat.sort()
    n_queries = len(facts) + min(40, len(facts))
    build_calls = int(snap.get("api_calls", 0))
    # Naive live-per-question policy counter (not executed): one HTTP call per question.
    return {
        "snapshot": {"retrieved_utc": snap.get("retrieved_utc"), "license": snap.get("license"),
                     "works": snap.get("works"), "facts_total": len(facts),
                     "facts_by_relation": dict(collections.Counter(f["relation"] for f in facts)),
                     "snapshot_json_bytes": snap.get("snapshot_json_bytes"),
                     "compact_kb_dir_bytes": idx.get("total_bytes"),
                     "subjects": len(subjects),
                     "revisions": {w["label"]: w.get("lastrevid") for w in snap.get("works", [])}},
        "api_calls": {"actual_build_calls": build_calls,
                      "actual_api_seconds": snap.get("api_seconds"),
                      "actual_runtime_query_calls": 0,
                      "naive_live_calls_if_one_per_question": n_queries,
                      "total_calls_snapshot_strategy_for_session": build_calls,
                      "call_reduction_vs_naive_for_session": r4(max(0.0, 1.0 - build_calls / max(1, n_queries)))},
        "local_lookup": {"queries_scheduled": n_queries, "fact_retention_accuracy": r4(correct / len(facts)),
                         "p50_ms": round(lat[int(0.5 * (len(lat) - 1))], 4),
                         "p95_ms": round(lat[int(0.95 * (len(lat) - 1))], 4),
                         "cache_hits": kb.cache_hits, "cache_misses": kb.cache_misses,
                         "loaded_bytes": kb.loaded_bytes(), "disk_bytes": kb.index.get("total_bytes", 0)},
        "notes": "Small metadata snapshot (works/people/dates/genres), not a full Wikidata dump. Naive live-call count is a counterfactual policy; actual runtime paid/external API calls = 0. Build used the free public Wikidata API with real HTTP calls counted above.",
    }


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", default=str(RESEARCH / "results" / "knowledge" / "public_kb_eval.json"))
    ap.add_argument("--csqa", default=os.path.join(os.environ.get("LOCALAPPDATA", ""), "Temp", "opencode", "kdata", "csqa_validation.parquet"))
    ap.add_argument("--pool-cache", default=os.path.join(os.environ.get("LOCALAPPDATA", ""), "Temp", "opencode", "kdata", "kb_capacity", "pool_minimal.jsonl.gz"))
    ap.add_argument("--potion-8m", default=os.path.join(os.environ.get("LOCALAPPDATA", ""), "Temp", "opencode", "kdata", "potion8m"))
    ap.add_argument("--wikidata-cache", default=os.path.join(os.environ.get("LOCALAPPDATA", ""), "Temp", "opencode", "kdata", "wikidata_snapshot.json"))
    args = ap.parse_args()
    t0 = time.time()
    out: Dict[str, Any] = {
        "disclosure": "Actual public datasets/models on CPU and the free public Wikidata API during snapshot build; no paid LLM API. CSQA baselines are lightweight zero-shot embedding probes, not fine-tuned QA systems. WikiANN/CSQA/ConceptNet raw data are not committed.",
        "conceptnet_license_note": "Official ConceptNet 5.7 download is CC BY-SA 4.0; HF mirror card lists CC-BY-4.0. Distilled edges keep source/license metadata; raw data not shipped.",
    }
    csqa_path = Path(args.csqa)
    if csqa_path.exists():
        data = load_csqa(str(csqa_path))
        cn_idx = load_conceptnet_index(Path(args.pool_cache))
        models = {"custom_hashed_256d": HashModel(256), "potion_base_8m": PotionModel("potion_base_8m", args.potion_8m)}
        out["csqa"] = csqa_eval(models, data, cn_idx)
    else:
        out["csqa"] = {"error": "csqa parquet missing; run preparation script"}
    out["wikidata"] = wikidata_eval(Path(args.wikidata_cache))
    out["elapsed_seconds"] = round(time.time() - t0, 2)
    outp = Path(args.out)
    outp.parent.mkdir(parents=True, exist_ok=True)
    outp.write_text(json.dumps(out, ensure_ascii=False, indent=2) + "\n", encoding="utf-8", newline="\n")
    print("wrote", str(outp))
    print(json.dumps({"csqa": {k: (v if k == "_meta" else {kk: v[kk] for kk in ("question_only_acc", "question_concept_acc", "conceptnet_expanded_question_acc", "combined_q_concept_expanded_acc", "conceptnet_expansion_coverage")}) for k, v in out["csqa"].items()}, "wikidata": {"facts": out["wikidata"]["snapshot"]["facts_total"], "api_calls": out["wikidata"]["api_calls"], "lookup": out["wikidata"]["local_lookup"]}}, ensure_ascii=False, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
