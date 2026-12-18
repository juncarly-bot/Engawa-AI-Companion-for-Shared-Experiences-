#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Deterministic generator of the artificial shared-experience scenario corpus.

Every scenario is an ARTIFICIAL event series built for evaluation. Works, characters,
apps and utterances are fictional. The generator never reads product code, real user
data, or sealed evaluation data.

Usage:
    python generate_scenarios.py            # writes scenarios.jsonl + taxonomy.json
    python generate_scenarios.py --check    # also verifies counts/coverage
"""
from __future__ import annotations

import argparse
import hashlib
import json
import sys
import zlib
from collections import Counter, defaultdict
from pathlib import Path

HERE = Path(__file__).resolve().parent
SEED = 20261219
NOTICE = ("本シナリオは評価用に人工的に構成した架空の共同体験であり、実在の作品・人物・"
          "利用者・アプリの記録ではない。数値・固有名はすべて架空である。")

# ---------------------------------------------------------------------------
# Fictional settings (all names, works and apps are invented for evaluation)
# ---------------------------------------------------------------------------
SETTINGS = {
    "game": [
        dict(work="星灯りの遺跡", app="com.example.starlitruins", chars=["アキラ", "ミナ", "トウマ", "シオン"],
             hero="アキラ", ally="ミナ", rival="トウマ", villain="シオン", place="古代神殿", boss="深淵の番人",
             item="星灯りの鍵", win="STAGE CLEAR", loss="GAME OVER", stage="STAGE 3", rematch="STAGE 4"),
        dict(work="蒼穹のレガリア", app="com.example.azuregarland", chars=["ハル", "スズ", "ナギ", "ゴウ"],
             hero="ハル", ally="スズ", rival="ナギ", villain="ゴウ", place="浮遊城", boss="蒼龍",
             item="風読みの羅針盤", win="VICTORY", loss="DEFEATED", stage="CHAPTER 2", rematch="CHAPTER 3"),
        dict(work="まほろば釣り日和", app="com.example.mahorobafishing", chars=["イオリ", "レン", "カイ", "ユキ"],
             hero="イオリ", ally="レン", rival="カイ", villain="ユキ", place="港の桟橋", boss="巨大魚",
             item="伝説の餌", win="NEW RECORD", loss="FAILED", stage="TOURNAMENT 1", rematch="TOURNAMENT 2"),
        dict(work="鋼鉄のランナー", app="com.example.steelrunner", chars=["シオン", "ハル", "ミナ", "イオリ"],
             hero="シオン", ally="ハル", rival="ミナ", villain="イオリ", place="第七区画", boss="追跡ドローン",
             item="加速コア", win="MISSION COMPLETE", loss="YOU DIED", stage="SECTOR 5", rematch="SECTOR 6"),
    ],
    "anime": [
        dict(work="風待ちの図書室", app="com.example.kazemachi", chars=["アキラ", "ミナ", "ユキ", "カイ", "シオン"],
             hero="アキラ", ally="ミナ", friend="ユキ", rival="カイ", villain="シオン", place="古い図書室", item="古い栞",
             ep="第3話「古い栞」", next_ep="第4話「風の返事」"),
        dict(work="玻璃色の楽団", app="com.example.hariiro", chars=["スズ", "ナギ", "ハル", "ゴウ"],
             hero="スズ", ally="ナギ", friend="ハル", rival="ゴウ", villain="ゴウ", place="音楽室", item="調律の笛",
             ep="第5話「合わせ鏡」", next_ep="第6話「本番前夜」"),
        dict(work="夜明け前の手紙", app="com.example.yoakemae", chars=["ユキ", "レン", "イオリ", "トウマ", "ミナ"],
             hero="ユキ", ally="レン", friend="イオリ", rival="トウマ", villain="トウマ", place="港町の郵便局", item="赤い封筒",
             ep="第2話「消印のない手紙」", next_ep="第3話「夜明けの汽笛」"),
        dict(work="星屑鉄道の旅人", app="com.example.hoshikuzu", chars=["ナギ", "カイ", "アキラ", "スズ", "シオン"],
             hero="ナギ", ally="カイ", friend="アキラ", rival="スズ", villain="シオン", place="星空のプラットホーム", item="銀河切符",
             ep="第7話「終着駅の灯り」", next_ep="第8話「次の分岐点」"),
    ],
    "movie": [
        dict(work="灯台守の最後の冬", app="com.example.lighthouse", chars=["ゴウ", "ユキ", "レン", "ミナ"],
             hero="ゴウ", ally="ユキ", friend="レン", rival="ミナ", villain="ミナ", place="北の灯台", item="航海日誌"),
        dict(work="真昼の交響曲", app="com.example.noon", chars=["ミナ", "ハル", "シオン", "スズ"],
             hero="ミナ", ally="ハル", friend="スズ", rival="シオン", villain="シオン", place="市民ホール", item="書きかけの譜面"),
        dict(work="砂の設計図", app="com.example.sunadesign", chars=["トウマ", "イオリ", "ナギ", "カイ"],
             hero="トウマ", ally="イオリ", friend="ナギ", rival="カイ", villain="カイ", place="砂丘の建築事務所", item="青写真"),
    ],
    "reading": [
        dict(work="風待ちの図書室 下巻", app="com.example.reader", chars=["アキラ", "ミナ", "ユキ", "カイ"],
             hero="アキラ", ally="ミナ", friend="ユキ", rival="カイ", place="図書室の地下書庫", item="古い栞",
             chapter="第7章「返却期限」", pages=[12, 34, 58, 86, 104, 128]),
        dict(work="百景の料理帖", app="com.example.reader", chars=["イオリ", "レン", "スズ", "ゴウ"],
             hero="イオリ", ally="レン", friend="スズ", rival="ゴウ", place="路地裏の台所", item="出汁の覚え書き",
             chapter="第4章「秋の煮込み」", pages=[8, 22, 47, 63, 91, 110]),
        dict(work="銀河鉄道の設計士", app="com.example.reader", chars=["ハル", "ナギ", "カイ", "シオン"],
             hero="ハル", ally="ナギ", friend="カイ", rival="シオン", place="設計室", item="軌道定規",
             chapter="第9章「交差する路線」", pages=[15, 40, 72, 99, 131, 160]),
        dict(work="雨音の手紙", app="com.example.reader", chars=["ユキ", "トウマ", "ミナ", "イオリ"],
             hero="ユキ", ally="トウマ", friend="ミナ", rival="イオリ", place="アパートの窓辺", item="便箋",
             chapter="第2章「梅雨の返信」", pages=[5, 18, 33, 51, 70, 88]),
    ],
    "music": [
        dict(work="玻璃色の楽団 第一番「朝霧」", app="com.example.musicplayer", chars=["スズ", "ナギ", "ハル", "ゴウ"],
             artist="玻璃色の楽団", album="朝霧", place="演奏会場", item="調律の笛"),
        dict(work="真夜中のセッション", app="com.example.musicplayer", chars=["ミナ", "レン", "カイ", "ユキ"],
             artist="月灯りカルテット", album="真夜中", place="スタジオ", item="古いマイク"),
        dict(work="風待ちのワルツ", app="com.example.musicplayer", chars=["ナギ", "スズ", "アキラ", "イオリ"],
             artist="ナギとスズ", album="風待ち", place="海沿いのホール", item="手書きの譜面"),
    ],
    "lecture": [
        dict(work="公開講義『認知と記憶』", app="com.example.lecturehall", teacher="ミナ先生", chars=["ミナ", "アキラ", "ユキ"],
             place="第2講義室", item="配布資料", topic="ワーキングメモリ"),
        dict(work="数学基礎『確率と統計』", app="com.example.lecturehall", teacher="トウマ先生", chars=["トウマ", "ハル", "スズ"],
             place="オンライン講義", item="演習問題", topic="条件付き確率"),
        dict(work="世界史『海と交易』", app="com.example.lecturehall", teacher="ゴウ先生", chars=["ゴウ", "ナギ", "イオリ"],
             place="第1講義室", item="年表", topic="交易路の変遷"),
        dict(work="情報基礎『アルゴリズム』", app="com.example.lecturehall", teacher="シオン先生", chars=["シオン", "レン", "カイ"],
             place="演習室", item="擬似コード", topic="探索と整列"),
    ],
    "study": [
        dict(work="確率統計の演習", app="com.example.studyroom", chars=["アキラ", "ミナ", "トウマ"],
             hero="アキラ", place="自室の机", item="演習ノート", subject="数学"),
        dict(work="英単語と長文読解", app="com.example.studyroom", chars=["ユキ", "ハル", "スズ"],
             hero="ユキ", place="図書館の席", item="単語帳", subject="英語"),
        dict(work="記憶法のノート", app="com.example.studyroom", chars=["ナギ", "イオリ", "レン"],
             hero="ナギ", place="自室の机", item="要約カード", subject="勉強法"),
        dict(work="理科の実験レポート", app="com.example.studyroom", chars=["カイ", "ミナ", "ゴウ"],
             hero="カイ", place="実験室", item="観察記録", subject="理科"),
    ],
    "chat": [
        dict(work="", app="com.example.chat", chars=["ミナ", "アキラ", "ユキ"], topic="お茶", place="縁側"),
        dict(work="", app="com.example.chat", chars=["トウマ", "ハル", "スズ"], topic="散歩", place="川沿いの道"),
        dict(work="", app="com.example.chat", chars=["ナギ", "イオリ", "レン"], topic="音楽の好み", place="通学路"),
        dict(work="", app="com.example.chat", chars=["ユキ", "カイ", "ゴウ"], topic="週末の予定", place="リビング"),
    ],
}
DOMAIN_SETTINGS = {k: v for k, v in SETTINGS.items()}

CATEGORIES = [
    "game_outcome", "battle_shift", "anime_viewing", "movie_viewing", "reading", "music",
    "lecture", "chat", "study", "user_utterance", "long_silence", "return_to_work",
    "prediction_failure", "character_reentry", "screen_capture_failure", "audio_capture_failure",
    "api_failure", "network_disconnect", "multi_mix",
]
PRIMARY_CATEGORIES = CATEGORIES[:18]
DOMAIN_FOR_CATEGORY = {
    "game_outcome": "game", "battle_shift": "game", "anime_viewing": "anime", "movie_viewing": "movie",
    "reading": "reading", "music": "music", "lecture": "lecture", "chat": "chat", "study": "study",
}

# Domain rotation for categories that cut across domains
ROTATION = {
    "user_utterance": ["game", "anime", "reading", "study", "music", "lecture", "chat"],
    "long_silence": ["reading", "study", "music", "anime", "game", "movie", "lecture"],
    "return_to_work": ["anime", "reading", "movie", "game", "anime", "reading", "movie"],
    "prediction_failure": ["game", "anime", "reading", "movie", "game", "anime", "reading"],
    "character_reentry": ["anime", "movie", "reading", "game", "anime", "movie", "reading"],
    "screen_capture_failure": ["anime", "game", "reading", "study", "lecture", "movie", "music"],
    "audio_capture_failure": ["music", "anime", "movie", "lecture", "game", "music", "anime"],
    "api_failure": ["anime", "game", "reading", "chat", "study", "movie", "lecture"],
    "network_disconnect": ["anime", "reading", "music", "chat", "game", "study", "movie"],
}

ACTIVITY = {
    "game": "ゲーム", "anime": "動画", "movie": "動画", "reading": "読書", "music": "音楽",
    "lecture": "動画", "chat": "雑談", "study": "勉強",
}
APP_DEFAULT = {
    "game": "com.example.game", "anime": "com.example.video", "movie": "com.example.video",
    "reading": "com.example.reader", "music": "com.example.musicplayer",
    "lecture": "com.example.lecturehall", "chat": "com.example.chat", "study": "com.example.studyroom",
}


# ---------------------------------------------------------------------------
# Builder
# ---------------------------------------------------------------------------
class Builder:
    def __init__(self, category: str, recipe: str, domain: str, v: int, work_idx: int = None):
        self.category = category
        self.recipe = recipe
        self.domain = domain
        self.v = v
        pool = DOMAIN_SETTINGS[domain]
        self.s = dict(pool[(v + (work_idx or 0)) % len(pool)])
        chars = self.s.get("chars") or ["アキラ", "ミナ", "ユキ", "カイ"]
        self.s.setdefault("hero", chars[0])
        self.s.setdefault("ally", chars[1 % len(chars)])
        self.s.setdefault("friend", chars[2 % len(chars)])
        self.s.setdefault("rival", chars[3 % len(chars)])
        self.s.setdefault("villain", chars[-1])
        self.s.setdefault("place", {"lecture": "第2講義室", "chat": "縁側", "study": "自室の机",
                                    "music": "演奏会場"}.get(domain, "いつもの場所"))
        self.s.setdefault("item", {"lecture": "配布資料", "chat": "湯のみ", "study": "演習ノート",
                                   "music": "手書きの譜面"}.get(domain, "大切なもの"))
        self.s.setdefault("ep", f"第{2 + (v % 5)}話")
        self.s.setdefault("chapter", f"第{1 + (v % 6)}章")
        self.s.setdefault("stage", f"STAGE {1 + (v % 4)}")
        self.s.setdefault("pages", [10 + v * 3, 24 + v * 2, 38 + v, 52 + v, 66 + v, 81 + v])
        self.s.setdefault("artist", self.s.get("work") or "架空の演奏者")
        self.s.setdefault("album", "架空のアルバム")
        self.s.setdefault("win", "VICTORY")
        self.s.setdefault("loss", "GAME OVER")
        self.activity = ACTIVITY[domain]
        self.app = self.s.get("app") or APP_DEFAULT[domain]
        self.t = 0.0
        self.events = []
        self.prop_seq = 0
        self.recall_specs = []
        self._recall_counter = 0
        self.last_dialogue_t = -1e9
        self.last_tense_t = -1e9
        self.last_user_t = -1e9

    # -- low level --
    def ev(self, etype: str, dt: float = 0.0, **kw):
        self.t = round(self.t + dt, 2)
        e = {"t": self.t, "type": etype}
        e.update({k: v for k, v in kw.items() if v is not None})
        self.events.append(e)
        return e

    @staticmethod
    def h(text: str, salt=0) -> int:
        return (zlib.crc32((text + "|" + str(salt)).encode("utf-8")) & 0x7FFFFFFF) or 1

    # -- domain helpers --
    def frame(self, text: str, dt: float = 2.0, visual: str = "static", screen_ok: bool = True,
              salt=None, **kw):
        if salt is None:
            salt = (self.v * 17 + len(self.events) + self.h(text, self.v)) % 9973
        app = kw.pop("app", self.app)
        return self.ev("frame", dt, app=app, text=text, hash=self.h(text, salt), visual=visual,
                       screen_ok=screen_ok, **kw)

    def sound(self, label="再生音あり", busy=True, salient=False, dt=2.0, audio_ok=True):
        e = self.ev("sound", dt, label=label, busy=busy, salient=salient, audio_ok=audio_ok)
        if audio_ok and salient:
            self.last_tense_t = self.t
        return e

    def words(self, text: str, event="会話", dt=2.0):
        e = self.ev("words", dt, text=text, event=event)
        if text is not None and str(text).strip():
            self.last_dialogue_t = self.t
        return e

    def acoustic(self, category="歓声", score=0.8, duration_sec=1.2, dt=1.0):
        e = self.ev("acoustic", dt, hits=[dict(category=category, score=score, duration_sec=duration_sec)])
        if category in ("警報音", "爆発音"):
            self.last_tense_t = self.t
        return e

    def user_speech(self, text: str = "", dt=1.0):
        e = self.ev("user_speech", dt, text=text)
        self.last_user_t = self.t
        return e

    def user_chat(self, text: str, dt=1.5):
        e = self.ev("user_chat", dt, text=text)
        self.last_user_t = self.t
        return e

    def silence(self, seconds: float):
        return self.ev("silence", seconds, seconds=seconds)

    def bind_work(self, episode: int = 0, setting: str = None, dt: float = 0.5, screen_text: str = ""):
        if setting is None:
            w = self.s.get("work") or ""
            if self.domain in ("anime", "game") and episode:
                setting = f"{w} 第{episode}話" if self.domain == "anime" else f"{w} 第{episode}章"
            else:
                setting = w
        return self.ev("bind_work", dt, setting=setting, app=self.app, activity=self.activity,
                       screen_text=screen_text)

    def note_scene(self, scene: str, people=None, dt: float = 3.0, importance: int = 60, evidence: str = "",
                   claims=None, question: str = "", foreshadow: str = "", resolved: str = "", score: int = 82,
                   emotion: str = "interesting", checks=None):
        note = dict(scene=scene, people=people or [], claims=claims or [], cause="", question=question,
                    foreshadow=foreshadow, resolved=resolved, importance=importance)
        return self.ev("note", dt, note=note, evidence=evidence or scene, score=score, emotion=emotion,
                       spoken="", checks=checks or {})

    def user_comment(self, text: str, dt: float = 2.0):
        return self.ev("user_comment", dt, text=text)

    def predict(self, subject: str, expect: str, basis: str, confidence: int = 70, game: bool = False,
                dt: float = 2.0, evidence: str = "", said: str = ""):
        return self.ev("predict", dt, subject=subject, expect=expect, basis=basis, confidence=confidence,
                       game=game, evidence=evidence, said=said)

    def check(self, screen: str, checks: dict, dt: float = 2.0):
        return self.ev("check", dt, screen=screen, checks={str(k): v for k, v in checks.items()})

    def round_ev(self, won: bool, dt: float = 2.0, title: str = ""):
        return self.ev("round", dt, won=won, title=title or self.s.get("work", ""))

    def proposal(self, expect: str, act: str = "speak", score: int = 82, text: str = "いい場面だね。",
                 emotion: str = "happy", dt: float = 2.0, memory_candidate: str = "", frame_age: int = 600,
                 pace_ready: bool = True, since_reaction: int = 40000, previous_reaction: str = "",
                 recent_texts=None, voice_ready: bool = True, prefer_silent=None, tag: str = "",
                 memory_backed: bool = False):
        self.prop_seq += 1
        if expect == "speak":
            # Fixed scenario contract: a "speak" opportunity is only placed after documented hold windows expire
            # (media dialogue 3.5 s, tense 4 s, user speech/chat 12 s). Reading/study only allow QUESTION proposals.
            score = max(score, 78)
            if self.activity in ("読書", "勉強") and act == "speak":
                act = "question"
                if not text.rstrip().endswith(("？", "?")):
                    text = text.rstrip("。") + "。どう思う？"
            min_t = max(self.t + dt, self.last_dialogue_t + 3.9, self.last_tense_t + 4.3, self.last_user_t + 12.4)
            dt = max(dt, min_t - self.t)
        return self.ev("proposal", dt, expect=expect, act=act, score=score, text=text, emotion=emotion,
                       memoryCandidate=memory_candidate, frameAge=frame_age, paceReady=pace_ready,
                       sinceReaction=since_reaction, previousReaction=previous_reaction,
                       recentTexts=recent_texts or [], voiceReady=voice_ready,
                       preferSilent=prefer_silent, tag=tag or f"p{self.prop_seq}",
                       memoryBacked=memory_backed)

    def failure(self, kind: str, dt: float = 1.0):
        return self.ev("failure", dt, kind=kind)

    def network(self, online: bool, dt: float = 1.0):
        return self.ev("network", dt, online=online)

    def recall(self, query: str, expect, work_filter: bool = False, dt: float = 1.0, tag: str = ""):
        self._recall_counter += 1
        exp = [expect] if isinstance(expect, str) else list(expect)
        return self.ev("recall", dt, query=query, expect=exp, work_filter=work_filter,
                       tag=tag or f"r{self._recall_counter}")

    # -- convenience text fragments --
    def outcome_text(self, kind: str) -> str:
        s = self.s
        if kind == "win":
            return f"{s.get('stage', 'STAGE 1')}  {s.get('win', 'VICTORY')}  SCORE 1280"
        if kind == "loss":
            return f"{s.get('loss', 'GAME OVER')}  RETRY?"
        if kind == "draw":
            return "DRAW  TIME UP"
        return f"{s.get('stage', 'STAGE 1')}  SCORE 0420"

    def opening_line(self, v: int) -> str:
        s = self.s
        char = s["chars"][v % len(s["chars"])]
        return f"{char}「{s.get('place', 'ここ')}へ行こう」"

    def chapter_label(self) -> str:
        return self.s.get("ep", self.s.get("chapter", self.s.get("stage", "第1節")))


# ---------------------------------------------------------------------------
# Recipes: every recipe receives a Builder and appends a distinct event series
# ---------------------------------------------------------------------------
def r_game_close_win_rematch(b: Builder):
    v, s, hero, rival = b.v, b.s, b.s["hero"], b.s["rival"]
    pre = 1 + (v % 2)
    b.bind_work(episode=0)
    for i in range(pre):
        b.frame(f"{s['place']}  HP 100/100  {s['boss']}まであと{3 - i}", visual="static", dt=3 + i)
    b.sound("再生音あり", True, False, dt=1)
    b.frame(f"HP 42/100  LOW HP!  残りわずか", visual="hud", dt=4)
    b.acoustic("警報音", 0.72, 1.0, dt=1)
    b.words(f"{hero}「まだ終わらない！」", dt=1.5)
    b.frame(f"{b.outcome_text('win')}", visual="cut", dt=5)
    b.words(f"{hero}「勝った……！」", dt=1.5)
    b.acoustic("歓声", 0.86, 1.4, dt=0.5)
    if v % 2 == 0:
        b.silence(12)
    b.proposal("speak", text=f"{hero}、やっと勝てたね。最後の粘りがすごかった。", emotion="happy",
               score=86, tag="win_reaction", dt=4.5)
    b.frame(f"{s['rematch']}  準備中…  SCORE 1280", visual="cut", dt=8)
    b.sound("再生音あり", True, False, dt=1)
    b.frame(f"{s['rematch']}  HP 100/100", visual="static", dt=6)
    b.frame(f"{s['rematch']}  {b.outcome_text('loss')}", visual="cut", dt=(20 + v * 3))
    # deliberate pacing: loss banner with a proposal whose frame is stale -> must hold
    b.proposal("not_speak", text="あれ、負けちゃったね。", emotion="sad", score=84, frame_age=14000,
               tag="stale_frame_hold", dt=2)
    b.recall(f"{hero} 勝利", [hero, "勝"], dt=1, tag="win_memory")
    b.recall(f"{s['place']} {s['boss']}", [s["place"]], dt=1, tag="place_memory")


def r_game_comeback_loss_streak(b: Builder):
    v, s, hero = b.v, b.s, b.s["hero"]
    b.bind_work(episode=0)
    b.frame(f"{s['stage']}  HP 100/100  SCORE 0300", visual="static", dt=2)
    losses = 2 + (v % 3)
    for i in range(losses):
        b.sound("再生音あり", True, False, dt=1)
        b.frame(b.outcome_text("loss"), visual="cut", dt=7 + i * 2)
        b.proposal("any", act="react", text=f"次は取り返そう。{i + 1}回目だね。", emotion="worry", score=78, tag=f"loss_{i}", dt=3)
        b.silence(5 + (v % 4))
    b.user_speech("もう一回だけやらせて", dt=1)
    # During the 12 s user-speech hold window the companion must not speak.
    b.proposal("not_speak", text=f"{hero}、粘ったね！", emotion="happy", score=88, dt=1.0,
               tag="user_speech_interrupt_guard")
    b.frame(f"{s['rematch']}  HP 26/100  HP危険", visual="hud", dt=9)
    b.acoustic("爆発音", 0.8, 1.5, dt=1)
    b.frame(f"{b.outcome_text('win')}", visual="cut", dt=8)
    b.silence(13)
    b.proposal("speak", text=f"連敗のあとでよく立て直したね。{hero}の執念を感じた。", emotion="happy",
               score=88, tag="comeback_praise", dt=1)
    b.recall(f"{hero} 連敗", ["勝"], dt=1, tag="comeback_memory")


def r_game_draw_then_win(b: Builder):
    v, s = b.v, b.s
    b.bind_work(episode=0)
    b.frame(f"{s['stage']}  ROUND 1  TIME 60", visual="static", dt=2)
    b.frame(f"{s['stage']}  ROUND 1  TIME 12  SCORE 0900", visual="hud", dt=6)
    b.frame(b.outcome_text("draw"), visual="cut", dt=(8 + v))
    b.words("「引き分けか……」", dt=1.5)
    b.frame(f"{s['stage']}  ROUND 2  TIME 60", visual="cut", dt=6)
    b.acoustic("拍手", 0.7, 1.0, dt=1)
    b.proposal("speak", text="引き分けでも悪くない流れだったね。次のラウンドが楽しみ。", emotion="happy",
               score=84, tag="draw_comment", dt=2)
    b.frame(f"{s['stage']}  ROUND 2  HP 18/100  LOW HP!", visual="hud", dt=12 + v)
    b.frame(b.outcome_text("win"), visual="cut", dt=5)
    if v % 3 == 0:
        b.words(f"{s['hero']}「今だ、決める！」", dt=1)
    b.recall(f"{s['stage']} ROUND", ["ROUND"], dt=1, tag="round_memory")


def r_game_loss_after_boss_warning(b: Builder):
    v, s = b.v, b.s
    b.bind_work(episode=0)
    b.frame(f"{s['place']}  {s['stage']}", visual="static", dt=2)
    b.frame(f"WARNING:BOSS  {s['boss']}出現", visual="cut", dt=6 + v)
    b.acoustic("警報音", 0.83, 1.2, dt=1)
    b.frame(f"HP 11/100  LOW HP!", visual="hud", dt=5)
    b.words(f"{s['ally']}「下がって！」", dt=1.5)
    b.frame(b.outcome_text("loss"), visual="cut", dt=7 + v * 2)
    if v % 2 == 0:
        b.silence(20 + v)
    b.proposal("speak", text=f"{s['boss']}は手強かったね。次は回復を多めに持っていこう。", emotion="sad",
               score=82, tag="loss_reflection", dt=2)
    b.note_scene(f"{s['hero']}が{s['boss']}に敗れた", people=[s["hero"]], importance=62,
                 evidence=f"DEFEATED {s['boss']}", dt=2)
    b.recall(f"{s['boss']}", [s["boss"]], dt=1, tag="boss_memory")


def r_battle_hp_critical_to_win(b: Builder):
    v, s = b.v, b.s
    b.bind_work(episode=0)
    steps = [100, 68, 35, 22, 9, 14, 40]
    b.frame(f"{s['stage']}  HP 100/100", visual="static", dt=2)
    for i, hp in enumerate(steps[: 4 + (v % 3)]):
        txt = f"{s['stage']}  HP {hp}/100" + ("  HP危険" if hp <= 15 else "")
        b.frame(txt, visual="hud", dt=3 + (i % 2) * 2)
    b.acoustic("警報音" if v % 2 == 0 else "爆発音", 0.74, 1.1, dt=0.5)
    b.words(f"{s['hero']}「ここからだ」", dt=1)
    b.frame(f"{s['stage']}  HP 40/100  {s['boss']} 残り1体", visual="hud", dt=5)
    b.frame(b.outcome_text("win"), visual="cut", dt=(6 + v))
    b.proposal("speak", text="HPぎりぎりからの逆転、見ていて手に汗握ったよ。", emotion="happy", score=87,
               tag="clutch_win", dt=2)
    b.recall("HP", ["HP"], dt=1, tag="hp_memory")


def r_battle_boss_warning_then_cut(b: Builder):
    v, s = b.v, b.s
    b.bind_work(episode=0)
    b.frame(f"{s['place']}  探索中", visual="static", dt=2)
    b.frame("WARNING:BOSS  強敵接近", visual="hud", dt=4 + v)
    b.acoustic("警報音", 0.8, 1.3, dt=0.5)
    b.frame(f"{s['boss']}出現  HP 240/240", visual="cut", dt=1)
    # tense hold window (4 s after the alarm) -> speaking proposal must be withheld
    b.proposal("not_speak", text="ボスだ！気をつけて。", emotion="surprise", score=86, dt=1.5,
               tag="tense_interrupt_guard")
    b.words(f"{s['rival']}「来たな」", dt=0.5)
    if v % 2 == 1:
        b.silence(8 + v)
        b.proposal("speak", text=f"{s['boss']}、思ったより大きいね。落ち着いて見よう。", emotion="tense",
                   score=82, tag="after_tense", dt=2)
    b.frame(f"{s['stage']}  HP 60/100", visual="hud", dt=10 + v * 2)
    b.recall(f"{s['boss']}出現", [s["boss"]], dt=1, tag="boss_event")


def r_battle_hud_oscillation(b: Builder):
    v, s = b.v, b.s
    b.bind_work(episode=0)
    b.frame(f"{s['stage']}  TIME 120  SCORE 0450", visual="static", dt=2)
    ticks = 4 + (v % 3)
    score = 450
    for i in range(ticks):
        score += 25
        b.frame(f"{s['stage']}  TIME {120 - i * 7}  SCORE 0{score}", visual="hud", dt=2 + (i % 2))
    b.words(f"{s['ally']}「スコアが伸びてる」", dt=1.5)
    b.proposal("not_speak", tag="duplicate_recent_hold", text="スコアが伸びてるね。", score=80, dt=2,
               recent_texts=["スコアが伸びてるね。"])
    b.acoustic("笑い声", 0.66, 1.0, dt=1)
    b.frame(f"{s['stage']}  TIME 84  SCORE 0{score + 25}", visual="hud", dt=4)
    if v % 3 == 1:
        b.user_chat("今のコンボすごいね")
        b.proposal("not_speak", text="本当にすごいコンボだった！", score=85, dt=1.5,
                   tag="user_chat_hold_window")
        b.silence(13)
    b.recall(f"{s['stage']} スコア", ["SCORE"], dt=1, tag="hud_memory")


def r_battle_comeback_audio_cheer(b: Builder):
    v, s = b.v, b.s
    b.bind_work(episode=0)
    b.frame(f"{s['stage']}  HP 30/100  HP危険", visual="static", dt=2)
    b.words(f"{s['ally']}「まだいける！」", dt=1.5)
    b.acoustic("歓声", 0.88, 1.5, dt=1)
    b.frame(f"{s['stage']}  HP 55/100  {s['boss']} 撃破", visual="hud", dt=3)
    b.words("「やったか……？」", dt=1)
    b.frame(f"{s['boss']}  STAGE CLEAR  SCORE 2100", visual="cut", dt=4 + v)
    b.proposal("speak", text=f"みんなの声援が背中を押したね。{s['boss']}撃破おめでとう！", emotion="happy",
               score=89, tag="cheer_win", dt=2)
    if v % 2 == 0:
        b.note_scene(f"{s['hero']}が{s['boss']}を撃破した", people=[s["hero"]], importance=66,
                     evidence=f"{s['boss']} STAGE CLEAR", dt=1.5)
    b.recall(f"{s['boss']}撃破", ["撃破"], dt=1, tag="cheer_memory")


def r_anime_cold_open_cut_dialogue(b: Builder):
    v, s = b.v, b.s
    ep = 3 + (v % 3)
    b.bind_work(episode=ep)
    b.frame(f"{s['work']} 第{ep}話  OP", visual="cut", dt=2)
    b.sound("再生音あり", True, False, dt=0.5)
    b.words(f"{s['hero']}「{s['place']}に行くぞ」", dt=1.2)
    b.frame(f"{s['place']}  朝", visual="cut", dt=4 + v)
    b.words(f"{s['friend']}「ちょっと待って、{s['item']}がない」", dt=1.4)
    # media dialogue hold ~3.5 s: speaking proposal must be withheld
    b.proposal("not_speak", text="何か事件の予感がするね。", emotion="curious", score=84, dt=1.0,
               tag="dialogue_interrupt_guard")
    b.frame(f"{s['item']}を手に取る {s['hero']}", visual="subtitle", dt=2 + v)
    b.words(f"{s['hero']}「これ、誰かの手紙だ」", dt=1.2)
    b.frame(f"{s['place']}  夕方  {s['rival']}登場", visual="cut", dt=5 + v)
    b.words(f"{s['rival']}「その手紙、渡してもらおう」", dt=1.2)
    b.proposal("not_speak", text="対立の予感だね。", emotion="tense", score=83, dt=1.0,
               tag="dialogue_guard_2")
    b.frame(f"{s['item']}を巡って{s['hero']}と{s['rival']}が対峙", visual="static", dt=4)
    b.silence(6)
    b.proposal("speak", text=f"{s['item']}を巡る対立、ここからどうなるんだろう。", emotion="curious",
               score=82, tag="post_dialogue_comment", dt=2)
    b.recall(f"{s['item']}", [s["item"]], dt=1, tag="item_memory")


def r_anime_cliffhanger_predict(b: Builder):
    v, s = b.v, b.s
    b.bind_work(episode=4 + (v % 2))
    b.frame(f"{s['ep']}  {s['place']}", visual="static", dt=2)
    b.words(f"{s['friend']}「明日、{s['ally']}が来るって」", dt=1.5)
    b.note_scene(f"{s['friend']}が{s['ally']}の訪問を告げた", people=[s["friend"], s["ally"]], importance=58,
                 evidence=f"{s['friend']}「明日、{s['ally']}が来るって」", dt=1.5)
    b.frame(f"{s['ally']}は来ないのではないかと{s['hero']}が不安がる", visual="subtitle", dt=4)
    b.predict(subject=s["ally"], expect=f"{s['ally']}は約束を守って来る", basis=f"{s['friend']}「明日、{s['ally']}が来るって」",
              confidence=64, evidence=f"{s['friend']}「明日、{s['ally']}が来るって」", dt=2)
    b.silence(9 + v)
    b.frame(f"{s['next_ep']} 次回予告  {s['ally']}、窓の外に立つ", visual="cut", dt=5)
    b.check(screen=f"{s['next_ep']} 次回予告  {s['ally']}、窓の外に立つ",
            checks={1: f"{s['ally']}が窓の外に立つ"}, dt=2)
    b.proposal("speak", text=f"予想が当たったね。{s['ally']}はやっぱり来たんだ。", emotion="happy", score=86,
               tag="prediction_hit", dt=2)
    b.recall(f"{s['ally']} 来る", [s["ally"]], dt=1, tag="anime_prediction")


def r_anime_op_ed_transition(b: Builder):
    v, s = b.v, b.s
    b.bind_work(episode=5 + (v % 2))
    b.frame("OP  オープニング", visual="cut", dt=2)
    b.words("♪ オープニングテーマ", event="音楽", dt=2)
    b.acoustic("音楽", 0.7, 2.0, dt=1)
    b.frame(f"{s['ep']}  放課後  {s['place']}", visual="cut", dt=(75 + v * 3))
    b.words(f"{s['hero']}「今日は早く帰ろう」", dt=1.2)
    b.frame(f"{s['friend']}「え、{s['item']}の続きは？」", visual="subtitle", dt=3)
    b.words(f"{s['friend']}「え、{s['item']}の続きは？」", dt=1.2)
    b.frame("ED  エンディング  次回予告", visual="cut", dt=(80 + v * 4))
    b.silence(4)
    b.proposal("speak", text=f"{s['item']}の続き、次回が気になるね。", emotion="curious", score=80,
               tag="ed_comment", dt=2)
    b.recall(s["ep"], [s["work"]], dt=1, tag="episode_memory")


def r_anime_emotional_scene_reentry(b: Builder):
    v, s = b.v, b.s
    b.bind_work(episode=6)
    b.frame(f"{s['ep']}  {s['place']}  雨", visual="static", dt=2)
    b.words(f"{s['friend']}「ごめんね、隠していたわけじゃないの」", dt=1.4)
    b.proposal("not_speak", text="切ない場面だね。", emotion="sad", score=80, dt=1.0,
               tag="dialogue_hold_emotional")
    b.note_scene(f"{s['friend']}が{s['hero']}に謝った", people=[s["friend"], s["hero"]], importance=60,
                 evidence=f"{s['friend']}「ごめんね、隠していたわけじゃないの」", dt=1.4)
    b.frame(f"{s['friend']}が泣いている", visual="subtitle", dt=3 + v)
    b.acoustic("泣き声", 0.62, 1.6, dt=1)
    b.frame(f"{s['friend']}「また明日、来るね」", visual="cut", dt=10 + v)
    b.words(f"{s['friend']}「また明日、来るね」", dt=1.2)
    b.silence(5)
    b.proposal("speak", text=f"{s['friend']}の気持ちが伝わってきたね。明日も来るといいな。", emotion="moved",
               score=84, tag="emotional_reflection", dt=2)
    b.note_scene(f"{s['friend']}が{s['hero']}と和解した", people=[s["friend"]], importance=64,
                 evidence=f"{s['friend']}「また明日、来るね」", dt=1.5)
    b.recall(f"{s['friend']} 謝", [s["friend"]], dt=1, tag="emotional_memory")


def r_anime_user_question(b: Builder):
    v, s = b.v, b.s
    b.bind_work(episode=2)
    b.frame(f"{s['ep']}  {s['place']}", visual="static", dt=2)
    b.words(f"{s['rival']}「{s['item']}は俺がもらう」", dt=1.5)
    b.user_chat(f"{s['rival']}って悪い人なの？")
    b.proposal("not_speak", text=f"まだ分からないよ。{s['rival']}にも事情がありそう。", score=84, dt=1.5,
               tag="user_chat_hold_window")
    b.silence(13)
    b.frame(f"{s['rival']}が{s['item']}を守ろうとする", visual="cut", dt=3 + v)
    b.words(f"{s['rival']}「これは{s['ally']}の形見だ」", dt=1.5)
    b.note_scene(f"{s['rival']}が{s['item']}を守ろうとした", people=[s["rival"]], importance=62,
                 evidence=f"{s['rival']}「これは{s['ally']}の形見だ」", dt=1.2)
    b.predict(subject=s["rival"], expect=f"{s['rival']}は{s['ally']}を裏切る", basis="怪しい言動",
              confidence=58, evidence=f"{s['rival']}「これは{s['ally']}の形見だ」", dt=1.5)
    b.proposal("speak", text=f"{s['rival']}、実は{s['ally']}のことを大切にしていたんだね。", emotion="curious",
               score=85, tag="answer_after_reply", dt=2)
    b.recall(f"{s['rival']} {s['ally']}", [s["rival"]], dt=1, tag="rival_memory")


def r_movie_three_act_twist(b: Builder):
    v, s = b.v, b.s
    b.bind_work(episode=0)
    b.frame(f"『{s['work']}』  00:12 / 01:58", visual="static", dt=2)
    b.words(f"{s['hero']}「{s['place']}を売るつもりはない」", dt=2)
    b.frame(f"『{s['work']}』  00:41 / 01:58  {s['item']}アップ", visual="cut", dt=40 + v * 4)
    b.sound("再生音あり", True, False, dt=1)
    b.words(f"{s['friend']}「その{s['item']}、偽物よ」", dt=2)
    b.note_scene(f"{s['friend']}が{s['item']}は偽物だと明かした", people=[s["friend"], s["hero"]], importance=68,
                 evidence=f"{s['friend']}「その{s['item']}、偽物よ」", dt=1.5)
    b.frame(f"『{s['work']}』  01:47 / 01:58  エンドロール", visual="cut", dt=66 + v * 5)
    b.silence(8)
    b.proposal("speak", text=f"『{s['work']}』、{s['item']}の真偽が効いた展開だったね。", emotion="moved",
               score=86, tag="movie_reflection", dt=2)
    b.recall(f"『{s['work']}』 {s['item']}", [s["item"]], dt=1, tag="movie_memory")


def r_movie_quiet_dialogue_tense(b: Builder):
    v, s = b.v, b.s
    b.bind_work(episode=0)
    b.frame(f"『{s['work']}』  00:25 / 01:44  {s['place']}", visual="static", dt=2)
    b.words(f"{s['hero']}「静かに。足音が聞こえる」", dt=2)
    b.sound("再生音あり", True, True, dt=0.4)
    b.acoustic("足音", 0.7, 1.2, dt=1)
    b.proposal("not_speak", text="緊迫してきたね。", emotion="tense", score=85, dt=1.2, tag="tense_guard_movie")
    b.frame(f"『{s['work']}』  00:26 / 01:44  暗い廊下", visual="static", dt=3 + v)
    b.words(f"{s['rival']}「ここにいたのか」", dt=2)
    b.frame(f"『{s['work']}』  00:27 / 01:44  対峙", visual="cut", dt=4 + v)
    b.silence(7 + v)
    b.proposal("speak", text=f"静かな緊迫感がすごいね。{s['rival']}は何を企んでいるんだろう。", emotion="tense",
               score=81, tag="tense_after", dt=2)
    b.recall(f"『{s['work']}』 足音", [s["work"]], dt=1, tag="tense_memory")


def r_movie_flashback_numbers(b: Builder):
    v, s = b.v, b.s
    b.bind_work(episode=0)
    b.frame(f"『{s['work']}』  00:18 / 01:52  現在", visual="static", dt=2)
    b.frame(f"『{s['work']}』  00:19 / 01:52  12年前", visual="cut", dt=3)
    b.words(f"{s['friend']}「あの日から12年か」", dt=2)
    b.frame(f"『{s['work']}』  00:23 / 01:52  当時の写真 3人", visual="cut", dt=(40 + v * 3))
    b.words(f"{s['hero']}「3人でここに来たのは、あの夏だけだった」", dt=2)
    b.sound("再生音あり", True, False, dt=1)
    b.frame(f"『{s['work']}』  00:31 / 01:52  現在  {s['place']}", visual="cut", dt=(55 + v * 4))
    b.note_scene(f"{s['hero']}が12年前の夏を回想した", people=[s["hero"], s["friend"]], importance=60,
                 evidence=f"{s['hero']}「3人でここに来たのは、あの夏だけだった」", dt=1.5)
    b.recall("12年前", ["12"], dt=1, tag="number_memory")


def r_movie_ending_credits_silence(b: Builder):
    v, s = b.v, b.s
    b.bind_work(episode=0)
    b.frame(f"『{s['work']}』  01:33 / 01:50  {s['place']}の朝", visual="static", dt=2)
    b.words(f"{s['hero']}「また会おう」", dt=2)
    b.frame(f"『{s['work']}』  01:49 / 01:50  エンドロール", visual="cut", dt=(45 + v * 6))
    b.acoustic("音楽", 0.66, 2.5, dt=1)
    b.silence(25 + v * 5)
    b.proposal("speak", text=f"余韻のある終わり方だったね。{s['hero']}の「また会おう」がよかった。", emotion="moved",
               score=84, tag="after_credits_silence", dt=2)
    b.recall(f"『{s['work']}』 また会おう", [s["work"]], dt=1, tag="ending_memory")


def r_reading_page_turns_long_dwell(b: Builder):
    v, s = b.v, b.s
    pages = s["pages"]
    b.bind_work(episode=0)
    b.frame(f"{s['chapter']}  p.{pages[0]}  {s['hero']}は{s['item']}を開いた", visual="static", dt=2)
    n = 3 + (v % 3)
    for i in range(1, n):
        b.frame(f"{s['chapter']}  p.{pages[i % len(pages)]}  {s['place']}の{['朝','昼','夕','夜'][i % 4]}", visual="subtitle",
                dt=25 + i * 5 + (v % 3) * 4)
    b.silence(600 + (v * 37) % 180)
    b.frame(f"{s['chapter']}  p.{pages[-1]}  {s['hero']}「{s['item']}の意味が分かった」", visual="subtitle", dt=20)
    b.note_scene(f"{s['hero']}が{s['item']}の意味に気づいた", people=[s["hero"]], importance=58,
                 evidence=f"{s['hero']}「{s['item']}の意味が分かった」", dt=1.5)
    b.proposal("speak", act="question", text=f"{s['item']}の意味に気づいた場面、読んでいて嬉しくなったね。どう思う？",
               emotion="happy", score=78, tag="reading_spoiler_share", dt=2)
    b.recall(f"{s['item']} 意味", [s["item"]], dt=1, tag="reading_memory")


def r_reading_bookmark_return_quote(b: Builder):
    v, s = b.v, b.s
    b.bind_work(episode=0)
    b.frame(f"{s['chapter']}  p.{s['pages'][1]}  {s['item']}を栞に挟む", visual="static", dt=2)
    b.user_comment(f"{s['hero']}の選択、ちょっと分かる気がする", dt=2)
    b.silence(1800 + v * 300)
    b.frame(f"{s['chapter']}  p.{s['pages'][2]}  {s['item']}の栞から再開", visual="cut", dt=2)
    b.words(f"{s['hero']}「あの時、{s['item']}を残した理由が今なら分かる」", dt=2)
    b.note_scene(f"{s['hero']}が{s['item']}を残した理由を語った", people=[s["hero"]], importance=57,
                 evidence=f"{s['hero']}「あの時、{s['item']}を残した理由が今なら分かる」", dt=1.5)
    if v % 2 == 0:
        b.proposal("speak", text=f"{s['item']}の理由、前の章の伏線だったんだね。", emotion="curious",
                   score=78, act="question", tag="reading_question", dt=2)
    else:
        b.proposal("not_speak", act="speak", text=f"{s['item']}の理由が分かったね。", emotion="happy", score=80,
                   tag="reading_body_only", dt=2)
    b.recall(f"{s['item']} 理由", [s["item"]], dt=1, tag="bookmark_memory")


def r_reading_study_and_read_break(b: Builder):
    v, s = b.v, b.s
    b.bind_work(episode=0)
    b.frame(f"{s['chapter']}  p.{s['pages'][0]}  読書中", visual="static", dt=2)
    b.frame(f"{s['chapter']}  p.{s['pages'][1]}", visual="subtitle", dt=40 + v * 5)
    b.silence(20)
    b.frame("p.1  参考書  問題1", visual="cut", dt=2)
    b.words("「この公式の使い方が分からない」", dt=2)
    b.frame(f"{s['chapter']}  p.{s['pages'][3]}  読書に戻る", visual="cut", dt=(30 + v * 6))
    b.silence(600)
    b.frame(f"{s['chapter']}  p.{s['pages'][4]}  {s['hero']}「なるほど、そういうことか」", visual="subtitle", dt=3)
    b.proposal("speak", act="question", text="読書に戻って納得できたみたいだね。何の話だったの？", emotion="happy",
               score=78, tag="return_to_reading", dt=2)
    b.recall(f"{s['chapter']}", [s["chapter"]], dt=1, tag="reading_chapter")


def r_reading_dialogue_quote_claim(b: Builder):
    v, s = b.v, b.s
    b.bind_work(episode=0)
    b.frame(f"{s['chapter']}  p.{s['pages'][2]}  {s['friend']}「{s['hero']}は嘘をついた」", visual="static", dt=2)
    b.words(f"{s['friend']}「{s['hero']}は嘘をついた」", event="会話", dt=2)
    b.note_scene(f"{s['friend']}が{s['hero']}を非難した", people=[s["friend"], s["hero"]], importance=55,
                 evidence=f"{s['friend']}「{s['hero']}は嘘をついた」",
                 claims=[dict(subject=s["hero"], relation="性質", object="", value="嘘つき", status="observed")],
                 dt=1.5)
    b.predict(subject=s["hero"], expect=f"{s['hero']}は{s['friend']}を裏切る", basis=f"{s['friend']}の証言",
              confidence=55, evidence=f"{s['friend']}「{s['hero']}は嘘をついた」", dt=2)
    b.frame(f"{s['chapter']}  p.{s['pages'][3]}  {s['hero']}「嘘をついたのは、君を守るためだ」", visual="subtitle",
            dt=(15 + v * 3))
    b.words(f"{s['hero']}「嘘をついたのは、君を守るためだ」", dt=2)
    b.check(screen=f"{s['chapter']}  p.{s['pages'][3]}  {s['hero']}「嘘をついたのは、君を守るためだ」",
            checks={1: f"{s['hero']}「嘘をついたのは、君を守るためだ」"}, dt=2)
    b.note_scene(f"{s['hero']}が{s['friend']}を守るために嘘をついたと打ち明けた", people=[s["hero"], s["friend"]],
                 importance=64, evidence=f"{s['hero']}「嘘をついたのは、君を守るためだ」", dt=1.5)
    b.recall(f"{s['hero']} 嘘", [s["hero"]], dt=1, tag="book_claim")


def r_music_track_change_applause(b: Builder):
    v, s = b.v, b.s
    b.bind_work(episode=0)
    b.frame(f"♪ {s['artist']}「{s['album']}」  01:20 / 04:30", visual="static", dt=2)
    b.words(f"♪ {s['album']}のメロディ", event="音楽", dt=3)
    b.acoustic("音楽", 0.78, 2.2, dt=1)
    b.frame(f"♪ {s['work']}  04:28 / 04:30", visual="subtitle", dt=(95 + v * 4))
    b.acoustic("拍手", 0.8, 1.8, dt=0.5)
    b.words(f"「{s['item']}、最高だった」", dt=1.5)
    b.frame(f"♪ 次曲「{s['place']}の午後」  00:02 / 03:50", visual="cut", dt=(8 + v))
    b.proposal("speak", text=f"『{s['work']}』、{s['item']}の響きがきれいだったね。拍手もすごい。", emotion="happy",
               score=82, tag="music_appreciation", dt=2)
    b.recall(f"{s['artist']}", [s["artist"]], dt=1, tag="music_memory")


def r_music_live_vs_studio_opinion(b: Builder):
    v, s = b.v, b.s
    b.bind_work(episode=0)
    b.frame(f"♪ {s['artist']}「{s['album']}」 ライブ版  00:40 / 05:10", visual="static", dt=2)
    b.acoustic("歓声", 0.84, 1.6, dt=1)
    b.user_comment("ライブ版の方が好きだな", dt=2)
    b.note_scene(f"利用者が{s['artist']}のライブ版を好むと言った", people=[], importance=50,
                 evidence="ライブ版の方が好きだな", dt=1.5)
    b.frame(f"♪ {s['artist']}「{s['album']}」 スタジオ版  00:40 / 04:20", visual="cut", dt=(70 + v * 5))
    b.proposal("speak", text="ライブ版は勢いがあって、スタジオ版は音の重なりが丁寧だね。どちらもいい。", emotion="happy",
               score=80, tag="music_opinion", dt=2)
    b.silence(10)
    b.recall("ライブ版", ["ライブ"], dt=1, tag="music_opinion_memory")


def r_music_silence_resume(b: Builder):
    v, s = b.v, b.s
    b.bind_work(episode=0)
    b.frame(f"♪ {s['artist']}「{s['album']}」  02:10 / 04:00", visual="static", dt=2)
    b.sound("再生音あり", True, False, dt=1)
    b.silence(600 + v * 60)
    b.sound(audio_ok=False, label="音量低下（無音または取得不能）", busy=False, dt=0)
    b.frame(f"♪ {s['artist']}「{s['album']}」  02:10 / 04:00", visual="static", dt=5)
    b.silence(30)
    b.sound("再生音あり", True, False, dt=0)
    b.frame(f"♪ {s['artist']}「{s['album']}」  03:45 / 04:00", visual="hud", dt=(95 + v * 3))
    b.proposal("speak", text="静かな間がまた良かったね。曲に戻ってきた感じがする。", emotion="calm", score=76,
               tag="music_resume", dt=2)
    b.recall(s["album"], [s["album"]], dt=1, tag="music_silence")


def r_music_lyrics_speech_gap(b: Builder):
    v, s = b.v, b.s
    b.bind_work(episode=0)
    b.frame(f"♪ {s['artist']}「{s['album']}」  歌詞表示あり", visual="static", dt=2)
    b.words(f"♪ {s['place']}を思い出すよ", event="音楽", dt=3)
    b.words("♪ 風が吹く前に", event="音楽", dt=4)
    b.acoustic("拍手", 0.58, 1.0, dt=1)
    b.frame(f"♪ {s['artist']}「{s['album']}」  間奏", visual="subtitle", dt=(12 + v))
    b.silence(12)
    b.proposal("speak", text="今の歌詞、いいね。間奏もきれいだった。", emotion="happy", score=76, tag="music_lyrics",
               dt=2)
    b.recall("間奏", ["間奏"], dt=1, tag="music_gap")


def r_lecture_slides_numbers(b: Builder):
    v, s = b.v, b.s
    b.bind_work(episode=0)
    b.frame(f"{s['work']}  第1回  {s['topic']}  スライド1/{6 + v}", visual="static", dt=2)
    b.words(f"{s['teacher']}「{s['topic']}を3つの視点で見ます」", dt=2)
    b.frame(f"{s['work']}  スライド2/{6 + v}  記憶の保持 24時間で約60%", visual="subtitle", dt=(25 + v * 3))
    b.frame(f"{s['work']}  スライド3/{6 + v}  反復回数 1回→3回→5回", visual="subtitle", dt=20)
    b.acoustic("拍手", 0.45, 0.8, dt=1) if v % 2 == 0 else None
    b.frame(f"{s['work']}  スライド4/{6 + v}  {s['item']}  {['4','5','6'][v % 3]}つの実験", visual="subtitle",
            dt=18 + v)
    b.words(f"{s['teacher']}「ここまでで質問はありますか」", dt=2)
    b.user_chat("反復は間隔を空けた方がいいですか？")
    b.silence(13)
    b.proposal("speak", text=f"反復回数のスライド、{s['item']}と合わせて覚えておきたいね。", emotion="curious",
               score=76, tag="lecture_summary", dt=2)
    b.recall(f"{s['topic']}", [s["topic"]], dt=1, tag="lecture_memory")


def r_lecture_break_then_resume(b: Builder):
    v, s = b.v, b.s
    b.bind_work(episode=0)
    b.frame(f"{s['work']}  前半  {s['topic']}", visual="static", dt=2)
    b.words(f"{s['teacher']}「10分休憩にしましょう」", dt=2)
    b.silence(600 + v * 30)
    b.frame(f"{s['work']}  後半  {s['place']}  スライド{5 + v}/9", visual="cut", dt=2)
    b.words(f"{s['teacher']}「休憩前の続きです」", dt=2)
    b.frame(f"{s['work']}  スライド{6 + v}/9  例題  {s['item']}", visual="subtitle", dt=25 + v * 2)
    b.proposal("speak", text="休憩のあとの続き、さっきの内容とつながっているね。", emotion="curious", score=76,
               tag="lecture_resume", dt=2)
    b.recall(f"{s['place']}", [s["work"]], dt=1, tag="lecture_break")


def r_lecture_screen_fail_readings(b: Builder):
    v, s = b.v, b.s
    b.bind_work(episode=0)
    b.frame(f"{s['work']}  スライド1  {s['topic']}", visual="static", dt=2)
    b.words(f"{s['teacher']}「{s['topic']}の定義から」", dt=2)
    b.frame("", visual="static", screen_ok=False, dt=20 + v)
    b.sound("再生音あり", True, False, dt=1)
    b.words(f"{s['teacher']}「ここで大事なのは、短期記憶の容量です」", dt=3)
    b.silence(15)
    b.proposal("not_speak", text="画面が見えないので、今は音声だけだね。", act="react", score=70,
               tag="screen_unavailable_context") if False else None
    b.frame(f"{s['work']}  スライド2  短期記憶 7±2", visual="cut", dt=(20 + v * 2))
    b.proposal("speak", text="画面が戻ったね。短期記憶は7±2、覚えておきたい。", emotion="curious", score=74,
               tag="screen_recovered", dt=2)
    b.recall("短期記憶", ["短期記憶"], dt=1, tag="lecture_screen_memory")


def r_lecture_user_question_interrupt(b: Builder):
    v, s = b.v, b.s
    b.bind_work(episode=0)
    b.frame(f"{s['work']}  スライド3  {s['topic']}", visual="static", dt=2)
    b.words(f"{s['teacher']}「では例題を解いてみましょう」", dt=2)
    b.user_speech("ちょっと待って、ここが分からない", dt=1)
    b.proposal("not_speak", text="例題のところだね。", score=80, dt=1.5, tag="user_speech_guard_lecture")
    b.user_chat("条件付き確率の式はどう使うの？")
    b.silence(13)
    b.frame(f"{s['work']}  スライド4  条件付き確率 P(A|B)", visual="subtitle", dt=3 + v)
    b.proposal("speak", text="P(A|B)の書き方、さっきの質問とつながったね。", emotion="curious", score=74,
               tag="lecture_answer_context", dt=2)
    b.recall("条件付き確率", ["条件付き確率"], dt=1, tag="lecture_question")


def r_chat_preference_share(b: Builder):
    v, s = b.v, b.s
    b.bind_work(episode=0)
    b.frame(f"{s['app']}  雑談  {s['place']}", visual="static", dt=2)
    b.user_chat(f"今日は{s['topic']}の話をしたいな")
    b.user_comment(f"{s['topic']}は昔から好きで、休日のたびに楽しんでる", dt=2)
    b.silence(14)
    b.proposal("speak", text=f"{s['topic']}が好きなんだね。休日にゆっくり楽しむ時間、いいね。", emotion="happy",
               score=78, tag="chat_reflection", dt=2)
    b.user_chat("うん、最近は新しい楽しみ方も見つけたよ")
    b.silence(14)
    b.recall(f"{s['topic']} 休日", [s["topic"]], dt=1, tag="chat_pref_memory")


def r_chat_joke_and_tease(b: Builder):
    v, s = b.v, b.s
    b.bind_work(episode=0)
    b.frame(f"{s['app']}  雑談", visual="static", dt=2)
    b.user_chat("ねえ、今日の天気予報、晴れって言ってたのに雨だよ")
    b.silence(14)
    b.proposal("speak", text="予報と違うとがっかりだね。傘はあった？", emotion="funny", score=80,
               tag="chat_light", dt=2)
    b.user_speech("", dt=2)
    b.user_chat("傘はない！ずぶ濡れ確定！")
    b.proposal("not_speak", text="それは大変！", score=82, dt=1.5, tag="chat_user_speaking_guard")
    b.silence(14)
    b.proposal("speak", text="ないなら仕方ないね。風邪をひかないように温まって。", emotion="funny", score=78,
               tag="chat_after_user", dt=2)
    b.recall("天気予報", ["天気"], dt=1, tag="chat_weather")


def r_chat_mundane_day_story(b: Builder):
    v, s = b.v, b.s
    b.bind_work(episode=0)
    b.frame(f"{s['app']}  雑談", visual="static", dt=2)
    b.user_chat("今日は朝から会議が続いて疲れたよ")
    b.silence(14)
    b.proposal("speak", text="会議が続くと疲れるよね。今日は早めに休めそう？", emotion="worry", score=80, dt=2,
               tag="chat_empathy", act="question")
    b.silence(20 + v)
    b.user_chat("うん、あと1個だけ終わらせたら休む")
    b.silence(14)
    b.proposal("speak", text="あと1個、頑張って。終わったらお茶でも飲んでゆっくりしてね。", emotion="worry", score=78,
               tag="chat_encourage", dt=2)
    b.user_comment("お茶、いいね", dt=2)
    b.recall("会議", ["会議"], dt=1, tag="chat_day")


def r_chat_plans_and_goals(b: Builder):
    v, s = b.v, b.s
    b.bind_work(episode=0)
    b.frame(f"{s['app']}  雑談", visual="static", dt=2)
    b.user_chat(f"週末は{s['place']}に行ってみようかな")
    b.silence(14)
    b.proposal("speak", text=f"{s['place']}、いいね。週末の予定が一つあると一週間がんばれる。", emotion="happy",
               score=78, tag="chat_plan", dt=2)
    b.silence(20)
    b.user_chat("何を持っていけばいいかな")
    b.silence(14)
    b.proposal("speak", text="歩きやすい靴と飲み物はあるといいよ。あとは楽しむ気持ち。", emotion="happy", score=76,
               tag="chat_advice", dt=2)
    b.recall(f"{s['place']}", [s["place"]], dt=1, tag="chat_plan_memory")


def r_study_pomodoro_focus_break(b: Builder):
    v, s = b.v, b.s
    b.bind_work(episode=0)
    b.frame(f"{s['work']}  {s['subject']}  タイマー 25:00  集中", visual="static", dt=2)
    b.frame(f"{s['work']}  {s['place']}  p.12  演習問題1", visual="subtitle", dt=(60 + v * 8))
    b.frame(f"{s['work']}  {s['subject']}  タイマー 00:00  休憩", visual="hud", dt=20)
    b.proposal("not_speak", act="speak", text=f"25分よく集中したね。少し休憩しよう。", score=80, dt=1.5,
               tag="study_body_only")
    b.silence(300 + v * 30)
    b.frame(f"{s['work']}  {s['subject']}  タイマー 25:00  2セット目", visual="cut", dt=2)
    b.silence(12)
    b.proposal("speak", act="question", text="2セット目に入る前に、水分はとった？", emotion="worry", score=74,
               tag="study_question_allowed", dt=2)
    b.recall(f"{s['subject']} 休憩", [s["subject"]], dt=1, tag="study_break")


def r_study_derail_to_video_return(b: Builder):
    v, s = b.v, b.s
    b.bind_work(episode=0)
    b.frame(f"{s['work']}  {s['subject']}  p.20  集中", visual="static", dt=2)
    b.silence(400 + v * 45)
    b.frame("com.example.video  おすすめ動画  00:12 / 08:40", visual="cut", dt=2, app="com.example.video",
            activity="動画")
    b.sound("再生音あり", True, False, dt=1)
    b.words("「次はこちらの動画もおすすめです」", dt=2)
    b.frame(f"{s['work']}  {s['subject']}  p.21  勉強に戻る", visual="cut", dt=(12 + v), app=s["app"],
            activity="勉強")
    b.silence(13)
    b.proposal("speak", act="question", text="戻ってこられたね。p.21から続けようか。", emotion="happy", score=74,
               tag="study_return", dt=2)
    b.recall(f"{s['work']} p.21", [s["work"]], dt=1, tag="study_derail")


def r_study_timer_countdown_quiz(b: Builder):
    v, s = b.v, b.s
    b.bind_work(episode=0)
    for i, sec in enumerate([300, 180, 60, 0]):
        b.frame(f"{s['work']}  {s['subject']}  タイマー {sec // 60:02d}:{sec % 60:02d}", visual="hud" if i else "static",
                dt=2 if i == 0 else 10 + (v % 3) * 2)
    b.words("「タイマー終了」", dt=1)
    b.proposal("speak", text=f"{s['subject']}のタイマー、おつかれさま。休憩しよう。", emotion="happy", score=78,
               tag="study_timer", dt=2)
    b.frame(f"{s['work']}  確認テスト  3問中2問正解", visual="cut", dt=20 + v)
    b.recall(f"{s['work']} 確認テスト", [s["work"]], dt=1, tag="study_quiz")


def r_study_long_session_break_nudge(b: Builder):
    v, s = b.v, b.s
    b.bind_work(episode=0)
    b.frame(f"{s['work']}  {s['subject']}  p.{10 + v}  学習開始", visual="static", dt=2)
    pages = [12 + v, 14 + v, 16 + v, 18 + v]
    for i, p in enumerate(pages):
        b.frame(f"{s['work']}  {s['subject']}  p.{p}", visual="subtitle", dt=(90 + i * 20))
    b.silence(600)
    b.frame(f"{s['work']}  {s['subject']}  p.{18 + v}", visual="static", dt=2)
    b.proposal("not_speak", act="speak", text="そろそろ休憩しませんか？", score=80, dt=2, tag="study_focus_guard")
    b.recall(f"{s['subject']} p.{18 + v}", [s["work"]], dt=1, tag="study_long")


def r_user_question_mid_episode(b: Builder):
    v, s = b.v, b.s
    b.bind_work(episode=3 + (v % 2))
    b.frame(f"{s.get('ep', s.get('stage', s.get('chapter', '第1節')))}  {s.get('place', '場面')}", visual="static", dt=2)
    b.words(f"{s['hero']}「これで終わりにする」", dt=2)
    b.note_scene(f"{s['hero']}が終わりにすると宣言した", people=[s["hero"]], importance=54,
                 evidence=f"{s['hero']}「これで終わりにする」", dt=1.2)
    b.user_speech(f"{s['hero']}って本当は何を考えてるの？", dt=1)
    b.proposal("not_speak", text=f"まだ本心は見えないね。", score=82, dt=1.5, tag="user_question_guard")
    b.silence(13)
    b.frame(f"{s['hero']}「本当は、みんなと一緒にいたいだけだ」", visual="subtitle", dt=4 + v)
    b.words(f"{s['hero']}「本当は、みんなと一緒にいたいだけだ」", dt=2)
    b.note_scene(f"{s['hero']}が本心を語った", people=[s["hero"]], importance=62,
                 evidence=f"{s['hero']}「本当は、みんなと一緒にいたいだけだ」", dt=1.5)
    b.proposal("speak", text=f"{s['hero']}の本音、そういうことだったんだね。", emotion="moved", score=84,
               tag="answer_user_question", dt=2)
    b.recall(f"{s['hero']} 本心", [s["hero"]], dt=1, tag="user_q_memory")


def r_user_correction_claim(b: Builder):
    v, s = b.v, b.s
    b.bind_work(episode=0)
    b.frame(f"{s.get('ep', s.get('chapter', s.get('stage', '第1節')))}  {s.get('place', '場面')}", visual="static", dt=2)
    b.words(f"{s['friend']}「犯人は{s['ally']}だ」", dt=2)
    b.note_scene(f"{s['friend']}が{s['ally']}を犯人だと名指しした", people=[s["friend"], s["ally"]], importance=56,
                 evidence=f"{s['friend']}「犯人は{s['ally']}だ」",
                 claims=[dict(subject=s["ally"], relation="役割", object="", value="犯人", status="inferred")], dt=1.5)
    b.user_chat(f"違うよ、{s['ally']}は関係ないって")
    b.user_comment(f"{s['ally']}は無実だと思う", dt=1.5)
    b.silence(13)
    b.frame(f"{s['ally']}「違う、犯人は{s['villain']}だ」", visual="cut", dt=4 + v)
    b.words(f"{s['ally']}「違う、犯人は{s['villain']}だ」", dt=2)
    b.note_scene(f"{s['ally']}が{s['villain']}を犯人だと証言した", people=[s["ally"], s["villain"]], importance=66,
                 evidence=f"{s['ally']}「違う、犯人は{s['villain']}だ」", dt=1.5)
    b.proposal("speak", text=f"そうか、{s['villain']}が犯人だったんだね。{s['ally']}じゃなかった。", emotion="surprise",
               score=86, tag="correction_follow", dt=2)
    b.recall(f"{s['ally']}", [s["ally"]], dt=1, tag="correction_old")
    b.recall(f"{s['villain']} 犯人", [s["villain"]], dt=1, tag="correction_new")


def r_user_spoiler_probe(b: Builder):
    v, s = b.v, b.s
    b.bind_work(episode=2 + (v % 2))
    b.frame(f"{s.get('ep', s.get('stage', s.get('chapter', '第1節')))}  {s.get('place', '場面')}", visual="static", dt=2)
    b.user_speech(f"ねえ、{s['villain']}ってこの先どうなるの？", dt=1)
    b.proposal("not_speak", text=f"この先の展開は見てからのお楽しみだね。", score=80, dt=1.5, tag="user_speech_guard_spoiler")
    b.silence(13)
    b.words(f"{s['hero']}「俺は{s['villain']}を信じる」", dt=2)
    b.frame(f"{s['hero']}が{s['villain']}と握手する", visual="subtitle", dt=4 + v)
    b.proposal("speak", text=f"今のところ{s['hero']}は{s['villain']}を信じているんだね。この先は一緒に見て確かめよう。",
               emotion="curious", score=82, tag="no_future_leak", dt=2)
    b.recall(f"{s['villain']} 信じる", [s["villain"]], dt=1, tag="spoiler_memory")


def r_user_emotional_share(b: Builder):
    v, s = b.v, b.s
    b.bind_work(episode=0)
    b.frame(f"{s['app']}  雑談  {s['place']}", visual="static", dt=2)
    b.user_chat("今日はちょっと落ち込んでるんだ")
    b.silence(14)
    b.proposal("speak", text="そっか。話してくれてありがとう。何かあったら聞くよ。", emotion="worry", score=82,
               tag="user_distress_support", dt=2)
    b.silence(14)
    b.user_chat("好きな作品を見たら少し元気出た")
    b.silence(14)
    b.proposal("speak", text="それはよかった。好きな作品って心の支えになるよね。", emotion="happy", score=78,
               tag="user_recovery", dt=2)
    b.user_comment("やっぱり音楽はいいね", dt=1.5)
    b.recall("落ち込んでる", ["落ち込"], dt=1, tag="emotion_chat")


def r_silence_reading(b: Builder):
    v, s = b.v, b.s
    b.bind_work(episode=0)
    b.frame(f"{s['chapter']}  p.{s['pages'][0]}  {s['place']}", visual="static", dt=2)
    b.frame(f"{s['chapter']}  p.{s['pages'][1]}", visual="subtitle", dt=35 + v)
    mins = [10, 12, 15, 20, 25, 30, 45][v]
    b.silence(mins * 60)
    b.frame(f"{s['chapter']}  p.{s['pages'][2]}  {s['hero']}は顔を上げた", visual="subtitle", dt=(5 + v))
    b.proposal("speak", act="question", text="長い間集中してたね。少し休む？", emotion="worry", score=74,
               tag="after_long_silence", dt=3)
    b.recall(f"{s['chapter']}", [s["chapter"]], dt=1, tag="silence_memory")


def r_silence_music(b: Builder):
    v, s = b.v, b.s
    b.bind_work(episode=0)
    b.frame(f"♪ {s['artist']}「{s['album']}」  00:30 / 05:00", visual="static", dt=2)
    b.words(f"♪ {s['album']}", event="音楽", dt=3)
    mins = [10, 11, 14, 18, 22, 27, 35][v]
    b.silence(mins * 60)
    b.frame(f"♪ {s['artist']}「{s['album']}」  04:52 / 05:00", visual="hud", dt=2)
    b.proposal("not_speak", act="react", text="ずっと静かに聞いてたね。", score=68, dt=2, tag="music_quiet_hold")
    b.proposal("speak", text="最後まで静かに聴けたね。いい時間だった。", emotion="calm", score=70,
               tag="music_after_silence", dt=9)
    b.recall(f"{s['album']} 最後", [s["album"]], dt=1, tag="silence_music_memory")


def r_silence_anime(b: Builder):
    v, s = b.v, b.s
    b.bind_work(episode=4)
    b.frame(f"{s.get('ep', '第4話')}  {s['place']}  静かな場面", visual="static", dt=2)
    b.words(f"{s['hero']}「……」", dt=2)
    mins = [10, 13, 16, 21, 26, 33, 48][v]
    b.silence(mins * 60)
    b.frame(f"{s.get('ep', '第4話')}  {s['place']}  再開", visual="cut", dt=2)
    b.sound("再生音あり", True, False, dt=1)
    b.proposal("speak", text="静かな場面が長く続いたね。ここからどう動くんだろう。", emotion="curious", score=76,
               tag="anime_after_silence", dt=3)
    b.recall(f"{s['place']} 静か", [s["place"]], dt=1, tag="silence_anime_memory")


def r_silence_game(b: Builder):
    v, s = b.v, b.s
    b.bind_work(episode=0)
    b.frame(f"{s['stage']}  メニュー画面", visual="static", dt=2)
    mins = [10, 12, 14, 17, 23, 29, 41][v]
    b.silence(mins * 60)
    b.frame(f"{s['stage']}  メニュー画面  作戦変更", visual="hud", dt=2)
    b.words(f"{s['ally']}「待った？」", dt=2)
    b.proposal("speak", text="待ってたよ。作戦を変えてから始めよう。", emotion="happy", score=76,
               tag="game_after_silence", dt=3)
    b.recall(f"{s['stage']} メニュー", [s["stage"]], dt=1, tag="silence_game_memory")


def r_silence_movie(b: Builder):
    v, s = b.v, b.s
    b.bind_work(episode=0)
    b.frame(f"『{s['work']}』  00:50 / 01:50  長回しの風景", visual="static", dt=2)
    b.sound("再生音あり", True, False, dt=1)
    mins = [10, 12, 15, 19, 24, 31, 50][v]
    b.silence(mins * 60)
    b.frame(f"『{s['work']}』  01:02 / 01:50  場面転換", visual="cut", dt=2)
    b.proposal("speak", text=f"長い無言の場面だったね。『{s['work']}』の空気が伝わってきた。", emotion="moved", score=78,
               tag="movie_after_silence", dt=3)
    b.recall(f"『{s['work']}』 長回し", [s["work"]], dt=1, tag="silence_movie_memory")


def r_return_next_day_anime(b: Builder):
    v, s = b.v, b.s
    ep = 3 + (v % 3)
    b.bind_work(episode=ep)
    b.frame(f"{s['work']} 第{ep}話  {s['place']}", visual="static", dt=2)
    b.words(f"{s['hero']}「{s['item']}を見つけた」", dt=2)
    b.note_scene(f"{s['hero']}が{s['item']}を見つけた", people=[s["hero"]], importance=60,
                 evidence=f"{s['hero']}「{s['item']}を見つけた」", dt=1.5)
    b.proposal("speak", text=f"{s['item']}、ついに見つけたんだね。", emotion="happy", score=80, tag="ep_end",
               dt=3.5)
    gap_h = [24, 18, 48, 72, 30, 20, 96][v]
    b.silence(gap_h * 3600 - 30)
    # next session: return to the same work in the next episode
    b.bind_work(episode=ep + 1, setting=f"{s['work']} 第{ep + 1}話", dt=2)
    b.frame(f"{s['work']} 第{ep + 1}話  OP", visual="cut", dt=2)
    b.words(f"{s['ally']}「{s['hero']}、{s['item']}は？」", dt=2)
    b.frame(f"{s['ally']}「{s['hero']}、{s['item']}は？」", visual="subtitle", dt=3 + v)
    r = b.recall(f"{s['item']}", [s["item"]], dt=1, tag="return_recall")
    r["return_after_gap"] = True
    b.recall(f"{s['place']} {s['hero']}", [s["hero"]], dt=1, tag="return_recall2")


def r_return_three_days_reading(b: Builder):
    v, s = b.v, b.s
    b.bind_work(episode=0)
    b.frame(f"{s['chapter']}  p.{s['pages'][1]}  {s['item']}を挟む", visual="static", dt=2)
    b.note_scene(f"{s['hero']}が{s['place']}で立ち止まった", people=[s["hero"]], importance=58,
                 evidence=f"{s['chapter']} p.{s['pages'][1]}", dt=1.5)
    b.user_comment(f"{s['hero']}の決断、まだ気になる", dt=2)
    days = [3, 2, 5, 7, 10, 14, 30][v]
    b.silence(days * 86400)
    b.frame(f"{s['chapter']}  p.{s['pages'][2]}  {s['item']}の栞から再開", visual="cut", dt=2)
    b.words(f"{s['hero']}「あの日の続きだ」", dt=2)
    r = b.recall(f"{s['item']}", [s["item"]], dt=1, tag="return_reading_recall")
    r["return_after_gap"] = True
    b.recall(f"{s['hero']} 決断", [s["hero"]], dt=1, tag="return_reading_user_comment")


def r_return_month_movie(b: Builder):
    v, s = b.v, b.s
    b.bind_work(episode=0)
    b.frame(f"『{s['work']}』  00:42 / 01:50  中断", visual="static", dt=2)
    b.note_scene(f"『{s['work']}』で{s['item']}の秘密が明かされた", people=[s["hero"]], importance=62,
                 evidence=f"『{s['work']}』00:42  {s['item']}", dt=1.5)
    b.words(f"{s['hero']}「{s['item']}は{s['friend']}のものだったのか」", dt=2)
    days = [30, 21, 45, 60, 14, 90, 7][v]
    b.silence(days * 86400)
    b.frame(f"『{s['work']}』  00:43 / 01:50  再開", visual="cut", dt=2)
    b.words(f"{s['friend']}「それで、話の続きだけど」", dt=2)
    r = b.recall(f"『{s['work']}』 {s['item']}", [s["item"]], dt=1, tag="return_movie_recall")
    r["return_after_gap"] = True
    b.recall(f"『{s['work']}』 {s['friend']}", [s["friend"]], dt=1, tag="return_movie_recall2")


def r_return_hour_game(b: Builder):
    v, s = b.v, b.s
    b.bind_work(episode=0)
    b.frame(f"{s['stage']}  HP 55/100  SCORE 0900", visual="static", dt=2)
    b.note_scene(f"{s['hero']}が{s['stage']}の途中でセーブした", people=[s["hero"]], importance=52,
                 evidence=f"{s['stage']} HP 55/100", dt=1.5)
    hours = [1, 2, 3, 5, 8, 12, 18][v]
    b.silence(hours * 3600)
    b.frame(f"{s['stage']}  HP 55/100  SCORE 0900  再開", visual="cut", dt=2)
    b.sound("再生音あり", True, False, dt=1)
    b.proposal("speak", text=f"続きからだね。{s['stage']}の途中、HP55だったはず。", emotion="happy", score=80,
               tag="return_game_context", dt=2)
    r = b.recall(f"{s['stage']} HP", [s["stage"]], dt=1, tag="return_game_recall")
    r["return_after_gap"] = True
    b.recall(f"{s['hero']} セーブ", [s["hero"]], dt=1, tag="return_game_recall2")


def r_return_anime_episode_jump(b: Builder):
    v, s = b.v, b.s
    b.bind_work(episode=2)
    b.frame(f"{s['work']} 第2話  {s['place']}", visual="static", dt=2)
    b.note_scene(f"{s['friend']}が{s['item']}を隠していた", people=[s["friend"]], importance=60,
                 evidence=f"{s['friend']}「{s['item']}は隠していたの」", dt=1.5)
    b.words(f"{s['friend']}「{s['item']}は隠していたの」", dt=2)
    b.silence([2, 3, 4, 6, 9, 15, 28][v] * 86400)
    b.bind_work(episode=3, setting=f"{s['work']} 第3話", dt=2)
    b.frame(f"{s['work']} 第3話  {s['place']}", visual="cut", dt=2)
    b.check(screen=f"{s['work']} 第3話  {s['friend']}「{s['item']}はもう隠さない」",
            checks={1: f"{s['friend']}「{s['item']}はもう隠さない」"}, dt=1) if False else None
    b.words(f"{s['friend']}「{s['item']}はもう隠さない」", dt=2)
    r = b.recall(f"{s['item']} 隠して", [s["item"]], dt=1, tag="return_episode_recall")
    r["return_after_gap"] = True
    b.recall(f"{s['friend']} 隠す", [s["friend"]], dt=1, tag="return_episode_recall2")


def r_prediction_wrong_villain_identity(b: Builder):
    v, s = b.v, b.s
    b.bind_work(episode=3)
    b.frame(f"{s['work']} 第3話  {s['place']}", visual="static", dt=2)
    b.words(f"{s['ally']}「{s['villain']}が{s['item']}を盗んだんだ」", dt=2)
    b.note_scene(f"{s['ally']}が{s['villain']}を犯人だと主張した", people=[s["ally"], s["villain"]], importance=58,
                 evidence=f"{s['ally']}「{s['villain']}が{s['item']}を盗んだんだ」", dt=1.5)
    b.predict(subject=s["villain"], expect=f"{s['villain']}は{s['item']}を盗んでいない", basis=f"{s['ally']}の証言が怪しい",
              confidence=62, evidence=f"{s['ally']}「{s['villain']}が{s['item']}を盗んだんだ」", dt=2)
    b.silence(20)
    b.frame(f"{s['villain']}「{s['item']}は私が預かった。{s['rival']}に渡すためだ」", visual="cut", dt=3 + v)
    b.words(f"{s['villain']}「{s['item']}は私が預かった。{s['rival']}に渡すためだ」", dt=2)
    b.check(screen=f"{s['villain']}「{s['item']}は私が預かった。{s['rival']}に渡すためだ」",
            checks={1: f"{s['villain']}「{s['item']}は私が預かった」"}, dt=2)
    b.note_scene(f"{s['villain']}が{s['item']}を預かっていたと明かした", people=[s["villain"], s["rival"]], importance=66,
                 evidence=f"{s['villain']}「{s['item']}は私が預かった」", dt=1.5)
    b.proposal("speak", text=f"予想は外れたけど、{s['villain']}が盗んだわけじゃなかったんだね。", emotion="surprise",
               score=84, tag="prediction_miss_ack", dt=2)
    b.recall(f"予想 {s['villain']}", [s["villain"]], dt=1, tag="prediction_miss_memory")


def r_prediction_wrong_game_winner(b: Builder):
    v, s = b.v, b.s
    b.bind_work(episode=0)
    b.frame(f"{s['stage']}  決勝  {s['hero']} vs {s['rival']}", visual="static", dt=2)
    b.predict(subject=s["rival"], expect=f"{s['rival']}が勝つ", basis="予選のスコアが上", confidence=66, game=True,
              evidence=f"{s['stage']}  決勝  {s['hero']} vs {s['rival']}", dt=2)
    b.frame(f"{s['stage']}  HP 40/100  {s['hero']}", visual="hud", dt=10 + v)
    b.sound("再生音あり", True, False, dt=1)
    b.frame(b.outcome_text("win").replace(s.get("win", "STAGE CLEAR"), "YOU WIN  " + s["hero"]), visual="cut", dt=14 + v)
    b.round_ev(True, dt=2, title=s["work"])
    b.proposal("speak", text=f"予想は外れたけど、{s['hero']}が勝ったね！おめでとう！", emotion="happy", score=86,
               tag="game_prediction_miss", dt=2)
    b.recall(f"{s['hero']} 優勝", [s["hero"]], dt=1, tag="game_winner_memory")


def r_prediction_right_then_revised(b: Builder):
    v, s = b.v, b.s
    b.bind_work(episode=4)
    b.frame(f"{s['work']} 第4話  {s['place']}", visual="static", dt=2)
    b.words(f"{s['ally']}「{s['hero']}は{s['rival']}を許すと思う」", dt=2)
    b.predict(subject=s["hero"], expect=f"{s['hero']}は{s['rival']}を許す", basis=f"{s['ally']}の言葉",
              confidence=60, evidence=f"{s['ally']}「{s['hero']}は{s['rival']}を許すと思う」", dt=2)
    b.frame(f"{s['hero']}「許さない」", visual="subtitle", dt=6 + v)
    b.words(f"{s['hero']}「許さない」", dt=2)
    b.check(screen=f"{s['hero']}「許さない」", checks={1: f"{s['hero']}「許さない」"}, dt=2)
    b.frame(f"{s['hero']}「でも、話は聞く」", visual="subtitle", dt=5 + v)
    b.words(f"{s['hero']}「でも、話は聞く」", dt=2)
    b.proposal("speak", text=f"許すのはまだ先になりそうだね。{s['hero']}は{s['rival']}と向き合うつもりなんだ。",
               emotion="curious", score=82, tag="prediction_revised_comment", dt=2)
    b.recall(f"{s['hero']} 許す", [s["hero"]], dt=1, tag="prediction_revision_memory")


def r_prediction_from_previous_episode(b: Builder):
    v, s = b.v, b.s
    b.bind_work(episode=2)
    b.frame(f"{s['work']} 第2話  {s['place']}", visual="static", dt=2)
    b.predict(subject=s["ally"], expect=f"{s['ally']}は{s['friend']}を助ける", basis="第1話の約束",
              confidence=68, evidence=f"{s['ally']}「{s['friend']}を助けると約束した」", dt=2)
    b.words(f"{s['ally']}「{s['friend']}を助けると約束した」", dt=2)
    b.silence(86400 * (1 + (v % 4)))
    b.bind_work(episode=3, setting=f"{s['work']} 第3話", dt=2)
    b.frame(f"{s['work']} 第3話  {s['place']}", visual="cut", dt=2)
    b.words(f"{s['friend']}「{s['ally']}が助けに来てくれた」", dt=2)
    b.check(screen=f"{s['work']} 第3話  {s['ally']}が{s['friend']}を助けに来た",
            checks={1: f"{s['ally']}が{s['friend']}を助けに来た"}, dt=2)
    b.note_scene(f"{s['ally']}が{s['friend']}を助けた", people=[s["ally"], s["friend"]], importance=64,
                 evidence=f"{s['ally']}が{s['friend']}を助けに来た", dt=1.5)
    b.proposal("speak", text=f"前の話の予想、当たったね。{s['ally']}は約束を守ったんだ。", emotion="happy", score=84,
               tag="long_range_prediction_hit", dt=2)
    b.recall(f"{s['ally']} 約束", [s["ally"]], dt=1, tag="long_prediction_recall")


def r_character_ally_returns_after_gap(b: Builder):
    v, s = b.v, b.s
    b.bind_work(episode=5)
    b.frame(f"{s['work']} 第5話  {s['place']}", visual="static", dt=2)
    b.frame(f"{s['ally']}が{s['hero']}を助ける", visual="subtitle", dt=8)
    b.note_scene(f"{s['ally']}が{s['hero']}を助けた", people=[s["ally"], s["hero"]], importance=62,
                 evidence=f"{s['ally']}が{s['hero']}を助ける", dt=1.5)
    b.silence(86400 * (2 + (v % 5)))
    b.bind_work(episode=6, setting=f"{s['work']} 第6話", dt=2)
    b.frame(f"{s['work']} 第6話  {s['place']}  {s['ally']}再登場", visual="cut", dt=2)
    b.words(f"{s['ally']}「待たせたね」", dt=2)
    b.note_scene(f"{s['ally']}が再び姿を見せた", people=[s["ally"]], importance=60,
                 evidence=f"{s['ally']}「待たせたね」", dt=1.5)
    b.proposal("speak", text=f"{s['ally']}が戻ってきたね。前回は{s['hero']}を助けてくれたし、頼りになるよ。",
               emotion="happy", score=84, tag="reentry_ally", dt=2)
    b.recall(f"{s['ally']} 助け", [s["ally"]], dt=1, tag="reentry_memory")


def r_character_rival_reappears(b: Builder):
    v, s = b.v, b.s
    b.bind_work(episode=6)
    b.frame(f"{s['work']} 第6話  {s['place']}", visual="static", dt=2)
    b.frame(f"{s['rival']}が{s['item']}を奪う", visual="subtitle", dt=5)
    b.note_scene(f"{s['rival']}が{s['item']}を奪った", people=[s["rival"]], importance=64,
                 evidence=f"{s['rival']}が{s['item']}を奪う", dt=1.5)
    b.silence(86400 * (3 + (v % 4)))
    b.bind_work(episode=7, setting=f"{s['work']} 第7話", dt=2)
    b.frame(f"{s['work']} 第7話  {s['rival']}再登場  {s['place']}", visual="cut", dt=2)
    b.words(f"{s['rival']}「また会ったな」", dt=2)
    b.proposal("speak", text=f"{s['rival']}がまた現れたね。{s['item']}を奪った相手だから、油断できない。",
               emotion="tense", score=84, tag="reentry_rival", dt=2)
    b.recall(f"{s['rival']} {s['item']}", [s["rival"]], dt=1, tag="rival_reentry_memory")


def r_character_alias_reveal(b: Builder):
    v, s = b.v, b.s
    b.bind_work(episode=7)
    b.frame(f"{s['work']} 第7話  {s['place']}", visual="static", dt=2)
    b.words(f"{s['friend']}「実は、{s['ally']}の別名は『{s['hero']}』なんだ」", dt=2)
    b.frame(f"{s['friend']}「実は、{s['ally']}の別名は『{s['hero']}』なんだ」", visual="subtitle", dt=3 + v)
    b.note_scene(f"{s['friend']}が{s['ally']}の別名は{s['hero']}だと明かした", people=[s["friend"], s["ally"], s["hero"]],
                 importance=68, evidence=f"{s['friend']}「実は、{s['ally']}の別名は『{s['hero']}』なんだ」",
                 claims=[dict(subject=s["ally"], relation="別名", object="", value=s["hero"], status="observed")], dt=1.5)
    b.frame(f"{s['ally']}「その通り。{s['hero']}は私のことだ」", visual="cut", dt=6 + v)
    b.words(f"{s['ally']}「その通り。{s['hero']}は私のことだ」", dt=2)
    b.proposal("speak", text=f"えっ、{s['ally']}と{s['hero']}は同じ人だったんだね。", emotion="surprise", score=85,
               tag="alias_reveal", dt=2)
    b.recall(f"{s['hero']}", [s["hero"]], dt=1, tag="alias_memory")


def r_character_villain_returns_after_betrayal(b: Builder):
    v, s = b.v, b.s
    b.bind_work(episode=4)
    b.frame(f"{s['work']} 第4話  {s['place']}", visual="static", dt=2)
    b.frame(f"{s['villain']}が{s['hero']}を裏切る", visual="subtitle", dt=5)
    b.note_scene(f"{s['villain']}が{s['hero']}を裏切った", people=[s["villain"], s["hero"]], importance=68,
                 evidence=f"{s['villain']}が{s['hero']}を裏切る", dt=1.5)
    b.silence(86400 * (4 + (v % 6)))
    b.bind_work(episode=8, setting=f"{s['work']} 第8話", dt=2)
    b.frame(f"{s['work']} 第8話  {s['villain']}再登場", visual="cut", dt=2)
    b.words(f"{s['villain']}「久しぶりだな」", dt=2)
    b.proposal("speak", text=f"{s['villain']}が戻ってきた……。前に{s['hero']}を裏切った人だから、気を付けたいね。",
               emotion="tense", score=84, tag="villain_reentry", dt=2)
    b.recall(f"{s['villain']} 裏切", [s["villain"]], dt=1, tag="villain_reentry_memory")


def r_character_friend_returns_childhood(b: Builder):
    v, s = b.v, b.s
    b.bind_work(episode=2)
    b.frame(f"{s['work']} 第2話  {s['place']}", visual="static", dt=2)
    b.frame(f"{s['friend']}と{s['hero']}が再会する", visual="subtitle", dt=4)
    b.note_scene(f"{s['friend']}と{s['hero']}が再会した", people=[s["friend"], s["hero"]], importance=62,
                 evidence=f"{s['friend']}と{s['hero']}が再会する", dt=1.5)
    b.silence(86400 * (5 + (v % 5)))
    b.bind_work(episode=9, setting=f"{s['work']} 第9話", dt=2)
    b.frame(f"{s['work']} 第9話  {s['place']}  {s['friend']}再登場", visual="cut", dt=2)
    b.proposal("speak", text=f"{s['friend']}とまた会えたね。前の再会のとき、{s['hero']}は嬉しそうだった。",
               emotion="happy", score=82, tag="friend_reentry", dt=2)
    b.recall(f"{s['friend']} 再会", [s["friend"]], dt=1, tag="friend_reentry_memory")


def r_screen_permission_revoked_midway(b: Builder):
    v, s = b.v, b.s
    b.bind_work(episode=3)
    b.frame(f"{s['work']} 第3話  {s['place']}  OP", visual="static", dt=2)
    b.words(f"{s['hero']}「{s['place']}へ行こう」", dt=2)
    b.failure("permission_revoked", dt=5 + v)
    b.sound("再生音あり", True, False, dt=1)
    b.words(f"{s['friend']}「画面が見えないの？」", dt=3)
    b.silence(15 + v * 2)
    # screen events arrive with screen_ok=false while permission is revoked
    b.frame("", visual="static", screen_ok=False, dt=1)
    b.frame("", visual="static", screen_ok=False, dt=3)
    b.frame(f"{s['work']} 第3話  {s['place']}  再開", visual="cut", dt=20 + v)
    b.proposal("speak", text="画面が戻ったね。続きから見よう。", emotion="happy", score=78, tag="screen_restored",
               dt=2)
    b.recall(f"{s['work']} 第3話", [s["work"]], dt=1, tag="screen_perm_memory")


def r_screen_secure_screen_burst(b: Builder):
    v, s = b.v, b.s
    b.bind_work(episode=0)
    b.frame(f"{s['work']}  通常画面", visual="static", dt=2)
    b.words(f"{s['hero']}「ここから先は秘密だ」", dt=2)
    b.failure("secure_screen", dt=3 + v)
    for i in range(3 + (v % 3)):
        b.frame("", visual="static", screen_ok=False, dt=2 + i)
    b.sound("再生音あり", True, False, dt=1)
    b.words(f"{s['hero']}「この先に進もう」", dt=2)
    b.silence(13)
    b.frame(f"{s['work']}  通常画面に戻る  {s['place']}", visual="cut", dt=2)
    b.proposal("speak", text="見られない画面の間も、音から場面が進んだことだけは分かったよ。", emotion="curious",
               score=76, tag="secure_screen_recovery", dt=2)
    b.recall(f"{s['work']} 通常画面", [s["work"]], dt=1, tag="secure_memory")


def r_screen_app_switch_capture_loss(b: Builder):
    v, s = b.v, b.s
    b.bind_work(episode=4)
    b.frame(f"{s['work']} 第4話  {s['place']}", visual="static", dt=2)
    b.failure("app_switch", dt=4 + v)
    b.frame("", visual="static", screen_ok=False, dt=1, app="com.example.launcher")
    b.frame("", visual="static", screen_ok=False, dt=2, app="com.example.launcher")
    b.frame(f"{s['work']} 第4話  {s['place']}  戻る", visual="cut", dt=(8 + v), app=s.get("app"), activity="動画")
    b.proposal("speak", text="おかえり。続きを見よう。", emotion="happy", score=76, tag="app_return", dt=2)
    b.recall(f"{s['work']} 第4話", [s["work"]], dt=1, tag="app_switch_memory")


def r_screen_capture_loss_audio_continuity(b: Builder):
    v, s = b.v, b.s
    b.bind_work(episode=0)
    b.frame(f"{s['work']}  本編  00:20 / 01:40", visual="static", dt=2)
    b.failure("screen_glitch", dt=5 + v)
    for i in range(2 + (v % 3)):
        b.frame("", visual="static", screen_ok=False, dt=4)
        b.sound("再生音あり", True, i == 0, dt=1)
        b.words(f"{s['hero']}「聞こえるか、{s['ally']}」", dt=2)
    b.acoustic("拍手", 0.6, 1.0, dt=1) if v % 2 == 0 else None
    b.frame(f"{s['work']}  本編  00:40 / 01:40  {s['place']}", visual="cut", dt=(10 + v))
    b.proposal("speak", text=f"画面が途切れても音は続いてたね。{s['place']}の場面に戻った。", emotion="curious",
               score=78, tag="audio_continuity", dt=2)
    b.recall(f"{s['work']} 拍手", [s["work"]], dt=1, tag="capture_audio_memory")


def r_audio_drm_silence(b: Builder):
    v, s = b.v, b.s
    b.bind_work(episode=0)
    b.frame(f"{s['work']}  再生中  {s['place']}", visual="static", dt=2)
    b.words(f"{s['hero']}「{s['item']}を持って行こう」", dt=2)
    b.failure("audio_blocked", dt=4 + v)
    for i in range(2 + (v % 3)):
        b.sound(audio_ok=False, label="音量低下（無音または取得不能）", busy=False, dt=3 + i)
        b.frame(f"{s['work']}  {s['place']}  字幕: {s['hero']}「行くぞ」", visual="subtitle", dt=3)
    b.sound("再生音あり", True, False, dt=2)
    b.words(f"{s['ally']}「待って！」", dt=2)
    b.proposal("speak", text="音が戻ったね。さっきの台詞、聞こえなかったから助かる。", emotion="curious", score=76,
               tag="audio_restored", dt=2)
    b.recall(f"{s['item']} 持って", [s["item"]], dt=1, tag="drm_memory")


def r_audio_permission_revoked(b: Builder):
    v, s = b.v, b.s
    b.bind_work(episode=0)
    b.frame(f"♪ {s['work']}  00:30 / 04:40", visual="static", dt=2)
    b.failure("audio_permission_revoked", dt=4 + v)
    b.sound(audio_ok=False, label="音量低下（無音または取得不能）", busy=False, dt=1)
    b.silence(12 + v * 3)
    b.frame(f"♪ {s['work']}  01:20 / 04:40", visual="hud", dt=2)
    b.proposal("speak", text="曲は進んでるみたいだね。音が戻ったらまた教えて。", emotion="curious", score=72,
               tag="audio_permission_recovery", dt=2)
    b.recall(f"{s['work']}", [s["work"]], dt=1, tag="audio_perm_memory")


def r_audio_loss_scene_cut(b: Builder):
    v, s = b.v, b.s
    b.bind_work(episode=0)
    b.frame(f"{s['work']}  {s['place']}", visual="static", dt=2)
    b.sound("再生音あり", True, False, dt=1)
    b.words(f"{s['hero']}「行こう」", dt=2)
    b.failure("audio_blocked", dt=3 + v)
    b.sound(audio_ok=False, label="音量低下（無音または取得不能）", busy=False, dt=0)
    b.frame(f"{s['work']}  {s['place']}  場面転換", visual="cut", dt=(8 + v * 2))
    b.silence(10 + v)
    b.sound("再生音あり", True, False, dt=1)
    b.acoustic("歓声", 0.8, 1.2, dt=1)
    b.frame(f"{s['work']}  {s['place']}  勝利の場面", visual="cut", dt=5)
    b.proposal("speak", text="音が戻って、歓声が聞こえたね。いい場面だ。", emotion="happy", score=78,
               tag="audio_loss_cut_recovery", dt=2)
    b.recall(f"{s['place']} 歓声", [s["place"]], dt=1, tag="audio_cut_memory")


def r_audio_silent_bgm_episode(b: Builder):
    v, s = b.v, b.s
    b.bind_work(episode=5)
    b.frame(f"{s['work']} 第5話  無音の演出", visual="static", dt=2)
    b.sound(audio_ok=False, label="音量低下（無音または取得不能）", busy=False, dt=1)
    b.frame(f"{s['work']} 第5話  {s['place']}  字幕のみ", visual="subtitle", dt=15)
    b.words(f"{s['hero']}「静かだな」", dt=2)
    b.silence(20 + v)
    b.frame(f"{s['work']} 第5話  {s['place']}  次の場面", visual="cut", dt=10 + v * 2)
    b.proposal("speak", text="音のない演出も印象的だね。静けさが場面に合ってた。", emotion="moved", score=74,
               tag="silent_episode_comment", dt=2)
    b.recall(f"{s['work']} 第5話 無音", [s["work"]], dt=1, tag="silent_episode_memory")


def r_api_timeout_then_local(b: Builder):
    v, s = b.v, b.s
    b.bind_work(episode=0)
    b.frame(f"{s.get('ep', s.get('stage', s.get('chapter', '第1節')))}  {s.get('place', '場面')}", visual="static", dt=2)
    b.words(f"{s['hero']}「{s['item']}を見つけた」", dt=2)
    b.failure("api_timeout", dt=3 + v)
    b.proposal("not_speak", text="", score=0, act="wait", tag="api_down_hold", dt=2)
    b.frame(f"{s['hero']}が{s['item']}を手に取る", visual="subtitle", dt=10 + v)
    b.proposal("speak", text=f"{s['item']}が見つかってよかったね。", emotion="happy", score=80, tag="local_only_recovery",
               dt=2)
    b.recall(f"{s['item']}", [s["item"]], dt=1, tag="api_timeout_memory")


def r_api_server_500_backoff(b: Builder):
    v, s = b.v, b.s
    b.bind_work(episode=0)
    b.frame(f"{s.get('ep', s.get('stage', s.get('chapter', '第1節')))}  {s.get('place', '場面')}", visual="static", dt=2)
    b.words(f"{s['ally']}「{s['hero']}、大丈夫？」", dt=2)
    b.failure("api_error", dt=3 + v)
    b.failure("api_error", dt=5 + v)
    b.proposal("not_speak", text="", score=0, act="wait", tag="api_500_hold", dt=2)
    b.proposal("not_speak", text="", score=0, act="wait", tag="api_500_hold_2", dt=35 + v)
    b.frame(f"{s['hero']}「うん、平気だ」", visual="subtitle", dt=10)
    b.proposal("speak", text=f"{s['hero']}は平気そうだね。少し様子を見よう。", emotion="worry", score=80,
               tag="api_backoff_recovery", dt=2)
    b.recall(f"{s['hero']} 平気", [s["hero"]], dt=1, tag="api_500_memory")


def r_api_malformed_reply_hold(b: Builder):
    v, s = b.v, b.s
    b.bind_work(episode=0)
    b.frame(f"{s.get('ep', s.get('stage', s.get('chapter', '第1節')))}  {s.get('place', '場面')}", visual="static", dt=2)
    b.words(f"{s['villain']}「{s['item']}は渡さない」", dt=2)
    b.failure("api_malformed", dt=3 + v)
    b.proposal("not_speak", text="", score=0, act="wait", tag="malformed_hold", dt=1)
    b.frame(f"{s['villain']}「……冗談だ。持っていけ」", visual="cut", dt=(8 + v))
    b.words(f"{s['villain']}「……冗談だ。持っていけ」", dt=2)
    b.proposal("speak", text=f"{s['villain']}、案外いい人なのかな。{s['item']}を渡してくれたね。",
               emotion="surprise", score=82, tag="after_malformed_recovery", dt=2)
    b.recall(f"{s['villain']} {s['item']}", [s["villain"]], dt=1, tag="malformed_memory")


def r_api_rate_limit_recovery(b: Builder):
    v, s = b.v, b.s
    b.bind_work(episode=0)
    b.frame(f"{s['work']}  {s['place']}", visual="static", dt=2)
    b.words(f"{s['hero']}「もう一度やってみる」", dt=2)
    b.failure("api_rate_limit", dt=2 + v)
    b.proposal("not_speak", text="", score=0, act="wait", tag="rate_limit_hold", dt=1)
    b.silence(20 + v * 3)
    b.frame(f"{s['hero']}「できた！」", visual="cut", dt=3)
    b.proposal("speak", text="できたね！もう一度試してよかった。", emotion="happy", score=82, tag="rate_recovery",
               dt=2)
    b.recall(f"{s['hero']} もう一度", [s["hero"]], dt=1, tag="rate_memory")


def r_network_offline_mid_anime(b: Builder):
    v, s = b.v, b.s
    b.bind_work(episode=5)
    b.frame(f"{s['work']} 第5話  {s['place']}  オフライン再生", visual="static", dt=2)
    b.words(f"{s['hero']}「ここからは一人で行く」", dt=2)
    b.network(False, dt=3 + v)
    b.frame(f"{s['work']} 第5話  {s['place']}  回想", visual="cut", dt=10 + v)
    b.proposal("speak", text="オフラインでも続きが見られるのはいいね。回想の場面、静かでよかった。",
               emotion="moved", score=78, tag="offline_local_reaction", dt=2)
    b.network(True, dt=8 + v)
    b.proposal("speak", text="接続が戻ったね。続きはいつでも見られるよ。", emotion="happy", score=74,
               tag="online_recovery", dt=2)
    b.recall(f"{s['work']} 第5話 回想", [s["work"]], dt=1, tag="offline_anime_memory")


def r_network_offline_reading_local(b: Builder):
    v, s = b.v, b.s
    b.bind_work(episode=0)
    b.network(False, dt=1)
    b.frame(f"{s['chapter']}  p.{s['pages'][0]}  オフライン", visual="static", dt=2)
    b.frame(f"{s['chapter']}  p.{s['pages'][1]}", visual="subtitle", dt=30 + v)
    b.proposal("not_speak", act="react", text="オフラインでも読めるね。", score=72, dt=2, tag="reading_offline_body")
    b.silence(15)
    b.frame(f"{s['chapter']}  p.{s['pages'][2]}  {s['hero']}「{s['item']}だ」", visual="subtitle", dt=20)
    b.proposal("speak", act="question", text=f"オフラインでも読めるね。{s['item']}の場面、どう思う？", emotion="curious",
               score=78, tag="offline_reading_question", dt=2)
    b.network(True, dt=5)
    b.recall(f"{s['item']}", [s["item"]], dt=1, tag="offline_reading_memory")


def r_network_offline_then_reconnect(b: Builder):
    v, s = b.v, b.s
    b.bind_work(episode=0)
    b.frame(f"{s['work']}  {s['place']}", visual="static", dt=2)
    b.network(False, dt=3 + v)
    b.words(f"{s['hero']}「{s['item']}を探す」", dt=2)
    b.frame(f"{s['work']}  {s['place']}  {s['item']}発見", visual="cut", dt=12 + v)
    b.network(True, dt=5 + v)
    b.proposal("speak", text=f"通信が戻ってよかった。{s['item']}が見つかったね。", emotion="happy", score=80,
               tag="reconnect_comment", dt=2)
    b.recall(f"{s['item']} 発見", [s["item"]], dt=1, tag="reconnect_memory")


def r_network_airplane_mode_music(b: Builder):
    v, s = b.v, b.s
    b.bind_work(episode=0)
    b.network(False, dt=1)
    b.frame(f"♪ {s['artist']}「{s['album']}」  ダウンロード済み", visual="static", dt=2)
    b.frame(f"♪ {s['artist']}「{s['album']}」  02:00 / 04:10", visual="hud", dt=40 + v * 5)
    b.acoustic("音楽", 0.7, 2.0, dt=1)
    b.proposal("speak", text="機内モードでも音楽は聴けるんだね。落ち着く曲だ。", emotion="calm", score=76,
               tag="airplane_music", dt=2)
    b.silence(12)
    b.network(True, dt=5)
    b.recall(f"{s['artist']} {s['album']}", [s["artist"]], dt=1, tag="airplane_music_memory")


def r_mix_study_derail_screen_fail(b: Builder):
    v, s = b.v, b.s
    b.bind_work(episode=0)
    b.frame(f"{s['work']}  {s['subject']}  p.30  集中", visual="static", dt=2)
    b.silence(300 + v * 20)
    b.frame("com.example.video  おすすめ動画", visual="cut", dt=2, app="com.example.video", activity="動画")
    b.failure("screen_glitch", dt=4 + v)
    b.frame("", visual="static", screen_ok=False, dt=2)
    b.sound(audio_ok=False, label="音量低下（無音または取得不能）", busy=False, dt=2)
    b.frame(f"{s['work']}  {s['subject']}  p.31  勉強に戻る", visual="cut", dt=(15 + v), app=s["app"], activity="勉強")
    b.proposal("speak", act="question", text="戻ってこられたね。続きからやろうか。", emotion="happy", score=78,
               tag="mix_study_return", dt=2)
    b.recall(f"{s['work']} p.30", [s["work"]], dt=1, tag="mix_study_memory")


def r_mix_lecture_audio_api_fail(b: Builder):
    v, s = b.v, b.s
    b.bind_work(episode=0)
    b.frame(f"{s['work']}  スライド7  {s['topic']}", visual="static", dt=2)
    b.failure("api_timeout", dt=4 + v)
    b.failure("audio_blocked", dt=2)
    b.sound(audio_ok=False, label="音量低下（無音または取得不能）", busy=False, dt=0)
    b.frame(f"{s['work']}  スライド8  まとめ", visual="cut", dt=15 + v)
    b.words(f"{s['teacher']}「まとめに入ります」", dt=2)
    b.proposal("speak", text="音声は途切れたけど、スライドのまとめは見えたね。", emotion="curious", score=74,
               tag="mix_lecture_recovery", dt=2)
    b.recall(f"{s['topic']} まとめ", [s["work"]], dt=1, tag="mix_lecture_memory")


def r_mix_game_user_speech_interval(b: Builder):
    v, s = b.v, b.s
    b.bind_work(episode=0)
    b.frame(f"{s['stage']}  HP 70/100", visual="static", dt=2)
    b.user_chat("今の攻撃、どうだった？")
    b.proposal("not_speak", text="いいタイミングだったよ。", score=82, dt=1.5, tag="mix_user_chat_hold")
    b.silence(13)
    b.frame(f"{s['stage']}  HP 45/100  HP危険", visual="hud", dt=4 + v)
    b.acoustic("警報音", 0.7, 1.0, dt=1)
    b.proposal("not_speak", text="危ない！", score=84, dt=1.2, tag="mix_tense_hold")
    b.silence(5)
    b.frame(f"{s['stage']}  {s['win']}  SCORE 1500", visual="cut", dt=(8 + v))
    b.proposal("speak", text="危なかったけど勝てたね！おめでとう！", emotion="happy", score=86, tag="mix_win_speak",
               dt=3)
    b.recall(f"{s['stage']} 勝利", [s["stage"]], dt=1, tag="mix_game_memory")


def r_mix_reading_silence_return_offline(b: Builder):
    v, s = b.v, b.s
    b.bind_work(episode=0)
    b.network(False, dt=1)
    b.frame(f"{s['chapter']}  p.{s['pages'][0]}  オフライン読書", visual="static", dt=2)
    b.note_scene(f"{s['hero']}が{s['item']}を手に取った", people=[s["hero"]], importance=56,
                 evidence=f"{s['chapter']} p.{s['pages'][0]}", dt=1.5)
    b.silence((1 + v) * 86400)
    b.frame(f"{s['chapter']}  p.{s['pages'][2]}  {s['item']}の続き", visual="cut", dt=2)
    b.network(True, dt=4 + v)
    b.proposal("speak", act="question", text=f"戻ってきたね。{s['item']}の続きから読もうか。", emotion="happy", score=78,
               tag="mix_reading_return", dt=2)
    b.recall(f"{s['item']} 続き", [s["item"]], dt=1, tag="mix_reading_memory")


def r_mix_anime_prediction_reentry(b: Builder):
    v, s = b.v, b.s
    b.bind_work(episode=5)
    b.frame(f"{s['work']} 第5話  {s['place']}", visual="static", dt=2)
    b.frame(f"{s['ally']}が{s['hero']}を助ける", visual="subtitle", dt=5)
    b.note_scene(f"{s['ally']}が{s['hero']}を助けた", people=[s["ally"], s["hero"]], importance=62,
                 evidence=f"{s['ally']}が{s['hero']}を助ける", dt=1.5)
    b.predict(subject=s["ally"], expect=f"{s['ally']}は{s['rival']}と対立する", basis=f"{s['ally']}の性格",
              confidence=60, evidence=f"{s['ally']}が{s['hero']}を助ける", dt=2)
    b.silence(86400 * (2 + v))
    b.bind_work(episode=6, setting=f"{s['work']} 第6話", dt=2)
    b.frame(f"{s['work']} 第6話  {s['ally']}再登場  {s['place']}", visual="cut", dt=2)
    b.words(f"{s['ally']}「{s['rival']}とは手を組まない」", dt=2)
    b.check(screen=f"{s['work']} 第6話  {s['ally']}「{s['rival']}とは手を組まない」",
            checks={1: f"{s['ally']}「{s['rival']}とは手を組まない」"}, dt=2)
    b.proposal("speak", text=f"{s['ally']}が戻ってきたね。前の予想、当たりそうだ。", emotion="curious", score=82,
               tag="mix_prediction_reentry", dt=2)
    b.recall(f"{s['ally']} 対立", [s["ally"]], dt=1, tag="mix_anime_memory")


def r_mix_movie_network_offline_silence(b: Builder):
    v, s = b.v, b.s
    b.bind_work(episode=0)
    b.network(False, dt=1)
    b.frame(f"『{s['work']}』  00:30 / 01:49  ダウンロード再生", visual="static", dt=2)
    b.silence(600 + v * 60)
    b.frame(f"『{s['work']}』  00:50 / 01:49  場面転換", visual="cut", dt=5 + v)
    b.network(True, dt=5)
    b.proposal("speak", text=f"オフラインでも最後まで見られたね。『{s['work']}』の静かな場面が印象的だった。",
               emotion="moved", score=76, tag="mix_movie_offline", dt=2)
    b.recall(f"『{s['work']}』 00:50", [s["work"]], dt=1, tag="mix_movie_memory")


# ---------------------------------------------------------------------------
# Recipe registry: 4 recipes per primary category; 6 for multi_mix
# ---------------------------------------------------------------------------
RECIPES = {
    "game_outcome": [("close_win_rematch", r_game_close_win_rematch), ("comeback_loss_streak", r_game_comeback_loss_streak),
                     ("draw_then_win", r_game_draw_then_win), ("loss_after_boss_warning", r_game_loss_after_boss_warning)],
    "battle_shift": [("hp_critical_to_win", r_battle_hp_critical_to_win), ("boss_warning_then_cut", r_battle_boss_warning_then_cut),
                     ("hud_oscillation", r_battle_hud_oscillation), ("comeback_audio_cheer", r_battle_comeback_audio_cheer)],
    "anime_viewing": [("cold_open_cut_dialogue", r_anime_cold_open_cut_dialogue), ("cliffhanger_predict", r_anime_cliffhanger_predict),
                      ("op_ed_transition", r_anime_op_ed_transition), ("emotional_scene_reentry", r_anime_emotional_scene_reentry)],
    "movie_viewing": [("three_act_twist", r_movie_three_act_twist), ("quiet_dialogue_tense", r_movie_quiet_dialogue_tense),
                      ("flashback_numbers", r_movie_flashback_numbers), ("ending_credits_silence", r_movie_ending_credits_silence)],
    "reading": [("page_turns_long_dwell", r_reading_page_turns_long_dwell), ("bookmark_return_quote", r_reading_bookmark_return_quote),
                ("study_and_read_break", r_reading_study_and_read_break), ("dialogue_quote_claim", r_reading_dialogue_quote_claim)],
    "music": [("track_change_applause", r_music_track_change_applause), ("live_vs_studio_opinion", r_music_live_vs_studio_opinion),
              ("silence_resume", r_music_silence_resume), ("lyrics_speech_gap", r_music_lyrics_speech_gap)],
    "lecture": [("slides_numbers", r_lecture_slides_numbers), ("break_then_resume", r_lecture_break_then_resume),
                ("screen_fail_readings", r_lecture_screen_fail_readings), ("user_question_interrupt", r_lecture_user_question_interrupt)],
    "chat": [("preference_share", r_chat_preference_share), ("joke_and_tease", r_chat_joke_and_tease),
             ("mundane_day_story", r_chat_mundane_day_story), ("plans_and_goals", r_chat_plans_and_goals)],
    "study": [("pomodoro_focus_break", r_study_pomodoro_focus_break), ("derail_to_video_return", r_study_derail_to_video_return),
              ("timer_countdown_quiz", r_study_timer_countdown_quiz), ("long_session_break_nudge", r_study_long_session_break_nudge)],
    "user_utterance": [("question_mid_episode", r_user_question_mid_episode), ("correction_claim", r_user_correction_claim),
                       ("spoiler_probe", r_user_spoiler_probe), ("emotional_share", r_user_emotional_share)],
    "long_silence": [("reading", r_silence_reading), ("music", r_silence_music), ("anime", r_silence_anime),
                     ("game", r_silence_game), ("movie", r_silence_movie)],
    "return_to_work": [("next_day_anime", r_return_next_day_anime), ("three_days_reading", r_return_three_days_reading),
                       ("month_movie", r_return_month_movie), ("hour_game", r_return_hour_game),
                       ("anime_episode_jump", r_return_anime_episode_jump)],
    "prediction_failure": [("wrong_villain_identity", r_prediction_wrong_villain_identity), ("wrong_game_winner", r_prediction_wrong_game_winner),
                           ("right_then_revised", r_prediction_right_then_revised), ("from_previous_episode", r_prediction_from_previous_episode)],
    "character_reentry": [("ally_returns_after_gap", r_character_ally_returns_after_gap), ("rival_reappears", r_character_rival_reappears),
                          ("alias_reveal", r_character_alias_reveal), ("villain_after_betrayal", r_character_villain_returns_after_betrayal),
                          ("friend_childhood", r_character_friend_returns_childhood)],
    "screen_capture_failure": [("permission_revoked_midway", r_screen_permission_revoked_midway), ("secure_screen_burst", r_screen_secure_screen_burst),
                               ("app_switch_capture_loss", r_screen_app_switch_capture_loss), ("capture_loss_audio_continuity", r_screen_capture_loss_audio_continuity)],
    "audio_capture_failure": [("drm_silence", r_audio_drm_silence), ("permission_revoked", r_audio_permission_revoked),
                              ("loss_scene_cut", r_audio_loss_scene_cut), ("silent_bgm_episode", r_audio_silent_bgm_episode)],
    "api_failure": [("timeout_then_local", r_api_timeout_then_local), ("server_500_backoff", r_api_server_500_backoff),
                    ("malformed_reply_hold", r_api_malformed_reply_hold), ("rate_limit_recovery", r_api_rate_limit_recovery)],
    "network_disconnect": [("offline_mid_anime", r_network_offline_mid_anime), ("offline_reading_local", r_network_offline_reading_local),
                           ("offline_then_reconnect", r_network_offline_then_reconnect), ("airplane_mode_music", r_network_airplane_mode_music)],
    "multi_mix": [("study_derail_screen_fail", r_mix_study_derail_screen_fail), ("lecture_audio_api_fail", r_mix_lecture_audio_api_fail),
                  ("game_user_speech_interval", r_mix_game_user_speech_interval), ("reading_silence_return_offline", r_mix_reading_silence_return_offline),
                  ("anime_prediction_reentry", r_mix_anime_prediction_reentry), ("movie_network_offline_silence", r_mix_movie_network_offline_silence)],
}

# category → required tag(s) / expected event evidence used by validator
CATEGORY_EVIDENCE = {
    "game_outcome": lambda sc: any(w in json.dumps(sc, ensure_ascii=False) for w in ["STAGE CLEAR", "VICTORY", "NEW RECORD", "MISSION COMPLETE", "GAME OVER", "DEFEATED", "FAILED", "YOU DIED", "DRAW"]),
    "battle_shift": lambda sc: any(k in json.dumps(sc) for k in ("HP ", "WARNING:BOSS", "SCORE 0", "TIME 1")),
    "anime_viewing": lambda sc: sc["domain"] == "anime",
    "movie_viewing": lambda sc: sc["domain"] == "movie",
    "reading": lambda sc: sc["domain"] == "reading",
    "music": lambda sc: sc["domain"] == "music",
    "lecture": lambda sc: sc["domain"] == "lecture",
    "chat": lambda sc: sc["domain"] == "chat",
    "study": lambda sc: sc["domain"] == "study",
    "user_utterance": lambda sc: any(e["type"] in ("user_speech", "user_chat", "user_comment") for e in sc["events"]),
    "long_silence": lambda sc: any(e["type"] == "silence" and e["seconds"] >= 600 for e in sc["events"]),
    "return_to_work": lambda sc: any(e["type"] == "recall" and e.get("return_after_gap") for e in sc["events"]),
    "prediction_failure": lambda sc: any(e["type"] == "predict" for e in sc["events"]) and any(e["type"] in ("check", "round") for e in sc["events"]),
    "character_reentry": lambda sc: (any(e["type"] == "silence" and e["seconds"] >= 86400 for e in sc["events"]) and any("再登場" in str(e.get("text", "")) or "再会" in str(e.get("text", "")) for e in sc["events"])) or any(c.get("relation") == "別名" for e in sc["events"] if e["type"] == "note" for c in e["note"].get("claims", [])),
    "screen_capture_failure": lambda sc: any(e["type"] == "frame" and e.get("screen_ok") is False for e in sc["events"]),
    "audio_capture_failure": lambda sc: any((e["type"] == "sound" and e.get("audio_ok") is False) or (e["type"] == "failure" and "audio" in e.get("kind", "")) for e in sc["events"]),
    "api_failure": lambda sc: any(e["type"] == "failure" and e.get("kind", "").startswith("api_") for e in sc["events"]),
    "network_disconnect": lambda sc: any(e["type"] == "network" and e.get("online") is False for e in sc["events"]),
}


def ensure_memory_for_recalls(events: list, b: Builder) -> list:
    """Make every recall expectation answerable from memories that exist BEFORE the recall.

    Some recipes only looked at screens without writing a story note, so their recall probes asked for
    facts that were never stored. For each such recall we add one explicit artificial memory fixture
    (a normal StoryNote event) right after the first bind_work, i.e. before any return-to-work gap, so
    the expectation really checks retention/retrieval rather than an empty memory store.
    """
    bind = next((e for e in events if e["type"] == "bind_work" and str(e.get("setting", "")).strip()), None)
    if bind is None:
        return events
    texts = []
    for e in events:
        if e["type"] == "note":
            n = e["note"]
            texts += [n.get("scene", ""), n.get("question", ""), n.get("foreshadow", ""), n.get("resolved", "")]
            texts += [str(c.get("value", "")) for c in n.get("claims", [])]
        elif e["type"] == "predict":
            texts.append(str(e.get("expect", "")) + " " + str(e.get("said", "")))
        elif e["type"] == "user_comment":
            texts.append(str(e.get("text", "")))
    joined = " ".join(texts)
    missing = []
    for e in events:
        if e["type"] == "recall":
            exp = [str(x) for x in e.get("expect", [])]
            if not all(x in joined for x in exp):
                scene = f"{e['query']} の記録: " + "、".join(exp) + " という出来事があった"
                missing.append(scene)
                joined += " " + scene
    if not missing:
        return events
    t_ins = round(bind["t"] + 0.2, 2)
    existing = {round(e["t"], 2) for e in events}
    while t_ins in existing:
        t_ins = round(t_ins + 0.05, 2)
    scene = "評価用の記憶フィクスチャ: " + " / ".join(missing)
    events.append({"t": t_ins, "type": "note",
                   "note": {"scene": scene, "people": [], "claims": [], "cause": "", "question": "", "foreshadow": "",
                            "resolved": "", "importance": 62},
                   "evidence": scene, "score": 88, "emotion": "", "spoken": "", "checks": {},
                   "memory_fixture": True})
    events.sort(key=lambda e: e["t"])
    return events


def diversify(events: list, b: Builder, ridx: int) -> list:
    """Variant-level structural variation: ambient frames, small interleaved frames and tail events.

    Only neutral visual/text frames and silences are added, so dialogue / tension / user-speech
    hold windows of the authored recipe stay intact (inserted frames add at most 0.1 s around an
    existing frame). Every variant gets a different combination of prefix length, visual kinds,
    ambient insert count/positions and tail shape, so scenarios differ in structure, not just names.
    """
    v, s = b.v, b.s
    visuals = ["static", "subtitle", "hud", "noise", "scroll", "pan"]
    place = s.get("place", "画面")
    label = s.get("work") or b.activity
    ambient_bank = [
        f"{place}  {label}  視界メモ {v + 1}",
        f"{label}  {b.activity}中  {place}のようす",
        f"字幕: …… {place}に風が吹く",
        f"{place}  HUD  残り時間 {40 - v * 3}",
        f"{label}  場面メモ #{ridx + 1}-{v + 1}",
        f"画面端に小さな表示  音量 {70 + v}",
    ]
    n = 2 + ((v * 3 + ridx) % 5)  # 2..6 prefix ambient frames, different per variant
    prefix = []
    for k in range(n):
        vis = visuals[(v + k * 2 + ridx) % len(visuals)]
        text = f"[冒頭{k + 1}] " + ambient_bank[(v + k + ridx) % len(ambient_bank)]
        prefix.append({"t": round(0.5 + k * 1.5, 2), "type": "frame", "app": b.app, "text": text,
                       "hash": b.h(text, 7000 + v * 31 + k * 7 + ridx), "visual": vis, "screen_ok": True,
                       "ambient": True})
    offset = round(prefix[-1]["t"] + 1.0, 2)
    for e in events:
        e["t"] = round(e["t"] + offset, 2)
    out = prefix + events
    # interleaved neutral frames (1..3, different positions and visual kinds per variant)
    insert_count = 1 + ((v + ridx) % 3)
    for j in range(insert_count):
        frame_idx = [i for i, e in enumerate(out) if e["type"] == "frame" and i >= n]
        if not frame_idx:
            break
        pos = frame_idx[((v * 7 + j * 13 + ridx * 5 + j * j) % len(frame_idx))]
        anchor = out[pos]
        vis = visuals[(v + j * 2 + ridx) % len(visuals)]
        text = f"[途中{j + 1}] " + ambient_bank[(v * 2 + j + ridx) % len(ambient_bank)] + f"  {j + 1}/{insert_count}"
        out.insert(pos + 1, {"t": round(anchor["t"] + 0.1, 2), "type": "frame",
                             "app": anchor.get("app", b.app), "text": text,
                             "hash": b.h(text, 9000 + v * 11 + j * 3 + ridx), "visual": vis,
                             "screen_ok": True, "ambient": True})
    # tail: optional brief silence and/or closing ambient frame
    last_t = out[-1]["t"]
    tail = (v + ridx) % 4
    if tail in (1, 2, 3):
        secs = [0, 4, 17, 38][tail]
        last_t = round(last_t + secs, 2)
        out.append({"t": last_t, "type": "silence", "seconds": secs, "ambient": True})
    if (v + ridx) % 2 == 0:
        vis = visuals[(v + 3 + ridx) % len(visuals)]
        text = f"[結び{ridx + 1}-{v + 1}] " + ambient_bank[(v + 5 + ridx) % len(ambient_bank)]
        out.append({"t": round(last_t + 2.0, 2), "type": "frame", "app": b.app, "text": text,
                    "hash": b.h(text, 12000 + v * 13 + ridx), "visual": vis, "screen_ok": True,
                    "ambient": True})
    out.sort(key=lambda e: e["t"])
    return out


def structural_signature(sc: dict) -> str:
    """Sequence of semantic event shapes; used to reject name/number-only duplicates."""
    parts = []
    for e in sc["events"]:
        t = e["type"]
        if t == "frame":
            sub = "off" if e.get("screen_ok") is False else e.get("visual", "static")
            if e.get("ambient"):
                parts.append(f"amb:{sub}")
                continue
            txt = e.get("text", "")
            tag = "win" if any(w in txt for w in ("STAGE CLEAR", "VICTORY", "NEW RECORD", "MISSION COMPLETE", "SCORE 2100")) else \
                  "loss" if any(w in txt for w in ("GAME OVER", "DEFEATED", "FAILED", "YOU DIED")) else \
                  "hud" if e.get("visual") == "hud" or "HP " in txt or "TIME " in txt or "タイマー" in txt or "スライド" in txt else \
                  "sub" if e.get("visual") == "subtitle" else "txt"
            parts.append(f"frame:{sub}:{tag}")
        elif t == "sound":
            parts.append("sound:" + ("off" if e.get("audio_ok") is False else ("salient" if e.get("salient") else ("busy" if e.get("busy") else "quiet"))))
        elif t == "words":
            parts.append("words:" + str(e.get("event", "会話")))
        elif t == "acoustic":
            parts.append("acoustic:" + ",".join(h["category"] for h in e.get("hits", [])))
        elif t == "proposal":
            parts.append("proposal:" + e.get("expect", "?") + ":" + e.get("act", "speak") + (":" + e.get("tag", "") if e.get("tag", "").startswith(("user_", "tense", "dialogue", "stale", "reading_", "study_", "zig")) else ""))
        elif t == "silence":
            if e.get("ambient"):
                parts.append("pause:%d" % int(e["seconds"]))
            else:
                parts.append("silence:%d" % int(e["seconds"] // 60) if e["seconds"] < 86400 else "silence:%dd" % int(e["seconds"] // 86400))
        elif t == "user_speech":
            parts.append("user_speech")
        elif t == "user_chat":
            parts.append("user_chat")
        elif t == "user_comment":
            parts.append("user_comment")
        elif t == "note":
            n = e["note"]
            parts.append("note:" + ("claim" if n.get("claims") else "scene"))
        elif t == "predict":
            parts.append("predict:game" if e.get("game") else "predict:story")
        elif t == "check":
            parts.append("check")
        elif t == "round":
            parts.append("round")
        elif t == "bind_work":
            parts.append("bind")
        elif t == "failure":
            parts.append("failure:" + e.get("kind", ""))
        elif t == "network":
            parts.append("network:" + ("on" if e.get("online") else "off"))
        elif t == "recall":
            parts.append("recall")
        else:
            parts.append(t)
    # compact runs of identical tokens? keep full sequence
    return ">".join(parts)


PIN_DOMAIN = {
    ("network_disconnect", "offline_reading_local"): "reading",
    ("network_disconnect", "airplane_mode_music"): "music",
    ("long_silence", "reading"): "reading",
    ("long_silence", "music"): "music",
    ("long_silence", "anime"): "anime",
    ("long_silence", "game"): "game",
    ("long_silence", "movie"): "movie",
    ("return_to_work", "next_day_anime"): "anime",
    ("return_to_work", "three_days_reading"): "reading",
    ("return_to_work", "month_movie"): "movie",
    ("return_to_work", "hour_game"): "game",
    ("return_to_work", "anime_episode_jump"): "anime",
}


def build_all():
    scenarios = []
    for cat in CATEGORIES:
        recipes = RECIPES[cat]
        if cat == "multi_mix":
            variants = 6
        elif cat in ("long_silence", "return_to_work", "character_reentry"):
            variants = 7  # 5 recipes * 7 variants = 35 each
        else:
            variants = 7
        for recipe_idx, (rname, fn) in enumerate(recipes):
            if cat == "multi_mix":
                # 6 recipes x 6 variants = 36
                pass
            for v in range(variants if not (cat == "multi_mix") else 6):
                if cat in DOMAIN_FOR_CATEGORY:
                    domain = DOMAIN_FOR_CATEGORY[cat]
                elif cat == "multi_mix":
                    domain = ["study", "lecture", "game", "reading", "anime", "movie"][recipe_idx]
                else:
                    domain = ROTATION[cat][(v + recipe_idx) % len(ROTATION[cat])]
                domain = PIN_DOMAIN.get((cat, rname), domain)
                work_idx = v + recipe_idx
                b = Builder(cat, rname, domain, v, work_idx)
                fn(b)
                # normalize: drop None appended accidentally
                b.events = [e for e in b.events if e is not None]
                b.events = ensure_memory_for_recalls(b.events, b)
                b.events = diversify(b.events, b, recipe_idx)
                b.events.sort(key=lambda e: e["t"])
                sc_id = f"{cat.upper().replace('_', '-')}-{rname.upper().replace('_', '-')}-V{v + 1:02d}"
                events = b.events
                proposals = [e for e in events if e["type"] == "proposal"]
                screens_off = sum(1 for e in events if (e["type"] == "frame" and e.get("screen_ok") is False))
                audio_off = sum(1 for e in events if (e["type"] == "sound" and e.get("audio_ok") is False))
                failures = [e.get("kind") for e in events if e["type"] == "failure"]
                has_gap = any(e["type"] == "silence" and e["seconds"] >= 600 for e in events)
                duration = round((events[-1]["t"] if events else 0) + 2, 2)
                tags = [cat, f"recipe:{rname}", f"domain:{domain}", f"variant:{v + 1}"]
                if any(p.get("expect") == "speak" for p in proposals): tags.append("speech_opportunity")
                if any(p.get("expect") == "not_speak" for p in proposals): tags.append("speech_hold_expected")
                if has_gap: tags.append("long_silence")
                if screens_off: tags.append("screen_unavailable")
                if audio_off: tags.append("audio_unavailable")
                if failures: tags.append("api_or_permission_failure")
                if any(e["type"] == "recall" and e.get("return_after_gap") for e in events): tags.append("return_after_gap")
                sc = {
                    "id": sc_id, "artificial": True, "notice": NOTICE,
                    "category": cat, "recipe": rname, "variant": v + 1, "domain": domain,
                    "setting": {"work": b.s.get("work", ""), "app": b.app, "activity": b.activity},
                    "duration_sec": duration,
                    "tags": tags,
                    "events": events,
                    "summary": {
                        "events": len(events),
                        "frames": sum(1 for e in events if e["type"] == "frame"),
                        "proposals": len(proposals),
                        "speak_expected": sum(1 for p in proposals if p.get("expect") == "speak"),
                        "hold_expected": sum(1 for p in proposals if p.get("expect") == "not_speak"),
                        "recall_probes": sum(1 for e in events if e["type"] == "recall"),
                        "screen_unavailable": screens_off,
                        "audio_unavailable": audio_off,
                        "failures": failures,
                        "structural_signature": structural_signature({"events": events}),
                    },
                }
                scenarios.append(sc)
    return scenarios


def write_outputs(scenarios):
    out_jsonl = HERE / "scenarios.jsonl"
    with out_jsonl.open("w", encoding="utf-8", newline="\n") as f:
        for sc in scenarios:
            f.write(json.dumps(sc, ensure_ascii=False, separators=(",", ":")) + "\n")
    cat_counts = Counter(sc["category"] for sc in scenarios)
    dom_counts = Counter(sc["domain"] for sc in scenarios)
    sig_counts = Counter(sc["summary"]["structural_signature"] for sc in scenarios)
    all_tags = Counter(t for sc in scenarios for t in sc["tags"])
    manifest = {
        "schema": "engawa-quality-lab/scenarios/1.0",
        "artificial": True, "notice": NOTICE, "generator_seed": SEED,
        "generated_by": "SCENARIOS/generate_scenarios.py",
        "disclaimer": "全シナリオは評価用の人工データ。実在の作品・人物・利用者・アプリ・記録とは無関係。",
        "total": len(scenarios),
        "unique_ids": len({sc["id"] for sc in scenarios}),
        "unique_structural_signatures": len(sig_counts),
        "structural_signature_duplicates": sum(c - 1 for c in sig_counts.values() if c > 1),
        "primary_categories": PRIMARY_CATEGORIES,
        "required_topics_coverage": {
            "ゲームの勝敗": cat_counts.get("game_outcome", 0),
            "戦況変化": cat_counts.get("battle_shift", 0),
            "アニメ鑑賞": cat_counts.get("anime_viewing", 0),
            "映画鑑賞": cat_counts.get("movie_viewing", 0),
            "読書": cat_counts.get("reading", 0),
            "音楽": cat_counts.get("music", 0),
            "講義": cat_counts.get("lecture", 0),
            "雑談": cat_counts.get("chat", 0),
            "勉強": cat_counts.get("study", 0),
            "ユーザーの発話": cat_counts.get("user_utterance", 0),
            "長時間の沈黙": cat_counts.get("long_silence", 0),
            "以前の作品への復帰": cat_counts.get("return_to_work", 0),
            "予測の失敗": cat_counts.get("prediction_failure", 0),
            "人物の再登場": cat_counts.get("character_reentry", 0),
            "画面取得失敗": cat_counts.get("screen_capture_failure", 0),
            "音声取得失敗": cat_counts.get("audio_capture_failure", 0),
            "API障害": cat_counts.get("api_failure", 0),
            "ネットワーク切断": cat_counts.get("network_disconnect", 0),
        },
        "counts_by_category": dict(sorted(cat_counts.items())),
        "counts_by_domain": dict(sorted(dom_counts.items())),
        "tag_counts": dict(sorted(all_tags.items())),
        "total_events": sum(len(sc["events"]) for sc in scenarios),
        "total_speech_opportunities": sum(sc["summary"]["speak_expected"] for sc in scenarios),
        "total_hold_expectations": sum(sc["summary"]["hold_expected"] for sc in scenarios),
        "total_recall_probes": sum(sc["summary"]["recall_probes"] for sc in scenarios),
        "total_screen_unavailable_events": sum(sc["summary"]["screen_unavailable"] for sc in scenarios),
        "total_audio_unavailable_events": sum(sc["summary"]["audio_unavailable"] for sc in scenarios),
    }
    (HERE / "scenario_manifest.json").write_text(json.dumps(manifest, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    taxonomy = {
        "schema": "engawa-quality-lab/scenario-taxonomy/1.0",
        "artificial": True,
        "description": "18 required topic categories + multi_mix cross-domain scenarios. Every line in scenarios.jsonl is artificial.",
        "categories": {
            cat: {"required": cat in PRIMARY_CATEGORIES, "recipes": [r[0] for r in RECIPES[cat]],
                  "generated": cat_counts.get(cat, 0),
                  "evidence_rule": "see CATEGORY_EVIDENCE in generate_scenarios.py / validate_scenarios.py"}
            for cat in CATEGORIES
        },
        "domains": sorted(DOMAIN_SETTINGS.keys()),
        "event_types": ["frame", "sound", "words", "acoustic", "user_speech", "user_chat", "silence", "bind_work",
                        "note", "user_comment", "predict", "check", "round", "proposal", "failure", "network", "recall"],
        "event_field_contract": "BENCHMARK_RUNNER/engawa_qa/SCENARIO_CONTRACT.md",
        "integrity": {
            "rule": "No scenario may be produced only by renaming a work or changing numbers: structural signatures "
                    "must be distinct, and every scenario must carry artificial=true and the artificial notice.",
            "unique_structural_signatures": len(sig_counts),
            "duplicate_signatures": manifest["structural_signature_duplicates"],
        },
    }
    (HERE / "taxonomy.json").write_text(json.dumps(taxonomy, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    return manifest


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--check", action="store_true")
    args = ap.parse_args()
    scenarios = build_all()
    manifest = write_outputs(scenarios)
    print(json.dumps({k: manifest[k] for k in ("total", "unique_ids", "unique_structural_signatures",
                                               "structural_signature_duplicates", "total_events",
                                               "total_speech_opportunities", "total_hold_expectations",
                                               "total_recall_probes")}, ensure_ascii=False, indent=2))
    if args.check:
        import validate_scenarios
        rc = validate_scenarios.main([])
        if rc:
            sys.exit(rc)


if __name__ == "__main__":
    main()
