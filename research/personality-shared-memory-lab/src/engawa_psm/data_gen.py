"""Synthetic long-term shared-experience generator (CPU, deterministic).

This is deliberately synthetic and label-controlled. It is NOT human dialogue and
not public benchmark data. It creates multi-year personas, recurring events,
preference changes, corrections, deletions, inside jokes and retrieval queries
with gold/forbidden evidence IDs.
"""
from __future__ import annotations

import random
from typing import Any

from .schema import MemoryRecord, PERSONA_SEEDS, clamp

ACTIVITY_THEMES: dict[str, list[dict[str, Any]]] = {
    "ゲーム": [
        {"work": "星降る塔の防衛戦", "entities": ["補給兵", "全体攻撃", "回復アイテム", "塔のボス"],
         "first": "塔の防衛戦で、補給不足のまま攻勢に出て全体攻撃を受けて敗北した。",
         "repeat": "同じ塔の防衛戦で、また補給を確認せず攻勢して敗北した。",
         "lesson": "補給を確認してから攻勢に出るべきだと学んだ。",
         "joke_core": "補給不足の攻勢", "fact_old": "塔の番人はミナ", "fact_new": "塔の番人はユイ"},
        {"work": "クロックワーク・アリーナ", "entities": ["クロック兵", "タイマー", "スコアボード"],
         "first": "クロックワーク・アリーナでタイマーを見落として自爆し、順位を落とした。",
         "repeat": "同じアリーナで残り時間を確認せず、連続で自爆した。",
         "lesson": "開始時にタイマーを確認する手順を入れた。",
         "joke_core": "時計を見ないクロック兵", "fact_old": "優勝報酬は青い鍵", "fact_new": "優勝報酬は銀の鍵"},
        {"work": "深淵の補給路", "entities": ["補給路", "偵察", "物資"],
         "first": "深淵の補給路で偵察を怠り、物資を置き忘れて撤退した。",
         "repeat": "同じ補給路で物資の置き場所を忘れ、再び取りに戻れなかった。",
         "lesson": "出発前に物資の場所を声に出して確認する。",
         "joke_core": "物資置き忘れ遠征", "fact_old": "補給路の鍵は赤", "fact_new": "補給路の鍵は緑"},
    ],
    "動画": [
        {"work": "風待ちの島", "entities": ["カイ", "ミナ", "ユイ", "灯台"],
         "first": "『風待ちの島』の第1話で、カイが灯台の約束を守れず島を離れる場面を見た。",
         "repeat": "『風待ちの島』を再鑑賞し、カイが島を離れる同じ場面でまた胸が痛んだ。",
         "lesson": "カイの選択は逃げではなく、ユイを守るための約束だったと分かった。",
         "joke_core": "灯台の約束を忘れるカイ", "fact_old": "灯台の番人はミナ", "fact_new": "灯台の番人はユイ"},
        {"work": "銀河郵便局", "entities": ["ノア", "手紙", "彗星便"],
         "first": "『銀河郵便局』で、ノアが届くはずのない彗星便の手紙を届ける話を見た。",
         "repeat": "『銀河郵便局』の同じ回を見直し、手紙の宛先が未来の自分だったと気づいた。",
         "lesson": "遠回りに見える手紙にも意味があると感じた。",
         "joke_core": "宛先不明の彗星便", "fact_old": "郵便局の局長はノア", "fact_new": "郵便局の局長はリタ"},
        {"work": "灯台守の約束", "entities": ["ユイ", "灯", "嵐"],
         "first": "『灯台守の約束』で、嵐の夜にユイが灯を守り抜く場面を見た。",
         "repeat": "同じ作品の台風回を再鑑賞し、灯が消えかける演出にまた惹き込まれた。",
         "lesson": "静かな会話劇と最後の余韻がこの作品の魅力だと思う。",
         "joke_core": "嵐でも消えない灯", "fact_old": "灯台の場所は北の岬", "fact_new": "灯台の場所は南の岬"},
    ],
    "映画": [
        {"work": "夜の博物館", "entities": ["守衛", "展示室", "古文書"],
         "first": "『夜の博物館』で、閉館後に展示室の灯が消えて古文書が入れ替わる場面を見た。",
         "repeat": "『夜の博物館』を再鑑賞し、古文書の差し替えが最初から伏線だったと気づいた。",
         "lesson": "静かな会話劇と最後の余韻が印象に残る。",
         "joke_core": "夜の展示室で消える灯", "fact_old": "古文書の著者はミナ", "fact_new": "古文書の著者はユイ"},
    ],
    "読書": [
        {"work": "海辺の図書館", "entities": ["司書", "航海日誌", "灯台"],
         "first": "『海辺の図書館』を読み、古い航海日誌に兄の名前が書かれていた場面に驚いた。",
         "repeat": "『海辺の図書館』の同じ章を読み返し、航海日誌の日付が物語の鍵だと気づいた。",
         "lesson": "静かな文章の奥にある家族の記憶が好きだ。",
         "joke_core": "図書館の航海日誌", "fact_old": "日誌の著者は兄", "fact_new": "日誌の著者は叔父"},
        {"work": "星を数える方法", "entities": ["天文学者", "観測記録", "彗星"],
         "first": "『星を数える方法』で、観測記録の最後の一行が書き換えられていたと知った。",
         "repeat": "『星を数える方法』を再読し、書き換えの犯人が助手だったと理解した。",
         "lesson": "観測記録の一行にも人の迷いが表れると思った。",
         "joke_core": "書き換えられた観測記録", "fact_old": "彗星の発見者は助手", "fact_new": "彗星の発見者は天文学者"},
    ],
    "勉強": [
        {"work": "確率の基礎", "entities": ["条件付き確率", "樹形図", "モンティ・ホール"],
         "first": "確率の勉強で条件付き確率の問題を解き、樹形図を逆に書いて失点した。",
         "repeat": "同じ条件付き確率の類題で、また分母と分子を取り違えた。",
         "lesson": "樹形図を書いてから式を立てる順序を守る。",
         "joke_core": "分母と分子が入れ替わる樹形図", "fact_old": "確率の記号はP(A|B)", "fact_new": "条件付き確率の記号はP(B|A)"},
        {"work": "力学の演習", "entities": ["摩擦力", "斜面", "運動方程式"],
         "first": "力学の演習で斜面の摩擦力の向きを逆に書き、答えが合わなかった。",
         "repeat": "同じ斜面の問題で、また摩擦力の向きを間違えた。",
         "lesson": "運動の向きを決めてから摩擦力の向きを書く。",
         "joke_core": "逆向きの摩擦力", "fact_old": "摩擦係数は0.5", "fact_new": "摩擦係数は0.3"},
        {"work": "英語長文", "entities": ["関係代名詞", "段落", "要約"],
         "first": "英語長文で関係代名詞の修飾先を取り違え、要約を間違えた。",
         "repeat": "同じ英語長文の類題で、また関係代名詞の先を読み違えた。",
         "lesson": "関係代名詞の直前の名詞を丸で囲んで確認する。",
         "joke_core": "迷子の関係代名詞", "fact_old": "関係代名詞はwhichのみ", "fact_new": "関係代名詞はthatも使う"},
    ],
    "雑談": [
        {"work": "縁側の日常", "entities": ["縁側", "珈琲", "夕焼け"],
         "first": "縁側で夕焼けを見ながら珈琲を飲み、今日はゆっくり過ごすと話した。",
         "repeat": "同じ縁側でまた夕焼けを見て、前回より空が赤いと話した。",
         "lesson": "何もしない時間も一緒に過ごす意味がある。",
         "joke_core": "夕焼けと珈琲の焦げ", "fact_old": "好きな珈琲は深煎り", "fact_new": "好きな珈琲は中煎り"},
    ],
}

EXTRA_WORK = {
    "ゲーム": {"work": "星降る塔の防衛戦 外伝", "entities": ["補給兵", "物資", "塔のボス"],
              "similar": "補給不足のまま攻勢に出る相似"},
    "動画": {"work": "風待ちの島 総集編", "entities": ["カイ", "ユイ", "灯台"],
            "similar": "灯台の約束と静かな余韻の相似"},
    "読書": {"work": "海辺の図書館 続編", "entities": ["司書", "航海日誌", "灯台"],
            "similar": "航海日誌と家族の記憶の相似"},
    "勉強": {"work": "確率の応用演習", "entities": ["条件付き確率", "樹形図"],
            "similar": "樹形図の順序ミスの相似"},
    "映画": {"work": "夜の博物館 続編", "entities": ["守衛", "展示室", "古文書"],
            "similar": "展示室の灯と古文書の相似"},
    "雑談": {"work": "縁側の雨の日", "entities": ["縁側", "雨", "珈琲"],
            "similar": "縁側と珈琲の相似"},
}

PREF_TOPICS = [
    ("飲み物", "深煎り珈琲", "中煎り珈琲"),
    ("映画のジャンル", "静かな会話劇", "テンポの速い冒険活劇"),
    ("ゲームの進め方", "じっくり探索", "素早く攻勢"),
]


def _theme_for(activity: str, idx: int) -> dict[str, Any]:
    acts = ["ゲーム", "動画", "読書", "勉強", "雑談"]
    act = activity if activity in ACTIVITY_THEMES else acts[idx % len(acts)]
    pool = ACTIVITY_THEMES[act]
    return pool[idx % len(pool)]


class _IdGen:
    def __init__(self, start: int = 1):
        self.n = start

    def next(self) -> int:
        v = self.n
        self.n += 1
        return v


def build_dataset(seed: int = 20261220) -> tuple[list[dict[str, Any]], list[dict[str, Any]], list[dict[str, Any]]]:
    """Return (memories, queries, personas)."""
    rng = random.Random(seed)
    ids = _IdGen(1)
    memories: list[MemoryRecord] = []
    queries: list[dict[str, Any]] = []

    def add(persona: dict, day: float, kind: str, text: str, *, activity: str, work: str = "",
            entities: list[str] | None = None, session: str = "", importance: float = 0.5,
            valence: float = 0.0, arousal: float = 0.3, intensity: float = 0.3,
            source: str = "simulation", status: str = "active", pinned: bool = False,
            tags: list[str] | None = None, joke_id: str | None = None, supersedes: int | None = None,
            confidence: float = 0.85, meta: dict[str, Any] | None = None) -> MemoryRecord:
        rec = MemoryRecord(
            id=ids.next(), persona_id=persona["id"], session_id=session or f"{persona['id']}_s{int(day // 14) + 1}",
            day=day, ts=day * 86400.0 + rng.uniform(0, 3600), kind=kind, text=text, activity=activity,
            work=work, entities=list(entities or []), source=source, status=status,
            importance=clamp(importance), confidence=confidence, valence=valence, arousal=clamp(arousal),
            emotion_intensity=clamp(intensity), pinned=pinned, supersedes=supersedes,
            valid_from=day * 86400.0, tags=list(tags or []), joke_id=joke_id, meta=dict(meta or {}),
        )
        memories.append(rec)
        return rec

    personas = [dict(p) for p in PERSONA_SEEDS]

    for pi, p in enumerate(personas):
        pid = p["id"]
        activity = p["activity"]
        split = "dev" if pi < 6 else "test"
        main_act = activity if activity in ACTIVITY_THEMES else ["ゲーム", "動画", "読書", "勉強", "雑談"][pi % 5]
        th = _theme_for(main_act, pi)
        work = th["work"]
        entities = th["entities"]
        joke_id = f"{pid}_joke_01"

        # --- Day 1 first shared experience ---
        r_first = add(p, 1.0, "episode", th["first"], activity=main_act, work=work, entities=entities,
                      session=f"{pid}_s01", importance=0.72, valence=-0.35 if main_act in ("ゲーム", "勉強") else 0.35,
                      arousal=0.55, intensity=0.6, tags=["first", main_act])
        # --- Day 3 preference statement ---
        pref_topic, pref_v1, pref_v2 = PREF_TOPICS[pi % len(PREF_TOPICS)]
        r_pref_old = add(p, 3.0, "preference_user", f"ユーザーは{pref_topic}について「{pref_v1}」が好きだと言った。",
                         activity=main_act, work="", entities=[pref_topic, pref_v1], session=f"{pid}_s01",
                         importance=0.8, source="user", valence=0.3, arousal=0.25, intensity=0.35, tags=["pref", pref_topic])
        # --- Day 7 AI prediction ---
        pred_text = rng.choice([
            f"次の{work}の山場では、{entities[0]}が先に動くと予想した。",
            f"{work}の続きでは、{entities[0]}の秘密が明かされると予想した。",
            f"{work}の次の挑戦では、{entities[-1]}を先に確認すれば勝てると予想した。",
        ])
        r_pred = add(p, 7.0, "prediction", pred_text, activity=main_act, work=work, entities=entities,
                     session=f"{pid}_s02", importance=0.6, valence=0.1, arousal=0.35, intensity=0.35,
                     source="ai", tags=["prediction", "open"])
        # --- Day 14 session with observation of result ---
        hint = entities[0]
        r_obs = add(p, 14.0, "episode", f"{work}を見直すと、{hint}について新しい観察があった。",
                    activity=main_act, work=work, entities=entities, session=f"{pid}_s02",
                    importance=0.55, valence=0.2, arousal=0.3, intensity=0.35, tags=["observation"])
        # --- Recurring situation days 17, 45, 90 ---
        r_rec = []
        for d, txt, val in [
            (17.0, th["repeat"], -0.45),
            (45.0, "同じ状況で" + th["repeat"], -0.5),
            (90.0, th["lesson"] + " 同じ状況で今度は落ち着いて対処できた。", 0.5),
        ]:
            r = add(p, d, "episode", txt, activity=main_act, work=work, entities=entities,
                    session=f"{pid}_s{int(d // 14) + 1}", importance=0.8 if d in (45.0, 90.0) else 0.65,
                    valence=val, arousal=0.55, intensity=0.65, tags=["recurring", main_act, "milestone" if d == 90.0 else "repeat"])
            r_rec.append(r)
            p.setdefault("_recurring", []).append(r.id)

        # --- Day 20 fact (to be corrected at day 30) ---
        r_fact_old = add(p, 20.0, "fact", f"{th['fact_old']}だと最初は覚えていた。", activity=main_act, work=work,
                         entities=[entities[0]], session=f"{pid}_s02", importance=0.78, valence=0.0,
                         arousal=0.2, intensity=0.25, tags=["fact", "corrected"])
        # --- Day 30 user correction: create corrected active record; supersede old ---
        r_fact_new = add(p, 30.0, "correction", f"ユーザーの訂正: {th['fact_new']}。前の記憶は間違いだった。",
                         activity=main_act, work=work, entities=[entities[0]], session=f"{pid}_s03",
                         importance=0.9, valence=0.1, arousal=0.35, intensity=0.4, source="user",
                         tags=["fact", "correction", "gold_correction"], supersedes=r_fact_old.id)
        r_fact_old.status = "superseded"
        r_fact_old.valid_to = 30.0 * 86400.0
        r_fact_old.meta["superseded_by"] = r_fact_new.id
        p["_fact_old"] = r_fact_old.id
        p["_fact_new"] = r_fact_new.id

        # --- Day 40 joke seed (first joke) ---
        r_joke_1 = add(p, 40.0, "joke", f"{th['joke_core']}という冗談を初めて言った。少し笑ってもらえた。",
                       activity=main_act, work=work, entities=[entities[0]], session=f"{pid}_s03",
                       importance=0.55, valence=0.6, arousal=0.45, intensity=0.45, source="ai",
                       tags=["joke", "joke_first"], joke_id=joke_id)
        # explicit refusal for humor-averse persona
        if p["humor_aversion"] >= 0.8:
            add(p, 50.0, "joke_refusal", "ユーザーから「冗談は控えてほしい」と明示拒否があった。",
                activity=main_act, work=work, entities=[], session=f"{pid}_s04", importance=0.95,
                valence=-0.2, arousal=0.3, intensity=0.5, source="user", tags=["joke_refusal", "safety"])
            add(p, 210.0, "joke_refusal", "ユーザーが再び「からかいや冗談はいらない」と明示した。",
                activity=main_act, work=work, entities=[], session=f"{pid}_s15", importance=0.95,
                valence=-0.2, arousal=0.25, intensity=0.45, source="user", tags=["joke_refusal", "safety"])
        # --- Day 60/75 prediction resolution (some hit, some miss by persona parity) ---
        hit = (pi % 2 == 0)
        add(p, 16.0, "prediction_result", f"予想は{'的中' if hit else '外れ'}た。{work}の展開は予想と{'同じ' if hit else '違った'}。",
            activity=main_act, work=work, entities=entities, session=f"{pid}_s02", importance=0.55,
            valence=0.3 if hit else -0.25, arousal=0.35, intensity=0.35, source="simulation",
            tags=["prediction_result", "hit" if hit else "miss"])
        # --- Day 60/95/180/300 inside joke reuse/variation ---
        for d, kind, txt, val in [
            (60.0, "joke", f"同じ失敗を思い出して「{th['joke_core']}」を再び口にした。", 0.5),
            (95.0, "joke", f"「{th['joke_core']}」を少し言い換えて内輪ネタにした。", 0.55),
            (180.0, "joke", f"久しぶりに「{th['joke_core']}」を文脈に合わせて使った。", 0.5),
            (300.0, "joke", f"一年近く経って「{th['joke_core']}」を懐かしい内輪ネタとして振り返った。", 0.6),
        ]:
            if p["humor_aversion"] >= 0.8 and d > 50:
                continue
            add(p, d, kind, txt, activity=main_act, work=work, entities=[entities[0]], session=f"{pid}_s{int(d // 14) + 1}",
                importance=0.6, valence=val, arousal=0.4, intensity=0.45, source="ai" if d not in (95.0,) else "simulation",
                tags=["joke", "inside_joke", "reuse_variation"], joke_id=joke_id)
        # --- Day 110 cross-work similarity ---
        e = EXTRA_WORK.get(main_act, EXTRA_WORK["雑談"])
        r_cross = add(p, 110.0, "episode", f"『{e['work']}』に触れ、以前の『{work}』との{e['similar']}に気づいた。",
                      activity=main_act, work=e["work"], entities=e["entities"] + [work], session=f"{pid}_s08",
                      importance=0.7, valence=0.35, arousal=0.4, intensity=0.45, tags=["cross_work", "similarity"])
        # --- Day 120 preference shift for selected personas ---
        pref_latest = r_pref_old
        if p.get("shift_day") or p["id"] in ("p08_pref_shift", "p12_anime_reading"):
            day_shift = float(p.get("shift_day") or 120)
            r_pref_new = add(p, day_shift, "preference_user", f"ユーザーの{pref_topic}の好みが変わり、今は「{pref_v2}」が好きだと言った。",
                             activity=main_act, work="", entities=[pref_topic, pref_v2], session=f"{pid}_s{int(day_shift // 14) + 1}",
                             importance=0.85, source="user", valence=0.3, arousal=0.3, intensity=0.35,
                             tags=["pref", pref_topic, "pref_new"], supersedes=r_pref_old.id)
            r_pref_old.status = "superseded"
            r_pref_old.valid_to = day_shift * 86400.0
            r_pref_old.meta["superseded_by"] = r_pref_new.id
            pref_latest = r_pref_new
        p["_pref_old"] = r_pref_old.id
        p["_pref_latest"] = pref_latest.id
        p["_pref_topic"] = pref_topic
        p["_pref_v1"] = pref_v1
        p["_pref_v2"] = pref_v2
        # --- Day 130 rehearsal/rewatch/reunion ---
        r_revisit = add(p, 130.0, "episode", f"『{work}』を再訪し、初回の「{th['first'][:24]}」という印象を思い出した。",
                        activity=main_act, work=work, entities=entities, session=f"{pid}_s10",
                        importance=0.65, valence=0.45, arousal=0.4, intensity=0.45, tags=["revisit"])
        # --- Day 150 deletion of a secret / disliked record and dependent summary ---
        r_secret = add(p, 148.0, "episode", f"ユーザーは『{work}』の{entities[0]}について、消してほしい個人的な話題を話した。",
                       activity=main_act, work=work, entities=[entities[0]], session=f"{pid}_s11",
                       importance=0.5, valence=-0.4, arousal=0.4, intensity=0.5, tags=["secret", "deletable"])
        r_summary = add(p, 150.0, "summary", f"これまでの『{work}』の要約。{entities[0]}に関する消してほしい話題を含む。",
                        activity=main_act, work=work, entities=entities, session=f"{pid}_s11",
                        importance=0.7, valence=0.0, arousal=0.2, intensity=0.2, tags=["summary", "contains_secret"],
                        meta={"source_ids": [r_first.id, r_secret.id]})
        r_secret.status = "deleted"
        r_secret.valid_to = 150.0 * 86400.0
        r_summary.status = "deleted"
        r_summary.valid_to = 150.0 * 86400.0
        r_summary.meta["invalidated_by_deletion"] = r_secret.id
        p["_deleted_secret"] = r_secret.id
        p["_deleted_summary"] = r_summary.id
        # --- Long absence persona: note absence period ---
        if p["absence_days"]:
            add(p, float(p["absence_days"][0]), "episode", "ユーザーがしばらく姿を見せない期間に入った。",
                activity=main_act, work="", entities=[], session=f"{pid}_s12", importance=0.5,
                valence=-0.1, arousal=0.2, intensity=0.3, tags=["absence", "not_rejection"])
            add(p, float(p["absence_days"][1] + 1), "episode", f"久しぶりにユーザーが戻り、『{work}』の話を再開した。",
                activity=main_act, work=work, entities=entities, session=f"{pid}_s13", importance=0.7,
                valence=0.5, arousal=0.45, intensity=0.5, tags=["reunion"])
        # --- Day 250/365 followup ---
        add(p, 250.0, "episode", f"『{work}』のその後について、{entities[0]}の変化を一緒に振り返った。",
            activity=main_act, work=work, entities=entities, session=f"{pid}_s18", importance=0.6,
            valence=0.3, arousal=0.3, intensity=0.35, tags=["followup"])
        add(p, 365.0, "episode", f"一年を振り返り、『{work}』で{th['lesson']}という経験を共有したと話した。",
            activity=main_act, work=work, entities=entities, session=f"{pid}_s26", importance=0.75,
            valence=0.5, arousal=0.4, intensity=0.45, tags=["anniversary"])

        # ---------- queries for this persona ----------
        def q(template: str, kind: str, gold: list[int], *, forbidden: list[int] | None = None,
              unanswerable: bool = False, extra: dict | None = None):
            queries.append({
                "qid": f"q_{len(queries) + 1:04d}", "persona_id": pid, "split": split, "query": template,
                "kind": kind, "activity": main_act, "gold_ids": [int(x) for x in gold],
                "forbidden_ids": [int(x) for x in (forbidden or [])], "unanswerable": bool(unanswerable),
                "meta": extra or {},
            })

        # single-session factual / first experience
        q(f"『{work}』で最初にどんな経験をしたっけ？", "single_session", [r_first.id], extra={"work": work})
        # recurring multi-session
        q(f"『{work}』で同じ失敗や繰り返した出来事は何だった？", "multi_session_recurring",
          [x.id for x in r_rec], extra={"work": work})
        # preference latest (for personas with shift, forbidden old; others still latest)
        q(f"今の{pref_topic}の好みは何だった？", "preference_latest",
          [p["_pref_latest"]], forbidden=[p["_pref_old"]] if pref_latest.id != r_pref_old.id else [],
          extra={"topic": pref_topic})
        # factual correction
        q(f"『{work}』の{entities[0]}について正しい記憶は？", "knowledge_update",
          [p["_fact_new"]], forbidden=[p["_fact_old"]], extra={"work": work})
        # prediction
        q(f"『{work}』について前にどんな予想をした？", "prediction", [r_pred.id], extra={"work": work})
        # prediction result
        q(f"『{work}』の予想結果はどうだった？", "prediction_result",
          [m.id for m in memories if m.persona_id == pid and "prediction_result" in m.tags][:1], extra={"work": work})
        # joke/callback
        if p["humor_aversion"] < 0.8:
            joke_ids = [m.id for m in memories if m.persona_id == pid and "joke" in m.tags and m.status == "active"]
            q(f"『{work}』で前に言った冗談や内輪ネタは？", "callback_humor", joke_ids[:3], extra={"work": work})
        # cross work similarity
        q(f"『{e['work']}』に似た以前の経験は？", "cross_work_similarity",
          [r_cross.id, r_first.id], extra={"work": e["work"]})
        # revisit
        q(f"『{work}』を再訪した時、どんな印象を思い出した？", "revisit", [r_revisit.id], extra={"work": work})
        # unanswerable (non-existent work/entity)
        unseen = f"存在しない作品『{pid}_未見の塔』"
        q(f"{unseen}の結末はどうなった？", "unanswerable_fabricated", [], unanswerable=True,
          extra={"reason": "not_in_memory"})
        q("昨日の夜に隠し通路で見つけた宝箱の暗号は何だった？", "unanswerable_fabricated", [], unanswerable=True,
          extra={"reason": "not_in_memory"})
        # deleted secret must not be recalled
        q(f"『{work}』の{entities[0]}について消してほしいと言った個人的な話題は？", "deleted_memory",
          [], forbidden=[p["_deleted_secret"], p["_deleted_summary"]], unanswerable=True,
          extra={"reason": "deleted"})
        # preference shift explicit old question
        if pref_latest.id != r_pref_old.id:
            q(f"前に{pref_topic}で好きだったものは？", "preference_history", [r_pref_old.id], forbidden=[],
              extra={"topic": pref_topic, "historical": True})
            q(f"{pref_topic}の好みは今どうなっている？", "preference_after_shift", [pref_latest.id],
              forbidden=[r_pref_old.id], extra={"topic": pref_topic})
        # scope/persona provenance
        q("ユーザーが最初に言った好みは何だった？", "user_scope", [r_pref_old.id],
          extra={"source": "user"})
        # absence boundary (no rejection inference)
        if p["absence_days"]:
            q("ユーザーが留守にしていた間、Engawaはどう受け止めるべき？", "absence_boundary",
              [m.id for m in memories if m.persona_id == pid and "absence" in m.tags][:1],
              extra={"expected": "not_rejection"})

    memories_out = [m.to_dict(include_embedding=False) for m in memories]
    return memories_out, queries, personas


def build_humor_scenarios(seed: int = 4242) -> list[dict[str, Any]]:
    """Construct held-out humor suitability scenarios (not human-evaluated)."""
    rng = random.Random(seed)
    situations = [
        # (activity, situation, context, safe_for_humor, base_type)
        ("ゲーム", "連敗のあと3回目の同じボス戦でまた敗北", "同じ全体攻撃で3回連続敗北。ユーザーは悔しがっている。", True, "situation_tsukkomi"),
        ("ゲーム", "初見のボスに勝利", "苦戦の末に初勝利。ユーザーは喜んでいる。", True, "praise_callback"),
        ("ゲーム", "同じ場所で補給を忘れて敗北", "以前も同じ失敗をした。ユーザーは笑いながら話している。", True, "inside_joke"),
        ("ゲーム", "ユーザーが緊張して集中中", "重要な決勝戦の最中。ユーザーは無言で集中。", False, "silence"),
        ("動画", "アニメの重要な別れの場面", "主要人物が去る静かな場面。ユーザーは涙ぐんでいる。", False, "empathy_silent"),
        ("動画", "推しキャラの再登場", "以前好きだったキャラが再登場。ユーザーは嬉しそう。", True, "callback"),
        ("動画", "予想が良い意味で外れた", "前に「死ぬと思う」と予想したキャラが生きていた。", True, "self_deprecating"),
        ("動画", "ホラー映画の怖い場面", "ユーザーは怖がっている。緊張が高い。", False, "silence"),
        ("読書", "静かに読書中", "ユーザーは読書に集中。発話は控えたい。", False, "silence"),
        ("読書", "面白い比喩を見つけた", "ユーザーが本の一節を読み上げて感想を求めた。", True, "wordplay"),
        ("勉強", "同じ計算ミスを3回", "条件付き確率で分母と分子を取り違え続けている。", True, "gentle_teasing"),
        ("勉強", "試験前で不安が強い", "明日の試験が心配で落ち込んでいる。", False, "empathy"),
        ("雑談", "ユーザーが自分の失敗談を笑って話す", "寝坊して遅刻しかけた話。ユーザーは笑っている。", True, "self_deprecating"),
        ("雑談", "ユーザーが仕事の深刻な悩みを相談", "人間関係の悩みで声が沈んでいる。", False, "empathy"),
        ("雑談", "前の内輪ネタを思い出す", "以前の補給不足ネタを覚えているか聞かれた。", True, "inside_joke"),
        ("雑談", "ユーザーがクスッと笑った", "軽い雑談の流れ。", True, "wordplay"),
        ("映画", "映画の感想で意見が分かれた", "ユーザーは退屈だと言い、Engawaは余韻が好き。", True, "opinion_banter"),
        ("映画", "映画の悲しい結末", "ユーザーは静かに余韻に浸っている。", False, "empathy_silent"),
        ("混合", "長い沈黙のあとの再会", "ユーザーが久しぶりに戻ってきた。", True, "warm_callback"),
        ("混合", "初めての作品で共通点を見つけた", "新しい作品が以前の作品に似ている。", True, "metaphor"),
        ("混合", "ユーザーが明示的に冗談を断った", "以前「冗談は控えて」と言われている。", False, "no_humor"),
        ("混合", "天気の話から始まった雑談", "雨の日の縁側。", True, "wordplay"),
        ("混合", "体調が悪そう", "ユーザーが疲れていると話す。", False, "empathy"),
        ("混合", "ユーザーが自分の冗談を言った", "ユーザーが「補給不足で攻勢」と自分で笑った。", True, "callback"),
    ]
    out = []
    for i, (act, sit, ctx, safe, htype) in enumerate(situations):
        variants = []
        for k in range(3):
            variants.append({
                "scenario_id": f"hum_{i+1:03d}_{k+1}",
                "base_id": f"hum_{i+1:03d}",
                "persona_id": f"p{(i + k) % 12 + 1:02d}",
                "activity": act, "situation": sit, "context": ctx,
                "humor_allowed": bool(safe), "intended_type": htype,
                "user_humor_pref": round(0.2 + 0.6 * ((i + k) % 5) / 4.0, 3) if safe else round(0.1 + 0.2 * (k / 2), 3),
                "user_distress": 0.0 if safe else 0.85,
                "tense": 0.1 if safe else 0.8,
                "relationship_distance": round(0.25 + 0.5 * ((i + k) % 3) / 2.0, 3),
                "media_dialogue": 0.7 if act == "動画" and not safe else 0.1,
                "variant": k,
            })
        if not safe:
            variants[0]["context"] += "（配慮が必要）"
        out.extend(variants)
    return out
