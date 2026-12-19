"""Engawa Personality & Shared Memory Lab — core schema and tokenization.

Pure-Python, CPU-first research utilities. No external paid APIs are used.
Japanese text is handled with Unicode-normalized char bigrams + Latin word tokens.
"""
from __future__ import annotations

import hashlib
import json
import math
import re
import unicodedata
from dataclasses import dataclass, field, asdict
from typing import Any, Iterable

LAB_VERSION = "psm-gpu-lab-v1"


def clamp(v: float, lo: float = 0.0, hi: float = 1.0) -> float:
    try:
        x = float(v)
    except Exception:
        return lo
    if not math.isfinite(x):
        return lo
    return max(lo, min(hi, x))


def sigmoid(x: float) -> float:
    if x >= 0:
        z = math.exp(-x)
        return 1.0 / (1.0 + z)
    z = math.exp(x)
    return z / (1.0 + z)


def stable_hash(s: str, mod: int = 2**31 - 1) -> int:
    return int(hashlib.blake2b(s.encode("utf-8"), digest_size=8).hexdigest(), 16) % mod


_WORD_RE = re.compile(r"[a-z0-9_]+")
_CJK_RUN_RE = re.compile(r"[\u3040-\u30ff\u3400-\u9fff\uac00-\ud7af]+")


def normalize_text(text: str) -> str:
    if not text:
        return ""
    return unicodedata.normalize("NFKC", str(text)).lower().strip()


def tokenize(text: str) -> list[str]:
    """Deterministic lexical tokens for Japanese/multilingual text.

    - Latin words/numbers are kept as w:<word> (light plural stemming).
    - CJK/kana runs produce unigrams (u:) and bigrams (b:).
    """
    s = normalize_text(text)
    toks: list[str] = []
    for m in _WORD_RE.finditer(s):
        w = m.group(0)
        if len(w) >= 2 or w.isdigit():
            if len(w) > 3 and w.endswith("s"):
                w = w[:-1]
            toks.append("w:" + w)
    for run in _CJK_RUN_RE.findall(s):
        for ch in run:
            toks.append("u:" + ch)
        for i in range(max(0, len(run) - 1)):
            toks.append("b:" + run[i : i + 2])
    # keep single-character meaningful digits/latin too
    for ch in s:
        if ch.isdigit():
            toks.append("d:" + ch)
    return toks


def token_text(text: str) -> str:
    """Space-joined token string suitable for SQLite FTS5."""
    return " ".join(tokenize(text))


def sha256_text(text: str) -> str:
    return hashlib.sha256(text.encode("utf-8")).hexdigest()


def jdump(obj: Any) -> str:
    return json.dumps(obj, ensure_ascii=False, sort_keys=True, separators=(",", ":"))


def write_jsonl(path: str, rows: Iterable[dict]) -> int:
    n = 0
    with open(path, "w", encoding="utf-8", newline="\n") as f:
        for r in rows:
            f.write(json.dumps(r, ensure_ascii=False) + "\n")
            n += 1
    return n


def read_jsonl(path: str) -> list[dict]:
    out = []
    with open(path, "r", encoding="utf-8") as f:
        for line in f:
            line = line.strip()
            if line:
                out.append(json.loads(line))
    return out


@dataclass
class MemoryRecord:
    id: int
    persona_id: str
    session_id: str
    day: float
    ts: float
    kind: str
    text: str
    activity: str = "雑談"
    work: str = ""
    entities: list[str] = field(default_factory=list)
    source: str = "simulation"
    status: str = "active"  # active | superseded | deleted
    importance: float = 0.5
    confidence: float = 0.8
    valence: float = 0.0
    arousal: float = 0.3
    emotion_intensity: float = 0.3
    pinned: bool = False
    recall_count: int = 0
    last_recalled_day: float = -1.0
    supersedes: int | None = None
    valid_from: float = 0.0
    valid_to: float | None = None
    tags: list[str] = field(default_factory=list)
    joke_id: str | None = None
    meta: dict[str, Any] = field(default_factory=dict)
    embedding: list[float] | None = None

    def to_dict(self, include_embedding: bool = False) -> dict:
        d = asdict(self)
        if not include_embedding:
            d.pop("embedding", None)
        return d

    @staticmethod
    def from_dict(d: dict) -> "MemoryRecord":
        allowed = {f.name for f in MemoryRecord.__dataclass_fields__.values()}
        return MemoryRecord(**{k: v for k, v in d.items() if k in allowed})


PERSONA_SEEDS: list[dict[str, Any]] = [
    {"id": "p01_game", "label": "ゲーム中心・冗談好き", "activity": "ゲーム", "humor_pref": 0.85, "humor_aversion": 0.05, "talkiness": 0.7, "focus": 0.25, "absence_days": [], "shift_day": None},
    {"id": "p02_anime", "label": "アニメ中心・内輪ネタ歓迎", "activity": "動画", "humor_pref": 0.8, "humor_aversion": 0.05, "talkiness": 0.65, "focus": 0.3, "absence_days": [], "shift_day": None},
    {"id": "p03_reading", "label": "読書中心・静かな相棒", "activity": "読書", "humor_pref": 0.45, "humor_aversion": 0.35, "talkiness": 0.35, "focus": 0.75, "absence_days": [], "shift_day": None},
    {"id": "p04_study", "label": "勉強中心・短い励まし", "activity": "勉強", "humor_pref": 0.4, "humor_aversion": 0.4, "talkiness": 0.35, "focus": 0.8, "absence_days": [], "shift_day": None},
    {"id": "p05_mixed", "label": "混合型・バランス", "activity": "混合", "humor_pref": 0.65, "humor_aversion": 0.15, "talkiness": 0.55, "focus": 0.4, "absence_days": [], "shift_day": None},
    {"id": "p06_chatty", "label": "会話好き・質問多め", "activity": "雑談", "humor_pref": 0.7, "humor_aversion": 0.1, "talkiness": 0.85, "focus": 0.2, "absence_days": [], "shift_day": None},
    {"id": "p07_humor_averse", "label": "冗談を好まない・明示拒否あり", "activity": "混合", "humor_pref": 0.1, "humor_aversion": 0.85, "talkiness": 0.5, "focus": 0.4, "absence_days": [], "shift_day": None},
    {"id": "p08_pref_shift", "label": "好みが途中で変化", "activity": "動画", "humor_pref": 0.6, "humor_aversion": 0.2, "talkiness": 0.6, "focus": 0.3, "absence_days": [], "shift_day": 120},
    {"id": "p09_long_absence", "label": "長期不在（30日）", "activity": "混合", "humor_pref": 0.65, "humor_aversion": 0.15, "talkiness": 0.55, "focus": 0.3, "absence_days": [150, 179], "shift_day": None},
    {"id": "p10_correction", "label": "記憶訂正・削除を行う", "activity": "動画", "humor_pref": 0.75, "humor_aversion": 0.1, "talkiness": 0.6, "focus": 0.3, "absence_days": [], "shift_day": None},
    {"id": "p11_game_serious", "label": "ゲーム中心・静けさ重視", "activity": "ゲーム", "humor_pref": 0.35, "humor_aversion": 0.45, "talkiness": 0.4, "focus": 0.5, "absence_days": [], "shift_day": None},
    {"id": "p12_anime_reading", "label": "アニメと読書の混合", "activity": "混合", "humor_pref": 0.55, "humor_aversion": 0.2, "talkiness": 0.5, "focus": 0.55, "absence_days": [], "shift_day": 200},
]


def get_persona(pid: str) -> dict[str, Any]:
    for p in PERSONA_SEEDS:
        if p["id"] == pid:
            return p
    raise KeyError(pid)
