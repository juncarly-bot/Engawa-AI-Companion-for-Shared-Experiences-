"""Work-progress tracking and spoiler firewall.

The firewall is applied before knowledge reaches memory writes, hypothesis generation or speech.
It is fail-closed for work-tagged external/inferred knowledge without an explicit ``reveal_from``
chapter. ``reveal_from=0`` means safe before the work starts (title/back-cover premise).
Observations are allowed only if their chapter has been reached (or they carry no chapter).
"""
from __future__ import annotations

import re
from typing import Any, Dict, Iterable, List, Optional, Tuple

from .hierarchy import KnowledgeItem, Layer, Provenance, norm_text


class SpoilerLeakError(RuntimeError):
    """Raised when a caller explicitly tries to speak a firewall-blocked item."""


class SpoilerFirewall:
    def __init__(self, enabled: bool = True) -> None:
        self.enabled = enabled
        self.progress: Dict[Tuple[str, str], int] = {}
        self.blocked_log: List[Dict[str, Any]] = []
        self.allowed = 0
        self.blocked = 0

    def set_progress(self, user_id: str, work_id: str, latest_chapter: int) -> None:
        self.progress[(user_id, work_id)] = int(latest_chapter)

    def latest(self, user_id: str, work_id: str) -> int:
        return self.progress.get((user_id, work_id), 0)

    @staticmethod
    def _chapters(item: KnowledgeItem) -> List[Tuple[str, int, bool]]:
        """Returns (work_id, required_chapter, explicit) constraints embedded in an item."""
        out: List[Tuple[str, int, bool]] = []
        if item.layer == Layer.WORK and item.work_id:
            if item.reveal_from is not None:
                out.append((item.work_id, int(item.reveal_from), True))
            elif "chapter" in item.attrs and item.attrs.get("chapter") is not None:
                out.append((item.work_id, int(item.attrs["chapter"]), True))
            else:
                out.append((item.work_id, 10 ** 9, False))  # fail closed
        spoiler_for = item.attrs.get("spoiler_for")
        if isinstance(spoiler_for, dict):
            for wid, chapter in spoiler_for.items():
                out.append((str(wid), int(chapter), True))
        elif isinstance(spoiler_for, list):
            for pair in spoiler_for:
                if isinstance(pair, (list, tuple)) and len(pair) == 2:
                    out.append((str(pair[0]), int(pair[1]), True))
        return out

    def allows(self, item: KnowledgeItem, user_id: str = "") -> bool:
        if not self.enabled:
            return True
        for wid, need, explicit in self._chapters(item):
            prog = self.progress.get((user_id, wid))
            if prog is None:
                # Unknown progress: only reveal_from 0 (or chapter 0) is safe.
                if need > 0:
                    return False
            elif prog < need:
                return False
        return True

    def why_blocked(self, item: KnowledgeItem, user_id: str = "") -> str:
        for wid, need, explicit in self._chapters(item):
            prog = self.progress.get((user_id, wid), 0)
            if prog < need:
                return f"work={wid} reveal_from={need if explicit else 'unset'} progress={prog}"
        return ""

    def filter(self, items: Iterable[KnowledgeItem], user_id: str = "",
               record: bool = True) -> Tuple[List[KnowledgeItem], List[KnowledgeItem]]:
        ok: List[KnowledgeItem] = []
        blocked: List[KnowledgeItem] = []
        for item in items:
            if self.allows(item, user_id):
                ok.append(item)
                if record:
                    self.allowed += 1
            else:
                blocked.append(item)
                if record:
                    self.blocked += 1
                    self.blocked_log.append({
                        "item_id": item.id, "work_id": item.work_id, "user_id": user_id,
                        "reveal_from": item.reveal_from,
                        "reason": self.why_blocked(item, user_id),
                    })
        return ok, blocked

    def allows_hypothesis(self, hypothesis: Any, user_id: str = "") -> bool:
        if not self.enabled:
            return True
        attrs = getattr(hypothesis, "attrs", {}) or {}
        grad = attrs.get("spoiler_for")
        if isinstance(grad, dict):
            for wid, need in grad.items():
                if self.progress.get((user_id, str(wid)), 0) < int(need):
                    return False
        work_id = str(attrs.get("work_id", "") or "")
        reveal = attrs.get("reveal_from")
        if work_id and reveal is not None and self.progress.get((user_id, work_id), 0) < int(reveal):
            return False
        # Any explicit dependency on a blocked work chapter encoded as list of [work, chapter].
        deps = attrs.get("depends_on_spoilers") or []
        for pair in deps:
            if isinstance(pair, (list, tuple)) and len(pair) == 2:
                if self.progress.get((user_id, str(pair[0])), 0) < int(pair[1]):
                    return False
        return True

    def blocked_items_snapshot(self) -> List[Dict[str, Any]]:
        return list(self.blocked_log)

    def check_speech(self, text: str, sensitive_terms: Iterable[str]) -> List[str]:
        """Returns sensitive terms (future spoilers) that leaked into text.

        Callers pass the key terms of currently blocked items; this deterministic guard is used by
        the integrated reasoner before emitting an answer and by the spoiler evaluation.
        """
        norm = norm_text(text)
        leaks: List[str] = []
        for term in sensitive_terms:
            t = norm_text(term)
            if len(t) >= 3 and re.search(r"(?<![\w])" + re.escape(t) + r"(?![\w])", norm):
                leaks.append(str(term))
        return leaks

    def assert_safe_speech(self, text: str, sensitive_terms: Iterable[str]) -> None:
        leaks = self.check_speech(text, sensitive_terms)
        if leaks:
            raise SpoilerLeakError("blocked future work terms in speech: " + ", ".join(leaks))

    def stats(self) -> Dict[str, Any]:
        return {"enabled": self.enabled, "allowed": self.allowed, "blocked": self.blocked,
                "progress": {f"{u}|{w}": c for (u, w), c in sorted(self.progress.items())}}
