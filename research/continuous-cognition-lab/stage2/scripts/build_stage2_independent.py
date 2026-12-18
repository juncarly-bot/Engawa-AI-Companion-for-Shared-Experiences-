"""Stage-2 independent evaluation suite (Spec B).

IMPORTANT: all ground-truth text observations, questions and teacher visual-QA items
are generated from the authored script/ground truth BEFORE any teacher output exists.
Manifest hashes are frozen at build time. Modality records:
  modality=text   : subtitle / dialogue / UI text / lecture narration
  modality=visual : authored oracle visual description (ground truth; not a teacher output)
  modality=audio  : authored oracle audio description or FLEURS real speech transcript
Teacher observations are added later as separate modality='teacher_visual' records.
"""
from __future__ import annotations

import hashlib
import json
import random
import re
import sys
import unicodedata
from pathlib import Path

import numpy as np
from PIL import Image, ImageDraw, ImageFont

HERE = Path(__file__).resolve().parent
STAGE2 = HERE.parents[0]
sys.path.insert(0, str(HERE.parents[1] / "scripts"))
from engawa_memory import DAY_MS, Record  # noqa: E402

OUT = STAGE2 / "data" / "independent_v2"
MEDIA = OUT / "media"
T0 = 1_800_000_000_000
FONT_PATH = "C:/Windows/Fonts/meiryo.ttc"
FONT_BOLD = "C:/Windows/Fonts/meiryob.ttc"


def font(size, bold=False):
    return ImageFont.truetype(FONT_BOLD if bold else FONT_PATH, size)


class Builder:
    def __init__(self, key: str, title: str, day_offset: int, category: str):
        self.key = key
        self.title = title
        self.base_wall = T0 - day_offset * DAY_MS
        self.category = category
        self.records: list[Record] = []
        self.queries: list[dict] = []
        self.answers: list[dict] = []
        self.events: dict[str, dict] = {}
        self.qa: list[dict] = []
        self.max_t = 0

    def full(self, rid: str) -> str:
        return f"{self.key}/{rid}"

    def rec(self, rid, text, kind="episode", t=0, modality="text", imp=60, emo=30, ents=None,
            cause="", outcome_of="", holder="", source="user", conf=90, status="active",
            valid_from=None, valid_to=-1, recorded_at_ms=None, speaker="", approved=None):
        full = self.full(rid)
        pos = int(t)
        rec_wall = self.base_wall + int(recorded_at_ms if recorded_at_ms is not None else t)
        vf = int(valid_from if valid_from is not None else t)
        self.max_t = max(self.max_t, pos)
        self.records.append(Record(
            id=full, text=text, kind=kind, work=self.title, episode=1, pos=pos,
            recorded_at=rec_wall, valid_from=vf, valid_to=int(valid_to), status=status,
            holder=holder, speaker=speaker, importance=imp, emotion=emo, confidence=conf,
            source=source, approved=(source == "user" if approved is None else approved),
            entities=[f"{self.title}/{e}" for e in (ents or [])],
            cause=self.full(cause) if cause else "",
            outcome_of=self.full(outcome_of) if outcome_of else "",
            modality=modality,
        ))
        return full

    def ask(self, qid, qtype, text, correct=None, wrong=None, cap_ms=None, now_ms=None,
            answer_span="", intent="", meta=None, as_of_time=False):
        if cap_ms is None:
            cap_ms = 10**15
        if now_ms is None:
            now_ms = self.base_wall + cap_ms if (as_of_time and cap_ms < 10**15) else T0
        qid_full = f"{self.key}/{qid}"
        self.queries.append({"id": qid_full, "text": text, "work": self.title,
                             "cap_pos": int(cap_ms), "now_ms": int(now_ms), "top_k": 10})
        self.answers.append({"id": qid_full, "qtype": qtype, "intent": intent,
                             "correct": [self.full(x) if "/" not in x else x for x in (correct or [])],
                             "wrong": [self.full(x) if "/" not in x else x for x in (wrong or [])],
                             "answer_span": answer_span, "meta": meta or {}})

    def add_event(self, eid, t, sub, vis="", aud="", para="", imp=60, emo=30, ents=None, speaker=""):
        self.events[eid] = {"id": eid, "t": int(t), "sub": sub, "vis": vis, "aud": aud,
                            "para": para or sub, "ents": ents or [], "speaker": speaker}
        if sub:
            self.rec(eid, sub, kind="episode", t=t, modality="text", imp=imp, emo=emo,
                     ents=ents, speaker=speaker)
        if vis:
            self.rec(eid + "_vis", f"【映像 {t//60000:02d}:{t//1000%60:02d}】{vis}", kind="episode", t=t,
                     modality="visual", imp=imp, emo=emo, ents=ents, source="user")
        if aud:
            self.rec(eid + "_aud", f"【音声 {t//60000:02d}:{t//1000%60:02d}】{aud}", kind="episode", t=t,
                     modality="audio", imp=imp, emo=emo, ents=ents, source="user")

    def add_order_set(self, pairs):
        rngp = random.Random(hash(self.key) & 0xFFFF)
        for idx, (a, b) in enumerate(pairs):
            ea, eb = self.events[a], self.events[b]
            if ea["t"] == eb["t"]:
                continue
            early, late = (ea, eb) if ea["t"] < eb["t"] else (eb, ea)
            early_left = (idx % 2 == 0)
            def q(et, lt, which, el):
                left, right = (et, lt) if el else (lt, et)
                ask = "先に起きたのはどちら？" if which == "early" else "後に起きたのはどちら？"
                return f"「{left}」と「{right}」では、{ask}"
            variants = [
                ("orig", "early", early_left, q(early["sub"], late["sub"], "early", early_left)),
                ("reversed", "early", not early_left, q(early["sub"], late["sub"], "early", not early_left)),
                ("punct", "early", early_left, q(early["sub"][:1] + "、" + early["sub"][1:], late["sub"][:1] + "、" + late["sub"][1:], "early", early_left)),
                ("short8", "late", early_left, q(early["sub"][:8], late["sub"][:8], "late", early_left)),
                ("normalized", "late", not early_left, q(unicodedata.normalize("NFKC", early["sub"]).replace(" ", ""), unicodedata.normalize("NFKC", late["sub"]).replace(" ", ""), "late", not early_left)),
                ("paraphrase", "late", early_left, q(early["para"], late["para"], "late", early_left)),
            ]
            for var, which, el, text in variants:
                target = early if which == "early" else late
                other = late if which == "early" else early
                self.ask(f"ord_{idx:02d}_{var}", "order", text, [target["id"]], [other["id"]],
                         meta={"variant": var, "which": which, "early_id": self.full(early["id"]),
                               "late_id": self.full(late["id"]), "early_left": bool(el)})

    def add_teacher_qa(self, qid, t_ms, image_rel, question, options, ans_idx, gt):
        self.qa.append({"id": f"{self.key}/{qid}", "work": self.title, "work_key": self.key,
                        "t_ms": t_ms, "image": image_rel, "question": question,
                        "options": options, "answer_index": ans_idx, "answer_label": "ABCD"[ans_idx],
                        "ground_truth": gt})


# ============================================================================ Game A: Skyline Sprint
def build_skyline() -> Builder:
    b = Builder("skyline", "蒼穹レース Skyline Sprint", 1, "unseen_game_racing")
    b.add_event("e_start", 5000, "カウントダウンが終わりレースが始まった", "画面中央に「START!」、左に縦型スピードメーター、右上に「LAP 1/3」", "エンジン音と開始ブザー", para="レース序盤、スタートの合図が鳴った", imp=70, emo=55, ents=["ハヤト", "ユウキ"])
    b.add_event("e_core", 20000, "ハヤトが赤いコアを拾った", "赤いコアがコース上に浮かびハヤトのマシンに吸い込まれる", "", para="ハヤトが赤いアイテムを入手した", imp=80, emo=60, ents=["ハヤト", "赤いコア"])
    b.add_event("e_alias", 30000, "実況「ハヤト、異名は疾風！」", "右上に「疾風」のネームプレート", "", para="ハヤトの異名が紹介された", imp=60, emo=35, ents=["ハヤト"])
    b.add_event("e_thunder_foreshadow", 35000, "空が暗くなり雷が鳴った", "背景の空に稲妻が走る", "遠くで雷鳴が響く", para="不穏な雷雲が出てきた", imp=65, emo=45, ents=["ハヤト", "ユウキ"])
    b.add_event("e_rival_lead", 40000, "ユウキが1位に立った", "右上の順位表が「1 ユウキ / 2 ハヤト」に変わる", "歓声とエンジン音", para="ユウキがトップに躍り出た", imp=70, emo=50, ents=["ユウキ", "ハヤト"])
    b.add_event("e_boost_reason", 55000, "ユウキを追い抜くためブーストタンクを使った", "ブーストゲージが一気に減り青い炎が噴き出す", "ブーストの噴射音", para="追い抜きのために加速装置を発動した", imp=80, emo=70, ents=["ハヤト", "ブーストタンク"])
    b.add_event("e_overtake", 70000, "ハヤトがユウキを追い抜き1位になった", "順位表が「1 ハヤト / 2 ユウキ」に変わる", "観客の歓声", para="ハヤトが逆転してトップに立った", imp=85, emo=80, ents=["ハヤト", "ユウキ"])
    b.add_event("e_obstacle", 85000, "前方の爆発を避けるためハヤトは減速した", "コース前方でオレンジ色の爆発、ハヤトのマシンがスリップ", "爆発音とタイヤの悲鳴", para="障害物の爆炎を避けて速度を落とした", imp=80, emo=70, ents=["ハヤト"])
    b.add_event("e_goal2", 100000, "ミナ「近道は崩落、本線で1位を守れ」", "無線画面にミナの顔と「本線キープ」の文字", "無線のノイズ混じりの声", para="整備士が本線を維持するよう指示した", imp=75, emo=55, ents=["ミナ", "ハヤト"])
    b.add_event("e_goal3", 120000, "目標が「1位を守る」に整理された", "左上の目標パネルが「1位を守る」に点滅", "", para="レース終盤の目標が守備に切り替わった", imp=70, emo=40, ents=["ハヤト"])
    b.add_event("e_defend", 135000, "ユウキが赤いコアを奪おうとしたがハヤトがかわした", "ユウキのマシンが横に並び赤いコアへ手を伸ばす", "金属がぶつかる音", para="ライバルがアイテムを奪おうとするのを回避した", imp=75, emo=65, ents=["ユウキ", "ハヤト", "赤いコア"])
    b.add_event("e_thunder_payoff", 150000, "落雷でユウキのマシンが一時停止した", "紫の稲妻がユウキのマシンに落ち、画面が白くフラッシュ", "大音量の雷鳴", para="雷の直撃でライバルの車が止まった", imp=85, emo=75, ents=["ユウキ"])
    b.add_event("e_goal", 165000, "ハヤトが1位でゴールした", "画面に大きく「FINISH 1位」、紙吹雪、右上「LAP 3/3」", "勝利のファンファーレ", para="ハヤトが首位のまま完走した", imp=95, emo=90, ents=["ハヤト", "ユウキ"])
    # facts: goals/alias/predictions/opinions
    b.rec("goal1", "目標: 1位でゴールする", kind="fact", t=5000, valid_from=5000, valid_to=100000, status="closed", imp=75, emo=30, ents=["ハヤト"])
    b.rec("goal_a2", "目標: 本線で1位を守る", kind="fact", t=100000, valid_from=100000, valid_to=120000, status="closed", imp=75, emo=30, ents=["ハヤト"])
    b.rec("goal_a3", "目標: 最後まで1位を守る", kind="fact", t=120000, valid_from=120000, valid_to=-1, imp=80, emo=40, ents=["ハヤト"])
    b.rec("alias", "ハヤトの異名は疾風", kind="fact", t=30000, imp=65, emo=30, ents=["ハヤト"])
    b.rec("pred_lose", "【予想】ハヤトは2位でゴールするだろう", kind="prediction", t=50000, source="ai", conf=62, holder="ai", imp=55, emo=30, ents=["ハヤト"])
    b.rec("out_lose", "【結果】ハヤトは1位でゴールした", kind="fact", t=165000, outcome_of="pred_lose", imp=85, emo=80, ents=["ハヤト"])
    b.rec("pred_boost", "【予想】ハヤトはブーストで逆転する", kind="prediction", t=60000, source="ai", conf=65, holder="ai", imp=58, emo=40, ents=["ハヤト"])
    b.rec("out_boost", "【結果】ハヤトはユウキを追い抜き1位になった", kind="fact", t=70000, outcome_of="pred_boost", imp=80, emo=75, ents=["ハヤト", "ユウキ"])
    b.rec("uop", "ユーザーはハヤトの逆転劇が好きだ", kind="opinion", t=170000, holder="user", imp=65, emo=60, ents=["ハヤト"])
    b.rec("aop", "Engawaはユウキの執念に興味を持っている", kind="opinion", t=171000, holder="ai", source="ai", conf=60, imp=45, emo=40, ents=["ユウキ"])
    b.rec("yuki_cross", "ユウキとの約束は次のレースで果たす", kind="episode", t=45000, imp=55, emo=30, ents=["ユウキ"], speaker="ユウキ")
    b.rec("score", "最終スコアは4820点、タイムは1分42秒35だった", kind="fact", t=166000, imp=70, emo=60, ents=["ハヤト"])
    # questions
    b.ask("q_core", "single_hop", "ハヤトが拾った赤いコアはどうなった？", ["e_core"], ["e_defend"])
    b.ask("q_alias", "alias", "疾風は誰のこと？", ["alias"], [])
    b.ask("q_goal_early", "knowledge_update", "第1コーナー時点の目標は？", ["goal1"], ["goal_a2", "goal_a3"], cap_ms=90000, as_of_time=True)
    b.ask("q_goal_mid", "knowledge_update", "第2コーナー時点の目標は？", ["goal_a2"], ["goal1", "goal_a3"], cap_ms=110000, as_of_time=True)
    b.ask("q_goal_now", "knowledge_update", "今の目標は？", ["goal_a3"], ["goal1", "goal_a2"])
    b.ask("q_over_then", "temporal", "100秒時点の目標は？", ["goal_a2"], ["goal1", "goal_a3"], cap_ms=115000, as_of_time=True)
    b.ask("q_why_boost", "causal", "ハヤトがブーストタンクを使った目的は？", ["e_boost_reason"], ["e_overtake"])
    b.ask("q_why_slow", "causal", "ハヤトが減速した理由は？", ["e_obstacle"], ["e_overtake"])
    b.ask("q_why_thunder", "causal", "ユウキのマシンが止まった原因は？", ["e_thunder_payoff"], ["e_defend"])
    b.ask("q_pred_out", "prediction_fact", "ハヤトは実際に何位でゴールした？", ["out_lose"], ["pred_lose"], intent="fact")
    b.ask("q_pred_what", "prediction_fact", "ハヤトの順位についてAIは何を予想した？", ["pred_lose"], ["out_lose"], intent="prediction")
    b.ask("q_pred_boost_fact", "prediction_fact", "ハヤトは実際にブーストで逆転した？", ["out_boost"], ["pred_boost"], intent="fact")
    b.ask("q_pred_boost_pred", "prediction_fact", "ブーストについてAIは何を予想した？", ["pred_boost"], ["out_boost"], intent="prediction")
    b.ask("q_opinion_u", "opinion_holder", "ユーザーはハヤトの何が好き？", ["uop"], ["aop"])
    b.ask("q_opinion_a", "opinion_holder", "Engawaはユウキにどんな印象？", ["aop"], ["uop"])
    b.ask("q_foreshadow", "foreshadow", "雷の伏線はどう回収された？", ["e_thunder_payoff"], ["e_thunder_foreshadow"])
    b.ask("q_score", "number_span", "最終スコアは何点だった？", ["score"], [], answer_span="4820")
    b.ask("q_time", "number_span", "ハヤトのタイムは？", ["score"], [], answer_span="1分42秒35")
    b.ask("q_av_visual1", "av_visual", "オレンジ色の爆発が写っている場面は？", ["e_obstacle_vis"], ["e_core_vis"])
    b.ask("q_av_visual2", "av_visual", "画面に「FINISH 1位」と紙吹雪が表示される場面は？", ["e_goal_vis"], ["e_goal2_vis"])
    b.ask("q_av_visual3", "av_visual", "紫の稲妻がマシンに落ちて画面が白くフラッシュする場面は？", ["e_thunder_payoff_vis"], ["e_thunder_foreshadow_vis"])
    b.ask("q_av_audio1", "av_audio", "勝利のファンファーレが鳴る音声は？", ["e_goal_aud"], ["e_boost_reason_aud"])
    b.ask("q_av_audio2", "av_audio", "爆発音とタイヤの悲鳴が聞こえる音声は？", ["e_obstacle_aud"], ["e_goal_aud"])
    # order pairs
    b.add_order_set([("e_core", "e_overtake"), ("e_boost_reason", "e_defend"), ("e_thunder_foreshadow", "e_goal"), ("e_obstacle", "e_thunder_payoff"), ("e_start", "e_alias")])
    # teacher visual QA items (ground truth authored independently; frames rendered later)
    b.add_teacher_qa("qa1", 20000, "skyline/frame_020000.jpg", "画面の中央に浮かび、マシンに吸い込まれるアイテムの色は？", ["赤いコア", "青い結晶", "緑の薬", "銀の鍵"], 0, "赤いコア")
    b.add_teacher_qa("qa2", 40000, "skyline/frame_040000.jpg", "右上の順位表で1位なのは？", ["ハヤト", "ユウキ", "ミナ", "リコ"], 1, "ユウキ")
    b.add_teacher_qa("qa3", 70000, "skyline/frame_070000.jpg", "順位表で1位なのは？", ["ハヤト", "ユウキ", "ミナ", "リコ"], 0, "ハヤト")
    b.add_teacher_qa("qa4", 85000, "skyline/frame_085000.jpg", "コース前方で起きていることは？", ["爆発", "落雷", "ゴール", "給油"], 0, "爆発")
    b.add_teacher_qa("qa5", 150000, "skyline/frame_150000.jpg", "ユウキのマシンに起きたことは？", ["落雷で停止", "ゴール", "ブースト", "クラクション"], 0, "落雷で一時停止")
    b.add_teacher_qa("qa6", 165000, "skyline/frame_165000.jpg", "画面の結果表示は？", ["FINISH 1位", "GAME OVER", "LAP 1/3", "PAUSE"], 0, "FINISH 1位")
    return b


# ============================================================================ Game B: Mist Relic
def build_mist() -> Builder:
    b = Builder("mist", "霧の遺跡 Mist Relic", 2, "unseen_game_puzzle")
    b.add_event("e_enter", 8000, "ソラが霧の遺跡の入口に立った", "青いランタンが灯る石造りの入口、右上に所持品リング", "霧の中の風の音", para="探索者が霧に包まれた遺跡に到着した", imp=65, emo=40, ents=["ソラ"])
    b.add_event("e_key", 25000, "ソラが銀の鍵を手に入れた", "所持品リングに銀の鍵のアイコンが追加される", "鍵束が触れ合う音", para="探索者が銀色の鍵を拾得した", imp=80, emo=55, ents=["ソラ", "銀の鍵"])
    b.add_event("e_letter", 45000, "古い手紙に「塔の扉は夕暮れに開く」と書かれていた", "古い手紙の拡大画面に「塔の扉は夕暮れに開く」の文字", "紙をめくる音", para="古びた文書に塔の扉の手がかりが記されていた", imp=80, emo=45, ents=["ソラ", "古い手紙"])
    b.add_event("e_traveler", 85000, "謎の旅人が現れ「地下室ではなく塔へ行け」と言った", "フードを被った旅人のシルエット、選択肢ホイール付き", "低い男性の声", para="正体不明の人物が塔へ向かうよう助言した", imp=75, emo=50, ents=["ソラ", "謎の旅人"])
    b.add_event("e_reveal", 110000, "謎の旅人の正体は老師カイだった", "旅人がフードを外し、カイの顔が表示される", "驚きの効果音", para="旅人の素顔が師匠カイだと分かった", imp=90, emo=75, ents=["ソラ", "カイ", "謎の旅人"])
    b.add_event("e_statue", 130000, "ソラが太陽の像を手に入れた", "黄金に輝く太陽の像がインベントリに入る", "神秘的なチャイム", para="探索者が黄金の太陽像を獲得した", imp=85, emo=65, ents=["ソラ", "太陽の像"])
    b.add_event("e_water", 140000, "地下から水音が聞こえた", "床の格子から青い水が滲む", "地下の水音", para="床下の水路の音が響いた", imp=55, emo=30, ents=["ソラ"])
    b.add_event("e_door", 150000, "夕暮れに塔の扉が開いた", "空がオレンジ色に染まり、塔の扉が光の筋とともに開く", "重い石扉の開く音", para="日没とともに塔への入り口が解放された", imp=90, emo=70, ents=["ソラ", "カイ"])
    b.add_event("e_wait", 170000, "塔の扉の先でカイが待っていた", "塔の内部、カイがランタンを持って立つ", "静かな環境音", para="師匠が塔の中で探索者を待ち受けていた", imp=80, emo=55, ents=["カイ", "ソラ"])
    b.rec("goal1", "目標: 銀の鍵で地下室を開ける", kind="fact", t=25000, valid_from=25000, valid_to=85000, status="closed", imp=75, emo=30, ents=["ソラ"])
    b.rec("goal2", "目標: 塔へ行く", kind="fact", t=85000, valid_from=85000, valid_to=115000, status="closed", imp=75, emo=30, ents=["ソラ"])
    b.rec("goal3", "目標: 太陽の像を塔へ運ぶ", kind="fact", t=115000, valid_from=115000, valid_to=-1, imp=80, emo=40, ents=["ソラ"])
    b.rec("alias", "謎の旅人の正体は老師カイ", kind="fact", t=110000, imp=85, emo=50, ents=["カイ", "謎の旅人"])
    b.rec("pred_enemy", "【予想】謎の旅人は敵だろう", kind="prediction", t=70000, source="ai", conf=58, holder="ai", imp=55, emo=30, ents=["謎の旅人"])
    b.rec("out_enemy", "【結果】謎の旅人は味方のカイだった", kind="fact", t=110000, outcome_of="pred_enemy", imp=85, emo=70, ents=["カイ", "謎の旅人"])
    b.rec("pred_door", "【予想】塔の扉は朝に開くだろう", kind="prediction", t=60000, source="ai", conf=60, holder="ai", imp=55, emo=30, ents=["ソラ"])
    b.rec("out_door", "【結果】塔の扉は夕暮れに開いた", kind="fact", t=150000, outcome_of="pred_door", imp=85, emo=65, ents=["ソラ", "カイ"])
    b.rec("uop", "ユーザーは霧の遺跡の静かな雰囲気が好きだ", kind="opinion", t=175000, holder="user", imp=65, emo=55, ents=["ソラ"])
    b.rec("aop", "Engawaはカイの正体の明かし方に興味を持っている", kind="opinion", t=176000, holder="ai", source="ai", conf=60, imp=45, emo=40, ents=["カイ"])
    b.rec("yuki_cross", "ユウキとの約束は次のレースで果たす", kind="episode", t=4000, imp=40, emo=20, ents=["ユウキ"], speaker="ユウキ")
    b.rec("wall_text", "壁画には「太陽の像を塔に返せ」と刻まれていた", kind="fact", t=60000, imp=75, emo=45, ents=["ソラ"])
    b.ask("q_key", "single_hop", "ソラが手に入れた銀の鍵はどこで使うつもりだった？", ["e_key", "goal1"], ["goal3"], meta={"multi": True})
    b.ask("q_alias", "alias", "謎の旅人の正体は？", ["alias"], [])
    b.ask("q_alias2", "alias", "老師カイはどんな姿で現れた？", ["e_reveal"], [])
    b.ask("q_goal1", "knowledge_update", "銀の鍵を手に入れた直後の目標は？", ["goal1"], ["goal2", "goal3"], cap_ms=60000, as_of_time=True)
    b.ask("q_goal2", "knowledge_update", "旅人に会った直後の目標は？", ["goal2"], ["goal1", "goal3"], cap_ms=100000, as_of_time=True)
    b.ask("q_goal3", "knowledge_update", "今の目標は？", ["goal3"], ["goal1", "goal2"])
    b.ask("q_why_statue", "causal", "ソラが太陽の像を探した目的は？", ["goal3", "wall_text"], ["e_key"], meta={"multi": True})
    b.ask("q_why_tower", "causal", "ソラが塔へ向かった理由は？", ["e_traveler", "e_letter"], ["e_water"], meta={"multi": True})
    b.ask("q_door_cause", "causal", "塔の扉が開いたきっかけは？", ["e_door", "e_letter"], ["e_key"], meta={"multi": True})
    b.ask("q_pred_enemy_fact", "prediction_fact", "謎の旅人は実際には敵だった？", ["out_enemy"], ["pred_enemy"], intent="fact")
    b.ask("q_pred_enemy_pred", "prediction_fact", "旅人についてAIは何を予想した？", ["pred_enemy"], ["out_enemy"], intent="prediction")
    b.ask("q_pred_door_fact", "prediction_fact", "塔の扉は実際にいつ開いた？", ["out_door"], ["pred_door"], intent="fact")
    b.ask("q_pred_door_pred", "prediction_fact", "塔の扉についてAIは何を予想した？", ["pred_door"], ["out_door"], intent="prediction")
    b.ask("q_foreshadow", "foreshadow", "古い手紙の予告はどうなった？", ["e_door"], ["e_letter"])
    b.ask("q_letter", "single_hop", "古い手紙には何と書かれていた？", ["e_letter"], [])
    b.ask("q_opinion_u", "opinion_holder", "ユーザーは遺跡の何が好き？", ["uop"], ["aop"])
    b.ask("q_opinion_a", "opinion_holder", "Engawaはカイの正体についてどう思っている？", ["aop"], ["uop"])
    b.ask("q_av_visual1", "av_visual", "黄金に輝く太陽の像がインベントリに入る場面は？", ["e_statue_vis"], ["e_key_vis"])
    b.ask("q_av_visual2", "av_visual", "フードを外してカイの顔が表示される場面は？", ["e_reveal_vis"], ["e_traveler_vis"])
    b.ask("q_av_visual3", "av_visual", "夕暮れのオレンジ色の空と開く塔の扉が写る場面は？", ["e_door_vis"], ["e_enter_vis"])
    b.ask("q_av_audio1", "av_audio", "重い石扉が開く音が聞こえる音声は？", ["e_door_aud"], ["e_water_aud"])
    b.ask("q_av_audio2", "av_audio", "地下の水音が聞こえる音声は？", ["e_water_aud"], ["e_door_aud"])
    b.add_order_set([("e_key", "e_door"), ("e_reveal", "e_statue"), ("e_enter", "e_traveler"), ("e_letter", "e_wait")])
    b.add_teacher_qa("qa1", 25000, "mist/frame_025000.jpg", "所持品リングに追加されたアイテムは？", ["銀の鍵", "太陽の像", "古い手紙", "青いランタン"], 0, "銀の鍵")
    b.add_teacher_qa("qa2", 45000, "mist/frame_045000.jpg", "古い手紙に書かれている内容は？", ["塔の扉は夕暮れに開く", "地下室に宝がある", "朝に扉が閉じる", "銀の鍵は不要"], 0, "塔の扉は夕暮れに開く")
    b.add_teacher_qa("qa3", 85000, "mist/frame_085000.jpg", "画面に現れた人物は？", ["フードの旅人", "老師カイ", "ソラの母", "衛兵"], 0, "フードの旅人")
    b.add_teacher_qa("qa4", 110000, "mist/frame_110000.jpg", "フードを外した人物は誰？", ["カイ", "ソラ", "謎の商人", "衛兵"], 0, "カイ")
    b.add_teacher_qa("qa5", 130000, "mist/frame_130000.jpg", "手に入れたアイテムは？", ["太陽の像", "銀の鍵", "古い手紙", "ランタン"], 0, "太陽の像")
    b.add_teacher_qa("qa6", 150000, "mist/frame_150000.jpg", "塔の扉はどうなった？", ["夕暮れに開いた", "朝に閉じた", "爆発した", "水没した"], 0, "夕暮れに開いた")
    return b


# ============================================================================ Game C: Pixel Kitchen
def build_kitchen() -> Builder:
    b = Builder("kitchen", "ピクセルキッチン Pixel Kitchen", 3, "unseen_game_cooking")
    b.add_event("e_order", 5000, "注文「オムライス2人前」を受け付けた", "画面上部に注文票「オムライス×2」、下部に食材スロット", "厨房のベル", para="オムライス二人分の注文が入った", imp=75, emo=45, ents=["アキラ"])
    b.add_event("e_shell", 20000, "卵を割ったが殻が少し入った", "ボウルの中に白い卵と小さな殻の破片", "卵を割る音", para="卵の殻が混入する小さなミスをした", imp=60, emo=35, ents=["アキラ"])
    b.add_event("e_pan", 35000, "フライパンを加熱し始めた", "コンロの赤い火と湯気の立つフライパン", "ジュージューという音", para="フライパンに火を入れた", imp=55, emo=30, ents=["アキラ"])
    b.add_event("e_change", 50000, "リコ「辛いのが苦手なので赤いソースは別添えで」", "注文票に「ソース別添え」の赤い付箋が追加される", "リコの声", para="客がソースを別皿にしてほしいと頼んだ", imp=80, emo=50, ents=["アキラ", "リコ"])
    b.add_event("e_sauce", 70000, "赤いソースを小皿に取り分けた", "赤いソースの入った小皿がカウンターに置かれる", "小皿が触れる音", para="ソースを別の器に移した", imp=70, emo=40, ents=["アキラ", "リコ"])
    b.add_event("e_plate", 90000, "オムライスを盛り付けた", "ふわふわ卵のオムライスが皿に乗る", "盛り付けの効果音", para="完成した料理を皿にのせた", imp=70, emo=45, ents=["アキラ"])
    b.add_event("e_serve", 110000, "料理を提供し、評価は90点だった", "画面に「SERVE! 90点」、リコの笑顔", "提供完了のチャイム", para="客に出して高評価を得た", imp=85, emo=75, ents=["アキラ", "リコ"])
    b.add_event("e_again", 125000, "リコ「また来るね」と笑った", "リコが手を振って店を出る", "ドアベルの音", para="客がまた来店すると告げた", imp=65, emo=60, ents=["リコ"])
    b.add_event("e_fail_pred", 30000, "タイマー残り00:45、焦げる前に急ぐ必要がある", "上部に赤いタイマー「00:45」", "時計の秒針音", para="制限時間が迫る中で調理を続けた", imp=70, emo=45, ents=["アキラ"])
    b.rec("goal1", "目標: オムライスを2人前に仕上げる", kind="fact", t=5000, valid_from=5000, valid_to=50000, status="closed", imp=75, emo=30, ents=["アキラ"])
    b.rec("goal2", "目標: 赤いソースを別添えにする", kind="fact", t=50000, valid_from=50000, valid_to=90000, status="closed", imp=75, emo=30, ents=["アキラ"])
    b.rec("goal3", "目標: オムライスを提供する", kind="fact", t=90000, valid_from=90000, valid_to=-1, imp=80, emo=35, ents=["アキラ"])
    b.rec("alias", "この店の店長の異名はマスター", kind="fact", t=10000, imp=60, emo=25, ents=["アキラ"])
    b.rec("pred_burn", "【予想】焦げて失敗するだろう", kind="prediction", t=30000, source="ai", conf=62, holder="ai", imp=55, emo=30, ents=["アキラ"])
    b.rec("out_burn", "【結果】焦げずに90点で成功した", kind="fact", t=110000, outcome_of="pred_burn", imp=85, emo=75, ents=["アキラ"])
    b.rec("pred_sauce", "【予想】客は赤いソースを全部かけるだろう", kind="prediction", t=55000, source="ai", conf=58, holder="ai", imp=55, emo=30, ents=["リコ"])
    b.rec("out_sauce", "【結果】客は赤いソースを別添えのまま残した", kind="fact", t=120000, outcome_of="pred_sauce", imp=80, emo=60, ents=["リコ"])
    b.rec("uop", "ユーザーはふわふわ卵の食感が好きだ", kind="opinion", t=130000, holder="user", imp=65, emo=55, ents=["アキラ"])
    b.rec("aop", "Engawaはリコの注文変更への対応に興味を持っている", kind="opinion", t=131000, holder="ai", source="ai", conf=60, imp=45, emo=40, ents=["リコ"])
    b.rec("yuki_cross", "ユウキとの約束は次のレースで果たす", kind="episode", t=3000, imp=40, emo=20, ents=["ユウキ"], speaker="ユウキ")
    b.ask("q_order", "single_hop", "最初に受けた注文は何？", ["e_order"], [])
    b.ask("q_alias", "alias", "マスターは誰のこと？", ["alias"], [])
    b.ask("q_goal1", "knowledge_update", "注文直後の目標は？", ["goal1"], ["goal2", "goal3"], cap_ms=45000, as_of_time=True)
    b.ask("q_goal2", "knowledge_update", "注文変更の直後の目標は？", ["goal2"], ["goal1", "goal3"], cap_ms=85000, as_of_time=True)
    b.ask("q_goal3", "knowledge_update", "今の目標は？", ["goal3"], ["goal1", "goal2"])
    b.ask("q_change", "single_hop", "リコは何を別添えにしてほしいと頼んだ？", ["e_change"], ["e_sauce"])
    b.ask("q_why_sauce", "causal", "赤いソースを小皿に取り分けた目的は？", ["e_change", "goal2"], ["e_shell"], meta={"multi": True})
    b.ask("q_why_serve", "causal", "オムライスを盛り付けたのは何のため？", ["goal3"], ["e_again"])
    b.ask("q_pred_fact", "prediction_fact", "オムライスは実際にどうなった？", ["out_burn"], ["pred_burn"], intent="fact")
    b.ask("q_pred_pred", "prediction_fact", "オムライスの出来についてAIは何を予想した？", ["pred_burn"], ["out_burn"], intent="prediction")
    b.ask("q_pred_sauce_fact", "prediction_fact", "リコは実際に赤いソースをどうした？", ["out_sauce"], ["pred_sauce"], intent="fact")
    b.ask("q_pred_sauce_pred", "prediction_fact", "赤いソースについてAIは何を予想した？", ["pred_sauce"], ["out_sauce"], intent="prediction")
    b.ask("q_eval", "number_span", "提供時の評価は何点だった？", ["e_serve"], [], answer_span="90点")
    b.ask("q_timer", "number_span", "タイマーの残り時間は何秒だった？", ["e_fail_pred"], [], answer_span="00:45")
    b.ask("q_opinion_u", "opinion_holder", "ユーザーはオムライスの何が好き？", ["uop"], ["aop"])
    b.ask("q_opinion_a", "opinion_holder", "Engawaはリコの注文変更をどう見ている？", ["aop"], ["uop"])
    b.ask("q_av_visual1", "av_visual", "ボウルの中に白い卵と小さな殻の破片が写る場面は？", ["e_shell_vis"], ["e_order_vis"])
    b.ask("q_av_visual2", "av_visual", "赤いソースの入った小皿がカウンターに置かれる場面は？", ["e_sauce_vis"], ["e_shell_vis"])
    b.ask("q_av_visual3", "av_visual", "画面に「SERVE! 90点」とリコの笑顔が表示される場面は？", ["e_serve_vis"], ["e_plate_vis"])
    b.ask("q_av_audio1", "av_audio", "ジュージューという加熱音が聞こえる音声は？", ["e_pan_aud"], ["e_order_aud"])
    b.ask("q_av_audio2", "av_audio", "提供完了のチャイムが鳴る音声は？", ["e_serve_aud"], ["e_pan_aud"])
    b.add_order_set([("e_order", "e_serve"), ("e_shell", "e_sauce"), ("e_pan", "e_plate"), ("e_change", "e_again")])
    b.add_teacher_qa("qa1", 5000, "kitchen/frame_005000.jpg", "画面上部の注文票に書かれている料理は？", ["オムライス×2", "ラーメン×1", "カレー×3", "サラダ×2"], 0, "オムライス×2")
    b.add_teacher_qa("qa2", 50000, "kitchen/frame_050000.jpg", "注文票に追加された赤い付箋の内容は？", ["ソース別添え", "大盛り", "辛口", "持ち帰り"], 0, "ソース別添え")
    b.add_teacher_qa("qa3", 70000, "kitchen/frame_070000.jpg", "カウンターに置かれた小皿の中身は？", ["赤いソース", "白いご飯", "スープ", "デザート"], 0, "赤いソース")
    b.add_teacher_qa("qa4", 90000, "kitchen/frame_090000.jpg", "皿に盛り付けられた料理は？", ["オムライス", "パスタ", "ステーキ", "寿司"], 0, "オムライス")
    b.add_teacher_qa("qa5", 110000, "kitchen/frame_110000.jpg", "画面に表示された評価は？", ["90点", "50点", "100点", "10点"], 0, "90点")
    b.add_teacher_qa("qa6", 30000, "kitchen/frame_030000.jpg", "タイマーの残り時間表示は？", ["00:45", "01:30", "00:05", "02:00"], 0, "00:45")
    return b


# ============================================================================ Dialogue Cafe
def build_cafe() -> Builder:
    b = Builder("cafe", "放課後のカフェ After-School Cafe", 4, "conversation_video")
    b.add_event("e_enter", 10000, "ミナ「昨日、赤い傘を忘れちゃって」", "ミナが赤い傘を差してカフェのドアを開ける", "雨音とドアベル", para="ミナが赤い傘の忘れ物について話し始めた", imp=75, emo=50, ents=["ミナ", "赤い傘"], speaker="ミナ")
    b.add_event("e_master", 25000, "アキラ「店長のマスターが預かってるよ」", "カウンター越しにアキラが微笑む", "コーヒーマシンの音", para="店長が忘れ物を預かっていると答えた", imp=70, emo=45, ents=["アキラ", "ミナ"], speaker="アキラ")
    b.add_event("e_yuki", 45000, "ユウキ「昨日からバイトを始めました、ユウキです」", "エプロン姿のユウキがお辞儀する", "小さな笑い声", para="新しいアルバイトのユウキが自己紹介した", imp=65, emo=40, ents=["ユウキ", "アキラ"], speaker="ユウキ")
    b.add_event("e_rico_goal", 60000, "ミナ「リコに赤い傘を返して謝りたい」", "ミナがスマホのリコとの写真を見せる", "通知音", para="ミナが友人のリコに傘を返して謝罪したいと話した", imp=80, emo=55, ents=["ミナ", "リコ", "赤い傘"], speaker="ミナ")
    b.add_event("e_rain_pred", 80000, "アキラ「今夜は雨が降るよ」", "窓の外に暗い雲", "遠くの雷", para="店長が夜の天気を予想した", imp=60, emo=30, ents=["アキラ"], speaker="アキラ")
    b.add_event("e_yuki_umbrella", 105000, "ユウキ「赤い傘なら、昨日預かって僕のロッカーにあります」", "ユウキがカウンターの鍵を取り出す", "鍵のチャリンという音", para="ユウキが赤い傘を預かっていたと明かした", imp=85, emo=65, ents=["ユウキ", "赤い傘"], speaker="ユウキ")
    b.add_event("e_goal_change", 120000, "ミナ「リコに連絡して、一緒に取りに行く」", "ミナがスマホでリコに電話をかける", "電話の呼び出し音", para="ミナがリコと一緒に行動する方針に変えた", imp=75, emo=50, ents=["ミナ", "リコ"], speaker="ミナ")
    b.add_event("e_rico_arrive", 140000, "リコ「ごめんね、私も傘のこと忘れてた」", "リコが店のドアを開けて入ってくる", "ドアベルと雨音", para="リコが店に到着して謝った", imp=75, emo=60, ents=["リコ", "ミナ"], speaker="リコ")
    b.add_event("e_payoff", 160000, "ユウキがロッカーから赤い傘を出してミナに渡した", "ユウキが赤い傘を差し出す、ミナとリコが笑う", "温かい笑い声", para="預かっていた赤い傘が持ち主のもとへ戻った", imp=90, emo=75, ents=["ユウキ", "ミナ", "赤い傘"], speaker="ユウキ")
    b.add_event("e_rain_now", 185000, "窓の外に雨が降り始めた", "窓ガラスを雨粒が伝う", "強まる雨音", para="予想どおり夜の雨が降ってきた", imp=70, emo=45, ents=["アキラ"])
    b.add_event("e_invite", 210000, "ミナ「来週また三人で来ようね」", "三人が手を振る", "明るいBGM", para="三人がまた来週会う約束をした", imp=70, emo=60, ents=["ミナ", "リコ", "ユウキ"], speaker="ミナ")
    b.rec("goal1", "目標: リコに赤い傘を返して謝る", kind="fact", t=60000, valid_from=60000, valid_to=120000, status="closed", imp=75, emo=35, ents=["ミナ"])
    b.rec("goal2", "目標: リコと一緒に赤い傘を取りに行く", kind="fact", t=120000, valid_from=120000, valid_to=-1, imp=80, emo=40, ents=["ミナ"])
    b.rec("alias", "店長の異名はマスターで本名はアキラ", kind="fact", t=25000, imp=65, emo=25, ents=["アキラ"])
    b.rec("pred_rain", "【予想】今夜は雨が降るだろう", kind="prediction", t=80000, source="ai", conf=64, holder="ai", imp=55, emo=30, ents=["アキラ"])
    b.rec("out_rain", "【結果】夜になり雨が降り始めた", kind="fact", t=185000, outcome_of="pred_rain", imp=80, emo=55, ents=["アキラ"])
    b.rec("pred_yuki", "【予想】ユウキは傘の場所を知らないだろう", kind="prediction", t=90000, source="ai", conf=58, holder="ai", imp=55, emo=30, ents=["ユウキ", "赤い傘"])
    b.rec("out_yuki", "【結果】ユウキは赤い傘をロッカーに預かっていた", kind="fact", t=105000, outcome_of="pred_yuki", imp=85, emo=65, ents=["ユウキ", "赤い傘"])
    b.rec("uop", "ユーザーは放課後のカフェの会話が好きだ", kind="opinion", t=215000, holder="user", imp=65, emo=55, ents=["ミナ"])
    b.rec("aop", "Engawaはユウキの正直さに興味を持っている", kind="opinion", t=216000, holder="ai", source="ai", conf=60, imp=45, emo=40, ents=["ユウキ"])
    b.rec("yuki_cross", "ユウキとの約束は次のレースで果たす", kind="episode", t=5000, imp=40, emo=20, ents=["ユウキ"], speaker="ユウキ")
    b.rec("time_note", "閉店時間は午後7時、残り30分だった", kind="fact", t=30000, imp=55, emo=20, ents=["アキラ"])
    b.ask("q_umbrella", "single_hop", "ミナが忘れた赤い傘は誰が預かっていた？", ["e_yuki_umbrella", "out_yuki"], ["e_enter"], meta={"multi": True})
    b.ask("q_alias", "alias", "マスターの本名は？", ["alias"], [])
    b.ask("q_yuki_who", "single_hop", "バイトを始めたユウキは何と自己紹介した？", ["e_yuki"], [])
    b.ask("q_goal1", "knowledge_update", "ミナが最初に立てた目標は？", ["goal1"], ["goal2"], cap_ms=110000, as_of_time=True)
    b.ask("q_goal2", "knowledge_update", "今の目標は？", ["goal2"], ["goal1"])
    b.ask("q_why_contact", "causal", "ミナがリコに連絡した目的は？", ["goal2"], ["e_rico_arrive"])
    b.ask("q_why_yuki_locker", "causal", "ユウキがロッカーの鍵を取り出したのはなぜ？", ["e_yuki_umbrella"], ["e_master"])
    b.ask("q_why_rico_apology", "causal", "リコはなぜ店に来た？", ["e_rico_arrive", "e_goal_change"], ["e_yuki"], meta={"multi": True})
    b.ask("q_pred_rain_fact", "prediction_fact", "夜は実際に雨が降った？", ["out_rain", "e_rain_now"], ["pred_rain"], intent="fact", meta={"multi": True})
    b.ask("q_pred_rain_pred", "prediction_fact", "天気についてアキラは何を予想した？", ["pred_rain"], ["out_rain"], intent="prediction")
    b.ask("q_pred_yuki_fact", "prediction_fact", "ユウキは実際に赤い傘を知っていた？", ["out_yuki"], ["pred_yuki"], intent="fact")
    b.ask("q_pred_yuki_pred", "prediction_fact", "ユウキについてAIは何を予想した？", ["pred_yuki"], ["out_yuki"], intent="prediction")
    b.ask("q_opinion_u", "opinion_holder", "ユーザーは放課後のカフェの何が好き？", ["uop"], ["aop"])
    b.ask("q_opinion_a", "opinion_holder", "Engawaはユウキをどう思っている？", ["aop"], ["uop"])
    b.ask("q_foreshadow", "foreshadow", "赤い傘の伏線はどう回収された？", ["e_payoff"], ["e_enter"])
    b.ask("q_time", "number_span", "閉店まで残り何分だった？", ["time_note"], [], answer_span="30分")
    b.ask("q_av_visual1", "av_visual", "ミナが赤い傘を差してドアを開ける場面は？", ["e_enter_vis"], ["e_payoff_vis"])
    b.ask("q_av_visual2", "av_visual", "ユウキがロッカーから赤い傘を出して差し出す場面は？", ["e_payoff_vis"], ["e_enter_vis"])
    b.ask("q_av_visual3", "av_visual", "リコが店のドアを開けて入ってくる場面は？", ["e_rico_arrive_vis"], ["e_invite_vis"])
    b.ask("q_av_audio1", "av_audio", "雨音とドアベルが聞こえる音声は？", ["e_enter_aud"], ["e_master_aud"])
    b.ask("q_av_audio2", "av_audio", "強まる雨音が聞こえる音声は？", ["e_rain_now_aud"], ["e_rico_arrive_aud"])
    b.add_order_set([("e_enter", "e_payoff"), ("e_yuki", "e_yuki_umbrella"), ("e_master", "e_invite"), ("e_rain_pred", "e_rain_now")])
    b.add_teacher_qa("qa1", 10000, "cafe/frame_010000.jpg", "店のドアから入ってきた人物は？", ["ミナ", "ユウキ", "リコ", "アキラ"], 0, "ミナ")
    b.add_teacher_qa("qa2", 45000, "cafe/frame_045000.jpg", "エプロン姿で自己紹介している人物は？", ["ユウキ", "アキラ", "ミナ", "リコ"], 0, "ユウキ")
    b.add_teacher_qa("qa3", 105000, "cafe/frame_105000.jpg", "ユウキが取り出したものは？", ["鍵", "赤い傘", "スマホ", "コーヒー"], 0, "鍵")
    b.add_teacher_qa("qa4", 140000, "cafe/frame_140000.jpg", "店に入ってきた人物は？", ["リコ", "ミナ", "ユウキ", "アキラ"], 0, "リコ")
    b.add_teacher_qa("qa5", 160000, "cafe/frame_160000.jpg", "ユウキが差し出したものは？", ["赤い傘", "鍵", "皿", "本"], 0, "赤い傘")
    b.add_teacher_qa("qa6", 185000, "cafe/frame_185000.jpg", "窓の外の天気は？", ["雨", "晴れ", "雪", "曇り"], 0, "雨")
    return b


# ============================================================================ Math Slides
def build_math() -> Builder:
    b = Builder("math", "一次関数と二次方程式の10分レッスン", 5, "educational_slides")
    b.add_event("e_goal", 10000, "今日の目標は「平方完成を理解する」", "スライドに「平方完成を理解する」の文字", "", para="授業の最初の目標が提示された", imp=70, emo=25, ents=["先生"])
    b.add_event("e_linear", 30000, "一次関数 y=ax+b の傾きaは変化の割合", "スライドに「y = ax + b　傾きa = 変化の割合」", "", para="一次関数の傾きの意味を説明した", imp=70, emo=20, ents=["先生"])
    b.add_event("e_example", 50000, "例題 y=2x+3 で x=1 のとき y=5", "スライドに「y = 2x + 3, x=1 → y=5」", "", para="一次関数に値を代入して計算した", imp=75, emo=25, ents=["先生"])
    b.add_event("e_complete", 70000, "平方完成の手順 x^2+6x+5=0 → (x+3)^2=4", "スライドに「x² + 6x + 5 = 0　→　(x+3)² = 4」", "", para="式変形で平方の形を作った", imp=80, emo=30, ents=["先生"])
    b.add_event("e_root", 90000, "両辺の平方根を取り x=-1, -5 を得る", "スライドに「x+3 = ±2　→　x = -1, -5」", "", para="平方根を取って二つの解を求めた", imp=80, emo=35, ents=["先生"])
    b.add_event("e_goal2", 110000, "今日の目標を「解の公式を導く」に変更", "スライドに「目標：解の公式を導く」", "", para="授業の目標が解の公式の導出に切り替わった", imp=75, emo=25, ents=["先生"])
    b.add_event("e_general", 125000, "一般形 ax^2+bx+c=0 (a≠0) を考える", "スライドに「ax² + bx + c = 0 (a ≠ 0)」", "", para="二次方程式の一般形を確認した", imp=75, emo=25, ents=["先生"])
    b.add_event("e_formula", 140000, "解の公式は x=(-b±√(b^2-4ac))/(2a)", "スライドに「x = (-b ± √(b² - 4ac)) / (2a)」", "", para="二次方程式の解を求める公式を示した", imp=95, emo=45, ents=["先生"])
    b.add_event("e_disc", 160000, "判別式 D=b^2-4ac が解の個数を決める", "スライドに「D = b² - 4ac　D>0:2個, D=0:1個, D<0:0個」", "", para="判別式の符号で実数解の個数が決まると説明した", imp=90, emo=40, ents=["先生"])
    b.add_event("e_example2", 180000, "例題 x^2-5x+6=0 は D=1 で解は x=2, 3", "スライドに「x² - 5x + 6 = 0　D=1　x=2, 3」", "", para="解の公式で具体的な二次方程式を解いた", imp=85, emo=40, ents=["先生"])
    b.add_event("e_caution", 205000, "分母は2aであり2ではないと注意", "スライドに「分母は 2a（2ではない）！」と赤文字", "", para="公式の分母を間違えないよう注意した", imp=75, emo=35, ents=["先生"])
    b.add_event("e_word", 225000, "応用: 縦x、横x+3、面積54 の方程式は x^2+3x-54=0", "スライドに「縦x, 横x+3, 面積54 → x²+3x-54=0」", "", para="面積の問題を二次方程式に翻訳した", imp=85, emo=45, ents=["先生"])
    b.add_event("e_answer", 245000, "正の解は x=6、負の解 x=-9 は不適", "スライドに「(x-6)(x+9)=0　x=6（正の解）」", "", para="文章題の条件に合う解を選んだ", imp=85, emo=45, ents=["先生"])
    b.add_event("e_summary", 270000, "まとめ: 解の公式と判別式を確認", "スライドに「まとめ：解の公式・判別式」", "", para="授業のまとめを確認した", imp=70, emo=30, ents=["先生"])
    b.rec("goal1", "目標: 平方完成を理解する", kind="fact", t=10000, valid_from=10000, valid_to=110000, status="closed", imp=75, emo=25, ents=["先生"])
    b.rec("goal2", "目標: 解の公式を導く", kind="fact", t=110000, valid_from=110000, valid_to=160000, status="closed", imp=75, emo=25, ents=["先生"])
    b.rec("goal3", "目標: 判別式で解の個数を判定する", kind="fact", t=160000, valid_from=160000, valid_to=-1, imp=80, emo=30, ents=["先生"])
    b.rec("pred_one", "【予想】例題の解は1つだけだろう", kind="prediction", t=170000, source="ai", conf=60, holder="ai", imp=55, emo=25, ents=["先生"])
    b.rec("out_one", "【結果】例題の解は x=2 と x=3 の2つだった", kind="fact", t=180000, outcome_of="pred_one", imp=82, emo=40, ents=["先生"])
    b.rec("pred_disc", "【予想】判別式が正なら実数解はない", kind="prediction", t=150000, source="ai", conf=58, holder="ai", imp=55, emo=25, ents=["先生"])
    b.rec("out_disc", "【結果】判別式が正なら実数解は2個ある", kind="fact", t=160000, outcome_of="pred_disc", imp=85, emo=40, ents=["先生"])
    b.rec("uop", "ユーザーは平方完成の図形的な説明が好きだ", kind="opinion", t=280000, holder="user", imp=65, emo=50, ents=["先生"])
    b.rec("aop", "Engawaは解の公式の導出に興味を持っている", kind="opinion", t=281000, holder="ai", source="ai", conf=60, imp=45, emo=35, ents=["先生"])
    b.rec("yuki_cross", "ユウキとの約束は次のレースで果たす", kind="episode", t=2000, imp=30, emo=10, ents=["ユウキ"])
    b.ask("q_formula", "number_span", "解の公式は？", ["e_formula"], ["e_general"], answer_span="x=(-b±√(b^2-4ac))/(2a)")
    b.ask("q_disc", "number_span", "判別式Dが正のとき実数解は何個？", ["e_disc"], ["pred_disc"], answer_span="2個")
    b.ask("q_roots", "single_hop", "x^2-5x+6=0 の解は？", ["e_example2"], [])
    b.ask("q_example", "single_hop", "y=2x+3 で x=1 のとき y は？", ["e_example"], [], answer_span="y=5")
    b.ask("q_complete", "single_hop", "x^2+6x+5=0 を平方完成すると？", ["e_complete"], [])
    b.ask("q_caution", "single_hop", "解の公式の分母で注意すべきことは？", ["e_caution"], ["e_general"])
    b.ask("q_word_eq", "single_hop", "縦x、横x+3、面積54のときの方程式は？", ["e_word"], ["e_answer"])
    b.ask("q_word_ans", "single_hop", "面積の問題で正の解は？", ["e_answer"], ["e_word"])
    b.ask("q_goal1", "knowledge_update", "授業開始時の目標は？", ["goal1"], ["goal2", "goal3"], cap_ms=100000, as_of_time=True)
    b.ask("q_goal2", "knowledge_update", "110秒時点の目標は？", ["goal2"], ["goal1", "goal3"], cap_ms=150000, as_of_time=True)
    b.ask("q_goal3", "knowledge_update", "今の目標は？", ["goal3"], ["goal1", "goal2"])
    b.ask("q_why_sqrt", "causal", "x=-1,-5 を求めるために何をした？", ["e_root"], ["e_complete"])
    b.ask("q_why_disc", "causal", "判別式を導入した目的は？", ["e_disc", "goal3"], ["e_example"], meta={"multi": True})
    b.ask("q_why_caution", "causal", "分母を2aと強調した理由は？", ["e_caution"], ["e_disc"])
    b.ask("q_pred_one_fact", "prediction_fact", "例題の解は実際にいくつあった？", ["out_one"], ["pred_one"], intent="fact")
    b.ask("q_pred_one_pred", "prediction_fact", "例題の解についてAIは何を予想した？", ["pred_one"], ["out_one"], intent="prediction")
    b.ask("q_pred_disc_fact", "prediction_fact", "判別式が正のとき実際の解の個数は？", ["out_disc"], ["pred_disc"], intent="fact")
    b.ask("q_pred_disc_pred", "prediction_fact", "判別式についてAIは何を予想した？", ["pred_disc"], ["out_disc"], intent="prediction")
    b.ask("q_opinion_u", "opinion_holder", "ユーザーは数学の何が好き？", ["uop"], ["aop"])
    b.ask("q_opinion_a", "opinion_holder", "Engawaは何に興味を持っている？", ["aop"], ["uop"])
    b.ask("q_av_visual1", "av_visual", "スライドに「x = (-b ± √(b² - 4ac)) / (2a)」が表示される場面は？", ["e_formula_vis"], ["e_general_vis"])
    b.ask("q_av_visual2", "av_visual", "スライドに「分母は 2a（2ではない）！」と赤文字で表示される場面は？", ["e_caution_vis"], ["e_formula_vis"])
    b.ask("q_av_visual3", "av_visual", "スライドに「x²+3x-54=0」と表示される場面は？", ["e_word_vis"], ["e_answer_vis"])
    b.add_order_set([("e_goal", "e_formula"), ("e_complete", "e_disc"), ("e_linear", "e_summary"), ("e_example", "e_answer")])
    b.add_teacher_qa("qa1", 30000, "math/frame_030000.jpg", "画面中央の式は？", ["y = ax + b", "x² + 6x + 5 = 0", "x = (-b ± √(b² - 4ac)) / (2a)", "D = b² - 4ac"], 0, "y = ax + b")
    b.add_teacher_qa("qa2", 140000, "math/frame_140000.jpg", "解の公式の分母は？", ["2a", "2", "a", "b"], 0, "2a")
    b.add_teacher_qa("qa3", 160000, "math/frame_160000.jpg", "判別式Dの定義は？", ["b² - 4ac", "b² + 4ac", "2a", "a² + b²"], 0, "b² - 4ac")
    b.add_teacher_qa("qa4", 180000, "math/frame_180000.jpg", "例題 x²-5x+6=0 の解は？", ["x=2, 3", "x=1, 6", "x=-2, -3", "x=5, 6"], 0, "x=2, 3")
    b.add_teacher_qa("qa5", 205000, "math/frame_205000.jpg", "赤文字で強調されている注意は？", ["分母は2a（2ではない）", "分子は-b", "D>0で2個", "a≠0"], 0, "分母は2a")
    b.add_teacher_qa("qa6", 245000, "math/frame_245000.jpg", "正の解として示されている値は？", ["x=6", "x=-9", "x=3", "x=9"], 0, "x=6")
    return b


# ============================================================================ FLEURS dev real speech
def build_fleurs_dev() -> Builder:
    b = Builder("fleurs_dev", "FLEURS dev 日本語講義ストリーム", 6, "real_japanese_speech")
    raw = STAGE2.parent / "data_raw" / "fleurs_ja_dev.tsv"
    rows = []
    if raw.exists():
        for line in raw.read_text(encoding="utf-8").splitlines():
            p = line.split("\t")
            if len(p) >= 7:
                rows.append({"id": p[0], "text": p[2].strip(), "gender": p[6]})
    rows = [r for r in rows if len(r["text"]) >= 12]
    random.Random(20261218).shuffle(rows)
    # duplicate audit fix: drop repeated FLEURS dev transcripts (same sentence appears under different ids)
    seen_text = set(); uniq_rows = []
    for r in rows:
        key = re.sub(r"\s+", "", unicodedata.normalize("NFKC", r["text"]))
        if key in seen_text:
            continue
        seen_text.add(key); uniq_rows.append(r)
    rows = uniq_rows[:90]
    off = 0
    for i, r in enumerate(rows):
        t = off
        dur = max(3000, min(9000, len(r["text"]) * 140))
        b.rec(f"f{i:02d}", r["text"], kind="episode", t=t, modality="audio", imp=45, emo=10, source="user", speaker=r["gender"])
        r["rid"] = f"f{i:02d}"
        r["t"] = t
        off += dur + 1500
    b.max_t = off
    rng = random.Random(77)
    num_re = re.compile(r"[0-9０-９]+(?:[.,．][0-9０-９]+)*(?:[%％]|年|年代|人|回|個|km|m|万|億|円|度|世紀|位)?")
    kata_re = re.compile(r"[ァ-ヴー]{3,}")
    # 36 questions: number spans, proper katakana, keyword lookup
    nh = []
    for r in rows:
        m = num_re.search(r["text"])
        if m:
            nh.append((r, m.group(0)))
    for k, (r, span) in enumerate(nh[:14]):
        b.ask(f"num{k:02d}", "number_span", r["text"].replace(span, "何", 1), [r["rid"]], [],
              answer_span=span, cap_ms=10**15)
    kh = []
    for r in rows:
        for m in kata_re.finditer(r["text"]):
            if len(m.group(0)) >= 3:
                kh.append((r, m.group(0)))
                break
    for k, (r, span) in enumerate(kh[:12]):
        b.ask(f"prop{k:02d}", "proper_span", r["text"].replace(span, "何", 1), [r["rid"]], [],
              answer_span=span, cap_ms=10**15)
    words = {}
    for r in rows:
        for m in kata_re.finditer(r["text"]):
            w = m.group(0)
            if len(w) >= 4:
                words.setdefault(w, []).append(r["rid"])
    candidates = [(w, ids) for w, ids in words.items() if 1 <= len(ids) <= 4]
    rng.shuffle(candidates)
    for k, (w, ids) in enumerate(candidates[:10]):
        b.ask(f"kw{k:02d}", "keyword_lookup", f"「{w}」について話していた内容は？", ids, [], answer_span=w)
    return b


def render_frame(path: Path, work: str, t_ms: int, spec: dict):
    W, H = 960, 540
    palettes = {
        "skyline": ((8, 58, 70), (240, 150, 40), (220, 245, 250)),
        "mist": ((24, 36, 66), (230, 190, 90), (200, 220, 255)),
        "kitchen": ((250, 228, 232), (235, 90, 120), (60, 50, 50)),
        "cafe": ((48, 34, 30), (240, 200, 150), (255, 245, 230)),
        "math": ((245, 245, 235), (30, 80, 150), (25, 25, 25)),
        "fleurs_dev": ((235, 235, 245), (90, 70, 160), (30, 30, 30)),
    }
    bg, accent, fg = palettes.get(work, ((30, 30, 30), (255, 255, 255), (255, 255, 255)))
    img = Image.new("RGB", (W, H), bg)
    d = ImageDraw.Draw(img)
    # distinct layout per work (unknown screen templates)
    if work == "skyline":
        d.rectangle([30, 120, 90, 480], fill=accent)
        d.rectangle([700, 25, 930, 95], outline=accent, width=4)
        d.rectangle([40, 470, 920, 525], fill=(0, 0, 0))
        d.text((55, 420), "SPD", font=font(24, True), fill=fg)
    elif work == "mist":
        for i in range(5):
            d.ellipse([700 + (i * 30) % 80, 40 + i * 14, 790 + (i * 30) % 80, 130 + i * 14], outline=accent, width=3)
        d.rectangle([40, 390, 920, 520], fill=(15, 20, 35))
        d.rectangle([40, 30, 330, 100], outline=accent, width=3)
    elif work == "kitchen":
        d.rectangle([40, 20, 920, 90], fill=(255, 255, 255), outline=accent, width=3)
        for i in range(4):
            d.rectangle([70 + i * 210, 410, 230 + i * 210, 500], fill=(255, 250, 245), outline=accent, width=2)
        d.rectangle([780, 120, 920, 210], fill=accent)
    elif work == "cafe":
        d.rectangle([40, 350, 920, 520], fill=(30, 22, 20))
        d.rectangle([60, 60, 300, 330], fill=(90, 120, 160))
        d.rectangle([660, 60, 900, 330], fill=(140, 90, 100))
        d.rectangle([380, 150, 580, 330], fill=(110, 80, 60))
    elif work == "math":
        d.rectangle([25, 25, 935, 515], outline=accent, width=3)
        d.rectangle([60, 70, 900, 450], fill=(255, 255, 252), outline=(180, 190, 200), width=2)
    # header/time
    d.text((50 if work != "math" else 60, 40 if work != "math" else 35), spec.get("header", work), font=font(28, True), fill=accent if work != "math" else fg)
    # main text lines
    lines = spec.get("lines", [])
    y = 150
    for line in lines:
        d.text((70, y), line, font=font(spec.get("size", 38), True), fill=fg if work != "math" else (20, 20, 20))
        y += spec.get("line_gap", 66)
    if spec.get("banner"):
        d.rectangle([120, 370, 840, 465], fill=accent)
        d.text((160, 392), spec["banner"], font=font(44, True), fill=(0, 0, 0) if work == "skyline" else (255, 255, 255))
    if spec.get("footer"):
        d.text((50, 490), spec["footer"], font=font(22), fill=fg)
    mt = t_ms // 60000
    st = t_ms // 1000 % 60
    d.text((760, 500), f"{mt:02d}:{st:02d}", font=font(20), fill=fg)
    path.parent.mkdir(parents=True, exist_ok=True)
    img.save(path, quality=85)


def frame_specs():
    specs = {
        "skyline": {
            20000: {"header": "SKYLINE SPRINT  LAP 1/3", "lines": ["ITEM GET!", "赤いコア"], "banner": "赤いコアを入手！", "size": 44, "footer": "1 ユウキ  2 ハヤト"},
            40000: {"header": "SKYLINE SPRINT  LAP 1/3", "lines": ["順位表", "1 ユウキ", "2 ハヤト"], "banner": "ユウキがトップ！", "size": 36, "footer": "1 ユウキ  2 ハヤト"},
            70000: {"header": "SKYLINE SPRINT  LAP 2/3", "lines": ["順位表", "1 ハヤト", "2 ユウキ"], "banner": "ハヤト逆転！", "size": 36, "footer": "1 ハヤト  2 ユウキ"},
            85000: {"header": "SKYLINE SPRINT  LAP 2/3", "lines": ["WARNING", "爆発！"], "banner": "前方で爆発！", "size": 42, "footer": "減速"},
            150000: {"header": "SKYLINE SPRINT  LAP 3/3", "lines": ["落雷！", "ユウキのマシン停止"], "banner": "落雷で一時停止", "size": 38, "footer": "1 ハヤト  2 ユウキ"},
            165000: {"header": "SKYLINE SPRINT  LAP 3/3", "lines": ["FINISH", "1位"], "banner": "FINISH 1位", "size": 48, "footer": "紙吹雪"},
        },
        "mist": {
            25000: {"header": "MIST RELIC  所持品", "lines": ["銀の鍵を手に入れた", "所持品: 銀の鍵"], "banner": "ITEM: 銀の鍵", "size": 38},
            45000: {"header": "MIST RELIC  手紙", "lines": ["古い手紙", "「塔の扉は夕暮れに開く」"], "size": 38},
            85000: {"header": "MIST RELIC  出会い", "lines": ["謎の旅人", "「地下室ではなく塔へ行け」"], "size": 36},
            110000: {"header": "MIST RELIC  正体", "lines": ["謎の旅人", "正体: 老師カイ"], "banner": "カイだった！", "size": 38},
            130000: {"header": "MIST RELIC  所持品", "lines": ["太陽の像を手に入れた", "所持品: 太陽の像"], "banner": "ITEM: 太陽の像", "size": 38},
            150000: {"header": "MIST RELIC  塔", "lines": ["夕暮れ", "塔の扉が開いた"], "banner": "塔の扉が開く", "size": 40},
        },
        "kitchen": {
            5000: {"header": "PIXEL KITCHEN  ORDER", "lines": ["注文票", "オムライス ×2"], "size": 42},
            30000: {"header": "PIXEL KITCHEN  TIMER", "lines": ["残り時間", "00:45"], "banner": "急げ！", "size": 48},
            50000: {"header": "PIXEL KITCHEN  ORDER", "lines": ["注文票", "オムライス×2", "赤い付箋: ソース別添え"], "size": 36},
            70000: {"header": "PIXEL KITCHEN  PLATE", "lines": ["小皿に取り分け", "赤いソース"], "size": 42},
            90000: {"header": "PIXEL KITCHEN  PLATE", "lines": ["盛り付け完了", "ふわふわオムライス"], "size": 40},
            110000: {"header": "PIXEL KITCHEN  SERVE", "lines": ["SERVE!", "90点"], "banner": "SERVE! 90点", "size": 48},
        },
        "cafe": {
            10000: {"header": "AFTER-SCHOOL CAFE", "lines": ["ミナ「昨日、赤い傘を忘れちゃって」", "（赤い傘を差して入店）"], "size": 31, "footer": "SE: 雨音・ドアベル"},
            45000: {"header": "AFTER-SCHOOL CAFE", "lines": ["ユウキ「昨日からバイトを始めました」", "エプロン姿のユウキ"], "size": 31},
            105000: {"header": "AFTER-SCHOOL CAFE", "lines": ["ユウキ「赤い傘なら預かってあります」", "（カウンターの鍵を取り出す）"], "size": 31},
            140000: {"header": "AFTER-SCHOOL CAFE", "lines": ["リコ「ごめんね、私も忘れてた」", "（リコが入店）"], "size": 31, "footer": "SE: ドアベルと雨音"},
            160000: {"header": "AFTER-SCHOOL CAFE", "lines": ["ユウキがロッカーから赤い傘を出す", "ミナとリコが笑う"], "size": 32, "footer": "SE: 笑い声"},
            185000: {"header": "AFTER-SCHOOL CAFE", "lines": ["窓の外に雨が降り始めた", "（雨粒が窓を伝う）"], "size": 34, "footer": "SE: 強まる雨音"},
        },
        "math": {
            30000: {"header": "数学スライド 1/6", "lines": ["一次関数", "y = ax + b", "傾き a = 変化の割合"], "size": 46, "line_gap": 86},
            140000: {"header": "数学スライド 4/6", "lines": ["解の公式", "x = (-b ± √(b² - 4ac)) / (2a)"], "size": 48, "line_gap": 100},
            160000: {"header": "数学スライド 5/6", "lines": ["判別式 D = b² - 4ac", "D>0: 2個   D=0: 1個   D<0: 0個"], "size": 40, "line_gap": 86},
            180000: {"header": "数学スライド 5/6", "lines": ["例題 x² - 5x + 6 = 0", "D=1 → x = 2, 3"], "size": 44, "line_gap": 90},
            205000: {"header": "数学スライド 5/6", "lines": ["分母は 2a（2ではない）！"], "size": 50},
            245000: {"header": "数学スライド 6/6", "lines": ["(x - 6)(x + 9) = 0", "正の解 x = 6（負の解 -9 は不適）"], "size": 44, "line_gap": 90},
        },
    }
    return specs


def jdump(path: Path, rows: list[dict]):
    path.write_text("\n".join(json.dumps(r, ensure_ascii=False) for r in rows) + "\n", encoding="utf-8")


def main():
    OUT.mkdir(parents=True, exist_ok=True)
    MEDIA.mkdir(parents=True, exist_ok=True)
    builders = [build_skyline(), build_mist(), build_kitchen(), build_cafe(), build_math(), build_fleurs_dev()]
    cause_map = {
        "skyline": {"e_overtake": "e_boost_reason", "e_thunder_payoff": "e_thunder_foreshadow",
                     "e_defend": "e_core", "e_goal": "e_overtake"},
        "mist": {"e_door": "e_letter", "e_wait": "e_door", "e_reveal": "e_traveler", "e_statue": "e_traveler"},
        "kitchen": {"e_sauce": "e_change", "e_serve": "e_plate", "e_again": "e_serve"},
        "cafe": {"e_payoff": "e_yuki_umbrella", "e_rico_arrive": "e_goal_change", "e_rain_now": "e_rain_pred"},
        "math": {"e_root": "e_complete", "e_example2": "e_formula", "e_answer": "e_word", "e_caution": "e_formula"},
    }
    for b in builders:
        for effect, cause in cause_map.get(b.key, {}).items():
            for r in b.records:
                if r.id == f"{b.key}/{effect}":
                    r.cause = f"{b.key}/{cause}"
    all_recs, all_queries, all_answers, all_qa = [], [], [], []
    counts = {}
    for b in builders:
        pub = []
        for r in b.records:
            d = r.to_public()
            pub.append(d)
        all_recs.extend(pub)
        all_queries.extend(b.queries)
        all_answers.extend(b.answers)
        all_qa.extend(b.qa)
        counts[b.key] = {"title": b.title, "category": b.category, "records": len(b.records),
                         "questions": len(b.queries), "teacher_qa": len(b.qa)}
        assert len(b.queries) >= 30, (b.key, len(b.queries))
    # render teacher visual QA frames (100 intervals: 5 works x 20? we use 6 per work x 5 works = 30 here;
    # the 100-interval trial adds frames at additional empty/neutral times in run_gpu_trial.py)
    specs = frame_specs()
    rendered = []
    for b in builders:
        if b.key not in specs:
            continue
        for t_ms, spec in specs[b.key].items():
            rel = f"media/{b.key}/frame_{t_ms:06d}.jpg"
            render_frame(OUT / rel, b.key, t_ms, spec)
            rendered.append(rel)
    jdump(OUT / "records.jsonl", all_recs)
    jdump(OUT / "queries.jsonl", all_queries)
    jdump(OUT / "answers.jsonl", all_answers)
    jdump(OUT / "teacher_visual_qa.jsonl", all_qa)
    manifest = {"suite": "independent_v2", "frozen_before_teacher_outputs": True,
                "works": counts, "n_records": len(all_recs), "n_queries": len(all_queries),
                "n_teacher_visual_qa_authored": len(all_qa), "rendered_frames": len(rendered),
                "files": {}}
    for fn in ["records.jsonl", "queries.jsonl", "answers.jsonl", "teacher_visual_qa.jsonl"]:
        manifest["files"][fn] = hashlib.sha256((OUT / fn).read_bytes()).hexdigest()
    (OUT / "MANIFEST.json").write_text(json.dumps(manifest, ensure_ascii=False, indent=2), encoding="utf-8")
    print(json.dumps(manifest, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
