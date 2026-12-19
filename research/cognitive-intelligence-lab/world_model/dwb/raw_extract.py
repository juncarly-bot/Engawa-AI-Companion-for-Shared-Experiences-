"""Raw multimodal observation -> structured event extraction (stdlib only).

Inputs are raw observation records from natural text, subtitles, OCR and ASR:
    {id, modality, text, speaker?, interlocutor?, time_ms?, available_ms?, source?, confidence?,
     expires_at?, supersedes_event_id?, retracts_event_id?, entities?}

Outputs are normalised ObservationEvent objects usable by WorldModelEngine. This layer is
intentionally separate from belief revision: the structured-oracle evaluation feeds gold
structured events directly to the engine, while raw evaluation must go through this extractor.

Capabilities:
- rule-based location / possession / emotion / relation transition extraction (English + Japanese)
- pronoun and speaker coreference with a recency-based candidate resolver and ambiguity flags
  (no gender assumption; unresolved/ambiguous pronouns lower confidence and retain candidates)
- causal-claim cue extraction only for explicit causal connectives (temporal order alone is NOT causal)
- foreshadow-hint and prediction cue extraction
- modality cleaning: subtitle speaker/timestamp prefixes, ASR fillers/repetitions, OCR line/artifact joins,
  confidence calibrated by modality and input confidence, time/expiry/source metadata forwarding.
Limitations are documented in WORLD_MODEL_REPORT.md (no neural parsing; lexical patterns miss complex clauses).
"""
from __future__ import annotations

import re
import unicodedata
from dataclasses import dataclass, field
from typing import Any, Iterable

from .extract import extract_causal_candidates, looks_like_foreshadow, looks_like_prediction
from .schema import ObservationEvent
from .text import canonical_value, normalize, split_sentences, strip_quotes

MODALITY_QUALITY = {
    "text": 0.96, "subtitle": 0.94, "chat": 0.90, "conversation": 0.88,
    "ocr": 0.82, "asr": 0.78, "unknown": 0.80,
}
MODALITY_SOURCE_TYPE = {
    "text": "document", "subtitle": "document", "ocr": "document", "chat": "testimony",
    "conversation": "testimony", "asr": "witness", "unknown": "unknown",
}

NON_PERSON_WORDS = {
    "the", "a", "an", "this", "that", "these", "those", "my", "your", "his", "her", "their", "our", "its",
    "he", "she", "they", "we", "you", "i", "it", "then", "later", "yesterday", "today", "tomorrow", "after",
    "before", "when", "while", "meanwhile", "suddenly", "however", "also", "and", "but", "because", "if",
    "there", "here", "someone", "everyone", "nobody", "something", "nothing", "one", "two", "three", "first",
    "next", "finally", "actually", "correction", "update", "no", "yes", "well", "meanwhile", "afterwards",
    "monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday",
    "january", "february", "march", "april", "may", "june", "july", "august", "september", "october", "november", "december",
    "subtitle", "ocr", "asr", "sign", "camera", "narrator", "host", "speaker", "user",
}
JP_NON_PERSON = {
    "今日", "昨日", "明日", "彼", "彼女", "私", "僕", "俺", "わたし", "ぼく", "あなた", "君", "きみ", "それ", "これ", "あれ",
    "ここ", "そこ", "あそこ", "今", "後", "前", "朝", "昼", "夜", "天気", "本", "猫", "犬", "誰か", "みんな", "二人", "一人",
}
FIRST_PERSON = {"i", "me", "my", "mine", "myself", "we", "us", "our", "ours", "私", "僕", "俺", "わたし", "ぼく", "私たち", "僕たち"}
SECOND_PERSON = {"you", "your", "yours", "yourself", "あなた", "君", "きみ", "あなたたち"}
THIRD_PERSON = {"he", "him", "his", "himself", "she", "her", "hers", "herself", "they", "them", "their", "theirs",
                "彼", "彼女", "彼ら", "その人", "あの人", "この人"}

EMOTIONS_EN = ["happy", "glad", "sad", "angry", "afraid", "scared", "anxious", "excited", "surprised", "calm",
               "tired", "worried", "nervous", "proud", "lonely", "confused", "relieved", "upset", "furious", "joyful"]
EMOTIONS_JP = ["嬉しい", "悲しい", "怒っている", "怒った", "怖い", "不安", "安心", "驚いた", "疲れた", "心配", "緊張",
               "嬉しそう", "楽しそう", "悲しそう", "怒り", "恐怖"]

REL_VERB_MAP = {
    "met": "met", "meets": "met", "talked to": "talked", "talked with": "talked", "spoke to": "talked",
    "spoke with": "talked", "greeted": "greeted", "helped": "helped", "thanks": "thanked", "thanked": "thanked",
    "argued with": "argued", "argued": "argued", "fought with": "fought", "fought": "fought",
    "befriended": "befriended", "visited": "visited", "kissed": "kissed", "hugged": "hugged",
    "called": "called", "texted": "texted", "accompanied": "accompanied", "warned": "warned",
}
REL_VERBS_PATTERN = "|".join(sorted((re.escape(k) for k in REL_VERB_MAP), key=len, reverse=True))
REL_JP_MAP = {
    "会った": "met", "会う": "met", "話した": "talked", "話す": "talked", "喋った": "talked",
    "喧嘩した": "argued", "けんかした": "argued", "助けた": "helped", "感謝した": "thanked",
    "訪ねた": "visited", "訪れた": "visited", "呼んだ": "called", "警告した": "warned",
}
REL_JP_PATTERN = "|".join(sorted((re.escape(k) for k in REL_JP_MAP), key=len, reverse=True))

LOC_VERBS_EN = r"(?:is|was|are|were|went|goes|moved|moves|walked|walks|ran|runs|traveled|travelled|arrived|arrives|returned|returns|headed|heads|stayed|stays|came|comes|appeared|appears|entered|enters|left|leaves|departed|departs)"
LOC_PREPS = r"(?:to|at|in|into|near|towards|toward|from|for|inside|outside)"
LEFT_VERBS = {"left", "leaves", "departed", "departs"}
PLACE_STOP = re.compile(r"\s+(?:and|then|but|because|after|before|while|when|where|who|which|that|to meet|to buy|to get|to talk)\b|[,;，。]", re.I)

PERSON_RE = r"(?:[A-Z][a-zA-Z]+|I|He|She|They|We|You|彼|彼女|私|僕|俺|わたし|ぼく|あなた|[\u4e00-\u9fff]{1,8})"
PLACE_CAPTURE = r"([A-Za-z0-9][A-Za-z0-9' -]{0,60}|[\u4e00-\u9fffぁ-んァ-ンー]{1,20})"

LOC_EN_RE = re.compile(
    rf"(?<![A-Za-z]){PERSON_RE}\s+{LOC_VERBS_EN}\s+{LOC_PREPS}?\s+(?:the\s+|a\s+|an\s+)?(?P<place>{PLACE_CAPTURE})(?=\s*(?:$|[.,;!?]|\s+(?:and|then|but|because|after|before|while|when)\b))",
    re.I,
)
LOC_EN_COMPACT_RE = re.compile(
    rf"(?<![A-Za-z])(?P<person>{PERSON_RE})\s+(?P<verb>{LOC_VERBS_EN})\s+(?P<prep>{LOC_PREPS})?\s+(?:the\s+|a\s+|an\s+)?(?P<place>{PLACE_CAPTURE})",
    re.I,
)
JP_PERSON = r"[\u4e00-\u9fffァ-ヶーA-Za-z]{1,10}"
JP_PLACE = r"[^。、！？\sはがをにへで]{1,20}"
JP_OBJ = r"[^。、！？\sを]{1,20}"
LOC_JP_RE = re.compile(
    rf"(?P<person>{JP_PERSON})(?:は|が)(?:いま|今)?(?P<place>{JP_PLACE})(?:に|へ)(?:いる|ある|行った|行く|移動した|着いた|来た|戻った|向かった|住んでいる|滞在している)"
)
LOC_JP_LEFT_RE = re.compile(rf"(?P<person>{JP_PERSON})は(?P<place>{JP_PLACE})を出た")

POS_VERBS_EN = r"(?:bought|buys|got|gets|received|receives|picked up|picks up|found|finds|took|takes|grabbed|grabs|acquired|acquires|kept|keeps|holds|held|has|had|owns|owned|carries|carried|is carrying|was carrying|borrowed|borrows|stole|steals)"
POS_EN_RE = re.compile(
    rf"(?<![A-Za-z])(?P<person>{PERSON_RE})\s+{POS_VERBS_EN}\s+(?:a|an|the|some|two|three|\d+)?\s*(?P<obj>{PLACE_CAPTURE})(?=\s*(?:$|[.,;!?]|\s+(?:and|then|but|because|after|before|while|when|from|to|for|at|in)\b))",
    re.I,
)
GIVE_EN_RE = re.compile(
    rf"(?<![A-Za-z])(?P<giver>{PERSON_RE})\s+(?:gave|gives|handed|hands|passed|passes|sent|sends|lent|lends|offered|offers)\s+(?:the\s+|a\s+|an\s+)?(?P<obj>{PLACE_CAPTURE})\s+to\s+(?P<recv>{PERSON_RE})",
    re.I,
)
POS_JP_RE = re.compile(
    rf"(?P<person>{JP_PERSON})(?:は|が)(?P<obj>{JP_OBJ})を(?:買った|買う|手に入れた|拾った|持っている|持った|借りた|受け取った|奪った)"
)
GIVE_JP_RE = re.compile(
    rf"(?P<giver>{JP_PERSON})が(?P<recv>{JP_PERSON})に(?P<obj>{JP_OBJ})を(?:渡した|渡す|あげた|与えた)"
)

EMO_EN_RE = re.compile(
    rf"(?<![A-Za-z])(?P<person>{PERSON_RE})\s+(?:is|was|are|were|feels?|felt|became|becomes|looks?|seems?|appeared|appears)\s+(?:very\s+|really\s+|a bit\s+|quite\s+|so\s+)?(?P<emo>{'|'.join(EMOTIONS_EN)})\b",
    re.I,
)
EMO_JP_RE = re.compile(
    rf"(?P<person>{JP_PERSON})(?:は|が)(?:とても|少し)?(?P<emo>{'|'.join(EMOTIONS_JP)})"
)
REL_EN_RE = re.compile(
    rf"(?<![A-Za-z])(?P<a>{PERSON_RE})\s+(?P<verb>{REL_VERBS_PATTERN})\s+(?P<b>{PERSON_RE})",
    re.I,
)
REL_JP_RE = re.compile(
    rf"(?P<a>{JP_PERSON})(?:は|が)(?P<b>{JP_PERSON})に(?P<verb>{REL_JP_PATTERN})"
)
PAYOFF_CUES = ("turns out", "turned out", "revealed that", "the truth was", "it was revealed", "正体は", "判明した", "実は")

ASR_FILLER_START = re.compile(r"^(?:(?:um+|uh+|er+|ah+|erm+|hmm+|well),?\s+|(?:えーと|えっと|あのー|あの、|そのー|うーん)[、,]?\s*)+", re.I)
ASR_FILLER_INLINE = re.compile(r"\b(?:um+|uh+|erm+|ah+)\b[,\s]*", re.I)
ASR_STUTTER = re.compile(r"\b([a-z]+)\s+\1\b", re.I)
# conservative OCR normalization: common digit-in-word confusions and spaced-out single letters
OCR_ARTIFACT = re.compile(r"^\s*(?:\[OCR\]|OCR\s*[:：]|TEXT\s*[:：])\s*", re.I)


@dataclass
class PronounLog:
    obs_id: str
    token: str
    resolved: str
    candidates: list[str]
    ambiguous: bool
    method: str


class RawEventExtractor:
    def __init__(self, *, source_prefix: str = "raw", known_people: Iterable[str] | None = None,
                 ambiguity_penalty: float = 0.82) -> None:
        self.source_prefix = source_prefix
        self.known_people: list[str] = []
        self.recent_people: list[tuple[str, int]] = []  # (name, mention_seq)
        self.mention_seq = 0
        self.pronoun_log: list[PronounLog] = []
        self.ambiguity_penalty = ambiguity_penalty
        self.stats: dict[str, int] = {"observations": 0, "sentences": 0, "events": 0}
        for p in (known_people or []):
            self._remember_person(canonical_value(str(p)))

    # ----------------------------- coreference -----------------------------
    def _remember_person(self, name: str) -> None:
        name = canonical_value(name)
        if not name or name.lower() in NON_PERSON_WORDS or name in JP_NON_PERSON:
            return
        if name not in self.known_people:
            self.known_people.append(name)
        self.recent_people = [(n, seq) for n, seq in self.recent_people if n != name]
        self.recent_people.insert(0, (name, self.mention_seq))

    def _resolve_person(self, token: str, obs: dict[str, Any], *, obs_id: str = "") -> tuple[str | None, float, bool]:
        raw = canonical_value(token)
        if not raw:
            return None, 1.0, False
        key = raw.lower()
        if key.endswith("'s"):
            key = key[:-2]; raw = raw[:-2]
        speaker = canonical_value(str(obs.get("speaker") or ""))
        interlocutor = canonical_value(str(obs.get("interlocutor") or ""))
        if key in FIRST_PERSON or raw in FIRST_PERSON:
            name = speaker or "speaker"
            self._remember_person(name) if name != "speaker" else None
            return name, 1.0, False
        if key in SECOND_PERSON or raw in SECOND_PERSON:
            name = interlocutor or "interlocutor"
            self._remember_person(name) if name != "interlocutor" else None
            return name, 1.0, False
        if key in THIRD_PERSON or raw in THIRD_PERSON:
            cands = [n for n, _ in self.recent_people if not speaker or n != speaker]
            if not cands:
                cands = [n for n, _ in self.recent_people]
            if not cands:
                self.pronoun_log.append(PronounLog(obs_id, raw, "unknown", [], True, "no_candidate"))
                return "unknown_person", 0.55, True
            chosen = cands[0]
            # ambiguity if another candidate was mentioned within the last two mention updates
            recent_window = self.mention_seq - self.recent_people[-1][1] if self.recent_people else 0
            others = [n for n, seq in self.recent_people if n != chosen and n != speaker and self.mention_seq - seq <= 2]
            ambiguous = bool(others)
            conf = self.ambiguity_penalty if ambiguous else 1.0
            self.pronoun_log.append(PronounLog(obs_id, raw, chosen, cands[:3], ambiguous, "recency"))
            self.mention_seq += 1
            self._remember_person(chosen)
            return chosen, conf, ambiguous
        if key in NON_PERSON_WORDS or raw in JP_NON_PERSON:
            return None, 1.0, False
        if not (raw[0].isupper() or any("\u4e00" <= c <= "\u9fff" or "\u3040" <= c <= "\u30ff" for c in raw)):
            return None, 1.0, False
        self._remember_person(raw)
        self.mention_seq += 1
        return raw, 1.0, False

    # ----------------------------- text cleaning -----------------------------
    def _clean_text(self, obs: dict[str, Any]) -> tuple[str, str]:
        modality = normalize(str(obs.get("modality") or "text"))
        text = str(obs.get("text") or "")
        text = text.replace("\r\n", "\n").replace("\r", "\n")
        if modality == "subtitle":
            # strip timestamps like [00:12] / (00:12) and speaker prefixes "HOST:" / "Mio:"
            text = re.sub(r"^\s*(?:\[\d{1,2}:\d{2}(?::\d{2})?\]|\(\d{1,2}:\d{2}(?::\d{2})?\))\s*", "", text)
            text = re.sub(r"^\s*[A-Z][A-Z0-9 _-]{1,20}:\s*", "", text)
            text = re.sub(r"^\s*[A-Z][a-z]+:\s*", "", text)
            if obs.get("speaker") and not text.strip():
                text = ""
        elif modality == "asr":
            text = ASR_FILLER_START.sub("", text.strip())
            text = ASR_FILLER_INLINE.sub(" ", text)
            text = ASR_STUTTER.sub(r"\1", text)
            text = re.sub(r"\s+", " ", text).strip()
            # capitalize first letter only for pattern matching of common sentence starts; keep names intact
            if text and text[0].islower():
                text = text[0].upper() + text[1:]
        elif modality == "ocr":
            text = OCR_ARTIFACT.sub("", text.strip())
            lines = [l.strip(" \t|") for l in text.split("\n") if l.strip(" \t|")]
            # join broken lines; if lines look like "KEY: value" keep them separated for parsing
            if lines and all(re.match(r"^[A-Za-z ]{2,24}\s*[:：]", l) for l in lines):
                text = " . ".join(lines)
            else:
                text = " ".join(lines)
            text = re.sub(r"\s+", " ", text)
            # normalize spaced-out letters from OCR: "M i o" -> "Mio" only for 2-letter single-char runs
            text = re.sub(r"(?<=\b[A-Za-z])\s(?=[A-Za-z]\b)", "", text)
        else:
            text = re.sub(r"[ \t]+", " ", text).strip()
        return modality, text

    # ----------------------------- pattern extraction -----------------------------
    def _clean_place(self, raw: str) -> str:
        s = canonical_value(raw)
        s = PLACE_STOP.split(s)[0].strip(" ,.;:!?\"'()[]")
        s = re.sub(r"^(?:the|a|an)\s+", "", s, flags=re.I).strip()
        # drop trailing temporal modifiers accidentally captured
        s = re.sub(r"\s+(?:yesterday|today|tomorrow|last night|this morning|earlier|later)$", "", s, flags=re.I).strip()
        return s

    def _clean_object(self, raw: str) -> str:
        s = canonical_value(raw)
        s = re.split(r"\s+(?:and|then|but|because|after|before|while|when|from|for|at|in|to)\b|[,;.!?]", s, flags=re.I)[0].strip(" ,.;:!?\"'()[]")
        s = re.sub(r"^(?:the|a|an|some)\s+", "", s, flags=re.I).strip()
        return s

    def _emit(self, events: list[ObservationEvent], obs: dict[str, Any], idx: int, suffix: str,
              event_type: str, text: str, attrs: dict[str, Any], *, media_ms: int, available_ms: int,
              source: str, source_type: str, confidence: float, state: str = "observed",
              origin: str = "raw_extract", entity_ids: list[str] | None = None, expires_at: Any = None,
              supersedes_event_id: Any = None, retracts_event_id: Any = None,
              extra_raw: dict[str, Any] | None = None) -> ObservationEvent:
        oid = str(obs.get("id") or obs.get("source_id") or idx)
        prefix = str(obs.get("source") or f"{obs.get('modality', 'text')}:{self.source_prefix}")
        eid = f"{self.source_prefix}:{prefix}:{oid}:{idx}:{suffix}"
        raw = {"modality": obs.get("modality", "text"), "obs_id": oid}
        if extra_raw:
            raw.update(extra_raw)
        ev = ObservationEvent(
            event_id=eid, event_type=event_type, text=text, media_ms=int(media_ms),
            available_ms=int(available_ms), source=str(obs.get("source") or f"raw:{obs.get('modality', 'text')}"),
            source_type=source_type, confidence=max(0.0, min(1.0, float(confidence))), state=state,
            supersedes_event_id=supersedes_event_id, retracts_event_id=retracts_event_id,
            expires_at=expires_at, entity_ids=list(entity_ids or []), attrs=attrs, origin=origin, raw=raw,
        )
        events.append(ev)
        self.stats["events"] += 1
        return ev

    def extract_observation(self, obs: dict[str, Any]) -> list[ObservationEvent]:
        self.stats["observations"] += 1
        modality, text = self._clean_text(obs)
        media_ms = int(obs.get("time_ms", obs.get("media_ms", 0)) or 0)
        available_ms = int(obs.get("available_ms", media_ms) or 0)
        if available_ms < media_ms:
            available_ms = media_ms
        base_conf = float(obs.get("confidence", 1.0) if obs.get("confidence") is not None else 1.0)
        if modality == "ocr" and obs.get("ocr_confidence") is not None:
            base_conf *= float(obs["ocr_confidence"])
        if modality == "asr" and obs.get("asr_confidence") is not None:
            base_conf *= float(obs["asr_confidence"])
        claimed_conf = max(0.05, min(0.99, MODALITY_QUALITY.get(modality, 0.8) * max(0.0, min(1.0, base_conf))))
        source_type = str(obs.get("source_type") or MODALITY_SOURCE_TYPE.get(modality, "unknown"))
        state = str(obs.get("state") or "observed")
        expires_at = obs.get("expires_at")
        supersedes = obs.get("supersedes_event_id")
        retracts = obs.get("retracts_event_id")
        entity_ids = [str(x) for x in (obs.get("entities") or [])]
        obs_id = str(obs.get("id") or obs.get("source_id") or self.stats["observations"])
        for ent in entity_ids:
            raw_ent = ent.split(":")[-1]
            if raw_ent and (raw_ent[0].isupper() or any("\u4e00" <= c <= "\u9fff" for c in raw_ent)):
                self._remember_person(canonical_value(raw_ent))
        events: list[ObservationEvent] = []
        sentences = split_sentences(text) or ([text.strip()] if text.strip() else [])
        for si, sent in enumerate(sentences):
            self.stats["sentences"] += 1
            found_any = False
            # ---- Japanese patterns first (scripts distinguishable)
            has_jp = bool(re.search(r"[\u3040-\u30ff\u4e00-\u9fff]", sent))
            if has_jp:
                for m in LOC_JP_LEFT_RE.finditer(sent):
                    person, conf, amb = self._resolve_person(m.group("person"), obs, obs_id=obs_id)
                    place = self._clean_place(m.group("place"))
                    if person and place:
                        self._emit(events, obs, si, "loc", "location", sent, {"person": person, "place": "outside " + place, "text": sent},
                                   media_ms=media_ms, available_ms=available_ms, source=str(obs.get("source") or f"raw:{modality}"),
                                   source_type=source_type, confidence=claimed_conf * conf, state=state, expires_at=expires_at,
                                   supersedes_event_id=supersedes, retracts_event_id=retracts, entity_ids=entity_ids,
                                   extra_raw={"ambiguous_pronoun": amb} if amb else None)
                        found_any = True
                for m in LOC_JP_RE.finditer(sent):
                    person, conf, amb = self._resolve_person(m.group("person"), obs, obs_id=obs_id)
                    place = self._clean_place(m.group("place"))
                    if person and place:
                        self._emit(events, obs, si, "loc", "location", sent, {"person": person, "place": place, "text": sent},
                                   media_ms=media_ms, available_ms=available_ms, source=str(obs.get("source") or f"raw:{modality}"),
                                   source_type=source_type, confidence=claimed_conf * conf, state=state, expires_at=expires_at,
                                   supersedes_event_id=supersedes, retracts_event_id=retracts, entity_ids=entity_ids,
                                   extra_raw={"ambiguous_pronoun": amb} if amb else None)
                        found_any = True
                for m in GIVE_JP_RE.finditer(sent):
                    giver, gc, _ = self._resolve_person(m.group("giver"), obs, obs_id=obs_id)
                    recv, rc, ramb = self._resolve_person(m.group("recv"), obs, obs_id=obs_id)
                    obj = self._clean_object(m.group("obj"))
                    if recv and obj:
                        self._emit(events, obs, si, "pos", "possession", sent, {"owner": recv, "object": obj, "text": sent},
                                   media_ms=media_ms, available_ms=available_ms, source=str(obs.get("source") or f"raw:{modality}"),
                                   source_type=source_type, confidence=claimed_conf * rc * 0.97, state=state, expires_at=expires_at,
                                   supersedes_event_id=supersedes, retracts_event_id=retracts, entity_ids=entity_ids,
                                   extra_raw={"giver": giver, "ambiguous_pronoun": ramb} if ramb else {"giver": giver})
                        found_any = True
                for m in POS_JP_RE.finditer(sent):
                    person, conf, amb = self._resolve_person(m.group("person"), obs, obs_id=obs_id)
                    obj = self._clean_object(m.group("obj"))
                    if person and obj:
                        self._emit(events, obs, si, "pos", "possession", sent, {"owner": person, "object": obj, "text": sent},
                                   media_ms=media_ms, available_ms=available_ms, source=str(obs.get("source") or f"raw:{modality}"),
                                   source_type=source_type, confidence=claimed_conf * conf, state=state, expires_at=expires_at,
                                   supersedes_event_id=supersedes, retracts_event_id=retracts, entity_ids=entity_ids,
                                   extra_raw={"ambiguous_pronoun": amb} if amb else None)
                        found_any = True
                for m in EMO_JP_RE.finditer(sent):
                    person, conf, amb = self._resolve_person(m.group("person"), obs, obs_id=obs_id)
                    if person:
                        self._emit(events, obs, si, "emo", "emotion", sent, {"person": person, "emotion": m.group("emo"), "text": sent},
                                   media_ms=media_ms, available_ms=available_ms, source=str(obs.get("source") or f"raw:{modality}"),
                                   source_type=source_type, confidence=claimed_conf * conf, state=state, expires_at=expires_at,
                                   supersedes_event_id=supersedes, retracts_event_id=retracts, entity_ids=entity_ids,
                                   extra_raw={"ambiguous_pronoun": amb} if amb else None)
                        found_any = True
                for m in REL_JP_RE.finditer(sent):
                    a, ac, _ = self._resolve_person(m.group("a"), obs, obs_id=obs_id)
                    b, bc, bamb = self._resolve_person(m.group("b"), obs, obs_id=obs_id)
                    if a and b and b.lower() not in NON_PERSON_WORDS and b not in JP_NON_PERSON:
                        rel = REL_JP_MAP.get(m.group("verb"), m.group("verb"))
                        self._emit(events, obs, si, "rel", "relation", sent, {"a": a, "b": b, "relation": rel, "text": sent},
                                   media_ms=media_ms, available_ms=available_ms, source=str(obs.get("source") or f"raw:{modality}"),
                                   source_type=source_type, confidence=claimed_conf * bc, state=state, expires_at=expires_at,
                                   supersedes_event_id=supersedes, retracts_event_id=retracts, entity_ids=entity_ids,
                                   extra_raw={"ambiguous_pronoun": bamb} if bamb else None)
                        found_any = True
            else:
                # ---- English state transitions
                for m in LOC_EN_COMPACT_RE.finditer(sent):
                    person, conf, amb = self._resolve_person(m.group("person"), obs, obs_id=obs_id)
                    if not person:
                        continue
                    place = self._clean_place(m.group("place"))
                    if not place or len(place) < 2:
                        continue
                    verb = m.group("verb").lower()
                    # "is/was" without a location preposition is likely a state adjective, skip unless prep present
                    if verb in ("is", "was", "are", "were") and not m.group("prep"):
                        continue
                    value = ("outside " + place) if verb in LEFT_VERBS else place
                    self._emit(events, obs, si, "loc", "location", sent, {"person": person, "place": value, "text": sent},
                               media_ms=media_ms, available_ms=available_ms, source=str(obs.get("source") or f"raw:{modality}"),
                               source_type=source_type, confidence=claimed_conf * conf, state=state, expires_at=expires_at,
                               supersedes_event_id=supersedes, retracts_event_id=retracts, entity_ids=entity_ids,
                               extra_raw={"ambiguous_pronoun": amb} if amb else None)
                    found_any = True
                for m in GIVE_EN_RE.finditer(sent):
                    giver, gc, _ = self._resolve_person(m.group("giver"), obs, obs_id=obs_id)
                    recv, rc, ramb = self._resolve_person(m.group("recv"), obs, obs_id=obs_id)
                    obj = self._clean_object(m.group("obj"))
                    if recv and obj and len(obj) >= 2:
                        self._emit(events, obs, si, "pos", "possession", sent, {"owner": recv, "object": obj, "text": sent},
                                   media_ms=media_ms, available_ms=available_ms, source=str(obs.get("source") or f"raw:{modality}"),
                                   source_type=source_type, confidence=claimed_conf * rc * 0.97, state=state, expires_at=expires_at,
                                   supersedes_event_id=supersedes, retracts_event_id=retracts, entity_ids=entity_ids,
                                   extra_raw={"giver": giver, "ambiguous_pronoun": ramb} if ramb else {"giver": giver})
                        found_any = True
                for m in POS_EN_RE.finditer(sent):
                    person, conf, amb = self._resolve_person(m.group("person"), obs, obs_id=obs_id)
                    if not person:
                        continue
                    obj = self._clean_object(m.group("obj"))
                    if not obj or len(obj) < 2:
                        continue
                    self._emit(events, obs, si, "pos", "possession", sent, {"owner": person, "object": obj, "text": sent},
                               media_ms=media_ms, available_ms=available_ms, source=str(obs.get("source") or f"raw:{modality}"),
                               source_type=source_type, confidence=claimed_conf * conf, state=state, expires_at=expires_at,
                               supersedes_event_id=supersedes, retracts_event_id=retracts, entity_ids=entity_ids,
                               extra_raw={"ambiguous_pronoun": amb} if amb else None)
                    found_any = True
                for m in EMO_EN_RE.finditer(sent):
                    person, conf, amb = self._resolve_person(m.group("person"), obs, obs_id=obs_id)
                    if not person:
                        continue
                    self._emit(events, obs, si, "emo", "emotion", sent, {"person": person, "emotion": m.group("emo").lower(), "text": sent},
                               media_ms=media_ms, available_ms=available_ms, source=str(obs.get("source") or f"raw:{modality}"),
                               source_type=source_type, confidence=claimed_conf * conf, state=state, expires_at=expires_at,
                               supersedes_event_id=supersedes, retracts_event_id=retracts, entity_ids=entity_ids,
                               extra_raw={"ambiguous_pronoun": amb} if amb else None)
                    found_any = True
                for m in REL_EN_RE.finditer(sent):
                    a, ac, _ = self._resolve_person(m.group("a"), obs, obs_id=obs_id)
                    b, bc, bamb = self._resolve_person(m.group("b"), obs, obs_id=obs_id)
                    if not a or not b or a == b:
                        continue
                    if b.lower() in NON_PERSON_WORDS:
                        continue
                    verb = m.group("verb").lower()
                    rel = REL_VERB_MAP.get(verb, verb)
                    self._emit(events, obs, si, "rel", "relation", sent, {"a": a, "b": b, "relation": rel, "text": sent},
                               media_ms=media_ms, available_ms=available_ms, source=str(obs.get("source") or f"raw:{modality}"),
                               source_type=source_type, confidence=claimed_conf * bc, state=state, expires_at=expires_at,
                               supersedes_event_id=supersedes, retracts_event_id=retracts, entity_ids=entity_ids,
                               extra_raw={"ambiguous_pronoun": bamb} if bamb else None)
                    found_any = True

            # ---- explicit causal cue (never temporal-only)
            causal = extract_causal_candidates(sent)
            for ci, c in enumerate(causal):
                attrs = {"cause": c["cause"], "effect": c["effect"], "claim_type": "cause", "polarity": "support",
                         "implicit": True, "cue_pattern": c.get("cue_pattern", "")}
                self._emit(events, obs, si, f"cause{ci}", "causal_claim", sent, attrs,
                           media_ms=media_ms, available_ms=available_ms, source=str(obs.get("source") or f"raw:{modality}"),
                           source_type=source_type, confidence=claimed_conf * 0.8, state=state,
                           expires_at=expires_at, supersedes_event_id=supersedes, retracts_event_id=retracts, entity_ids=entity_ids,
                           extra_raw={"explicit_causal": True})
                found_any = True
            # ---- prediction / foreshadow / payoff cues
            is_pred = looks_like_prediction(sent)
            is_fs = looks_like_foreshadow(sent)
            if is_pred:
                low = sent.lower()
                prob = 0.75 if " will " in f" {low} " else (0.65 if "probably" in low or "likely" in low else 0.55)
                person, conf, _ = self._resolve_person(_guess_subject(sent), obs, obs_id=obs_id) if _guess_subject(sent) else (None, 1.0, False)
                attrs = {"proposition": sent, "predictor": person or (str(obs.get("speaker")) if obs.get("speaker") else "unknown"),
                         "probability": prob, "text": sent}
                self._emit(events, obs, si, "pred", "prediction", sent, attrs,
                           media_ms=media_ms, available_ms=available_ms, source=str(obs.get("source") or f"raw:{modality}"),
                           source_type=source_type, confidence=claimed_conf * 0.85, state="observed",
                           expires_at=expires_at, supersedes_event_id=supersedes, retracts_event_id=retracts, entity_ids=entity_ids)
                found_any = True
            if is_fs:
                attrs = {"hint": sent, "text": sent, "setup_event_id": None}
                self._emit(events, obs, si, "fs", "foreshadow_hint", sent, attrs,
                           media_ms=media_ms, available_ms=available_ms, source=str(obs.get("source") or f"raw:{modality}"),
                           source_type=source_type, confidence=claimed_conf * 0.85, state="observed",
                           expires_at=expires_at, supersedes_event_id=supersedes, retracts_event_id=retracts, entity_ids=entity_ids)
                found_any = True
            low_sent = sent.lower()
            if any(cue in low_sent or cue in sent for cue in PAYOFF_CUES):
                attrs = {"outcome": sent, "hint": sent, "text": sent}
                self._emit(events, obs, si, "payoff", "payoff", sent, attrs,
                           media_ms=media_ms, available_ms=available_ms, source=str(obs.get("source") or f"raw:{modality}"),
                           source_type=source_type, confidence=claimed_conf * 0.8, state="observed",
                           expires_at=expires_at, supersedes_event_id=supersedes, retracts_event_id=retracts, entity_ids=entity_ids)
                found_any = True
            # ---- fallback dialogue / action to preserve raw text evidence
            if not found_any:
                speaker = canonical_value(str(obs.get("speaker") or ""))
                et = "dialogue" if modality in ("subtitle", "asr", "chat", "conversation") else "action"
                attrs = {"text": sent, "person": speaker or None, "raw_sentence": sent}
                self._emit(events, obs, si, "fallback", et, sent, attrs,
                           media_ms=media_ms, available_ms=available_ms, source=str(obs.get("source") or f"raw:{modality}"),
                           source_type=source_type, confidence=claimed_conf, state=state, expires_at=expires_at,
                           supersedes_event_id=supersedes, retracts_event_id=retracts, entity_ids=entity_ids)
        return events

    def extract_stream(self, observations: Iterable[dict[str, Any]]) -> dict[str, Any]:
        events: list[ObservationEvent] = []
        for obs in observations:
            events.extend(self.extract_observation(obs))
        return {
            "events": events,
            "pronoun_log": [p.__dict__ for p in self.pronoun_log],
            "stats": dict(self.stats),
        }


def _guess_subject(sentence: str) -> str | None:
    m = re.match(r"^\s*(?:Then|Later|Yesterday|Today|Tomorrow|Meanwhile|Suddenly|However|Also|Next|After that,?)?\s*([A-Z][a-z]+|I|He|She|They|We|You)\b", sentence)
    if not m:
        return None
    tok = m.group(1)
    if tok.lower() in NON_PERSON_WORDS:
        return None
    return tok


def extract_events(observations: Iterable[dict[str, Any]], *, known_people: Iterable[str] | None = None,
                   source_prefix: str = "raw") -> dict[str, Any]:
    return RawEventExtractor(source_prefix=source_prefix, known_people=known_people).extract_stream(observations)
