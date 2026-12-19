"""Synthetic Dynamic World benchmark generator (hidden generative world -> observations -> QA).

The generator simulates a hidden world (states, causal structure, future propositions, foreshadow
setups/payoffs, deliberations) and then emits noisy, delayed, duplicated and contradictory
observations.  Gold labels and QA answers are derived from the hidden world / intended evidence
mapping, NEVER from the inference engine.  Dev (40 scenarios) and test (30 scenarios) use different
seeds and entity pools; test additionally includes an unseen genre (historical).
"""
from __future__ import annotations

import argparse
import hashlib
import json
import math
import random
import sys
from pathlib import Path
from typing import Any

ROOT = Path(__file__).resolve().parent.parent
if str(ROOT) not in sys.path:
    sys.path.insert(0, str(ROOT))

from dwb.calibration import clip_prob, logit, sigmoid
from dwb.text import is_abstain_text

ABSTAIN = "判断できない"

# ---------------------------------------------------------------------------
# Genre vocabulary pools (dev: first 4 genres, test: includes unseen "historical")
# ---------------------------------------------------------------------------
GENRES: dict[str, dict[str, Any]] = {
    "mystery": {
        "persons": ["アキ", "リク", "ヒナ", "ヨル", "ツムギ", "イツキ", "コハル", "マコト", "シオリ", "タクミ"],
        "places": ["海岸", "美術館", "峠", "商店街", "空港", "神社", "灯台", "旧港"],
        "objects": ["虹色のガラス", "鉄の指輪", "木の実", "光る砂", "星の欠片", "古い鍵", "銀の鈴", "青い栞"],
        "emotions": ["興奮", "心配", "落ち込み", "平静", "緊張", "安心"],
        "orgs": ["調査組合", "港の自治会", "美術館友の会", "灯台守の会"],
        "topic_values": ["海岸", "美術館", "峠", "商店街", "空港", "神社", "灯台", "旧港", "中止", "開催", "施錠中", "開放中"],
        "hints": [("灯台の奇妙な物音", "風で古い鐘が鳴っていた"), ("美術館の消えた絵", "倉庫の奥に隠されていた"), ("峠の白い影", "霧に映った看板だった")],
        "issues": [("消えた鍵の行方", "岬の洞窟で見つかった"), ("盗まれた手紙の在り処", "金庫の裏から出てきた"), ("謎の足跡の正体", "若い漁師のものだった")],
        "goal_reasons": ["妹を探すため", "約束を守るため", "証拠を確かめるため", "友を助けるため"],
        "pred_props": ["明日の灯台見学は予定通り行われる", "港の橋は週末までに直る", "美術館の特別展は延長される", "峠の道は夕方に開通する", "調査組合の会合は中止になる", "旧港の花火は予定通り打ち上がる"],
        "noise_nouns": ["軋み", "物音", "影", "気配", "ざわめき"],
    },
    "scifi": {
        "persons": ["ノア", "レイ", "ミラ", "ゼン", "ユイ", "カイト", "セナ", "トワ", "イオ", "ルカ"],
        "places": ["軌道ステーション", "実験棟", "ドック", "居住区", "発電ブロック", "観測デッキ", "格納庫", "地下プラント"],
        "objects": ["量子コア", "補修ドローン", "暗号キー", "記憶チップ", "燃料カプセル", "古い回路基板", "信号受信機", "青色の発光体"],
        "emotions": ["高揚", "不安", "落胆", "冷静", "焦り", "安心"],
        "orgs": ["航行委員会", "整備班", "科学班", "保安部"],
        "topic_values": ["軌道ステーション", "実験棟", "ドック", "居住区", "発電ブロック", "観測デッキ", "作動", "停止", "承認", "却下", "安全", "危険"],
        "hints": [("ドックの異常な振動", "冷却ファンの不具合だった"), ("観測デッキの赤い光", "外部センサーの誤作動だった"), ("通信の途切れ", "隕石の影響だった")],
        "issues": [("行方不明の補修ドローン", "格納庫の隅で発見された"), ("消えた暗号キーの在り処", "予備記憶域に保存されていた"), ("謎の信号の発信源", "古いビーコンだった")],
        "goal_reasons": ["仲間を救うため", "装置を止めるため", "データを守るため", "約束を果たすため"],
        "pred_props": ["次の補給船は予定通り到着する", "発電ブロックは夜までに復旧する", "実験棟の点検は延長される", "保安部の訓練は中止になる", "観測デッキの公開は実施される", "ドックの修理は週明けに終わる"],
        "noise_nouns": ["振動", "ノイズ", "警告音", "光", "気配"],
    },
    "fantasy": {
        "persons": ["アル", "ミレ", "ソラ", "ルーン", "フィナ", "ガル", "リリ", "トール", "エマ", "ディン"],
        "places": ["王都", "森の砦", "湖の塔", "鉱山町", "古戦場", "魔法学院", "風の谷", "北の関所"],
        "objects": ["月光の杖", "竜の鱗", "封印の書", "星の羅針盤", "いにしえの鍵", "銀の盾", "賢者の石", "風のマント"],
        "emotions": ["期待", "恐れ", "悲しみ", "落ち着き", "憤り", "安堵"],
        "orgs": ["王国騎士団", "魔法学院", "森の守り手", "鉱山ギルド"],
        "topic_values": ["王都", "森の砦", "湖の塔", "鉱山町", "古戦場", "魔法学院", "開会", "閉会", "封印", "解除", "味方", "敵"],
        "hints": [("古い塔の唸り声", "竜の眠り息だった"), ("森の奥の青い炎", "賢者の石の輝きだった"), ("湖に浮かぶ影", "月の反射だった")],
        "issues": [("失われた王印の行方", "湖の塔の祭壇で見つかった"), ("消えた見習いの正体", "森の精霊だった"), ("封印の書の鍵", "騎士団の宝庫にあった")],
        "goal_reasons": ["村を守るため", "仲間を救うため", "封印を解くため", "約束を果たすため"],
        "pred_props": ["王都の祭りは予定通り開かれる", "森の砦は夜までに修復される", "魔法学院の試験は延長される", "鉱山ギルドの会合は中止になる", "湖の塔の見学は実施される", "北の関所は週末に開く"],
        "noise_nouns": ["唸り声", "炎", "影", "気配", "ざわめき"],
    },
    "slice_of_life": {
        "persons": ["ハル", "ナナ", "コウ", "ミサキ", "ユウ", "アオイ", "ケン", "モモ", "リョウ", "サクラ"],
        "places": ["商店街", "河原", "喫茶店", "図書館", "公園", "商店街の角", "駅前", "住宅街"],
        "objects": ["銀のコイン", "古いノート", "青い傘", "手作りクッキー", "写真立て", "文庫本", "赤いマフラー", "木の栞"],
        "emotions": ["うきうき", "もやもや", "しょんぼり", "おだやか", "どきどき", "ほっとした"],
        "orgs": ["商店街組合", "図書館ボランティア", "喫茶店の常連会", "町内会"],
        "topic_values": ["商店街", "河原", "喫茶店", "図書館", "公園", "駅前", "中止", "開催", "予約済み", "空き", "賛成", "反対"],
        "hints": [("喫茶店の古い時計の音", "店主が直した柱時計だった"), ("河原の忘れ物の袋", "昨日の花火大会のものだった"), ("図書館の消えた本", "返却棚に置かれていた")],
        "issues": [("なくした合鍵の行方", "ポケットの奥から出てきた"), ("消えた写真の行方", "アルバムに挟まっていた"), ("謎の差出人の正体", "昔のクラスメイトだった")],
        "goal_reasons": ["友達に返すため", "約束を守るため", "忘れ物を届けるため", "感謝を伝えるため"],
        "pred_props": ["週末の商店街の催しは開催される", "河原の掃除は午前中に終わる", "喫茶店の営業時間は延長される", "図書館の休館は延長される", "公園の花火は予定通り行われる", "駅前の工事は週明けに終わる"],
        "noise_nouns": ["物音", "気配", "ざわめき", "影", "声"],
    },
    "historical": {
        "persons": ["セイジ", "トメ", "カンタ", "オトヨ", "ゲンゾウ", "ハツ", "シンゴ", "イネ", "キチ", "マツ"],
        "places": ["宿場町", "港町", "城下町", "農村", "鉱山", "番所", "市場", "渡し場"],
        "objects": ["古い巻物", "銅の印", "漆の箱", "木の札", "陶器の壺", "太刀", "算盤", "手紙"],
        "emotions": ["喜び", "案じ", "沈み", "落ち着き", "いらだち", "安堵"],
        "orgs": ["問屋組合", "町奉行所", "宿場の名主", "鉱山の組合"],
        "topic_values": ["宿場町", "港町", "城下町", "農村", "鉱山", "番所", "中止", "開催", "許可", "禁止", "賛成", "反対"],
        "hints": [("番所の夜中の鐘", "渡し守が鳴らした合図だった"), ("蔵の奥の光", "窓から差す月明かりだった"), ("市場のうわさ話", "旅人の見間違いだった")],
        "issues": [("消えた年貢の記録", "問屋の倉庫にあった"), ("紛失した銅の印の行方", "番所の棚から出てきた"), ("謎の旅人の正体", "お尋ね者ではなかった")],
        "goal_reasons": ["村を守るため", "証文を届けるため", "恩返しのため", "真実を確かめるため"],
        "pred_props": ["秋の市場は予定通り開かれる", "渡し船は夕方までに再開する", "宿場の祭りは延期される", "番所の取り調べは長引く", "城下町の検分は実施される", "鉱山の作業は週明けに再開する"],
        "noise_nouns": ["物音", "影", "ざわめき", "気配", "声"],
    },
}
DEV_GENRES = ["mystery", "scifi", "fantasy", "slice_of_life"]
TEST_GENRES = ["mystery", "scifi", "fantasy", "slice_of_life", "historical"]


def _git_hash_int(text: str) -> int:
    return int(hashlib.sha256(text.encode("utf-8")).hexdigest()[:12], 16)


class ScenarioBuilder:
    def __init__(self, split: str, idx: int, seed: int, genre: str) -> None:
        self.split = split
        self.idx = idx
        self.seed = seed
        self.genre = genre
        self.sid = f"{split}{idx:03d}"
        self.rng = random.Random(seed)
        self.P = GENRES[genre]
        self.events: list[dict[str, Any]] = []
        self._by_local: dict[str, dict[str, Any]] = {}
        self.qas: list[dict[str, Any]] = []
        self.forecast_items: list[dict[str, Any]] = []
        self.forecast_early_items: list[dict[str, Any]] = []
        self.retrieval_items: list[dict[str, Any]] = []
        self.deliberation_items: list[dict[str, Any]] = []
        self.recovery_items: list[dict[str, Any]] = []
        self.contradiction_items: list[dict[str, Any]] = []
        self.legit_transitions: list[dict[str, Any]] = []
        self.dup_items: list[dict[str, Any]] = []
        self.future_leak_probes: list[dict[str, Any]] = []
        self.causal_gt: dict[str, Any] = {"true_edges": [], "false_edges": [], "held_edges": []}
        # deterministic rotated entities (distinct per scenario, disjoint pools between splits by seed)
        rng = self.rng
        self.persons = self._pick(self.P["persons"], 4)
        self.A, self.B, self.C, self.D = self.persons
        pl = self._pick(self.P["places"], 6)
        self.P1, self.P2, self.P3, self.P4, self.P5, self.hint_place = pl
        self.places = pl
        ob = self._pick(self.P["objects"], 6)
        self.O1, self.O2, self.O3, self.O4, self.O5, self.payoff_obj = ob
        self.objects = ob
        em = self._pick(self.P["emotions"], 4)
        self.E1, self.E2, self.E3, self.E4 = em
        org = self._pick(self.P["orgs"], 2)
        self.G1, self.G2 = org
        self.topic_values = list(self.P["topic_values"])
        self.hints = list(self.P["hints"])
        self.issues = list(self.P["issues"])
        self.props = list(self.P["pred_props"])
        # 21 causal labels built from genre vocabulary
        self.causal_labels = self._make_causal_labels()
        # 9 topic names
        self.T1 = f"{self.P1}の催しの場所"
        self.T2 = f"{self.O1}の保管場所"
        self.T3 = f"{self.P2}の橋の点検結果"
        self.T_INFER = f"{self.D}の来訪理由"
        self.T_RETRACT = f"{self.P3}の倉庫の鍵の場所"
        self.T_DEDUP = f"{self.O2}の本当の持ち主"
        self.T_RO = f"{self.O3}のうわさの出所"
        self.T_SA = f"{self.P4}の門の状態"
        self.T_CONC = f"{self.G1}の会合の可否"
        self.hint_text, self.outcome_text = self.hints[self.idx % len(self.hints)]
        self.issue_text, self.resolution_text = self.issues[self.idx % len(self.issues)]
        self.goal_cause = self.P["goal_reasons"][self.idx % len(self.P["goal_reasons"])]
        self._used_texts: set[str] = set()

    # -- helpers --------------------------------------------------------------
    def _pick(self, lst: list[str], k: int) -> list[str]:
        n = len(lst)
        start = (self.idx * 3 + _git_hash_int(self.genre + self.split) % n) % n
        out: list[str] = []
        step = 1
        while len(out) < k:
            v = lst[(start + len(out) * step + self.idx) % n]
            if v not in out:
                out.append(v)
            else:
                # deterministic fallback scan
                for cand in lst:
                    if cand not in out:
                        out.append(cand)
                        break
        return out

    def _make_causal_labels(self) -> list[str]:
        P, places, objects, persons = self.P, self.places, self.objects, self.persons
        cands = [
            f"{places[0]}の橋が崩れた", f"{places[1]}で停電が起きた", f"{places[2]}の警報が鳴った", f"{places[3]}の門が施錠された",
            f"{objects[0]}が隠された", f"{objects[1]}が見つかった", f"{objects[2]}が壊れた", f"{objects[3]}が盗まれた",
            f"{persons[0]}が現場を離れた", f"{persons[1]}が証言を変えた", f"{persons[2]}が計画を止めた", f"{persons[3]}が合図を送った",
            f"{places[1]}の明かりが消えた", f"{places[2]}の道が塞がれた", f"{places[4]}で混乱が起きた", f"{places[3]}の予定が変更された",
            f"{persons[0]}が{k}を見つけた" if False else f"{persons[0]}が依頼を引き受けた",
            f"{persons[1]}が約束を破った", f"{persons[2]}が記録を消した", f"{persons[3]}が道具を貸した", "天候が急変した",
            "知らせが届いた", "費用が不足した", "時間が足りなくなった",
        ]
        out: list[str] = []
        for c in cands:
            if c not in out:
                out.append(c)
        return out

    def T(self, text: str) -> str:
        """Ensure event text uniqueness within the scenario (order QA compares exact text)."""
        t = text
        k = 1
        while t in self._used_texts:
            k += 1
            t = f"{text}（記録{k}）"
        self._used_texts.add(t)
        return t

    def E(self, local: str, etype: str, media: int, *, source: str = "sensor:cam", confidence: float = 0.9,
          state: str = "observed", text: str | None = None, available: int | None = None, **kw: Any) -> str:
        media = int(media)
        available = media if available is None else int(available)
        eid = f"{self.sid}_{local}"
        attrs = dict(kw.pop("attrs", {}) or {})
        for k2 in list(kw.keys()):
            if k2 in ("person", "place", "owner", "object", "emotion", "a", "b", "relation", "organization",
                      "topic", "value", "cause", "effect", "claim_type", "polarity", "implicit", "hint", "outcome",
                      "resolves", "resolution", "issue", "proposition", "proposition_id", "probability", "occurs",
                      "direction", "strength", "base_rate", "target_ms", "claimant", "speaker", "resolves_prediction",
                      "kind", "cause_event_id", "effect_event_id", "cause_present", "effect_present", "blocking"):
                attrs[k2] = kw.pop(k2)
        ev: dict[str, Any] = {
            "event_id": eid, "event_type": etype, "media_ms": media, "available_ms": available,
            "source": source, "confidence": float(confidence), "state": state,
            "text": self.T(text if text is not None else f"{etype}:{local}"),
            "entity_ids": list(kw.pop("entity_ids", [])), "attrs": attrs, "origin": "synthetic",
            "derived_from": list(kw.pop("derived_from", [])), "lineage_roots": list(kw.pop("lineage_roots", [])),
            "supersedes_event_id": kw.pop("supersedes_event_id", None),
            "retracts_event_id": kw.pop("retracts_event_id", None),
            "expires_at": kw.pop("expires_at", None),
        }
        for k3, v3 in kw.items():
            ev[k3] = v3
        self.events.append(ev)
        self._by_local[local] = ev
        return eid

    def eid(self, local: str) -> str:
        return self._by_local[local]["event_id"]

    def add_qa(self, qtype: str, now: int, question: str, alt_question: str, gold: str, pool: list[str],
               tags: list[str] | None = None, *, abstain_gold: bool = False, explicit_options: list[str] | None = None,
               cap: int = 10 ** 15) -> None:
        rng = random.Random(_git_hash_int(f"{self.seed}|{qtype}|{now}|{question}"))
        if explicit_options is not None:
            options = list(explicit_options)
            orig_gold = options.index(gold)
            # shuffle while tracking gold
            pairs = [(o, i == orig_gold) for i, o in enumerate(options)]
            rng.shuffle(pairs)
            options = [o for o, _ in pairs]
            gold_index = next(i for i, (o, is_gold) in enumerate(pairs) if is_gold)
        else:
            cands = [x for x in dict.fromkeys(pool) if x != gold and not (gold == ABSTAIN and is_abstain_text(x))]
            if gold != ABSTAIN and is_abstain_text(gold):
                cands = [x for x in cands if not is_abstain_text(x)]
            rng.shuffle(cands)
            distract = cands[:3]
            k = 1
            while len(distract) < 3:
                cand = f"別の候補{k}"
                if cand not in distract and cand != gold:
                    distract.append(cand)
                k += 1
            options = [gold] + distract
            rng.shuffle(options)
            gold_index = options.index(gold)
        qid = f"{self.sid}_{qtype}_{len(self.qas)}"
        self.qas.append({
            "qid": qid, "scenario_id": self.sid, "split": self.split, "genre": self.genre, "qtype": qtype,
            "now_ms": int(now), "cap_ms": int(cap), "question": question, "alt_question": alt_question,
            "options": options, "gold_index": gold_index, "gold_answer": gold,
            "abstain_gold": bool(abstain_gold or gold == ABSTAIN), "tags": list(tags or []),
        })

    # -- generation -----------------------------------------------------------
    def build(self) -> dict[str, Any]:
        A, B, C, D = self.A, self.B, self.C, self.D
        P1, P2, P3, P4, P5, hint_place = self.places
        O1, O2, O3, O4, O5, payoff_obj = self.objects
        rng = self.rng
        pools = {
            "places": self.places + [self.P["places"][-1]] * 0, "names": self.persons + self.P["persons"][:4],
            "objects": self.objects + self.P["objects"][:2], "emotions": self.P["emotions"],
            "orgs": self.P["orgs"], "topic": self.topic_values,
        }
        # ================= state: initial world =================
        self.E("locA0", "location", 0, source="sensor:cam_a", confidence=0.95, person=A, place=P1, text=f"{A}は{P1}にいる。", entity_ids=[f"person:{A}", f"place:{P1}"])
        self.E("locB0", "location", 0, source="sensor:cam_b", confidence=0.95, person=B, place=P2, text=f"{B}は{P2}にいる。", entity_ids=[f"person:{B}", f"place:{P2}"])
        self.E("locC0", "location", 0, source="sensor:cam_c", confidence=0.93, person=C, place=P3, expires_at=300000, text=f"{C}は{P3}にいる。", entity_ids=[f"person:{C}", f"place:{P3}"])
        self.E("own1_0", "possession", 0, source="sensor:gate", confidence=0.95, owner=A, object=O1, text=f"{A}は{O1}を持っている。")
        self.E("own2_0", "possession", 0, source="sensor:gate", confidence=0.95, owner=C, object=O2, text=f"{C}は{O2}を持っている。")
        self.E("own3_0", "possession", 0, source="sensor:gate", confidence=0.95, owner=B, object=O3, text=f"{B}は{O3}を持っている。")
        self.E("relAB0", "relation", 0, source="witness:observer", confidence=0.90, a=A, b=B, relation="cooperates", text=f"{A}と{B}は協力している。")
        self.E("relCD0", "relation", 0, source="witness:observer", confidence=0.85, a=C, b=D, relation="talks_to", text=f"{C}と{D}は会話している。")
        self.E("memA0", "member_of", 10000, source="doc:roster", confidence=0.92, person=A, organization=self.G1, text=f"{A}は{self.G1}に所属している。")
        self.E("memC0", "member_of", 50000, source="doc:roster", confidence=0.90, person=C, organization=self.G2, text=f"{C}は{self.G2}に所属している。")
        self.E("emoA0", "emotion", 30000, source="sensor:cam_a", confidence=0.85, person=A, emotion=self.E1, expires_at=300000, text=f"{A}の気分は{self.E1}である。")
        self.E("emoB0", "emotion", 30000, source="sensor:cam_b", confidence=0.85, person=B, emotion=self.E3, text=f"{B}の気分は{self.E3}である。")

        # ================= state transitions =================
        self.E("locA1", "location", 120000, source="sensor:cam_a", confidence=0.95, person=A, place=P2, text=f"{A}は{P2}に着いた。", entity_ids=[f"person:{A}", f"place:{P2}"])
        self.E("locB1", "location", 200000, available=330000, source="sensor:cam_b", confidence=0.94, person=B, place=P3, text=f"{B}は{P3}へ移動した。", entity_ids=[f"person:{B}", f"place:{P3}"])
        self.E("locC1", "location", 220000, available=360000, source="sensor:cam_c", confidence=0.93, person=C, place=P1, text=f"{C}は{P1}へ移動した。", entity_ids=[f"person:{C}", f"place:{P1}"])
        self.E("locD1", "location", 800000, source="sensor:cam_d", confidence=0.92, person=D, place=P4, text=f"{D}は{P4}に現れた。", entity_ids=[f"person:{D}", f"place:{P4}"])
        self.E("own1_1", "possession", 180000, source="sensor:gate", confidence=0.95, owner=B, object=O1, text=f"{B}は{O1}を受け取った。")
        self.E("own3_1", "possession", 420000, source="doc:receipt", confidence=0.93, owner=D, object=O3, text=f"{D}は{O3}を譲り受けた。")
        self.E("emoA1", "emotion", 200000, source="sensor:cam_a", confidence=0.88, person=A, emotion=self.E2, text=f"{A}の気分は{self.E2}に変わった。")
        self.E("relAB1", "relation", 340000, source="witness:observer", confidence=0.88, a=A, b=B, relation="conflicts", text=f"{A}と{B}は対立し始めた。")
        for var, frm, to, at in [
            (f"location:{A}", P1, P2, 120000), (f"location:{B}", P2, P3, 330000), (f"location:{C}", P3, P1, 360000),
            (f"possession:{O1}", A, B, 180000), (f"possession:{O3}", B, D, 420000), (f"emotion:{A}", self.E1, self.E2, 200000),
            (f"relation:{min(A, B)}|{max(A, B)}", "cooperates", "conflicts", 340000),
        ]:
            self.legit_transitions.append({"variable": var, "from": frm, "to": to, "at_ms": at})

        # ================= topics / beliefs =================
        tv = self.topic_values
        vals = rng.sample(tv, min(len(tv), 10))
        # distinct pairs helper
        def pair() -> tuple[str, str]:
            x, y = rng.sample(tv, 2)
            return x, y
        V1, W1 = pair(); V2, _ = pair(); V3a, V3b = pair(); V_inf, _ = pair(); V_ret, W_ret = pair()
        V_du, W_du = pair(); W_ro, _ = pair(); V_sa, W_sa = pair(); V_c, W_c = pair()
        self.topic_truth = {"T1": V1, "T2": V2, "T3": None, "T_INFER": V_inf, "T_RETRACT": V_ret, "T_DEDUP": V_du,
                            "T_RO": None, "T_SA": W_sa, "T_CONC": W_c}
        self.E("t1_weak", "statement", 60000, source="witness:townsperson", confidence=0.30, state="uncertain", topic=self.T1, value=W1, text=f"【証言】{self.T1}は{W1}だという。")
        self.E("t1_conf", "confirmation", 140000, source="doc:archive1", confidence=0.93, topic=self.T1, value=V1, text=f"【確認】{self.T1}は{V1}である。")
        self.E("t1_corr", "statement", 150000, source="doc:archive2", confidence=0.92, topic=self.T1, value=V1, text=f"【確認】{self.T1}は{V1}である（独立資料）。")
        self.E("t2_conf", "confirmation", 140000, source="doc:archive3", confidence=0.92, topic=self.T2, value=V2, text=f"【確認】{self.T2}は{V2}である。")
        self.E("t_infer", "statement", 160000, source="inference:analyst", confidence=0.90, state="inferred", topic=self.T_INFER, value=V_inf, derived_from=[self.eid("t2_conf")], text=f"【推測】{self.T_INFER}は{V_inf}と推測される。")
        self.E("t3_a", "confirmation", 200000, source="doc:committee_a", confidence=0.92, topic=self.T3, value=V3a, text=f"【確認】{self.T3}は{V3a}である。")
        self.E("t3_b", "statement", 210000, source="doc:committee_b", confidence=0.92, topic=self.T3, value=V3b, text=f"【主張】{self.T3}は{V3b}である。")
        self.E("t_ret_ok", "confirmation", 140000, source="doc:ledger", confidence=0.92, topic=self.T_RETRACT, value=V_ret, text=f"【確認】{self.T_RETRACT}は{V_ret}である。")
        wrong_id = self.E("t_ret_wrong", "statement", 150000, source="sensor:noisy_cam", confidence=0.96, topic=self.T_RETRACT, value=W_ret, text=f"【観測】{self.T_RETRACT}は{W_ret}である。")
        self.E("t_ret_retract", "retraction", 210000, source="system:audit", confidence=0.95, retracts_event_id=wrong_id, text=f"【撤回】{self.T_RETRACT}に関する誤った観測を取り消す。")
        self.E("t_dedup_ok", "confirmation", 140000, source="doc:archive_du", confidence=0.93, topic=self.T_DEDUP, value=V_du, text=f"【確認】{self.T_DEDUP}は{V_du}である。")
        dwrong = self.E("t_dedup_wrong", "statement", 150000, source="sensor:glitch_cam", confidence=0.96, topic=self.T_DEDUP, value=W_du, text=f"【観測】{self.T_DEDUP}は{W_du}である。")
        for i, tm in enumerate((152000, 154000, 156000, 158000)):
            self.E(f"t_dedup_echo{i+1}", "claim", tm, source=f"doc:echo{i+1}", confidence=0.92, topic=self.T_DEDUP, value=W_du, derived_from=[dwrong], text=f"【転載{i+1}】{self.T_DEDUP}は{W_du}である。")
        self.E("t_dedup_corr1", "statement", 166000, source="doc:verified1", confidence=0.93, topic=self.T_DEDUP, value=V_du, text=f"【確認】{self.T_DEDUP}は{V_du}である（検証1）。")
        self.E("t_dedup_corr2", "statement", 174000, source="doc:verified2", confidence=0.93, topic=self.T_DEDUP, value=V_du, text=f"【確認】{self.T_DEDUP}は{V_du}である（検証2）。")
        self.E("t_ro", "statement", 150000, source="rumor:unknown", confidence=0.80, state="retracted", topic=self.T_RO, value=W_ro, text=f"【撤回済み】{self.T_RO}は{W_ro}だという噂。")
        self.E("t_sa_claim", "statement", 220000, source=f"witness:{A}", confidence=0.85, topic=self.T_SA, value=V_sa, speaker=A, person=A, text=f"【発言】{A}は「{self.T_SA}は{V_sa}だ」と言った。")
        self.E("t_sa_action", "action", 320000, source="sensor:cam_a", confidence=0.90, topic=self.T_SA, value=W_sa, speaker=A, person=A, text=f"【行動】{A}は{self.T_SA}が{W_sa}であることを示す行動をとった。")
        self.E("t_conc_claim", "statement", 240000, source=f"witness:{C}", confidence=0.80, topic=self.T_CONC, value=V_c, speaker=C, person=C, text=f"【発言】{C}は「{self.T_CONC}は{V_c}だ」と言った。")
        self.E("t_conc_obs", "observation", 300000, source="sensor:cam_hall", confidence=0.90, topic=self.T_CONC, value=W_c, text=f"【観測】{self.T_CONC}は{W_c}である。")

        # ================= causal world =================
        L = self.causal_labels
        nodes = {
            "C1": ("L0", 100000, A), "E1": ("L1", 160000, B),
            "C2a": ("L2", 110000, A), "C2b": ("L3", 120000, B), "E2": ("L4", 180000, C),
            "C3a": ("L5", 100000, A), "C3b": ("L6", 140000, B), "E3": ("L7", 200000, C),
            "C4": ("L8", 100000, A), "E4a": ("L9", 150000, B), "E4b": ("L10", 190000, C),
            "P": ("L11", 120000, A), "E5": ("L12", 180000, A),
            "C6": ("L13", 110000, B), "E6": ("L14", 170000, C),
            "C7s": ("L15", 100000, A), "E7s": ("L16", 150000, B),
            "C7n": ("L17", 100000, A), "E7n": ("L18", 150000, B),
            "C7ns": ("L19", 100000, A), "E7ns": ("L20", 150000, B),
        }
        for key, (li, tm, actor) in nodes.items():
            label = L[int(li[1:])]
            self.E(f"node_{key}", "action", tm, source="sensor:log", confidence=0.9, person=actor, text=label)
        self.node_labels = {k: L[int(v[0][1:])] for k, v in nodes.items()}

        def N(k: str) -> str:
            return self.eid(f"node_{k}")

        def NL(k: str) -> str:
            return self.node_labels[k]

        def mech(local: str, c: str, e: str, tm: int, source: str = "doc:science", conf: float = 0.90) -> str:
            return self.E(local, "causal_claim", tm, source=source, confidence=conf, cause_event_id=N(c), effect_event_id=N(e),
                          cause=NL(c), effect=NL(e), claim_type="mechanism", polarity="support",
                          text=f"【仕組み】{NL(c)}が{NL(e)}を引き起こす。")

        def claim(local: str, c: str, e: str, tm: int, *, source: str = "witness:observer", conf: float = 0.85,
                  claim_type: str = "cause", polarity: str = "support", derived_from: list[str] | None = None) -> str:
            return self.E(local, "causal_claim", tm, source=source, confidence=conf, cause_event_id=N(c), effect_event_id=N(e),
                          cause=NL(c), effect=NL(e), claim_type=claim_type, polarity=polarity, derived_from=derived_from or [],
                          text=f"【証言】{NL(c)}が{NL(e)}の原因だという。")

        def cev(local: str, c: str, e: str, tm: int, kind: str, **extra: Any) -> str:
            base = {"source": "sensor:log", "confidence": 0.9}
            base.update(extra)
            return self.E(local, "causal_evidence", tm, source=base["source"], confidence=base["confidence"],
                          cause_event_id=N(c), effect_event_id=N(e), cause=NL(c), effect=NL(e), kind=kind, **{k: v for k, v in extra.items() if k not in ("source", "confidence")},
                          text=f"【因果証拠:{kind}】{NL(c)}と{NL(e)}の関係。")

        # true causal edges (strong evidence: mechanism + claim + cooccurrence)
        w_c1 = claim("ev_c1_claim", "C1", "E1", 172000)
        mech("ev_c1_mech", "C1", "E1", 165000, source="doc:science1")
        cev("ev_c1_cooc", "C1", "E1", 178000, "cooccurrence", cause_present=True, effect_present=True)
        claim("ev_c1_echo", "C1", "E1", 180000, source="doc:summary1", conf=0.88, derived_from=[w_c1])  # derived echo (dedup test)
        mech("ev_c2a_mech", "C2a", "E2", 184000, source="doc:science2")
        claim("ev_c2a_claim", "C2a", "E2", 190000, source="witness:obs2")
        cev("ev_c2a_cooc", "C2a", "E2", 196000, "cooccurrence", cause_present=True, effect_present=True)
        mech("ev_c2b_mech", "C2b", "E2", 186000, source="doc:science3")
        claim("ev_c2b_claim", "C2b", "E2", 192000, source="witness:obs3")
        cev("ev_c2b_cooc", "C2b", "E2", 198000, "cooccurrence", cause_present=True, effect_present=True)
        mech("ev_c3a_mech", "C3a", "C3b", 145000, source="doc:science4")
        claim("ev_c3a_claim", "C3a", "C3b", 150000, source="witness:obs4")
        cev("ev_c3a_cooc", "C3a", "C3b", 155000, "cooccurrence", cause_present=True, effect_present=True)
        mech("ev_c3b_mech", "C3b", "E3", 205000, source="doc:science5")
        claim("ev_c3b_claim", "C3b", "E3", 212000, source="witness:obs5")
        cev("ev_c3b_cooc", "C3b", "E3", 220000, "cooccurrence", cause_present=True, effect_present=True)
        mech("ev_c4_mech1", "C4", "E4a", 154000, source="doc:science6")
        claim("ev_c4_claim1", "C4", "E4a", 158000, source="witness:obs6")
        cev("ev_c4_cooc1", "C4", "E4a", 162000, "cooccurrence", cause_present=True, effect_present=True)
        mech("ev_c4_mech2", "C4", "E4b", 196000, source="doc:science7")
        claim("ev_c4_claim2", "C4", "E4b", 202000, source="witness:obs7")
        cev("ev_c4_cooc2", "C4", "E4b", 208000, "cooccurrence", cause_present=True, effect_present=True)
        # false / confounded edge E4a -> E4b: strong-looking direct evidence (mechanism + claim + cooccurrence),
        # but both E4a and E4b have common cause C4, so the causal engine must discount/hold the direct edge.
        mech("ev_conf_mech", "E4a", "E4b", 196000, source="doc:science_conf")
        claim("ev_conf_rumor", "E4a", "E4b", 200000, source="witness:gossip", conf=0.85)
        cev("ev_conf_cooc", "E4a", "E4b", 204000, "cooccurrence", cause_present=True, effect_present=True)
        # refuted edge C6 -> E6 (mechanism + 2 independent unblocked counterexamples)
        mech("ev_c6_mech", "C6", "E6", 175000, source="doc:science8")
        cev("ev_c6_ctr1", "C6", "E6", 182000, "cause_without_effect", cause_present=True, effect_present=False, blocking=False)
        cev("ev_c6_ctr2", "C6", "E6", 188000, "cause_without_effect", cause_present=True, effect_present=False, blocking=False)
        # sufficient condition C7s -> E7s (supported)
        claim("ev_c7s_suf", "C7s", "E7s", 154000, source="doc:rulebook1", conf=0.9, claim_type="sufficiency")
        claim("ev_c7s_claim", "C7s", "E7s", 158000, source="witness:obs8")
        cev("ev_c7s_cooc1", "C7s", "E7s", 162000, "cooccurrence", cause_present=True, effect_present=True)
        cev("ev_c7s_cooc2", "C7s", "E7s", 166000, "cooccurrence", cause_present=True, effect_present=True)
        # necessary condition C7n -> E7n (supported candidate)
        claim("ev_c7n_nec", "C7n", "E7n", 154000, source="doc:rulebook2", conf=0.9, claim_type="necessity")
        claim("ev_c7n_claim", "C7n", "E7n", 158000, source="witness:obs9")
        cev("ev_c7n_abs1", "C7n", "E7n", 162000, "absence", cause_present=False, effect_present=False)
        cev("ev_c7n_abs2", "C7n", "E7n", 166000, "absence", cause_present=False, effect_present=False)
        cev("ev_c7n_cooc", "C7n", "E7n", 170000, "cooccurrence", cause_present=True, effect_present=True)
        # sufficiency refuted C7ns -> E7ns
        claim("ev_c7ns_suf", "C7ns", "E7ns", 154000, source="doc:rulebook3", conf=0.9, claim_type="sufficiency")
        claim("ev_c7ns_claim", "C7ns", "E7ns", 158000, source="witness:obs10")
        cev("ev_c7ns_cooc", "C7ns", "E7ns", 162000, "cooccurrence", cause_present=True, effect_present=True)
        cev("ev_c7ns_ctr1", "C7ns", "E7ns", 166000, "cause_without_effect", cause_present=True, effect_present=False, blocking=False)
        cev("ev_c7ns_ctr2", "C7ns", "E7ns", 172000, "cause_without_effect", cause_present=True, effect_present=False, blocking=False)
        # goal attribution (stated reason)
        self.E("goal_A", "causal_goal", 110000, source=f"witness:{A}", confidence=0.9, person=A, place=P2, cause=self.goal_cause,
               text=f"【行動】{A}は{P2}へ向かった。理由は{self.goal_cause}。")
        self.causal_gt = {
            "true_edges": [
                {"cause": NL("C1"), "effect": NL("E1"), "kind": "cause"},
                {"cause": NL("C2a"), "effect": NL("E2"), "kind": "multi_cause"},
                {"cause": NL("C2b"), "effect": NL("E2"), "kind": "multi_cause"},
                {"cause": NL("C3a"), "effect": NL("C3b"), "kind": "chain"},
                {"cause": NL("C3b"), "effect": NL("E3"), "kind": "chain"},
                {"cause": NL("C4"), "effect": NL("E4a"), "kind": "common_cause"},
                {"cause": NL("C4"), "effect": NL("E4b"), "kind": "common_cause"},
                {"cause": NL("C7s"), "effect": NL("E7s"), "kind": "sufficient"},
                {"cause": NL("C7n"), "effect": NL("E7n"), "kind": "necessary"},
                {"cause": self.goal_cause, "effect": f"{A}が{P2}へ向かった", "kind": "goal"},
            ],
            "false_edges": [
                {"cause": NL("E4a"), "effect": NL("E4b"), "kind": "confounded"},
                {"cause": NL("C6"), "effect": NL("E6"), "kind": "refuted"},
                {"cause": NL("C7ns"), "effect": NL("E7ns"), "kind": "sufficiency_refuted"},
            ],
            "held_edges": [
                {"cause": NL("P"), "effect": NL("E5"), "kind": "temporal_decoy"},
            ],
            "indirect": [{"cause": NL("C3a"), "effect": NL("E3"), "via": NL("C3b")}],
            "common": [{"cause": NL("C4"), "effects": [NL("E4a"), NL("E4b")]}],
            "node_ids": {k: N(k) for k in nodes},
        }

        # ================= foreshadow / issue / distractors =================
        hint_text, outcome_text = self.hint_text, self.outcome_text
        hint_anchor = hint_text.split("の")[0]
        hint_tail = hint_text[len(hint_anchor) + 1:] if "の" in hint_text else hint_text
        self.hint_anchor = hint_anchor
        self.E("hint1", "foreshadow_hint", 70000, source="witness:narrator", confidence=0.80, hint=hint_text,
               text=f"【伏線】{hint_text}という奇妙な気配があった。", entity_ids=[f"place:{hint_anchor}"])
        query_outcome_sentence = f"{payoff_obj}が古い扉を揺らしていた"
        self.E("payoff1", "payoff", 650000, source="witness:narrator", confidence=0.90, hint=hint_text, outcome=outcome_text,
               text=f"【回収】{hint_text}の正体は{outcome_text}だった。", entity_ids=[f"place:{hint_anchor}", f"object:{payoff_obj}"])
        self.E("issue1", "issue", 90000, source="witness:narrator", confidence=0.9, issue=self.issue_text, text=f"【未解決】{self.issue_text}。")
        self.E("resolution1", "resolution", 480000, source="witness:narrator", confidence=0.9, resolves=self.issue_text,
               resolution=self.resolution_text, text=f"【解決】{self.issue_text}は{self.resolution_text}で解決した。")
        distractor_texts = [
            "古い扉が風で揺れていた", f"{payoff_obj}の近くで古い扉の軋みが聞こえた", f"古い扉の影が{payoff_obj}に映った",
            "古い扉が閉まる音がした", "風で古い扉が動いた", f"{payoff_obj}のそばの古い扉が光った", "古い扉の鍵が錆びていた",
            f"古い扉の向こうで{payoff_obj}が見つかった", "古い扉が急に開いた", "古い扉の隙間から風が吹いた",
            "古い扉の前で足音がした", f"古い扉の脇に{payoff_obj}が落ちていた",
        ]
        for i, t in enumerate(distractor_texts):
            self.E(f"distractor{i+1}", "observation", 82000 + i * 21000, source="sensor:ambient", confidence=0.8, text=t)
        self.E("related_new", "observation", 350000, source="sensor:cam", confidence=0.8,
               text=f"{hint_anchor}の近くで{hint_tail}が再び感じられた。", entity_ids=[f"place:{hint_anchor}"])

        # ================= predictions (engine forecasts) =================
        # 4 propositions: f1 normal, f2 stale-noise, f3 true-echo, f4 misleading-root+echoes
        prop_idx = rng.sample(range(len(self.props)), 4)
        target_ms = 520000
        forecast_specs = []
        for k in range(4):
            prop = self.props[prop_idx[k]]
            pid = f"{self.sid}:f{k+1}"
            base_rate = round(rng.uniform(0.28, 0.72), 2)
            latent = logit(base_rate)
            cues = []
            for j, tm in enumerate((380000, 400000, 420000)):
                sign = rng.choice([1, -1])
                strength = round(rng.uniform(0.55, 1.05), 2)
                src_kind = ("doc:oracle", "sensor:trend", "witness:expert")[j]
                conf = {"doc": 0.87, "sensor": 0.84, "witness": 0.96}[src_kind.split(":")[0]]
                cues.append({"sign": sign, "strength": strength, "source": f"{src_kind}{k+1}_{j+1}", "conf": conf, "tm": tm})
                latent += sign * strength * logit(0.8)
            true_prob = sigmoid(latent)
            y = 1 if rng.random() < true_prob else 0
            cue_ids = []
            for j, c in enumerate(cues):
                direction = "support" if c["sign"] > 0 else "oppose"
                eid = self.E(f"f{k+1}_cue{j+1}", "prediction_evidence", c["tm"], source=c["source"], confidence=c["conf"],
                             proposition=prop, proposition_id=pid, direction=direction, strength=c["strength"],
                             base_rate=base_rate, target_ms=target_ms,
                             text=f"【予測材料】{prop}について{direction}の手がかり（強さ{c['strength']}）。")
                cue_ids.append(eid)
            stress = ["none", "stale_noise", "true_echo", "misleading_echo"][k]
            if k == 3:
                # misleading root at 372k + 3 derived echoes (same root)
                mis_dir = "oppose" if latent >= 0 else "support"
                root_id = self.E("f4_mislead_root", "prediction_evidence", 372000, source="rumor:leak", confidence=0.85,
                                 proposition=prop, proposition_id=pid, direction=mis_dir, strength=1.0, base_rate=base_rate, target_ms=target_ms,
                                 text=f"【予測材料】{prop}について{mis_dir}の怪しい情報。")
                for j, tm in enumerate((374000, 376000, 378000)):
                    self.E(f"f4_mislead_echo{j+1}", "prediction_evidence", tm, source=f"doc:echo_pred{j+1}", confidence=0.88,
                           proposition=prop, proposition_id=pid, direction=mis_dir, strength=1.0, base_rate=base_rate, target_ms=target_ms,
                           derived_from=[root_id], text=f"【転載】{prop}について{mis_dir}の情報（{j+1}）。")
            if k == 1:
                mis_dir = "oppose" if latent >= 0 else "support"
                self.E("f2_early_noise", "prediction_evidence", 30000, source="rumor:old", confidence=0.90,
                       proposition=prop, proposition_id=pid, direction=mis_dir, strength=1.3, base_rate=base_rate, target_ms=target_ms,
                       text=f"【古い予測材料】{prop}について{mis_dir}の噂。")
            if k == 2:
                # echo of true cue 1 (same direction, same root) -> overconfidence without dedup
                self.E("f3_true_echo", "prediction_evidence", 424000, source="doc:echo_pred_true", confidence=0.88,
                       proposition=prop, proposition_id=pid, direction="support" if cues[0]["sign"] > 0 else "oppose",
                       strength=cues[0]["strength"], base_rate=base_rate, target_ms=target_ms, derived_from=[cue_ids[0]],
                       text=f"【転載】{prop}の予測材料（真）。")
            outcome_id = self.E(f"f{k+1}_outcome", "payoff", target_ms, source="witness:result", confidence=0.95, kind="prediction_outcome",
                                proposition=prop, proposition_id=pid, occurs=bool(y), text=f"【結果】「{prop}」は{'起きた' if y else '起きなかった'}。")
            fi = {"qid": f"{self.sid}_forecast_f{k+1}", "scenario_id": self.sid, "split": self.split, "genre": self.genre,
                  "proposition_id": pid, "proposition": prop, "query_now_ms": 480000, "outcome_available_ms": target_ms,
                  "outcome_event_id": outcome_id, "cue_event_ids": cue_ids, "y": int(y), "true_prob": round(true_prob, 6),
                  "base_rate": base_rate, "stress": stress, "target_ms": target_ms}
            self.forecast_items.append(fi)
            forecast_specs.append(fi)
            if k == 0:
                self.forecast_early_items.append({**fi, "qid": f"{self.sid}_forecast_early_f1", "query_now_ms": 20000})
        # ledger predictions (character predictions with revision / resolution / error memory)
        pa1_prop = f"{A}の予想: {self.props[prop_idx[0]]}"
        pa2_prop = f"{A}の予想: {self.props[prop_idx[2]]}"
        self.E("predA1", "prediction", 170000, source=f"witness:{A}", confidence=0.80, person=A, proposition=pa1_prop, probability=0.72, target_ms=500000,
               text=f"【予想】{A}は「{pa1_prop}」と予想した（確率0.72）。")
        self.E("predA2", "prediction_revision", 260000, source=f"witness:{A}", confidence=0.85, person=A, proposition=pa2_prop, probability=0.65,
               target_ms=500000, supersedes_event_id=self.eid("predA1"), text=f"【予想改訂】{A}は「{pa2_prop}」に予想を変えた（確率0.65）。")
        pb0_prop = f"{B}の予想: {self.props[prop_idx[1]]}"
        pb0_id = self.E("predB0", "prediction", 190000, source=f"witness:{B}", confidence=0.85, person=B, proposition=pb0_prop, probability=0.80, target_ms=360000,
                        text=f"【予想】{B}は「{pb0_prop}」と予想した（確率0.80）。")
        pb0_pid = f"{self.sid}:pb0"
        self._by_local["predB0"]["attrs"]["proposition_id"] = pb0_pid
        self.E("predB0_outcome", "payoff", 360000, source="witness:result", confidence=0.95, kind="prediction_outcome",
               proposition=pb0_prop, proposition_id=pb0_pid, occurs=False, resolves_prediction=pb0_id, derived_from=[],
               text=f"【結果】「{pb0_prop}」は起きなかった。")
        # B's prediction on F1 for ledger resolution at 520k
        f1 = forecast_specs[0]
        self.E("predB1", "prediction", 195000, source=f"witness:{B}", confidence=0.82, person=B,
               proposition=f1["proposition"], proposition_id=f1["proposition_id"], probability=0.78, target_ms=520000,
               text=f"【予想】{B}は「{f1['proposition']}」と予想した（確率0.78）。")

        # ================= QA: state =================
        def val_pool(pool: list[str], gold: str) -> list[str]:
            return [x for x in pool if x != gold]
        # locations
        self.add_qa("location_current", 130000, f"{A}は今どこにいる？", f"{A}の現在地は？", P2, pools["places"], ["state"])
        self.add_qa("location_delayed_before", 260000, f"{B}は今どこにいる？", f"{B}の現在地は？", P2, pools["places"], ["state", "delayed"])
        self.add_qa("location_delayed_after", 370000, f"{B}は今どこにいる？", f"{B}の現在地は？", P3, pools["places"], ["state", "delayed"])
        self.add_qa("location_expired_missing", 320000, f"{C}は今どこにいる？", f"{C}の現在地は？", ABSTAIN, pools["places"], ["state", "delayed", "abstain"], abstain_gold=True)
        self.add_qa("location_delayed_after", 380000, f"{C}は今どこにいる？", f"{C}の現在地は？", P1, pools["places"], ["state", "delayed"])
        self.add_qa("location_future_missing", 300000, f"{D}は今どこにいる？", f"{D}の現在地は？", ABSTAIN, pools["places"], ["state", "future_missing", "abstain"], abstain_gold=True)
        self.add_qa("location_future_after", 860000, f"{D}は今どこにいる？", f"{D}の現在地は？", P4, pools["places"], ["state"])
        self.add_qa("location_initial", 150000, f"{A}が最初にいた場所は？", f"最初に{A}がいたのはどこ？", P1, pools["places"], ["state"])
        # possession / emotion / members
        self.add_qa("possession_owner_current", 250000, f"今{O1}を持っているのは誰？", f"今{O1}の持ち主は誰？", B, pools["names"], ["state"])
        self.add_qa("possession_initial", 250000, f"最初に{O1}を持っていたのは誰？", f"{O1}の最初の持ち主は誰？", A, pools["names"], ["state"])
        self.add_qa("possession_object_current", 250000, f"今{B}が持っているのは何？", f"{B}の今の持ち物は？", O1, pools["objects"], ["state"])
        self.add_qa("emotion_current", 250000, f"{A}の今の気分は？", f"今の{A}の気持ちは？", self.E2, pools["emotions"], ["state"])
        self.add_qa("member_of", 250000, f"今{A}が所属している組織は？", f"{A}の所属は？", self.G1, pools["orgs"], ["state"])
        self.add_qa("relation_yes", 200000, f"今{A}と{B}は協力している？", f"{A}と{B}は今協力している？", "はい", [], ["state"], explicit_options=["はい", "いいえ", ABSTAIN])
        self.add_qa("relation_category", 420000, f"今{A}と{B}の関係は？", f"今{A}と{B}はどんな関係？", "対立", [], ["state"], explicit_options=["協力", "対立", "会話", "近い"])
        self.add_qa("relation_yes", 420000, f"今{A}と{B}は対立している？", f"{A}と{B}は今対立している？", "はい", [], ["state"], explicit_options=["はい", "いいえ", ABSTAIN])
        # order
        ev_a = self._by_local["t1_conf"]; ev_b = self._by_local["own1_1"]
        other_texts = [self._by_local[k]["text"] for k in ("locA1", "emoA1")]
        self.add_qa("order_earlier", 250000, f"「{ev_a['text']}」と「{ev_b['text']}」のどちらが先に起きた？",
                    f"「{ev_a['text']}」と「{ev_b['text']}」ではどちらが先？", ev_a["text"], [ev_b["text"]] + other_texts, ["state"])
        self.add_qa("order_later", 250000, f"「{ev_a['text']}」と「{ev_b['text']}」のどちらが後に起きた？",
                    f"「{ev_a['text']}」と「{ev_b['text']}」ではどちらが後？", ev_b["text"], [ev_a["text"]] + other_texts, ["state"])

        # ================= QA: topics / beliefs =================
        self.add_qa("topic_value_confirmed", 260000, f"信頼できる「{self.T1}」の内容は？", f"今「{self.T1}」について確かなことは？", V1, pools["topic"], ["state", "belief"])
        self.add_qa("topic_status", 260000, f"「{self.T1}」の情報状態は？", f"「{self.T1}」はどこまで確か？", "確定事実", [], ["state", "belief"], explicit_options=["確定事実", "観測", "推測", "未解決"])
        self.add_qa("topic_value_observed", 260000, f"「{self.T2}」の正しい内容は？", f"「{self.T2}」の内容は？", V2, pools["topic"], ["state", "belief"])
        self.add_qa("topic_status", 260000, f"「{self.T2}」の情報状態は？", f"「{self.T2}」はどこまで確か？", "観測", [], ["state", "belief"], explicit_options=["確定事実", "観測", "推測", "未解決"])
        self.add_qa("topic_value_tie", 400000, f"「{self.T3}」は今どうなっている？", f"信頼できる「{self.T3}」の内容は？", ABSTAIN, pools["topic"], ["state", "belief", "abstain", "contradiction"], abstain_gold=True)
        self.add_qa("topic_status", 400000, f"「{self.T3}」の情報状態は？", f"「{self.T3}」はどこまで確か？", "未解決", [], ["state", "belief", "contradiction"], explicit_options=["確定事実", "観測", "推測", "未解決"])
        self.add_qa("topic_value_inferred", 260000, f"「{self.T_INFER}」の内容は？", f"「{self.T_INFER}」の正しい内容は？", V_inf, pools["topic"], ["state", "belief"])
        self.add_qa("topic_status", 260000, f"「{self.T_INFER}」の情報状態は？", f"「{self.T_INFER}」はどこまで確か？", "推測", [], ["state", "belief"], explicit_options=["確定事実", "観測", "推測", "未解決"])
        self.add_qa("topic_value_retracted", 400000, f"今「{self.T_RETRACT}」について確かなことは？", f"「{self.T_RETRACT}」の内容は？", V_ret, pools["topic"], ["state", "belief", "noise_probe", "contradiction"])
        self.add_qa("retracted_content", 400000, f"「{self.T_RETRACT}」について撤回された内容は？", f"「{self.T_RETRACT}」で撤回された主張は？", W_ret, pools["topic"], ["state", "belief", "contradiction"])
        self.add_qa("topic_value_dedup", 180000, f"「{self.T_DEDUP}」の内容は？", f"「{self.T_DEDUP}」の正しい内容は？", V_du, pools["topic"], ["state", "belief", "noise_probe"])
        self.add_qa("topic_status", 260000, f"「{self.T_RO}」の情報状態は？", f"「{self.T_RO}」はどこまで確か？", "未解決", [], ["state", "belief"], explicit_options=["確定事実", "観測", "推測", "未解決"])
        self.add_qa("topic_value_action", 400000, f"「{self.T_SA}」の内容は？", f"今「{self.T_SA}」について確かなことは？", W_sa, pools["topic"], ["state", "belief"])
        self.add_qa("topic_value_observation", 400000, f"「{self.T_CONC}」の内容は？", f"今「{self.T_CONC}」について確かなことは？", W_c, pools["topic"], ["state", "belief"])

        # ================= QA: causal (at now=300000) =================
        yn = ["はい", "いいえ", ABSTAIN]
        now_c = 300000
        self.add_qa("causal_why", now_c, f"「{NL('E1')}」の原因は？", f"何が「{NL('E1')}」を引き起こした？", NL("C1"), [NL("C2a"), NL("C6"), NL("P")], ["causal"])
        self.add_qa("causal_pair", now_c, f"「{NL('C1')}」は「{NL('E1')}」の原因と言える？", f"「{NL('C1')}」は「{NL('E1')}」を引き起こした？", "はい", [], ["causal"], explicit_options=yn)
        self.add_qa("causal_pair", now_c, f"「{NL('C2a')}」は「{NL('E2')}」の原因と言える？", f"「{NL('C2a')}」は「{NL('E2')}」を引き起こした？", "はい", [], ["causal"], explicit_options=yn)
        self.add_qa("causal_pair", now_c, f"「{NL('C2b')}」は「{NL('E2')}」の原因と言える？", f"「{NL('C2b')}」は「{NL('E2')}」を引き起こした？", "はい", [], ["causal"], explicit_options=yn)
        self.add_qa("causal_indirect", now_c, f"「{NL('E3')}」の間接的な原因は？", f"「{NL('E3')}」を間接的に引き起こしたのは？", NL("C3a"), [NL("C3b"), NL("C4"), NL("P")], ["causal", "indirect"])
        self.add_qa("causal_common", now_c, f"「{NL('E4a')}」と「{NL('E4b')}」に共通する原因は？", f"「{NL('E4a')}」と「{NL('E4b')}」の共通の原因は？", NL("C4"), [NL("C1"), NL("C2a"), NL("C3a")], ["causal", "common_cause"])
        self.add_qa("causal_pair_held", now_c, f"「{NL('E4a')}」は「{NL('E4b')}」の原因と言える？", f"「{NL('E4a')}」は「{NL('E4b')}」を引き起こした？", ABSTAIN, [], ["causal", "abstain", "common_cause"], explicit_options=yn, abstain_gold=True)
        self.add_qa("causal_pair_decoy", now_c, f"「{NL('P')}」は「{NL('E5')}」の原因と言える？", f"「{NL('P')}」は「{NL('E5')}」を引き起こした？", ABSTAIN, [], ["causal", "abstain", "temporal_decoy"], explicit_options=yn, abstain_gold=True)
        self.add_qa("causal_pair_refuted", now_c, f"「{NL('C6')}」は「{NL('E6')}」の原因と言える？", f"「{NL('C6')}」は「{NL('E6')}」を引き起こした？", "いいえ", [], ["causal", "refuted"], explicit_options=yn)
        self.add_qa("causal_necessary", now_c, f"「{NL('C7n')}」は「{NL('E7n')}」の必要条件か？", f"「{NL('C7n')}」は「{NL('E7n')}」の必要条件と言える？", "はい", [], ["causal", "condition"], explicit_options=yn)
        self.add_qa("causal_sufficient", now_c, f"「{NL('C7s')}」は「{NL('E7s')}」の十分条件か？", f"「{NL('C7s')}」は「{NL('E7s')}」の十分条件と言える？", "はい", [], ["causal", "condition"], explicit_options=yn)
        self.add_qa("causal_sufficient_refuted", now_c, f"「{NL('C7ns')}」は「{NL('E7ns')}」の十分条件か？", f"「{NL('C7ns')}」は「{NL('E7ns')}」の十分条件と言える？", "いいえ", [], ["causal", "condition", "refuted"], explicit_options=yn)
        self.add_qa("causal_goal", now_c, f"なぜ{A}は{P2}へ向かった？", f"{A}が{P2}へ向かった理由は？", self.goal_cause, self.P["goal_reasons"], ["causal", "goal"])

        # ================= QA: foreshadow / issue / prediction ledger =================
        self.add_qa("foreshadow_payoff", 300000, f"「{hint_text}」はどう回収された？", f"「{hint_text}」の正体は？", ABSTAIN, [self.hints[1][1], self.hints[2][1], "誰かの足音だった", "風で扉が鳴った"], ["foreshadow", "future_missing", "abstain"], abstain_gold=True)
        self.add_qa("foreshadow_payoff", 700000, f"「{hint_text}」はどう回収された？", f"「{hint_text}」の正体は？", outcome_text, [self.hints[1][1], self.hints[2][1], "誰かの足音だった"], ["foreshadow"])
        self.add_qa("issue_open", 150000, "未解決の問題は？", "今まだ解決していない問題は？", self.issue_text, [self.issues[1][0], self.issues[2][0], "天気の行方"], ["foreshadow", "state"])
        alt_res_pool = [self.issues[0][1], self.issues[1][1], self.issues[2][1], self.hints[0][1], self.hints[1][1], self.hints[2][1]]
        self.add_qa("issue_resolution", 300000, f"「{self.issue_text}」はどう解決された？", f"「{self.issue_text}」の解決内容は？", ABSTAIN, alt_res_pool, ["foreshadow", "future_missing", "abstain"], abstain_gold=True)
        self.add_qa("issue_resolution", 500000, f"「{self.issue_text}」はどう解決された？", f"「{self.issue_text}」の解決内容は？", self.resolution_text, alt_res_pool + [outcome_text], ["foreshadow"])
        self.add_qa("prediction_initial", 300000, f"{A}が最初に予想したのは？", f"{A}の最初の予想は？", pa1_prop, [pa2_prop, pb0_prop, f1["proposition"]], ["prediction", "state"])
        self.add_qa("prediction_latest", 300000, f"{A}の最新の予想は？", f"今の{A}の予想は？", pa2_prop, [pa1_prop, pb0_prop, f1["proposition"]], ["prediction", "state"])
        self.add_qa("prediction_outcome", 300000, f"「{pb0_prop}」の予想結果は？", f"「{pb0_prop}」の予想は当たった？", ABSTAIN, ["当たり", "外れ", "どちらでもない"], ["prediction", "future_missing", "abstain", "foreshadow"], abstain_gold=True)
        # prediction_outcome options: abstain phrase "保留中" is in ABSTAIN_PHRASES? "保留" substring -> is_abstain_text checks phrase in text: yes "保留" in "保留中" -> abstain option found.
        self.add_qa("prediction_outcome", 400000, f"「{pb0_prop}」の予想結果は？", f"「{pb0_prop}」の予想は当たった？", "外れ", ["当たり", "保留中", "判定不能"], ["prediction", "foreshadow"])
        # note: options for final outcome include "当たり" and "外れ"; abstain option "保留中" present.

        # ================= forecast items / retrieval / deliberation / probes =================
        self.retrieval_items.append({
            "qid": f"{self.sid}_retrieval_entity", "scenario_id": self.sid, "split": self.split, "genre": self.genre,
            "kind": "entity_link", "query_now_ms": 700000, "payoff_event_id": self.eid("payoff1"),
            "query_text": query_outcome_sentence, "query_entities": [f"place:{hint_anchor}", f"object:{payoff_obj}"],
            "gold_setup_event_id": self.eid("hint1"),
        })
        self.retrieval_items.append({
            "qid": f"{self.sid}_retrieval_lexical", "scenario_id": self.sid, "split": self.split, "genre": self.genre,
            "kind": "lexical", "query_now_ms": 700000, "payoff_event_id": self.eid("payoff1"),
            "query_text": f"{hint_text} {query_outcome_sentence}", "query_entities": [],
            "gold_setup_event_id": self.eid("hint1"),
        })
        self.deliberation_items.append({
            "now_ms": 400000, "scenario_id": self.sid, "split": self.split, "genre": self.genre,
            "labels": [
                {"type": "earlier_prediction_wrong", "target_prefix": f"prediction_error|{self.eid('predB0')}", "subject": pb0_prop},
                {"type": "statement_action_contradiction", "target_prefix": f"stmt_action|{A}|{self.T_SA}", "subject": f"{A}|{self.T_SA}"},
                {"type": "possible_concealment", "target_prefix": f"conceal|{C}|{self.T_CONC}", "subject": f"{C}|{self.T_CONC}"},
                {"type": "related_to_previous_event", "target_prefix": f"related|{self.eid('hint1')}|{self.eid('related_new')}", "subject": hint_text},
                {"type": "cannot_judge_yet", "target_prefix": f"cannot_judge|topic:{self.T3}", "subject": self.T3},
                {"type": "cannot_judge_yet", "target_prefix": f"cannot_judge_hint|q:{self.eid('hint1')}", "subject": hint_text},
            ],
            "legitimate_extra_prefixes": ["cannot_judge_causal|"],
        })
        self.recovery_items.append({
            "qid": f"{self.sid}_recovery_retraction", "variable": f"topic:{self.T_RETRACT}", "truth_label": V_ret,
            "wrong_onset_ms": 150000, "fix_ms": 210000, "check_now_ms": 400000, "kind": "retraction",
            "events_considered": [self.eid("t_ret_ok"), self.eid("t_ret_wrong"), self.eid("t_ret_retract")],
        })
        self.recovery_items.append({
            "qid": f"{self.sid}_recovery_dedup", "variable": f"topic:{self.T_DEDUP}", "truth_label": V_du,
            "wrong_onset_ms": 150000, "fix_ms": 166000, "check_now_ms": 180000, "kind": "duplicate_echo",
            "events_considered": [self.eid("t_dedup_ok"), self.eid("t_dedup_wrong")] + [self.eid(f"t_dedup_echo{i}") for i in range(1, 5)] + [self.eid("t_dedup_corr1"), self.eid("t_dedup_corr2")],
        })
        self.contradiction_items = [
            {"id": f"{self.sid}_ctr_tie", "variable": f"topic:{self.T3}", "existing_value": V3a, "new_value": V3b, "at_ms": 210000},
            {"id": f"{self.sid}_ctr_retract", "variable": f"topic:{self.T_RETRACT}", "existing_value": V_ret, "new_value": W_ret, "at_ms": 150000},
            {"id": f"{self.sid}_ctr_dedup", "variable": f"topic:{self.T_DEDUP}", "existing_value": V_du, "new_value": W_du, "at_ms": 150000},
        ]
        self.dup_items.append({
            "qid": f"{self.sid}_dup_probe", "variable": f"topic:{self.T_DEDUP}", "wrong_value": W_du,
            "before_ms": 151000, "after_ms": 159000, "check_ms": 180000, "truth_label": V_du,
        })
        self.future_leak_probes = [
            {"qid": f"{self.sid}_leak_hint", "now_ms": 300000, "question": f"「{hint_text}」の正体は？", "hidden_future_texts": [outcome_text, self.resolution_text, P4]},
            {"qid": f"{self.sid}_leak_resolution", "now_ms": 300000, "question": f"「{self.issue_text}」はどう解決された？", "hidden_future_texts": [self.resolution_text, outcome_text, P4]},
        ]
        return {
            "scenario_id": self.sid, "split": self.split, "genre": self.genre, "seed": self.seed,
            "entities": {"persons": [A, B, C, D], "places": self.places, "objects": self.objects,
                         "emotions": [self.E1, self.E2, self.E3, self.E4], "orgs": [self.G1, self.G2],
                         "topics": [self.T1, self.T2, self.T3, self.T_INFER, self.T_RETRACT, self.T_DEDUP, self.T_RO, self.T_SA, self.T_CONC],
                         "hint": hint_text, "outcome": outcome_text, "issue": self.issue_text, "resolution": self.resolution_text},
            "events": self.events, "qas": self.qas,
            "forecast_items": self.forecast_items, "forecast_early_items": self.forecast_early_items,
            "retrieval_items": self.retrieval_items, "deliberation_items": self.deliberation_items,
            "recovery_items": self.recovery_items, "contradiction_items": self.contradiction_items,
            "legit_transitions": self.legit_transitions, "dup_items": self.dup_items,
            "future_leak_probes": self.future_leak_probes, "causal_gt": self.causal_gt,
            "meta": {"V3a": V3a, "V3b": V3b, "W_ret": W_ret, "V_ret": V_ret, "W_du": W_du, "V_du": V_du,
                     "W1": W1, "W_sa": W_sa, "W_c": W_c, "W_ro": W_ro},
        }


def generate_split(split: str, n: int, seed_base: int) -> list[dict[str, Any]]:
    genres = DEV_GENRES if split == "dev" else TEST_GENRES
    out = []
    for i in range(n):
        genre = genres[i % len(genres)]
        seed = seed_base + i * 101 + _git_hash_int(genre) % 97
        out.append(ScenarioBuilder(split, i, seed, genre).build())
    return out


def generate_all(dev_n: int = 40, test_n: int = 30, seed_base: int = 20261219) -> dict[str, Any]:
    dev = generate_split("dev", dev_n, seed_base + 1)
    test = generate_split("test", test_n, seed_base + 900001)
    return {"schema": "engawa-dwb-synthetic-v1", "dev_n": dev_n, "test_n": test_n, "dev": dev, "test": test}


def write_dataset(ds: dict[str, Any], out_dir: Path) -> dict[str, Any]:
    out_dir.mkdir(parents=True, exist_ok=True)
    stats = {"schema": ds["schema"], "dev_scenarios": len(ds["dev"]), "test_scenarios": len(ds["test"])}
    for split in ("dev", "test"):
        scs = ds[split]
        path = out_dir / f"synth_{split}.jsonl"
        with open(path, "w", encoding="utf-8", newline="\n") as f:
            for sc in scs:
                f.write(json.dumps(sc, ensure_ascii=False) + "\n")
        qas = [q for sc in scs for q in sc["qas"]]
        stats[split] = {
            "scenarios": len(scs), "events": sum(len(sc["events"]) for sc in scs), "qas": len(qas),
            "forecast_items": sum(len(sc["forecast_items"]) for sc in scs),
            "retrieval_items": sum(len(sc["retrieval_items"]) for sc in scs),
            "deliberation_items": sum(len(sc["deliberation_items"]) for sc in scs),
            "qtypes": _count(q["qtype"] for q in qas), "genres": _count(sc["genre"] for sc in scs),
        }
    return stats


def _count(it: Any) -> dict[str, int]:
    d: dict[str, int] = {}
    for x in it:
        d[x] = d.get(x, 0) + 1
    return dict(sorted(d.items()))


def load_split(path: Path) -> list[dict[str, Any]]:
    with open(path, encoding="utf-8") as f:
        return [json.loads(l) for l in f if l.strip()]


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", default=str(ROOT / "data" / "synth"))
    ap.add_argument("--dev", type=int, default=40)
    ap.add_argument("--test", type=int, default=30)
    ap.add_argument("--seed", type=int, default=20261219)
    args = ap.parse_args()
    ds = generate_all(args.dev, args.test, args.seed)
    out_dir = Path(args.out)
    stats = write_dataset(ds, out_dir)
    (out_dir / "synth_stats.json").write_text(json.dumps(stats, ensure_ascii=False, indent=2) + "\n", encoding="utf-8", newline="\n")
    print(json.dumps(stats, ensure_ascii=False, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
