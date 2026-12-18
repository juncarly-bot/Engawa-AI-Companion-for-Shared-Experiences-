"""Phase 5: Lightweight structured world-model / causal hypothesis / prediction evaluation
on controlled procedural worlds with known latent rules and interventions.

Compares:
- Majority/Markov outcome baseline
- Observational correlation action selector (confounded)
- Structured hypothesis filter (actions rules + state/rule-change detection + abstention)
with and without interventions.
Metrics: next-outcome accuracy, Brier, ECE, abstention, intervention recommendation accuracy,
hypothesis identification, recovery steps after wrong predictions, rule-change adaptation.
Explicitly synthetic controlled environment (not real game footage).
"""
from __future__ import annotations
import json, math, random
from collections import defaultdict, Counter
from pathlib import Path
import numpy as np

HERE = Path(__file__).resolve().parent
STAGE3 = HERE.parents[0]
RESULTS = STAGE3 / "results"; RESULTS.mkdir(exist_ok=True)
OUTCOMES = [0, 1]  # 0=progress/positive, 1=setback/negative


def sigmoid(x): return 1 / (1 + math.exp(-max(-30, min(30, x))))


class StructuredModel:
    """Enumerates rule hypotheses h=(good_action, bad_action, rule_version). Each action a
    has deterministic tendency: good->progress, bad->setback, else noisy 50/50; observations
    update posterior; prediction error triggers rule-change hypothesis."""
    def __init__(self, n_actions=4, allow_intervention=False):
        self.A = n_actions
        self.allow_intervention = allow_intervention
        self.hyps = [(g, b) for g in range(n_actions) for b in range(n_actions) if g != b]
        self.logp = {h: 0.0 for h in self.hyps}
        self.err_window = []
        self.last_pred = None
        self.drift = False

    def posterior(self):
        m = max(self.logp.values()); ps = {h: math.exp(v - m) for h, v in self.logp.items()}
        z = sum(ps.values()); return {h: v / z for h, v in ps.items()}

    def predict(self, action, cue=0):
        # if intervention disabled, choose behavior by correlation-like cue (handled outside);
        # prediction here averages over hypotheses posterior
        ps = self.posterior()
        p_prog = 0.0
        for (g, b), p in ps.items():
            if action == g: pe = 0.9
            elif action == b: pe = 0.1
            else: pe = 0.5
            p_prog += p * pe
        self.last_pred = 0 if p_prog >= 0.5 else 1
        return p_prog

    def update(self, action, outcome, cue=0):
        # likelihood of outcome under each hypothesis, with 10% slip
        for h in list(self.hyps):
            g, b = h
            pe = 0.9 if action == g else (0.1 if action == b else 0.5)
            if outcome == 1: pe = 1 - pe
            self.logp[h] += math.log(max(1e-6, pe))
        # decay old evidence slightly (non-stationarity)
        for h in self.logp: self.logp[h] *= 0.995
        if self.last_pred is not None and (outcome != self.last_pred):
            self.err_window.append(1)
        else:
            self.err_window.append(0)
        self.err_window = self.err_window[-12:]
        if sum(self.err_window) >= 6:
            # rule change detected: temper posterior toward uniform, flag drift
            vals = list(self.logp.values()); mean = sum(vals) / len(vals)
            for h in self.logp: self.logp[h] = 0.3 * self.logp[h] + 0.7 * mean
            self.err_window = []; self.drift = True

    def choose_action(self, cue=0, explore_forced=None):
        if explore_forced is not None:
            return explore_forced
        ps = self.posterior()
        best = None; best_score = -1
        # expected progress per action under posterior
        for a in range(self.A):
            p = sum(p * (0.9 if a == g else (0.1 if a == b else 0.5)) for (g, b), p in ps.items())
            if p > best_score: best_score, best = p, a
        if self.allow_intervention and (best_score < 0.62 or random.random() < 0.15):
            # targeted intervention: try action with lowest evaluated probability or least tried
            return max(range(self.A), key=lambda a: -sum(p * (0.5 if a not in (g, b) else 0.0) for (g, b), p in ps.items()))
        return best

    def abstain(self, action):
        p = self.predict(action)
        return max(p, 1 - p) < 0.62


class CorrelationModel:
    def __init__(self, n_actions=4):
        self.A = n_actions
        self.counts = defaultdict(lambda: defaultdict(int))

    def predict(self, action, cue=0):
        c = self.counts[action]; n = sum(c.values())
        return (c[0] + 1) / (n + 2)

    def update(self, action, outcome, cue=0):
        self.counts[action][outcome] += 1

    def choose_action(self, cue=0, explore_forced=None):
        if explore_forced is not None: return explore_forced
        return max(range(self.A), key=lambda a: (self.predict(a), -a))

    def abstain(self, action):
        return False


def run_world(seed, rule_change=False, use_interventions=False, policy_kind="structured"):
    rng = random.Random(seed)
    A = 4
    good = rng.randrange(A)
    bad = rng.choice([a for a in range(A) if a != good])
    # cue correlates with good action only in observational training: cue==1 when good action chosen
    model = StructuredModel(A, allow_intervention=use_interventions) if policy_kind == "structured" else (CorrelationModel(A) if policy_kind == "correlation" else None)
    majority = 0
    maj_counts = [1, 1]
    briers = []; correct = []; abstains = []; action_ok = []; recover_steps = []
    wrong_streak = 0; rule_changed_at = 120 if rule_change else None
    for t in range(240):
        if rule_changed_at and t == rule_changed_at:
            good, bad = rng.randrange(A), rng.randrange(A)
            while bad == good: bad = rng.randrange(A)
        # context cue: confounded with action in first phase; cue predicts reward even when action differs
        cue = 1 if rng.random() < (0.65 if t < 60 else 0.3) else 0
        if policy_kind == "majority":
            action = rng.randrange(A)
            pred_p = maj_counts[0] / sum(maj_counts) if sum(maj_counts) else 0.5
            pred_out = 0 if pred_p >= 0.5 else 1
        elif policy_kind == "correlation":
            action = model.choose_action(cue)
            pred_p = model.predict(action, cue)
            pred_out = 0 if pred_p >= 0.5 else 1
        else:
            # observational-only vs intervention-enabled behavior
            if not use_interventions and t < 60:
                # imitate confounded behavior: cue-driven partial policy
                action = good if (cue == 1 and rng.random() < 0.8) else rng.randrange(A)
            else:
                forced = None
                if use_interventions and (t % 7 == 0):
                    # systematic intervention cycle for causal identification
                    forced = (t // 7) % A
                action = model.choose_action(cue, explore_forced=forced)
            pred_p = model.predict(action, cue)
            pred_out = 0 if pred_p >= 0.5 else 1
            is_abs = bool(model.abstain(action))
            abstains.append(int(is_abs))
            if is_abs:
                pred_out = None
        # outcome generation (deterministic tendency + 10% slip)
        p_prog = 0.9 if action == good else (0.1 if action == bad else 0.5)
        outcome = 0 if rng.random() < p_prog else 1
        if pred_out is not None:
            briers.append((pred_p - (1 if outcome == 0 else 0)) ** 2)
            hit = int(pred_out == outcome)
            correct.append(hit)
            if hit == 0:
                wrong_streak += 1
            else:
                if wrong_streak > 0:
                    recover_steps.append(wrong_streak)
                wrong_streak = 0
        # intervention-free action success for recommendation measurement (first 60 vs after)
        action_ok.append(int(outcome == 0))
        if policy_kind in ("majority",):
            maj_counts[outcome] += 1
        else:
            model.update(action, outcome, cue)
    # post-hoc causal identification accuracy: argmax hypothesis good/bad (only structured)
    ident = None
    if policy_kind == "structured":
        ps = model.posterior(); bh = max(ps, key=ps.get)
        ident = int(bh == (good, bad))
    return {"brier": float(np.mean(briers)) if briers else None, "accuracy": float(np.mean(correct)) if correct else None,
            "abstain_rate": float(np.mean(abstains)) if abstains else 0.0,
            "action_success": float(np.mean(action_ok)), "late_action_success": float(np.mean(action_ok[120:])) if len(action_ok) > 120 else None,
            "recovery_mean_steps": float(np.mean(recover_steps)) if recover_steps else None,
            "causal_identification": ident, "drift": bool(getattr(model, "drift", False))}


def ece(briers, confs, correct, bins=10):
    # generic ECE from confidence of predicted class and correctness
    if not correct: return 0.0
    confs = np.array(confs); correct = np.array(correct)
    e = 0.0
    for b in range(bins):
        lo, hi = b / bins, (b + 1) / bins
        m = (confs >= lo) & (confs < hi if b < bins - 1 else confs <= hi)
        if m.sum() > 0:
            e += m.mean() * abs(correct[m].mean() - confs[m].mean())
    return float(e)


def main():
    rows = []
    variants = [("majority_markov_baseline", "majority", False, False),
                ("observational_correlation", "correlation", False, False),
                ("structured_no_intervention", "structured", False, False),
                ("structured_with_intervention", "structured", False, True)]
    # rule change condition for structured_with_intervention
    for label, kind, rc, ui in variants + [("structured_intervention_rule_change", "structured", True, True)]:
        vals = [run_world(1000 + s, rule_change=rc, use_interventions=ui, policy_kind=kind) for s in range(32)]
        row = {"variant": label}
        for k in ["brier", "accuracy", "abstain_rate", "action_success", "late_action_success", "recovery_mean_steps", "causal_identification"]:
            vv = [v[k] for v in vals if v[k] is not None]
            row[k] = round(float(np.mean(vv)), 4) if vv else None
        row["drift_detected_rate"] = round(float(np.mean([v["drift"] for v in vals])), 4)
        rows.append(row); print(row, flush=True)
    # calibration experiment for structured_with_intervention: record confidence vs correctness per step
    confs, hits = [], []
    for s in range(32):
        rng = random.Random(1000 + s); A = 4; good = rng.randrange(A); bad = rng.choice([a for a in range(A) if a != good])
        m = StructuredModel(A, True)
        for t in range(240):
            forced = (t // 7) % A
            a = m.choose_action(explore_forced=forced) if t >= 60 else (good if (rng.random() < 0.5 and False) else rng.randrange(A))
            p = m.predict(a); pred = 0 if p >= 0.5 else 1
            outcome = 0 if rng.random() < (0.9 if a == good else (0.1 if a == bad else 0.5)) else 1
            confs.append(max(p, 1 - p)); hits.append(int(pred == outcome)); m.update(a, outcome)
    cal = {"ece_structured_with_intervention": round(ece([], confs, hits), 4), "mean_confidence": round(float(np.mean(confs)), 4),
           "mean_accuracy": round(float(np.mean(hits)), 4), "n": len(hits)}
    (RESULTS / "world_model_eval.json").write_text(json.dumps({"synthetic_notice": "Controlled procedural latent-rule worlds; not real game footage", "rows": rows, "calibration": cal}, ensure_ascii=False, indent=2), encoding="utf-8")
    import csv
    with (RESULTS / "world_model_eval.csv").open("w", newline="", encoding="utf-8-sig") as f:
        keys = list(rows[0].keys()); w = csv.DictWriter(f, fieldnames=keys); w.writeheader(); w.writerows(rows)
    print(cal)


if __name__ == "__main__":
    main()
