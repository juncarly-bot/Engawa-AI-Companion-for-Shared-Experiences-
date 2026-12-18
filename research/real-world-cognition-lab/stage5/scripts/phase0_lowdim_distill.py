"""Stage-5 Phase 0: p>>n overfitting hypothesis test for Stage-4 distillation.
Source-independent low-dimensional (30-d) structural/temporal features + strong L2 only.
Evaluates random 5-fold, source-grouped CV, old<->new, leave-one-genre-out on Stage-3 teacher-v2
500 labels (unchanged; still NO human gold; expansion remains stopped)."""
from __future__ import annotations
import json, math, re, sys, unicodedata
from collections import Counter
from pathlib import Path
import numpy as np
from sklearn.linear_model import LogisticRegression
from sklearn.metrics import f1_score
from sklearn.model_selection import StratifiedKFold, GroupKFold
from sklearn.preprocessing import StandardScaler
from sklearn.pipeline import make_pipeline

HERE = Path(__file__).resolve().parent
STAGE5 = HERE.parents[0]
STAGE4 = STAGE5.parents[0] / "stage4"
STAGE3 = STAGE5.parents[1] / "continuous-cognition-lab" / "stage3"
RESULTS = STAGE5 / "results"; RESULTS.mkdir(exist_ok=True)


def feat30(text, kind="text", pos=0):
    raw = text or ""
    t = re.sub(r"\s+", "", unicodedata.normalize("NFKC", raw))
    chars = list(t); n = max(1, len(chars))
    sents = [s for s in re.split(r"[。！？!?\.]+", raw) if s.strip()]
    n_sent = max(1, len(sents))
    def cnt(pattern): return len(re.findall(pattern, raw))
    kanji = cnt(r"[一-龥]"); kata = cnt(r"[ァ-ヶー]"); hira = cnt(r"[ぁ-ん]"); latin = cnt(r"[A-Za-z]")
    digits = cnt(r"[0-9０-９]"); kannum = cnt(r"[一二三四五六七八九十百千万億零〇]+")
    return [min(len(t), 600) / 600.0, math.log1p(len(t)) / 7.0, min(n_sent, 20) / 20.0,
            len(t) / n_sent / 100.0, cnt("、") / n, cnt("[。．.]") / n, cnt("[！!]") / n, cnt("[？?]") / n,
            cnt("[「『]") / n, cnt("[」』]") / n, cnt("[（(]") / n, cnt("[…]{1,}") / n, cnt("【") / n,
            min(digits, 10) / 10.0, min(kannum, 10) / 10.0, digits + kannum > 0,
            kanji / n, kata / n, hira / n, latin / n, min(kata, 30) / 30.0, min(kanji, 60) / 60.0,
            1.0 if kind == "visual" else 0.0, 1.0 if kind in ("audio", "audio_observation") else 0.0,
            1.0 if raw.startswith("【") else 0.0, 1.0 if raw.startswith("目標") else 0.0,
            min(pos, 500) / 500.0, float(len(set(chars))) / n, 1.0 if "\n" in raw else 0.0]


def main():
    lab_path = STAGE3 / "gpu" / "outputs" / "stage3_teacher_labels_v2.jsonl"
    rows = [json.loads(l) for l in lab_path.read_text(encoding="utf-8").splitlines() if l.strip()]
    valid = [r for r in rows if r.get("valid_json")]
    X = np.array([feat30(r["text"], r.get("kind") or "text", i) for i, r in enumerate(valid)], dtype=np.float64)
    is_old = np.array([str(r.get("source", "")).startswith("stage2") for r in valid])
    genre = np.array([str(r.get("source", "")).replace("stage3_dev_synthetic_", "") if not str(r.get("source", "")).startswith("stage2") else "old" for r in valid])
    tasks = {"reaction_non_silent": np.array([0 if r.get("reaction") in ("silent", "abstain") else 1 for r in valid], dtype=int),
             "remember_true": np.array([1 if r.get("remember") else 0 for r in valid], dtype=int)}
    out = {"n": len(valid), "feature_dim": int(X.shape[1]), "p_over_n": round(X.shape[1] / len(valid), 4),
           "features": "30 structural/temporal features (length, sentence density, punctuation density, char-type ratios, kind/position); no sentiment/lexicon words",
           "note": "Teacher labels are model-generated; not human gold. Data expansion remains stopped.",
           "tasks": {}}
    s4 = json.loads((STAGE4 / "results" / "stage4_distill_eval.json").read_text(encoding="utf-8"))
    for task, y in tasks.items():
        t = {"models": {}}
        for C in [0.01, 0.03, 0.1, 0.3, 1.0]:
            def factory(C=C): return make_pipeline(StandardScaler(), LogisticRegression(C=C, max_iter=3000, class_weight="balanced"))
            rand = []; group = []; loro = []
            for seed in (42, 101):
                for tr, te in StratifiedKFold(5, shuffle=True, random_state=seed).split(X, y):
                    m = factory(); m.fit(X[tr], y[tr]); rand.append(f1_score(y[te], m.predict(X[te]), average="macro", zero_division=0))
            for tr, te in GroupKFold(n_splits=5).split(X, y, genre):
                if len(set(y[tr])) < 2: continue
                m = factory(); m.fit(X[tr], y[tr]); group.append(f1_score(y[te], m.predict(X[te]), average="macro", zero_division=0))
            new_idx = np.where(~is_old)[0]; gs = genre[new_idx]
            for g in sorted(set(gs)):
                te = np.zeros(len(valid), dtype=bool); te[new_idx[gs == g]] = True
                if len(set(y[~te])) < 2 or len(set(y[te])) < 2: continue
                m = factory(); m.fit(X[~te], y[~te]); loro.append(f1_score(y[te], m.predict(X[te]), average="macro", zero_division=0))
            transfer = {}
            for label, tr, te in [("old_to_new", is_old, ~is_old), ("new_to_old", ~is_old, is_old)]:
                m = factory(); m.fit(X[tr], y[tr]); p = m.predict(X[te]); transfer[label] = round(float(f1_score(y[te], p, average="macro", zero_division=0)), 4)
            t["models"][f"L2_C{C}"] = {"randomcv_macro_f1": round(float(np.mean(rand)), 4), "source_grouped_cv_macro_f1": round(float(np.mean(group)), 4),
                                       "source_grouped_std": round(float(np.std(group)), 4), "old_to_new": transfer["old_to_new"], "new_to_old": transfer["new_to_old"],
                                       "leave_one_genre_out_mean": round(float(np.mean(loro)), 4), "leave_one_genre_out_min": round(float(np.min(loro)), 4)}
            print(task, f"C={C}", t["models"][f"L2_C{C}"], flush=True)
        best_group = max(t["models"].items(), key=lambda kv: kv[1]["source_grouped_cv_macro_f1"])
        t["best_by_source_grouped"] = best_group[0]
        t["best_source_grouped_macro_f1"] = best_group[1]["source_grouped_cv_macro_f1"]
        t["stage4_578d_linear_reference"] = {k: s4["tasks"][task]["models"]["LogisticRegression"].get(k) for k in ("randomcv_macro_f1", "source_grouped_cv_macro_f1", "old_to_new_macro_f1", "new_to_old_macro_f1")} if task in s4["tasks"] else None
        t["stage4_best_source_grouped_reference"] = max(v.get("source_grouped_cv_macro_f1", 0) for v in s4["tasks"][task]["models"].values())
        out["tasks"][task] = t
    max_src = max(t["best_source_grouped_macro_f1"] for t in out["tasks"].values())
    max_loro = max(t["models"][t["best_by_source_grouped"]]["leave_one_genre_out_mean"] for t in out["tasks"].values())
    out["verdict"] = {"target_independent_source_macro_f1": 0.70, "best_lowdim_source_grouped": max_src, "best_lowdim_loro": max_loro,
                      "target_met": bool(max_src >= 0.70), "weights_production_freeze": "FROZEN as auxiliary signal only; not used for production decisions / independent submission." if max_src < 0.70 else "not frozen"}
    (RESULTS / "phase0_lowdim_distill.json").write_text(json.dumps(out, ensure_ascii=False, indent=2), encoding="utf-8")
    print("VERDICT", json.dumps(out["verdict"], ensure_ascii=False))


if __name__ == "__main__":
    main()
