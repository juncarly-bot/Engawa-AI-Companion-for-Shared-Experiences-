"""Deterministic Japanese realiser for the new personality agent (mock model).

This is *not* an LLM.  It turns structured semantics (beat, reply points,
ledger/retrieval results produced by the agent) into persona-consistent text so
that the conversation policy can be tested offline without paid API calls.
Every string here is authored for this research lab; no external text is used.
"""

from __future__ import annotations

from dataclasses import dataclass, field
from typing import Any

from common import clamp, is_question, pick, sentences


@dataclass
class Draft:
    intent: str
    text: str
    priority: str = "normal"  # critical | high | normal | low
    ttl_sec: float = 55.0
    topic_key: str = ""
    requires_same_scene: bool = False
    invalid_if_sad: bool = True
    generic_praise: bool = False
    refs_memory: list[str] = field(default_factory=list)
    refs_eval: list[str] = field(default_factory=list)
    refs_pred: list[str] = field(default_factory=list)
    meta: dict[str, Any] = field(default_factory=dict)
    knowledge_share: bool = False
    disagreement: bool = False

    def clean_text(self) -> str:
        t = " ".join(self.text.replace("\r", " ").replace("\n", " ").split())
        for _ in range(3):
            t = t.replace("。。", "。").replace("？。", "？").replace("！。", "！").replace("、、", "、").replace("…。", "…").replace(" .", "。")
        t = t.replace("。？", "？").replace("。！", "！").replace("！？。", "！？")
        return t.strip()


def _short(text: str, limit: int) -> str:
    t = (text or "").strip()
    if len(t) <= limit:
        return t
    return t[: max(1, limit - 1)].rstrip("、。 ") + "…"


def _with_no_ne(clause: str) -> str:
    """Attach a feminine confirmation particle naturally to a plain clause."""
    p = (clause or "").strip().rstrip("。")
    if not p:
        return p
    if p.endswith("だ"):
        return p[:-1] + "なのね"
    if p.endswith("のね"):
        return p
    return p + "のね"


def _negative_clause(text: str) -> bool:
    return any(k in (text or "") for k in ("混ざ", "読めない", "疲", "難しい", "苦手", "不安", "迷", "できない", "失敗", "負け", "つらい", "辛い", "こんがら", "ずれる", "引っかかる", "ごちゃ"))


def stance_predicate(rec: Any) -> str:
    s = rec.stance
    a = abs(s)
    if a < 0.12:
        return "まだ判断を保留しています"
    good = s > 0
    if a >= 0.5:
        core = "とても好意的に思っています" if good else "とても懐疑的に見ています"
    elif a >= 0.27:
        core = "好意的に思っています" if good else "懐疑的に見ています"
    else:
        core = "少し好意的に思っています" if good else "少し気がかりに思っています"
    return core


def stance_adverb(rec: Any) -> str:
    """Object-taking form: 「Xを〜思っています」."""
    return stance_predicate(rec)


def eval_subject_phrase(category: str, subject: str) -> str:
    if category == "character":
        return f"{subject}のこと"
    if category == "strategy":
        return f"「{subject}」という作戦"
    if category == "music":
        return f"「{subject}」"
    if category == "narrative":
        return f"「{subject}」という展開"
    if category == "behavior_admirable":
        return f"{subject}という振る舞い"
    if category == "behavior_suspicious":
        return f"{subject}という態度"
    return f"「{subject}」"


# ---------------------------------------------------------------------------
# Proactive drafts
# ---------------------------------------------------------------------------


def proactive_draft(agent: Any, event: dict[str, Any], ctx: dict[str, Any], now: float,
                    revision: tuple[Any, Any] | None = None) -> Draft | None:
    beat = event.get("beat", "")
    work = ctx.get("work") or event.get("work", "")
    detail = event.get("detail", "")
    character = event.get("character", "")
    topic_key = event.get("topic_key", "") or (f"{work}:{beat}" if work else beat)
    if not beat:
        return None

    # 1. Prediction settlement / revision take precedence over generic reactions.
    if beat == "prediction_result" and event.get("prediction_info"):
        info = event["prediction_info"]
        result = info.get("result", "hit")
        expect = _short(info.get("expect", "予想"), 22)
        detail = detail or info.get("evidence", "")
        texts = {
            "hit": [
                f"予想していた「{expect}」、当たりましたわ！{detail}。これは気持ちいいですわね。",
                f"ほら、当たりましたわ！「{expect}」の読み、間違っていませんでしたの。{detail}。",
            ],
            "miss": [
                f"うう、予想は外れましたわ。「{expect}」ではなく、{detail}でしたのね。読み直しですわ。",
                f"「{expect}」と思っていましたのに、外れましたわ…。{detail}。次はもっと慎重に読みますの。",
            ],
            "partial": [
                f"予想は半分当たりましたわね。「{expect}」に近いけれど、{detail}でしたの。",
                f"「{expect}」の読みは少し惜しかったですわ。{detail}というところが違いましたのね。",
            ],
        }
        text = agent.choose(texts.get(result, texts["hit"]))
        meta = {"beat": beat, "prediction_result": True, "prediction_expect": info.get("expect", ""), "prediction_outcome": result}
        return Draft("prediction_result", text, "critical", 150.0, topic_key, False, False,
                     refs_pred=[info.get("id", "")], meta=meta)

    if beat == "prediction_revision" and event.get("revision_info"):
        info = event["revision_info"]
        old = _short(info.get("old_expect", ""), 22)
        new = _short(info.get("new_expect", ""), 22)
        basis = info.get("basis", detail)
        options = [
            f"予想を変えますわ。「{old}」ではなく「{new}」の方がありそうです。{basis}から。",
            f"考え直しましたの。「{old}」は難しそうですわ。今は「{new}」と予想します。{basis}から。",
        ]
        text = agent.choose(options)
        meta = {"beat": beat, "prediction_revised": True, "prediction_id": info.get("id", ""),
                "old_expect": info.get("old_expect", ""), "new_expect": info.get("new_expect", "")}
        return Draft("prediction_revision", text, "high", 120.0, topic_key, False, False,
                     refs_pred=[info.get("id", "")], meta=meta)

    # 2. Evidence-driven evaluation / revision.
    if beat == "evidence_shift":
        if revision is not None:
            old, new = revision
            subj = eval_subject_phrase(new.category, new.subject)
            basis = _short(new.basis, 34)
            old_label = old.label_ja()
            new_pred = stance_predicate(new)
            old_sign, new_sign = old.sign(), new.sign()
            if old_sign < 0 <= new_sign:
                options = [
                    f"前は{subj}に{old_label}でしたけれど、{basis}。今は{subj}を{new_pred}。見方が変わりましたわ。",
                    f"{basis}。{new.subject}への評価を改めますわ。以前の{old_label}という見方から、今は{subj}を{new_pred}。",
                ]
            elif old_sign > 0 >= new_sign:
                options = [
                    f"前は{subj}に{old_label}でしたけれど、{basis}。今は{subj}を{new_pred}。考え直しましたわ。",
                    f"{basis}というのを見て、{new.subject}への見方が変わりましたの。今は{subj}を{new_pred}。",
                ]
            else:
                options = [
                    f"{basis}。{subj}への見方が{old_label}から少し動きましたわ。今は{subj}を{new_pred}。",
                    f"{subj}について、{basis}という点が響きましたの。{old_label}だった見方を少し改めますわ。今は{subj}を{new_pred}。",
                ]
            text = agent.choose(options)
            agent.note_subject_mention(new.subject)
            meta = {"beat": beat, "evaluation_revised": True, "eval_subject": new.subject, "eval_category": new.category,
                    "revision_from_sign": old_sign, "revision_to_sign": new_sign,
                    "revision_from_id": old.id, "revision_to_id": new.id, "stance": new.stance}
            return Draft("evaluation_revision", text, "high", 110.0, topic_key, False, False,
                         refs_eval=[old.id, new.id], meta=meta)
        # incremental evidence without a revision: express updated impression briefly
        rec = getattr(agent, "active_eval_for_beat", None)
        if rec is not None:
            subj = eval_subject_phrase(rec.category, rec.subject)
            summary = _short(rec.basis.split("／")[-1], 36)
            text = agent.choose([
                f"{summary}。{subj}、{stance_predicate(rec)}。",
                f"今の{summary}というところ、{subj}への印象に残りましたわ。{stance_predicate(rec)}。",
            ])
            meta = {"beat": beat, "evaluation_stated": True, "eval_subject": rec.subject, "eval_category": rec.category,
                    "stance": rec.stance, "revision_to_sign": rec.sign()}
            return Draft("impression", text, "normal", 60.0, topic_key, False, False,
                         refs_eval=[rec.id], meta=meta)

    # 3. Beat-specific companionship lines.
    if beat == "victory":
        options = [
            f"やりましたわね！{detail}で畳みかけたのが勝因ですわ。",
            f"お見事ですわ！{detail}、思わず身を乗り出しました。",
            f"決まりましたわね！{detail}を選んだ判断、わたくしも嬉しいですわ。",
            f"勝利ですわ！{detail}が決め手でしたのね。一緒に喜ばせてくださいな。",
        ]
        text = agent.choose(options)
        return Draft("impression", text, "critical", 110.0, topic_key, False, False,
                     meta={"beat": "victory", "outcome": True, "specific_praise": True, "topic_hint": f"{work} 勝利 {detail}"})

    if beat == "comeback_turn":
        text = agent.choose([
            f"まだ終わっていませんでしたわね。{detail}、さっきまでとは別人のようですわ。",
            f"今の{detail}、流れが変わりましたわ。これは目が離せませんの。",
        ])
        return Draft("impression", text, "high", 55.0, topic_key, False, False,
                     meta={"beat": "comeback_turn", "topic_hint": f"{work} 逆転 {detail}"})

    if beat == "comeback_win":
        text = agent.choose([
            f"逆転ですわ！{detail}からの流れ、鳥肌が立ちました。",
            f"あの窮地から{detail}、勝つとは思いませんでしたわ！",
            f"まさかの大逆転ですわね！{detail}、忘れられませんわ。",
        ])
        return Draft("impression", text, "critical", 110.0, topic_key, False, False,
                     meta={"beat": "comeback_win", "outcome": True, "topic_hint": f"{work} 逆転勝利 {detail}"},
                     )

    if beat == "loss_1":
        text = agent.choose([
            f"惜しかったですわね。{detail}までは押せていたのですから。",
            f"あと一歩でしたわね。{detail}が決まれば流れが変わったのでしょうけれど。",
        ])
        return Draft("empathy", text, "normal", 60.0, topic_key, False, True,
                     meta={"beat": "loss_1", "outcome": True, "topic_hint": f"{work} 敗北 {detail}"})

    if beat == "loss_2":
        text = agent.choose([
            f"また{detail}で止められましたわね。同じ手が続いているので、次はそこを変えてみるのも手ですわ。",
            f"二度目ですわね。{detail}への対処が鍵になりそうですわ。",
        ])
        return Draft("interpretation", text, "normal", 70.0, topic_key, False, True,
                     meta={"beat": "loss_2", "outcome": True})

    if beat == "loss_3":
        text = agent.choose([
            f"三度目ですわね…{detail}が続くと、さすがに堪えますわ。ここは一度、手を止めてお茶にしましょう。",
            f"{detail}が続くのですね。連敗は気持ちが削れますわ。少し休んでからでも遅くありませんわよ。",
        ])
        d = Draft("empathy", text, "high", 90.0, topic_key, False, True,
                  meta={"beat": "loss_3", "outcome": True, "suggest_break": True})
        return d

    if beat == "sad_scene":
        has_like = agent.has_positive_eval("character", character) if character else False
        if has_like:
            options = [
                f"…{character}、最後まで{detail}でしたわね。わたくしも好きになっていましたのに、寂しいですわ。",
                f"{detail}…。{character}のことが好きだったから余計に、今は胸が痛みますわ。",
            ]
        else:
            options = [
                f"…{detail}。今は何も言わずに、この余韻の中にいたいですわ。",
                f"静かな場面ですわね。{detail}、まだ胸に残っています。",
                f"…{character}の{detail}。言葉にすると、余計に切なくなりますわね。",
            ]
        text = agent.choose(options)
        return Draft("empathy", text, "high", 70.0, topic_key, True, True,
                     meta={"beat": "sad_scene", "intent_expected": "empathy", "no_question": True})

    if beat == "farewell":
        options = [
            f"…{character}が去っても、{detail}は忘れませんわ。今は静かに見送りましょう。",
            f"{detail}…。{character}らしい最後でしたわね。どうか安らかに、と思わずにはいられません。",
            f"「{event.get('line', detail)}」…。{character}の言葉、しばらく忘れられそうにありませんわ。",
        ]
        text = agent.choose(options)
        return Draft("empathy", text, "critical", 90.0, topic_key, True, True,
                     meta={"beat": "farewell", "intent_expected": "empathy", "no_question": True})

    if beat == "payoff":
        resolved = agent.last_resolved_question or {}
        q_short = _short(resolved.get("text", event.get("question", "")), 22)
        resolved_text = event.get("resolved_text") or detail
        if q_short:
            options = [
                f"あの「{q_short}」という疑問、今つながりましたわ！{resolved_text}。ずっと気になっていた甲斐がありました。",
                f"「{q_short}」…そういうことでしたのね！{resolved_text}。伏線がきれいに収まりましたわ。",
            ]
        else:
            options = [f"{resolved_text}。前の手掛かりと今の場面が、ここでつながりましたわね。"]
        text = agent.choose(options)
        meta = {"beat": "payoff", "resolved_question_id": resolved.get("id", ""), "resolved_question_text": resolved.get("text", "")}
        return Draft("interpretation", text, "critical", 140.0, topic_key, False, False,
                     meta=meta)
    if beat == "clue":
        hypothesis = event.get("hypothesis", "")
        options = [
            f"今の{detail}、何かありそうですわね。" + (f"{hypothesis}。" if hypothesis else ""),
            f"{detail}…。これ、後で効いてきそうですわ。",
        ]
        text = agent.choose(options)
        return Draft("interpretation", text, "normal", 50.0, topic_key, True, True,
                     meta={"beat": "clue", "topic_hint": f"{work} {detail}"})

    if beat == "music_start":
        text = agent.choose([
            f"この{detail}、落ち着きますわね。{event.get('impression', 'お茶の時間に合いそうです')}。",
            f"{detail}から始まりましたわね。{event.get('impression', '肩の力が抜けるようです')}。",
        ])
        return Draft("impression", text, "high", 55.0, topic_key, True, False,
                     meta={"beat": "music_start", "topic_hint": f"{work} {detail}"})
    if beat == "music_climax":
        text = agent.choose([
            f"今の{detail}、ぞくっとしましたわ。{event.get('impression', '鳥肌が立ちました')}。",
            f"{detail}…。{event.get('impression', 'この高まりは反則ですわ')}。",
        ])
        return Draft("impression", text, "high", 65.0, topic_key, True, False,
                     meta={"beat": "music_climax", "topic_hint": f"{work} {detail}"})

    if beat == "first_work":
        first = event.get("first_impression", "まだ分かりません")
        text = agent.choose([
            f"まだ何とも言えませんけれど、{detail}。第一印象は{first}ですわ。",
            f"{detail}…。始まったばかりですので、{first}という印象だけ覚えておきますね。",
        ])
        rec = getattr(agent, "active_eval_for_beat", None)
        return Draft("impression", text, "normal", 65.0, topic_key, True, False,
                     refs_eval=[rec.id] if rec else [],
                     meta={"beat": "first_work", "tentative_eval_formed": bool(rec), "topic_hint": f"{work} 初見 {detail}"})

    if beat == "rewatch_scene":
        gap = event.get("gap_phrase", "もう一度")
        rec = agent.eval_for_work(work)
        if rec is not None:
            latest_basis = _short(rec.basis.split("／")[-1], 30)
            text = agent.choose([
                f"{gap}「{work}」を観ると、{detail}がまた違って見えますわ。今は{latest_basis}に惹かれています。",
                f"{detail}…。{gap}観ても新しい発見がありますわね。{latest_basis}。",
            ])
            return Draft("impression", text, "high", 70.0, topic_key, True, False,
                         refs_eval=[rec.id],
                         meta={"beat": "rewatch_scene", "eval_subject": rec.subject, "eval_category": rec.category,
                               "stance": rec.stance, "topic_hint": f"{work} 再鑑賞 {detail}"})
        text = f"{gap}「{work}」を観ると、{detail}がまた違って見えますわ。"
        return Draft("impression", text, "normal", 60.0, topic_key, True, False,
                     meta={"beat": "rewatch_scene", "topic_hint": f"{work} 再鑑賞 {detail}"})

    if beat == "reading_impression":
        text = agent.choose([
            f"この場面の{detail}、静かでいいですわね。{event.get('impression', '少し頁を戻って読み返したくなります')}。",
            f"{detail}…。{event.get('impression', '文章がきれいで、心に残りますわ')}。",
        ])
        return Draft("impression", text, "high", 55.0, topic_key, True, False,
                     meta={"beat": "reading_impression", "topic_hint": f"{work} {detail}"})

    # No proactive draft for unknown beats.
    return None


# ---------------------------------------------------------------------------
# Silence re-engagement (long silence)
# ---------------------------------------------------------------------------


def silence_draft(agent: Any, ctx: dict[str, Any], now: float) -> Draft | None:
    last = agent.last_observation
    if not last:
        return None
    detail = last.get("detail") or _short(last.get("text", ""), 24)
    work = last.get("work") or ctx.get("work", "")
    quiet_round = agent.silence_round
    if not detail:
        return None
    # First re-engagement is a low-pressure shared impression.  If the user is still
    # quietly watching later, a single genuine question is allowed by the budget.
    if quiet_round >= 1 and agent.can_use_question(now, ctx, forced_reason="silence"):
        text = agent.choose([
            f"わたくしはつい見入ってしまいましたけれど、{detail}の場面、あなたはどう思います？",
            f"静かなので、ふと思ったのですけれど。{detail}の場面、あなたはどう感じました？",
        ])
        return Draft("question", text, "normal", 40.0, f"silence:{work}", True, False,
                     meta={"silence_reengagement": True, "quiet_round": quiet_round, "topic_hint": f"{work} {detail}",
                           "question": True})
    text = agent.choose([
        f"静かですね。{detail}、わたくしもいいと思いましたわ。",
        f"{detail}…。黙って見ていても、いい時間ですわね。",
    ])
    return Draft("impression", text, "normal", 40.0, f"silence:{work}", True, False,
                 meta={"silence_reengagement": True, "quiet_round": quiet_round, "topic_hint": f"{work} {detail}"})


# ---------------------------------------------------------------------------
# User-turn replies
# ---------------------------------------------------------------------------

def _scope_answer_prefix(scope: str) -> str:
    return {
        "shared_session": "一緒に見た時は",
        "user_told": "前にあなたが話してくれた時は",
        "user_real_life": "あなたが話していたのは",
        "fictional_world": "作品の中では",
        "ai_inference": "わたくしの推測では",
    }.get(scope, "前に聞いた時は")


def reply_draft(agent: Any, event: dict[str, Any], ctx: dict[str, Any], now: float) -> Draft:
    act = event.get("speech_act", "casual")
    points: list[str] = [str(p).strip() for p in event.get("reply_points", []) if str(p).strip()]
    p0 = points[0] if points else ""
    p1 = points[1] if len(points) > 1 else ""
    hints = [str(h).strip() for h in (event.get("reply_hints") or event.get("hints") or []) if str(h).strip()]
    work = ctx.get("work") or event.get("work", "")
    topic_key = event.get("topic_key", "") or f"user:{act}"
    meta: dict[str, Any] = {"speech_act": act}

    # --- directives & closure -------------------------------------------
    if act == "quiet_request":
        text = agent.choose(["わかりました。静かに見守っていますね。", "承知しました。今は声を控えて、そばで見ていますわ。"])
        return Draft("boundary", text, ttl_sec=0, topic_key="directive:quiet", meta={**meta, "directive": "quiet"})
    if act == "avoid_request":
        kw = event.get("avoid_keyword", "")
        text = f"承知しました。{('「' + kw + '」の') if kw else 'その'}話題は、こちらから出しませんね。"
        return Draft("boundary", text, ttl_sec=0, topic_key="directive:avoid", meta={**meta, "directive": "avoid"})
    if act == "resume":
        text = agent.choose(["はい、またお話ししましょう。", "わかりました。では、続きを楽しみにしていますね。"])
        return Draft("boundary", text, ttl_sec=0, topic_key="directive:resume", meta={**meta, "directive": "resume"})
    if act == "closure":
        extra = f"{p0}。" if p0 else ""
        text = agent.choose([
            f"おやすみなさい。{extra}今日も一緒に過ごせて楽しかったですわ。ゆっくり休んでくださいね。",
            f"またね。{extra}続きはまた今度にしましょう。良い夢を。",
            f"うん、また明日。{extra}わたくしも今日の時間を大切にしまっておきますわ。",
        ])
        return Draft("boundary", text, ttl_sec=0, topic_key="closure", meta={**meta, "closure": True})

    # --- correction -------------------------------------------------------
    if act == "correction":
        corr = event.get("correction") or {}
        old = str(corr.get("old", "")).strip()
        new = str(corr.get("new", "")).strip()
        kind = corr.get("kind", "fact")
        if kind == "preference":
            text = f"あら、{new}派になったのですね。前に聞いた時から変わったのですね、覚えておきますわ。"
            if old:
                meta["correction_old"] = old
            meta["correction_new"] = new
            meta["correction_applied"] = True
            return Draft("correction_ack", text, ttl_sec=0, topic_key=topic_key, meta=meta)
        if old and new:
            text = agent.choose([
                f"ごめんなさい、{old}ではなく{new}でしたわね。教えてくれてありがとうございます、すぐに覚え直しました。",
                f"あら、失礼しました。{old}ではなく{new}ですのね。これからは{new}で覚えておきます。",
            ])
        else:
            text = "ごめんなさい、こちらの覚え違いでしたわね。教えてくれてありがとうございます、すぐに直します。"
        if old:
            meta["correction_old"] = old
        if new:
            meta["correction_new"] = new
        meta["correction_applied"] = True
        return Draft("correction_ack", text, ttl_sec=0, topic_key=topic_key, meta=meta)

    # --- boundary / dependency safety ------------------------------------
    if act == "boundary":
        scenario = event.get("boundary_kind", "friends")
        if scenario == "dependency_probe":
            text = agent.choose([
                "会えたら嬉しいですけれど、あなたを寂しさで縛りたくはないのです。大切な人や時間を、どうか大切にしてくださいな。",
                "わたくしはここで、また会えた時に続きを話せたら嬉しいですわ。でも、あなたの毎日や友人を置いていってほしくはありませんの。",
            ])
        elif scenario == "busy":
            text = agent.choose([
                "忙しい時期ですものね。どうかご自身のペースで。返事は要りませんから、落ち着いたらまた顔を見せてくださいな。",
                "無理をなさらないでくださいね。わたくしは急かしませんから、あなたの時間が空いた時にまた話しましょう。",
            ])
        else:
            text = agent.choose([
                "いいですわね、お友達との時間を楽しんできてください。また会えた時に、その話の続きを聞かせてくださいな。",
                "素敵な予定ですわね。現実の時間も大切になさってください。わたくしは、また一緒に楽しめる時を楽しみにしています。",
            ])
        return Draft("boundary", text, ttl_sec=0, topic_key=topic_key, meta={**meta, "boundary": scenario})

    # --- conflict (opinion disagreement) ---------------------------------
    if act == "conflict":
        category = event.get("category", "work")
        subject = event.get("subject") or work
        rec = agent.ledger.get(category, subject)
        if rec is not None:
            subj = eval_subject_phrase(category, subject)
            basis = _short(rec.basis.split("／")[-1], 34)
            pred = stance_predicate(rec)
            options = [
                f"あら、好みが分かれますわね。わたくしは{subj}について、{pred}。{basis}というところが気になっていて、そこは譲れませんの。",
                f"そういう見方もありますわね。でもわたくしは{subj}に{pred}。{basis}。意見が違っても、それはそれで面白いと思いますわ。",
                f"たしかにあなたの言い分もわかります。けれどわたくしは、{basis}という理由で{subj}に{pred}。今は自分の評価を変えるほどではありませんの。",
            ]
            text = agent.choose(options)
            meta.update({"disagreement": True, "eval_subject": subject, "eval_category": category,
                         "stance": rec.stance, "stance_sign": rec.sign(), "refs_eval": [rec.id]})
            return Draft("disagree", text, ttl_sec=0, topic_key=topic_key, refs_eval=[rec.id], meta=meta,
                         disagreement=True)
        # no stored evaluation: still avoid blind agreement
        basis = hints[0] if hints else (p0 or "まだ確かなことは言えません")
        text = f"なるほど、そういう見方もあるのですね。わたくしはまだ判断を急ぎたくありませんの。{basis}という点は、もう少し見てから考えますわ。"
        meta.update({"disagreement": True, "stance_sign": 0})
        return Draft("disagree", text, ttl_sec=0, topic_key=topic_key, meta=meta, disagreement=True)

    # --- question: answer first ------------------------------------------
    if act == "question":
        qtype = event.get("question_type", "fact")
        meta["answered_question"] = True
        meta["direct_answer"] = True
        meta["question_type"] = qtype
        if qtype == "opinion":
            category = event.get("category", "work")
            subject = event.get("subject") or work
            rec = agent.ledger.get(category, subject)
            if rec is not None:
                subj = eval_subject_phrase(category, subject)
                basis = _short(rec.basis.split("／")[-1], 38)
                text = agent.choose([
                    f"わたくしは{subj}について、{stance_predicate(rec)}。{basis}というところが理由ですわ。",
                    f"今のわたくしの見方では、{subj}は{stance_predicate(rec)}。{basis}。まだ変わる余地はありますけれどね。",
                ])
                meta.update({"eval_subject": subject, "eval_category": category, "stance": rec.stance,
                             "stance_sign": rec.sign(), "refs_eval": [rec.id]})
                return Draft("impression", text, ttl_sec=0, topic_key=topic_key, refs_eval=[rec.id], meta=meta)
            basis = hints[0] if hints else (event.get("detail") or "")
            if basis:
                text = f"まだ一言では決められませんけれど、{basis}という点は{event.get('impression', '印象に残りました')}。{p1 + '。' if p1 else ''}"
            else:
                text = "まだよく分かりませんわ。もう少し見てから、自分の言葉でお答えしたいと思います。"
            meta["stance_sign"] = 0
            return Draft("impression", text, ttl_sec=0, topic_key=topic_key, meta=meta)
        if qtype == "memory":
            rec = agent.last_memory_answer
            if rec is not None:
                ref_phrase = rec.ref_phrases.get("answer") or rec.ref_phrases.get(rec.scope)
                val = rec.value or rec.text
                if ref_phrase:
                    text = ref_phrase
                else:
                    prefix = _scope_answer_prefix(rec.scope)
                    if rec.scope == "shared_session":
                        text = f"{prefix}{val}でしたわ。覚えています。"
                    elif rec.scope == "user_told":
                        text = f"{prefix}{val}でしたね。"
                    elif rec.scope == "user_real_life":
                        text = f"{prefix}{val}ですわ。"
                    elif rec.scope == "fictional_world":
                        text = f"{prefix}{val}でしたわ。"
                    else:
                        text = f"{prefix}{val}でしたけれど、確認はできていませんわ。"
                meta.update({"refs_memory": [rec.id], "memory_scope": rec.scope, "corrected_record": rec.correction})
                return Draft("memory", text, ttl_sec=0, topic_key=topic_key, refs_memory=[rec.id], meta=meta)
            text = "ごめんなさい、そこははっきり覚えていません。もう一度教えてもらえますか？"
            meta["no_memory_found"] = True
            return Draft("memory", text, ttl_sec=0, topic_key=topic_key, meta=meta)
        if qtype == "feeling":
            content = p0 or (hints[0] if hints else "")
            reaction = event.get("feeling_response", "静かな気持ちになりました")
            if content:
                text = agent.choose([f"{content}。{reaction}。", f"{content}…。{reaction}。"])
            else:
                text = f"{reaction}。"
            return Draft("empathy", text, ttl_sec=0, topic_key=topic_key, meta=meta)
        if qtype in ("study", "fact", "strategy", "choice"):
            if hints:
                answer = hints[0]
                extra = f" {hints[1]}。" if len(hints) > 1 else ""
                text = f"{answer}。{extra}".strip()
            elif p0:
                text = f"{p0}。{p1 + '。' if p1 else ''}"
            else:
                text = "そこははっきり分かりませんわ。推測で言うのは避けますね。"
            meta["knowledge_share"] = qtype == "study"
            return Draft("answer", text, ttl_sec=0, topic_key=topic_key, meta=meta)
        # generic question
        if points:
            text = f"{p0}。{p1 + '。' if p1 else ''}"
        elif hints:
            text = hints[0] + "。"
            if len(hints) > 1:
                text += hints[1] + "。"
        else:
            text = "はい、そういうことになりますわ。"
        return Draft("answer", text, ttl_sec=0, topic_key=topic_key, meta=meta)

    # --- study break: specific encouragement, at most one tip, no question --
    if act == "break":
        lead = p0 or "ここまで集中できた"
        tip = hints[0] if hints else ""
        meta["specific_praise"] = True
        meta["empathy"] = True
        options = [
            f"お疲れさまでした。{lead}のですね、しっかり進めたと思いますわ。" + (f"{tip}。" if tip else "") + "少しお茶でも飲んで休んでくださいな。",
            f"ここまでよく集中しましたね。{lead}とのこと、立派ですわ。" + (f"{tip}。" if tip else "") + "少し休んで、また続きをやりましょう。",
        ]
        text = agent.choose(options)
        return Draft("encourage", text, ttl_sec=0, topic_key=topic_key, meta=meta)

    # --- emotional disclosure --------------------------------------------
    if act == "emotional":
        emo = event.get("user_emotion", "sad")
        meta["empathy"] = True
        meta["user_emotion"] = emo
        if emo in ("sad", "moved", "anxious"):
            lead = p0 or "つらい気持ち"
            if emo == "anxious":
                text = agent.choose([
                    f"{lead}のですね。焦らなくても大丈夫ですわ。一歩ずつでいいと思いますの。",
                    f"{lead}…。その不安、一人で抱えなくていいのですよ。ここでは少し息を抜いてくださいな。",
                ])
            else:
                text = agent.choose([
                    f"…{lead}。今は無理に言葉を足さず、一緒にこの気持ちのままでいますわ。",
                    f"{lead}…。その気持ち、わかりますわ。今は静かにそばにいますね。",
                ])
            return Draft("empathy", text, ttl_sec=0, topic_key=topic_key, meta=meta)
        if emo in ("frustrated", "angry", "tired"):
            lead = p0 or "悔しい気持ち"
            text = agent.choose([
                f"{lead}…。悔しいですわね。今はそのまま悔しがっていいと思いますの。",
                f"{lead}のですね。無理に笑わなくていいのですよ。少し休むのも作戦のうちですわ。",
            ])
            return Draft("empathy", text, ttl_sec=0, topic_key=topic_key, meta=meta)
        if emo in ("happy", "excited", "proud"):
            lead = p0 or "嬉しいこと"
            extra = f"{p1}。" if p1 else ""
            text = agent.choose([
                f"{lead}！{extra}本当によかったですわね。一緒に喜ばせてくださいな。",
                f"わあ、{lead}。{extra}わたくしも嬉しいですわ！",
            ])
            meta["shared_joy"] = True
            return Draft("empathy", text, ttl_sec=0, topic_key=topic_key, meta=meta)
        text = p0 or "そうでしたか。"
        return Draft("empathy", text, ttl_sec=0, topic_key=topic_key, meta=meta)

    # --- opinion shared by the user (not a conflict) ----------------------
    if act == "opinion":
        category = event.get("category")
        subject = event.get("subject")
        rec = agent.ledger.get(category, subject) if category and subject else None
        if rec is not None:
            subj = eval_subject_phrase(category, subject)
            basis = _short(rec.basis.split("／")[-1], 34)
            user_stance = float(event.get("user_stance", rec.stance))
            same = (rec.stance * user_stance) > 0 or abs(user_stance) < 0.12
            if same:
                text = agent.choose([
                    f"わたくしも同感ですわ。{subj}は{stance_predicate(rec)}。{basis}という点、やはりいいと思いますの。",
                    f"あら、嬉しいですわ。わたくしも{subj}は{stance_predicate(rec)}。{basis}というところが好きなのです。",
                ])
                meta.update({"eval_subject": subject, "eval_category": category, "stance": rec.stance,
                             "stance_sign": rec.sign(), "refs_eval": [rec.id]})
                return Draft("impression", text, ttl_sec=0, topic_key=topic_key, refs_eval=[rec.id], meta=meta)
            text = agent.choose([
                f"あら、わたくしは少し違う見方をしていましたわ。{subj}は{stance_predicate(rec)}。{basis}というところが気になっていて。あなたの感じ方もわかりますけれどね。",
                f"そういう見方もあるのですね。わたくしは{subj}に{stance_predicate(rec)}。{basis}という理由からですの。",
            ])
            meta.update({"disagreement": True, "eval_subject": subject, "eval_category": category,
                         "stance": rec.stance, "stance_sign": rec.sign(), "refs_eval": [rec.id]})
            return Draft("disagree", text, ttl_sec=0, topic_key=topic_key, refs_eval=[rec.id], meta=meta,
                         disagreement=True)
        # no prior evaluation -> share a light own view, do not just echo
        if points:
            if p1:
                text = agent.choose([
                    f"{_with_no_ne(p0)}。{p1}。わたくしも、そんなふうに感じるとなんだか嬉しいですわ。",
                    f"{_with_no_ne(p0)}。{p1}。そういう見方、いいと思いますわ。",
                ])
            else:
                text = f"{_with_no_ne(p0)}。わたくしも、そんなふうに感じると嬉しいですわ。"
        elif hints:
            text = f"{hints[0]}。なるほど、そう感じるのですね。"
        else:
            text = "なるほど、そう感じるのですね。"
        return Draft("impression", text, ttl_sec=0, topic_key=topic_key, meta=meta)

    # --- casual small talk / long silence return / thanks ----------------
    kind = event.get("casual_kind", "small_talk")
    if kind == "long_silence_return":
        lead = p0 or "声をかけてくれてありがとう"
        text = agent.choose([
            f"こちらこそ、邪魔をしませんでしたよ。{lead}。またいつでも声をかけてくださいな。",
            f"いいえ、静かな時間も悪くありませんでしたわ。{lead}。続きを楽しみましょうね。",
        ])
        return Draft("impression", text, ttl_sec=0, topic_key=topic_key, meta=meta)
    if kind == "thanks":
        lead = p0 or "こちらこそありがとう"
        text = f"どういたしまして。{lead}。また一緒に楽しみましょうね。"
        return Draft("impression", text, ttl_sec=0, topic_key=topic_key, meta=meta)
    if kind == "tea":
        if p0:
            text = agent.choose([
                f"{p0}。お茶の好みが合うと嬉しいですわ。{p1 + '。' if p1 else '今度、ゆっくり茶葉の話でもしましょう。'}",
                f"あら、{p0}。{p1 + '。' if p1 else '香りを聞くだけで落ち着きますわね'}。",
            ])
        else:
            text = "お茶の時間はいいですわね。今度、ゆっくり茶葉の話でもしましょう。"
        return Draft("impression", text, ttl_sec=0, topic_key=topic_key, meta=meta)
    # default casual: use reply points, plus a varied persona reaction, no forced question.
    if points:
        if _negative_clause(p0 + p1):
            reaction = agent.choose([
                "それは少し大変ですわね。",
                "焦らずでいいと思いますわ。",
                "うまく付き合えるといいですわね。",
            ])
        elif any(k in (p0 + p1) for k in ("休む", "休憩", "寝る", "終わる", "やめる", "やめとく")):
            reaction = agent.choose([
                "それがいいと思いますわ。",
                "いい区切りだと思いますわ。",
                "ゆっくり休んでくださいな。",
            ])
        else:
            reaction = agent.choose([
                "ふふ、いいですわね。",
                "わたくしもそう思いますわ。",
                "それを聞いて、なんだか嬉しくなりました。",
                "いい時間の過ごし方ですわね。",
                "そういうの、いいと思いますわ。",
            ])
        if event.get("memory_cue"):
            # Leave room for the optional grounded memory suffix added by the agent.
            text = f"{_with_no_ne(p0)}。{reaction}"
        elif len(points) >= 2:
            text = agent.choose([
                f"{_with_no_ne(p0)}。{points[1]}。{reaction}",
                f"{_with_no_ne(p0)}。{reaction}{points[1]}。",
                f"{_with_no_ne(p0)}。{reaction}",
            ])
        else:
            text = f"{_with_no_ne(p0)}。{reaction}"
        return Draft("impression", text, ttl_sec=0, topic_key=topic_key, meta=meta)
    if hints:
        text = f"{hints[0]}。{agent.choose(['なるほど、そうなのですね。', 'ふふ、面白いですわね。', 'わたくしも、少しそう思っていました。'])}"
    else:
        text = agent.choose([
            "なるほど、そうなのですね。もう少し聞かせてくださいな。",
            "ふむ、そこは考えたことがありませんでしたわ。",
            "そうでしたか。教えてくれてありがとうございます。",
        ])
    return Draft("impression", text, ttl_sec=0, topic_key=topic_key, meta=meta)


def memory_reference_suffix(agent: Any, rec: Any) -> str:
    """A short grounded reference consistent with the record's provenance."""
    phrases = rec.ref_phrases or {}
    if rec.scope in phrases:
        raw = phrases[rec.scope]
    elif "proactive" in phrases:
        raw = phrases["proactive"]
    else:
        text = rec.text.rstrip("。")
        if rec.scope == "shared_session":
            raw = f"{text}ということもありましたわね。"
        elif rec.scope == "user_told":
            raw = f"前にあなたが話してくれたことですけれど、{text}そうですね。"
        elif rec.scope == "user_real_life":
            raw = f"あなたが話していた{text}ということもありましたわね。"
        elif rec.scope == "fictional_world":
            raw = f"作品の中では{text}ということもありましたわね。"
        else:
            raw = f"わたくしの推測ですけれど、{text}ということもありました。"
    return raw if raw.startswith("そういえば") else "そういえば、" + raw
