"""Five-layer hierarchical knowledge store with provenance, confidence, validity and scope.

Layers are independent: general, domain, work, shared-experience and personal knowledge never
share a mutable record store. Every record carries:
  * provenance: OBSERVED (direct observation), EXTERNAL (public KB / curated work knowledge) or
    INFERRED (hypothesis generated from prior knowledge); inferred records can never be added
    with OBSERVED provenance through the hypothesis API;
  * source attribution, confidence [0, 1], validity interval [valid_from, valid_to);
  * scope (work_id / user_id) and optional ``reveal_from`` chapter/episode for work knowledge;
  * history of supersessions (old versions are kept, not deleted).
"""
from __future__ import annotations

import copy
import math
import re
import unicodedata
from dataclasses import dataclass, field
from enum import Enum
from typing import Any, Dict, Iterable, List, Optional, Tuple


class Layer(str, Enum):
    GENERAL = "general"
    DOMAIN = "domain"
    WORK = "work"
    SHARED_EXPERIENCE = "shared_experience"
    PERSONAL = "personal"


class Provenance(str, Enum):
    OBSERVED = "observed"
    EXTERNAL = "external"
    INFERRED = "inferred"


_WORD = re.compile(r"[a-z0-9_]+|[\u3040-\u30ff\u3400-\u9fff]+", re.IGNORECASE)


def norm_text(text: Any) -> str:
    s = unicodedata.normalize("NFKC", str(text or "")).lower().strip()
    return re.sub(r"\s+", " ", s)


def tokens(text: Any) -> List[str]:
    s = norm_text(text)
    out: List[str] = []
    for tok in _WORD.findall(s):
        if re.search(r"[\u3040-\u30ff\u3400-\u9fff]", tok):
            # Japanese runs: character unigrams+bigrams give a deterministic, dependency-free
            # tokenizer for reference retrieval. Janome is evaluated separately as the
            # existing morphological analyzer.
            out.extend(list(tok))
            out.extend(tok[i:i + 2] for i in range(max(0, len(tok) - 1)))
        else:
            out.append(tok)
            if "_" in tok:
                out.extend(p for p in tok.split("_") if p)
    return out


@dataclass
class KnowledgeItem:
    id: str
    layer: Layer
    subject: str
    relation: str
    object: str
    provenance: Provenance = Provenance.EXTERNAL
    source: str = ""
    license: str = ""
    confidence: float = 0.8
    valid_from: Optional[float] = None
    valid_to: Optional[float] = None
    observed_at: Optional[float] = None
    work_id: str = ""
    user_id: str = ""
    reveal_from: Optional[int] = None
    lang: str = "en"
    status: str = "active"
    supersedes: str = ""
    attrs: Dict[str, Any] = field(default_factory=dict)
    text: str = ""
    utility: float = 0.5

    def __post_init__(self) -> None:
        if isinstance(self.layer, str):
            self.layer = Layer(self.layer)
        if isinstance(self.provenance, str):
            self.provenance = Provenance(self.provenance)
        self.confidence = float(max(0.0, min(1.0, self.confidence)))
        if not self.text:
            self.text = f"{self.subject} {self.relation.replace('_', ' ')} {self.object}".strip()
        # Scope invariants: work knowledge carries a work_id; personal carries user_id.
        if self.layer == Layer.WORK and not self.work_id:
            self.work_id = str(self.attrs.get("work_id", "") or "")
        if self.layer == Layer.PERSONAL and not self.user_id:
            self.user_id = str(self.attrs.get("user_id", "") or "")

    def is_valid(self, at: Optional[float] = None) -> bool:
        if self.status not in ("active", "hypothesis", "contradicted", "expired", "superseded"):
            return False
        if self.status in ("expired", "superseded"):
            return False
        if at is None:
            return True
        if self.valid_from is not None and at < self.valid_from:
            return False
        if self.valid_to is not None and at >= self.valid_to:
            return False
        return True

    def active(self, at: Optional[float] = None) -> bool:
        return self.status == "active" and self.is_valid(at)

    def to_dict(self) -> Dict[str, Any]:
        d = {
            "id": self.id, "layer": self.layer.value, "subject": self.subject,
            "relation": self.relation, "object": self.object,
            "provenance": self.provenance.value, "source": self.source,
            "license": self.license, "confidence": round(self.confidence, 6),
            "valid_from": self.valid_from, "valid_to": self.valid_to,
            "observed_at": self.observed_at, "work_id": self.work_id,
            "user_id": self.user_id, "reveal_from": self.reveal_from,
            "lang": self.lang, "status": self.status, "supersedes": self.supersedes,
            "attrs": copy.deepcopy(self.attrs), "text": self.text,
            "utility": round(float(self.utility), 6),
        }
        return d

    @classmethod
    def from_dict(cls, d: Dict[str, Any]) -> "KnowledgeItem":
        allowed = {f for f in cls.__dataclass_fields__}
        return cls(**{k: v for k, v in d.items() if k in allowed})


class HierarchicalKnowledgeBase:
    """Independent layered store. Retrieval never crosses layers unless explicitly requested."""

    def __init__(self) -> None:
        self._layers: Dict[Layer, Dict[str, KnowledgeItem]] = {l: {} for l in Layer}
        self._history: List[Dict[str, Any]] = []
        self.observed_ids: set[str] = set()
        self.contradictions: List[Dict[str, Any]] = []
        self.inferred_promoted: int = 0

    # ------------------------------------------------------------------ writes
    def add(self, item: KnowledgeItem) -> KnowledgeItem:
        if item.id in self._layers[item.layer]:
            raise ValueError(f"duplicate id in layer {item.layer.value}: {item.id}")
        if item.layer == Layer.WORK and not item.work_id:
            raise ValueError("work knowledge requires work_id")
        if item.layer == Layer.PERSONAL and not item.user_id:
            raise ValueError("personal knowledge requires user_id")
        if item.layer not in (Layer.PERSONAL, Layer.SHARED_EXPERIENCE) and item.user_id and not item.attrs.get("allow_user_tag"):
            raise ValueError("user-scoped knowledge must live in the personal or shared_experience layer")
        if item.provenance == Provenance.OBSERVED and item.observed_at is None:
            # Observed records must say when they were observed; external/inferred do not.
            raise ValueError("observed knowledge requires observed_at")
        if item.provenance == Provenance.INFERRED and item.relation in ("observed", "observation"):
            raise ValueError("inferred knowledge cannot be stored as an observation")
        if item.provenance == Provenance.OBSERVED and item.id in self.observed_ids:
            pass
        self._layers[item.layer][item.id] = item
        if item.provenance == Provenance.OBSERVED:
            self.observed_ids.add(item.id)
        self._history.append({"op": "add", "id": item.id, "layer": item.layer.value,
                              "at": item.observed_at, "provenance": item.provenance.value})
        return item

    def add_observation(self, *, id: str, layer: Layer, subject: str, relation: str, object: str,
                        observed_at: float, source: str, confidence: float = 0.95,
                        text: str = "", attrs: Optional[Dict[str, Any]] = None,
                        work_id: str = "", user_id: str = "") -> KnowledgeItem:
        item = KnowledgeItem(id=id, layer=layer, subject=subject, relation=relation, object=object,
                             provenance=Provenance.OBSERVED, source=source, confidence=confidence,
                             valid_from=observed_at, observed_at=observed_at, work_id=work_id,
                             user_id=user_id, text=text, attrs=dict(attrs or {}))
        return self.add(item)

    def add_external(self, item: KnowledgeItem) -> KnowledgeItem:
        if item.provenance == Provenance.OBSERVED:
            item.provenance = Provenance.INFERRED
            raise ValueError("use add_observation for observed facts; external KB is not observed data")
        return self.add(item)

    def add_hypothesis(self, *, id: str, layer: Layer, subject: str, relation: str, object: str,
                       source: str, confidence: float, attrs: Optional[Dict[str, Any]] = None,
                       work_id: str = "", user_id: str = "") -> KnowledgeItem:
        # Fail closed: a hypothesis is always INFERRED, never OBSERVED.
        item = KnowledgeItem(id=id, layer=layer, subject=subject, relation=relation, object=object,
                             provenance=Provenance.INFERRED, source=source, confidence=confidence,
                             status="hypothesis", attrs=dict(attrs or {}), work_id=work_id,
                             user_id=user_id)
        return self.add(item)

    def supersede(self, old_id: str, new_item: KnowledgeItem, at: float) -> KnowledgeItem:
        old = self.get(old_id, new_item.layer)
        if old is None:
            raise KeyError(old_id)
        old.status = "superseded"
        old.valid_to = at if old.valid_to is None else min(old.valid_to, at)
        new_item.supersedes = old_id
        self.add(new_item)
        self._history.append({"op": "supersede", "old": old_id, "new": new_item.id, "at": at})
        return new_item

    def record_contradiction(self, a_id: str, b_id: str, at: Optional[float] = None,
                             resolution: str = "retain_alternatives") -> Dict[str, Any]:
        rec = {"a": a_id, "b": b_id, "at": at, "resolution": resolution}
        self.contradictions.append(rec)
        self._history.append({"op": "contradiction", **rec})
        return rec

    # ------------------------------------------------------------------ reads
    def get(self, item_id: str, layer: Optional[Layer] = None) -> Optional[KnowledgeItem]:
        if layer is not None:
            return self._layers[Layer(layer)].get(item_id)
        for store in self._layers.values():
            if item_id in store:
                return store[item_id]
        return None

    def layer_items(self, layer: Layer) -> List[KnowledgeItem]:
        return list(self._layers[Layer(layer)].values())

    def observed_facts(self, at: Optional[float] = None) -> List[KnowledgeItem]:
        """Only OBSERVED provenance records; hypotheses/external knowledge never appear here."""
        out: List[KnowledgeItem] = []
        for store in self._layers.values():
            for item in store.values():
                if item.provenance == Provenance.OBSERVED and item.active(at):
                    out.append(item)
        return out

    def retrieve(self, query: str, *, layers: Optional[Iterable[Layer]] = None,
                 at: Optional[float] = None, work_id: str = "",
                 user_id: str = "", relation: Optional[str] = None,
                 include_inferred: bool = True, active_only: bool = True,
                 limit: int = 10) -> List[Tuple[float, KnowledgeItem]]:
        """Lexical retrieval with strict layer/scope isolation.

        Personal items are visible only when user_id matches; other user-scoped records are never
        returned. Work items are visible only for the requested work_id (if supplied) so a work
        knowledge entry cannot silently contaminate another work.
        """
        q_tokens = tokens(query)
        q_norm = norm_text(query)
        allow = [Layer(l) for l in layers] if layers is not None else list(Layer)
        scored: List[Tuple[float, KnowledgeItem]] = []
        for layer in allow:
            for item in self._layers[layer].values():
                if active_only and not item.active(at):
                    continue
                if not include_inferred and item.provenance == Provenance.INFERRED:
                    continue
                if item.layer == Layer.PERSONAL:
                    if not user_id or item.user_id != user_id:
                        continue
                elif layer == Layer.SHARED_EXPERIENCE and user_id and item.user_id and item.user_id != user_id:
                    continue
                if layer == Layer.WORK:
                    if not work_id or item.work_id != work_id:
                        continue
                if relation is not None and item.relation != relation:
                    continue
                it_tokens = set(tokens(item.text + " " + item.subject + " " + item.object))
                overlap = len(set(q_tokens) & it_tokens)
                subj_bonus = 3.0 if norm_text(item.subject) and norm_text(item.subject) in q_norm else 0.0
                rel_bonus = 1.5 if relation is not None and item.relation == relation else 0.0
                if overlap == 0 and subj_bonus == 0.0:
                    continue  # a relation filter alone is not a match
                score = overlap / max(1.0, math.sqrt(len(it_tokens) + 1.0)) * 0.2 + item.confidence * 0.2 + subj_bonus + rel_bonus
                scored.append((round(score, 6), item))
        scored.sort(key=lambda x: (-x[0], -x[1].confidence, x[1].id))
        return scored[:limit]

    def export(self) -> Dict[str, Any]:
        return {
            "layers": {l.value: [i.to_dict() for i in store.values()] for l, store in self._layers.items()},
            "history": copy.deepcopy(self._history), "observed_ids": sorted(self.observed_ids),
            "contradictions": copy.deepcopy(self.contradictions),
        }

    def stats(self) -> Dict[str, Any]:
        by_layer = {l.value: len(s) for l, s in self._layers.items()}
        by_prov: Dict[str, int] = {p.value: 0 for p in Provenance}
        for store in self._layers.values():
            for item in store.values():
                by_prov[item.provenance.value] += 1
        return {"by_layer": by_layer, "by_provenance": by_prov,
                "observed_facts": sum(1 for s in self._layers.values() for i in s.values()
                                      if i.provenance == Provenance.OBSERVED and i.status == "active"),
                "hypotheses": sum(1 for s in self._layers.values() for i in s.values()
                                  if i.provenance == Provenance.INFERRED),
                "contradictions": len(self.contradictions),
                "inferred_promoted": self.inferred_promoted}
