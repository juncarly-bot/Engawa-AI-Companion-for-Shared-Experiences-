"""Event schema, epistemic status vocabulary and validation for the Dynamic World Model lab."""
from __future__ import annotations

from dataclasses import dataclass, field
from enum import Enum
from typing import Any

from .text import canonical_value, normalize


class EpistemicStatus(str, Enum):
    """Strictly separated epistemic categories used by beliefs and outputs.

    - CONFIRMED_FACT: 確定事実 (corroborated by >=2 independent roots, or explicit confirmation)
    - OBSERVED: 観測 (single direct observation / asserted state, not yet corroborated)
    - INFERRED: 推測 (derived by reasoning; never silently promoted to fact)
    - PREDICTED: 予測 (about the future, carries a probability)
    - MISRECOGNITION: 誤認 (identified as mistaken / erroneous)
    - UNRESOLVED: 未解決 (unknown, contradictory tie, insufficient evidence)
    - RETRACTED: 撤回 (withdrawn claim; retained in history only)
    """

    CONFIRMED_FACT = "confirmed_fact"
    OBSERVED = "observed"
    INFERRED = "inferred"
    PREDICTED = "predicted"
    MISRECOGNITION = "misrecognition"
    UNRESOLVED = "unresolved"
    RETRACTED = "retracted"


INPUT_STATUSES = {
    "observed", "inferred", "uncertain", "retracted", "confirmed", "misrecognition", "predicted",
}

NORMALIZED_EVENT_TYPES = {
    "location", "possession", "emotion", "relation", "member_of", "action", "dialogue", "appearance",
    "scene", "past_reference", "summary", "causal_goal", "causal_claim", "causal_evidence",
    "foreshadow_hint", "payoff", "prediction", "prediction_revision", "prediction_evidence", "issue", "resolution",
    "observation", "confirmation", "statement", "claim", "retraction", "temporal", "other",
}

RELATION_TYPES = {
    "owns", "located_at", "near", "moves_to", "talks_to", "cooperates_with", "conflicts_with",
    "member_of", "state_change", "agent", "patient", "before", "after", "causal_candidate",
    "confounded_by", "indirect_causal_candidate", "necessary_for", "sufficient_for",
}

STAGE7_TYPE_MAP = {
    "location": "location",
    "possession": "possession",
    "emotion": "emotion",
    "action": "action",
    "causal_goal": "causal_goal",
    "foreshadow": "foreshadow_hint",
    "statement": "statement",
    "issue": "issue",
    "observation": "observation",
    "claim": "claim",
    "prediction": "prediction",
    "resolution": "resolution",
    "outcome": "payoff",
}

NARRATIVE_TYPE_MAP = {
    "person_appearance": "appearance",
    "scene_state": "scene",
    "action_event": "action",
    "dialogue_event": "dialogue",
    "past_reference": "past_reference",
    "causal_link": "causal_claim",
    "foreshadow_hint": "foreshadow_hint",
    "prediction": "prediction",
    "payoff_event": "payoff",
    "summary": "summary",
}

SOURCE_TYPE_PRIORS = {
    "sensor": 0.92, "document": 0.86, "direct": 0.92, "teacher": 0.80,
    "testimony": 0.72, "witness": 0.72, "rumor": 0.55, "inference": 0.70,
    "system": 0.95, "unknown": 0.70,
}


def infer_source_type(source: str | None, explicit: str | None = None) -> str:
    if explicit:
        return explicit
    s = (source or "").lower()
    for key in ("camera", "sensor", "direct"):
        if key in s:
            return "sensor"
    for key in ("doc", "record", "log", "diary", "letter"):
        if key in s:
            return "document"
    for key in ("teacher", "vlm", "model"):
        if key in s:
            return "teacher"
    for key in ("rumor", "gossip", "anonymous", "hearsay"):
        if key in s:
            return "rumor"
    for key in ("witness", "testimony", "person", "villager", "claimant"):
        if key in s:
            return "testimony"
    return "unknown"


@dataclass
class ObservationEvent:
    """Normalised observation event.

    Note on names: `media_ms` is the event time in the story/media timeline, while
    `available_ms` is the replay wall-clock time at which the information became
    knowable.  Inference may only use events with `available_ms <= now_ms` and
    `media_ms <= cap_ms`.
    """

    event_id: str
    event_type: str
    text: str = ""
    media_ms: int = 0
    available_ms: int | None = None
    source: str = "unknown"
    source_type: str = "unknown"
    confidence: float = 0.9
    state: str = "observed"
    supersedes_event_id: str | None = None
    retracts_event_id: str | None = None
    expires_at: int | None = None
    entity_ids: list[str] = field(default_factory=list)
    attrs: dict[str, Any] = field(default_factory=dict)
    derived_from: list[str] = field(default_factory=list)
    lineage_roots: list[str] = field(default_factory=list)
    independence_key: str | None = None
    origin: str = "unknown"
    raw: dict[str, Any] = field(default_factory=dict)

    def __post_init__(self) -> None:
        if self.available_ms is None:
            self.available_ms = int(self.media_ms)
        self.media_ms = int(self.media_ms)
        self.available_ms = int(self.available_ms)
        self.confidence = max(0.0, min(1.0, float(self.confidence)))
        self.source_type = infer_source_type(self.source, self.source_type if self.source_type != "unknown" else None)
        self.attrs = dict(self.attrs or {})
        self.entity_ids = list(self.entity_ids or [])
        self.derived_from = list(self.derived_from or [])
        self.lineage_roots = list(self.lineage_roots or [])
        if self.event_type not in NORMALIZED_EVENT_TYPES:
            raise ValueError(f"unknown normalised event_type: {self.event_type!r}")

    @property
    def event_time(self) -> int:
        return self.media_ms

    @property
    def available_time(self) -> int:
        return int(self.available_ms)

    def is_retracted_input(self) -> bool:
        return self.state == "retracted"

    def is_derived_input(self) -> bool:
        return self.state == "inferred" or bool(self.derived_from) or bool(self.lineage_roots)

    def key(self) -> tuple[int, int, str]:
        return (self.available_time, self.media_ms, self.event_id)

    def to_dict(self) -> dict[str, Any]:
        d = {
            "event_id": self.event_id, "event_type": self.event_type, "text": self.text,
            "media_ms": self.media_ms, "available_ms": self.available_ms, "source": self.source,
            "source_type": self.source_type, "confidence": self.confidence, "state": self.state,
            "supersedes_event_id": self.supersedes_event_id, "retracts_event_id": self.retracts_event_id,
            "expires_at": self.expires_at, "entity_ids": list(self.entity_ids), "attrs": dict(self.attrs),
            "derived_from": list(self.derived_from), "lineage_roots": list(self.lineage_roots),
            "independence_key": self.independence_key, "origin": self.origin,
        }
        return d


def validate_event_dict(d: dict[str, Any]) -> list[str]:
    errors: list[str] = []
    for req in ("event_id", "event_type", "media_ms"):
        if req not in d:
            errors.append(f"missing required field {req}")
    if d.get("event_type") not in NORMALIZED_EVENT_TYPES:
        errors.append(f"invalid event_type {d.get('event_type')!r}")
    st = d.get("state", "observed")
    if st not in INPUT_STATUSES:
        errors.append(f"invalid state {st!r}")
    c = d.get("confidence", 0.9)
    try:
        if not (0.0 <= float(c) <= 1.0):
            errors.append("confidence out of range")
    except (TypeError, ValueError):
        errors.append("confidence not numeric")
    for k in ("media_ms", "available_ms"):
        v = d.get(k)
        if v is not None and (not isinstance(v, (int, float)) or v < 0):
            errors.append(f"{k} must be a non-negative number")
    if d.get("available_ms") is not None and d.get("media_ms") is not None:
        # Delayed availability (available > media) is legal; knowable-before-observed is suspicious.
        if d["available_ms"] < d["media_ms"]:
            errors.append("available_ms precedes media_ms")
    return errors


def make_event(event_id: str, event_type: str, **kw: Any) -> ObservationEvent:
    return ObservationEvent(event_id=event_id, event_type=event_type, **kw)


# ---------------------------------------------------------------------------
# Adapters for reference datasets
# ---------------------------------------------------------------------------

def from_stage7_event(d: dict[str, Any], origin: str = "stage7") -> ObservationEvent:
    """Convert a Stage-7 world_model_s7 scenario event (s7 schema) into ObservationEvent."""
    et = STAGE7_TYPE_MAP.get(d["event_type"], "other")
    attrs = dict(d.get("attrs") or {})
    text = d.get("text", "")
    # Stage-7 encodes confirmation/observation cues in the text prefix.
    if et == "statement" and (d.get("state") == "observed" or "【確認】" in text):
        et = "confirmation"
    if et == "claim" and d.get("state") == "retracted":
        et = "claim"
    sid = d.get("id") or d.get("event_id")
    return ObservationEvent(
        event_id=str(sid), event_type=et, text=text, media_ms=int(d.get("media_ms", 0)),
        available_ms=int(d.get("available_ms", d.get("media_ms", 0))),
        source="stage7:" + str(attrs.get("source", "scenario")), source_type="direct",
        confidence=float(d.get("confidence", 0.9)), state=str(d.get("state", "observed")),
        supersedes_event_id=d.get("supersedes_event_id"), expires_at=d.get("expires_at"),
        entity_ids=list(d.get("entity_ids") or []), attrs=attrs, origin=origin,
    )


def from_narrative_event(d: dict[str, Any], origin: str = "long_video") -> ObservationEvent:
    """Convert a Long-Video Teacher Lab Narrative Event Profile v1 record."""
    et = NARRATIVE_TYPE_MAP.get(d.get("event_type", ""), "other")
    a = dict(d.get("attributes") or {})
    text = a.get("text", "")
    attrs = {
        "participants": list(a.get("participants") or []),
        "location": a.get("location"), "object": a.get("object"),
        "evidence_quote": a.get("evidence_quote"), "links": a.get("links") or {},
        "narrative_type": a.get("narrative_type", d.get("event_type")),
        "confidence_source": a.get("confidence_source"), "warnings": a.get("warnings") or [],
        "session_id": d.get("session_id"),
    }
    ev_ids = list(d.get("evidence_ids") or [])
    derived = []
    links = a.get("links") or {}
    for k in ("ref", "cause", "clue", "predicts", "evidence"):
        v = links.get(k)
        if isinstance(v, list):
            derived.extend(str(x) for x in v if isinstance(x, str))
    return ObservationEvent(
        event_id=str(d["event_id"]), event_type=et, text=text, media_ms=int(d.get("media_ms", 0)),
        available_ms=int(d.get("available_ms", d.get("media_ms", 0))),
        source="teacher:" + str(d.get("session_id", "session")), source_type="teacher",
        confidence=float(d.get("confidence", 0.8)), state=str(d.get("state", "observed")),
        supersedes_event_id=d.get("supersedes_event_id"), expires_at=d.get("expires_at"),
        entity_ids=list(d.get("entity_ids") or []), attrs=attrs, derived_from=derived,
        origin=origin, raw={"evidence_ids": ev_ids, "model_version": d.get("model_version")},
    )


def from_annotation_event(d: dict[str, Any], origin: str = "aozora", work: str = "") -> ObservationEvent:
    """Adapter for the hand-authored Aozora structured event annotations (normalised schema)."""
    d = dict(d)
    d.setdefault("origin", origin)
    d.setdefault("source", f"annotation:{work}" if work else "annotation")
    d.setdefault("source_type", "direct")
    return ObservationEvent(**d)


def event_from_dict(d: dict[str, Any]) -> ObservationEvent:
    """Build ObservationEvent from a normalised dict (tolerant to extra keys like attrs)."""
    known = {f for f in ObservationEvent.__dataclass_fields__}
    clean = {k: v for k, v in d.items() if k in known}
    clean.pop("raw", None)
    if "attrs" in clean and clean["attrs"] is None:
        clean["attrs"] = {}
    return ObservationEvent(**clean)


def is_uncertain(e: ObservationEvent) -> bool:
    return e.state == "uncertain"
