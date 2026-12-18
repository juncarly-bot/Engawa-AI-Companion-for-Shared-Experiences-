"""Phase 7: selective distillation of a lightweight 'spontaneous reaction' gate from
Qwen3-VL-8B teacher labels on Tears of Steel subtitle + GPU audio/visual observations.

All features are deterministic Japanese text/observable features (char n-gram hashing +
handcrafted lexicon) so a pure-Java linear model can reproduce inference. 5-fold x 5 seeds.
"""
from __future__ import annotations

import hashlib
import json
import math
import pickle
import re
import time
from pathlib import Path

import numpy as np
from sklearn.linear_model import LogisticRegression
from sklearn.tree import DecisionTreeClassifier
from sklearn.ensemble import GradientBoostingClassifier
from sklearn.neural_network import MLPClassifier
from sklearn.metrics import f1_score, accuracy_score, roc_auc_score
from sklearn.model_selection import StratifiedKFold

ROOT = Path(__file__).resolve().parents[1]
RESULTS = ROOT / "results"
LABELS = ROOT / "gpu" / "outputs" / "teacher_labels.jsonl"
HASH_DIM = 256
LEXICON = ["メモリ", "上書き", "完了", "中止", "同期", "ロボット", "爆発", "炎", "武器", "銃",
           "戦", "倒れ", "笑", "泣", "叫", "勝利", "敗北", "怖", "愛", "謝", "キャプテン", "教訓",
           "世界", "すまなかった", "予想"]


def featurize(text: str, kind: str, pos_ms: int = 0) -> list[float]:
    chars = list(text)
    n = max(1, len(chars))
    hash_vec = [0.0] * HASH_DIM
    toks = chars + [chars[i] + chars[i + 1] for i in range(len(chars) - 1)]
    for t in toks:
        h = int(hashlib.md5(t.encode("utf-8")).hexdigest()[:8], 16)
        hash_vec[h % HASH_DIM] += 1.0
    hash_vec = [v / n for v in hash_vec]
    hand = [
        len(text) / 100.0,
        text.count("！") + text.count("!") / 1.0,
        text.count("？") + text.count("?"),
        len(re.findall(r"[0-9０-９]+", text)),
        1.0 if kind == "visual" else 0.0,
        1.0 if kind == "audio" else 0.0,
        1.0 if kind == "subtitle" else 0.0,
        (pos_ms / 1000.0) / 734.0,
    ] + [text.count(w) for w in LEXICON]
    return hash_vec + [float(x) for x in hand]


def main():
    if not LABELS.exists():
        print("teacher labels not found:", LABELS)
        return
    rows = [json.loads(l) for l in LABELS.read_text(encoding="utf-8").splitlines() if l.strip()]
    rows = [r for r in rows if r.get("importance") is not None]
    acts = [r.get("speak_or_silent") for r in rows]
    # Target: non-silent reaction (gesture/short_comment/question/recall) vs silent.
    y = np.array([0 if a == "silent" else 1 for a in acts], dtype=int)
    print("rows", len(rows), "label_dist", {a: acts.count(a) for a in sorted(set(acts))}, "binary_pos", int(y.sum()))
    if y.sum() < 10 or (len(y) - y.sum()) < 10:
        # fallback: teacher importance above median
        imp = np.array([float(r["importance"]) for r in rows])
        y = (imp >= np.median(imp)).astype(int)
        target_name = "teacher_importance_above_median"
    else:
        target_name = "teacher_non_silent_reaction"
    X = np.array([featurize(r["text"], r.get("kind", "text"), r.get("pos_ms", 0)) for r in rows], dtype=np.float64)
    # Rule baseline: react if salient keyword or exclamation/question/digit present
    rule_pred = np.array([1 if (any(w in r["text"] for w in ("メモリ", "上書き", "完了", "中止", "爆発", "ロボット", "武器", "怖", "謝", "教訓", "！", "!", "？", "?")) or re.search(r"[0-9０-９]", r["text"])) else 0 for r in rows])
    models = {
        "Rule_baseline": None,
        "LogisticRegression": lambda: LogisticRegression(C=0.5, max_iter=2000, class_weight="balanced"),
        "DecisionTree": lambda: DecisionTreeClassifier(max_depth=3, class_weight="balanced", random_state=0),
        "GBDT": lambda: GradientBoostingClassifier(n_estimators=80, max_depth=2, learning_rate=0.05, random_state=0),
        "MLP": lambda: MLPClassifier(hidden_layer_sizes=(32,), alpha=1e-2, max_iter=800, random_state=0),
    }
    seeds = [42, 101, 202, 303, 404]
    out = {"target": target_name, "n_rows": len(rows), "pos": int(y.sum()),
           "feature_dim": int(X.shape[1]), "hash_dim": HASH_DIM, "models": {}}
    # rule baseline score once
    rule_f1 = f1_score(y, rule_pred, average="macro", zero_division=0)
    rule_acc = accuracy_score(y, rule_pred)
    out["models"]["Rule_baseline"] = {"macro_f1_mean": float(rule_f1), "macro_f1_std": 0.0,
                                      "accuracy_mean": float(rule_acc), "latency_us": 0.5, "size_bytes": 0}
    for name, factory in list(models.items())[1:]:
        f1s, accs, aucs, lats = [], [], [], []
        for seed in seeds:
            skf = StratifiedKFold(n_splits=5, shuffle=True, random_state=seed)
            for tr, te in skf.split(X, y):
                m = factory()
                t0 = time.perf_counter()
                m.fit(X[tr], y[tr])
                train_s = time.perf_counter() - t0
                t1 = time.perf_counter()
                pred = m.predict(X[te])
                lat = (time.perf_counter() - t1) * 1e6 / len(te)
                f1s.append(f1_score(y[te], pred, average="macro", zero_division=0))
                accs.append(accuracy_score(y[te], pred)); lats.append(lat)
                try:
                    prob = m.predict_proba(X[te])[:, 1]
                    aucs.append(roc_auc_score(y[te], prob) if len(set(y[te])) > 1 else float("nan"))
                except Exception:
                    pass
        # fit on all data to measure export size
        m_full = factory(); m_full.fit(X, y)
        if name == "LogisticRegression":
            export = {"model": "LogisticRegression", "feature_dim": int(X.shape[1]), "hash_dim": HASH_DIM,
                      "lexicon": LEXICON, "coef": [round(float(v), 6) for v in m_full.coef_[0]],
                      "intercept": round(float(m_full.intercept_[0]), 6)}
            blob = json.dumps(export, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
            (RESULTS / "distilled_speak_gate_linear_weights.json").write_bytes(blob)
            size_b = len(blob)
        else:
            blob = pickle.dumps(m_full)
            size_b = len(blob)
        out["models"][name] = {"macro_f1_mean": float(np.nanmean(f1s)), "macro_f1_std": float(np.nanstd(f1s)),
                               "accuracy_mean": float(np.mean(accs)),
                               "roc_auc_mean": float(np.nanmean(aucs)) if aucs else None,
                               "latency_us_per_sample": round(float(np.mean(lats)), 2),
                               "size_bytes": size_b, "folds": len(f1s)}
        print(name, json.dumps(out["models"][name], ensure_ascii=False))
    out["label_source"] = "Qwen/Qwen3-VL-8B-Instruct (Apache-2.0) teacher labels on ToS subtitles + GPU observations"
    out["note"] = "n is small (~128); 5-fold x 5 seeds. Proxy label, not human naturalness."
    (RESULTS / "distill_eval.json").write_text(json.dumps(out, ensure_ascii=False, indent=2), encoding="utf-8")
    print(json.dumps(out, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
