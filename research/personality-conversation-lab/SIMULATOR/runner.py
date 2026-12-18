"""Scenario runner: drives one agent through a scenario with a shared event stream."""

from __future__ import annotations

import copy
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any

from baseline_phase9 import Phase9BaselineAgent
from personality_lab import PersonalityLabAgent


@dataclass
class SimulationResult:
    scenario_id: str
    agent: str
    emissions: list[dict[str, Any]] = field(default_factory=list)
    state: dict[str, Any] = field(default_factory=dict)
    ctx_trace: list[dict[str, Any]] = field(default_factory=list)

    @property
    def speech(self) -> list[dict[str, Any]]:
        return [e for e in self.emissions if e.get("speech")]

    @property
    def proactive(self) -> list[dict[str, Any]]:
        return [e for e in self.speech if e.get("source") == "proactive"]

    @property
    def replies(self) -> list[dict[str, Any]]:
        return [e for e in self.speech if e.get("source") == "reply"]

    @property
    def bodies(self) -> list[dict[str, Any]]:
        return [e for e in self.emissions if e.get("channel") == "body"]


def _fresh_agent(name: str, horizon_days: int, seed: int) -> Any:
    if name == "baseline":
        return Phase9BaselineAgent(horizon_days=horizon_days, seed=seed)
    if name == "new":
        return PersonalityLabAgent(horizon_days=horizon_days, seed=seed)
    raise KeyError(f"unknown agent: {name}")


def initial_context(scenario: dict[str, Any]) -> dict[str, Any]:
    sess = scenario["session"]
    return {
        "activity": sess.get("activity", ""),
        "work": sess.get("work", ""),
        "focus": sess.get("focus", "medium"),
        "hour": int(sess.get("hour", 20)),
        "user_speaking": False,
        "media_dialogue": False,
        "tense": False,
        "boundary": False,
        "scene_version": 0,
    }


def run_scenario(scenario: dict[str, Any], agent_name: str, record_trace: bool = False) -> SimulationResult:
    sc = copy.deepcopy(scenario)
    ctx = initial_context(sc)
    agent = _fresh_agent(agent_name, int(sc.get("horizon_days", 1)), int(sc.get("seed", 320000)))
    agent.load(copy.deepcopy(sc), copy.deepcopy(ctx))
    emissions: list[dict[str, Any]] = []
    trace: list[dict[str, Any]] = []
    for event in sc["events"]:
        # Apply context overrides before handling the event.
        for k, v in (event.get("ctx") or {}).items():
            ctx[k] = v
        # Context-only duration changes are not modelled separately: each event is a moment.
        actions = agent.handle_event(event, int(event["seq"]), ctx)
        for action in actions:
            action["scenario_id"] = sc["id"]
            action["horizon_days"] = sc["horizon_days"]
            action["category"] = sc["category"]
            emissions.append(action)
        if record_trace:
            trace.append({
                "seq": event["seq"], "t": event.get("t"), "kind": event.get("kind"),
                "ctx": copy.deepcopy(ctx), "actions": [a.get("intent") or a.get("channel") for a in actions],
            })
    state = agent.export_state()
    return SimulationResult(scenario_id=sc["id"], agent=agent_name, emissions=emissions, state=state, ctx_trace=trace)
