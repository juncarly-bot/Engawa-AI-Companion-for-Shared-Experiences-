#!/usr/bin/env python3
"""Offline comparison: synthetic oracle vs decision tree vs rule list vs distilled MLP.

All model fitting is CPU-only NumPy and uses only the original train/validation
splits. The independent evaluation set is evaluated once after fitting/tuning.
"""
from __future__ import annotations

import json
import pathlib
import sys
import time
from typing import Dict, List, Optional, Tuple

import numpy as np

EVAL_DIR = pathlib.Path(__file__).resolve().parent
if str(EVAL_DIR) not in sys.path:
    sys.path.insert(0, str(EVAL_DIR))

import eval_common as ec  # noqa: E402
import independent_data as ind  # noqa: E402

REPORT_PATH = EVAL_DIR / "comparison_report.json"


# ---------------------------------------------------------------------------
# Simple linear student (same hyper-parameters as distill.py's DistilledLinear)
# ---------------------------------------------------------------------------
class DistilledLinear:
    def __init__(self, in_dim=22, out_dim=3):
        self.W = np.zeros((in_dim, out_dim), dtype=np.float64)
        self.b = np.zeros(out_dim, dtype=np.float64)

    def fit(self, X_train, P_teacher, epochs=120, lr=0.08, wd=1e-3):
        n = len(X_train)
        for _ in range(epochs):
            p = ec.softmax(X_train @ self.W + self.b)
            dz = (p - P_teacher) / n
            self.W -= lr * (X_train.T @ dz + wd * self.W)
            self.b -= lr * np.sum(dz, axis=0)
        return self

    def predict_probs(self, X):
        return ec.softmax(X @ self.W + self.b)

    @property
    def param_count(self):
        return int(self.W.size + self.b.size)


# ---------------------------------------------------------------------------
# CART decision tree (Gini), pure NumPy, axis-aligned threshold splits
# ---------------------------------------------------------------------------
class _Leaf:
    __slots__ = ("probs", "pred")

    def __init__(self, probs: np.ndarray):
        self.probs = probs
        self.pred = int(np.argmax(probs))


class _Split:
    __slots__ = ("feature", "threshold", "left", "right")

    def __init__(self, feature: int, threshold: float, left, right):
        self.feature = feature
        self.threshold = threshold
        self.left = left
        self.right = right


def _gini_from_counts(counts: np.ndarray) -> float:
    n = float(counts.sum())
    if n <= 0:
        return 0.0
    p = counts / n
    return 1.0 - float(np.sum(p * p))


class DecisionTree:
    def __init__(self, max_depth: Optional[int] = None, min_samples_leaf: int = 10, min_gain: float = 1e-5):
        self.max_depth = max_depth
        self.min_samples_leaf = min_samples_leaf
        self.min_gain = min_gain
        self.root = None
        self.n_leaves = 0
        self.n_nodes = 0

    def fit(self, X: np.ndarray, y: np.ndarray):
        X = np.asarray(X, dtype=np.float64)
        y = np.asarray(y, dtype=np.int64)
        self.root = self._build(X, y, 0)
        self._count_nodes(self.root)
        return self

    def _leaf_probs(self, y: np.ndarray) -> np.ndarray:
        counts = np.bincount(y, minlength=3).astype(np.float64)
        return counts / max(1.0, counts.sum())

    def _build(self, X: np.ndarray, y: np.ndarray, depth: int):
        counts = np.bincount(y, minlength=3)
        n = len(y)
        if (
            depth >= (self.max_depth if self.max_depth is not None else 999)
            or n < 2 * self.min_samples_leaf
            or np.count_nonzero(counts) <= 1
        ):
            return _Leaf(self._leaf_probs(y))

        parent_gini = _gini_from_counts(counts)
        best_gain = 0.0
        best_feat = -1
        best_thr = 0.0
        for feat in range(X.shape[1]):
            col = X[:, feat]
            order = np.argsort(col, kind="mergesort")
            vals = col[order]
            ys = y[order]
            # Only split between distinct values
            diff = vals[:-1] != vals[1:]
            if not np.any(diff):
                continue
            onehot = np.zeros((n, 3), dtype=np.int64)
            onehot[np.arange(n), ys] = 1
            cum = np.cumsum(onehot, axis=0)[:-1]  # count left for split after i
            left_counts = cum
            right_counts = counts[None, :] - cum
            n_left = np.arange(1, n)[:, None].astype(np.float64)
            n_right = n - n_left
            valid = diff & (left_counts.sum(axis=1) >= self.min_samples_leaf) & (
                right_counts.sum(axis=1) >= self.min_samples_leaf
            )
            if not np.any(valid):
                continue
            pl = left_counts.astype(np.float64) / np.maximum(1.0, n_left)
            pr = right_counts.astype(np.float64) / np.maximum(1.0, n_right)
            gini_l = 1.0 - np.sum(pl * pl, axis=1)
            gini_r = 1.0 - np.sum(pr * pr, axis=1)
            weighted = (n_left[:, 0] * gini_l + n_right[:, 0] * gini_r) / n
            weighted = np.where(valid, weighted, np.inf)
            idx = int(np.argmin(weighted))
            gain = parent_gini - float(weighted[idx])
            if gain > best_gain:
                best_gain = gain
                best_feat = feat
                # midpoint threshold between vals[idx] and vals[idx+1]
                best_thr = float((vals[idx] + vals[idx + 1]) * 0.5)

        if best_feat < 0 or best_gain < self.min_gain:
            return _Leaf(self._leaf_probs(y))
        mask = X[:, best_feat] <= best_thr
        left = self._build(X[mask], y[mask], depth + 1)
        right = self._build(X[~mask], y[~mask], depth + 1)
        return _Split(best_feat, best_thr, left, right)

    def _count_nodes(self, node):
        self.n_nodes += 1
        if isinstance(node, _Leaf):
            self.n_leaves += 1
        else:
            self._count_nodes(node.left)
            self._count_nodes(node.right)

    def predict_proba(self, X: np.ndarray) -> np.ndarray:
        X = np.asarray(X, dtype=np.float64)
        out = np.zeros((len(X), 3), dtype=np.float64)
        self._fill(self.root, X, np.arange(len(X)), out)
        return out

    def _fill(self, node, X, idx, out):
        if len(idx) == 0:
            return
        if isinstance(node, _Leaf):
            out[idx] = node.probs
            return
        mask = X[idx, node.feature] <= node.threshold
        self._fill(node.left, X, idx[mask], out)
        self._fill(node.right, X, idx[~mask], out)

    def predict(self, X):
        return np.argmax(self.predict_proba(X), axis=1)

    def tree_params(self) -> dict:
        # Expose tree shape without dumping every threshold (JSON stays compact).
        return {"max_depth": self.max_depth, "min_samples_leaf": self.min_samples_leaf,
                "nodes": self.n_nodes, "leaves": self.n_leaves}


# ---------------------------------------------------------------------------
# Compact threshold decision-list (rule-based baseline), pure NumPy
# ---------------------------------------------------------------------------
class ThresholdRuleList:
    """Learned ordered rule list: conjunctions of 1-2 threshold predicates -> class.

    Predicates are f_j >= threshold (thresholds chosen from training quantiles).
    Each rule's probability vector is the Laplace-smoothed class distribution of
    the training rows that reached the rule at induction time.
    """

    def __init__(self, max_rules=16, min_support=25, target_precision=0.9,
                 max_conditions=2, n_quantiles=15, penalty=1.0):
        self.max_rules = max_rules
        self.min_support = min_support
        self.target_precision = target_precision
        self.max_conditions = max_conditions
        self.n_quantiles = n_quantiles
        self.penalty = penalty
        self.thresholds = []  # per feature list of thresholds
        self.rules = []  # list of dict(conds=[(feat,thr)], cls=int, probs=np.array, support, precision)
        self.default_class = ec.IGNORE
        self.default_probs = np.array([1 / 3, 1 / 3, 1 / 3])

    def _fit_thresholds(self, X):
        qs = np.linspace(0.05, 0.95, self.n_quantiles)
        self.thresholds = [np.unique(np.quantile(X[:, j], qs)) for j in range(X.shape[1])]
        cols = []
        meta = []
        for j, ths in enumerate(self.thresholds):
            for t in ths:
                tt = round(float(t), 12)
                cols.append((j, tt))
                meta.append((j, tt))
        self._pred_meta = meta
        return np.stack([X[:, j] >= t for j, t in meta], axis=1)  # (N, P) bool

    def _pred_col(self, feat, thr):
        return self._key_to_col[(feat, round(float(thr), 12))]

    def rule_mask(self, P: np.ndarray, conds) -> np.ndarray:
        mask = np.ones(len(P), dtype=bool)
        for feat, thr in conds:
            mask &= P[:, self._pred_col(feat, thr)]
        return mask

    def fit(self, X: np.ndarray, y: np.ndarray):
        self._P_train = self._fit_thresholds(X)
        self._key_to_col = {k: i for i, k in enumerate(self._pred_meta)}
        rules = []
        uncovered = np.ones(len(y), dtype=bool)
        for target in (ec.SPEAK, ec.SILENT_EMBODIED):
            # _induct expects self.rule_mask_from_P; use local implementation below
            new_rules, _ = self._induce_class(self._P_train, y, target, uncovered)
            rules.extend(new_rules)
            for r in new_rules:
                m = self._rule_mask_train(self._P_train, r["conds"])
                uncovered &= ~m
        self.rules = rules
        counts = np.bincount(y[uncovered], minlength=3).astype(np.float64)
        if counts.sum() == 0:
            counts = np.bincount(y, minlength=3).astype(np.float64)
        self.default_probs = (counts + 1.0) / (counts.sum() + 3.0)
        self.default_class = int(np.argmax(self.default_probs))
        return self

    def _rule_mask_train(self, P, conds):
        mask = np.ones(len(P), dtype=bool)
        for feat, thr in conds:
            mask &= P[:, self._pred_col(feat, thr)]
        return mask

    def _induce_class(self, P, y, target, uncovered_init):
        """Greedy beam search for rules with up to max_conditions predicates."""
        uncovered = uncovered_init.copy()
        pos_all = (y == target)
        neg_all = ~pos_all
        local_rules = []
        for _ in range(self.max_rules):
            if int(np.sum(uncovered & pos_all)) < self.min_support:
                break
            P_eff = P & uncovered[:, None]
            pos_c = P_eff.T @ pos_all.astype(np.int64)
            wrong_c = P_eff.T @ neg_all.astype(np.int64)
            support_c = pos_c + wrong_c
            valid_c = support_c >= self.min_support
            score_c = np.where(valid_c, pos_c - self.penalty * wrong_c, -10**18)
            # Consider every first predicate; for each, grow greedily to up to max_conditions.
            order = np.argsort(-score_c)[:max(12, min(len(score_c), 20))]
            best = None
            for p in order:
                if score_c[p] <= -10**17:
                    continue
                cond_idx = [int(p)]
                cur_mask = P[:, p] & uncovered
                pos = int(pos_c[p])
                wrong = int(wrong_c[p])
                # Evaluate this candidate at every depth (1..max_conditions).
                for depth in range(1, self.max_conditions + 1):
                    prec = pos / max(1, pos + wrong)
                    score = pos - self.penalty * wrong
                    if prec >= self.target_precision:
                        cand = {
                            "conds": [self._pred_meta[i] for i in cond_idx],
                            "cls": target,
                            "pos": pos,
                            "wrong": wrong,
                            "support": pos + wrong,
                            "precision": prec,
                            "score": float(score),
                        }
                        if best is None or (cand["score"], cand["support"]) > (best["score"], best["support"]):
                            best = cand
                        break  # enough precision; stop adding conditions
                    if depth == self.max_conditions:
                        break
                    pcov = P[cur_mask]
                    if len(pcov) < self.min_support:
                        break
                    ycov = y[cur_mask]
                    pv = (ycov == target).astype(np.int64)
                    wv = (ycov != target).astype(np.int64)
                    pos_q = pcov.T @ pv
                    wrong_q = pcov.T @ wv
                    support_q = pos_q + wrong_q
                    valid_q = support_q >= self.min_support
                    score_q = np.where(valid_q, pos_q - self.penalty * wrong_q, -10**18)
                    q = int(np.argmax(score_q))
                    if score_q[q] <= -10**17:
                        break
                    cond_idx.append(q)
                    cur_mask = cur_mask & P[:, q]
                    pos = int(pos_q[q])
                    wrong = int(wrong_q[q])
            if best is None:
                break
            cover = self._rule_mask_train(P, best["conds"]) & uncovered
            if int(cover.sum()) < self.min_support:
                break
            counts = np.bincount(y[cover], minlength=3).astype(np.float64)
            best["probs"] = (counts + 1.0) / (counts.sum() + 3.0)
            best["covered_n"] = int(cover.sum())
            local_rules.append(best)
            uncovered &= ~cover
        return local_rules, uncovered

    def _pred_matrix(self, X):
        return np.stack([X[:, j] >= t for j, t in self._pred_meta], axis=1)

    def predict_proba(self, X):
        P = self._pred_matrix(np.asarray(X, dtype=np.float64))
        n = len(X)
        out = np.tile(self.default_probs, (n, 1))
        remaining = np.ones(n, dtype=bool)
        for r in self.rules:
            m = self._rule_mask_train(P, r["conds"]) & remaining
            if np.any(m):
                out[m] = r["probs"]
                remaining &= ~m
        return out

    def predict(self, X):
        return np.argmax(self.predict_proba(X), axis=1)

    def describe(self) -> dict:
        rules = []
        for r in self.rules:
            rules.append({
                "class": ec.LABELS[r["cls"]],
                "conditions": [
                    {"feature": ec.FEATURE_NAMES[j], "operator": ">=", "threshold": round(t, 6)}
                    for j, t in r["conds"]
                ],
                "training_precision": round(r["precision"], 4),
                "training_support": r["support"],
            })
        return {
            "params": {
                "max_rules": self.max_rules,
                "min_support": self.min_support,
                "target_precision": self.target_precision,
                "max_conditions": self.max_conditions,
                "penalty": self.penalty,
                "n_threshold_predicates": len(self._pred_meta),
            },
            "n_rules": len(self.rules),
            "default_class": ec.LABELS[self.default_class],
            "rules": rules,
        }


# ---------------------------------------------------------------------------
# Evaluation orchestration
# ---------------------------------------------------------------------------
def opportunity_metrics(y_true, y_pred, important_mask, X, labels_info=None):
    n_imp = int(np.sum(important_mask))
    if n_imp == 0:
        return {"important_n": 0}
    missed = int(np.sum(important_mask & (y_pred != ec.SPEAK)))
    return {
        "important_n": n_imp,
        "missed_important": missed,
        "missed_rate": round(missed / n_imp, 4),
        "important_speak_recall": round(1.0 - missed / n_imp, 4),
    }


def eval_model_on_split(name, pred, probs, X, y, extra_tags=None, important_mask=None):
    m = ec.compute_metrics(y, pred, probs=probs, X=X, tags=extra_tags)
    m["speak_count"] = int(np.sum(pred == ec.SPEAK))
    if important_mask is not None:
        m["opportunity"] = opportunity_metrics(y, pred, important_mask, X)
    return m


def main():
    t_all = time.time()
    data = ec.original_data()
    X_tr, P_tr, y_tr = data["train"]["X"], data["train"]["P"], data["train"]["y"]
    X_val, y_val = data["val"]["X"], data["val"]["y"]
    print("Data:", {k: len(v["y"]) for k, v in data.items()})

    # Independent data (authored labels; never used for training/tuning)
    X_ind, y_ind, rows_ind = ind.load_csv()
    tags_ind = [r["category"] for r in rows_ind]
    important_ind = np.array([int(r["important_opportunity"]) == 1 for r in rows_ind], dtype=bool)

    # --- Distilled MLP (fixed weights from distill.py) ---
    mlp_arrays = ec.load_mlp_arrays()
    mlp_probs_test = ec.mlp_probs(X_ind, mlp_arrays)

    # --- Linear student (re-fit deterministically as in distill.py) ---
    lin = DistilledLinear()
    lin.fit(X_tr, P_tr)
    lin_val_f1 = ec.compute_metrics(y_val, np.argmax(lin.predict_probs(X_val), axis=1))["macro_f1"]
    print("linear val macro_f1", lin_val_f1)
    lin.params = {"param_count": lin.param_count}

    # --- Decision tree: tune on validation (grid) ---
    tree_grid = []
    best_tree = None
    best_tree_cfg = None
    best_tree_f1 = -1.0
    t0 = time.time()
    for max_depth in (3, 5, 7, 9):
        for min_leaf in (10, 20, 40):
            dt = DecisionTree(max_depth=max_depth, min_samples_leaf=min_leaf)
            dt.fit(X_tr, y_tr)
            val_pred = dt.predict(X_val)
            m = ec.compute_metrics(y_val, val_pred)
            cfg = {"max_depth": max_depth, "min_samples_leaf": min_leaf}
            entry = {"config": cfg, "val_macro_f1": m["macro_f1"], "val_accuracy": m["accuracy"],
                     "nodes": dt.n_nodes, "leaves": dt.n_leaves}
            tree_grid.append(entry)
            print("tree", cfg, "val_f1", m["macro_f1"], "leaves", dt.n_leaves)
            if m["macro_f1"] > best_tree_f1:
                best_tree_f1 = m["macro_f1"]
                best_tree = dt
                best_tree_cfg = cfg
    tree_time = time.time() - t0

    # --- Rule-list baseline: tune on validation (grid) ---
    rule_grid = []
    best_rule = None
    best_rule_cfg = None
    best_rule_f1 = -1.0
    t0 = time.time()
    for max_rules in (8, 12, 16):
        for target_prec in (0.65, 0.75, 0.85, 0.92):
            rl = ThresholdRuleList(max_rules=max_rules, min_support=25,
                                   target_precision=target_prec, max_conditions=3,
                                   n_quantiles=25, penalty=1.0)
            rl.fit(X_tr, y_tr)
            val_pred = rl.predict(X_val)
            m = ec.compute_metrics(y_val, val_pred)
            cfg = {"max_rules": max_rules, "target_precision": target_prec}
            entry = {"config": cfg, "val_macro_f1": m["macro_f1"], "val_accuracy": m["accuracy"],
                     "n_rules": len(rl.rules)}
            rule_grid.append(entry)
            print("rule", cfg, "val_f1", m["macro_f1"], "rules", len(rl.rules))
            if m["macro_f1"] > best_rule_f1:
                best_rule_f1 = m["macro_f1"]
                best_rule = rl
                best_rule_cfg = cfg
    rule_time = time.time() - t0

    # --- Build predictions for all models on every split ---
    def model_predictions(X):
        mlp_raw_p = ec.mlp_probs(X)
        mlp_raw = np.argmax(mlp_raw_p, axis=1)
        mlp_guarded, mlp_guarded_p = ec.apply_safety_guard(X, mlp_raw_p)
        return {
            "synthetic_oracle": (ec.oracle_predict(X), None),
            "legacy_heuristic": (ec.legacy_predict(X), None),
            "distilled_linear_69p": (np.argmax(lin.predict_probs(X), axis=1), lin.predict_probs(X)),
            "decision_tree_cart": (best_tree.predict(X), best_tree.predict_proba(X)),
            "threshold_rule_list": (best_rule.predict(X), best_rule.predict_proba(X)),
            "distilled_mlp_627p_raw": (mlp_raw, mlp_raw_p),
            "distilled_mlp_627p_guarded": (mlp_guarded, mlp_guarded_p),
        }

    splits = {}
    # Original splits (same-generator, oracle-labelled)
    for split_name in ("test_clean", "test_audio_dropout", "test_adversarial_edge"):
        d = data[split_name]
        Xs, ys = d["X"], d["y"]
        reasons = d.get("reasons", [])
        important = np.array(
            [(ys[i] == ec.SPEAK and reasons[i] in ec.IMPORTANT_REASONS) for i in range(len(ys))],
            dtype=bool,
        ) if reasons else None
        tags = d.get("tags")
        preds = model_predictions(Xs)
        split_res = {
            "n": int(len(ys)),
            "label_counts": {ec.LABELS[c]: int(np.sum(ys == c)) for c in range(3)},
            "important_n": int(np.sum(important)) if important is not None else None,
            "models": {},
        }
        for mname, (pred, probs) in preds.items():
            split_res["models"][mname] = eval_model_on_split(mname, pred, probs, Xs, ys, extra_tags=tags,
                                                             important_mask=important)
        splits[split_name] = split_res

    # Independent authored data
    preds_ind = model_predictions(X_ind)
    split_res = {
        "n": int(len(y_ind)),
        "label_counts": {ec.LABELS[c]: int(np.sum(y_ind == c)) for c in range(3)},
        "important_n": int(np.sum(important_ind)),
        "models": {},
    }
    for mname, (pred, probs) in preds_ind.items():
        split_res["models"][mname] = eval_model_on_split(mname, pred, probs, X_ind, y_ind,
                                                         extra_tags=tags_ind,
                                                         important_mask=important_ind)
    splits["independent_authored"] = split_res

    # Independent per-category summary for all models
    categories = sorted(set(tags_ind))
    per_category = {}
    for cat in categories:
        idx = np.array([i for i, t in enumerate(tags_ind) if t == cat], dtype=np.int64)
        yc = y_ind[idx]
        impc = important_ind[idx]
        per_category[cat] = {"n": int(len(idx)), "important_n": int(np.sum(impc)), "models": {}}
        for mname, (pred, probs) in preds_ind.items():
            pc = pred[idx]
            m = ec.compute_metrics(yc, pc, probs=None if probs is None else probs[idx], X=X_ind[idx])
            m["speak_count"] = int(np.sum(pc == ec.SPEAK))
            if np.any(impc):
                m["opportunity"] = opportunity_metrics(yc, pc, impc, X_ind[idx])
            per_category[cat]["models"][mname] = m

    # Guard breakdown for MLP raw vs guarded
    guard_stats = {}
    for split_name, d in data.items():
        if "X" not in d:
            continue
        Xs, ys = d["X"], d["y"]
        raw_p = ec.mlp_probs(Xs)
        raw_pred = np.argmax(raw_p, axis=1)
        guarded, _ = ec.apply_safety_guard(Xs, raw_p)
        changed = int(np.sum(raw_pred != guarded))
        guard_stats[split_name] = {"raw_pred_changed_by_guard": changed}
    Xs, ys = X_ind, y_ind
    raw_p = ec.mlp_probs(Xs)
    raw_pred = np.argmax(raw_p, axis=1)
    guarded, _ = ec.apply_safety_guard(Xs, raw_p)
    guard_stats["independent_authored"] = {"raw_pred_changed_by_guard": int(np.sum(raw_pred != guarded))}
    # Stress the deterministic guard on a large OOD random feature cube (fixed seed).
    rng_guard = np.random.default_rng(123)
    X_rand = rng_guard.random((200000, 22))
    raw_probs_rand = ec.mlp_probs(X_rand)
    raw_pred_rand = np.argmax(raw_probs_rand, axis=1)
    guarded_rand, _ = ec.apply_safety_guard(X_rand, raw_probs_rand)
    unsafe_rand = (X_rand[:, 12] > 0.5) | (X_rand[:, 20] > 0.5) | (X_rand[:, 21] < 0.15)
    guard_stress = {
        "seed": 123,
        "n_random_uniform_features": 200000,
        "raw_unsafe_speak": int(np.sum(raw_pred_rand[unsafe_rand] == ec.SPEAK)),
        "raw_unsafe_rows": int(np.sum(unsafe_rand)),
        "guard_changed_predictions": int(np.sum(raw_pred_rand != guarded_rand)),
        "after_guard_unsafe_speak": int(np.sum(guarded_rand[unsafe_rand] == ec.SPEAK)),
    }

    report = {
        "schema": "engawa-spontaneous-gate-comparison-v1",
        "note": "CPU-only synthetic/offline evaluation; no paid API/GPU; independent set is authored synthetic, not real-device data.",
        "baseline_config": {
            "distilled_linear_val_macro_f1": lin_val_f1,
            "decision_tree_cfg": best_tree_cfg,
            "decision_tree_val_macro_f1": best_tree_f1,
            "decision_tree_grid_n": len(tree_grid),
            "decision_tree_tuning_seconds": round(tree_time, 2),
            "rule_list_cfg": best_rule_cfg,
            "rule_list_val_macro_f1": best_rule_f1,
            "rule_list_grid_n": len(rule_grid),
            "rule_list_tuning_seconds": round(rule_time, 2),
        },
        "model_metadata": {
            "synthetic_oracle": {
                "kind": "label generator analytic policy (22 features, piecewise-linear + softmax)",
                "note": "uses the exact training label function; 100% on its own labels is circular; not a learned model",
            },
            "legacy_heuristic": {"kind": "rule-based existing CompanionPolicy.gate approximation (no learned params)"},
            "distilled_linear_69p": {"kind": "linear softmax", "params": lin.param_count},
            "decision_tree_cart": {"kind": "CART Gini axis-aligned tree", **best_tree.tree_params(),
                                    "note": "leaves store raw training class frequencies"},
            "threshold_rule_list": {"kind": "ordered 1-2 predicate threshold rules, default IGNORE",
                                    **best_rule.describe()},
            "distilled_mlp_627p_raw": {"kind": "MLP 22->24 ReLU->3 + temperature",
                                        "params": 627, "weight_bytes_fp32": 2508},
            "distilled_mlp_627p_guarded": {"kind": "MLP + deterministic safety guard",
                                            "params": 627, "weight_bytes_fp32": 2508},
        },
        "decision_tree_grid": tree_grid,
        "rule_list_grid": rule_grid,
        "guard_stats": guard_stats,
        "guard_stress_random": guard_stress,
        "splits": splits,
        "independent_per_category": per_category,
        "runtime_seconds": round(time.time() - t_all, 2),
    }
    REPORT_PATH.write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(f"Wrote {REPORT_PATH} in {report['runtime_seconds']}s")
    for split_name, s in splits.items():
        print(f"\n[{split_name}] n={s['n']} important={s.get('important_n')}")
        for mname, m in s["models"].items():
            opp = m.get("opportunity", {})
            print(f"  {mname:28s} acc={m['accuracy']:.4f} f1={m['macro_f1']:.4f} "
                  f"ece={str(m['ece']):6s} speak={m['speak_count']:4d} "
                  f"missedImp={opp.get('missed_rate', None)}")


if __name__ == "__main__":
    main()
