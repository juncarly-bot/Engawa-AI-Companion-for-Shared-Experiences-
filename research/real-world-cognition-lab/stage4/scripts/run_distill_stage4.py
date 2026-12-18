"""Stage-4 distillation & teacher-quality reanalysis (CPU) on the Stage-3 teacher-v2
500-label pool. Tests richer hashed char n-gram + linguistic-cue features, random vs
source-grouped CV, old<->new source transfer, leave-one-genre-out, INT8 quantization,
and deterministic rubric agreement. No large expansion is performed unless independent
source performance improves."""
from __future__ import annotations
import hashlib, json, math, re, sys, time, unicodedata
from collections import Counter, defaultdict
from pathlib import Path
import numpy as np
from sklearn.linear_model import LogisticRegression
from sklearn.tree import DecisionTreeClassifier
from sklearn.ensemble import GradientBoostingClassifier
from sklearn.neural_network import MLPClassifier
from sklearn.metrics import f1_score, accuracy_score, cohen_kappa_score
from sklearn.model_selection import StratifiedKFold, GroupKFold

HERE = Path(__file__).resolve().parent
STAGE4 = HERE.parents[0]
ROOT = HERE.parents[4]
STAGE3 = ROOT / "Engawa-research-stage3" / "research" / "continuous-cognition-lab" / "stage3"
RESULTS = STAGE4 / "results"; RESULTS.mkdir(exist_ok=True)
HASH_DIM = 512
CUE_WORDS = ["ゴール", "勝利", "成功", "完了", "失敗", "敗北", "爆発", "落雷", "炎", "危険", "怪我", "倒れ", "笑", "泣", "叫", "怖", "悲", "嬉",
             "好き", "ごめん", "謝", "約束", "秘密", "目的", "目標", "原因", "理由", "予想", "結果", "伏線", "手紙", "鍵", "剣", "扉", "宝", "地図",
             "先生", "友達", "家族", "スコア", "HP", "MP", "資源", "レベル", "クエスト", "メニュー", "画面", "音声", "字幕", "ユーザー", "キャプテン", "ロボット"]


def norm(s): return re.sub(r"\s+", "", unicodedata.normalize("NFKC", s or ""))


def featurize_v2(text, kind="text"):
    t = norm(text); chars = list(t); n = max(1, len(chars)); hv = np.zeros(HASH_DIM, dtype=np.float32)
    toks = chars + [chars[i] + chars[i + 1] for i in range(len(chars) - 1)] + [chars[i] + chars[i + 1] + chars[i + 2] for i in range(len(chars) - 2)]
    for tok in toks:
        idx = int(hashlib.md5(tok.encode("utf-8")).hexdigest()[:8], 16) % HASH_DIM
        hv[idx] += 1.0
    hv = hv / max(1.0, math.sqrt(len(toks)))
    raw = text or ""
    latin_digits = len(re.findall(r"[0-9０-９]+", raw))
    kata = len(re.findall(r"[ァ-ヶー]+", raw))
    kanji = len(re.findall(r"[一-龥]", raw))
    hand = [len(raw) / 100.0, raw.count("！") + raw.count("!"), raw.count("？") + raw.count("?"), raw.count("「") + raw.count("『"),
            latin_digits, min(10, kata / 5.0), min(10, kanji / 20.0), 1.0 if kind == "visual" else 0.0,
            1.0 if kind in ("audio", "audio_observation") else 0.0, 1.0 if "【映像" in raw else 0.0, 1.0 if "【音声" in raw else 0.0,
            1.0 if raw.startswith("目標") else 0.0, 1.0 if raw.startswith("【予想】") else 0.0, 1.0 if raw.startswith("【結果】") else 0.0] + [float(raw.count(w)) for w in CUE_WORDS]
    return np.concatenate([hv, np.array(hand, dtype=np.float32)])


def rule_reaction(text):
    t = text or ""
    return int(any(w in t for w in ("完了", "ゴール", "勝利", "成功", "敗北", "爆発", "落雷", "危険", "見つけた", "渡した", "壊した", "予想", "結果", "目的", "約束", "伏線")) or bool(re.search(r"スコア[0-9０-９]+", t)))


def rule_remember(text):
    t = text or ""
    return int(any(w in t for w in ("目標", "約束", "伏線", "正体", "目的", "手紙", "鍵", "秘密", "結果", "完了", "勝利", "敗北", "先生", "キャプテン")) or bool(re.search(r"[0-9０-９]{3,}", t)))


def main():
    lab_path = STAGE3 / "gpu" / "outputs" / "stage3_teacher_labels_v2.jsonl"
    rows = [json.loads(l) for l in lab_path.read_text(encoding="utf-8").splitlines() if l.strip()]
    valid = [r for r in rows if r.get("valid_json")]
    X = np.array([featurize_v2(r["text"], r.get("kind") or "text") for r in valid], dtype=np.float64)
    is_old = np.array([str(r.get("source", "")).startswith("stage2") for r in valid])
    genre = np.array([str(r.get("source", "")).replace("stage3_dev_synthetic_", "") if not str(r.get("source", "")).startswith("stage2") else "old" for r in valid])
    tasks = {"reaction_non_silent": np.array([0 if r.get("reaction") in ("silent", "abstain") else 1 for r in valid], dtype=int),
             "remember_true": np.array([1 if r.get("remember") else 0 for r in valid], dtype=int)}
    out = {"n": len(valid), "feature_dim": int(X.shape[1]), "n_old": int(is_old.sum()), "n_new": int((~is_old).sum()), "tasks": {},
           "teacher_pool": str(lab_path), "human_gold_available": False,
           "note": "Teacher-v2 labels are model-generated (Qwen3-VL-8B); agreement/consistency metrics are NOT human accuracy."}
    factories = {"LogisticRegression": lambda: LogisticRegression(C=0.5, max_iter=3000, class_weight="balanced"),
                 "DecisionTree": lambda: DecisionTreeClassifier(max_depth=5, class_weight="balanced", random_state=0),
                 "GBDT": lambda: GradientBoostingClassifier(n_estimators=100, max_depth=2, learning_rate=0.05, random_state=0),
                 "MLP": lambda: MLPClassifier(hidden_layer_sizes=(48,), alpha=1e-2, max_iter=1000, random_state=0)}
    for task, y in tasks.items():
        rule = (rule_reaction if task == "reaction_non_silent" else rule_remember)
        pred_rule = np.array([rule(r["text"]) for r in valid], dtype=int)
        t = {"rule_agreement_with_teacher_macro_f1": round(float(f1_score(y, pred_rule, average="macro", zero_division=0)), 4),
             "rule_positive_rate": round(float(pred_rule.mean()), 4), "teacher_positive_rate": round(float(y.mean()), 4),
             "rule_accuracy": round(float(accuracy_score(y, pred_rule)), 4), "models": {}}
        for name, factory in factories.items():
            f1s_rand = []; f1s_group = []
            for seed in (42, 101):
                for tr, te in StratifiedKFold(5, shuffle=True, random_state=seed).split(X, y):
                    m = factory(); m.fit(X[tr], y[tr]); f1s_rand.append(f1_score(y[te], m.predict(X[te]), average="macro", zero_division=0))
            for tr, te in GroupKFold(n_splits=5).split(X, y, genre):
                if len(set(y[tr])) < 2: continue
                m = factory(); m.fit(X[tr], y[tr]); f1s_group.append(f1_score(y[te], m.predict(X[te]), average="macro", zero_division=0))
            res = {"randomcv_macro_f1": round(float(np.mean(f1s_rand)), 4), "randomcv_std": round(float(np.std(f1s_rand)), 4),
                   "source_grouped_cv_macro_f1": round(float(np.mean(f1s_group)), 4), "source_grouped_std": round(float(np.std(f1s_group)), 4)}
            # old<->new transfer
            for label, tr, te in [("old_to_new", is_old, ~is_old), ("new_to_old", ~is_old, is_old)]:
                m = factory(); m.fit(X[tr], y[tr]); p = m.predict(X[te])
                res[f"{label}_macro_f1"] = round(float(f1_score(y[te], p, average="macro", zero_division=0)), 4)
                res[f"{label}_acc"] = round(float(np.mean(p == y[te])), 4)
            # leave-one-genre-out on new186 (per-genre macro F1 mean and min)
            new_idx = np.where(~is_old)[0]; gs = genre[new_idx]; lgo = []
            for g in sorted(set(gs)):
                te_mask = np.zeros(len(valid), dtype=bool); te_mask[new_idx[gs == g]] = True
                if len(set(y[~te_mask])) < 2 or len(set(y[te_mask])) < 2: continue
                m = factory(); m.fit(X[~te_mask], y[~te_mask]); lgo.append(float(f1_score(y[te_mask], m.predict(X[te_mask]), average="macro", zero_division=0)))
            res["leave_one_genre_out_mean"] = round(float(np.mean(lgo)), 4) if lgo else None
            res["leave_one_genre_out_min"] = round(float(np.min(lgo)), 4) if lgo else None
            m_full = factory(); m_full.fit(X, y)
            res["full_param_bytes_estimate"] = int(round(len(m_full.get_params()) * 0 + (np.array(m_full.coef_).nbytes if name == "LogisticRegression" else len(pickle_len(m_full)))))
            t["models"][name] = res
            print(task, name, {k: v for k, v in res.items() if not k.startswith("leave")}, flush=True)
        # export linear weights (float + int8 quantized)
        from sklearn.linear_model import LogisticRegression as LR
        lr = LR(C=0.5, max_iter=3000, class_weight="balanced").fit(X, y)
        coef = lr.coef_[0].astype(np.float64); intercept = float(lr.intercept_[0])
        export = {"task": task, "model": "LogisticRegression_stage4_v2features", "feature_dim": int(X.shape[1]), "hash_dim": HASH_DIM,
                  "cue_words": CUE_WORDS, "feature_spec": "char unigram+bigram+trigram hashed(512) + 14 hand + cue counts; see run_distill_stage4.py",
                  "coef": [round(float(v), 6) for v in coef], "intercept": round(intercept, 6)}
        blob = json.dumps(export, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
        (RESULTS / f"stage4_{task}_linear_weights.json").write_bytes(blob)
        # INT8 quantized
        m = float(np.max(np.abs(coef))) or 1.0; sc = m / 127.0; q = np.clip(np.round(coef / sc), -127, 127).astype(np.int8)
        z = (X @ (q.astype(np.float64) * sc) + intercept); predq = (z >= 0).astype(int)
        # evaluate INT8 on random folds properly for comparison
        int8_f1 = []
        for seed in (42, 101):
            for tr, te in StratifiedKFold(5, shuffle=True, random_state=seed).split(X, y):
                mfit = LR(C=0.5, max_iter=3000, class_weight="balanced").fit(X[tr], y[tr])
                c = mfit.coef_[0]; b = float(mfit.intercept_[0]); mm = float(np.max(np.abs(c))) or 1.0; s = mm / 127.0
                qq = np.clip(np.round(c / s), -127, 127).astype(np.int8)
                int8_f1.append(f1_score(y[te], ((X[te] @ (qq.astype(np.float64) * s) + b) >= 0).astype(int), average="macro", zero_division=0))
        t["models"]["LogisticRegression"]["json_bytes"] = len(blob)
        t["models"]["LogisticRegression"]["int8_macro_f1"] = round(float(np.mean(int8_f1)), 4)
        t["models"]["LogisticRegression"]["int8_size_bytes"] = int(q.nbytes + 8 + 32)
        out["tasks"][task] = t
    (RESULTS / "stage4_distill_eval.json").write_text(json.dumps(out, ensure_ascii=False, indent=2), encoding="utf-8")
    print("saved")


def pickle_len(obj):
    import pickle
    return pickle.dumps(obj)


if __name__ == "__main__":
    main()
