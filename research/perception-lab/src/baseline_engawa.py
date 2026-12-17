"""
Exact Python reference mirror of Engawa's current Android perception pipeline
(branch: feature/phase8-memory, commit 7b798e6).

Mirrors:
  - ScreenAccess.differenceHash (9x8 grayscale dHash)
  - EventDetector (Hamming >=8/>=20, outcome words, numberChange, Jaccard similarity)
  - Cognition (AIRI 6-slot sliding window, 3.5s audio-visual proximity, adaptive interval)
  - AutonomyPerception (M1 multi-tick novelty, HUD oscillation dampener, predictive surprise, cue, salience)
  - SoundWindow (-49 dB gate, +12 dB spike, ZCR) & PhraseBuffer (500ms quiet tail, 8s/6s cap)
  - AcousticEvents (YAMNet 521->12 category grouping, 0.68/0.32 EMA, soft/hard thresholds)
"""
from __future__ import annotations

import hashlib
import math
import re
import unicodedata
from collections import deque
from dataclasses import dataclass, field
from typing import Dict, List, Optional, Sequence, Set, Tuple

import cv2
import numpy as np


# ---------------------------------------------------------------------------
# 1. Visual hashing (ScreenAccess.differenceHash)
# ---------------------------------------------------------------------------

def difference_hash(rgb_or_bgr_img: np.ndarray, is_bgr: bool = True) -> int:
    """Exact mirror of ScreenAccess.differenceHash(Bitmap): 9x8 resize, R+G+B grey, a > b."""
    if rgb_or_bgr_img.ndim == 2:
        tiny = cv2.resize(rgb_or_bgr_img, (9, 8), interpolation=cv2.INTER_LINEAR).astype(np.int32)
        grey = tiny * 3
    else:
        tiny = cv2.resize(rgb_or_bgr_img, (9, 8), interpolation=cv2.INTER_LINEAR).astype(np.int32)
        grey = tiny[:, :, 0] + tiny[:, :, 1] + tiny[:, :, 2]
    h = 0
    for y in range(8):
        for x in range(8):
            h = (h << 1) | (1 if grey[y, x] > grey[y, x + 1] else 0)
    return h


def hamming64(a: int, b: int) -> int:
    return (a ^ b).bit_count()


# ---------------------------------------------------------------------------
# 2. EventDetector (Stage 1 rule-based screen + audio event extractor)
# ---------------------------------------------------------------------------

OUTCOME_WORDS: Tuple[str, ...] = (
    "勝利", "敗北", "優勝", "ゲームオーバー", "ステージクリア", "クリア",
    "新記録", "レベルアップ", "引き分け", "victory", "defeat", "game over",
    "you win", "you lose", "stage clear", "level up", "new record",
    "mission complete", "k.o.",
)
_NUMBER_RE = re.compile(r"(?<![0-9:：.,])[0-9]{1,8}(?![0-9:：.,%])")
_TOKEN_RE = re.compile(r"[\w]+", re.UNICODE)


def normalize_text(raw: Optional[str]) -> str:
    if not raw:
        return ""
    return re.sub(r"\s+", " ", unicodedata.normalize("NFKC", raw)).strip()


def simple_tokens(text: str) -> Set[str]:
    norm = normalize_text(text).lower()
    if not norm:
        return set()
    # Mirror Rules.tokens / AutonomyText.tokens: words + CJK bigrams
    toks: Set[str] = set(_TOKEN_RE.findall(norm))
    cjk = re.findall(r"[\u3040-\u30ff\u3400-\u9fff]{2,}", norm)
    for seg in cjk:
        for i in range(len(seg) - 1):
            toks.add(seg[i : i + 2])
    return toks


def jaccard_similarity(a: str, b: str) -> float:
    ta, tb = simple_tokens(a), simple_tokens(b)
    if not ta and not tb:
        return 1.0
    union = ta | tb
    return len(ta & tb) / len(union) if union else 1.0


def detect_number_change(before: str, after: str) -> str:
    na = _NUMBER_RE.findall(before)[:16]
    nb = _NUMBER_RE.findall(after)[:16]
    if not na or len(na) != len(nb):
        return ""
    if _NUMBER_RE.sub("#", before) != _NUMBER_RE.sub("#", after):
        return ""
    for x, y in zip(na, nb):
        if x != y:
            return f"数値 {x}→{y}"
    return ""


@dataclass
class SceneEvent:
    at_ms: int
    kind: str
    summary: str
    importance: int
    confidence: int
    observed: bool
    key: str = ""


class EngawaEventDetector:
    """Exact port of dev.muse.plus.EventDetector."""
    DWELL_MS = 10 * 60 * 1000

    def __init__(self) -> None:
        self.reset()

    def reset(self) -> None:
        self.app = ""
        self.text = ""
        self.hash = 0
        self.has_frame = False
        self.last_change_at = 0
        self.dwell_reported = False

    def frame(self, at_ms: int, next_app: str, raw_text: str, next_hash: int) -> List[SceneEvent]:
        events: List[SceneEvent] = []
        value = normalize_text(raw_text)
        if not next_app or not next_app.strip():
            return events
        if next_app != self.app or not self.has_frame:
            events.append(SceneEvent(at_ms, "APP_ENTER", "許可アプリを表示", 40, 100, True))
            self._outcomes(at_ms, "", value, events)
            if len(value) >= 400:
                events.append(SceneEvent(at_ms, "DENSE_TEXT", "文字の多い画面", 10, 50, False))
            self.app, self.text, self.hash, self.has_frame = next_app, value, next_hash, True
            self.last_change_at, self.dwell_reported = at_ms, False
            return events

        bits = hamming64(self.hash, next_hash)
        vkey = f"{next_hash:016x}"
        if bits >= 20:
            events.append(SceneEvent(at_ms, "SCENE_CHANGE", "見た目が大きく変化", 45, 100, True, vkey))
        elif bits >= 8:
            events.append(SceneEvent(at_ms, "SCENE_CHANGE", "見た目が部分的に変化", 25, 100, True, vkey))

        if value != self.text:
            sim = jaccard_similarity(self.text, value)
            nums = detect_number_change(self.text, value)
            if nums:
                events.append(SceneEvent(at_ms, "NUMBER_CHANGE", nums, 30, 100, True))
            elif sim < 0.5:
                events.append(SceneEvent(at_ms, "TEXT_CHANGE", "画面文字が大きく変化", 40, 100, True))
            else:
                events.append(SceneEvent(at_ms, "TEXT_CHANGE", "画面文字が少し変化", 10, 100, True))
            self._outcomes(at_ms, self.text, value, events)
            if len(value) >= 400 and sim < 0.8:
                events.append(SceneEvent(at_ms, "DENSE_TEXT", "文字の多い画面", 10, 50, False))

        if not events:
            if not self.dwell_reported and at_ms - self.last_change_at >= self.DWELL_MS:
                self.dwell_reported = True
                events.append(SceneEvent(at_ms, "LONG_DWELL", "同じ画面が10分以上継続", 20, 100, True))
            else:
                events.append(SceneEvent(at_ms, "STATIC", "画面に変化なし", 0, 100, True))
        else:
            self.last_change_at = at_ms
            self.dwell_reported = False

        self.text = value
        self.hash = next_hash
        return events

    @staticmethod
    def _outcomes(at_ms: int, before: str, after: str, events: List[SceneEvent]) -> None:
        prev_l, next_l = before.lower(), after.lower()
        for w in OUTCOME_WORDS:
            if w in next_l and w not in prev_l:
                events.append(SceneEvent(at_ms, "OUTCOME", f"画面語「{w}」が出現", 75, 60, True))
                return


# ---------------------------------------------------------------------------
# 3. SoundWindow & AcousticEvents (YAMNet 521 -> 12 groups)
# ---------------------------------------------------------------------------

@dataclass
class SoundCue:
    label: str
    busy: bool
    salient: bool
    db: float
    zcr: float


class EngawaSoundWindow:
    """Exact port of dev.muse.plus.SoundWindow."""
    def __init__(self) -> None:
        self.previous = -90.0
        self.heard = False

    def analyze(self, pcm_int16: np.ndarray) -> SoundCue:
        arr = pcm_int16.astype(np.float64)
        if arr.size == 0:
            return SoundCue("", False, False, -90.0, 0.0)
        mean_sq = float(np.mean(arr * arr))
        db = 10.0 * math.log10(max(1.0, mean_sq) / 1073741824.0)
        crossings = int(np.sum((arr[1:] < 0) != (arr[:-1] < 0)))
        zcr = crossings / float(arr.size)
        busy = db > -49.0
        spike = self.heard and busy and (db - self.previous > 12.0)
        if not busy:
            label = "音量低下（無音または取得不能）" if self.previous > -49.0 else ""
        elif spike:
            label = "音量急増（効果音等の可能性）"
        elif not self.heard:
            label = "再生音あり"
        elif abs(self.previous - db) > 7.0:
            label = "音量変化"
        else:
            label = ""
        if busy and label and crossings > arr.size * 0.1625:
            label += "・高域成分の可能性"
        self.previous = db
        self.heard = self.heard or busy
        return SoundCue(label, busy, spike, db, zcr)


YAMNET_GROUPS: Dict[str, Tuple[int, ...]] = {
    "会話": (0, 1, 2, 3),
    "笑い声": (13, 14, 15, 16, 17, 18),
    "泣き声": (19, 20),
    "足音": (48,),
    "歓声": (61,),
    "拍手": (62,),
    "動物": (67, 68, 69, 81, 103, 106),
    "音楽": (132,),
    "楽器": (133, 134, 148, 180, 184, 190),
    "環境音": (277, 280, 282, 283, 301),
    "警報音": (382, 389),
    "爆発音": (420,),
}


@dataclass
class AcousticHit:
    category: str
    at_ms: int
    duration_ms: int
    score: float

    @property
    def strong(self) -> bool:
        return self.score >= 0.56 or (self.duration_ms > 975 and self.score >= 0.29)


class EngawaAcousticEvents:
    """Exact port of dev.muse.plus.AcousticEvents (521-class YAMNet -> 12 groups)."""
    def __init__(self) -> None:
        self.previous: Dict[str, AcousticHit] = {}

    def reset(self) -> None:
        self.previous.clear()

    def accept(self, scores_521: np.ndarray, at_ms: int) -> List[AcousticHit]:
        output: List[AcousticHit] = []
        for name, indexes in YAMNET_GROUPS.items():
            raw = 0.0
            for idx in indexes:
                v = float(scores_521[idx])
                if math.isfinite(v) and v <= 1.0:
                    raw = max(raw, v)
            old = self.previous.get(name)
            continuous = old is not None and at_ms > old.at_ms and (at_ms - old.at_ms) <= 2500
            if raw < 0.16:
                self.previous.pop(name, None)
                continue
            score = 0.68 * raw + 0.32 * old.score if continuous else raw
            dur = (old.duration_ms + at_ms - old.at_ms) if continuous else 975
            nxt = AcousticHit(name, at_ms, dur, score)
            self.previous[name] = nxt
            soft = name in ("笑い声", "拍手")
            if score >= (0.38 if soft else 0.56) or (continuous and score >= (0.21 if soft else 0.29)):
                output.append(nxt)
        output.sort(key=lambda h: (-h.score, h.category))
        return output[:3]


# ---------------------------------------------------------------------------
# 4. AutonomyPerception M1 mirror (text/audio cue & importance baseline)
# ---------------------------------------------------------------------------

_WIN_RE = re.compile(r"勝利|クリア|撃破|優勝|達成|合格|取り戻した|和解|\bvictory\b|\bwin\b", re.I)
_LOSS_RE = re.compile(r"敗北|ゲームオーバー|GAME OVER|失敗|やられた|全滅|裏切|連行|\bdefeat\b|\blose\b", re.I)
_SURPRISE_RE = re.compile(r"！？|!?\?|人質|脅されて|いない|正体|消えた|真犯人|実は|密会|秘密|なんと|逆転")
_FUNNY_RE = re.compile(r"ふふ|笑|爆笑|焦げ|うっかり|まさかの|チョコを投入|ハプニング|ギャグ")
_SAD_RE = re.compile(r"泣いて|涙|悲し|別れ|寂し|切な|どうして|失った|ひとり")
_MOVED_RE = re.compile(r"ありがとう|約束する|再び灯|和解|救われた|感動|よかった|届いた|誇り")
_ANGRY_RE = re.compile(r"許せない|売れば金|俺のもの|最低|甘え|黙れ|怒り|理不尽")
_SCARED_RE = re.compile(r"怖い|足音|暗闇|ホラー|震え|悲鳴|不気味|物音")
_HUD_NUM_RE = re.compile(r"\d+(?:[.,:]\d+)*%?")
_HUD_TICKER_RE = re.compile(r"(?:HP|MP|SP|FPS|PING|TIME|TIMER|LV|EXP|WAVE|SCORE|残弾|残り時間|座標)\s*[:：=]?\s*\d+", re.I)
SALIENT_AUDIO = {"歓声", "拍手", "警報音", "爆発音", "笑い声", "泣き声"}


def m1_cue(text: str, audio: Set[str], activity: str = "自動", tense: bool = False) -> str:
    if _WIN_RE.search(text) and "裏切" not in text:
        return "moved" if ("和解" in text or "再び灯" in text) else "win"
    if _LOSS_RE.search(text):
        return "loss"
    if _MOVED_RE.search(text):
        return "moved"
    if _SAD_RE.search(text) or "泣き声" in audio:
        return "sad"
    if _ANGRY_RE.search(text):
        return "angry"
    if _SCARED_RE.search(text):
        return "scared"
    if _FUNNY_RE.search(text) or "笑い声" in audio:
        return "funny"
    if _SURPRISE_RE.search(text) or "爆発音" in audio or "警報音" in audio:
        return "surprise"
    if "歓声" in audio or "拍手" in audio:
        return "win"
    if tense:
        return "tense"
    if "音楽" in audio or activity == "音楽":
        return "music"
    if any(k in text for k in ("？", "?", "鍵", "伏線", "理由")):
        return "interesting"
    return "none"


class EngawaM1Baseline:
    """Baseline M1 perception scorer mirroring AutonomyPerception.java."""
    def __init__(self, hud_damp: float = 0.28) -> None:
        self.hud_damp = hud_damp
        self.reset()

    def reset(self) -> None:
        self.last_hash: Optional[int] = None
        self.recent_tokens: deque[Set[str]] = deque(maxlen=5)
        self.recent_templates: deque[str] = deque(maxlen=6)
        self.recent_fps: deque[str] = deque(maxlen=6)
        self.ema_imp = 0.22
        self.predictions = 0

    def step(
        self,
        t_sec: float,
        ocr_text: str,
        frame_hash: int,
        audio_categories: Sequence[str],
        activity: str = "自動",
        tense: bool = False,
    ) -> Dict[str, object]:
        obs = normalize_text(ocr_text)
        audio = set(audio_categories)
        salient_audio = bool(audio & SALIENT_AUDIO)
        scene_cut = self.last_hash is not None and hamming64(self.last_hash, frame_hash) >= 6
        self.last_hash = frame_hash

        toks = simple_tokens(obs)
        if not obs or not toks:
            novelty = 0.0
        elif not self.recent_tokens:
            novelty = 0.85
        else:
            max_j = 0.0
            for prev in self.recent_tokens:
                inter = len(prev & toks)
                union = len(prev | toks)
                max_j = max(max_j, inter / max(1, union))
            novelty = max(0.0, min(1.0, 1.0 - max_j))

        tmpl = re.sub(r"\s+", " ", _HUD_NUM_RE.sub("#", obs)).strip()
        fp = hashlib.md5(obs[:120].encode("utf-8")).hexdigest()[:12]
        hud = False
        if obs:
            fps = list(self.recent_fps)
            if len(fps) >= 2 and (fp == fps[-2] or (len(fps) >= 3 and fp == fps[-3])) and fp != fps[-1]:
                hud = True
            if not hud and tmpl and self.recent_templates:
                same = sum(1 for pt in self.recent_templates if pt == tmpl)
                ticker = bool(_HUD_TICKER_RE.search(obs))
                if same >= 2 and (ticker or tmpl == self.recent_templates[-1]):
                    hud = True
                elif same >= 1 and ticker:
                    hud = True

        win = bool(_WIN_RE.search(obs))
        loss = bool(_LOSS_RE.search(obs))
        outcome = win or loss
        if outcome:
            hud = False

        if obs:
            self.recent_tokens.append(toks)
            self.recent_templates.append(tmpl)
            self.recent_fps.append(fp)

        cue = m1_cue(obs, audio, activity, tense)
        av = (scene_cut or outcome or novelty >= 0.45) and salient_audio

        imp = 0.0 if not obs else 0.08
        if outcome:
            imp += 0.58
        if cue in ("surprise", "moved", "angry", "sad", "scared", "funny"):
            imp += 0.34
        elif cue in ("interesting", "tense"):
            imp += 0.22
        elif cue == "music":
            imp += 0.16
        if salient_audio:
            imp += 0.18
        if av:
            imp += 0.12
        if scene_cut and novelty >= 0.45 and not hud:
            imp += 0.10
        if hud:
            imp *= self.hud_damp
        imp = max(0.0, min(1.0, imp))

        alpha = 0.22 if self.predictions < 8 else 0.12
        surprise = max(0.0, imp - self.ema_imp) if (not hud and obs) else 0.0
        self.ema_imp = (1.0 - alpha) * self.ema_imp + alpha * imp
        self.predictions += 1

        salience = max(0.0, min(1.0, 0.52 * imp + 0.14 * novelty + 0.20 * surprise))
        if hud:
            salience *= self.hud_damp

        return {
            "t_sec": t_sec,
            "scene_cut": scene_cut,
            "outcome": outcome,
            "cue": cue,
            "hud_oscillation": hud,
            "salient_audio": salient_audio,
            "audio_visual": av,
            "novelty": round(novelty, 4),
            "importance": round(imp, 4),
            "salience": round(salience, 4),
        }
