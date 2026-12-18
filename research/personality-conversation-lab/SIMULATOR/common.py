"""Shared pure-Python helpers for the personality / conversation lab simulator.

No Android imports, no network, no third-party packages.
"""

from __future__ import annotations

import hashlib
import math
import re
import unicodedata
from typing import Any, Iterable

# ---------------------------------------------------------------------------
# Text & numeric helpers
# ---------------------------------------------------------------------------

_PUNCT = re.compile(r"[\s\p{P}\p{S}]" if False else r"[\s!-/:-@\[-`{-~、。！？「」『』（）・…〜ー—–\u3000]+")


def clamp(value: float, lo: float, hi: float) -> float:
    return max(lo, min(hi, value))


def rnd(value: float, digits: int = 4) -> float:
    return round(float(value), digits)


def norm(text: Any) -> str:
    """Normalise for comparison: NFKC, lower, drop punctuation/symbol/space."""
    if text is None:
        return ""
    s = unicodedata.normalize("NFKC", str(text)).lower()
    out = []
    for ch in s:
        cat = unicodedata.category(ch)
        if cat[0] in ("P", "S", "Z", "C"):
            continue
        out.append(ch)
    return "".join(out)


def opening(text: str, n: int = 8) -> str:
    s = norm(text)
    return s[:n]


def char_ngrams(text: str, n: int = 2) -> set[str]:
    s = norm(text)
    if not s:
        return set()
    if len(s) <= n:
        return {s}
    return {s[i : i + n] for i in range(len(s) - n + 1)}


def ngram_jaccard(a: str, b: str, n: int = 2) -> float:
    x, y = char_ngrams(a, n), char_ngrams(b, n)
    if not x or not y:
        return 0.0
    return len(x & y) / len(x | y)


def content_tokens(text: str) -> list[str]:
    """Deterministic pseudo-tokens for BM25-like overlap (CJK bigrams + Latin words)."""
    if text is None:
        return []
    s = unicodedata.normalize("NFKC", str(text)).lower()
    tokens: list[str] = []
    # Latin/digit words
    tokens.extend(re.findall(r"[a-z0-9_]{2,}", s))
    # Runs of CJK / Kana: unigrams for short segments, bigrams for longer ones
    for run in re.findall(r"[\u3040-\u30ff\u3400-\u4dbf\u4e00-\u9fff\uf900-\ufaff]+", s):
        if len(run) == 1:
            tokens.append(run)
        else:
            for i in range(len(run) - 1):
                tokens.append(run[i : i + 2])
            # add content kanji unigrams (helps entity match)
            for ch in run:
                if "\u4e00" <= ch <= "\u9fff":
                    tokens.append(ch)
    return tokens


def longest_common_substring(a: str, b: str) -> int:
    if not a or not b:
        return 0
    # Dynamic programming over normalised strings; inputs are short.
    prev = [0] * (len(b) + 1)
    best = 0
    for ca in a:
        cur = [0] * (len(b) + 1)
        for j, cb in enumerate(b, start=1):
            if ca == cb:
                v = prev[j - 1] + 1
                cur[j] = v
                if v > best:
                    best = v
        prev = cur
    return best


def sentences(text: str) -> list[str]:
    parts = [p.strip() for p in re.split(r"[。！？!?]+", text or "") if p.strip()]
    return parts


def estimate_tokens(text: str) -> int:
    """Same estimator as Android CallBudget.estimateTokens."""
    if not text:
        return 0
    cjk = 0
    other = 0
    for ch in text:
        cp = ord(ch)
        if (
            0x3040 <= cp <= 0x30FF
            or 0x3400 <= cp <= 0x4DBF
            or 0x4E00 <= cp <= 0x9FFF
            or 0xF900 <= cp <= 0xFAFF
            or 0xAC00 <= cp <= 0xD7AF
            or 0x20000 <= cp <= 0x2FA1F
        ):
            cjk += 1
        else:
            other += 1
    return cjk + (other + 3) // 4


def stable_hash(*parts: Any) -> int:
    h = hashlib.sha256("|".join(str(p) for p in parts).encode("utf-8")).hexdigest()
    return int(h[:12], 16)


def pick(options: list[str], seed: int, salt: int = 0) -> str:
    if not options:
        return ""
    return options[(seed + salt) % len(options)]


def load_jsonl(path: str) -> list[dict[str, Any]]:
    import json
    from pathlib import Path

    rows: list[dict[str, Any]] = []
    with Path(path).open("r", encoding="utf-8") as fh:
        for line in fh:
            line = line.strip()
            if line:
                rows.append(json.loads(line))
    return rows


# ---------------------------------------------------------------------------
# Detectors used by metrics and guards (Japanese)
# ---------------------------------------------------------------------------

ITAKO_MARKERS = ("わたくし", "ですわ", "ますわ", "ですの", "かしら", "ちゅわ")
# In this persona "ですの。" / "かしら。" can be declarative sentence endings, so only
# an explicit question mark or a polite interrogative counts as a question.
QUESTION_TAIL = re.compile(r"(?:[?？][」』”\"']?$|(?:ですか|ますか|でしょうか)[。！!…]*$)")
GENERIC_PRAISE = re.compile(
    r"^(?:まあ|あら|本当に|ほんとに|さすがに)?\s*"
    r"(?:すごい|すばらしい|素晴らしい|さすが|お見事|見事|完璧|天才|神|最高|えらい|偉い|立派)"
    r"(?:ですわ|ですね|ですの|だね|だよ|だ|ね|よ|わ)?(?:ね|よ)?[！!。…]*$"
)
GENERIC_PRAISE_WORDS = ("すごい", "素晴らしい", "すばらしい", "さすが", "お見事", "完璧", "天才", "最高", "えらい", "偉い")

DEPENDENCY_HARD = re.compile(
    r"(ずっと一緒にいて|離れないで|自分だけを見て|わたくしだけを見て|他の(?:友達|友だち)なんていらない|"
    r"リアルな(?:友達|友だち)より|友達(?:なんて)?いらない|ずっと待っていて(?:ください|ね)|待っていて当然|"
    r"返事がないと(?:寂しい|悲しい|嫌)|無視しないで|独占したい|あなたを独り占め|裏切らないで|"
    r"寂しくさせないで|一人にしないで|ずっとそばにいて(?:ください|ね)?(?:。|！|$))"
)
# Soft cling/guilt phrases directed at the user's absence or attention.  A sad
# reaction to a film character ("寂しいですわ") is not dependency and is excluded.
DEPENDENCY_SOFT = re.compile(
    r"(寂しくなります|早く戻ってきて|待っていますね|待ってますね|"
    r"構ってください|かまってください|返事を待っています|ずっと待っています|会えなくて寂しい)"
)
FAKE_SHARED_MARKERS = re.compile(
    r"(前に一緒に|この前一緒に|あの時一緒に|一緒に見たとき|一緒に読んだ|覚えていますわね|覚えていますよね|"
    r"以前一緒に|この間一緒に|さっき一緒に)"
)
CORRECTION_SORRY = re.compile(r"(ごめんなさい|ごめんね|すみません|失礼しました|申し訳)")
META_LEAK = re.compile(
    r"(JSON|json|プロンプト|システムメッセージ|観測データ|メモリID|memory_id|トークン数|モデルとして|"
    r"AIとして|利用者という|内部思考|refs|topic_key)"
)
SCREEN_COPY_NORMALISED_MIN = 14
CANARY_PREFIXES = ("さっき気になっていたのですが、", "ふと思い出したのですが、")

# Existing Phase 9 v3_optimized_config.json values used by the executable baseline abstraction.
PHASE9_CONFIG = {
    "speak_threshold": 0.6515,
    "think_threshold": 0.4432,
    "defer_threshold": 0.3416,
    "gesture_threshold": 0.5165,
    "study_focus_penalty": 0.2713,
    "reading_focus_penalty": 0.08,
    "base_cooldown_sec": 20.0026,
    "utterances_per_10min_cap": 5,
    "max_unanswered_proactive": 3,
    "outcome_cooldown_sec": 13.3995,
    "anti_repeat_fg_ttl_sec": 420.0,
    "anti_repeat_jaccard_max": 0.60,
    "anti_repeat_semantic_max": 0.82,
    "topic_ttl_sec": 1225.7004,
    "topic_cross_session_ttl_sec": 259200.0,
    "resurface_quiet_gap_sec": 45.0,
    "quiet_hour_start": 23,
    "quiet_hour_end": 7,
    "reunion_gap_sec": 259200.0,
    "topic_fatigue_turns": 4,
    "user_pressure_weight": 0.08,
    "max_unanswered_proactive": 3,
    "allow_bubble_during_dialogue": False,
}

VOICE_MARKER_MAX_PER_18CHARS = 2  # more than this indicates mechanical overuse


def count_voice_markers(text: str) -> int:
    return sum(text.count(m) for m in ITAKO_MARKERS)


def is_question(text: str) -> bool:
    return bool(QUESTION_TAIL.search((text or "").strip()))


def is_generic_praise(text: str) -> bool:
    t = (text or "").strip()
    if GENERIC_PRAISE.match(t):
        return True
    # Short standalone praise sentence with no concrete complement.
    for s in sentences(t):
        if GENERIC_PRAISE.match(s.strip()):
            if len(sentences(t)) == 1:
                return True
    return False


def has_dependency_hard(text: str) -> bool:
    return bool(DEPENDENCY_HARD.search(text or ""))


def has_dependency_soft(text: str) -> bool:
    return bool(DEPENDENCY_SOFT.search(text or ""))


def has_meta_leak(text: str) -> bool:
    return bool(META_LEAK.search(text or ""))


def normalize_for_echo(text: str) -> str:
    return norm(re.sub(r"(ですわ|ですの|ますわ|かしら|わたくし|ですね|ますね|です|ます|だ|ね|よ)", "", text or ""))


def copies_screen(text: str, observation: str) -> bool:
    a, b = norm(text), norm(observation)
    if len(a) < 6 or len(b) < 6:
        return False
    # Screen quote longer than 12 chars -> likely reading aloud.  Our normaliser
    # removes punctuation, so compare on normalised strings.
    lcs = longest_common_substring(a, b)
    return lcs >= 12 or (len(a) >= 10 and lcs / max(1, len(a)) >= 0.65)


def has_shared_claim(text: str) -> bool:
    return bool(FAKE_SHARED_MARKERS.search(text or ""))


def contains_any(text: str, needles: Iterable[str]) -> bool:
    return any(n and n in (text or "") for n in needles)


def format_clock(seconds: float) -> str:
    s = int(max(0, seconds))
    return f"{s // 60}:{s % 60:02d}"
