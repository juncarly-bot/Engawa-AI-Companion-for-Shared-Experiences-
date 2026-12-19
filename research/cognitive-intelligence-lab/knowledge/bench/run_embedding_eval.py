#!/usr/bin/env python3
"""Compare existing pretrained static embeddings with custom hashed embeddings and lexical retrieval.

Actual public models (CPU, local, MIT):
  * minishlab/potion-multilingual-128M (256-d static Model2Vec, ~512 MB float32 embeddings)
  * minishlab/potion-base-8M (256-d static Model2Vec, ~29 MB file; English)
Actual public datasets:
  * ATOMIC2020 test events (split tst) vs train-only KB built from v4_atomic_trn.csv (CC-BY-4.0).
Synthetic controlled semantic-memory retrieval (English + Japanese) is labelled synthetic.
No paid API is called. Model weights are loaded from a temp cache; never committed.
"""
from __future__ import annotations

import argparse
import csv
import gzip
import json
import math
import os
import sys
import time
import zlib
from collections import defaultdict
from pathlib import Path
from typing import Any, Dict, List, Sequence, Tuple

import numpy as np
from scipy import sparse

HERE = Path(__file__).resolve().parent
RESEARCH = HERE.parents[1]
sys.path.insert(0, str(HERE.parent))
from extkb.hierarchy import tokens  # noqa: E402
from extkb.resources import extract_atomic  # noqa: E402


def r4(x: float) -> float:
    return round(float(x), 4)


def rate(a: float, b: float) -> float:
    return r4(a / b) if b else 0.0


def l2norm(a: np.ndarray) -> np.ndarray:
    n = np.linalg.norm(a, axis=-1, keepdims=True)
    return a / np.maximum(n, 1e-12)


# --------------------------------------------------------------------------- hashed custom embedding

def hash_embed(text: str, dim: int = 256) -> np.ndarray:
    """Dependency-free signed feature-hash embedding over word and char 3/4-grams."""
    v = np.zeros(dim, dtype=np.float32)
    s = " " + str(text or "").lower().strip() + " "
    feats: List[str] = []
    for w in tokens(s):
        if len(w) > 1:
            feats.append("w:" + w)
    compact = "".join(s.split())
    for n in (3, 4):
        for i in range(max(0, len(compact) - n + 1)):
            feats.append(f"c{n}:" + compact[i:i + n])
    for f in feats:
        h = zlib.crc32(f.encode("utf-8"))
        idx = h % dim
        sign = 1.0 if ((h >> 16) & 1) == 0 else -1.0
        v[idx] += sign
    return l2norm(v)


# --------------------------------------------------------------------------- synthetic retrieval suite

EN_PAIRS = [
    ("lantern", "lamp"), ("harbor", "port"), ("ferry", "boat"), ("letter", "note"),
    ("storm", "tempest"), ("secret", "mystery"), ("garden", "park"), ("library", "archive"),
    ("physician", "doctor"), ("market", "bazaar"), ("journey", "voyage"), ("courage", "bravery"),
    ("curtain", "drape"), ("bicycle", "cycle"), ("village", "hamlet"), ("teacher", "tutor"),
    ("river", "stream"), ("mountain", "peak"),
]
JA_PAIRS = [
    ("港", "湊"), ("手紙", "書簡"), ("嵐", "暴風雨"), ("医者", "医師"), ("市場", "市"),
    ("旅", "旅行"), ("猫", "ねこ"), ("川", "河"), ("店", "商店"), ("橋", "はし"),
    ("島", "しま"), ("森", "林"), ("夜", "夜間"), ("朝", "早朝"), ("道", "小道"), ("家", "住まい"),
]
EN_PLACES = ["Riverside", "North Gate", "Old Market", "Hill Station", "Cedar Park", "West Quay", "Stone Bridge", "East Field"]
JA_PLACES = ["図書館の近く", "駅の前", "古い橋のたもと", "海沿いの道", "森の入口", "市場の裏", "丘の上", "川辺"]


def make_semantic_suite(seed: int, n_en: int, n_ja: int) -> List[Dict[str, Any]]:
    import random
    rng = random.Random(seed)
    out = []
    for i in range(n_en + n_ja):
        ja = i >= n_en
        pairs = JA_PAIRS if ja else EN_PAIRS
        places = JA_PLACES if ja else EN_PLACES
        a, b = rng.choice(pairs)
        kind = "paraphrase" if (i % 3 != 0) else "lexical"
        docs = []
        target_idx = rng.randrange(8)
        for s in range(8):
            place = places[(s + i) % len(places)]
            if s == target_idx:
                word = b if kind == "paraphrase" else a
            else:
                oa, ob = pairs[(pairs.index((a, b)) + 1 + s) % len(pairs)]
                word = ob if kind == "paraphrase" else oa
            if ja:
                text = f"昨日、{place}で{word}を見つけた。記録番号{s}。"
                query = f"{a}をどこで見つけた？"
            else:
                text = f"Yesterday we found the {word} near {place}. Record {s}."
                query = f"Where did we find the {a}?"
            docs.append({"id": f"{'ja' if ja else 'en'}_{seed}_{i}_{s}", "text": text, "target": s == target_idx})
        out.append({"id": f"sem_{'ja' if ja else 'en'}_{seed}_{i}", "lang": "ja" if ja else "en",
                    "kind": kind, "query": query, "docs": docs, "target": target_idx})
    return out


class HashModel:
    name = "custom_hashed_256d"
    source = "own baseline (signed feature hashing, word+char 3/4-grams)"

    def __init__(self, dim: int = 256) -> None:
        self.dim = dim
        self.load_seconds = 0.0
        self.size_bytes = 0

    def encode(self, texts: Sequence[str]) -> np.ndarray:
        return np.stack([hash_embed(t, self.dim) for t in texts]) if texts else np.zeros((0, self.dim), dtype=np.float32)


class PotionModel:
    source = "existing pretrained Model2Vec (minishlab, MIT)"
    license = "MIT"

    def __init__(self, name: str, path: str) -> None:
        from model2vec import StaticModel
        self.name = name
        self.path = path
        t0 = time.time()
        self.model = StaticModel.from_pretrained(path)
        self.load_seconds = round(time.time() - t0, 3)
        self.dim = int(self.model.dim)
        self.vocab = int(self.model.embedding.shape[0])
        self.size_bytes = sum(p.stat().st_size for p in Path(path).glob("*") if p.is_file())
        # warmup avoids counting one-time JIT/allocator setup in per-text latency
        self.model.encode(["warmup"])
        self._encode_seconds = 0.0
        self._encode_texts = 0

    def encode(self, texts: Sequence[str], batch: int = 512) -> np.ndarray:
        if not texts:
            return np.zeros((0, self.dim), dtype=np.float32)
        t0 = time.time()
        chunks = []
        for i in range(0, len(texts), batch):
            chunks.append(np.asarray(self.model.encode(list(texts[i:i + batch])), dtype=np.float32))
        self._encode_seconds += time.time() - t0
        self._encode_texts += len(texts)
        return l2norm(np.vstack(chunks))

    @property
    def ms_per_text(self) -> float:
        return round(1000.0 * self._encode_seconds / max(1, self._encode_texts), 4)


def bm25_top1(corpus: Sequence[str], queries: Sequence[str], k1: float = 1.2, b: float = 0.75) -> np.ndarray:
    from sklearn.feature_extraction.text import CountVectorizer
    cv = CountVectorizer(token_pattern=r"(?u)\b\w+\b", lowercase=True)
    X = cv.fit_transform(list(corpus)).tocsr().astype(np.float64)
    N = X.shape[0]
    df = np.asarray((X > 0).sum(axis=0)).ravel()
    idf = np.log(1.0 + (N - df + 0.5) / (df + 0.5))
    dl = np.asarray(X.sum(axis=1)).ravel()
    avgdl = float(dl.mean()) if N else 1.0
    rows, cols = X.nonzero()
    tf = np.asarray(X[rows, cols]).ravel()
    w = tf * (k1 + 1.0) / (tf + k1 * (1.0 - b + b * dl[rows] / max(1.0, avgdl))) * idf[cols]
    W = sparse.csr_matrix((w, (rows, cols)), shape=X.shape)
    Q = cv.transform(list(queries)).tocsr().astype(np.float64)
    Q.data[:] = 1.0
    scores = np.asarray((Q @ W.T).todense())
    return scores.argmax(axis=1)


def eval_synthetic(model: Any, suite: List[Dict[str, Any]]) -> Dict[str, Any]:
    out = {}
    all_hit1, all_hit5, all_mrr = [], [], []
    by_lang = {"en": {"n": 0, "hit1": 0, "hit5": 0, "mrr": 0.0}, "ja": {"n": 0, "hit1": 0, "hit5": 0, "mrr": 0.0}}
    by_kind = {"paraphrase": {"n": 0, "hit1": 0}, "lexical": {"n": 0, "hit1": 0}}
    lat = []
    for q in suite:
        texts = [d["text"] for d in q["docs"]]
        t0 = time.perf_counter()
        if model is None:
            # BM25 per-query ranking
            from sklearn.feature_extraction.text import CountVectorizer
            cv = CountVectorizer(token_pattern=r"(?u)\b\w+\b", lowercase=True)
            X = cv.fit_transform(texts).tocsr().astype(np.float64)
            N = X.shape[0]
            df = np.asarray((X > 0).sum(axis=0)).ravel()
            idf = np.log(1.0 + (N - df + 0.5) / (df + 0.5))
            dl = np.asarray(X.sum(axis=1)).ravel(); avgdl = float(dl.mean()) if N else 1.0
            rows, cols = X.nonzero(); tf = np.asarray(X[rows, cols]).ravel()
            w = tf * 2.2 / (tf + 1.2 * (0.25 + 0.75 * dl[rows] / max(1.0, avgdl))) * idf[cols]
            W = sparse.csr_matrix((w, (rows, cols)), shape=X.shape)
            Qv = cv.transform([q["query"]]).tocsr().astype(np.float64); Qv.data[:] = 1.0
            sc = np.asarray((Qv @ W.T).todense()).ravel()
        else:
            dv = model.encode(texts)
            qv = model.encode([q["query"]])
            sc = (dv @ qv[0]).ravel()
        lat.append((time.perf_counter() - t0) * 1000.0)
        order = list(np.argsort(-sc))
        rank = order.index(q["target"]) + 1
        hit1 = rank == 1
        hit5 = rank <= 5
        mrr = 1.0 / rank
        all_hit1.append(hit1); all_hit5.append(hit5); all_mrr.append(mrr)
        bl = by_lang[q["lang"]]
        bl["n"] += 1; bl["hit1"] += int(hit1); bl["hit5"] += int(hit5); bl["mrr"] += mrr
        by_kind[q["kind"]]["n"] += 1; by_kind[q["kind"]]["hit1"] += int(hit1)
    lat_sorted = sorted(lat)
    n = len(suite)
    return {
        "n": n,
        "recall@1": rate(sum(all_hit1), n),
        "recall@5": rate(sum(all_hit5), n),
        "mrr": r4(sum(all_mrr) / n) if n else 0.0,
        "by_lang": {k: {"n": v["n"], "recall@1": rate(v["hit1"], v["n"]),
                        "recall@5": rate(v["hit5"], v["n"]), "mrr": r4(v["mrr"] / v["n"]) if v["n"] else 0.0}
                    for k, v in by_lang.items()},
        "by_kind": {k: {"n": v["n"], "recall@1": rate(v["hit1"], v["n"])} for k, v in by_kind.items()},
        "p50_ms": round(lat_sorted[int(0.5 * (n - 1))], 4) if n else 0.0,
        "p95_ms": round(lat_sorted[int(0.95 * (n - 1))], 4) if n else 0.0,
    }


# --------------------------------------------------------------------------- ATOMIC public benchmark

def load_atomic_splits(atomic_dir: str) -> Tuple[List[str], List[Dict[str, Any]]]:
    train = extract_atomic(atomic_dir, split="train")
    by_event: Dict[str, Dict[str, set]] = defaultdict(lambda: defaultdict(set))
    for r in train:
        by_event[r["subject"]][r["relation"]].add(r["object"])
    train_events = sorted(by_event.keys())
    # Parse test unique events directly (keep all relation targets, including none skipped).
    name = Path(atomic_dir) / "v4_atomic_tst.csv"
    test_agg: Dict[str, Dict[str, set]] = defaultdict(lambda: defaultdict(set))
    rel_map = {"xIntent": "xintent", "xEffect": "xeffect", "oEffect": "oeffect", "xReact": "xreact",
               "oReact": "oreact", "xWant": "xwant", "oWant": "owant", "xNeed": "xneed"}
    with open(name, encoding="utf-8", newline="") as f:
        for row in csv.DictReader(f):
            ev = (row.get("event") or "").strip()
            if not ev:
                continue
            for raw, rel in rel_map.items():
                try:
                    vals = json.loads(row.get(raw) or "[]")
                except Exception:
                    vals = []
                for v in vals:
                    v = str(v).strip()
                    if v and v.lower() != "none" and len(v) <= 140:
                        test_agg[ev][rel].add(v)
    gold = []
    for ev, rels in test_agg.items():
        if ev in by_event:
            continue  # remove any exact template overlap
        if not (rels.get("xintent") or rels.get("xeffect") or rels.get("xreact")):
            continue
        gold.append({"event": ev, "rels": {k: sorted(v) for k, v in rels.items()}})
    # Deterministic subset (hash-sorted) to bound CPU time; no test tuning.
    gold.sort(key=lambda x: zlib.crc32(x["event"].encode("utf-8")))
    return train_events, gold[:300], by_event


def relation_f1(pred: Sequence[str], gold: Sequence[str]) -> Tuple[float, float, float]:
    ps, gs = set(pred), set(gold)
    if not ps and not gs:
        return 1.0, 1.0, 1.0
    if not ps or not gs:
        return 0.0, 0.0, 0.0
    tp = len(ps & gs)
    p, r = tp / len(ps), tp / len(gs)
    f1 = 2 * p * r / (p + r) if (p + r) else 0.0
    return p, r, f1


def eval_atomic(model: Any, train_events: List[str], test_items: List[Dict[str, Any]],
                train_rels: Dict[str, Dict[str, set]]) -> Dict[str, Any]:
    queries = [x["event"] for x in test_items]
    t0 = time.perf_counter()
    if model is None:
        top_idx = bm25_top1(train_events, queries)
    else:
        dv = model.encode(train_events)
        qv = model.encode(queries)
        scores = qv @ dv.T
        top_idx = np.argmax(scores, axis=1)
    elapsed = time.perf_counter() - t0
    groups = {
        "goal_xintent": ["xintent"],
        "effect_xeffect_oeffect": ["xeffect", "oeffect"],
        "emotion_xreact_oreact": ["xreact", "oreact"],
        "need_want_xneed_xwant": ["xneed", "xwant"],
    }
    metrics: Dict[str, Any] = {}
    for gname, rels in groups.items():
        ps, rs, fs = [], [], []
        for qi, item in enumerate(test_items):
            pred_ev = train_events[int(top_idx[qi])]
            pred_targets: List[str] = []
            for rel in rels:
                pred_targets.extend(sorted(train_rels[pred_ev].get(rel, set())))
            gold_targets: List[str] = []
            for rel in rels:
                gold_targets.extend(item["rels"].get(rel, []))
            p, r, f = relation_f1(pred_targets, gold_targets)
            ps.append(p); rs.append(r); fs.append(f)
        metrics[gname] = {"precision": r4(sum(ps) / len(ps)), "recall": r4(sum(rs) / len(rs)),
                          "f1": r4(sum(fs) / len(fs))}
    metrics["macro_f1"] = r4(sum(metrics[g]["f1"] for g in groups) / len(groups))
    metrics["query_or_search_seconds"] = round(elapsed, 3)
    metrics["n_test"] = len(test_items)
    metrics["n_train_events"] = len(train_events)
    return metrics


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", default=str(RESEARCH / "results" / "knowledge" / "embedding_eval.json"))
    ap.add_argument("--atomic-dir", default=os.path.join(os.environ.get("LOCALAPPDATA", ""), "Temp", "opencode", "kdata", "atomic"))
    ap.add_argument("--potion-multilingual", default=os.path.join(os.environ.get("LOCALAPPDATA", ""), "Temp", "opencode", "m2v_model"))
    ap.add_argument("--potion-8m", default=os.path.join(os.environ.get("LOCALAPPDATA", ""), "Temp", "opencode", "kdata", "potion8m"))
    args = ap.parse_args()
    t0 = time.time()
    dev = make_semantic_suite(52001, 20, 12)
    test = make_semantic_suite(52002, 40, 24)
    out: Dict[str, Any] = {
        "disclosure": "Actual public pretrained models (Model2Vec potion, MIT) run locally on CPU; actual public ATOMIC2020 test split vs train-only KB; synthetic semantic-retrieval suite invented for this lab. No paid API, no GPU. Test split generated once and not tuned.",
        "models": {},
    }
    models = [
        ("bm25_lexical", None),
        ("custom_hashed_256d", HashModel(256)),
        ("potion_base_8m", PotionModel("potion_base_8m", args.potion_8m)),
        ("potion_multilingual_128m", PotionModel("potion_multilingual_128m", args.potion_multilingual)),
    ]
    train_events, test_items, train_rels = load_atomic_splits(args.atomic_dir)
    for name, model in models:
        entry: Dict[str, Any] = {"kind": "lexical baseline" if model is None else model.source}
        if model is not None:
            entry.update({"dim": getattr(model, "dim", None),
                          "model_bytes": getattr(model, "size_bytes", 0),
                          "load_seconds": getattr(model, "load_seconds", 0.0)})
            if hasattr(model, "vocab"):
                entry["vocab"] = model.vocab
        else:
            entry.update({"dim": None, "model_bytes": 0, "load_seconds": 0.0})
        entry["synthetic_dev"] = eval_synthetic(model, dev)
        entry["synthetic_test"] = eval_synthetic(model, test)
        entry["atomic_public_test"] = eval_atomic(model, train_events, test_items, train_rels)
        if model is not None:
            entry["encode_ms_per_text"] = getattr(model, "ms_per_text", 0.0)
        out["models"][name] = entry
        print("done", name, "synth R@1", entry["synthetic_test"]["recall@1"],
              "atomic macroF1", entry["atomic_public_test"]["macro_f1"], flush=True)
    out["elapsed_seconds"] = round(time.time() - t0, 2)
    outp = Path(args.out)
    outp.parent.mkdir(parents=True, exist_ok=True)
    outp.write_text(json.dumps(out, ensure_ascii=False, indent=2) + "\n", encoding="utf-8", newline="\n")
    print("wrote", str(outp))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
