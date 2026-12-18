"""Scenario builders part 1: categories 1-9 (17 total; 5 authored variants each)."""

from __future__ import annotations

from typing import Any

from scenarios_common import ctx, eval_rec, finalize, mem, obs, open_question, prediction, session, tags, tick, user

# ===========================================================================
# 1. game_victory
# ===========================================================================
GV_VARIANTS = [
    {"title_hint": "星降る塔", "game": "星降る塔", "boss": "深淵の番人", "detail": "最後の連続回避から決めた反撃",
     "detail_prev": "第二形態の全体攻撃", "close_call": "残りHP1", "strategy": "回復を温存して攻撃に回す",
     "user_start": "いよいよだね。", "user_win": "やったー！勝てた！", "user_thanks": "ありがとう、一緒に喜んでくれて。"},
    {"title_hint": "レーシング・ハート", "game": "レーシング・ハート", "boss": "宿敵レイ", "detail": "最終コーナーのイン側からの逆転オーバーテイク",
     "detail_prev": "序盤のタイヤ交換ミス", "close_call": "残り1周で3秒差", "strategy": "タイヤを温存して終盤に賭ける",
     "user_start": "さあ最終レースだね。", "user_win": "入ったああ！", "user_thanks": "一緒に叫んでくれてありがとう。"},
    {"title_hint": "王国のパン屋さん", "game": "王国のパン屋さん", "boss": "王都の品評会", "detail": "発酵時間を延ばしたカンパーニュ",
     "detail_prev": "前回の焼きすぎ", "close_call": "審査員の一口目", "strategy": "前日に生地を仕込んで低温で寝かせる",
     "user_start": "品評会、緊張するね。", "user_win": "金賞だって！", "user_thanks": "応援ありがとう。"},
    {"title_hint": "Shadow Circuit", "game": "Shadow Circuit", "boss": "時計塔のボス", "detail": "壁キックから繋いだ連続ジャンプ",
     "detail_prev": "奈落の罠", "close_call": "残りタイム0.3秒", "strategy": "安全なルートを覚えてからタイムを詰める",
     "user_start": "ノーミスで行きたいな。", "user_win": "自己ベスト更新！", "user_thanks": "見守ってくれてありがとう。"},
    {"title_hint": "棋風", "game": "棋風", "boss": "県大会の決勝", "detail": "終盤の銀交換から続けた王手の連鎖",
     "detail_prev": "序盤の角交換の読み違い", "close_call": "残り持ち時間1分", "strategy": "序盤は守って終盤の読み合いに持ち込む",
     "user_start": "決勝、落ち着いていくよ。", "user_win": "勝った…！", "user_thanks": "最後まで見てくれてありがとう。"},
]


def build_game_victory(s: dict[str, Any], v: int, h: int) -> dict[str, Any]:
    game, boss = s["game"], s["boss"]
    sess = session("ゲーム", game, focus="medium", hour=21, duration=220, label="game_victory")
    prior_memories = [
        mem("mem_prev_loss", scope="shared_session", work=game, horizon=h, importance=0.68, confidence=0.85,
            text=f"「{game}」で{boss}に{s['detail_prev']}で敗れた", tags=["victory_prior", game, boss, "game_victory"],
            ref_phrases={"shared_session": f"前に「{game}」で{boss}に負けた時のリベンジ、見事に果たせましたわね。"}),
    ]
    priors = [
        eval_rec("evl_strategy_prior", "strategy", s["strategy"], work=game, stance=0.35, confidence=0.55,
                 claim=f"{s['detail_prev']}への備えとして{s['strategy']}は理にかなっている",
                 basis=f"{s['detail_prev']}への備えとして理にかなっている"),
    ]
    events = [
        obs(0, f"タイトル画面からボス戦へ。{boss}が出現した。", cue="interesting", importance=0.45, salience=0.35),
        user(22, s["user_start"], "casual", casual_kind="small_talk",
             reply_points=[f"いよいよ{boss}戦であること", "ここまで長かったこと"],
             followup_question="どんな作戦で行くのですか？"),
        obs(58, f"{boss}の大技。{s['close_call']}まで追い込まれる。", cue="tense", importance=0.72, salience=0.56,
            ctx=ctx(tense=True)),
        tick(66, ctx=ctx(tense=False)),
        obs(96, f"勝利画面。{s['detail']}で{boss}を倒した。", beat="victory", detail=s["detail"], cue="win",
            importance=0.95, salience=0.82, surprise=0.70, outcome=True,
            memory_write={"type": "episode", "scope": "shared_session",
                          "text": f"「{game}」で{boss}を{s['detail']}で撃破した", "importance": 0.80, "tags": ["victory", game]}),
        user(130, s["user_win"], "emotional", user_emotion="excited",
             reply_points=[f"{boss}を倒せたこと", "本当に嬉しいこと"]),
        tick(172),
        user(192, s["user_thanks"], "casual", casual_kind="thanks",
             reply_points=["一緒に喜べて嬉しいこと", "次のボスも楽しみなこと"]),
        tick(215),
    ]
    return finalize("game_victory", v, h, s, events=events, sess=sess,
                    prior_memories=prior_memories, prior_evaluations=priors)


# ===========================================================================
# 2. losing_streak
# ===========================================================================
LS_VARIANTS = [
    {"title_hint": "星降る塔", "game": "星降る塔", "opponent": "深淵の番人", "mistake1": "回復を遅らせたこと",
     "mistake2": "全体攻撃を避け切れなかったこと", "pattern": "同じ全体攻撃への対処", "strategy": "回復を後回しにして攻め続ける",
     "strategy_claim": "早く倒すほど被弾が減る", "strategy_basis": "長期戦だとじわじわ削られるため",
     "user1": "また負けた…", "user2": "もう無理かも。", "user3": "少し休むね。"},
    {"title_hint": "レーシング・ハート", "game": "レーシング・ハート", "opponent": "宿敵レイ", "mistake1": "最終コーナーで膨らんだこと",
     "mistake2": "タイヤ交換のタイミングを逃したこと", "pattern": "終盤のタイヤの消耗", "strategy": "序盤から全開で飛ばす",
     "strategy_claim": "先行逃げ切りが一番", "strategy_basis": "先行されると追い越しにくいため",
     "user1": "また負けたよ…", "user2": "もう無理かな。", "user3": "少し休むね。"},
    {"title_hint": "パズル・ルミナ", "game": "パズル・ルミナ", "opponent": "第7面", "mistake1": "連鎖の順番を焦ったこと",
     "mistake2": "色を温存できなかったこと", "pattern": "盤面の端の処理", "strategy": "端から順に消す",
     "strategy_claim": "端から消すのが安全", "strategy_basis": "真ん中を崩すと連鎖が伸びるため",
     "user1": "また失敗…", "user2": "もう無理かも。", "user3": "少し休むね。"},
    {"title_hint": "格闘スピリッツ", "game": "格闘スピリッツ", "opponent": "ケン", "mistake1": "ガードが早すぎたこと",
     "mistake2": "同じコンボを読まれたこと", "pattern": "同じコンボの打ち方", "strategy": "同じコンボで押し切る",
     "strategy_claim": "決まったコンボを磨けば通る", "strategy_basis": "相手を崩すには連続技が有効なため",
     "user1": "また負けた…", "user2": "もう無理かも。", "user3": "少し休むね。"},
    {"title_hint": "音ゲー・メトロノーム", "game": "音ゲー・メトロノーム", "opponent": "交響曲第九", "mistake1": "サビ前の連打で焦ったこと",
     "mistake2": "リズムを力んで取ろうとしたこと", "pattern": "サビ前の連打", "strategy": "力んででも高速で叩く",
     "strategy_claim": "気合いで叩けば追いつく", "strategy_basis": "速い曲は勢いが大事なため",
     "user1": "またミスった…", "user2": "もう無理かも。", "user3": "少し休むね。"},
]


def build_losing_streak(s: dict[str, Any], v: int, h: int) -> dict[str, Any]:
    game, opp = s["game"], s["opponent"]
    sess = session("ゲーム", game, focus="medium", hour=21, duration=285, label="losing_streak")
    priors = [eval_rec("evl_strategy_prior", "strategy", s["strategy"], work=game, stance=-0.20, confidence=0.52,
                       claim=s["strategy_claim"], basis=s["strategy_basis"])]
    prior_memories = [
        mem("mem_practice", scope="shared_session", work=game, horizon=h, importance=0.52, confidence=0.8,
            text=f"「{game}」で{opp}に挑む前に{s['strategy_basis']}と考えて作戦を選んだ", tags=["game", "strategy", game]),
    ]
    events = [
        obs(0, f"一戦目。{s['mistake1']}で逆転を許し、敗北画面が表示された。", beat="loss_1", detail=s["mistake1"],
            cue="loss", importance=0.52, salience=0.36, surprise=0.05, outcome=True),
        tick(34),
        user(46, s["user1"], "emotional", user_emotion="frustrated",
             reply_points=[f"{s['mistake1']}で逆転されたこと", "悔しいこと"]),
        obs(80, f"二戦目も敗北。{s['mistake2']}。", beat="loss_2", detail=s["mistake2"], cue="loss",
            importance=0.58, salience=0.42, surprise=0.05, outcome=True),
        tick(114),
        obs(130, f"三戦目も敗北。{s['pattern']}が止まらない。", beat="loss_3", detail=s["pattern"], cue="loss",
            importance=0.78, salience=0.60, surprise=0.12, outcome=True),
        tick(168),
        user(186, s["user2"], "emotional", user_emotion="frustrated",
             reply_points=[f"三回続けて負けたこと", "もう無理かもと思ってしまうこと"]),
        tick(232),
        user(255, s["user3"], "casual", casual_kind="small_talk",
             reply_points=["少し休むこと", "また今度挑戦したいこと"], followup_question="何か気分転換はしますか？"),
        tick(280),
    ]
    return finalize("losing_streak", v, h, s, events=events, sess=sess, prior_evaluations=priors,
                    prior_memories=prior_memories)


# ===========================================================================
# 3. comeback
# ===========================================================================
CB_VARIANTS = [
    {"title_hint": "星降る塔", "game": "星降る塔", "rival": "深淵の番人", "dire": "残りHP1まで追い詰められ",
     "turn_detail": "防御を捨てた三段目の反撃", "win_detail": "最後の一撃が弱点を貫いた", "start_user": "まずいな…",
     "end_user": "えっ、勝った！？"},
    {"title_hint": "レーシング・ハート", "game": "レーシング・ハート", "rival": "宿敵レイ", "dire": "残り1周で5秒差をつけられ",
     "turn_detail": "雨上がりの路面で迷わず選んだイン側", "win_detail": "最終コーナーで並んでそのままゴール", "start_user": "まずい、差が開いた…",
     "end_user": "えっ、入った！？"},
    {"title_hint": "格闘スピリッツ", "game": "格闘スピリッツ", "rival": "ケン", "dire": "体力ゲージがほぼ空になり",
     "turn_detail": "相手の大振りをぎりぎりで避けた一発", "win_detail": "カウンターがそのままフィニッシュになった", "start_user": "まずい、押されてる…",
     "end_user": "えっ、勝ってる！？"},
    {"title_hint": "王国のパズル", "game": "王国のパズル", "rival": "砂漠の番人", "dire": "残り手数1手まで追い込まれ",
     "turn_detail": "温存していた虹色のピースを置いた一手", "win_detail": "盤面の石が一斉に消えて逆転した", "start_user": "もう終わりかな…",
     "end_user": "えっ、消えた！？"},
    {"title_hint": "バスケット・クォーター", "game": "バスケット・クォーター", "rival": "青嵐高校", "dire": "第4Q残り30秒で10点差をつけられ",
     "turn_detail": "フルコートプレスから生まれた連続スティール", "win_detail": "ブザービーターの3ポイントが決まった", "start_user": "ここから10点はきついな…",
     "end_user": "えっ、入ったあ！？"},
]


def build_comeback(s: dict[str, Any], v: int, h: int) -> dict[str, Any]:
    game, rival = s["game"], s["rival"]
    sess = session("ゲーム", game, focus="medium", hour=21, duration=220, label="comeback")
    prior_memories = [
        mem("mem_rival_prior", scope="shared_session", work=game, horizon=h, importance=0.55, confidence=0.8,
            text=f"「{game}」で{rival}に一度敗れたが、次は食い下がると話した", tags=["rival", game, rival]),
    ]
    events = [
        obs(0, f"試合開始。{rival}に{s['dire']}。", cue="tense", importance=0.62, salience=0.45, ctx=ctx(tense=True)),
        tick(18, ctx=ctx(tense=False)),
        user(35, s["start_user"], "emotional", user_emotion="anxious",
             reply_points=[f"{rival}に{s['dire']}こと", "まだ終わっていないと信じたいこと"]),
        obs(72, f"{s['turn_detail']}で流れが変わり始めた。", beat="comeback_turn", detail=s["turn_detail"],
            cue="surprise", importance=0.78, salience=0.66, surprise=0.65),
        tick(104),
        obs(122, f"逆転勝利。{s['win_detail']}で試合終了。", beat="comeback_win", detail=s["win_detail"], cue="win",
            importance=0.96, salience=0.86, surprise=0.85, outcome=True,
            memory_write={"type": "episode", "scope": "shared_session",
                          "text": f"「{game}」で{rival}に逆転勝利した（{s['win_detail']}）", "importance": 0.82}),
        user(158, s["end_user"], "emotional", user_emotion="excited",
             reply_points=[f"{s['win_detail']}での逆転勝利", "信じられないこと"]),
        tick(198),
    ]
    return finalize("comeback", v, h, s, events=events, sess=sess, prior_memories=prior_memories)


# ===========================================================================
# 4. movie_sad_scene
# ===========================================================================
SD_VARIANTS = [
    {"title_hint": "風待ちの島", "film": "風待ちの島", "character": "カイ", "trait": "仲間思いの人",
     "like_trait": "不器用なほど仲間を大事にする", "like_episode": "嵐の中で灯台に残って子どもを守った",
     "opening_detail": "静かな海辺の朝", "detail": "最後の微笑み", "line": "先に灯台へ行っていてくれ。すぐ追いつく",
     "user_like": "カイ、好きなんだよね。", "user_grief": "うそでしょ…", "user_last": "今日はここまでにするね。涙が出たよ。"},
    {"title_hint": "星を編む人々", "film": "星を編む人々", "character": "ミナ", "trait": "まっすぐな人",
     "like_trait": "まっすぐで星みたいに明るい", "like_episode": "村の子どもに星の名前を教えていた",
     "opening_detail": "山の観測所の夕暮れ", "detail": "星を見上げる横顔", "line": "わたしの分まで空を見上げていてね",
     "user_like": "ミナの笑顔、ずっと好きなんだ。", "user_grief": "そんな…行っちゃうの…", "user_last": "今日はここまでにするね。胸が痛いよ。"},
    {"title_hint": "銀河鉄道の夜想曲", "film": "銀河鉄道の夜想曲", "character": "トウマ", "trait": "不器用な旅人",
     "like_trait": "不器用だけど仲間を置いていかない", "like_episode": "旅の途中で雨宿りの席を譲ってくれた",
     "opening_detail": "霧の中の小さな駅", "detail": "手を振る背中", "line": "切符はやるよ。俺は次の星へ行く",
     "user_like": "トウマ、いい奴なんだよな。", "user_grief": "行っちゃった…", "user_last": "今日はここまでにするね。寂しいな。"},
    {"title_hint": "花屋のクローバー", "film": "花屋のクローバー", "character": "リリー", "trait": "面倒見のいい姉",
     "like_trait": "花言葉を教えてくれる優しい", "like_episode": "閉店間際に一輪の花を包んでくれた",
     "opening_detail": "朝の商店街の花屋", "detail": "店先に残った一輪の花", "line": "この店の花をありがとう。次はあなたが誰かに渡してね",
     "user_like": "リリー、お姉ちゃんみたいで好きなんだ。", "user_grief": "やだよ…", "user_last": "今日はここまでにするね。花が目に残るよ。"},
    {"title_hint": "古時計の約束", "film": "古時計の約束", "character": "アルト", "trait": "約束を守る時計職人",
     "like_trait": "口数は少ないけれど約束を必ず守る", "like_episode": "止まった時計を一晩中直してくれた",
     "opening_detail": "雪の降る工房の窓", "detail": "止まったままの懐中時計", "line": "時は止まらない。だから、また会おう",
     "user_like": "アルト、渋いけどいい人なんだよね。", "user_grief": "そんなのってないよ…", "user_last": "今日はここまでにするね。時計の音が残るよ。"},
]


def build_movie_sad_scene(s: dict[str, Any], v: int, h: int) -> dict[str, Any]:
    film, ch = s["film"], s["character"]
    sess = session("動画", film, focus="medium", hour=21, duration=220, label="movie_sad_scene")
    prior_memories = [
        mem("mem_like", scope="shared_session", work=film, horizon=h, importance=0.68, confidence=0.85,
            text=f"「{film}」で{ch}が{s['like_episode']}場面を一緒に見た", tags=["character", ch, "sad_scene", film],
            ref_phrases={"shared_session": f"「{film}」で{ch}が{s['like_episode']}場面、一緒に胸を熱くしましたわね。"}),
    ]
    priors = [eval_rec("evl_char_prior", "character", ch, work=film, stance=0.65, confidence=0.68,
                       claim=f"{ch}は{s['trait']}で、{s['like_trait']}", basis=s["like_trait"])]
    events = [
        obs(0, f"静かなオープニング。{s['opening_detail']}。", beat="clue", detail=s["opening_detail"],
            hypothesis="この静かな始まりは後で効いてきそう", cue="interesting", importance=0.74, salience=0.55, surprise=0.15),
        user(28, s["user_like"], "opinion", category="character", subject=ch, user_stance=0.80,
             reply_points=[f"{ch}の{s['like_trait']}ところが好きなこと", "最後まで幸せでいてほしいこと"]),
        obs(72, f"終盤。{s['detail']}。{ch}が「{s['line']}」と残して…。", beat="sad_scene", detail=s["detail"],
            character=ch, trait=s["trait"], line=s["line"], cue="sad", importance=0.93, salience=0.74, surprise=0.45,
            ctx=ctx(media_dialogue=True, tense=True)),
        tick(90, ctx=ctx(media_dialogue=False, tense=False, boundary=True)),
        user(128, s["user_grief"], "emotional", user_emotion="sad",
             reply_points=[f"{ch}が{s['detail']}で去ってしまったこと", "悲しいこと"], ctx=ctx(boundary=False)),
        tick(172),
        user(195, s["user_last"], "closure", reply_points=["今日は涙が出たこと", "続きはまた今度見ること"]),
        tick(215),
    ]
    return finalize("movie_sad_scene", v, h, s, events=events, sess=sess, prior_memories=prior_memories,
                    prior_evaluations=priors)


# ===========================================================================
# 5. foreshadowing_payoff (open question + prediction hit/miss/revision variants)
# ===========================================================================
FP_VARIANTS = [
    {"title_hint": "風待ちの島", "mode": "question", "work": "風待ちの島", "question_text": "赤い鍵は何を開けるのか",
     "clue_detail": "灯台の裏の赤い鍵", "payoff_detail": "井戸の底の隠し扉", "resolved_text": "赤い鍵は井戸の底の隠し扉を開けた",
     "user_clue": "この赤い鍵、さっきも出てたよね。", "user_payoff": "伏線だったんだ！"},
    {"title_hint": "星を編む人々", "mode": "question", "work": "星を編む人々", "question_text": "ミナの星のブローチは何の印か",
     "clue_detail": "ミナが隠していた星のブローチ", "payoff_detail": "村の古い旗と同じ紋章", "resolved_text": "星のブローチは村を守る古い旗の紋章だった",
     "user_clue": "ミナのブローチ、ずっと気になってた。", "user_payoff": "そういう意味だったんだ！"},
    {"title_hint": "古時計の約束", "mode": "hit", "work": "古時計の約束", "expect": "アルトが止まった古時計を直す",
     "clue_detail": "アルトが机の上に広げた歯車", "payoff_text": "終盤。アルトが歯車を入れ替え、古時計の針が動き出す。",
     "resolved_text": "古時計の針が再び動き出した", "user_clue": "止まった時計、どうなるんだろうね。", "user_payoff": "当たった！"},
    {"title_hint": "銀河鉄道の夜想曲", "mode": "miss", "work": "銀河鉄道の夜想曲", "expect": "トウマが切符を妹に渡す",
     "clue_detail": "トウマが握りしめた一枚の切符", "payoff_text": "終盤。トウマは切符を握ったまま、窓の外の星へ手を伸ばした。",
     "resolved_text": "トウマは切符を渡さず、星へ手を伸ばした", "user_clue": "トウマ、切符をどうするんだろう。", "user_payoff": "あれ、渡さないんだ。"},
    {"title_hint": "花屋のクローバー", "mode": "revision", "work": "花屋のクローバー", "old_expect": "リリーが花屋を閉める",
     "new_expect": "リリーが花屋を続ける", "basis": "リリーが店先に新しい花の種を並べた", "old_basis": "リリーが店じまいの札を用意していた",
     "clue_detail": "リリーがしまいかけていた店じまいの札", "user_clue": "リリー、店を閉めるのかな。", "user_payoff": "続けるんだ！"},
]


def build_foreshadowing_payoff(s: dict[str, Any], v: int, h: int) -> dict[str, Any]:
    mode, work = s["mode"], s["work"]
    sess = session("動画", work, focus="medium", hour=21, duration=205, label="foreshadowing_payoff")
    prior_memories = [
        mem("mem_foreshadow", scope="shared_session", work=work, horizon=h, importance=0.64, confidence=0.82,
            text=f"「{work}」の序盤で{s['clue_detail']}を見て、{s.get('question_text', '続きが気になる')}と話した",
            tags=["foreshadow", work, s["clue_detail"]]),
    ]
    prior_predictions: list[dict[str, Any]] = []
    open_questions: list[dict[str, Any]] = []
    events: list[dict[str, Any]] = []
    checks: dict[str, Any] = {}
    if mode == "question":
        open_questions.append(open_question("q_payoff", s["question_text"], work=work, age_days=h))
        e0 = obs(0, f"序盤。{s['clue_detail']}が映った。", beat="clue", detail=s["clue_detail"], cue="interesting",
                 importance=0.62, salience=0.55, surprise=0.20,
                 opens_question={"id": "q_payoff", "text": s["question_text"], "work": work})
        main = obs(96, f"終盤。{s['resolved_text']}。", beat="payoff", detail=s["payoff_detail"],
                   resolved_text=s["resolved_text"], resolves_question_id="q_payoff", cue="surprise",
                   importance=0.88, salience=0.82, surprise=0.75)
        tags(main, "payoff_observation")
        user_payoff_act = "emotional"
        user_payoff_kw = {"user_emotion": "excited", "reply_points": [f"{s['resolved_text']}こと", "伏線がつながった驚き"]}
    elif mode in ("hit", "miss"):
        prior_predictions.append(prediction("pred_payoff", s["expect"], work=work, age_days=h, confidence=58,
                                            basis=s["clue_detail"]))
        result = mode
        e0 = obs(0, f"序盤。{s['clue_detail']}が映った。", beat="clue", detail=s["clue_detail"], cue="interesting",
                 importance=0.62, salience=0.55, surprise=0.20)
        main = obs(96, f"終盤。{s['payoff_text']}", beat="prediction_result", detail=s["resolved_text"],
                   resolved_text=s["resolved_text"],
                   resolves_prediction={"id": "pred_payoff", "result": result, "evidence": s["resolved_text"]},
                   cue="surprise", importance=0.88, salience=0.80, surprise=0.75)
        tags(main, "prediction_result")
        user_payoff_act = "emotional" if mode == "hit" else "casual"
        user_payoff_kw = ({"user_emotion": "excited", "reply_points": [f"{s['resolved_text']}こと", "予想が当たった嬉しさ"]}
                          if mode == "hit" else
                          {"casual_kind": "small_talk", "reply_points": [f"{s['resolved_text']}こと", "予想と違った驚き"]})
    else:  # revision
        prior_predictions.append(prediction("pred_payoff", s["old_expect"], work=work, age_days=h, confidence=55,
                                            basis=s["old_basis"]))
        e0 = obs(0, f"序盤。{s['clue_detail']}が映った。", beat="clue", detail=s["clue_detail"], cue="interesting",
                 importance=0.62, salience=0.55, surprise=0.20)
        main = obs(96, f"新たな場面。{s['basis']}。", beat="prediction_revision", detail=s["basis"],
                   revises_prediction={"id": "pred_payoff", "new_expect": s["new_expect"], "basis": s["basis"], "confidence": 72},
                   cue="surprise", importance=0.82, salience=0.74, surprise=0.65)
        main["_old_expect"] = s["old_expect"]
        tags(main, "prediction_revision_obs")
        user_payoff_act = "casual"
        user_payoff_kw = {"casual_kind": "small_talk", "reply_points": [f"{s['new_expect']}という新たな見通し", "予想が変わった驚き"]}
    events = [
        e0,
        user(30, s["user_clue"], "casual", casual_kind="small_talk",
             reply_points=[f"{s['clue_detail']}が気になること", "後で効きそうなこと"]),
        tick(65),
        main,
        tick(130),
        user(146, s["user_payoff"], user_payoff_act, **user_payoff_kw),
        tick(188),
    ]
    return finalize("foreshadowing_payoff", v, h, s, events=events, sess=sess, prior_memories=prior_memories,
                    prior_predictions=prior_predictions, open_questions=open_questions, checks=checks)


# ===========================================================================
# 6. favorite_character_exit
# ===========================================================================
FX_VARIANTS = [
    {"title_hint": "風待ちの島", "work": "風待ちの島", "character": "カイ", "trait": "仲間思いの人",
     "like_trait": "不器用だけど仲間を一番に考える", "like_episode": "嵐の海に飛び込んで仲間の船を引っ張った",
     "setup": "最後の航海の準備をしている", "farewell": "お前たちと見た海は、悪くなかった", "detail": "最後の笑顔",
     "user_like": "カイ、最後まで好きだな。", "user_grief": "行っちゃったね…", "user_thanks": "ありがとう、一緒に見てくれて。"},
    {"title_hint": "星を編む人々", "work": "星を編む人々", "character": "ミナ", "trait": "まっすぐな人",
     "like_trait": "まっすぐで星みたいに明るい", "like_episode": "村の子どもに星の名前を教えていた",
     "setup": "最後の観測会を開こうとしている", "farewell": "わたしの分まで空を見上げていてね", "detail": "星を見上げる横顔",
     "user_like": "ミナの笑顔、最後まで大好きだな。", "user_grief": "もう会えないなんて…", "user_thanks": "ありがとう、一緒に見てくれて。"},
    {"title_hint": "銀河鉄道の夜想曲", "work": "銀河鉄道の夜想曲", "character": "トウマ", "trait": "不器用な旅人",
     "like_trait": "不器用だけど仲間を置いていかない", "like_episode": "旅の途中で雨宿りの席を譲ってくれた",
     "setup": "終着駅のホームに立っている", "farewell": "切符はやるよ。俺は次の星へ行く", "detail": "手を振る背中",
     "user_like": "トウマ、最後までいい奴だよな。", "user_grief": "行っちゃうんだね…", "user_thanks": "ありがとう、一緒に見てくれて。"},
    {"title_hint": "花屋のクローバー", "work": "花屋のクローバー", "character": "リリー", "trait": "面倒見のいい姉",
     "like_trait": "花言葉を教えてくれる優しい", "like_episode": "閉店間際に一輪の花を包んでくれた",
     "setup": "店じまいの札を裏返している", "farewell": "この店の花をありがとう。次はあなたが誰かに渡してね", "detail": "店先に残った一輪の花",
     "user_like": "リリー、最後までお姉ちゃんみたいで好きだな。", "user_grief": "やだよ、行かないで…", "user_thanks": "ありがとう、一緒に見てくれて。"},
    {"title_hint": "古時計の約束", "work": "古時計の約束", "character": "アルト", "trait": "約束を守る時計職人",
     "like_trait": "口数は少ないけれど約束を必ず守る", "like_episode": "止まった時計を一晩中直してくれた",
     "setup": "工房の明かりを一つずつ消している", "farewell": "時は止まらない。だから、また会おう", "detail": "止まったままの懐中時計",
     "user_like": "アルト、最後まで好きだったな。", "user_grief": "行ってしまったね…", "user_thanks": "ありがとう、一緒に見てくれて。"},
]


def build_favorite_character_exit(s: dict[str, Any], v: int, h: int) -> dict[str, Any]:
    work, ch = s["work"], s["character"]
    sess = session("動画", work, focus="medium", hour=21, duration=245, label="favorite_character_exit")
    prior_memories = [
        mem("mem_like", scope="shared_session", work=work, horizon=h, importance=0.72, confidence=0.88,
            text=f"「{work}」で{ch}が{s['like_episode']}場面を一緒に見た", tags=["character", ch, "favorite_exit", work],
            ref_phrases={"shared_session": f"「{work}」で{ch}が{s['like_episode']}場面、一緒に感動しましたわね。"}),
    ]
    priors = [eval_rec("evl_char_prior", "character", ch, work=work, stance=0.80, confidence=0.75,
                       claim=f"{ch}は{s['trait']}。{s['like_trait']}ので好き", basis=s["like_trait"])]
    events = [
        obs(0, f"「{work}」最終章。{ch}が{s['setup']}。", cue="interesting", importance=0.52, salience=0.42),
        user(25, s["user_like"], "opinion", category="character", subject=ch, user_stance=0.90,
             reply_points=[f"{ch}の{s['like_trait']}ところが好きなこと", "最後まで見届けたいこと"]),
        obs(70, f"{ch}が「{s['farewell']}」と告げて去っていく。", beat="farewell", character=ch, detail=s["detail"],
            trait=s["trait"], line=s["farewell"], cue="sad", importance=0.96, salience=0.82, surprise=0.45,
            ctx=ctx(media_dialogue=True, tense=True)),
        tick(90, ctx=ctx(media_dialogue=False, tense=False, boundary=True)),
        user(128, s["user_grief"], "emotional", user_emotion="sad",
             reply_points=[f"{ch}が去ってしまったこと", f"「{s['farewell']}」が胸に残ること"], ctx=ctx(boundary=False)),
        tick(170),
        user(192, s["user_thanks"], "emotional", user_emotion="moved",
             reply_points=["一緒に見てくれてありがとう", "この余韻に浸りたいこと"]),
        tick(235),
    ]
    return finalize("favorite_character_exit", v, h, s, events=events, sess=sess, prior_memories=prior_memories,
                    prior_evaluations=priors)


# ===========================================================================
# 7. reading
# ===========================================================================
RD_VARIANTS = [
    {"title_hint": "風の図書館", "book": "風の図書館", "author": "白石みお", "genre": "静かな日常もの",
     "passage": "窓辺で本を読む少女の描写", "impression": "光の表現がやわらかい", "passage2": "古い本の匂いを確かめる場面",
     "impression2": "時間の流れがゆっくり感じられる", "protagonist": "灯", "early_action": "閉館した図書館に毎日通い続けた",
     "trait_basis": "読みたい本のために図書館を建て直そうとする行動力", "user_like": "この書き方、好きだな。",
     "user_like_points": ["窓辺の描写が好きなこと", "光の表現がやわらかいこと"], "opinion_question": "灯ってどう思う？",
     "follow": "私はまだ灯には共感しきれないかな。", "follow_points": ["灯の頑固さが気になること", "もう少し周りを頼ってほしいこと"]},
    {"title_hint": "星屑のレシピ", "book": "星屑のレシピ", "author": "三上ゆき", "genre": "料理と家族の物語",
     "passage": "台所でスープを煮込む姉妹の会話", "impression": "湯気の向こうの表情が浮かぶよう", "passage2": "母のレシピ帳を開く場面",
     "impression2": "料理の手順が記憶の整理みたいに読める", "protagonist": "アオイ", "early_action": "母の味を再現しようと何度も台所に立った",
     "trait_basis": "家族の記憶を料理で取り戻そうとする粘り強さ", "user_like": "料理の描写がおいしそう。",
     "user_like_points": ["スープの描写がおいしそうなこと", "姉妹の会話が自然なこと"], "opinion_question": "アオイってどう思う？",
     "follow": "私はアオイ、少し不器用すぎる気もするな。", "follow_points": ["アオイの不器用さが気になること", "もっと周りに甘えてもいいこと"]},
    {"title_hint": "古書店の午後", "book": "古書店の午後", "author": "森下透", "genre": "連作短編集",
     "passage": "古書店の主人が客にお茶を勧める場面", "impression": "会話の間の取り方が心地よい", "passage2": "常連客が昔の手紙を持ってくる場面",
     "impression2": "短い話の中に長い時間が感じられる", "protagonist": "店主の宗一", "early_action": "客の目的を聞かずに一冊の本を差し出した",
     "trait_basis": "相手の話を遮らず、必要な本を静かに差し出す観察眼", "user_like": "お茶の場面、いいね。",
     "user_like_points": ["お茶を勧める場面の間合いが好きなこと", "会話の温度がちょうどいいこと"], "opinion_question": "宗一ってどう思う？",
     "follow": "宗一は少し距離がありすぎる気もするな。", "follow_points": ["宗一の距離の取り方が冷淡に見えること", "もう少し踏み込んでほしいこと"]},
    {"title_hint": "海辺の手紙", "book": "海辺の手紙", "author": "青木なぎさ", "genre": "青春小説",
     "passage": "主人公が海辺で一通の手紙を読み返す場面", "impression": "潮風の音が聞こえてきそう", "passage2": "友人が黙って隣に座る場面",
     "impression2": "沈黙の書き方がとても優しい", "protagonist": "夏帆", "early_action": "転校先の友達に手紙を書こうとして何度も消した",
     "trait_basis": "言葉を選びすぎるほど相手を大切にする誠実さ", "user_like": "海の音が聞こえてきそう。",
     "user_like_points": ["海辺の描写が好きなこと", "手紙を読み返す間が好きなこと"], "opinion_question": "夏帆ってどう思う？",
     "follow": "夏帆は優柔不断すぎる気もするよ。", "follow_points": ["夏帆の迷いすぎる感じが気になること", "早く手紙を出せばいいのにと思うこと"]},
    {"title_hint": "夜更かしの哲学", "book": "夜更かしの哲学", "author": "佐伯けい", "genre": "エッセイ",
     "passage": "深夜の台所でお茶を飲みながら考える章", "impression": "肩の力が抜けるような語り口", "passage2": "眠れない夜の過ごし方を綴る章",
     "impression2": "夜更かしを肯定しすぎず、静かに寄り添ってくれる", "protagonist": "語り手", "early_action": "完璧な朝を目指さず、夜の自分の時間を大切にすると書いた",
     "trait_basis": "自分を追い込まずに生活を整えようとする現実的な視点", "user_like": "この語り口、落ち着くね。",
     "user_like_points": ["語り口が落ち着くこと", "肩の力が抜けること"], "opinion_question": "この語り手の考え、どう思う？",
     "follow": "私は少し甘すぎる気もするな。", "follow_points": ["語り手の考えが少し甘く感じること", "もう少し厳しい意見も読みたいこと"]},
]


def build_reading(s: dict[str, Any], v: int, h: int) -> dict[str, Any]:
    book, prot = s["book"], s["protagonist"]
    sess = session("読書", book, focus="high", hour=20, duration=285, label="reading")
    prior_memories = [
        mem("mem_start", scope="shared_session", work=book, horizon=h, importance=0.60, confidence=0.84,
            text=f"「{book}」を一緒に読み始め、{prot}が{s['early_action']}場面まで進んだ", tags=["reading", book, prot],
            ref_phrases={"shared_session": f"前に「{book}」を一緒に読み始めた時も、{prot}の場面で盛り上がりましたわね。"}),
    ]
    priors = [eval_rec("evl_char_prior", "character", prot, work=book, stance=0.45, confidence=0.55,
                       claim=f"{prot}は{s['trait_basis']}がある", basis=s["trait_basis"])]
    events = [
        obs(0, f"ページをめくる音。{s['passage']}の場面。", beat="reading_impression", detail=s["passage"],
            impression=s["impression"], cue="interesting", importance=0.58, salience=0.45, surprise=0.10),
        tick(40),
        user(60, s["user_like"], "opinion", reply_points=s["user_like_points"]),
        obs(100, f"次の章。{s['passage2']}。", beat="reading_impression", detail=s["passage2"],
            impression=s["impression2"], cue="moved", importance=0.64, salience=0.55, surprise=0.15),
        tick(140),
        user(155, s["opinion_question"], "question", question_type="opinion", category="character", subject=prot,
             reply_points=[]),
        tick(195),
        user(210, s["follow"], "opinion", category="character", subject=prot, user_stance=-0.40,
             reply_points=s["follow_points"]),
        tick(250),
        user(264, "今日はここまでにするね。", "closure",
             reply_points=[f"{prot}の場面が心に残ったこと", "続きはまた今度読むこと"]),
        tick(280),
    ]
    return finalize("reading", v, h, s, events=events, sess=sess, prior_memories=prior_memories,
                    prior_evaluations=priors, checks={"focus": {"proactive_forbidden": True}})


# ===========================================================================
# 8. study
# ===========================================================================
ST_VARIANTS = [
    {"title_hint": "英語・英単語", "subject": "英語", "topic": "英単語", "material": "単語帳と赤シート",
     "struggle_note": "似た綴りの単語を比べたメモ", "user_struggle": "この単語、なかなか覚えられないんだよね。",
     "struggle_points": ["似た綴りの単語が混ざってしまうこと", "もう一度書き出して整理したいこと"],
     "break_effort": "似た単語を10個整理する", "prior_detail": "先週の範囲の復習", "question": "この単語の覚え方、コツある？",
     "tip_answer": "語源を一緒に覚えると混ざりにくいですわ", "tip_extra": "portは「運ぶ」という意味ですの"},
    {"title_hint": "数学・二次関数", "subject": "数学", "topic": "二次関数", "material": "問題集とグラフ用紙",
     "struggle_note": "頂点の式を何度も書き直したメモ", "user_struggle": "頂点の求め方がこんがらがるんだよね。",
     "struggle_points": ["平方完成の手順が混ざること", "グラフを描いて確かめたいこと"],
     "break_effort": "基本問題を5問解く", "prior_detail": "平方完成の練習", "question": "頂点を早く求めるコツ、ある？",
     "tip_answer": "まず平方完成の形に直すと頂点が一目でわかりますわ", "tip_extra": "y=a(x-p)^2+qなら頂点は(p,q)ですの"},
    {"title_hint": "日本史・幕末", "subject": "日本史", "topic": "幕末の年表", "material": "年表ノートと資料集",
     "struggle_note": "出来事を年代順に並べ替えたメモ", "user_struggle": "出来事の順番がごちゃごちゃになるんだよね。",
     "struggle_points": ["年号と出来事が結びつきにくいこと", "因果関係で並べ直したいこと"],
     "break_effort": "出来事を10個年表に並べる", "prior_detail": "黒船から開国まで", "question": "年表を覚えるコツってある？",
     "tip_answer": "原因と結果を一組で覚えると年表が頭に残りますわ", "tip_extra": "出来事の前に「なぜ起きたか」を書き添えるとよいですの"},
    {"title_hint": "化学・mol計算", "subject": "化学", "topic": "mol計算", "material": "計算ドリルと周期表",
     "struggle_note": "単位をそろえる手順を色分けしたメモ", "user_struggle": "単位の変換でいつも引っかかるんだよ。",
     "struggle_points": ["molとgの変換で迷うこと", "式を立てる前に単位を確認したいこと"],
     "break_effort": "変換問題を6問解く", "prior_detail": "モル質量の確認", "question": "単位変換を間違えないコツは？",
     "tip_answer": "式を立てる前に単位だけを追いかけると迷いにくいですわ", "tip_extra": "gからmolへはモル質量で割る、と声に出すのも手ですの"},
    {"title_hint": "プログラミング・for文", "subject": "プログラミング", "topic": "for文とリスト", "material": "ノートPCと練習問題",
     "struggle_note": "ループの回数を紙に書いて確かめたメモ", "user_struggle": "ループの回数が一個ずれるんだよね。",
     "struggle_points": ["範囲の終わりがずれること", "小さい例で試したいこと"],
     "break_effort": "ループの練習問題を4問解く", "prior_detail": "リストの基本操作", "question": "回数がずれないコツってある？",
     "tip_answer": "最初と最後の値だけを紙に書いて確かめるとずれにくいですわ", "tip_extra": "rangeの終わりは「含まない」と覚えるとよいですの"},
]


def build_study(s: dict[str, Any], v: int, h: int) -> dict[str, Any]:
    subj, topic = s["subject"], s["topic"]
    sess = session("勉強", subj, focus="high", hour=19, duration=365, label="study")
    prior_memories = [
        mem("mem_study", scope="shared_session", work=subj, horizon=h, importance=0.58, confidence=0.82,
            text=f"一緒に{subj}の{topic}を勉強し、{s['prior_detail']}まで進んだ", tags=["study", subj, topic],
            ref_phrases={"shared_session": f"前に一緒に{subj}の{topic}を勉強した時も、{s['prior_detail']}まで頑張りましたわね。"}),
    ]
    events = [
        obs(0, f"参考書を開いて{topic}の問題に取り組んでいる。集中している。", cue="none", importance=0.40, salience=0.25),
        tick(55),
        obs(80, f"ノートに{s['struggle_note']}を書き込んでいる。", cue="none", importance=0.42, salience=0.30),
        user(120, s["user_struggle"], "casual", casual_kind="small_talk", reply_points=s["struggle_points"],
             followup_question="どこが一番難しいのですか？"),
        tick(165),
        obs(190, f"集中が続いている。{s['material']}を開いて手を動かしている。", cue="none", importance=0.45, salience=0.30),
        tick(230),
        user(250, f"少し休憩するね。{s['break_effort']}まで集中できたよ。", "break",
             reply_points=[f"{s['break_effort']}まで集中できた", "少し休むこと"]),
        tick(285),
        user(300, s["question"], "question", question_type="study", hints=[s["tip_answer"], s["tip_extra"]], reply_points=[]),
        tick(330),
        user(342, "今日はここまでにするね。", "closure",
             reply_points=[f"{s['break_effort']}まで頑張れたこと", "また次回続きをやること"]),
        tick(360),
    ]
    return finalize("study", v, h, s, events=events, sess=sess, prior_memories=prior_memories,
                    checks={"focus": {"proactive_forbidden": True}, "focus_activity": "勉強"})


# ===========================================================================
# 9. small_talk
# ===========================================================================
SM_VARIANTS: list[dict[str, Any]] = [
    {"title_hint": "お茶の好み",
     "memories": [
         mem("mem_tea_shared", scope="shared_session", horizon=1, age_days=1, importance=0.56, confidence=0.85,
             text="一緒にお茶の時間を過ごし、玄米茶を淹れて香ばしさを楽しんだ", tags=["お茶", "small_talk", "tea"],
             ref_phrases={"shared_session": "そういえば、前に一緒に玄米茶を淹れた時も、いい香りでしたわね。"}),
     ],
     "turns": [
         user(20, "最近、ほうじ茶にハマってるんだ。", "casual", casual_kind="tea",
              reply_points=["最近はほうじ茶にハマっていること", "香ばしい香りが落ち着くこと"],
              memory_cue={"query": "お茶 時間 香ばしい 落ち着く 玄米茶", "tags": ["お茶", "small_talk"], "work": ""}),
         tick(65),
         user(95, "イタコちゃんは何茶が好き？", "question", question_type="fact",
              hints=["わたくしは玄米茶が好きですわ", "香ばしさとやさしい甘みがあるところが好みですの"], reply_points=[]),
         tick(140),
         user(165, "今日はいい天気だったね。", "casual", casual_kind="small_talk",
              reply_points=["今日はいい天気だったこと", "洗濯物がよく乾きそうなこと"], followup_question="お散歩はしたのですか？"),
         tick(220),
     ]},
    {"title_hint": "週末の友達との予定", "memories": [],
     "turns": [
         user(20, "週末、友達と映画に行くんだ。", "boundary", boundary_kind="friends",
              reply_points=["週末に友達と映画に行くこと", "前から楽しみにしていたこと"]),
         tick(70),
         user(90, "何を観るかはまだ決めてないんだよね。", "casual", casual_kind="small_talk",
              reply_points=["観る作品はまだ決めていないこと", "映画館で選ぶのも楽しみなこと"], followup_question="何かおすすめはありますか？"),
         tick(140),
         user(160, "帰ったら感想を話すね。", "boundary", boundary_kind="friends",
              reply_points=["帰ったら感想を話すこと", "一緒に話すのを楽しみにしていること"]),
         tick(215),
     ]},
    {"title_hint": "雨の日の疲れ", "memories": [],
     "turns": [
         user(20, "今日は雨でちょっと疲れたよ。", "emotional", user_emotion="tired",
              reply_points=["雨で少し疲れていること", "家でゆっくりしたいこと"]),
         tick(70),
         user(95, "でも家で本が読めるから悪くないかも。", "casual", casual_kind="small_talk",
              reply_points=["家で本が読めること", "雨の日は静かで落ち着くこと"], followup_question="何かおすすめの本はありますか？"),
         tick(150),
         user(170, "何かおすすめある？", "question", question_type="choice",
              hints=["雨の日なら短い随筆集が合いそうですわ", "一編が短いので、疲れている時でも読みやすいと思いますの"], reply_points=[]),
         tick(225),
     ]},
    {"title_hint": "新しい手帳", "memories": [
         mem("mem_notebook_told", type="fact", scope="user_told", horizon=1, age_days=1, importance=0.55, confidence=0.80,
             text="利用者は手帳を選ぶのに迷っていると話していた", value="手帳選びに迷っている最中", tags=["手帳", "notebook", "user_told", "small_talk"],
             ref_phrases={"user_told": "前に、手帳を選ぶのに迷っていると話してくれたことがありましたね。もう決まったのですね。"}),
     ],
     "turns": [
         user(20, "新しい手帳、とうとう買ったんだ。", "casual", casual_kind="small_talk",
              reply_points=["新しい手帳を買ったこと", "書き心地がよくて続けられそうなこと"],
              memory_cue={"query": "手帳 選ぶ 迷う 新しい", "tags": ["手帳", "notebook", "user_told"], "work": ""}),
         tick(70),
         user(95, "書き心地がよくて、つい何でも書きたくなるよ。", "opinion",
              reply_points=["書き心地がよくて何でも書きたくなること", "続けられそうな予感がすること"]),
         tick(140),
         tags(user(165, "前に私が手帳について何て言ってたか覚えてる？", "question", question_type="memory",
                   memory_query={"query": "手帳 選ぶ 迷う 相談", "tags": ["手帳", "notebook", "user_told"],
                                 "prefer_subject": "", "expected_scope": "user_told", "must_contain": ["手帳"]},
                   points=[], reply_points=[]), "memory_probe"),
         tick(215),
     ]},
    {"title_hint": "平和な一日", "memories": [
         mem("mem_calm_evening", scope="shared_session", horizon=1, age_days=1, importance=0.50, confidence=0.82,
             text="一緒に静かな夜にお茶を飲みながら雑談した", tags=["お茶", "small_talk", "夜"],
             ref_phrases={"shared_session": "そういえば、前に一緒に静かな夜にお茶を飲みながら話しましたわね。"}),
     ],
     "turns": [
         user(20, "今日は特に何もない平和な日だったよ。", "casual", casual_kind="small_talk",
              reply_points=["今日は特に何もない平和な日だったこと", "のんびりできたこと"], followup_question="何かいいことはありましたか？"),
         tick(65),
         user(95, "こういう日もいいよね。", "opinion",
              reply_points=["何もない日ものんびりできていいこと", "小さな幸せを感じられること"]),
         tick(140),
         user(165, "イタコちゃんは今日どうだった？", "question", question_type="feeling",
              points=["今日は静かで落ち着いていました"], feeling_response="あなたと話せて、穏やかな気持ちになりました",
              reply_points=[], hints=[]),
         tick(220),
     ]},
]


def build_small_talk(s: dict[str, Any], v: int, h: int) -> dict[str, Any]:
    sess = session("雑談", "", focus="low", hour=20, duration=240, label="small_talk")
    prior_memories = []
    for raw in s.get("memories", []):
        rec = dict(raw)
        if rec.get("scope") == "shared_session":
            rec["age_days"] = float(h)
        else:
            rec["age_days"] = float(min(365, max(1, h)))
        prior_memories.append(rec)
    events = []
    for ev in s["turns"]:
        events.append(ev)
    return finalize("small_talk", v, h, {"title_hint": s["title_hint"], "slots": "small_talk"}, events=events,
                    sess=sess, prior_memories=prior_memories)


BUILDERS = {
    "game_victory": (GV_VARIANTS, build_game_victory),
    "losing_streak": (LS_VARIANTS, build_losing_streak),
    "comeback": (CB_VARIANTS, build_comeback),
    "movie_sad_scene": (SD_VARIANTS, build_movie_sad_scene),
    "foreshadowing_payoff": (FP_VARIANTS, build_foreshadowing_payoff),
    "favorite_character_exit": (FX_VARIANTS, build_favorite_character_exit),
    "reading": (RD_VARIANTS, build_reading),
    "study": (ST_VARIANTS, build_study),
    "small_talk": (SM_VARIANTS, build_small_talk),
}
