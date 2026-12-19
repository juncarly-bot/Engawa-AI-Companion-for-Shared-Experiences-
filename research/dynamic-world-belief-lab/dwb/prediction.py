"""Prediction ledger, probabilistic forecasting, revision tracking and error memory.

* Stated predictions (character / user / Engawa) are kept as an append-only ledger with
  revision links (``supersedes``), basis evidence and hit/miss resolution.
* Engine forecasts fuse independent evidence cues in log-odds space.  Cues sharing
  a root observation are deduplicated, stale cues can decay (temporal-decay variant),
  and revisions are logged whenever new evidence moves the forecast materially.
* Misses are retained in an error memory that deliberation can reference and that
  the full variant can use to adjust source trust.  Forecasts never look at future
  events (availability filter).
"""
from __future__ import annotations

import math
from dataclasses import dataclass, field
from typing import Any

from .calibration import clip_prob, logit, sigmoid
from .evidence import EvidenceGraph
from .schema import ObservationEvent, SOURCE_TYPE_PRIORS
from .text import canonical_value, normalize, similarity

INF = 10 ** 18


@dataclass
class PredictionConfig:
    decay: bool = True
    half_life_ms: float = 600_000.0
    evidence_dedup: bool = True
    source_reliability: bool = True
    multi_hypothesis: bool = True
    mode: str = "bayes"
    error_memory: bool = False        # enabled in `full`
    use_error_memory_in_forecast: bool = False
    revision_threshold: float = 0.03
    cue_strength_scale: float = 1.0

    @classmethod
    def for_variant(cls, variant: str) -> "PredictionConfig":
        v = variant.lower()
        if v in ("bm25", "bm25_flat", "flat", "rule", "rule_graph", "rules"):
            return cls(decay=False, half_life_ms=0.0, evidence_dedup=False, source_reliability=False, multi_hypothesis=False, mode="rule")
        if v == "bayes":
            return cls(decay=False, half_life_ms=0.0, evidence_dedup=False, source_reliability=False, multi_hypothesis=False)
        if v == "bayes_decay":
            return cls(decay=True, half_life_ms=600_000.0, evidence_dedup=False, source_reliability=False, multi_hypothesis=False)
        if v == "multi_hypothesis":
            return cls(decay=True, half_life_ms=600_000.0, evidence_dedup=False, source_reliability=False, multi_hypothesis=True)
        if v == "evidence_graph":
            return cls(decay=True, half_life_ms=600_000.0, evidence_dedup=True, source_reliability=True, multi_hypothesis=True)
        if v == "contradiction":
            return cls(decay=True, half_life_ms=600_000.0, evidence_dedup=True, source_reliability=True, multi_hypothesis=True)
        if v == "calibrated":
            return cls(decay=True, half_life_ms=600_000.0, evidence_dedup=True, source_reliability=True, multi_hypothesis=True)
        return cls(decay=True, half_life_ms=600_000.0, evidence_dedup=True, source_reliability=True, multi_hypothesis=True,
                   error_memory=True, use_error_memory_in_forecast=True)


@dataclass
class PredictionRecord:
    prediction_id: str
    predictor: str
    proposition: str
    proposition_id: str
    probability: float
    created_ms: int
    available_ms: int
    target_ms: int | None
    basis_evidence_ids: list[str]
    supersedes: str | None = None
    status: str = "open"                # open | hit | miss | void | superseded
    resolved_ms: int | None = None
    resolution_event_id: str | None = None
    actual: float | None = None
    brier: float | None = None
    revision_history: list[dict[str, Any]] = field(default_factory=list)
    text: str = ""
    source: str = ""

    def to_dict(self) -> dict[str, Any]:
        return {
            "prediction_id": self.prediction_id, "predictor": self.predictor, "proposition": self.proposition,
            "proposition_id": self.proposition_id, "probability": round(self.probability, 5),
            "created_ms": self.created_ms, "available_ms": self.available_ms, "target_ms": self.target_ms,
            "basis_evidence_ids": list(self.basis_evidence_ids), "supersedes": self.supersedes,
            "status": self.status, "resolved_ms": self.resolved_ms, "resolution_event_id": self.resolution_event_id,
            "actual": self.actual, "brier": None if self.brier is None else round(self.brier, 5),
            "revision_history": list(self.revision_history), "text": self.text, "source": self.source,
        }


def prop_id(proposition: str, explicit: str | None = None) -> str:
    if explicit:
        return str(explicit)
    return "prop:" + canonical_value(proposition)


class PredictionLedger:
    """Stated predictions, revisions, outcome resolution and error memory."""

    def __init__(self, graph: EvidenceGraph) -> None:
        self.graph = graph
        self.predictions: dict[str, PredictionRecord] = {}
        self.order: list[str] = []
        self.retracted: set[str] = set()
        self.error_memory: list[dict[str, Any]] = []
        self.resolutions: list[dict[str, Any]] = []
        self._outcomes: list[dict[str, Any]] = []

    def _prop_id_of_event(self, a: dict[str, Any]) -> tuple[str, str]:
        proposition = canonical_value(a.get("proposition") or a.get("prediction") or a.get("text") or "")
        pid = str(a.get("proposition_id") or prop_id(proposition))
        return proposition, pid

    def observe(self, ev: ObservationEvent, now: int | None = None) -> list[dict[str, Any]]:
        emitted: list[dict[str, Any]] = []
        a = ev.attrs or {}
        if ev.retracts_event_id:
            self.retracted.add(ev.retracts_event_id)
            if ev.retracts_event_id in self.predictions:
                self.predictions[ev.retracts_event_id].status = "void"
        if ev.state in ("retracted", "misrecognition"):
            return emitted
        et = ev.event_type
        if et in ("prediction", "prediction_revision"):
            proposition, pid = self._prop_id_of_event(a)
            if not proposition:
                return emitted
            prob = a.get("probability")
            if prob is None:
                prob = 0.5 + 0.5 * (ev.confidence if ev.confidence <= 1 else 1.0) * 0.6
            prob = clip_prob(float(prob), 0.01, 0.99)
            basis = list(a.get("basis_evidence_ids") or ev.derived_from or [ev.event_id])
            sup = ev.supersedes_event_id
            rec = PredictionRecord(
                prediction_id=ev.event_id, predictor=canonical_value(a.get("predictor") or a.get("person") or "unknown"),
                proposition=proposition, proposition_id=pid, probability=prob, created_ms=ev.media_ms,
                available_ms=ev.available_time, target_ms=a.get("target_ms", ev.expires_at),
                basis_evidence_ids=basis, supersedes=sup, text=ev.text, source=ev.source,
            )
            if sup and sup in self.predictions:
                old = self.predictions[sup]
                old.revision_history.append({"at_ms": ev.available_time, "revision_event_id": ev.event_id,
                                             "prev_probability": old.probability, "new_probability": prob,
                                             "prev_proposition": old.proposition, "new_proposition": proposition})
                if old.status == "open":
                    old.status = "superseded"
                rec.revision_history.append({"at_ms": ev.available_time, "revision_event_id": ev.event_id,
                                             "prev_probability": old.probability, "new_probability": prob,
                                             "prev_proposition": old.proposition, "new_proposition": proposition})
            self.predictions[ev.event_id] = rec
            self.order.append(ev.event_id)
            emitted.append({"type": "prediction", "record": rec.to_dict()})
        elif et in ("payoff", "outcome", "resolution", "observation", "confirmation") and (a.get("resolves_prediction") or a.get("outcome_of") or (a.get("proposition_id") and "occurs" in a) or ev.event_type == "payoff" and "occurs" in a):
            self._resolve(ev, now if now is not None else ev.available_time, emitted)
        return emitted

    def _matches(self, rec: PredictionRecord, pid: str | None, proposition: str | None, target_id: str | None) -> bool:
        if target_id and rec.prediction_id == target_id:
            return True
        if pid and rec.proposition_id == pid:
            return True
        if proposition:
            if normalize(rec.proposition) == normalize(proposition):
                return True
            if similarity(rec.proposition, proposition) >= 0.82:
                return True
        return False

    def _resolve(self, ev: ObservationEvent, now: int, emitted: list[dict[str, Any]]) -> None:
        a = ev.attrs or {}
        target_pred = a.get("resolves_prediction") or a.get("outcome_of")
        pid = a.get("proposition_id")
        proposition = canonical_value(a.get("proposition") or "")
        if target_pred:
            rec = self.predictions.get(str(target_pred))
            targets = [rec] if rec is not None else []
        else:
            targets = [r for r in self.predictions.values() if r.status == "open" and r.available_ms <= now and self._matches(r, pid, proposition, target_pred)]
            if not targets and pid is None and not proposition and ev.event_type in ("observation", "confirmation"):
                # observation can also state topic/value matching prediction text; skip ambiguous cases
                targets = []
        actual = a.get("occurs")
        if actual is None:
            actual = a.get("actual")
        if actual is None:
            # textual outcome: if outcome text mentions the proposition, treat as occurred
            actual = bool(proposition and ev.text and similarity(proposition, ev.text) >= 0.6)
        actual_f = 1.0 if bool(actual) else 0.0
        for rec in targets:
            if rec.status not in ("open", "superseded"):
                continue
            rec.actual = actual_f
            rec.brier = (rec.probability - actual_f) ** 2
            rec.resolved_ms = ev.available_time
            rec.resolution_event_id = ev.event_id
            rec.status = "hit" if ((rec.probability >= 0.5) == bool(actual_f)) else "miss"
            emitted.append({"type": "prediction_resolved", "record": rec.to_dict()})
            self.resolutions.append({"prediction_id": rec.prediction_id, "predictor": rec.predictor, "proposition": rec.proposition,
                                     "probability": rec.probability, "actual": actual_f, "brier": rec.brier,
                                     "status": rec.status, "resolved_ms": rec.resolved_ms, "prediction_created_ms": rec.created_ms})
            mem = {"prediction_id": rec.prediction_id, "predictor": rec.predictor, "proposition": rec.proposition,
                   "probability": rec.probability, "actual": actual_f, "correct_direction": rec.status == "hit",
                   "brier": rec.brier, "created_ms": rec.created_ms, "resolved_ms": rec.resolved_ms,
                   "resolution_event_id": ev.event_id, "source": rec.source}
            self.error_memory.append(mem)
            self._outcomes.append({"proposition_id": rec.proposition_id, "proposition": rec.proposition, "actual": actual_f,
                                   "resolved_ms": ev.available_time, "event_id": ev.event_id, "prediction_id": rec.prediction_id})

    def visible(self, now: int, cap: int = INF, predictor: str | None = None) -> list[PredictionRecord]:
        out = []
        for pid in self.order:
            r = self.predictions[pid]
            if pid in self.retracted:
                continue
            if r.available_ms > now or r.created_ms > cap:
                continue
            if predictor is not None and r.predictor != predictor:
                continue
            out.append(r)
        return out

    def initial(self, predictor: str, now: int, cap: int = INF) -> PredictionRecord | None:
        recs = self.visible(now, cap, predictor)
        if not recs:
            return None
        return min(recs, key=lambda r: (r.created_ms, r.available_ms, r.prediction_id))

    def latest(self, predictor: str, now: int, cap: int = INF) -> PredictionRecord | None:
        recs = self.visible(now, cap, predictor)
        if not recs:
            return None
        superseded = {r.supersedes for r in recs if r.supersedes and r.status != "void"}
        active = [r for r in recs if r.prediction_id not in superseded]
        pool = active or recs
        return max(pool, key=lambda r: (r.created_ms, r.available_ms, r.prediction_id))

    def predictor_stats(self, predictor: str) -> dict[str, Any]:
        mem = [m for m in self.error_memory if m["predictor"] == predictor]
        if not mem:
            return {"predictor": predictor, "n": 0, "misses": 0, "miss_rate": 0.0, "mean_brier": None}
        return {"predictor": predictor, "n": len(mem), "misses": sum(1 for m in mem if not m["correct_direction"]),
                "miss_rate": sum(1 for m in mem if not m["correct_direction"]) / len(mem),
                "mean_brier": sum(m["brier"] for m in mem) / len(mem)}

    def recent_errors(self, now: int, limit: int = 5) -> list[dict[str, Any]]:
        mem = [m for m in self.error_memory if m["resolved_ms"] is not None and m["resolved_ms"] <= now]
        return sorted(mem, key=lambda m: (m["resolved_ms"], m["prediction_id"]))[-limit:]

    def to_dict(self) -> dict[str, Any]:
        return {"predictions": [self.predictions[p].to_dict() for p in self.order],
                "error_memory": list(self.error_memory), "resolutions": list(self.resolutions)}


# ---------------------------------------------------------------------------
# Probabilistic forecast engine
# ---------------------------------------------------------------------------

@dataclass
class ForecastResult:
    proposition_id: str
    proposition: str
    probability: float
    raw_probability: float
    prior: float
    evidence_ids: list[str] = field(default_factory=list)
    independent_evidence_ids: list[str] = field(default_factory=list)
    duplicate_evidence_ids: list[str] = field(default_factory=list)
    contributions: list[dict[str, Any]] = field(default_factory=list)
    revision_count: int = 0
    revisions: list[dict[str, Any]] = field(default_factory=list)
    resolved: bool = False
    actual: float | None = None

    def to_dict(self) -> dict[str, Any]:
        return {
            "proposition_id": self.proposition_id, "proposition": self.proposition,
            "probability": round(self.probability, 6), "raw_probability": round(self.raw_probability, 6),
            "prior": round(self.prior, 6), "evidence_ids": list(self.evidence_ids),
            "independent_evidence_ids": list(self.independent_evidence_ids),
            "duplicate_evidence_ids": list(self.duplicate_evidence_ids), "contributions": list(self.contributions),
            "revision_count": self.revision_count, "revisions": list(self.revisions),
            "resolved": self.resolved, "actual": self.actual,
        }


class ForecastEngine:
    def __init__(self, graph: EvidenceGraph, config: PredictionConfig, ledger: PredictionLedger,
                 source_tracker: Any = None, calibrator: Any = None) -> None:
        self.graph = graph
        self.config = config
        self.ledger = ledger
        self.sources = source_tracker
        self.calibrator = calibrator
        self.cues: dict[str, list[dict[str, Any]]] = {}
        self.props: dict[str, dict[str, Any]] = {}
        self.revisions: dict[str, list[dict[str, Any]]] = {}
        self.outcomes: dict[str, dict[str, Any]] = {}
        self.retracted: set[str] = set()

    def _eff_prob(self, cue: dict[str, Any], now: int | None = None) -> float:
        rel = 0.85
        if self.config.source_reliability and self.sources is not None:
            rel = self.sources.reliability(cue["source"], cue["source_type"], now)
        conf = cue["confidence"]
        return clip_prob(conf * (0.4 + 0.6 * rel), 0.08, 0.95)

    def observe(self, ev: ObservationEvent) -> list[dict[str, Any]]:
        emitted: list[dict[str, Any]] = []
        a = ev.attrs or {}
        if ev.retracts_event_id:
            self.retracted.add(ev.retracts_event_id)
        if ev.state in ("retracted", "misrecognition"):
            return emitted
        if ev.event_type == "prediction_evidence":
            proposition = canonical_value(a.get("proposition") or "")
            pid = str(a.get("proposition_id") or prop_id(proposition))
            if not proposition:
                proposition = self.props.get(pid, {}).get("proposition", pid)
            target_ms = a.get("target_ms")
            base_rate = a.get("base_rate")
            info = self.props.setdefault(pid, {"proposition_id": pid, "proposition": proposition, "base_rate": 0.5,
                                               "base_rate_available_ms": ev.available_time, "first_ms": ev.available_time})
            if proposition and not info["proposition"]:
                info["proposition"] = proposition
            if base_rate is not None:
                # The most recent explicit base rate available so far wins.
                if ev.available_time >= info.get("base_rate_available_ms", -1):
                    info["base_rate"] = clip_prob(float(base_rate), 0.02, 0.98)
                    info["base_rate_available_ms"] = ev.available_time
            if target_ms is not None:
                info["target_ms"] = target_ms
            direction = str(a.get("direction", "support")).lower()
            sign = 1.0 if direction in ("support", "for", "raise", "yes", "positive", "+") else -1.0
            strength = float(a.get("strength", 1.0))
            cue = {"evidence_id": ev.event_id, "proposition_id": pid, "direction": direction, "sign": sign,
                   "strength": strength, "confidence": ev.confidence, "source": ev.source, "source_type": ev.source_type,
                   "available_ms": ev.available_time, "event_time": ev.media_ms, "text": ev.text}
            before = self.forecast(pid, ev.available_time)
            self.cues.setdefault(pid, []).append(cue)
            after = self.forecast(pid, ev.available_time)
            if abs(after.raw_probability - before.raw_probability) >= self.config.revision_threshold and before.evidence_ids:
                rev = {"at_ms": ev.available_time, "evidence_id": ev.event_id, "prev_probability": round(before.probability, 5),
                       "new_probability": round(after.probability, 5), "direction": direction,
                       "reason": f"new {direction} cue from {ev.source}"}
                self.revisions.setdefault(pid, []).append(rev)
                emitted.append({"type": "forecast_revision", "proposition_id": pid, **rev})
        elif ev.event_type in ("payoff", "outcome", "resolution") and (a.get("proposition_id") or a.get("proposition")):
            proposition = canonical_value(a.get("proposition") or "")
            pid = str(a.get("proposition_id") or prop_id(proposition))
            occurs = a.get("occurs")
            if occurs is None:
                occurs = a.get("actual")
            if occurs is not None:
                self.outcomes[pid] = {"actual": 1.0 if bool(occurs) else 0.0, "resolved_ms": ev.available_time,
                                      "event_id": ev.event_id, "proposition": proposition}
                emitted.append({"type": "forecast_resolved", "proposition_id": pid, "actual": 1.0 if bool(occurs) else 0.0,
                                "at_ms": ev.available_time})
        return emitted

    def _raw_forecast(self, pid: str, now: int, cap: int = INF) -> ForecastResult:
        info = self.props.get(pid, {"proposition_id": pid, "proposition": pid, "base_rate": 0.5, "base_rate_available_ms": 0})
        proposition = info.get("proposition", pid)
        # Base rate: use the version available at `now` (stored latest known <= now; if a later base rate update
        # exists, approximate by scanning cues carrying base rates is handled in observe; here latest visible).
        base_rate = 0.5
        if info.get("base_rate_available_ms", 0) <= now:
            base_rate = float(info.get("base_rate", 0.5))
        cues = [c for c in self.cues.get(pid, []) if c["available_ms"] <= now and c["evidence_id"] not in self.retracted]
        # cap filter on event time: use graph node event_time if present; cues carry event_time
        cues = [c for c in cues if c.get("event_time", 0) <= cap]
        result = ForecastResult(proposition_id=pid, proposition=proposition, probability=base_rate, raw_probability=base_rate,
                                prior=base_rate, evidence_ids=[c["evidence_id"] for c in cues])
        result.revisions = list(self.revisions.get(pid, []))
        result.revision_count = len(result.revisions)
        # All cues are for the same future proposition, so they are not "the same claim" except via
        # explicit shared lineage; same-source cues still count as separate observations unless linked.
        cue_by_id = {c["evidence_id"]: c for c in cues}
        def score(eid: str) -> float:
            c = cue_by_id[eid]
            p = self._eff_prob(c, now)
            return abs(logit(p)) * c["strength"] * ((0.6 ** self.graph.depth(c["evidence_id"])) if self.config.evidence_dedup else 1.0)
        accepted_ids: list[str] = []
        rejected: dict[str, list[str]] = {}
        if self.config.evidence_dedup:
            accepted_ids, rejected = self.graph.select_independent([c["evidence_id"] for c in cues], score)
        else:
            accepted_ids = [c["evidence_id"] for c in cues]
        acc = [c for c in cues if c["evidence_id"] in set(accepted_ids)]
        if self.config.mode == "rule":
            # Rule baseline: use only the latest cue to shift probability by a fixed amount.
            if cues:
                latest = sorted(cues, key=lambda c: (c["available_ms"], c["evidence_id"]))[-1]
                shift = 0.18 * latest["sign"] * latest["strength"]
                p = clip_prob(base_rate + shift, 0.05, 0.95)
                result.raw_probability = p
                result.probability = p
                result.evidence_ids = [c["evidence_id"] for c in cues]
                result.independent_evidence_ids = [latest["evidence_id"]]
                result.contributions = [{"evidence_id": latest["evidence_id"], "llr": round(shift, 4)}]
            return result
        llr_total = logit(base_rate)
        contributions: list[dict[str, Any]] = []
        # Target-distance shrink: long-horizon forecasts shrink toward 0.5 when decay is on.
        target_ms = info.get("target_ms")
        for c in acc:
            p = self._eff_prob(c, now)
            llr = self.config.cue_strength_scale * c["sign"] * c["strength"] * logit(p)
            w = (0.6 ** self.graph.depth(c["evidence_id"])) if self.config.evidence_dedup else 1.0
            if self.config.decay and self.config.half_life_ms > 0:
                age = max(0, now - c["available_ms"])
                w *= 0.5 ** (age / self.config.half_life_ms)
                if target_ms is not None and target_ms > now:
                    w *= 0.5 ** ((target_ms - now) / (8.0 * self.config.half_life_ms))
            llr_w = llr * w
            llr_total += llr_w
            contributions.append({"evidence_id": c["evidence_id"], "direction": c["direction"], "strength": c["strength"],
                                  "effective_acc": round(p, 4), "llr": round(llr_w, 4), "source": c["source"]})
        raw = sigmoid(llr_total)
        result.raw_probability = raw
        result.probability = self.calibrator.apply(raw) if self.calibrator is not None else raw
        result.independent_evidence_ids = [c["evidence_id"] for c in acc]
        result.duplicate_evidence_ids = sorted(rejected.keys())
        result.contributions = contributions
        result.revision_count = len(result.revisions)
        return result

    def forecast(self, pid: str, now: int, cap: int = INF) -> ForecastResult:
        pid = str(pid)
        res = self._raw_forecast(pid, now, cap)
        out = self.outcomes.get(pid)
        if out is not None and out["resolved_ms"] <= now:
            res.resolved = True
            res.actual = out["actual"]
        return res

    def outcome(self, pid: str, now: int) -> dict[str, Any] | None:
        o = self.outcomes.get(pid)
        if o and o["resolved_ms"] <= now:
            return o
        return None

    def to_dict(self, now: int) -> dict[str, Any]:
        out = {}
        for pid in sorted(self.props):
            out[pid] = self.forecast(pid, now).to_dict()
        return {"now_ms": now, "forecasts": out}
