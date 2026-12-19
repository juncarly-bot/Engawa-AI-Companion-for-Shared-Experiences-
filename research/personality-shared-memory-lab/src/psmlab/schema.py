"""Memory schema, layers L0-L6, provenance and retention policies.

The schema separates observations, user statements, AI opinions, inferences and
predictions so that confidence, truth and deletion can be tracked without mixing
them. All timestamps are seconds on one caller-supplied monotonic/simulated clock
unless a simulation explicitly uses day*86400.
"""
from __future__ import annotations

from dataclasses import dataclass, field, asdict
from enum import IntEnum
from typing import Any, Iterable


class MemoryLayer(IntEnum):
    L0_OBSERVATION = 0          # fleeting perception; never durable
    L1_WORKING = 1              # bounded working memory
    L2_SESSION = 2              # current shared session
    L3_DAILY_EPISODIC = 3       # everyday episodes
    L4_LONG_TERM_EPISODIC = 4   # long-term shared experiences
    L5_SEMANTIC = 5             # people / values / preferences / gist
    L6_PINNED = 6               # explicitly pinned by the user

    @property
    def label(self) -> str:
        return {
            0: "L0_observation", 1: "L1_working", 2: "L2_session",
            3: "L3_daily_episodic", 4: "L4_long_term_episodic",
            5: "L5_semantic", 6: "L6_pinned",
        }[int(self)]


LAYER_LABELS = {int(l): l.label for l in MemoryLayer}


class SourceType:
    OBSERVED = "observed"
    USER_SAID = "user_said"
    USER_CONFIRMED = "user_confirmed"
    AI_OPINION = "ai_opinion"
    AI_INFERENCE = "ai_inference"
    PREDICTION = "prediction"
    SUMMARY = "summary"
    SYSTEM = "system"
    SIMULATED = "simulated"

    ALL = (OBSERVED, USER_SAID, USER_CONFIRMED, AI_OPINION, AI_INFERENCE,
           PREDICTION, SUMMARY, SYSTEM, SIMULATED)
    FACTUAL = frozenset({OBSERVED, USER_SAID, USER_CONFIRMED, SIMULATED})
    AI_GENERATED = frozenset({AI_OPINION, AI_INFERENCE, PREDICTION, SUMMARY})


class RetentionPolicy:
    TRANSIENT = "transient"
    SESSION = "session"
    EPISODIC = "episodic"
    SEMANTIC = "semantic"
    PINNED = "pinned"

    ALL = (TRANSIENT, SESSION, EPISODIC, SEMANTIC, PINNED)


def clamp(v: float, lo: float = 0.0, hi: float = 1.0) -> float:
    try:
        x = float(v)
    except (TypeError, ValueError):
        return lo
    if x != x:  # NaN
        return lo
    return max(lo, min(hi, x))


def _tuple_str(v: Any) -> tuple[str, ...]:
    if v is None:
        return ()
    if isinstance(v, str):
        return (v,)
    return tuple(str(x) for x in v if x is not None and str(x) != "")


@dataclass(slots=True)
class MemoryRecord:
    """One memory with the required lab schema plus retrieval/derivation fields.

    `confidence` is the confidence in the provenance/truth of the content, while
    `accessibility` is the retrieval priority. Self-recall may raise retrieval_count
    and accessibility (bounded) but must never raise confidence by itself.
    """

    memory_id: str
    event_id: str
    timestamp: float
    source: str = SourceType.OBSERVED
    confidence: float = 0.5
    emotional_salience: float = 0.0
    importance: float = 0.5
    novelty: float = 0.5
    layer: int = int(MemoryLayer.L3_DAILY_EPISODIC)
    text: str = ""
    kind: str = "episode"
    work: str = ""
    person: str = ""
    entities: tuple[str, ...] = ()
    tokens: tuple[str, ...] = ()
    retrieval_count: int = 0
    last_retrieved_at: float = 0.0
    related_memories: list[str] = field(default_factory=list)
    supporting_evidence: list[str] = field(default_factory=list)
    contradiction: list[str] = field(default_factory=list)
    user_confirmation: bool = False
    retention_policy: str = RetentionPolicy.EPISODIC
    deletion_generation: int = 0
    tags: tuple[str, ...] = ()
    archived: bool = False
    forgotten: bool = False
    pinned: bool = False
    derived_from: list[str] = field(default_factory=list)
    supersedes: str = ""
    merged_into: str = ""
    accessibility: float = 1.0
    reconstruction_count: int = 0
    creation_seq: int = 0

    def __post_init__(self) -> None:
        self.memory_id = str(self.memory_id)
        self.event_id = str(self.event_id)
        self.timestamp = float(self.timestamp)
        self.source = str(self.source or SourceType.OBSERVED)
        self.confidence = clamp(self.confidence)
        self.emotional_salience = clamp(self.emotional_salience)
        self.importance = clamp(self.importance)
        self.novelty = clamp(self.novelty)
        self.layer = max(0, min(6, int(self.layer)))
        self.text = "" if self.text is None else str(self.text)
        self.kind = str(self.kind or "episode")
        self.work = "" if self.work is None else str(self.work)
        self.person = "" if self.person is None else str(self.person)
        self.entities = _tuple_str(self.entities)
        self.tokens = _tuple_str(self.tokens)
        self.related_memories = list(self.related_memories or [])
        self.supporting_evidence = list(self.supporting_evidence or [])
        self.contradiction = list(self.contradiction or [])
        self.user_confirmation = bool(self.user_confirmation)
        self.retention_policy = str(self.retention_policy or RetentionPolicy.EPISODIC)
        self.deletion_generation = int(self.deletion_generation)
        self.tags = _tuple_str(self.tags)
        self.archived = bool(self.archived)
        self.forgotten = bool(self.forgotten)
        self.pinned = bool(self.pinned)
        self.derived_from = list(self.derived_from or [])
        self.supersedes = str(self.supersedes or "")
        self.merged_into = str(self.merged_into or "")
        self.accessibility = clamp(self.accessibility, 0.0, 1.5)
        self.reconstruction_count = max(0, int(self.reconstruction_count))
        self.creation_seq = int(self.creation_seq)
        if self.layer == int(MemoryLayer.L6_PINNED) or self.retention_policy == RetentionPolicy.PINNED:
            self.pinned = True
            self.layer = int(MemoryLayer.L6_PINNED)
            self.retention_policy = RetentionPolicy.PINNED
            self.user_confirmation = True
            self.archived = False
            self.forgotten = False

    @property
    def layer_enum(self) -> MemoryLayer:
        return MemoryLayer(int(self.layer))

    @property
    def is_factual(self) -> bool:
        return self.source in SourceType.FACTUAL

    @property
    def is_ai_generated(self) -> bool:
        return self.source in SourceType.AI_GENERATED

    def active(self) -> bool:
        return not self.merged_into and not self.archived and not self.forgotten

    def age(self, now: float) -> float:
        return max(0.0, float(now) - self.timestamp)

    def has_tag(self, prefix: str) -> bool:
        return any(t == prefix or t.startswith(prefix + ":") for t in self.tags)

    def get_tag(self, prefix: str) -> str:
        p = prefix + ":"
        for t in self.tags:
            if t.startswith(p):
                return t[len(p):]
        return ""

    def to_dict(self) -> dict[str, Any]:
        d = asdict(self)
        d["entities"] = list(self.entities)
        d["tokens"] = list(self.tokens)
        d["tags"] = list(self.tags)
        return d

    @classmethod
    def from_dict(cls, d: dict[str, Any]) -> "MemoryRecord":
        names = set(cls.__dataclass_fields__.keys())
        clean = {k: v for k, v in d.items() if k in names}
        return cls(**clean)


def record_from_parts(memory_id: str, event_id: str, timestamp: float, text: str,
                      **kwargs: Any) -> MemoryRecord:
    return MemoryRecord(memory_id=memory_id, event_id=event_id, timestamp=timestamp,
                        text=text, **kwargs)


# Required schema fields checked by tests and audit.
REQUIRED_FIELDS = (
    "memory_id", "event_id", "timestamp", "source", "confidence", "emotional_salience",
    "importance", "novelty", "retrieval_count", "last_retrieved_at", "related_memories",
    "supporting_evidence", "contradiction", "user_confirmation", "retention_policy",
    "deletion_generation",
)
