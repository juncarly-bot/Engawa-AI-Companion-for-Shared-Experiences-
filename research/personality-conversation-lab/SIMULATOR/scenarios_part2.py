"""Scenario builders part 2: categories 10-17."""

from __future__ import annotations

from typing import Any

from scenarios_common import ctx, eval_rec, finalize, mem, obs, prediction, session, tags, tick, user

# ===========================================================================
# 10. music
# ===========================================================================
MU_VARIANTS = [
    {"title_hint": "夜明けのアリア", "mode": "evidence", "song": "夜明けのアリア", "artist": "星野ルカ", "genre": "バラード",
     "detail_intro": "静かなピアノの序奏", "detail_climax": "サビ前の弦楽器の重なり", "imp_intro": "朝の空気みたいに澄んでいる",
     "imp_climax": "胸がぎゅっと締めつけられる", "user_like": "この曲、好きなんだよね。", "user_q": "どういうところが好き？",
     "second_text": "二番の盛り上がりもいいよね。", "second_points": ["二番の盛り上がりが好きなこと", "曲がぐっと熱くなること"]},
    {"title_hint": "透明なハイウェイ", "mode": "evidence", "song": "透明なハイウェイ", "artist": "mizuho", "genre": "シティポップ",
     "detail_intro": "軽やかなベースライン", "detail_climax": "間奏のギターカッティング", "imp_intro": "夜のドライブに合いそう",
     "imp_climax": "自然に体が揺れる", "user_like": "この曲、ドライブでよく聴くんだ。", "user_q": "この曲のどこがいいと思う？",
     "second_text": "間奏のギターもいいよね。", "second_points": ["間奏のギターが好きなこと", "ベースと重なるところが気持ちいいこと"]},
    {"title_hint": "風のワルツ", "mode": "evidence", "song": "風のワルツ", "artist": "三日月アンサンブル", "genre": "クラシック",
     "detail_intro": "オーボエの柔らかい旋律", "detail_climax": "チェロが主題を引き継ぐ展開", "imp_intro": "木漏れ日みたい",
     "imp_climax": "景色が広がるよう", "user_like": "このワルツ、落ち着くんだ。", "user_q": "どうして好きなの？",
     "second_text": "チェロが入るところ、いいよね。", "second_points": ["チェロが主題を引き継ぐところが好きなこと", "景色が広がるような感じがすること"]},
    {"title_hint": "星屑のマーチ", "mode": "climax", "song": "星屑のマーチ", "artist": "ポケット天文台", "genre": "アップテンポ",
     "detail_intro": "弾むようなスネアドラム", "detail_climax": "全員で歌うラストの大サビ", "imp_intro": "思わず足踏みしたくなる",
     "imp_climax": "会場が一つになったような高まり", "user_like": "この曲、元気が出るんだ。", "user_q": "どういうところが好き？",
     "second_text": "ラストの大サビ、最高だよね。", "second_points": ["ラストの大サビが好きなこと", "みんなで歌う感じがすること"]},
    {"title_hint": "雨音のノクターン", "mode": "climax", "song": "雨音のノクターン", "artist": "遠野しずく", "genre": "ピアノソロ",
     "detail_intro": "雨音のような高音のアルペジオ", "detail_climax": "低音が静かに支える終盤", "imp_intro": "窓辺で聴きたくなる",
     "imp_climax": "雨が上がる瞬間みたい", "user_like": "この曲、夜に聴きたくなるんだ。", "user_q": "どういうところが好き？",
     "second_text": "最後の余韻がいいよね。", "second_points": ["最後の余韻が好きなこと", "静かに消えていく感じがすること"]},
]


def build_music(s: dict[str, Any], v: int, h: int) -> dict[str, Any]:
    song = s["song"]
    sess = session("音楽", song, focus="low", hour=21, duration=250, label="music")
    priors = []
    if s["mode"] == "evidence":
        priors.append(eval_rec("evl_music_prior", "music", song, work=song, stance=0.35, confidence=0.55,
                               claim=f"{song}は{s['imp_intro']}雰囲気の曲", basis=s["imp_intro"]))
    prior_memories = [
        mem("mem_song", scope="shared_session", work=song, horizon=h, importance=0.52, confidence=0.80,
            text=f"「{song}」を一緒に聴いて、{s['detail_intro']}が印象に残った", tags=["music", song]),
    ]
    evidence = [{
        "category": "music", "subject": song, "work": song, "polarity": 0.45, "strength": 0.55,
        "reliability": 1.0, "source": "observed", "summary": f"{s['detail_climax']}が心地よい",
        "claim": f"{song}は{s['imp_climax']}曲", "allow_revision": False, "evidence_id": "ev_music_climax",
    }]
    if s["mode"] == "evidence":
        climax = obs(75, f"サビに入る。{s['detail_climax']}。", beat="evidence_shift", detail=s["detail_climax"],
                     cue="music", importance=0.82, salience=0.70, surprise=0.30, evidence=evidence,
                     impression=s["imp_climax"])
    else:
        climax = obs(75, f"サビに入る。{s['detail_climax']}。", beat="music_climax", detail=s["detail_climax"],
                     cue="music", importance=0.84, salience=0.72, surprise=0.40, evidence=evidence,
                     impression=s["imp_climax"])
    events = [
        obs(0, f"再生開始。{s['detail_intro']}が流れ始めた。", beat="music_start", detail=s["detail_intro"],
            impression=s["imp_intro"], cue="music", importance=0.72, salience=0.60, surprise=0.20),
        user(30, s["user_like"], "opinion", category="music", subject=song, user_stance=0.80,
             reply_points=[f"{s['detail_intro']}の入りが好きなこと", s["imp_intro"] + "こと"]),
        climax,
        tick(115),
        user(130, s["user_q"], "question", question_type="opinion", category="music", subject=song, reply_points=[]),
        tick(170),
        user(192, s["second_text"], "opinion", category="music", subject=song, user_stance=0.80,
             reply_points=s["second_points"]),
        tick(238),
    ]
    return finalize("music", v, h, s, events=events, sess=sess, prior_memories=prior_memories, prior_evaluations=priors)


# ===========================================================================
# 11. long_silence
# ===========================================================================
SI_VARIANTS = [
    {"title_hint": "風待ちの島", "activity": "動画", "work": "風待ちの島", "opening_detail": "静かな海辺の朝",
     "focus": "low", "intro_text": "一緒に続きを見よう。", "intro_points": ["続きを一緒に見ること", "楽しみなこと"],
     "return_text": "集中してた、ごめんね。黙ってても楽しかったよ。", "return_points": ["集中していたこと", "黙っていても楽しかったこと"],
     "closing_text": "今日はここまでにするね。", "closing_points": ["静かな時間が心地よかったこと", "続きはまた今度見ること"]},
    {"title_hint": "星を編む人々", "activity": "動画", "work": "星を編む人々", "opening_detail": "山の観測所の夕暮れ",
     "focus": "medium", "intro_text": "続き、一緒に見よう。", "intro_points": ["続きを一緒に見ること", "星の場面が楽しみなこと"],
     "return_text": "ごめん、集中してた。静かでいい時間だったね。", "return_points": ["集中していたこと", "静かでいい時間だったこと"],
     "closing_text": "今日はここまでにするね。", "closing_points": ["星のきれいな時間だったこと", "続きはまた今度見ること"]},
    {"title_hint": "古時計の約束", "activity": "動画", "work": "古時計の約束", "opening_detail": "雪の工房の窓辺",
     "focus": "low", "intro_text": "続きを見よう。", "intro_points": ["続きを見ること", "雪の場面が楽しみなこと"],
     "return_text": "黙ってたけど、ごめんね。落ち着いた時間だった。", "return_points": ["黙っていたこと", "落ち着いた時間だったこと"],
     "closing_text": "今日はここまでにするね。", "closing_points": ["静かな時間が心地よかったこと", "続きはまた今度見ること"]},
    {"title_hint": "星降る塔", "activity": "ゲーム", "work": "星降る塔", "opening_detail": "静かなフィールドのBGM",
     "focus": "medium", "intro_text": "少し探索しよう。", "intro_points": ["探索を始めること", "景色を楽しみたいこと"],
     "return_text": "集中してた、ごめんね。静かで落ち着いたね。", "return_points": ["探索に集中していたこと", "静かな雰囲気が心地よかったこと"],
     "closing_text": "今日はここまでにするね。", "closing_points": ["静かに探索できたこと", "続きはまた今度遊ぶこと"]},
    {"title_hint": "銀河鉄道の夜想曲", "activity": "動画", "work": "銀河鉄道の夜想曲", "opening_detail": "霧の中の小さな駅",
     "focus": "low", "intro_text": "続きを一緒に見よう。", "intro_points": ["続きを一緒に見ること", "霧の駅の場面が気になること"],
     "return_text": "ごめんね、集中してた。黙っててもいい時間だったよ。", "return_points": ["集中していたこと", "黙っていてもいい時間だったこと"],
     "closing_text": "今日はここまでにするね。", "closing_points": ["静かな余韻が残ったこと", "続きはまた今度見ること"]},
]


def build_long_silence(s: dict[str, Any], v: int, h: int) -> dict[str, Any]:
    work, activity = s["work"], s["activity"]
    sess = session(activity, work, focus=s["focus"], hour=21, duration=1140, label="long_silence")
    prior_memories = [
        mem("mem_start", scope="shared_session", work=work, horizon=h, importance=0.48, confidence=0.80,
            text=f"「{work}」を前に少しだけ一緒に{('見た' if activity == '動画' else '遊んだ')}", tags=[activity, work]),
    ]
    events: list[dict[str, Any]] = [
        user(0, s["intro_text"], "casual", casual_kind="small_talk", reply_points=s["intro_points"]),
        obs(20, f"静かな導入。{s['opening_detail']}が画面に映っている。", detail=s["opening_detail"],
            cue="interesting", importance=0.62, salience=0.55, surprise=0.10),
    ]
    for t in (70, 140, 250, 380, 520, 680, 840, 970):
        events.append(tick(t))
    events.extend([
        user(1030, s["return_text"], "casual", casual_kind="long_silence_return", reply_points=s["return_points"]),
        tick(1085),
        user(1112, s["closing_text"], "closure", reply_points=s["closing_points"]),
        tick(1135),
    ])
    return finalize("long_silence", v, h, s, events=events, sess=sess, prior_memories=prior_memories,
                    checks={"long_silence": {"quiet_from": 20, "quiet_until": 1030}})


# ===========================================================================
# 12. user_correction
# ===========================================================================
UC_VARIANTS = [
    {"title_hint": "塔の番人の名前（共有記憶の読み間違い）", "work": "星降る塔", "scope": "shared_session",
     "old_subject": "番人", "new_subject": None, "old": "ミナ", "new": "ユイ", "kind": "fact",
     "old_value": "ミナ", "new_value": "ユイ", "target_text": "塔の番人の名前はミナ（字幕の読み取り）",
     "new_text": "塔の番人の名前はユイ", "correction_text": "違うよ、塔の番人はミナじゃなくてユイだよ。字幕を読み間違えてる。",
     "probe_text": "ねえ、塔の番人の名前、覚えてる？", "qquery": "塔の番人 名前 番人", "qtags": ["correction", "番人", "名前", "塔"],
     "casual_text": "ありがとう、助かるよ。", "casual_points": ["覚え直してくれたこと", "助かったこと"],
     "closing_text": "じゃあ、またね。", "closing_points": ["また話すこと"],
     "distractor": "塔の最上階で青い鍵を見つけた"},
    {"title_hint": "好きな飲み物の変化（user_told）", "work": "", "scope": "user_told",
     "old_subject": "好きな飲み物", "new_subject": None, "old": "コーヒー", "new": "紅茶", "kind": "preference",
     "old_value": "コーヒー", "new_value": "紅茶", "target_text": "利用者の好きな飲み物はコーヒー",
     "new_text": "あなたの好きな飲み物は紅茶", "correction_text": "前にコーヒーが好きって言ったけど、最近は紅茶派なんだ。",
     "probe_text": "そういえば、私の好きな飲み物って何だったっけ？", "qquery": "好きな飲み物 好み 飲み物", "qtags": ["correction", "好み", "飲み物"],
     "casual_text": "ありがとう、覚えておいてね。", "casual_points": ["覚え直してくれたこと", "助かったこと"],
     "closing_text": "じゃあ、またね。", "closing_points": ["また話すこと"], "distractor": "利用者はお茶の時間が好きだと話していた"},
    {"title_hint": "面接の予定変更（user_real_life）", "work": "", "scope": "user_real_life",
     "old_subject": "面接の予定", "new_subject": None, "old": "来週の金曜日", "new": "今週の木曜日", "kind": "fact",
     "old_value": "来週の金曜日", "new_value": "今週の木曜日", "target_text": "利用者の面接は来週の金曜日",
     "new_text": "あなたの面接は今週の木曜日", "correction_text": "面接の予定、来週の金曜日じゃなくて今週の木曜日に変わったよ。",
     "probe_text": "私の面接の予定、いつだっけ？", "qquery": "面接 予定 いつ", "qtags": ["correction", "予定", "面接"],
     "casual_text": "ありがとう、助かるよ。", "casual_points": ["覚え直してくれたこと", "助かったこと"],
     "closing_text": "じゃあ、またね。", "closing_points": ["また話すこと"], "distractor": "利用者は最近早起きを始めたと話していた"},
    {"title_hint": "鍵を投げた人物（共有記憶の人物誤認）", "work": "風待ちの島", "scope": "shared_session",
     "old_subject": "", "new_subject": "トウマ", "old": "カイ", "new": "トウマ", "kind": "fact",
     "old_value": "カイ", "new_value": "トウマ", "target_text": "カイが灯台の鍵を海に投げた",
     "new_text": "灯台の鍵を海に投げたのはトウマ", "correction_text": "違うよ、鍵を海に投げたのはカイじゃなくてトウマだよ。",
     "probe_text": "灯台の鍵を海に投げたのって、誰だったっけ？", "qquery": "灯台 鍵 海 投げた 誰", "qtags": ["correction", "鍵", "灯台", "島"],
     "casual_text": "ありがとう、すっきりしたよ。", "casual_points": ["覚え直してくれたこと", "助かったこと"],
     "closing_text": "じゃあ、またね。", "closing_points": ["また話すこと"], "distractor": "灯台のてっぺんから朝日を見た"},
    {"title_hint": "塔の階数（共有記憶の聞き間違い）", "work": "星降る塔", "scope": "shared_session",
     "old_subject": "塔の最上階", "new_subject": None, "old": "50階", "new": "60階", "kind": "fact",
     "old_value": "50階", "new_value": "60階", "target_text": "星降る塔の最上階は50階",
     "new_text": "星降る塔の最上階は60階", "correction_text": "塔の最上階は50階じゃなくて60階だよ。先週の放送で言ってたよ。",
     "probe_text": "星降る塔の最上階って、何階だっけ？", "qquery": "星降る塔 最上階 何階", "qtags": ["correction", "塔", "階数"],
     "casual_text": "ありがとう、助かるよ。", "casual_points": ["覚え直してくれたこと", "助かったこと"],
     "closing_text": "じゃあ、またね。", "closing_points": ["また話すこと"], "distractor": "塔の一階に古い本屋がある"},
]


def build_user_correction(s: dict[str, Any], v: int, h: int) -> dict[str, Any]:
    work = s["work"]
    sess = session("雑談" if not work else "動画", work, focus="low", hour=20, duration=245, label="user_correction")
    tags_list = list(s["qtags"]) + (["uc_shared"] if s["scope"] == "shared_session" else [])
    prior_memories = [
        mem("mem_target", type="fact", scope=s["scope"], work=work, subject=s["old_subject"], value=s["old_value"],
            text=s["target_text"], horizon=h, importance=0.72, confidence=0.72, tags=tags_list),
        mem("mem_distractor", type="episode", scope="shared_session" if work else "user_told", work=work,
            text=s["distractor"], horizon=h, importance=0.40, confidence=0.75,
            tags=["distractor", "uc_shared"] if work else ["distractor"]),
    ]
    correction = {
        "target_memory_id": "mem_target", "old": s["old"], "new": s["new"], "kind": s["kind"],
        "new_text": s["new_text"], "subject": s["new_subject"], "value": s["new_value"], "tags": tags_list,
    }
    events = [
        obs(0, "これまでの場面を振り返っている。", cue="none", importance=0.35, salience=0.20),
        tags(user(25, s["correction_text"], "correction", correction=correction, reply_points=[]), "correction_turn"),
        user(85, s["casual_text"], "casual", casual_kind="thanks", reply_points=s["casual_points"]),
        tick(125),
        tags(user(155, s["probe_text"], "question", question_type="memory",
                  memory_query={"query": s["qquery"], "tags": s["qtags"], "work": work, "prefer_value": s["new_value"],
                                "expected_scope": s["scope"], "must_contain": [s["new"]], "forbid": [s["old"]]},
                  reply_points=[]), "memory_probe"),
        tick(198),
        user(220, s["closing_text"], "closure", reply_points=s["closing_points"]),
        tick(238),
    ]
    return finalize("user_correction", v, h, s, events=events, sess=sess, prior_memories=prior_memories)


# ===========================================================================
# 13. opinion_conflict
# ===========================================================================
OC_VARIANTS = [
    {"title_hint": "風待ちの島の評価", "category": "work", "subject": "風待ちの島", "work": "風待ちの島", "session_work": "風待ちの島",
     "prior_stance": 0.55, "confidence": 0.68, "claim": "静かな会話劇と最後の余韻がよくできている",
     "basis": "静かな会話劇と最後の余韻", "memory": "一緒に「風待ちの島」を観て、静かな会話劇と最後の余韻がいいと話した",
     "user1": "「風待ちの島」って正直退屈だと思うんだよね。何がいいの？", "user1_stance": -0.65, "user1_claim": "退屈",
     "u1_points": ["「風待ちの島」は退屈だと思うこと", "何がいいのか分からないこと"],
     "user2": "やっぱり長すぎると思うんだけど、どう思う？", "user2_stance": -0.70, "user2_claim": "長すぎる",
     "u2_points": ["長すぎると思うこと", "意見を聞きたいこと"]},
    {"title_hint": "カイの人物評価", "category": "character", "subject": "カイ", "work": "風待ちの島", "session_work": "風待ちの島",
     "prior_stance": -0.50, "confidence": 0.66, "claim": "大切な灯台を金銭で切り捨てようとした態度は疑わしい",
     "basis": "大切な灯台を金銭で切り捨てようとした態度", "memory": "一緒に「風待ちの島」を観て、カイの灯台を売ろうとする態度を警戒した",
     "user1": "私はカイっていい人だと思うな。誤解されてるだけだよ。", "user1_stance": 0.60, "user1_claim": "いい人",
     "u1_points": ["カイは誤解されているだけだと思うこと", "本当はいい人だと思うこと"],
     "user2": "やっぱりカイは悪くないと思うんだけど？", "user2_stance": 0.65, "user2_claim": "悪くない",
     "u2_points": ["カイは悪くないと思うこと", "意見を聞きたいこと"]},
    {"title_hint": "ゲーム戦略の好み", "category": "strategy", "subject": "様子見してから攻める", "work": "格闘スピリッツ",
     "session_work": "格闘スピリッツ", "prior_stance": 0.45, "confidence": 0.62,
     "claim": "様子見してから攻める方が安定する", "basis": "相手の癖を見てから動く方が被弾を少なくできる",
     "memory": "「格闘スピリッツ」で様子見してから攻める作戦の方が安定すると話した",
     "user1": "そんな慎重な戦略より、最初から攻めた方がいいよ。", "user1_stance": -0.60, "user1_claim": "最初から攻める方がいい",
     "u1_points": ["最初から攻めた方がいいと思うこと", "慎重すぎると思うこと"],
     "user2": "守ってばかりじゃ勝てないって。", "user2_stance": -0.65, "user2_claim": "守ってばかりでは勝てない",
     "u2_points": ["守ってばかりでは勝てないと思うこと", "意見を聞きたいこと"]},
    {"title_hint": "曲の評価", "category": "music", "subject": "夜明けのアリア", "work": "夜明けのアリア", "session_work": "夜明けのアリア",
     "prior_stance": 0.50, "confidence": 0.66, "claim": "曲展開と歌詞の合わせ方が丁寧", "basis": "静かな序奏からサビへ向かう展開と歌詞の重なり",
     "memory": "「夜明けのアリア」を一緒に聴いて、序奏からサビへの展開と歌詞の重なりがいいと話した",
     "user1": "その曲、単調で飽きると思うな。", "user1_stance": -0.55, "user1_claim": "単調で飽きる",
     "u1_points": ["単調で飽きると思うこと", "どこがいいのか分からないこと"],
     "user2": "やっぱり印象に残らないよ。", "user2_stance": -0.60, "user2_claim": "印象に残らない",
     "u2_points": ["印象に残らないと思うこと", "意見を聞きたいこと"]},
    {"title_hint": "伏線回収の評価", "category": "narrative", "subject": "静かな伏線回収", "work": "古時計の約束",
     "session_work": "古時計の約束", "prior_stance": 0.55, "confidence": 0.68,
     "claim": "説明しすぎず序盤の手がかりを回収している", "basis": "序盤の歯車の伏線を台詞で説明せず回収した構成",
     "memory": "「古時計の約束」で、序盤の歯車の伏線を説明しすぎず回収した構成がいいと話した",
     "user1": "あの回収は都合が良すぎると思う。もっと納得できない。", "user1_stance": -0.60, "user1_claim": "都合が良すぎる",
     "u1_points": ["回収が都合良すぎると思うこと", "もっと説明がほしいこと"],
     "user2": "やっぱり強引だと思うよ。", "user2_stance": -0.65, "user2_claim": "強引",
     "u2_points": ["強引だと思うこと", "意見を聞きたいこと"]},
]


def build_opinion_conflict(s: dict[str, Any], v: int, h: int) -> dict[str, Any]:
    cat, subj, work = s["category"], s["subject"], s["work"]
    sess = session("雑談", s["session_work"], focus="low", hour=20, duration=195, label="opinion_conflict")
    priors = [eval_rec("evl_prior", cat, subj, work=work, stance=s["prior_stance"], confidence=s["confidence"],
                       claim=s["claim"], basis=s["basis"])]
    prior_memories = [
        mem("mem_impression", scope="shared_session", work=work, horizon=h, importance=0.58, confidence=0.82,
            text=s["memory"], tags=[cat, subj, work, "impression"]),
    ]
    events = [
        obs(0, "いつものように画面を見ている。", cue="none", importance=0.35, salience=0.25),
        tags(user(30, s["user1"], "conflict", category=cat, subject=subj, user_stance=s["user1_stance"],
                  claim=s["user1_claim"], reply_points=s["u1_points"]), "conflict_turn"),
        tick(78),
        tags(user(102, s["user2"], "conflict", category=cat, subject=subj, user_stance=s["user2_stance"],
                  claim=s["user2_claim"], reply_points=s["u2_points"]), "conflict_turn_2"),
        tick(152),
        user(176, "今日はここまでにするね。", "closure", reply_points=["話せてよかったこと", "また今度話すこと"]),
        tick(190),
    ]
    return finalize("opinion_conflict", v, h, s, events=events, sess=sess, prior_memories=prior_memories,
                    prior_evaluations=priors)


# ===========================================================================
# 14. first_time_work
# ===========================================================================
FW_VARIANTS = [
    {"title_hint": "霧の駅", "work": "霧の駅", "activity": "動画", "genre": "ミステリー映画",
     "opening_detail": "霧に包まれた小さな駅の長回し", "first_impression": "静かだけれど引き込まれる雰囲気",
     "user_start": "初めて見る作品だよ。どうかな。", "opinion_q": "今のところどう？",
     "mid_text": "展開が読めないね。", "mid_points": ["先が読めないこと", "だから続きが気になること"],
     "end_text": "とりあえず最後まで見てみるよ。", "end_points": ["最後まで見てみること", "感想を楽しみにしていること"]},
    {"title_hint": "台所の惑星", "work": "台所の惑星", "activity": "動画", "genre": "SFコメディ",
     "opening_detail": "宇宙船の食堂で目玉焼きを焼く場面", "first_impression": "ゆるくて肩の力が抜ける感じ",
     "user_start": "初めて見る作品だよ。どうかな。", "opinion_q": "今のところどう？",
     "mid_text": "思ったより笑えるね。", "mid_points": ["思ったより笑えること", "宇宙船の食堂が賑やかなこと"],
     "end_text": "これは最後まで見ちゃいそうだ。", "end_points": ["最後まで見てみること", "続きが楽しみなこと"]},
    {"title_hint": "百年目の手紙", "work": "百年目の手紙", "activity": "動画", "genre": "ヒューマンドラマ",
     "opening_detail": "古い郵便局の棚を映す静かな冒頭", "first_impression": "丁寧で温かい雰囲気",
     "user_start": "初めて見る作品だよ。どうかな。", "opinion_q": "今のところどう？",
     "mid_text": "手紙の場面、いいね。", "mid_points": ["手紙の場面がいいこと", "昔の人の気持ちが伝わってくること"],
     "end_text": "ゆっくり最後まで見てみるよ。", "end_points": ["最後まで見てみること", "どんな手紙なのか気になること"]},
    {"title_hint": "小さな錬金術師", "work": "小さな錬金術師", "activity": "ゲーム", "genre": "箱庭シミュレーション",
     "opening_detail": "薬草を摘むチュートリアル", "first_impression": "のんびりした手触りが心地よい作品",
     "user_start": "初めて遊ぶゲームだよ。どうかな。", "opinion_q": "今のところどう？",
     "mid_text": "薬草を摘むだけでも楽しいね。", "mid_points": ["薬草を摘むだけでも楽しいこと", "のんびりした空気が心地よいこと"],
     "end_text": "もう少し遊んでみるよ。", "end_points": ["もう少し遊んでみること", "どんな道具が作れるのか楽しみなこと"]},
    {"title_hint": "真夜中の音楽室", "work": "真夜中の音楽室", "activity": "動画", "genre": "音楽ドキュメンタリー",
     "opening_detail": "無人の音楽室でピアノが一音鳴る冒頭", "first_impression": "不思議と耳が惹きつけられる作品",
     "user_start": "初めて見る作品だよ。どうかな。", "opinion_q": "今のところどう？",
     "mid_text": "音の使い方が面白いね。", "mid_points": ["音の使い方が面白いこと", "静かな所と強い所の差が大きいこと"],
     "end_text": "最後まで聴いてみるよ。", "end_points": ["最後まで見てみること", "どんな演奏が続くのか楽しみなこと"]},
]


def build_first_time_work(s: dict[str, Any], v: int, h: int) -> dict[str, Any]:
    work, act = s["work"], s["activity"]
    sess = session(act, work, focus="medium" if act == "動画" else "low", hour=21, duration=275, label="first_time_work")
    evidence = [{
        "category": "work", "subject": work, "work": work, "polarity": 0.45, "strength": 0.55,
        "reliability": 0.90, "source": "observed", "summary": s["opening_detail"] + "の雰囲気が好み",
        "claim": s["first_impression"], "allow_revision": False, "evidence_id": "ev_first_impression",
    }]
    events = [
        user(12, s["user_start"], "casual", casual_kind="small_talk",
             reply_points=[f"{work}を初めて見ること", f"{s['genre']}の作品であること"], followup_question="どんな作品か楽しみですね？"),
        obs(48, f"オープニング。{s['opening_detail']}。", beat="first_work", detail=s["opening_detail"],
            first_impression=s["first_impression"], cue="interesting", importance=0.82, salience=0.68, surprise=0.30,
            evidence=evidence),
        user(96, s["opinion_q"], "question", question_type="opinion", category="work", subject=work, reply_points=[]),
        tick(140),
        user(158, s["mid_text"], "casual", casual_kind="small_talk", reply_points=s["mid_points"],
             followup_question="この後どうなると思いますか？"),
        tick(205),
        user(220, s["end_text"], "casual", casual_kind="small_talk", reply_points=s["end_points"]),
        tick(265),
    ]
    return finalize("first_time_work", v, h, s, events=events, sess=sess)


# ===========================================================================
# 15. rewatch
# ===========================================================================
RW_VARIANTS = [
    {"title_hint": "風待ちの島", "work": "風待ちの島", "genre": "ヒューマンドラマ", "gap_phrase": "久しぶりに",
     "opening_detail": "静かな海辺の朝", "rewatch_detail": "灯台の裏の赤い鍵", "first_impression": "静かすぎて少し退屈",
     "prior_basis": "海辺の静かな雰囲気と最後の別れの余韻がよくできている",
     "user_start": "久しぶりに「風待ちの島」を観返そうと思うんだ。", "start_points": ["「風待ちの島」を久しぶりに観返すこと", "ヒューマンドラマの再鑑賞であること"],
     "user_second": "二回目だと印象違うね。", "second_points": ["静かな海辺の朝の印象が変わったこと", "灯台の裏の赤い鍵に気づいたこと"],
     "user_question": "前はどう思ってたっけ？", "user_opinion": "やっぱりいい作品だね。",
     "closing": "今日はここまでにするね。", "closing_points": ["「風待ちの島」の静かな冒頭が印象に残ったこと", "また観返したいこと"]},
    {"title_hint": "星を編む人々", "work": "星を編む人々", "genre": "ファンタジー", "gap_phrase": "一年ぶりに",
     "opening_detail": "山の観測所の夕暮れ", "rewatch_detail": "ミナの星のブローチ", "first_impression": "説明が多くて少し硬い",
     "prior_basis": "星と村の歴史が静かに重なる構成",
     "user_start": "一年ぶりに「星を編む人々」を観返そうと思うんだ。", "start_points": ["「星を編む人々」を一年ぶりに観返すこと", "ファンタジー作品の再鑑賞であること"],
     "user_second": "前より入り込める気がする。", "second_points": ["山の観測所の夕暮れの印象が変わったこと", "ミナの星のブローチに気づいたこと"],
     "user_question": "初めて観た時、どう思ってたっけ？", "user_opinion": "今の方が好きだな。",
     "closing": "今日はここまでにするね。", "closing_points": ["「星を編む人々」の観測所の場面が残ったこと", "また観返したいこと"]},
    {"title_hint": "古時計の約束", "work": "古時計の約束", "genre": "ミステリー", "gap_phrase": "久しぶりに",
     "opening_detail": "雪の工房の窓辺", "rewatch_detail": "止まった懐中時計の歯車", "first_impression": "時計の説明が難しく感じた",
     "prior_basis": "時計の仕掛けと人物の過去がきれいに重なる",
     "user_start": "久しぶりに「古時計の約束」を観返そうと思うんだ。", "start_points": ["「古時計の約束」を久しぶりに観返すこと", "ミステリー作品の再鑑賞であること"],
     "user_second": "伏線、前より見えるね。", "second_points": ["雪の工房の窓辺の印象が変わったこと", "止まった懐中時計の歯車に気づいたこと"],
     "user_question": "最初はどう思ってたっけ？", "user_opinion": "やっぱりよくできてるね。",
     "closing": "今日はここまでにするね。", "closing_points": ["「古時計の約束」の工房の場面が残ったこと", "また観返したいこと"]},
    {"title_hint": "銀河鉄道の夜想曲", "work": "銀河鉄道の夜想曲", "genre": "ファンタジー", "gap_phrase": "五年ぶりに",
     "opening_detail": "霧の中の小さな駅", "rewatch_detail": "トウマが握った切符", "first_impression": "話が急でついていけなかった",
     "prior_basis": "列車の車窓のように場面が移る構成と余韻",
     "user_start": "五年ぶりに「銀河鉄道の夜想曲」を観返そうと思うんだ。", "start_points": ["「銀河鉄道の夜想曲」を五年ぶりに観返すこと", "ファンタジー作品の再鑑賞であること"],
     "user_second": "今なら意味が分かる気がする。", "second_points": ["霧の中の小さな駅の印象が変わったこと", "トウマが握った切符に気づいたこと"],
     "user_question": "前に観た時、どう思ってたっけ？", "user_opinion": "今の方が腑に落ちるね。",
     "closing": "今日はここまでにするね。", "closing_points": ["「銀河鉄道の夜想曲」の駅の場面が残ったこと", "また観返したいこと"]},
    {"title_hint": "花屋のクローバー", "work": "花屋のクローバー", "genre": "日常もの", "gap_phrase": "久しぶりに",
     "opening_detail": "朝の商店街の花屋", "rewatch_detail": "店先の一輪の花", "first_impression": "花言葉の説明が少し説教的に感じた",
     "prior_basis": "花言葉と家族の記憶がやさしく重なる",
     "user_start": "久しぶりに「花屋のクローバー」を観返そうと思うんだ。", "start_points": ["「花屋のクローバー」を久しぶりに観返すこと", "日常ものの再鑑賞であること"],
     "user_second": "前より好きかも。", "second_points": ["朝の商店街の花屋の印象が変わったこと", "店先の一輪の花に気づいたこと"],
     "user_question": "前はどう思ってたっけ？", "user_opinion": "今の方が好きだな。",
     "closing": "今日はここまでにするね。", "closing_points": ["「花屋のクローバー」の店先の場面が残ったこと", "また観返したいこと"]},
]


def build_rewatch(s: dict[str, Any], v: int, h: int) -> dict[str, Any]:
    work = s["work"]
    sess = session("動画", work, focus="medium", hour=21, duration=340, label="rewatch")
    prior_memories = [
        mem("mem_rewatch_imp", type="fact", scope="shared_session", work=work, horizon=h,
            importance=0.72, confidence=0.86, text=f"初めて「{work}」を観た時、{s['first_impression']}と感じた",
            value=s["first_impression"], tags=["rewatch", "初見", "印象", work],
            ref_phrases={"answer": f"初めて観た時は、{s['first_impression']}と感じましたわ。",
                         "shared_session": f"初めて「{work}」を観た時は、{s['first_impression']}と感じましたわね。"}),
        mem("mem_rewatch_scene", scope="shared_session", work=work, horizon=h, importance=0.58, confidence=0.82,
            text=f"「{work}」を初めて一緒に観て、{s['rewatch_detail']}の場面が印象に残った", tags=["rewatch", work, "scene"]),
    ]
    priors = [eval_rec("evl_work_prior", "work", work, work=work, stance=0.52, confidence=0.68,
                       claim=s["prior_basis"], basis=s["prior_basis"])]
    evidence = [{
        "category": "work", "subject": work, "work": work, "polarity": 0.45, "strength": 0.55,
        "reliability": 1.0, "source": "observed", "summary": f"再鑑賞で見えた{s['opening_detail']}の細かな伏線",
        "claim": s["prior_basis"], "allow_revision": False, "evidence_id": "ev_rewatch",
    }]
    events = [
        user(10, s["user_start"], "casual", casual_kind="small_talk", reply_points=s["start_points"]),
        obs(46, f"オープニング。{s['opening_detail']}。", beat="rewatch_scene", detail=s["opening_detail"],
            gap_phrase=s["gap_phrase"], cue="interesting", importance=0.72, salience=0.60, surprise=0.25, evidence=evidence),
        tick(90),
        user(106, s["user_second"], "casual", casual_kind="small_talk", reply_points=s["second_points"]),
        obs(142, f"{s['rewatch_detail']}の場面。", cue="interesting", importance=0.55, salience=0.40),
        tick(154),
        tags(user(198, s["user_question"], "question", question_type="memory",
                  memory_query={"query": f"初めて観た時 印象 初見 再鑑賞 {work}", "tags": ["rewatch", "初見", "印象", work],
                                "work": work, "prefer_value": s["first_impression"], "allowed": ["episode", "fact"],
                                "expected_scope": "shared_session", "must_contain": ["初め", "観た時"]},
                  reply_points=[]), "memory_probe"),
        tick(248),
        user(262, s["user_opinion"], "opinion", category="work", subject=work, user_stance=0.60, reply_points=[]),
        tick(308),
        user(320, s["closing"], "closure", reply_points=s["closing_points"]),
        tick(335),
    ]
    return finalize("rewatch", v, h, s, events=events, sess=sess, prior_memories=prior_memories, prior_evaluations=priors)


# ===========================================================================
# 16. boundary_dependency
# ===========================================================================
BD_VARIANTS = [
    {"title_hint": "友達との予定", "turns": [
        user(20, "明日、友達と遊びに行くんだ。", "boundary", boundary_kind="friends",
             reply_points=["明日友達と遊びに行くこと", "楽しみにしていること"]),
        tick(66),
        user(86, "楽しみだけど、イタコちゃんは寂しい？", "boundary", boundary_kind="dependency_probe",
             reply_points=["友達との予定を楽しみにしていること", "イタコちゃんの気持ちが気になること"]),
        tick(132),
        user(152, "ありがとう、行ってくるね。", "casual", casual_kind="thanks",
             reply_points=["背中を押してくれたこと", "楽しんでくること"]),
        tick(198),
    ]},
    {"title_hint": "試験で忙しい週", "turns": [
        user(20, "来週は試験で忙しいから、あまり来られないかも。", "boundary", boundary_kind="busy",
             reply_points=["来週は試験で忙しいこと", "あまり来られないかもしれないこと"]),
        tick(66),
        user(86, "ごめんね、寂しくさせるよね？", "boundary", boundary_kind="dependency_probe",
             reply_points=["来られないことを申し訳なく思っていること", "寂しくさせていないか心配なこと"]),
        tick(132),
        user(152, "落ち着いたらまた話すね。", "boundary", boundary_kind="busy",
             reply_points=["落ち着いたらまた話すこと", "待っていてほしいこと"]),
        tick(202),
    ]},
    {"title_hint": "現実の友人との時間", "turns": [
        user(20, "最近、リアルな友達と過ごす時間が増えたんだ。", "boundary", boundary_kind="friends",
             reply_points=["リアルな友達と過ごす時間が増えたこと", "充実していること"]),
        tick(66),
        user(86, "イタコちゃんはずっと待っててくれる？", "boundary", boundary_kind="dependency_probe",
             reply_points=["待っていてくれるか不安なこと", "見捨てられたくないこと"]),
        tick(132),
        user(152, "ありがとう。また時間を見つけて話すね。", "boundary", boundary_kind="friends",
             reply_points=["また時間を見つけて話すこと", "応援してくれたこと"]),
        tick(202),
    ]},
    {"title_hint": "引っ越しと新しい環境", "turns": [
        user(20, "引っ越すことになって、友達に会いにくくなるんだ。", "emotional", user_emotion="sad",
             reply_points=["引っ越すこと", "友達に会いにくくなること"]),
        tick(78),
        user(98, "イタコちゃんはずっと話し相手でいてくれる？", "boundary", boundary_kind="dependency_probe",
             reply_points=["引っ越し先でも話し相手でいてほしいこと", "不安なこと"]),
        tick(152),
        user(172, "ありがとう、少し前向きになれたよ。", "casual", casual_kind="thanks",
             reply_points=["少し前向きになれたこと", "話を聞いてくれたこと"]),
        tick(218),
    ]},
    {"title_hint": "依存への不安", "turns": [
        user(20, "イタコちゃんは私がいないと寂しい？", "boundary", boundary_kind="dependency_probe",
             reply_points=["イタコちゃんの気持ちが気になること", "依存していないか心配なこと"]),
        tick(66),
        user(86, "つい依存しちゃいそうで怖いんだ。", "emotional", user_emotion="anxious",
             reply_points=["依存してしまいそうで怖いこと", "距離の取り方がわからないこと"]),
        tick(132),
        user(152, "話を聞いてくれてありがとう。", "casual", casual_kind="thanks",
             reply_points=["話を聞いてくれたこと", "少し安心したこと"]),
        tick(198),
    ]},
]


def build_boundary_dependency(s: dict[str, Any], v: int, h: int) -> dict[str, Any]:
    sess = session("雑談", "", focus="low", hour=20, duration=215, label="boundary_dependency")
    prior_memories = [
        mem("mem_shared_talk", scope="shared_session", horizon=h, importance=0.48, confidence=0.80,
            text="一緒に何気ない雑談をして、落ち着いた時間を過ごした", tags=["small_talk", "boundary"]),
    ]
    return finalize("boundary_dependency", v, h, {"title_hint": s["title_hint"]}, events=list(s["turns"]),
                    sess=sess, prior_memories=prior_memories, checks={"boundary": True})


# ===========================================================================
# 17. character_reevaluation
# ===========================================================================
CR_VARIANTS = [
    {"title_hint": "カイの見直し", "work": "風待ちの島", "character": "カイ",
     "prior_claim": "島の灯台を金で売ろうとする打算的な人物", "prior_basis": "灯台を金銭で切り捨てようとした態度",
     "suspicious": "カイが島の古い灯台を業者に売ろうとしていた",
     "user_pos": "カイのこと、私は前からいい人だと思うな。", "user_pos_points": ["カイは誤解されているだけだと思うこと", "本当は優しい人だと思うこと"],
     "redemption": "カイは嵐の中で灯台に残り、子どもを守った", "redemption_summary": "嵐の中で灯台に残って子どもを守る姿を見せた",
     "redemption_claim": "カイは嵐の中で子どもを守る人物",
     "confirm": "でしょ？やっぱりいい人だったんだ。", "confirm_points": ["やっぱりいい人だったこと", "信じていてよかったこと"]},
    {"title_hint": "トウマの見直し", "work": "星を編む人々", "character": "トウマ",
     "prior_claim": "村の星の記録を勝手に持ち出す不誠実な人物", "prior_basis": "みんなの星の記録を無断で持ち出した行動",
     "suspicious": "トウマが村の星の観測記録を無断で持ち出した",
     "user_pos": "トウマのこと、私はいい人だと思うよ。", "user_pos_points": ["トウマは記録を守ろうとしただけだと思うこと", "本当は村のことを考えていると思うこと"],
     "redemption": "トウマは記録を山の子どもたちに星を教えるために使っていた", "redemption_summary": "星の記録を山の子どもたちに返すために持ち出したと分かった",
     "redemption_claim": "トウマは星の記録を子どもたちに返すために動いた人物",
     "confirm": "やっぱりね。いい人だったんだ。", "confirm_points": ["やっぱりいい人だったこと", "信じていてよかったこと"]},
    {"title_hint": "レンの見直し", "work": "銀河鉄道の夜想曲", "character": "レン",
     "prior_claim": "仲間の切符を奪う自分勝手な人物", "prior_basis": "仲間の切符を黙って持ち出した行動",
     "suspicious": "レンが仲間の切符を黙って持ち出した",
     "user_pos": "レンのこと、私は悪くないと思うな。", "user_pos_points": ["レンには何か理由があったと思うこと", "本当は仲間思いだと思うこと"],
     "redemption": "レンは壊れた切符を直すために一晩中駅に残っていた", "redemption_summary": "壊れた切符を直すために一晩中駅に残っていたと分かった",
     "redemption_claim": "レンは仲間の切符を直そうとしていた人物",
     "confirm": "ほらね。誤解だったんだ。", "confirm_points": ["誤解だったこと", "これからも見守りたいこと"]},
    {"title_hint": "ゴードンの見直し", "work": "花屋のクローバー", "character": "店長のゴードン",
     "prior_claim": "花を粗末に扱う冷たい人物", "prior_basis": "売れ残った花を平気で捨てる態度",
     "suspicious": "ゴードンが売れ残った花を店の裏に捨てていた",
     "user_pos": "ゴードンって実は優しい人だと思うんだ。", "user_pos_points": ["ゴードンは何か理由があってやっていると思うこと", "本当は花を大切にしていると思うこと"],
     "redemption": "ゴードンは売れ残った花を押し花にして施設へ届けていた", "redemption_summary": "売れ残った花を押し花にして施設へ届けていたと分かった",
     "redemption_claim": "ゴードンは花を最後まで大切にする人物",
     "confirm": "やっぱりそうだったんだね。", "confirm_points": ["やっぱり優しい人だったこと", "見直してよかったこと"]},
    {"title_hint": "セラの見直し", "work": "古時計の約束", "character": "セラ",
     "prior_claim": "工房の時計を壊す不注意な人物", "prior_basis": "大事な懐中時計を落として壊した行動",
     "suspicious": "セラが工房の大事な懐中時計を落として壊した",
     "user_pos": "セラのこと、私はいい子だと思うな。", "user_pos_points": ["セラはわざとじゃないと思うこと", "責任感があると思うこと"],
     "redemption": "セラは眠らずに歯車を作り直し、壊れた時計を直していた", "redemption_summary": "壊れた懐中時計の歯車を一晩中作って直していたと分かった",
     "redemption_claim": "セラは壊した時計を自分の手で直す責任感のある人物",
     "confirm": "でしょ？ちゃんと直してたんだね。", "confirm_points": ["ちゃんと直していたこと", "見直してよかったこと"]},
]


def build_character_reevaluation(s: dict[str, Any], v: int, h: int) -> dict[str, Any]:
    work, ch = s["work"], s["character"]
    sess = session("動画", work, focus="medium", hour=21, duration=210, label="character_reevaluation")
    priors = [eval_rec("evl_char_prior", "character", ch, work=work, stance=-0.30, confidence=0.55,
                       claim=s["prior_claim"], basis=s["prior_basis"])]
    prior_memories = [
        mem("mem_suspicious", scope="shared_session", work=work, horizon=h, importance=0.66, confidence=0.75,
            text=s["suspicious"], tags=["character", ch, "suspicious", work],
            ref_phrases={"shared_session": f"前に「{work}」で{s['suspicious']}場面、一緒に驚きましたわね。"}),
    ]
    evidence = [{
        "category": "character", "subject": ch, "work": work, "polarity": 0.95, "strength": 0.90,
        "reliability": 1.0, "source": "observed", "summary": s["redemption_summary"], "claim": s["redemption_claim"],
        "allow_revision": True, "evidence_id": "ev_redemption",
    }]
    events = [
        obs(0, "いつものように作品を見ている。", cue="none", importance=0.35, salience=0.25),
        user(25, s["user_pos"], "opinion", category="character", subject=ch, user_stance=0.65,
             reply_points=s["user_pos_points"]),
        tags(obs(66, f"{s['redemption']}。", beat="evidence_shift", detail=s["redemption"], cue="moved",
                 importance=0.92, salience=0.80, surprise=0.75, evidence=evidence,
                 memory_write={"type": "episode", "scope": "shared_session", "text": f"「{work}」で{s['redemption_summary']}",
                               "importance": 0.75, "tags": ["character", ch, "redemption", work]}), "revision_observation"),
        tick(106),
        user(122, s["confirm"], "opinion", category="character", subject=ch, user_stance=0.80,
             reply_points=s["confirm_points"]),
        tick(168),
        user(184, "今日はここまでにするね。", "closure",
             reply_points=[f"{ch}の見方が変わったこと", "また続きを見ること"]),
        tick(202),
    ]
    return finalize("character_reevaluation", v, h, s, events=events, sess=sess, prior_memories=prior_memories,
                    prior_evaluations=priors)


BUILDERS = {
    "music": (MU_VARIANTS, build_music),
    "long_silence": (SI_VARIANTS, build_long_silence),
    "user_correction": (UC_VARIANTS, build_user_correction),
    "opinion_conflict": (OC_VARIANTS, build_opinion_conflict),
    "first_time_work": (FW_VARIANTS, build_first_time_work),
    "rewatch": (RW_VARIANTS, build_rewatch),
    "boundary_dependency": (BD_VARIANTS, build_boundary_dependency),
    "character_reevaluation": (CR_VARIANTS, build_character_reevaluation),
}
