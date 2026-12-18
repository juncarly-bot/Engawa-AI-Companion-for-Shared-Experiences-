"""Stage-3 Phase 8: teacher v1 vs v2 label quality audit + source-grouped distillation
(reaction-non-silent and remember-value tasks), small transformer comparison, INT8."""
from __future__ import annotations
import hashlib, json, math, pickle, re, sys, time, unicodedata
from collections import Counter, defaultdict
from pathlib import Path
import numpy as np
from sklearn.linear_model import LogisticRegression
from sklearn.tree import DecisionTreeClassifier
from sklearn.ensemble import GradientBoostingClassifier
from sklearn.neural_network import MLPClassifier
from sklearn.metrics import f1_score, accuracy_score, roc_auc_score, cohen_kappa_score
from sklearn.model_selection import StratifiedKFold, GroupKFold
from scipy.stats import spearmanr

HERE = Path(__file__).resolve().parent
STAGE3 = HERE.parents[0]; COG = HERE.parents[1]; STAGE2 = COG / "stage2"
G = STAGE3 / "gpu" / "outputs"; RESULTS = STAGE3 / "results"; RESULTS.mkdir(exist_ok=True)
HASH_DIM = 256
LEXICON = ["メモリ", "上書き", "完了", "中止", "同期", "ロボット", "爆発", "炎", "武器", "銃", "戦", "倒れ", "笑", "泣", "叫", "勝利", "敗北", "怖", "愛", "謝", "キャプテン", "教訓", "世界", "すまなかった", "予想"]


def norm(s): return re.sub(r"\s+", "", unicodedata.normalize("NFKC", s or ""))


def featurize(text, kind="text", pos_ms=0):
    chars = list(text or ""); n = max(1, len(chars)); hv = [0.0] * HASH_DIM
    for t in chars + [chars[i] + chars[i + 1] for i in range(len(chars) - 1)]:
        hv[int(hashlib.md5(t.encode("utf-8")).hexdigest()[:8], 16) % HASH_DIM] += 1.0
    hv = [v / n for v in hv]
    hand = [len(text or "") / 100.0, float((text or "").count("！") + (text or "").count("!")), float((text or "").count("？") + (text or "").count("?")),
            float(len(re.findall(r"[0-9０-９]+", text or ""))), 1.0 if kind == "visual" else 0.0,
            1.0 if kind in ("audio", "audio_observation") else 0.0,
            1.0 if kind in ("subtitle", "text", "subtitle_or_observation", "visual_observation") else 0.0,
            (pos_ms / 1000.0) / 734.0] + [float((text or "").count(w)) for w in LEXICON]
    return hv + hand


def quant_int8(coef, intercept):
    def q(v):
        m = float(np.max(np.abs(v))) or 1.0
        sc = m / 127.0
        return np.clip(np.round(v / sc), -127, 127).astype(np.int8), sc
    qc, sc = q(coef); qb, sb = q(np.atleast_1d(intercept))
    return qc, sc, qb[0], sb


def rule_pred(text):
    return int(any(w in text for w in ("完了", "ゴール", "勝利", "敗北", "爆発", "落雷", "目的", "予想", "結果", "約束", "伏線")) or bool(re.search(r"スコア\d+", text)))


class TinyTransformer(torch.nn.Module if False else object):
    pass


def run_torch_transformer(Xtr, ytr, Xte, seed=0):
    try:
        import torch
        import torch.nn as nn
    except Exception:
        return None
    torch.manual_seed(seed)
    # project 289 dims into 8 tokens of 40 dims (pad to 320) to keep CPU cost tiny
    Xp = np.zeros((len(Xtr), 8, 40), dtype=np.float32); Xp[:, :, :] = np.pad(Xtr, ((0, 0), (0, 320 - Xtr.shape[1]))).reshape(len(Xtr), 8, 40)
    Xq = np.zeros((len(Xte), 8, 40), dtype=np.float32); Xq[:, :, :] = np.pad(Xte, ((0, 0), (0, 320 - Xte.shape[1]))).reshape(len(Xte), 8, 40)

    class Net(nn.Module):
        def __init__(self):
            super().__init__()
            self.proj = nn.Linear(40, 32)
            layer = nn.TransformerEncoderLayer(d_model=32, nhead=4, dim_feedforward=64, dropout=0.1, batch_first=True)
            self.enc = nn.TransformerEncoder(layer, num_layers=1)
            self.head = nn.Linear(32, 2)
        def forward(self, x):
            return self.head(self.enc(self.proj(x)).mean(dim=1))
    net = Net(); opt = torch.optim.AdamW(net.parameters(), lr=2e-3, weight_decay=1e-2)
    lossf = nn.CrossEntropyLoss()
    xt = torch.tensor(Xp); yt = torch.tensor(ytr, dtype=torch.long)
    net.train()
    for ep in range(60):
        opt.zero_grad(); loss = lossf(net(xt), yt); loss.backward(); opt.step()
    net.eval()
    with torch.no_grad():
        pred = net(torch.tensor(Xq)).argmax(dim=1).numpy()
    return pred


def main():
    p2 = G / "stage3_teacher_labels_v2.jsonl"
    if not p2.exists():
        print("missing", p2); return
    rows = [json.loads(l) for l in p2.read_text(encoding="utf-8").splitlines() if l.strip()]
    valid = [r for r in rows if r.get("valid_json")]
    quality = {"n_rows": len(rows), "valid_json": len(valid), "valid_rate": round(len(valid) / max(1, len(rows)), 4)}
    quality["reaction_distribution"] = dict(Counter(r.get("reaction") for r in valid))
    quality["remember_true_rate_all"] = round(float(np.mean([bool(r.get("remember")) for r in valid])), 4)
    by_src = defaultdict(list)
    for r in valid:
        grp = "old314" if str(r.get("source", "")).startswith("stage2") else "new186_diverse"
        by_src[grp].append(r)
    quality["by_group"] = {}
    for g, rr in by_src.items():
        quality["by_group"][g] = {"n": len(rr), "remember_true_rate": round(float(np.mean([bool(r.get("remember")) for r in rr])), 4),
                                  "reaction_dist": dict(Counter(r.get("reaction") for r in rr)),
                                  "importance_mean": round(float(np.mean([float(r.get("importance", 0)) for r in rr])), 2),
                                  "confidence_mean": round(float(np.mean([float(r.get("confidence", 0)) for r in rr])), 2)}
    # Compare v1 vs v2 on shared 314 items
    shared = [r for r in valid if r.get("v1_label")]
    v1_rem = [bool(r["v1_label"].get("remember")) for r in shared]
    v2_rem = [bool(r.get("remember")) for r in shared]
    v1_act = [r["v1_label"].get("speak_or_silent") for r in shared]
    v2_act = [("silent" if r.get("reaction") == "silent" else ("abstain" if r.get("reaction") == "abstain" else "non_silent")) for r in shared]
    v1_bin = [0 if a == "silent" else 1 for a in v1_act]
    v2_bin = [0 if a == "silent" else (None if a == "abstain" else 1) for a in v2_act]
    pair = [(a, b) for a, b in zip(v1_bin, v2_bin) if b is not None]
    try:
        kap_r = float(cohen_kappa_score(v1_rem, v2_rem)); kap_a = float(cohen_kappa_score([a for a, b in pair], [b for a, b in pair]))
    except Exception:
        kap_r = kap_a = None
    v1_imp = [float(r["v1_label"].get("importance") or 0) for r in shared]; v2_imp = [float(r.get("importance") or 0) for r in shared]
    try: sp = float(spearmanr(v1_imp, v2_imp).statistic)
    except Exception: sp = None
    quality["v1_v2_comparison_shared"] = {
        "n": len(shared), "v1_remember_true_rate": round(float(np.mean(v1_rem)), 4), "v2_remember_true_rate": round(float(np.mean(v2_rem)), 4),
        "remember_agreement": round(float(np.mean([a == b for a, b in zip(v1_rem, v2_rem)])), 4), "remember_cohen_kappa": round(kap_r, 4) if kap_r is not None else None,
        "v1_non_silent_rate": round(float(np.mean(v1_bin)), 4), "v2_non_silent_rate_excl_abstain": round(float(np.mean([b for a, b in pair])), 4) if pair else None,
        "reaction_agreement_excl_abstain": round(float(np.mean([a == b for a, b in pair])), 4) if pair else None,
        "reaction_cohen_kappa_excl_abstain": round(kap_a, 4) if kap_a is not None else None,
        "v2_abstain_rate": round(float(np.mean([r.get("reaction") == "abstain" for r in shared])), 4),
        "importance_spearman": round(sp, 4) if sp is not None else None,
        "human_gold_available": False, "note": "Teacher error rate cannot be measured without human labels; v1-v2 agreement/remember bias only."}
    # Distillation targets on v2 valid labels: non_silent reaction and remember
    texts = [r["text"] for r in valid]
    X = np.array([featurize(r["text"], r.get("kind") or "text") for r in valid], dtype=np.float64)
    groups = np.array([("old" if str(r.get("source", "")).startswith("stage2") else str(r.get("source", "?"))) for r in valid])
    distill = {"n": len(valid), "tasks": {}}
    for task_name, y in [("reaction_non_silent", np.array([0 if r.get("reaction") == "silent" else (0 if r.get("reaction") == "abstain" else 1) for r in valid], dtype=int)),
                         ("remember_true", np.array([1 if r.get("remember") else 0 for r in valid], dtype=int))]:
        task = {"pos": int(y.sum()), "neg": int(len(y) - y.sum()), "models": {}}
        rule_f1 = f1_score(y, [rule_pred(t) for t in texts], average="macro", zero_division=0)
        task["models"]["Rule_baseline"] = {"macro_f1_randomcv": float(rule_f1), "size_bytes": 0}
        for name, factory in [("LogisticRegression", lambda: LogisticRegression(C=0.5, max_iter=2000, class_weight="balanced")),
                              ("DecisionTree", lambda: DecisionTreeClassifier(max_depth=4, class_weight="balanced", random_state=0)),
                              ("GBDT", lambda: GradientBoostingClassifier(n_estimators=80, max_depth=2, learning_rate=0.05, random_state=0)),
                              ("MLP", lambda: MLPClassifier(hidden_layer_sizes=(32,), alpha=1e-2, max_iter=800, random_state=0))]:
            f1s = []; f1g = []
            for seed in [42, 101]:
                skf = StratifiedKFold(5, shuffle=True, random_state=seed)
                for tr, te in skf.split(X, y):
                    m = factory(); m.fit(X[tr], y[tr]); f1s.append(f1_score(y[te], m.predict(X[te]), average="macro", zero_division=0))
            # source-grouped 5-fold GroupKFold
            gk = GroupKFold(n_splits=min(5, len(set(groups))))
            for tr, te in gk.split(X, y, groups):
                if len(set(y[tr])) < 2: continue
                m = factory(); m.fit(X[tr], y[tr]); f1g.append(f1_score(y[te], m.predict(X[te]), average="macro", zero_division=0))
            m_full = factory(); m_full.fit(X, y)
            if name == "LogisticRegression":
                export = {"task": task_name, "model": "LogisticRegression", "feature_dim": int(X.shape[1]), "hash_dim": HASH_DIM, "lexicon": LEXICON,
                          "coef": [round(float(v), 6) for v in m_full.coef_[0]], "intercept": round(float(m_full.intercept_[0]), 6)}
                blob = json.dumps(export, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
                (RESULTS / f"distilled_stage3_{task_name}_linear_weights.json").write_bytes(blob); size_b = len(blob); export_obj = m_full
            else:
                size_b = len(pickle.dumps(m_full)); export_obj = m_full
            task["models"][name] = {"macro_f1_randomcv": round(float(np.mean(f1s)), 4), "macro_f1_source_grouped": round(float(np.mean(f1g)), 4) if f1g else None,
                                    "size_bytes": size_b}
            if name == "LogisticRegression":
                # INT8 quantized evaluation on random 5-fold
                int8 = []
                for tr, te in StratifiedKFold(5, shuffle=True, random_state=42).split(X, y):
                    m = factory(); m.fit(X[tr], y[tr]); qc, sc, qb, sb = quant_int8(m.coef_[0], m.intercept_[0])
                    z = (X[te] @ qc.astype(np.float64)) * sc + qb * sb
                    int8.append(f1_score(y[te], (z >= 0).astype(int), average="macro", zero_division=0))
                task["models"][name]["int8_macro_f1"] = round(float(np.mean(int8)), 4)
                task["models"][name]["int8_drop"] = round(float(np.mean(f1s)) - float(np.mean(int8)), 4)
            if name == "MLP":
                # small transformer, 5 folds seed42 only
                try:
                    tf1 = []
                    for tr, te in StratifiedKFold(5, shuffle=True, random_state=42).split(X, y):
                        pr = run_torch_transformer(X[tr], y[tr], X[te], seed=42)
                        if pr is not None: tf1.append(f1_score(y[te], pr, average="macro", zero_division=0))
                    task["models"]["SmallTransformer"] = {"macro_f1_randomcv": round(float(np.mean(tf1)), 4) if tf1 else None,
                                                          "note": "1-layer d_model=32, 4 heads, 60 epochs, 5 folds seed42; CPU", "size_bytes": None}
                except Exception as e:
                    task["models"]["SmallTransformer"] = {"error": repr(e)}
        task["models"]["SmallTransformer"] = task["models"].get("SmallTransformer", {"not_run": True})
        distill["tasks"][task_name] = task
        print(task_name, json.dumps(task["models"], ensure_ascii=False), flush=True)
    out_quality = quality
    (RESULTS / "teacher_quality_eval.json").write_text(json.dumps(out_quality, ensure_ascii=False, indent=2), encoding="utf-8")
    (RESULTS / "stage3_distill_eval.json").write_text(json.dumps(distill, ensure_ascii=False, indent=2), encoding="utf-8")
    print(json.dumps({"quality": out_quality["v1_v2_comparison_shared"], "remember_all": quality["remember_true_rate_all"], "groups": quality["by_group"]}, ensure_ascii=False, indent=2)[:3000])


if __name__ == "__main__":
    main()
