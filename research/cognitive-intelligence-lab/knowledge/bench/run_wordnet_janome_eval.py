#!/usr/bin/env python3
"""Japanese WordNet 2.1 + Janome morphological analyzer evaluation (actual public resources).

1. Tokenizer boundary F1 + speed/RAM/size on a small manually segmented Japanese test set:
   existing Janome 0.5.3 (Apache-2.0; pure-Python package here, Java port exists) vs character baseline.
2. Controlled Japanese semantic-memory retrieval using real WordNet synonym pairs: no expansion
   (char or Janome tokenizer BM25) vs WordNet synonym expansion; direct vs synonym-paraphrase queries.
Raw public XML/model files live in temp cache only; not committed.
"""
from __future__ import annotations

import argparse
import json
import os
import random
import sys
import time
import tracemalloc
from pathlib import Path
from typing import Any, Dict, List, Sequence, Tuple

HERE = Path(__file__).resolve().parent
RESEARCH = HERE.parents[1]
sys.path.insert(0, str(HERE.parent))
from extkb.resources import extract_wordnet_ja, parse_wordnet_ja  # noqa: E402

GOLD_SEGMENTS = [
    ("猫の名前はモチです。", ["猫", "の", "名前", "は", "モチ", "です", "。"]),
    ("昨日、図書館で古い手紙を見つけた。", ["昨日", "、", "図書館", "で", "古い", "手紙", "を", "見つけた", "。"]),
    ("港の灯台は夜になると光る。", ["港", "の", "灯台", "は", "夜", "に", "なる", "と", "光る", "。"]),
    ("彼女は雨の日に傘を貸してくれた。", ["彼女", "は", "雨", "の", "日", "に", "傘", "を", "貸して", "くれた", "。"]),
    ("医者は静かに患者の話を聞いた。", ["医者", "は", "静か", "に", "患者", "の", "話", "を", "聞いた", "。"]),
    ("市場で新鮮な魚を買った。", ["市場", "で", "新鮮", "な", "魚", "を", "買った", "。"]),
    ("山の上から海が見える。", ["山", "の", "上", "から", "海", "が", "見える", "。"]),
    ("この本はとても面白い。", ["この", "本", "は", "とても", "面白い", "。"]),
    ("明日の朝、駅で友達に会う。", ["明日", "の", "朝", "、", "駅", "で", "友達", "に", "会う", "。"]),
    ("嵐の後で空が明るくなった。", ["嵐", "の", "後", "で", "空", "が", "明るく", "なった", "。"]),
    ("古い橋を渡ると森の入口が見える。", ["古い", "橋", "を", "渡る", "と", "森", "の", "入口", "が", "見える", "。"]),
    ("先生は黒板に地図を描いた。", ["先生", "は", "黒板", "に", "地図", "を", "描いた", "。"]),
    ("祖母は台所でスープを作っている。", ["祖母", "は", "台所", "で", "スープ", "を", "作って", "いる", "。"]),
    ("電車は雪のため遅れて到着した。", ["電車", "は", "雪", "の", "ため", "遅れ", "て", "到着", "した", "。"]),
    ("少年は手紙を胸にしまって走った。", ["少年", "は", "手紙", "を", "胸", "に", "しまって", "走った", "。"]),
    ("静かな図書館で本を読むのが好きだ。", ["静か", "な", "図書館", "で", "本", "を", "読む", "の", "が", "好き", "だ", "。"]),
    ("海沿いの道を自転車で走った。", ["海沿い", "の", "道", "を", "自転車", "で", "走った", "。"]),
    ("彼は約束の時間に遅れてしまった。", ["彼", "は", "約束", "の", "時間", "に", "遅れ", "て", "しまった", "。"]),
    ("店の前に大きな看板が立っている。", ["店", "の", "前", "に", "大きな", "看板", "が", "立って", "いる", "。"]),
    ("夜の港には船の明かりが揺れていた。", ["夜", "の", "港", "に", "は", "船", "の", "明かり", "が", "揺れ", "て", "いた", "。"]),
]


def boundaries(tokens: Sequence[str]) -> List[int]:
    out, pos = [], 0
    for t in tokens:
        pos += len(t)
        out.append(pos)
    return out


def boundary_f1(pred_tokens: Sequence[str], gold_tokens: Sequence[str], text: str) -> Tuple[float, float, float]:
    gold = set(boundaries(gold_tokens)[:-1])  # exclude sentence end (always same)
    pred = set(boundaries(pred_tokens)[:-1])
    tp = len(gold & pred)
    p = tp / len(pred) if pred else 0.0
    r = tp / len(gold) if gold else 0.0
    f = 2 * p * r / (p + r) if p + r else 0.0
    return p, r, f


def r4(x: float) -> float:
    return round(float(x), 4)


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", default=str(RESEARCH / "results" / "knowledge" / "wordnet_janome_eval.json"))
    ap.add_argument("--wnja-xml", default=os.path.join(os.environ.get("LOCALAPPDATA", ""), "Temp", "opencode", "kdata", "wnja", "wnja", "wnja-2.1.xml"))
    ap.add_argument("--seed", type=int, default=54001)
    args = ap.parse_args()
    t0 = time.time()
    # ---- tokenizer evaluation
    from janome.tokenizer import Tokenizer
    import janome
    t_load = time.time()
    tok = Tokenizer()
    load_seconds = round(time.time() - t_load, 3)
    jpkg = Path(janome.__file__).resolve().parent
    pkg_bytes = sum(p.stat().st_size for p in jpkg.rglob("*") if p.is_file())
    ps, rs, fs = [], [], []
    n_tok = 0
    t_tok = time.time()
    for text, gold in GOLD_SEGMENTS:
        pred = [t.surface for t in tok.tokenize(text)]
        n_tok += len(pred)
        p, r, f = boundary_f1(pred, gold, text)
        ps.append(p); rs.append(r); fs.append(f)
    tok_seconds = time.time() - t_tok
    # char-unigram baseline
    bps, brs, bfs = [], [], []
    for text, gold in GOLD_SEGMENTS:
        pred = list(text)
        p, r, f = boundary_f1(pred, gold, text)
        bps.append(p); brs.append(r); bfs.append(f)
    tokenization = {
        "gold_sentences": len(GOLD_SEGMENTS),
        "janome": {"boundary_precision": r4(sum(ps) / len(ps)), "boundary_recall": r4(sum(rs) / len(rs)),
                   "boundary_f1": r4(sum(fs) / len(fs)), "load_seconds": load_seconds,
                   "ms_per_sentence": round(tok_seconds / len(GOLD_SEGMENTS) * 1000, 4),
                   "tokens_per_second": int(n_tok / max(1e-6, tok_seconds)),
                   "package_bytes": pkg_bytes, "version": getattr(janome, "__version__", "unknown"),
                   "license": "Apache-2.0"},
        "char_baseline": {"boundary_precision": r4(sum(bps) / len(bps)), "boundary_recall": r4(sum(brs) / len(brs)),
                          "boundary_f1": r4(sum(bfs) / len(bfs))},
        "disclosure": "Gold segmentation is a small manually written test set (20 sentences); boundary F1 excludes sentence-final boundary. Janome Java port is the Android-portable option.",
    }

    # ---- WordNet + retrieval evaluation
    t_parse = time.time()
    parsed = parse_wordnet_ja(args.wnja_xml)
    parse_seconds = round(time.time() - t_parse, 2)
    syn = parsed["synsets"]
    lemma_syns: Dict[str, set] = {}
    for sid, d in syn.items():
        ja = [l for l in d.get("lemmas", []) if any("\u3040" <= ch <= "\u30ff" or "\u3400" <= ch <= "\u9fff" for ch in l)]
        if len(ja) >= 1 and d.get("defs"):
            lemma_syns.setdefault(ja[0], set()).update(ja)
    # synonym pairs from real WordNet synsets with >=2 Japanese lemmas
    pairs = []
    for sid, d in syn.items():
        ja = []
        for l in d.get("lemmas", []):
            if any("\u3040" <= ch <= "\u30ff" or "\u3400" <= ch <= "\u9fff" for ch in l) and l not in ja:
                ja.append(l)
        if len(ja) >= 2 and len(ja[0]) >= 2 and len(ja[1]) >= 2 and ja[0] != ja[1]:
            pairs.append((ja[0], ja[1], sid))
    pairs.sort(key=lambda x: (x[0], x[1], x[2]))
    rng = random.Random(args.seed)
    rng.shuffle(pairs)
    test_pairs = pairs[:40]
    places = ["図書館", "港", "市場", "駅", "公園", "橋", "丘", "森", "店", "川辺"]
    # Build synonym expansion map from actual extracted records (the resource under evaluation).
    wn_records = extract_wordnet_ja(parsed)
    syn_map: Dict[str, set] = {}
    for r in wn_records:
        if r["relation"] == "synonym":
            syn_map.setdefault(r["subject"], set()).add(r["object"])
            syn_map.setdefault(r["object"], set()).add(r["subject"])

    def tok_janome(text: str) -> List[str]:
        return [t.surface for t in tok.tokenize(text) if t.surface.strip()]

    def tok_char(text: str) -> List[str]:
        return list(text.replace(" ", "").replace("　", ""))

    def bm25_rank(docs: List[Dict[str, Any]], qtokens: List[str], tokenizer) -> List[Tuple[float, Dict[str, Any]]]:
        import math
        N = len(docs)
        dtoks = [tokenizer(d["text"]) for d in docs]
        avgdl = sum(len(x) for x in dtoks) / N or 1.0
        df: Dict[str, int] = {}
        for ts in dtoks:
            for t in set(ts):
                df[t] = df.get(t, 0) + 1
        scored = []
        for d, ts in zip(docs, dtoks):
            tf: Dict[str, int] = {}
            for t in ts:
                tf[t] = tf.get(t, 0) + 1
            s = 0.0
            for q in set(qtokens):
                if q not in tf:
                    continue
                idf = math.log(1 + (N - df[q] + 0.5) / (df[q] + 0.5))
                f = tf[q]
                s += idf * f * 2.2 / (f + 1.2 * (0.25 + 0.75 * len(ts) / avgdl))
            scored.append((s, d))
        scored.sort(key=lambda x: (-x[0], x[1]["id"]))
        return scored

    variants = {
        "char_no_expansion": ("char", False),
        "janome_no_expansion": ("janome", False),
        "janome_wordnet_expansion": ("janome", True),
    }
    results = {}
    for vname, (tk, expand) in variants.items():
        tokenizer = tok_char if tk == "char" else tok_janome
        hit1 = hit5 = n = 0
        by_kind = {"synonym_paraphrase": [0, 0, 0], "direct": [0, 0, 0]}
        lat = []
        for qi, (a, b, sid) in enumerate(test_pairs):
            for kind in ("synonym_paraphrase", "direct"):
                qword = a if kind == "synonym_paraphrase" else b
                target_word = b if kind == "synonym_paraphrase" else b
                target_idx = (qi * 3) % 8
                docs = []
                used_words = {target_word, a, b}
                for s in range(8):
                    place = places[(s + qi) % len(places)]
                    if s == target_idx:
                        word = target_word
                    else:
                        # other WordNet lemma not in query/target synonyms
                        cand = pairs[(qi * 7 + s * 11) % len(pairs)]
                        word = cand[1]
                        tries = 0
                        while word in used_words and tries < 20:
                            cand = pairs[(qi * 7 + s * 11 + tries * 3) % len(pairs)]
                            word = cand[1]; tries += 1
                        used_words.add(word)
                    docs.append({"id": f"d{qi}_{s}", "text": f"{place}で{word}について書かれた記録{s}。", "target": s == target_idx})
                query = f"{qword}はどこで書かれた？"
                q_tokens = tokenizer(query)
                if expand:
                    extra = []
                    for t in list(q_tokens):
                        for syn in list(syn_map.get(t, []))[:2]:
                            extra.extend(tokenizer(syn))
                    q_tokens = q_tokens + extra
                ts = time.perf_counter()
                ranked = bm25_rank(docs, q_tokens, tokenizer)
                lat.append((time.perf_counter() - ts) * 1000)
                n += 1
                top5 = ranked[:5]
                top1_ok = ranked and ranked[0][1]["target"]
                top5_ok = any(d["target"] for _, d in top5)
                hit1 += int(bool(top1_ok)); hit5 += int(bool(top5_ok))
                bk = by_kind[kind]; bk[0] += 1; bk[1] += int(bool(top1_ok)); bk[2] += int(bool(top5_ok))
        lat.sort()
        results[vname] = {
            "n_queries": n, "recall@1": r4(hit1 / n), "recall@5": r4(hit5 / n),
            "synonym_paraphrase_recall@1": r4(by_kind["synonym_paraphrase"][1] / by_kind["synonym_paraphrase"][0]),
            "direct_recall@1": r4(by_kind["direct"][1] / by_kind["direct"][0]),
            "p50_ms": round(lat[int(0.5 * (n - 1))], 3), "p95_ms": round(lat[int(0.95 * (n - 1))], 3),
        }
    out = {
        "disclosure": "Actual Japanese WordNet 2.1 XML and Janome 0.5.3 loaded from temp cache; CPU only. Retrieval suite uses real WordNet synonym pairs in a synthetic 8-document template (labelled synthetic); not a public retrieval benchmark.",
        "resource": {
            "wnja": {"stats": parsed["stats"], "xml_bytes": Path(args.wnja_xml).stat().st_size,
                     "distilled_records": len(wn_records),
                     "relations": {k: sum(1 for r in wn_records if r["relation"] == k) for k in
                                   sorted({r["relation"] for r in wn_records})},
                     "license": "WordNet-style permissive (NICT); see LICENSE_AUDIT_REPORT",
                     "source_url": "https://github.com/bond-lab/wnja/releases/download/v2.1/wnja-2.1.tar.xz",
                     "parse_seconds": parse_seconds},
            "janome": {"version": getattr(janome, "__version__", "unknown"), "license": "Apache-2.0",
                       "package_bytes": pkg_bytes, "load_seconds": load_seconds},
        },
        "tokenization": tokenization,
        "retrieval": results,
        "test_pairs_sample": [{"lemma_a": a, "lemma_b": b, "synset": sid} for a, b, sid in test_pairs[:10]],
        "elapsed_seconds": round(time.time() - t0, 2),
    }
    outp = Path(args.out)
    outp.parent.mkdir(parents=True, exist_ok=True)
    outp.write_text(json.dumps(out, ensure_ascii=False, indent=2) + "\n", encoding="utf-8", newline="\n")
    print(json.dumps({"tokenization": tokenization["janome"], "retrieval": results, "elapsed": out["elapsed_seconds"]}, ensure_ascii=False, indent=2))
    print("wrote", str(outp))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
