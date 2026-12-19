"""Conservative cue extraction from free text (used for long-video teacher events and
any unstructured observation).  Extracted causal links are tagged ``implicit=True``
and start as low-prior candidates; they are never treated as confirmed causality.
"""
from __future__ import annotations

import re
from typing import Any

from .text import canonical_value, strip_quotes

_CAUSAL_PATTERNS: list[tuple[str, str, int, int]] = [
    # (name, regex, cause_group, effect_group) — group numbers refer to match groups
    ("leads_to", r"(.{4,90}?)\s+(?:leads? to|led to|results? in|resulted in|gives? rise to|triggers?|causes?|caused|produces?|produced)\s+(.{3,120})", 1, 2),
    ("affects", r"(.{3,60}?)\s+(?:affects?|affected|influences?|impacts?)\s+(.{3,100})", 1, 2),
    ("because", r"(.{3,120}?)\s+(?:because(?: of)?|due to|owing to|as a result of)\s+(.{3,100})", 2, 1),
    ("therefore", r"(.{3,100}?)\s*(?:;|,)?\s*(?:therefore|thus|hence|consequently|so)\s+(.{3,120})", 1, 2),
    ("if_then", r"\bif\s+(.{3,80}?)\s*,?\s*then\s+(.{3,100})", 1, 2),
    ("in_order_to", r"(.{3,90}?)\s+in order to\s+(.{3,90})", 2, 1),
    ("so_that", r"(.{3,90}?)\s+so that\s+(.{3,90})", 1, 2),
]
_JP_CAUSAL = [
    ("jp_node", r"(.{2,40}?)(?:ので|ため|によって|が原因で|が理由で)(.{2,50}?)", None),
    ("jp_cause", r"(.{2,40}?)(?:が|は)(.{2,40}?)を(?:引き起こ|起こ|招い|もたらし|生じさせ)", None),
]

_TEMPORAL_ONLY_CUES = ("then", "after", "before", "while", "when", "during", "later", "subsequently", "next")


def _clean_span(s: str) -> str:
    s = canonical_value(s)
    s = re.sub(r"^(?:and|but|that|which|who|the fact that|speaker claims|host explains)\s+", "", s, flags=re.I)
    s = strip_quotes(s).strip(" ,.;:!?()[]\"'")
    return s


def extract_causal_candidates(text: str) -> list[dict[str, Any]]:
    """Return implicit causal-claim attribute dicts extracted from text."""
    out: list[dict[str, Any]] = []
    if not text:
        return out
    sent = re.sub(r"\s+", " ", text.strip())
    for name, pat, cg, eg in _CAUSAL_PATTERNS:
        for m in re.finditer(pat, sent, flags=re.I):
            cause = _clean_span(m.group(cg))
            effect = _clean_span(m.group(eg))
            if len(cause) < 2 or len(effect) < 2 or cause.lower() == effect.lower():
                continue
            out.append({"cause": cause, "effect": effect, "claim_type": "cause", "polarity": "support",
                        "implicit": True, "cue_pattern": name})
            if len(out) >= 2:
                return out
    # Japanese patterns: fall back to treating the clause before the cue as effect and after as cause
    for name, pat, _ in _JP_CAUSAL:
        for m in re.finditer(pat, sent):
            g1, g2 = _clean_span(m.group(1)), _clean_span(m.group(2))
            if name == "jp_node":
                out.append({"cause": g1, "effect": g2, "claim_type": "cause", "polarity": "support",
                            "implicit": True, "cue_pattern": name})
            else:
                out.append({"cause": g2, "effect": g1, "claim_type": "cause", "polarity": "support",
                            "implicit": True, "cue_pattern": name})
            if len(out) >= 1:
                return out
    return out


def has_temporal_cue_only(text: str) -> bool:
    """True when text expresses temporal ordering without a causal connective."""
    t = (text or "").lower()
    return any(re.search(rf"\b{re.escape(c)}\b", t) for c in _TEMPORAL_ONLY_CUES) and not extract_causal_candidates(text)


def looks_like_foreshadow(text: str) -> bool:
    t = (text or "").lower()
    cues = ("hint", "foreshadow", "ominous", "mysterious", "impending", "clue", "suspicious", "伏線", "奇妙な", "不気味")
    return any(c in t for c in cues)


def looks_like_prediction(text: str) -> bool:
    t = (text or "").lower()
    cues = ("predict", "expect", "will ", "going to", "guesses", "implies", "might", "予想", "予測", "だろう", "かもしれない")
    return any(c in t for c in cues)
