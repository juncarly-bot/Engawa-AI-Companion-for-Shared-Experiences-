"""Text normalisation and lightweight Japanese/English similarity utilities (stdlib only).

The same tokenisation rules are mirrored in the Java port so that
Python and Java produce comparable scene-graph / retrieval results.
"""
from __future__ import annotations

import re
import unicodedata
from typing import Iterable

ABSTAIN_PHRASES = (
    "判断できない", "判断ができない", "わからない", "分からない", "不明", "特定できない",
    "確認できない", "確定できない", "まだわからない", "まだ分からない", "保留", "未解決",
    "cannot judge", "cannot be determined", "unknown", "undetermined", "insufficient evidence",
)

def normalize(text: str | None) -> str:
    if not text:
        return ""
    t = unicodedata.normalize("NFKC", str(text)).lower()
    t = re.sub(r"[\s\u3000]+", " ", t).strip()
    return t

def _is_east_asian(ch: str) -> bool:
    o = ord(ch)
    return (0x4E00 <= o <= 0x9FFF) or (0x3040 <= o <= 0x30FF) or (0xAC00 <= o <= 0xD7AF) or o == 0x30FC

def tokens(text: str | None) -> list[str]:
    """CJK character bigrams (+ unigrams for single chars) and lowercase Latin/digit words."""
    out: list[str] = []
    t = normalize(text)
    latin: list[str] = []
    cjk: list[str] = []
    def flush() -> None:
        if latin:
            out.append("".join(latin))
            latin.clear()
        if cjk:
            s = "".join(cjk)
            if len(s) == 1:
                out.append(s)
            else:
                out.extend(s[i:i + 2] for i in range(len(s) - 1))
            cjk.clear()
    for ch in t:
        if _is_east_asian(ch):
            flush()
            cjk.append(ch)
        elif ch.isalnum():
            flush()
            latin.append(ch)
        else:
            flush()
    flush()
    return out

def latin_words(text: str | None) -> list[str]:
    return [w for w in re.findall(r"[a-z0-9_]+", normalize(text)) if len(w) > 1]

def char_ngrams(text: str | None, n: int = 2) -> set[str]:
    t = re.sub(r"\s+", "", normalize(text))
    return {t[i:i + n] for i in range(max(0, len(t) - n + 1))}

def jaccard(a: Iterable[str], b: Iterable[str]) -> float:
    sa, sb = set(a), set(b)
    if not sa or not sb:
        return 0.0
    return len(sa & sb) / len(sa | sb)

def overlap_coefficient(a: Iterable[str], b: Iterable[str]) -> float:
    sa, sb = set(a), set(b)
    if not sa or not sb:
        return 0.0
    return len(sa & sb) / min(len(sa), len(sb))

def similarity(a: str | None, b: str | None) -> float:
    """Deterministic mixed lexical similarity in [0, 1] used for hint/payoff matching."""
    if not a or not b:
        return 0.0
    na, nb = normalize(a), normalize(b)
    if na == nb:
        return 1.0
    if na in nb or nb in na:
        return 0.92
    ta, tb = set(tokens(na)), set(tokens(nb))
    j = jaccard(ta, tb)
    oc = overlap_coefficient(ta, tb)
    la, lb = set(latin_words(na)), set(latin_words(nb))
    lj = jaccard(la, lb) if la and lb else 0.0
    cg = jaccard(char_ngrams(na, 2), char_ngrams(nb, 2))
    return max(j, 0.75 * oc, 0.85 * lj, 0.6 * cg)

def canonical_value(value) -> str:
    if value is None:
        return ""
    v = unicodedata.normalize("NFKC", str(value)).strip()
    v = re.sub(r"\s+", " ", v)
    return v

def strip_quotes(text: str) -> str:
    t = text.strip()
    for l, r in (("「", "」"), ("『", "』"), ("\"", "\""), ("'", "'"), ("（", "）"), ("(", ")")):
        if t.startswith(l) and t.endswith(r):
            t = t[1:-1].strip()
    return t

def quoted_spans(text: str) -> list[str]:
    return re.findall(r"[「『\"]([^」』\"]+)[」』\"]", text or "")

def is_abstain_text(text: str | None) -> bool:
    t = normalize(text)
    return any(normalize(p) == t or normalize(p) in t for p in ABSTAIN_PHRASES)

def split_sentences(text: str | None) -> list[str]:
    t = (text or "").replace("\r", "\n")
    parts = re.split(r"(?<=[。．.!?！？])\s*|\n+", t)
    return [p.strip() for p in parts if p and p.strip()]

def bigram_vector(text: str | None) -> dict[str, int]:
    v: dict[str, int] = {}
    for tok in tokens(text):
        v[tok] = v.get(tok, 0) + 1
    return v
