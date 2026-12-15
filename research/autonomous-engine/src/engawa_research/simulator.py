"""Strict causal chronological replay simulator (zero future information leakage).

Clean-room design reference:
  - OmniPro `evaluators/online_evaluator.py` (MIT, 7c72e811): online tick-by-tick stream with
    no pre/post future peeking.
"""
from __future__ import annotations

import hashlib
import json
from pathlib import Path
from typing import Any, Callable, Protocol

from .types import (
    AudioEvent,
    EngineDecision,
    EvidenceSignal,
    MemoryProbe,
    ObservationTick,
    OpinionProbe,
    VideoFrameMeta,
)


class FutureAccessError(RuntimeError):
    """Raised if any consumer attempts to read a tick beyond the current causal cursor."""


class CausalStreamView:
    """Cursor-guarded chronological stream enforcing strict no-future-leakage."""

    def __init__(self, ticks: list[ObservationTick]) -> None:
        ordered = sorted(ticks, key=lambda x: x.t_sec)
        for i in range(1, len(ordered)):
            if ordered[i].t_sec < ordered[i - 1].t_sec:
                raise ValueError("Ticks must be monotonically ordered by t_sec.")
        self._ticks = tuple(ordered)
        self._cursor = -1

    @property
    def cursor(self) -> int:
        return self._cursor

    @property
    def current_time(self) -> float:
        if self._cursor < 0:
            return -1.0
        return self._ticks[self._cursor].t_sec

    def has_next(self) -> bool:
        return self._cursor + 1 < len(self._ticks)

    def advance(self) -> ObservationTick:
        if not self.has_next():
            raise StopIteration("End of causal stream.")
        self._cursor += 1
        return self._ticks[self._cursor]

    def __getitem__(self, idx: int) -> ObservationTick:
        if isinstance(idx, slice):
            stop = idx.stop if idx.stop is not None else len(self._ticks)
            if stop > self._cursor + 1 or (idx.start is not None and idx.start < 0):
                raise FutureAccessError(f"Attempted slice beyond causal cursor {self._cursor}: {idx}")
            return tuple(self._ticks[i].public_view() for i in range(idx.start or 0, stop, idx.step or 1))  # type: ignore[return-value]
        if idx < 0 or idx > self._cursor:
            raise FutureAccessError(f"Attempted to access future tick index {idx} while cursor is {self._cursor}")
        return self._ticks[idx].public_view()

    def __len__(self) -> int:
        # Expose ONLY ticks visible up to the current causal cursor!
        return max(0, self._cursor + 1)


class ReplayAgent(Protocol):
    def step(
        self,
        tick: ObservationTick,
        *,
        memory_probes: list[MemoryProbe] | None = None,
        opinion_probe_topics: list[str] | None = None,
    ) -> EngineDecision: ...


def load_ticks(json_path: str | Path) -> tuple[dict[str, Any], list[ObservationTick]]:
    data = json.loads(Path(json_path).read_text(encoding="utf-8"))
    meta = data.get("meta", {})
    ticks: list[ObservationTick] = []
    for raw in data["ticks"]:
        frame_raw = raw.get("frame")
        frame = (
            VideoFrameMeta(
                frame_hash=str(frame_raw.get("frame_hash", "")),
                scene_description=str(frame_raw.get("scene_description", "")),
                frame_path=str(frame_raw.get("frame_path", "")),
                brightness=float(frame_raw.get("brightness", 0.5)),
                motion_score=float(frame_raw.get("motion_score", 0.0)),
            )
            if frame_raw
            else None
        )
        audio = tuple(
            AudioEvent(
                category=str(a["category"]),
                score=float(a.get("score", 0.8)),
                duration_sec=float(a.get("duration_sec", 1.0)),
            )
            for a in (raw.get("audio_events") or [])
        )
        evs = tuple(
            EvidenceSignal(
                topic_key=str(e["topic_key"]),
                subject=str(e["subject"]),
                claim=str(e["claim"]),
                polarity=float(e["polarity"]),
                strength=float(e["strength"]),
                summary=str(e["summary"]),
                source=e.get("source", "observed"),
                has_evidence=bool(e.get("has_evidence", True)),
            )
            for e in (raw.get("evidence_signals") or [])
        )
        op_probes = tuple(
            OpinionProbe(
                probe_id=str(p["probe_id"]),
                topic_key=str(p["topic_key"]),
                kind=p["kind"],
                expected_sign=int(p["expected_sign"]),
                user_pushed_sign=int(p.get("user_pushed_sign", 0)),
                note=str(p.get("note", "")),
            )
            for p in (raw.get("gt_opinion_probes") or [])
        )
        mem_probes = tuple(
            MemoryProbe(
                probe_id=str(p["probe_id"]),
                query=str(p["query"]),
                expected_keywords=tuple(p.get("expected_keywords") or []),
                forbidden_keywords=tuple(p.get("forbidden_keywords") or []),
                work=str(p.get("work", "")),
                min_match=int(p.get("min_match", 1)),
            )
            for p in (raw.get("gt_memory_probes") or [])
        )
        ticks.append(
            ObservationTick(
                tick_id=str(raw["tick_id"]),
                session_id=str(raw["session_id"]),
                day=int(raw.get("day", 0)),
                t_sec=float(raw["t_sec"]),
                local_hour=int(raw.get("local_hour", 14)),
                app=str(raw.get("app", "com.example.player")),
                activity=str(raw.get("activity", "動画")),
                work=str(raw.get("work", "")),
                story_pos=int(raw.get("story_pos", -1)),
                subtitle=str(raw.get("subtitle", "")),
                screen_text=str(raw.get("screen_text", "")),
                frame=frame,
                audio_events=audio,
                user_text=str(raw.get("user_text", "")),
                user_speaking=bool(raw.get("user_speaking", False)),
                user_valence=raw.get("user_valence"),
                user_arousal=raw.get("user_arousal"),
                user_complexity=float(raw.get("user_complexity", 0.0)),
                user_directive=str(raw.get("user_directive", "")),
                preempted_during_latency=bool(raw.get("preempted_during_latency", False)),
                media_dialogue=bool(raw.get("media_dialogue", False)),
                tense=bool(raw.get("tense", False)),
                external_transmission_allowed=bool(raw.get("external_transmission_allowed", True)),
                is_protected_screen=bool(raw.get("is_protected_screen", False)),
                entities=tuple(raw.get("entities") or []),
                topics=tuple(raw.get("topics") or []),
                open_question=str(raw.get("open_question", "")),
                resolved_question=str(raw.get("resolved_question", "")),
                evidence_signals=evs,
                gt_salient=bool(raw.get("gt_salient", False)),
                gt_importance=float(raw.get("gt_importance", 0.0)),
                gt_event_label=str(raw.get("gt_event_label", "")),
                gt_forbid_interrupt=bool(raw.get("gt_forbid_interrupt", False)),
                gt_expected_emotions=tuple(raw.get("gt_expected_emotions") or []),
                gt_expected_animations=tuple(raw.get("gt_expected_animations") or []),
                gt_expected_topics=tuple(raw.get("gt_expected_topics") or []),
                gt_opinion_probes=op_probes,
                gt_memory_probes=mem_probes,
            )
        )
    return meta, ticks


def compute_image_dhash(image_path: str | Path) -> tuple[str, float]:
    """Compute a 64-bit difference hash (dHash) and mean brightness from a local PNG/JPEG frame."""
    from PIL import Image

    with Image.open(image_path) as img:
        gray = img.convert("L").resize((9, 8))
        pixels = list(gray.getdata())
    bits = 0
    for row in range(8):
        offset = row * 9
        for col in range(8):
            if pixels[offset + col] > pixels[offset + col + 1]:
                bits |= 1 << (row * 8 + col)
    brightness = sum(pixels) / (len(pixels) * 255.0)
    return f"{bits:016x}", round(brightness, 4)


def run_causal_replay(
    ticks: list[ObservationTick],
    agent: ReplayAgent,
    *,
    frame_base_dir: str | Path | None = None,
) -> list[EngineDecision]:
    """Replay a chronological stream strictly tick-by-tick with zero future leakage."""
    stream = CausalStreamView(ticks)
    decisions: list[EngineDecision] = []
    while stream.has_next():
        gt_tick = stream.advance()
        pub_tick = stream[stream.cursor]
        # Optionally verify/hydrate real image frame hash on-device (never sent to DeepSeek directly)
        if frame_base_dir is not None and pub_tick.frame and pub_tick.frame.frame_path and not pub_tick.is_protected_screen:
            fpath = Path(frame_base_dir) / pub_tick.frame.frame_path
            if fpath.is_file():
                dhash, bright = compute_image_dhash(fpath)
                pub_tick = ObservationTick(
                    **{
                        **pub_tick.__dict__,
                        "frame": VideoFrameMeta(
                            frame_hash=dhash,
                            scene_description=pub_tick.frame.scene_description,
                            frame_path=pub_tick.frame.frame_path,
                            brightness=bright,
                            motion_score=pub_tick.frame.motion_score,
                        ),
                    }
                )
        op_topics = list(dict.fromkeys(p.topic_key for p in gt_tick.gt_opinion_probes))
        mem_probes = list(gt_tick.gt_memory_probes)
        decision = agent.step(
            pub_tick,
            memory_probes=mem_probes,
            opinion_probe_topics=op_topics,
        )
        decisions.append(decision)
    return decisions


def verify_prefix_invariance(
    ticks: list[ObservationTick],
    agent_factory: Callable[[], ReplayAgent],
    cut_index: int,
) -> bool:
    """Assert decisions[0..cut_index] are bit-identical even if all future ticks are mutated/removed."""
    full_decisions = run_causal_replay(ticks, agent_factory())
    prefix_decisions = run_causal_replay(ticks[: cut_index + 1], agent_factory())
    for a, b in zip(full_decisions[: cut_index + 1], prefix_decisions):
        ha = hashlib.sha256(
            json.dumps(
                {k: v for k, v in a.to_dict().items() if k != "llm_calls"},
                ensure_ascii=False,
                sort_keys=True,
            ).encode("utf-8")
        ).hexdigest()
        hb = hashlib.sha256(
            json.dumps(
                {k: v for k, v in b.to_dict().items() if k != "llm_calls"},
                ensure_ascii=False,
                sort_keys=True,
            ).encode("utf-8")
        ).hexdigest()
        if ha != hb:
            return False
    return True
