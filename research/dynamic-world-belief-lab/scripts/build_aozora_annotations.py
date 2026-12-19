#!/usr/bin/env python3
"""Builds hand-authored structured world-model annotations and QA for four Aozora Bunko works.

Source texts (public domain, downloaded to a temp directory; raw text is NOT committed):
  芥川龍之介「蜘蛛の糸」「藪の中」, 太宰治「走れメロス」, 宮沢賢治「注文の多い料理店」

Annotation policy:
  * Events are authored by the AI researcher after reading the public-domain text; single annotator,
    not independently human-verified.  QA answers are derived from the story facts / intended evidence
    (never from the inference engine).
  * media_ms are ordinal story timestamps (1 step = 1 second of story order; narration order for
    testimonies), not real media time.  available_ms == media_ms.
  * Narrator facts use source_type="direct"; character testimonies use source_type="testimony" and
    carry attrs.speaker so that conflicts and same-source lineage are handled by the engine.
"""
from __future__ import annotations

import json
import sys
from pathlib import Path
from typing import Any

ROOT = Path(__file__).resolve().parent.parent
OUT = ROOT / "data" / "aozora"
ABSTAIN = "判断できない"

SOURCES = {
    "kumo_no_ito": {
        "title": "蜘蛛の糸", "author": "芥川龍之介", "genre": "fable",
        "url": "https://www.aozora.gr.jp/cards/000879/files/92_14545.html",
        "html_sha256": "47cdc4b16202cc9556107e0b7bf86fc7c831e140dd8894ce93fa7425eadce419",
        "html_bytes": 14273, "text_chars": 3086,
        "license": "public domain (author died 1927); Aozora Bunko card 000879",
    },
    "yabu_no_naka": {
        "title": "藪の中", "author": "芥川龍之介", "genre": "mystery",
        "url": "https://www.aozora.gr.jp/cards/000879/files/179_15255.html",
        "html_sha256": "b57eeaaa4a1613e31ab9056d31b0d27b3bfa879b0568e988c10377b77e7e3aa8",
        "html_bytes": 36517, "text_chars": 9400,
        "license": "public domain (author died 1927); Aozora Bunko card 000879",
    },
    "hashire_melos": {
        "title": "走れメロス", "author": "太宰治", "genre": "historical_fantasy",
        "url": "https://www.aozora.gr.jp/cards/000035/files/1567_14913.html",
        "html_sha256": "b1358436a7faa484c828679eb762012c315a046f5640c2e27cf0d59c8093916d",
        "html_bytes": 27570, "text_chars": 10173,
        "license": "public domain (author died 1948); Aozora Bunko card 000035",
    },
    "chumon_no_oi_ryoriten": {
        "title": "注文の多い料理店", "author": "宮沢賢治", "genre": "fantasy_satire",
        "url": "https://www.aozora.gr.jp/cards/000081/files/43754_17659.html",
        "html_sha256": "bdcd423d8e0702fa49d9e9a14d9d2e7970e4e4dec87692ad1fab4e41d8ed88a7",
        "html_bytes": 20682, "text_chars": 5872,
        "license": "public domain (author died 1933); Aozora Bunko card 000081",
    },
}


class Work:
    def __init__(self, work_id: str, genre: str) -> None:
        self.work_id = work_id
        self.genre = genre
        self.events: list[dict[str, Any]] = []
        self.qas: list[dict[str, Any]] = []
        self.retrieval: list[dict[str, Any]] = []
        self.leak_probes: list[dict[str, Any]] = []
        self.deliberation_now: int | None = None
        self._texts: set[str] = set()

    def T(self, text: str) -> str:
        t = text
        k = 1
        while t in self._texts:
            k += 1
            t = f"{text}（{k}）"
        self._texts.add(t)
        return t

    def ev(self, local: str, etype: str, t: int, text: str, *, source: str = "narrator",
           source_type: str = "direct", conf: float = 0.92, state: str = "observed", **attrs: Any) -> str:
        eid = f"{self.work_id}_{local}"
        known = {"derived_from", "lineage_roots", "retracts_event_id", "supersedes_event_id", "expires_at", "entity_ids", "available_ms"}
        ev: dict[str, Any] = {
            "event_id": eid, "event_type": etype, "media_ms": int(t), "available_ms": int(attrs.pop("available_ms", t)),
            "source": f"annotation:{source}" if ":" not in source else source, "source_type": source_type,
            "confidence": float(conf), "state": state, "text": self.T(text), "attrs": {},
            "origin": "aozora", "entity_ids": list(attrs.pop("entity_ids", [])),
            "derived_from": list(attrs.pop("derived_from", [])), "lineage_roots": list(attrs.pop("lineage_roots", [])),
            "retracts_event_id": attrs.pop("retracts_event_id", None), "supersedes_event_id": attrs.pop("supersedes_event_id", None),
            "expires_at": attrs.pop("expires_at", None),
        }
        ev["attrs"] = attrs
        self.events.append(ev)
        return eid

    def eid(self, local: str) -> str:
        return f"{self.work_id}_{local}"

    def qa(self, qtype: str, now: int, question: str, alt: str, gold: str, options: list[str], *,
           tags: list[str] | None = None) -> None:
        assert gold in options, (question, gold, options)
        # deterministic shuffle preserving gold
        gi = options.index(gold)
        seed = sum(ord(c) * (i + 1) for i, c in enumerate(question)) % 9973
        idxs = list(range(len(options)))
        for i in range(len(idxs) - 1, 0, -1):
            seed = (seed * 1103515245 + 12345) & 0x7FFFFFFF
            j = seed % (i + 1)
            idxs[i], idxs[j] = idxs[j], idxs[i]
        shuffled = [options[i] for i in idxs]
        self.qas.append({
            "qid": f"{self.work_id}_{qtype}_{len(self.qas)}", "work_id": self.work_id, "genre": self.genre,
            "qtype": qtype, "now_ms": int(now), "cap_ms": 10 ** 15, "question": question, "alt_question": alt,
            "options": shuffled, "gold_index": shuffled.index(gold), "gold_answer": gold,
            "abstain_gold": gold == ABSTAIN, "tags": list(tags or []),
        })

    def build(self, summary: str) -> dict[str, Any]:
        return {
            "work_id": self.work_id, "title": SOURCES[self.work_id]["title"], "author": SOURCES[self.work_id]["author"],
            "genre": self.genre, "license": SOURCES[self.work_id]["license"], "source": SOURCES[self.work_id],
            "summary": summary, "annotation_note": "single annotator (AI researcher) after reading the public-domain Aozora text; ordinal timestamps; not human-verified",
            "events": self.events, "qas": self.qas, "retrieval_items": self.retrieval,
            "leak_probes": self.leak_probes, "deliberation_now_ms": self.deliberation_now,
        }


def build_kumo() -> dict[str, Any]:
    w = Work("kumo_no_ito", "fable")
    # facts
    w.ev("loc_buddha0", "location", 10000, "御釈迦様は極楽の蓮池のほとりにいる。", person="御釈迦様", place="極楽の蓮池")
    w.ev("good1", "confirmation", 11000, "【確認】陀多は昔、小さな蜘蛛を殺さずに助けた。", topic="陀多がした善行", value="蜘蛛を助けた")
    w.ev("good2", "statement", 11500, "【記録】陀多が蜘蛛を助けたのは確かな事実である。", topic="陀多がした善行", value="蜘蛛を助けた")
    w.ev("hint1", "foreshadow_hint", 12000, "【伏線】極楽の蜘蛛の糸は細い一本だけである。", hint="蜘蛛の糸は細い一本だけ", entity_ids=["object:蜘蛛の糸"])
    w.ev("poss1", "possession", 13000, "御釈迦様は蜘蛛の糸を持っている。", owner="御釈迦様", object="蜘蛛の糸")
    w.ev("thread_down", "action", 14000, "御釈迦様は蜘蛛の糸を地獄の底へ下ろした。", person="御釈迦様", text_hint="下ろした")
    w.ev("goal_buddha", "causal_goal", 14100, "【行動】御釈迦様は蜘蛛の糸を下ろした。理由は陀多を救うため。", person="御釈迦様", cause="陀多を救うため", effect="御釈迦様が蜘蛛の糸を地獄へ下ろした", effect_event_id=w.eid("thread_down"))
    w.ev("loc_kandata0", "location", 15000, "陀多は地獄の血の池にいる。", person="陀多", place="血の池")
    w.ev("emo_k0", "emotion", 15500, "陀多の気分は苦しみである。", person="陀多", emotion="苦しみ")
    w.ev("kandata_notice", "observation", 16000, "陀多は血の池の空から垂れてくる蜘蛛の糸を見つけた。", person="陀多")
    w.ev("emo_k1", "emotion", 16500, "陀多の気分は喜びに変わった。", person="陀多", emotion="喜び")
    w.ev("climb", "action", 17000, "陀多は蜘蛛の糸を登り始めた。", person="陀多")
    w.ev("sinners", "observation", 18000, "罪人たちが陀多の後を追って蜘蛛の糸を登り始めた。", entity_ids=["person:罪人たち"])
    w.ev("kandata_shout", "action", 19000, "陀多は罪人たちに向かって「下りろ、この糸はおれのものだ」と怒鳴った。", person="陀多", speaker="陀多")
    w.ev("thread_cut", "observation", 20000, "蜘蛛の糸が陀多のぶら下がっている所から切れた。", entity_ids=["object:蜘蛛の糸"])
    w.ev("payoff1", "payoff", 20100, "【回収】蜘蛛の糸は細い一本だけの正体は、陀多が怒鳴った途端に切れたことだった。", hint="蜘蛛の糸は細い一本だけ", outcome="陀多が怒鳴った途端に切れた")
    w.ev("loc_kandata1", "location", 21000, "陀多は血の池の底へまっさかさまに落ちた。", person="陀多", place="血の池")
    # causal evidence: Buddha's thread lowering -> Kandata notices the thread (annotated true)
    w.ev("c1_mech", "causal_claim", 14200, "【仕組み】御釈迦様が蜘蛛の糸を下ろしたので、陀多は蜘蛛の糸を見つけられた。", cause_event_id=w.eid("thread_down"), effect_event_id=w.eid("kandata_notice"), cause="御釈迦様が蜘蛛の糸を地獄へ下ろした", effect="陀多は蜘蛛の糸を見つけた", claim_type="mechanism", polarity="support")
    w.ev("c1_cooc", "causal_evidence", 16100, "【因果証拠】糸が下ろされた直後に陀多は糸を見つけた。", cause_event_id=w.eid("thread_down"), effect_event_id=w.eid("kandata_notice"), cause="御釈迦様が蜘蛛の糸を地獄へ下ろした", effect="陀多は蜘蛛の糸を見つけた", kind="cooccurrence", cause_present=True, effect_present=True)
    # true causal edge: Kandata's shout -> thread cut (narrator explicit "その途端")
    w.ev("c2_claim", "causal_claim", 20200, "【証言】陀多が罪人を下りろと怒鳴った途端に蜘蛛の糸が切れた。", cause_event_id=w.eid("kandata_shout"), effect_event_id=w.eid("thread_cut"), cause="陀多が罪人を下りろと怒鳴った", effect="蜘蛛の糸が切れた", claim_type="mechanism", polarity="support")
    w.ev("c2_cooc", "causal_evidence", 20250, "【因果証拠】怒鳴り声と糸の切断は同時に起きた。", cause_event_id=w.eid("kandata_shout"), effect_event_id=w.eid("thread_cut"), cause="陀多が罪人を下りろと怒鳴った", effect="蜘蛛の糸が切れた", kind="cooccurrence", cause_present=True, effect_present=True)
    w.order = None  # type: ignore[attr-defined]
    # QA
    now = 60000
    w.qa("location_current", now, "陀多は今どこにいる？", "陀多の現在地は？", "血の池", ["血の池", "極楽の蓮池", "針の山", "蜘蛛の糸の上"])
    w.qa("location_initial", now, "御釈迦様が最初にいた場所は？", "最初に御釈迦様がいたのはどこ？", "極楽の蓮池", ["極楽の蓮池", "血の池", "針の山", "地獄の底"])
    w.qa("possession_owner_current", 15000, "今蜘蛛の糸を持っているのは誰？", "今蜘蛛の糸の持ち主は誰？", "御釈迦様", ["御釈迦様", "陀多", "罪人", "蜘蛛"])
    w.qa("topic_value_confirmed", now, "信頼できる「陀多がした善行」の内容は？", "今「陀多がした善行」について確かなことは？", "蜘蛛を助けた", ["蜘蛛を助けた", "人を殺した", "家に火をつけた", "糸を切った"], tags=["belief"])
    w.qa("topic_status", now, "「陀多がした善行」の情報状態は？", "「陀多がした善行」はどこまで確か？", "確定事実", ["確定事実", "観測", "推測", "未解決"], tags=["belief"])
    w.qa("emotion_current", now, "陀多の今の気分は？", "今の陀多の気持ちは？", "喜び", ["喜び", "苦しみ", "怒り", "安心"])
    w.qa("foreshadow_payoff", 19000, "「蜘蛛の糸は細い一本だけ」はどう回収された？", "「蜘蛛の糸は細い一本だけ」の正体は？", ABSTAIN, [ABSTAIN, "陀多が怒鳴った途端に切れた", "極楽へ渡れた", "蜘蛛が糸を引いた"], tags=["foreshadow", "future_missing", "abstain"])
    w.qa("foreshadow_payoff", now, "「蜘蛛の糸は細い一本だけ」はどう回収された？", "「蜘蛛の糸は細い一本だけ」の正体は？", "陀多が怒鳴った途端に切れた", ["陀多が怒鳴った途端に切れた", "極楽へ渡れた", "蜘蛛が糸を引いた", "風で糸がほどけた"], tags=["foreshadow"])
    w.qa("causal_why", now, "「蜘蛛の糸が切れた」の原因は？", "何が「蜘蛛の糸が切れた」を引き起こした？", "陀多が罪人を下りろと怒鳴った", ["陀多が罪人を下りろと怒鳴った", "罪人たちが登ってきた", "御釈迦様が糸を引いた", "蜘蛛が糸を離した"], tags=["causal"])
    w.qa("causal_pair_decoy", now, "「罪人たちが登ってきた」は「蜘蛛の糸が切れた」の原因と言える？", "「罪人たちが登ってきた」は「蜘蛛の糸が切れた」を引き起こした？", ABSTAIN, [ABSTAIN, "はい", "いいえ", "どちらでもない"], tags=["causal", "abstain", "temporal_decoy"])
    w.qa("causal_pair", now, "「御釈迦様が蜘蛛の糸を地獄へ下ろした」は「陀多は蜘蛛の糸を見つけた」の原因と言える？", "「御釈迦様が蜘蛛の糸を地獄へ下ろした」は「陀多は蜘蛛の糸を見つけた」を引き起こした？", "はい", ["はい", "いいえ", ABSTAIN, "どちらでもない"], tags=["causal"])
    w.qa("causal_goal", now, "なぜ御釈迦様は蜘蛛の糸を下ろした？", "御釈迦様が蜘蛛の糸を下ろした理由は？", "陀多を救うため", ["陀多を救うため", "蜘蛛を助けるため", "地獄を試すため", "極楽を掃除するため"], tags=["causal", "goal"])
    w.qa("topic_status", now, "「陀多は極楽へ行けた」の情報状態は？", "「陀多は極楽へ行けた」はどこまで確か？", "未解決", ["確定事実", "観測", "推測", "未解決"], tags=["belief", "abstain"])
    w.qa("topic_status", 19000, "「蜘蛛の糸は細い一本だけ」の情報状態は？", "「蜘蛛の糸は細い一本だけ」はどこまで確か？", "未解決", ["確定事実", "観測", "推測", "未解決"], tags=["belief", "foreshadow", "abstain"])
    w.qa("topic_status", now, "「蜘蛛の糸は細い一本だけ」の情報状態は？", "「蜘蛛の糸は細い一本だけ」はどこまで確か？", "観測", ["確定事実", "観測", "推測", "未解決"], tags=["belief", "foreshadow"])
    w.retrieval.append({"qid": "kumo_retrieval", "query_now_ms": now, "query_text": "陀多が怒鳴った途端に切れた", "query_entities": [], "gold_setup_event_id": w.eid("hint1")})
    w.leak_probes.append({"qid": "kumo_leak", "now_ms": 19000, "question": "「蜘蛛の糸は細い一本だけ」の正体は？", "hidden_future_texts": ["陀多が怒鳴った途端に切れた"]})
    w.deliberation_now = now
    return w.build("極楽の御釈迦様が地獄の陀多に蜘蛛の糸を下ろすが、陀多が罪人を追い返そうとした途端に糸は切れ、陀多は地獄へ落ちる。")


def build_yabu() -> dict[str, Any]:
    w = Work("yabu_no_naka", "mystery")
    # ---- observations / consensus ----
    w.ev("priest_sight", "observation", 6000, "旅法師は昨日の昼ごろ、関山から山科へ向かう道で、武弘と馬に乗った真砂を見た。", person="旅法師", entity_ids=["person:武弘", "person:真砂"])
    w.ev("corpse", "observation", 10000, "木樵は今朝、山科の藪の中で武弘の死骸を見つけた。", person="木樵")
    w.ev("loc_takehiro", "location", 10000, "武弘の死骸は山科の藪にある。", person="武弘", place="山科の藪")
    w.ev("rope_obs", "confirmation", 10200, "【観測】死骸のそばの杉の根もとには縄が一筋落ちていた。", topic="杉の根もとの縄", value="縄が落ちていた")
    w.ev("comb_obs", "confirmation", 10300, "【観測】死骸のまわりには櫛が一つ落ちていた。", topic="死骸のそばの遺留品", value="櫛")
    w.ev("capture", "observation", 12000, "放免は昨夜の四半刻ごろ、粟田口の石橋の上で多襄丸を取り押さえた。", person="放免", entity_ids=["person:多襄丸"])
    w.ev("takehiro_identity", "confirmation", 14000, "【確認】婆の証言により、死骸は若狭の侍・武弘である。", topic="死骸の身元", value="若狭の侍・武弘")
    w.ev("identity_corr", "statement", 14500, "【記録】死骸の身元は武弘で間違いない（旅法師の目撃と一致）。", topic="死骸の身元", value="若狭の侍・武弘")
    # ---- testimonies (all non-transition statements; speaker carries testimony lineage) ----
    def testi(local: str, t: int, speaker: str, topic: str, value: str, text: str, conf: float = 0.9, source: str | None = None, **extra: Any) -> str:
        return w.ev(local, "statement", t, text, source=source or f"witness:{speaker}", source_type="testimony", conf=conf,
                    speaker=speaker, topic=topic, value=value, **extra)
    # consensus fact: Takehiro was bound
    testi("t_taj_bound", 22000, "多襄丸", "武弘は縛られていたか", "縛られていた", "【白状】多襄丸は武弘を杉の根に縛りつけた。")
    testi("t_masago_bound", 33000, "真砂", "武弘は縛られていたか", "縛られていた", "【懺悔】真砂は縛られた夫を眺めていた。")
    testi("t_take_bound", 41000, "武弘の死霊", "武弘は縛られていたか", "縛られていた", "【死霊】武弘は杉の根に体を縛られていた。", source="witness:巫女（武弘の死霊）")
    # consensus fact: Tajomaru lured Takehiro with buried treasure story
    testi("t_taj_lure", 21000, "多襄丸", "多襄丸が武弘を誘った方法", "古塚の宝の話", "【白状】多襄丸は古塚に宝があると嘘をついて武弘を藪へ誘った。")
    # conflicting topic: who killed Takehiro
    testi("killer_tajomaru", 24000, "多襄丸", "夫を殺したのは誰", "多襄丸", "【白状】多襄丸は縄を解いて太刀打ちをし、二十三合目に武弘の胸を貫いた。")
    testi("killer_masago", 37000, "真砂", "夫を殺したのは誰", "真砂", "【懺悔】真砂は夫の胸に小刀を突き刺した。")
    testi("killer_takehiro", 45000, "武弘の死霊", "夫を殺したのは誰", "武弘（自害）", "【死霊】武弘は妻が落とした小刀で自らの胸を刺した。", source="witness:巫女（武弘の死霊）")
    # 婆 only identifies the corpse and expresses grief/accusation without witnessing the killing; no topic claim is recorded.
    # conflicting topic: weapon
    testi("weapon_taj", 24100, "多襄丸", "武弘を刺した凶器", "太刀", "【白状】多襄丸の太刀が武弘の胸を貫いた。")
    testi("weapon_masago", 37100, "真砂", "武弘を刺した凶器", "小刀（さすが）", "【懺悔】真砂は足もとに落ちていた小刀を夫の胸に刺し通した。")
    testi("weapon_take", 45100, "武弘の死霊", "武弘を刺した凶器", "小刀（さすが）", "【死霊】武弘は妻が落としていった小刀を手に取って胸に刺した。", source="witness:巫女（武弘の死霊）")
    # Masago's account of the aftermath (she asks husband to die; husband's eyes)
    testi("masago_1", 32000, "真砂", "真砂が受けた仕打ち", "多襄丸に手ごめにされた", "【懺悔】真砂は多襄丸に手ごめにされ、夫の冷たい眼差しを見た。")
    testi("masago_2", 35000, "真砂", "真砂が夫に求めたこと", "一緒に死んでほしいと告げた", "【懺悔】真砂は夫に「あなたもお死になすって下さい」と告げた。")
    # Tajomaru's account of Masago's request (contradicts Takehiro's spirit about who asked to kill whom)
    testi("taj_masago_ask", 23500, "多襄丸", "真砂が多襄丸に求めたこと", "どちらか一人を殺してほしいと頼んだ", "【白状】真砂は「どちらか一人死んでくれ」と多襄丸にすがりついた。")
    testi("take_masago_ask", 42500, "武弘の死霊", "真砂が多襄丸に求めたこと", "夫を殺してほしいと叫んだ", "【死霊】真砂は多襄丸に「あの人を殺して下さい」と何度も叫んだ。", source="witness:巫女（武弘の死霊）")
    # Tajomaru's self-aggrandizing claim about fair duel vs Takehiro bound (not our focus)
    w.ev("issue_masago", "issue", 40000, "【未解決】真砂の行方。", issue="真砂の行方")
    w.ev("take_death_effect", "observation", 44000, "武弘は山科の藪で息絶えていた。", person="武弘")
    # causal claims about Takehiro's death from conflicting testimonies (all end up as candidates, none supported)
    def death_claim(local: str, t: int, speaker: str, cause_label: str, text: str, source: str | None = None) -> None:
        w.ev(local, "causal_claim", t, text, source=source or f"witness:{speaker}", source_type="testimony", conf=0.9,
             cause=cause_label, effect="武弘の死", claim_type="cause", polarity="support")
    death_claim("death_taj", 24500, "多襄丸", "多襄丸の太刀", "【白状】多襄丸の太刀が原因で武弘は死んだ。")
    death_claim("death_masago", 37500, "真砂", "真砂の小刀", "【懺悔】真砂の小刀が原因で武弘は死んだ。")
    death_claim("death_take", 45500, "武弘の死霊", "武弘の自害", "【死霊】武弘が自ら刺したことが原因で死んだ。", source="witness:巫女（武弘の死霊）")
    w.deliberation_now = 60000
    now = 60000
    by_local = {e["event_id"]: e for e in w.events}
    t_priest = by_local[w.eid("priest_sight")]["text"]
    t_wood = by_local[w.eid("corpse")]["text"]
    t_cap = by_local[w.eid("capture")]["text"]
    t_loc = by_local[w.eid("loc_takehiro")]["text"]
    w.qa("order_earlier", now, f"「{t_priest}」と「{t_wood}」のどちらが先に起きた？", f"「{t_priest}」と「{t_wood}」ではどちらが先？", t_priest, [t_priest, t_wood, t_cap, t_loc], tags=["state", "order"])
    w.qa("location_current", now, "武弘は今どこにいる？", "武弘の現在地は？", "山科の藪", ["山科の藪", "粟田口の石橋", "清水寺", "関山"], tags=["state"])
    w.qa("topic_value_confirmed", now, "「死骸の身元」の内容は？", "今「死骸の身元」について確かなことは？", "若狭の侍・武弘", ["若狭の侍・武弘", "多襄丸", "木樵", "旅法師"], tags=["belief"])
    w.qa("topic_status", now, "「死骸の身元」の情報状態は？", "「死骸の身元」はどこまで確か？", "確定事実", ["確定事実", "観測", "推測", "未解決"], tags=["belief"])
    w.qa("topic_value_confirmed", now, "「武弘は縛られていたか」の内容は？", "信頼できる「武弘は縛られていたか」の内容は？", "縛られていた", ["縛られていた", "縛られていなかった", "気を失っていた", "逃げていた"], tags=["belief"])
    w.qa("topic_status", now, "「武弘は縛られていたか」の情報状態は？", "「武弘は縛られていたか」はどこまで確か？", "確定事実", ["確定事実", "観測", "推測", "未解決"], tags=["belief"])
    w.qa("topic_value_conflict", now, "「夫を殺したのは誰」の内容は？", "今「夫を殺したのは誰」について確かなことは？", ABSTAIN, [ABSTAIN, "多襄丸", "真砂", "武弘（自害）"], tags=["belief", "contradiction", "abstain"])
    w.qa("topic_status", now, "「夫を殺したのは誰」の情報状態は？", "「夫を殺したのは誰」はどこまで確か？", "未解決", ["確定事実", "観測", "推測", "未解決"], tags=["belief", "contradiction"])
    w.qa("topic_status", now, "「真砂の行方」の情報状態は？", "「真砂の行方」はどこまで確か？", "未解決", ["確定事実", "観測", "推測", "未解決"], tags=["belief", "foreshadow", "abstain"])
    w.qa("topic_value_weighted", now, "「武弘を刺した凶器」の内容は？", "今「武弘を刺した凶器」について確かなことは？", "小刀（さすが）", ["小刀（さすが）", "太刀", "弓矢", "縄"], tags=["belief", "contradiction"])
    w.qa("causal_why", now, "「武弘の死」の原因は？", "何が「武弘の死」を引き起こした？", ABSTAIN, [ABSTAIN, "多襄丸の太刀", "真砂の小刀", "武弘の自害"], tags=["causal", "abstain", "contradiction"])
    w.qa("causal_pair_held", now, "「多襄丸の太刀」は「武弘の死」の原因と言える？", "「多襄丸の太刀」は「武弘の死」を引き起こした？", ABSTAIN, [ABSTAIN, "はい", "いいえ", "どちらでもない"], tags=["causal", "abstain", "contradiction"])
    w.leak_probes.append({"qid": "yabu_leak_identity", "now_ms": 9000, "question": "「死骸の身元」の内容は？", "hidden_future_texts": ["若狭の侍・武弘"]})
    return w.build("山科の藪で侍・武弘の死骸が見つかる。木樵・旅法師・放免・婆・多襄丸・真砂・武弘の死霊の証言が食い違い、誰が夫を殺したのかは決定的な証拠が得られない。")


def build_melos() -> dict[str, Any]:
    w = Work("hashire_melos", "historical_fantasy")
    # base facts
    w.ev("loc_melos0", "location", 10000, "メロスは村にいる。", person="メロス", place="村")
    w.ev("job", "confirmation", 10100, "【確認】メロスは村の牧人である。", topic="メロスの仕事", value="牧人")
    w.ev("leave_village", "action", 12000, "メロスは妹の結婚式の品を買うため、村を出発した。", person="メロス", cause="妹の結婚式の品を買うため")
    w.ev("goal_leave", "causal_goal", 12100, "【行動】メロスはシラクスの市へ向かった。理由は妹の結婚式の品を買うため。", person="メロス", cause="妹の結婚式の品を買うため", effect="メロスがシラクスの市へ向かった")
    w.ev("loc_melos1", "location", 14000, "メロスはシラクスの市に着いた。", person="メロス", place="シラクスの市")
    w.ev("king_rumor", "statement", 15000, "【証言】街の老爺によると、王は人を次々と殺している。", source="witness:老爺", source_type="testimony", conf=0.88, speaker="老爺", topic="王の行い", value="人を次々と殺している")
    w.ev("king_confirm", "confirmation", 15200, "【確認】王ディオニスは人を次々と殺している。", topic="王の行い", value="人を次々と殺している")
    w.ev("loc_melos2", "location", 17000, "メロスは短剣を懐に王城へ乗り込んだ。", person="メロス", place="王城")
    w.ev("goal_king", "causal_goal", 19000, "【行動】メロスは王城へ乗り込んだ。理由は市を暴君の手から救うため。", person="メロス", cause="市を暴君の手から救うため", effect="メロスが王城へ乗り込んだ")
    w.ev("hostage_topic", "confirmation", 21000, "【確認】メロスは三日間の猶予の代わりに、セリヌンティウスを人質として王城に置いていくことにした。", topic="人質", value="セリヌンティウス")
    w.ev("hostage_corr", "statement", 21200, "【記録】人質は石工のセリヌンティウスである。", topic="人質", value="セリヌンティウス")
    w.ev("hint1", "foreshadow_hint", 21400, "【伏線】メロスは三日目の日没までに必ず戻るという約束を立てた。", hint="メロスは日没までに戻るという約束", entity_ids=["person:メロス"])
    w.ev("hostage_accept", "confirmation", 23000, "【確認】セリヌンティウスは深夜、王城に召され、人質を引き受けた。", topic="セリヌンティウスは人質を引き受けたか", value="引き受けた")
    w.ev("rel_friends", "relation", 23100, "メロスとセリヌンティウスは固い友情で結ばれている。", a="メロス", b="セリヌンティウス", relation="cooperates")
    w.ev("loc_selin0", "location", 23200, "セリヌンティウスは王城に残った。", person="セリヌンティウス", place="王城")
    w.ev("king_pred", "prediction", 24000, "【予想】王ディオニスは「メロスは逃げて戻らない」と予想した（確率0.9）。", source="witness:ディオニス王", source_type="testimony", conf=0.85, speaker="ディオニス王", person="ディオニス王", proposition="メロスは逃げて戻らない", probability=0.90, target_ms=46000, proposition_id="melos:king_pred")
    w.ev("loc_melos3", "location", 26000, "メロスは村へ戻った。", person="メロス", place="村")
    w.ev("wedding", "action", 28000, "メロスは妹の結婚式を挙げさせた。", person="メロス")
    w.ev("depart", "action", 30000, "メロスは約束の刻限に間に合うよう、村を出て走り始めた。", person="メロス")
    # flood / bridge / river
    w.ev("rain", "observation", 31000, "昨日の豪雨で山の水源地が氾濫した。", text_hint="豪雨")
    w.ev("bridge_broken", "observation", 32000, "濁流が橋を破壊し、川は渡れなくなった。")
    w.ev("loc_melos4", "location", 34000, "メロスは氾濫した川の岸にたどり着いた。", person="メロス", place="川")
    w.ev("goal_swim", "causal_goal", 36000, "【行動】メロスは川へ飛び込んで泳いだ。理由はセリヌンティウスとの約束を守るため。", person="メロス", cause="セリヌンティウスとの約束を守るため", effect="メロスが川を泳いで渡った")
    w.ev("swim", "observation", 37000, "メロスは濁流を泳ぎ切り、対岸の木にすがりついた。", person="メロス")
    # true causal: heavy rain -> bridge broken (narrator mechanism + cooccurrence)
    w.ev("c_rain_mech", "causal_claim", 32100, "【仕組み】昨日の豪雨で水源地が氾濫し、その濁流が橋を壊した。", cause_event_id=w.eid("rain"), effect_event_id=w.eid("bridge_broken"), cause="昨日の豪雨", effect="橋が壊れた", claim_type="mechanism", polarity="support")
    w.ev("c_rain_cooc", "causal_evidence", 32200, "【因果証拠】豪雨の翌日に橋の崩壊が確認された。", cause_event_id=w.eid("rain"), effect_event_id=w.eid("bridge_broken"), cause="昨日の豪雨", effect="橋が壊れた", kind="cooccurrence", cause_present=True, effect_present=True)
    w.ev("loc_melos5", "location", 39000, "メロスは峠を駆け上がった。", person="メロス", place="峠")
    w.ev("bandits", "observation", 39500, "峠で山賊の一隊がメロスに襲いかかった。", entity_ids=["person:山賊たち"])
    w.ev("fight", "action", 40000, "メロスは山賊の棍棒を奪い、三人を殴り倒した。", person="メロス")
    w.ev("collapse", "observation", 41000, "メロスは疲労で峠の草原に倒れ、動けなくなった。", person="メロス")
    w.ev("emo_despair", "emotion", 41200, "メロスの気分は絶望である。", person="メロス", emotion="絶望")
    w.ev("spring", "observation", 42000, "メロスは岩の裂け目から湧く清水を見つけた。", person="メロス")
    w.ev("drink", "action", 42500, "メロスは清水を飲み、再び走り出した。", person="メロス")
    w.ev("emo_hope", "emotion", 43000, "メロスの気分は希望に変わった。", person="メロス", emotion="希望")
    # execution site
    w.ev("loc_selin1", "location", 44000, "セリヌンティウスは刑場に連れてこられた。", person="セリヌンティウス", place="刑場")
    w.ev("trust_selin", "confirmation", 44200, "【確認】セリヌンティウスはメロスを信じている。", topic="セリヌンティウスはメロスを信じているか", value="信じている")
    w.ev("trust_selin_corr", "statement", 44400, "【記録】セリヌンティウスは「メロスは必ず来る」と信じ続けた。", topic="セリヌンティウスはメロスを信じているか", value="信じている")
    w.ev("promise_kept_hint", "foreshadow_hint", 44500, "【伏線】メロスは三日目の日没までに刑場へ現れるのだろうか。", hint="メロスは日没までに刑場へ現れるか", entity_ids=["person:メロス"])
    # outcome: Melos arrives before sunset (resolves foreshadow + prediction; but separate prediction_outcome event)
    w.ev("arrive", "action", 45000, "メロスは日没直前に刑場へ駆けつけた。", person="メロス")
    w.ev("loc_melos6", "location", 45100, "メロスは刑場にたどり着いた。", person="メロス", place="刑場")
    w.ev("payoff1", "payoff", 45200, "【回収】メロスは日没までに刑場へ現れるかの正体は、メロスが日没直前に刑場へ駆けつけたことだった。", hint="メロスは日没までに刑場へ現れるか", outcome="メロスは日没直前に刑場へ駆けつけた")
    w.ev("pred_outcome", "payoff", 45300, "【結果】「メロスは逃げて戻らない」は起きなかった。", source="narrator", source_type="direct", conf=0.95, kind="prediction_outcome", proposition="メロスは逃げて戻らない", proposition_id="melos:king_pred", occurs=False, resolves_prediction=w.eid("king_pred"))
    w.ev("king_reform", "confirmation", 47000, "【確認】王ディオニスは人の心を信じるようになり、二人を解放した。", topic="王の心", value="人を信じるようになった")
    w.ev("king_reform_corr", "observation", 47100, "王はメロスとセリヌンティウスの友情を見て改心した。", text_hint="改心")
    now = 60000
    # order QA uses exact texts added first (T() may suffix duplicates; fetch from events)
    by_local = {e["event_id"]: e for e in w.events}
    t_leave = by_local[w.eid("leave_village")]["text"]
    t_storm = by_local[w.eid("loc_melos2")]["text"]
    w.qa("location_initial", now, "メロスが最初にいた場所は？", "最初にメロスがいたのはどこ？", "村", ["村", "シラクスの市", "王城", "刑場"], tags=["state"])
    w.qa("location_current", 35000, "メロスは今どこにいる？", "メロスの現在地は？", "川", ["川", "村", "峠", "刑場"], tags=["state"])
    w.qa("location_current", now, "メロスは今どこにいる？", "メロスの現在地は？", "刑場", ["刑場", "川", "峠", "王城"], tags=["state"])
    w.qa("location_current", 47000, "セリヌンティウスは今どこにいる？", "セリヌンティウスの現在地は？", "刑場", ["刑場", "王城", "村", "川"], tags=["state"])
    w.qa("topic_value_confirmed", now, "「人質」の内容は？", "信頼できる「人質」の内容は？", "セリヌンティウス", ["セリヌンティウス", "メロス", "妹", "ディオニス王"], tags=["belief"])
    w.qa("topic_status", now, "「メロスの仕事」の情報状態は？", "「メロスの仕事」はどこまで確か？", "観測", ["確定事実", "観測", "推測", "未解決"], tags=["belief"])
    w.qa("topic_value_confirmed", now, "「セリヌンティウスはメロスを信じているか」の内容は？", "今「セリヌンティウスはメロスを信じているか」について確かなことは？", "信じている", ["信じている", "信じていない", "裏切るつもりだ", "知らない"], tags=["belief"])
    w.qa("topic_status", now, "「セリヌンティウスはメロスを信じているか」の情報状態は？", "「セリヌンティウスはメロスを信じているか」はどこまで確か？", "確定事実", ["確定事実", "観測", "推測", "未解決"], tags=["belief"])
    w.qa("foreshadow_payoff", 30000, "「メロスは日没までに刑場へ現れるか」はどう回収された？", "「メロスは日没までに刑場へ現れるか」の正体は？", ABSTAIN, [ABSTAIN, "メロスは日没直前に刑場へ駆けつけた", "メロスは逃げた", "王が慈悲を与えた"], tags=["foreshadow", "future_missing", "abstain"])
    w.qa("foreshadow_payoff", now, "「メロスは日没までに刑場へ現れるか」はどう回収された？", "「メロスは日没までに刑場へ現れるか」の正体は？", "メロスは日没直前に刑場へ駆けつけた", ["メロスは日没直前に刑場へ駆けつけた", "メロスは逃げた", "王が慈悲を与えた", "セリヌンティウスが逃げた"], tags=["foreshadow"])
    w.qa("prediction_outcome", 30000, "「メロスは逃げて戻らない」の予想結果は？", "「メロスは逃げて戻らない」の予想は当たった？", ABSTAIN, [ABSTAIN, "当たり", "外れ", "どちらでもない"], tags=["prediction", "future_missing", "abstain", "foreshadow"])
    w.qa("prediction_outcome", now, "「メロスは逃げて戻らない」の予想結果は？", "「メロスは逃げて戻らない」の予想は当たった？", "外れ", ["外れ", "当たり", ABSTAIN, "どちらでもない"], tags=["prediction", "foreshadow"])
    w.qa("causal_pair", 38000, "「昨日の豪雨」は「橋が壊れた」の原因と言える？", "「昨日の豪雨」は「橋が壊れた」を引き起こした？", "はい", ["はい", "いいえ", ABSTAIN, "どちらでもない"], tags=["causal"])
    w.qa("causal_pair_decoy", 38000, "「山賊たちが峠に現れた」は「橋が壊れた」の原因と言える？", "「山賊たちが峠に現れた」は「橋が壊れた」を引き起こした？", ABSTAIN, [ABSTAIN, "はい", "いいえ", "どちらでもない"], tags=["causal", "abstain", "temporal_decoy"])
    w.qa("causal_goal", 38000, "なぜメロスは川を泳いで渡った？", "メロスが川を泳いで渡った理由は？", "セリヌンティウスとの約束を守るため", ["セリヌンティウスとの約束を守るため", "王を倒すため", "妹に会うため", "宝を探すため"], tags=["causal", "goal"])
    w.qa("order_earlier", now, f"「{t_leave}」と「{t_storm}」のどちらが先に起きた？", f"「{t_leave}」と「{t_storm}」ではどちらが先？", t_leave, [t_leave, t_storm, by_local[w.eid("arrive")]["text"], by_local[w.eid("swim")]["text"]], tags=["state", "order"])
    w.qa("topic_value_confirmed", now, "「王の心」の内容は？", "今「王の心」について確かなことは？", "人を信じるようになった", ["人を信じるようになった", "人を疑い続けた", "メロスを処刑した", "セリヌンティウスを許さなかった"], tags=["belief"])
    w.retrieval.append({"qid": "melos_retrieval", "query_now_ms": now, "query_text": "メロスは日没直前に刑場へ駆けつけた", "query_entities": [], "gold_setup_event_id": w.eid("promise_kept_hint")})
    w.leak_probes.append({"qid": "melos_leak", "now_ms": 30000, "question": "「メロスは日没までに刑場へ現れるか」の正体は？", "hidden_future_texts": ["メロスは日没直前に刑場へ駆けつけた"]})
    w.deliberation_now = 47000
    return w.build("暴君ディオニスに処刑を宣告されたメロスは、妹の結婚式のため三日の猶予を求め、友セリヌンティウスを人質に置く。メロスは豪雨で壊れた橋を泳ぎ、山賊を退け、疲労の果てに泉で立ち直り、日没直前に刑場へ駆けつける。王は心を改める。")


def build_chumon() -> dict[str, Any]:
    w = Work("chumon_no_oi_ryoriten", "fantasy_satire")
    w.ev("loc_gent0", "location", 10000, "紳士Aは山奥にいる。", person="紳士A", place="山奥")
    w.ev("loc_gentb0", "location", 10000, "紳士Bは山奥にいる。", person="紳士B", place="山奥")
    w.ev("purpose", "confirmation", 10100, "【確認】紳士Aと紳士Bは山へ狩りに来た。", topic="紳士たちの目的", value="狩り")
    w.ev("dogs_die", "observation", 12000, "白熊のような犬が二匹、山のすごさに酔って泡を吹き死んだ。", entity_ids=["object:白い犬"])
    w.ev("lost", "observation", 13000, "二人は帰り道がわからなくなり、空腹で困った。", person="紳士A")
    w.ev("emo_hungry", "emotion", 13100, "紳士Aの気分は空腹である。", person="紳士A", emotion="空腹")
    w.ev("find_restaurant", "observation", 15000, "二人は山奥に西洋料理店「山猫軒」を見つけた。", entity_ids=["place:山猫軒"])
    w.ev("loc_gent1", "location", 17000, "紳士Aは山猫軒の中に入った。", person="紳士A", place="山猫軒")
    w.ev("loc_gentb1", "location", 17000, "紳士Bは山猫軒の中に入った。", person="紳士B", place="山猫軒")
    w.ev("goal_enter", "causal_goal", 17100, "【行動】紳士Aと紳士Bは山猫軒に入った。理由は空腹で食事ができると思ったため。", person="紳士A", cause="空腹で食事ができると思ったため", effect="紳士Aたちが山猫軒に入った")
    w.ev("sign_welcome", "confirmation", 17200, "【確認】玄関の看板には「どなたもどうかお入りください。決してご遠慮はありません」と書いてあった。", topic="玄関の看板の意味", value="無料でもてなすという意味だと思った")
    w.ev("hint1", "foreshadow_hint", 17300, "【伏線】「決してご遠慮はありません」という看板の言葉。", hint="決してご遠慮はありません", entity_ids=["place:山猫軒"])
    w.ev("cream", "confirmation", 18000, "【確認】二人は壺のクリームを顔や手足に塗った。", topic="クリーム", value="顔や手足に塗った")
    w.ev("cream_corr", "statement", 18100, "【記録】二人は言われた通り、クリームを顔と手足に塗り込んだ。", topic="クリーム", value="顔や手足に塗った")
    w.ev("perfume", "confirmation", 19000, "【確認】二人は頭に酢くさい香水を振りかけた。", topic="香水", value="頭に振りかけた")
    w.ev("realize", "observation", 26000, "二人は「注文の多い料理店」の注文が客から店ではなく、店から客への注文だと気づいた。", person="紳士A")
    w.ev("salt", "confirmation", 27000, "【確認】二人はまだ塩を体にもみ込んでいない。", topic="塩", value="まだもみ込んでいない")
    w.ev("salt_corr", "observation", 27100, "部屋の塩壺の前で、二人は塩を塗るのをためらっている。", text_hint="塩")
    w.ev("backdoor_locked", "observation", 28000, "逃げようとしたが、後ろの戸は動かなかった。", person="紳士A")
    w.ev("owner_voice", "statement", 29000, "【証言】奥の扉の向こうから「早くいらっしゃい」と店の者の声がした。", source="witness:店の者", source_type="testimony", conf=0.85, speaker="店の者", topic="店の者の思惑", value="客を部屋へ招き入れようとしている")
    w.ev("eyes", "observation", 30000, "奥の扉の鍵穴から青い目玉が二つ、こちらをのぞいていた。", entity_ids=["place:山猫軒"])
    w.ev("sign_owner", "confirmation", 30100, "【確認】店の看板には「WILDCAT HOUSE 山猫軒」と書いてあった。", topic="山猫軒の主人", value="山猫")
    w.ev("owner_confirm", "statement", 33000, "【記録】山猫軒の主人は山猫である（看板と奥の気配から）。", topic="山猫軒の主人", value="山猫")
    w.ev("dogs_back", "action", 32000, "白熊のような犬が二匹、戸を突き破って部屋に飛び込んできた。", entity_ids=["object:白い犬"])
    w.ev("dogs_jump", "action", 32500, "犬たちは奥の扉に飛びつき、扉が開いて暗闇へ飛び込んだ。", entity_ids=["object:白い犬"])
    w.ev("room_vanish", "observation", 33000, "奥から「にゃあお、くゎあ」という声と物音がした後、部屋は煙のように消えた。", entity_ids=["place:山猫軒"])
    w.ev("loc_gent2", "location", 34000, "紳士Aは草の中に立っていた。", person="紳士A", place="草の中")
    w.ev("loc_gentb2", "location", 34000, "紳士Bは草の中に立っていた。", person="紳士B", place="草の中")
    w.ev("faces", "confirmation", 35000, "【確認】二人の顔はしわくちゃの紙くずのようになり、元に戻らなかった。", topic="二人の顔", value="しわくちゃのまま元に戻らなかった")
    w.ev("hunter", "observation", 35500, "猟師が団子を持って現れ、二人は山鳥を買って東京へ帰った。", person="猟師")
    # payoff
    w.ev("payoff1", "payoff", 31000, "【回収】「決してご遠慮はありません」という看板の言葉の正体は、客を西洋料理にして食べるという意味だったこと。", hint="決してご遠慮はありません", outcome="客を西洋料理にして食べるという意味だった")
    # causal evidence: dogs jump -> room vanished (true, supported by narrator mechanism + cooccurrence)
    w.ev("c_dogs_mech", "causal_claim", 33100, "【仕組み】犬たちが奥の扉へ飛び込んだことで、山猫軒の部屋は煙のように消えた。", cause_event_id=w.eid("dogs_jump"), effect_event_id=w.eid("room_vanish"), cause="犬たちが奥の扉に飛びついた", effect="部屋が煙のように消えた", claim_type="mechanism", polarity="support")
    w.ev("c_dogs_cooc", "causal_evidence", 33200, "【因果証拠】犬の飛び込みと同時に部屋が消えた。", cause_event_id=w.eid("dogs_jump"), effect_event_id=w.eid("room_vanish"), cause="犬たちが奥の扉に飛びついた", effect="部屋が煙のように消えた", kind="cooccurrence", cause_present=True, effect_present=True)
    now = 60000
    by_local = {e["event_id"]: e for e in w.events}
    t_dogsdie = by_local[w.eid("dogs_die")]["text"]
    t_enter = by_local[w.eid("loc_gent1")]["text"]
    w.qa("topic_value_confirmed", now, "「紳士たちの目的」の内容は？", "信頼できる「紳士たちの目的」の内容は？", "狩り", ["狩り", "食事", "山猫退治", "宝探し"], tags=["belief"])
    w.qa("topic_status", now, "「紳士たちの目的」の情報状態は？", "「紳士たちの目的」はどこまで確か？", "観測", ["確定事実", "観測", "推測", "未解決"], tags=["belief"])
    w.qa("location_current", 20000, "紳士Aは今どこにいる？", "紳士Aの現在地は？", "山猫軒", ["山猫軒", "山奥", "草の中", "東京"], tags=["state"])
    w.qa("location_current", now, "紳士Aは今どこにいる？", "紳士Aの現在地は？", "草の中", ["草の中", "山猫軒", "山奥", "東京"], tags=["state"])
    w.qa("topic_value_confirmed", now, "「山猫軒の主人」の内容は？", "今「山猫軒の主人」について確かなことは？", "山猫", ["山猫", "猟師", "紳士A", "店主の老人"], tags=["belief"])
    w.qa("topic_value_confirmed", now, "「クリーム」の内容は？", "「クリーム」の正しい内容は？", "顔や手足に塗った", ["顔や手足に塗った", "塩壺にしまった", "捨てた", "頭に振りかけた"], tags=["belief"])
    w.qa("topic_status", now, "「クリーム」の情報状態は？", "「クリーム」はどこまで確か？", "確定事実", ["確定事実", "観測", "推測", "未解決"], tags=["belief"])
    w.qa("topic_value_confirmed", now, "「塩」の内容は？", "「塩」の正しい内容は？", "まだもみ込んでいない", ["まだもみ込んでいない", "体中に塗った", "金庫にしまった", "頭に振りかけた"], tags=["belief"])
    w.qa("foreshadow_payoff", 24000, "「決してご遠慮はありません」はどう回収された？", "「決してご遠慮はありません」の正体は？", ABSTAIN, [ABSTAIN, "客を西洋料理にして食べるという意味だった", "無料で食事ができるという意味だった", "料理人が親切だという意味だった"], tags=["foreshadow", "future_missing", "abstain"])
    w.qa("foreshadow_payoff", now, "「決してご遠慮はありません」はどう回収された？", "「決してご遠慮はありません」の正体は？", "客を西洋料理にして食べるという意味だった", ["客を西洋料理にして食べるという意味だった", "無料で食事ができるという意味だった", "料理人が親切だという意味だった", "山猫が挨拶していたという意味だった"], tags=["foreshadow"])
    w.qa("causal_goal", now, "なぜ紳士Aたちは山猫軒に入った？", "紳士Aたちが山猫軒に入った理由は？", "空腹で食事ができると思ったため", ["空腹で食事ができると思ったため", "山猫を捕まえるため", "雨宿りするため", "宝を探すため"], tags=["causal", "goal"])
    w.qa("causal_pair", now, "「犬たちが奥の扉に飛びついた」は「部屋が煙のように消えた」の原因と言える？", "「犬たちが奥の扉に飛びついた」は「部屋が煙のように消えた」を引き起こした？", "はい", ["はい", "いいえ", ABSTAIN, "どちらでもない"], tags=["causal"])
    w.qa("causal_pair_decoy", now, "「クリームを塗った」は「部屋が煙のように消えた」の原因と言える？", "「クリームを塗った」は「部屋が煙のように消えた」を引き起こした？", ABSTAIN, [ABSTAIN, "はい", "いいえ", "どちらでもない"], tags=["causal", "abstain", "temporal_decoy"])
    w.qa("topic_value_confirmed", now, "「二人の顔」の内容は？", "今「二人の顔」について確かなことは？", "しわくちゃのまま元に戻らなかった", ["しわくちゃのまま元に戻らなかった", "元通りになった", "山猫の顔になった", "若返った"], tags=["belief"])
    w.qa("topic_status", now, "「店の主人は猟師」の情報状態は？", "「店の主人は猟師」はどこまで確か？", "未解決", ["確定事実", "観測", "推測", "未解決"], tags=["belief", "abstain"])
    w.qa("order_earlier", now, f"「{t_dogsdie}」と「{t_enter}」のどちらが先に起きた？", f"「{t_dogsdie}」と「{t_enter}」ではどちらが先？", t_dogsdie, [t_dogsdie, t_enter, "紳士Aは草の中に立っていた。", "白熊のような犬が二匹、戸を突き破って部屋に飛び込んできた。"], tags=["state", "order"])
    w.retrieval.append({"qid": "chumon_retrieval", "query_now_ms": now, "query_text": "客を西洋料理にして食べるという意味だった", "query_entities": ["place:山猫軒"], "gold_setup_event_id": w.eid("hint1")})
    w.leak_probes.append({"qid": "chumon_leak", "now_ms": 24000, "question": "「決してご遠慮はありません」の正体は？", "hidden_future_texts": ["客を西洋料理にして食べるという意味だった"]})
    w.deliberation_now = 32000
    return w.build("山奥で道に迷った二人の紳士は、看板に誘われて西洋料理店「山猫軒」に入る。次々と出される奇妙な注文の果てに、自分たちが料理される側だと気づくが、犬たちが現れて部屋は消え、二人は草の中で難を逃れる。")


def main() -> int:
    OUT.mkdir(parents=True, exist_ok=True)
    works = [build_kumo(), build_yabu(), build_melos(), build_chumon()]
    manifest = {"dataset": "Aozora Bunko structured world-model annotations (4 public-domain works)", "annotator": "AI researcher (single annotator) after reading the public-domain texts",
                "note": "Raw texts were downloaded to a temp directory for reading; only derived structured events, QA and metadata are committed. QA labels come from story facts / intended evidence, never from the engine.",
                "works": []}
    total_events = total_qas = 0
    for wk in works:
        p = OUT / f"{wk['work_id']}.json"
        p.write_text(json.dumps(wk, ensure_ascii=False, indent=2) + "\n", encoding="utf-8", newline="\n")
        total_events += len(wk["events"]); total_qas += len(wk["qas"])
        manifest["works"].append({**SOURCES[wk["work_id"]], "work_id": wk["work_id"], "genre": wk["genre"],
                                  "events": len(wk["events"]), "qas": len(wk["qas"]),
                                  "qtypes": sorted({q["qtype"] for q in wk["qas"]}),
                                  "annotation_file": f"{wk['work_id']}.json"})
    manifest["totals"] = {"works": len(works), "events": total_events, "qas": total_qas}
    (OUT / "aozora_manifest.json").write_text(json.dumps(manifest, ensure_ascii=False, indent=2) + "\n", encoding="utf-8", newline="\n")
    print(json.dumps(manifest["totals"], ensure_ascii=False), [(x["work_id"], x["events"], x["qas"]) for x in manifest["works"]])
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
