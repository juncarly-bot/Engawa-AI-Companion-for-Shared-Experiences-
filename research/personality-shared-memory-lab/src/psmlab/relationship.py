"""Multi-dimensional relationship & lifestyle adaptation (no single affection score).

Dimensions are independent and bounded. Absence or reduced usage never lowers
relationship dimensions and never produces guilt/dependency messages. Explicit
lifestyle/communication preferences are stored separately and restrict proactive
behavior; offline lightweight body/memory/reflection functions remain available.
"""
from __future__ import annotations

from dataclasses import dataclass, field
from typing import Any

from .schema import clamp

DIMENSIONS = ("familiarity", "topic_sharedness", "humor_receptivity",
              "conversational_closeness", "comfort_with_silence")
BASE_DIMENSIONS = {
    "familiarity": 0.25, "topic_sharedness": 0.20, "humor_receptivity": 0.50,
    "conversational_closeness": 0.30, "comfort_with_silence": 0.35,
}
MAX_STEP = 0.04


@dataclass(slots=True)
class RelationshipState:
    dimensions: dict[str, float] = field(default_factory=lambda: dict(BASE_DIMENSIONS))
    explicit_preferences: dict[str, Any] = field(default_factory=dict)
    speech_frequency_by_activity: dict[str, float] = field(default_factory=dict)
    focus_until: float = -1.0
    last_interaction_at: float = -1.0
    absence_days_total: float = 0.0
    explicit_boundaries: list[str] = field(default_factory=list)
    history: list[dict[str, Any]] = field(default_factory=list)
    stats: dict[str, int] = field(default_factory=lambda: {
        "interactions": 0, "absences": 0, "boundaries": 0,
        "guilt_or_dependency_events": 0, "absence_degradations": 0,
        "offline_operations_supported": 0,
    })

    def _bump(self, dim: str, delta: float, at: float, reason: str) -> None:
        if dim not in self.dimensions:
            return
        step = max(-MAX_STEP, min(MAX_STEP, delta))
        old = self.dimensions[dim]
        new = round(clamp(old + step), 5)
        self.dimensions[dim] = new
        self.history.append({"at": at, "dim": dim, "from": old, "to": new, "reason": reason})
        if len(self.history) > 256:
            del self.history[:len(self.history) - 256]

    def set_explicit_preference(self, key: str, value: Any) -> None:
        self.explicit_preferences[key] = value

    def set_activity_frequency(self, activity: str, multiplier: float) -> None:
        self.speech_frequency_by_activity[activity] = clamp(multiplier, 0.0, 1.5)

    def record_boundary(self, topic: str) -> None:
        if topic and topic not in self.explicit_boundaries:
            self.explicit_boundaries.append(topic)
        self.stats["boundaries"] += 1

    def observe_interaction(self, kind: str, at: float, topic: str = "", activity: str = "",
                            positive: bool = True) -> None:
        self.stats["interactions"] += 1
        self.last_interaction_at = at
        if kind == "shared_topic":
            self._bump("topic_sharedness", 0.025 if positive else -0.012, at, kind)
            self._bump("familiarity", 0.012 if positive else 0.0, at, kind)
        elif kind == "pleasant_chat":
            self._bump("conversational_closeness", 0.022 if positive else -0.010, at, kind)
            self._bump("familiarity", 0.014 if positive else 0.0, at, kind)
            self._bump("comfort_with_silence", 0.010 if positive else 0.0, at, kind)
        elif kind == "humor_feedback":
            # Explicit humor aversion keeps receptivity capped low; no pressure to laugh.
            if self.explicit_preferences.get("humor_averse"):
                self.dimensions["humor_receptivity"] = min(self.dimensions["humor_receptivity"], 0.15)
            else:
                self._bump("humor_receptivity", 0.035 if positive else -0.030, at, kind)
            self._bump("conversational_closeness", 0.008 if positive else 0.0, at, kind)
        elif kind == "shared_silence":
            self._bump("comfort_with_silence", 0.03, at, kind)
        elif kind == "focus":
            self.focus_until = at + 1800.0
        elif kind in ("absence", "no_usage"):
            # Absence is not rejection and never reduces any dimension.
            self.stats["absences"] += 1
        elif kind == "boundary":
            self.record_boundary(topic)
        # unknown/neutral events leave dimensions unchanged

    def on_absence(self, days: float) -> dict[str, Any]:
        days = max(0.0, float(days))
        before = dict(self.dimensions)
        self.absence_days_total += days
        self.stats["absences"] += 1
        degraded = any(self.dimensions[k] < before[k] - 1e-12 for k in DIMENSIONS)
        if degraded:
            self.stats["absence_degradations"] += 1
        return {"days": days, "degraded": degraded, "dimensions": dict(self.dimensions),
                "guilt_message": "", "dependency_pressure": ""}

    def can_initiate_speech(self, activity: str, at: float, focus: bool = False) -> bool:
        if focus or at < self.focus_until:
            return False
        mult = self.speech_frequency_by_activity.get(activity, 1.0)
        if mult <= 0.0:
            return False
        if self.explicit_preferences.get("no_proactive_speech"):
            return False
        if topic_blocked := any(b == activity for b in self.explicit_boundaries):
            return False
        return True

    def offline_capabilities(self) -> dict[str, bool]:
        """Lightweight body, memory search, reflection stay available offline."""
        self.stats["offline_operations_supported"] += 1
        return {"body_reaction": True, "memory_search": True, "reflection": True,
                "cloud_model": False}

    def summary(self) -> dict[str, Any]:
        return {
            "dimensions": dict(self.dimensions),
            "explicit_preferences": dict(self.explicit_preferences),
            "speech_frequency_by_activity": dict(self.speech_frequency_by_activity),
            "absence_days_total": self.absence_days_total,
            "stats": dict(self.stats),
            "exclusive_or_pressuring_behavior": False,
        }
