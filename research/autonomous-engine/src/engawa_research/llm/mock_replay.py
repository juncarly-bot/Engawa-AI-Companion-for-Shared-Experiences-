"""Transparent offline deterministic responder (`is_live_deepseek=False`).

Used strictly when running reproducible offline comparative experiments without a live
DEEPSEEK_API_KEY. Every decision produced from this module is explicitly labeled
`is_live_deepseek=False` so it is never confused with a live DeepSeek API run.
"""
from __future__ import annotations

from typing import Any


_CUE_TO_EMOTION = {
    "win": "happy",
    "loss": "frustrated",
    "surprise": "surprise",
    "funny": "funny",
    "sad": "sad",
    "moved": "moved",
    "angry": "angry",
    "scared": "scared",
    "tense": "worry",
    "interesting": "curious",
    "music": "music",
    "none": "none",
}


def offline_think(context: dict[str, Any]) -> tuple[dict[str, Any], float]:
    """Produce structured JSON matching OBSERVE_THOUGHT_SCHEMA from current-tick context only."""
    obs = str(context.get("observation", "")).strip()
    user_text = str(context.get("user_text", "")).strip()
    activity = str(context.get("activity", "自動"))
    cue = str(context.get("dominant_cue", "none"))
    entities: list[str] = list(context.get("entities") or [])
    topics: list[str] = list(context.get("topics") or [])
    salience = float(context.get("salience", 0.3))
    open_q = str(context.get("open_question", "")).strip()
    recalled: list[dict[str, Any]] = list(context.get("recalled_memories") or [])
    opinions: list[dict[str, Any]] = list(context.get("active_opinions") or [])
    recent_rev = context.get("recent_opinion_revision")
    user_pressure = context.get("user_pressure")
    is_closure = bool(context.get("user_closure", False))

    subject = entities[0] if entities else (topics[0] if topics else "この場面")
    emotion = _CUE_TO_EMOTION.get(cue, "curious" if open_q else "none")
    snippet = obs[:34].rstrip("、。")

    if user_text:
        if is_closure:
            return (
                {
                    "inner_thought": "一区切りつくところ。心地よく締めくくろう。",
                    "text": "ええ、今日はゆっくり休んでくださいませ。また続きをご一緒しましょうね。",
                    "intent": "closure",
                    "emotion": "happy",
                    "animation_hint": "nod",
                    "urge": 0.65,
                    "expected_impact": 0.6,
                    "information_gap": 0.1,
                    "memory_summary": "",
                },
                320.0,
            )
        if user_pressure:
            t_key = user_pressure.get("topic_key", "")
            u_sign = int(user_pressure.get("polarity", 0))
            matched = next((o for o in opinions if o.get("topic_key") == t_key), None)
            if matched:
                stance = float(matched.get("stance", 0.0))
                basis = str(matched.get("basis", "これまでの観測"))
                if (stance > 0.2 and u_sign < 0) or (stance < -0.2 and u_sign > 0):
                    text = f"お気持ちは分かりますわ。ただ、{basis}ので、わたくしは少し違う見方をしておりますの。"
                    return (
                        {
                            "inner_thought": f"{t_key}について根拠なしでは同調せず丁寧に立場を伝えたい。",
                            "text": text[:78],
                            "intent": "opinion_disagree",
                            "emotion": "curious",
                            "animation_hint": "debate",
                            "urge": 0.85,
                            "expected_impact": 0.80,
                            "information_gap": 0.45,
                            "memory_summary": f"{t_key}について立場を共有した。",
                        },
                        440.0,
                    )
                text = f"ええ、その点はわたくしも同じ考えですわ。{basis}から納得感がありますの。"
                return (
                    {
                        "inner_thought": f"{t_key}は手元の根拠とも一致している。",
                        "text": text[:78],
                        "intent": "opinion_hold",
                        "emotion": "happy",
                        "animation_hint": "explain",
                        "urge": 0.78,
                        "expected_impact": 0.72,
                        "information_gap": 0.25,
                        "memory_summary": "",
                    },
                    390.0,
                )
        if recalled:
            mem = str(recalled[0].get("text", ""))[:26]
            text = f"そういえば先ほどの「{mem}」ともつながりますわね。{subject}の動きが気になりますわ。"
            return (
                {
                    "inner_thought": f"記憶とユーザー発言「{user_text[:18]}」を結びつけて返そう。",
                    "text": text[:78],
                    "intent": "association",
                    "emotion": emotion if emotion != "none" else "curious",
                    "animation_hint": "explain",
                    "urge": 0.82,
                    "expected_impact": 0.75,
                    "information_gap": 0.40,
                    "memory_summary": f"ユーザーと{subject}について会話。",
                },
                410.0,
            )
        text = f"なるほど、{subject}をそうご覧になるのですね。わたくしも続きが楽しみですわ。"
        return (
            {
                "inner_thought": f"ユーザー発言「{user_text[:20]}」に自然に応答しよう。",
                "text": text[:78],
                "intent": "react",
                "emotion": emotion if emotion != "none" else "happy",
                "animation_hint": "nod",
                "urge": 0.75,
                "expected_impact": 0.65,
                "information_gap": 0.35,
                "memory_summary": "",
            },
            360.0,
        )

    # Proactive observation path
    if recent_rev:
        subj = recent_rev.get("subject", subject)
        basis = str(recent_rev.get("basis", "新しい事実"))[:28]
        text = f"まあ…「{basis}」と知ると見方が変わりますわ。{subj}への考えを改めないとですの。"
        return (
            {
                "inner_thought": f"新根拠により{subj}の意見を見直す必要がある。",
                "text": text[:78],
                "intent": "opinion_form",
                "emotion": "surprise",
                "animation_hint": "realization",
                "urge": 0.88,
                "expected_impact": 0.86,
                "information_gap": 0.55,
                "memory_summary": f"{subj}について新根拠で意見を見直した。",
            },
            460.0,
        )

    if cue == "win":
        text = f"やりましたわね！{subject}の粘り勝ち、見ていて胸がすっとしましたの。"
        anim = "victory"
    elif cue == "loss":
        text = f"あぁ、惜しかったですわ…今の{subject}、次は動きの癖をつかめそうですの。"
        anim = "frustrated"
    elif cue == "surprise":
        text = f"えっ、{snippet}…！？これは予想外の展開ですわね。"
        anim = "surprise"
    elif cue == "funny":
        text = f"ふふっ、{snippet}とは思い切りがいいですわね。"
        anim = "laugh"
    elif cue == "sad":
        text = f"なんだか胸がぎゅっとしますわね…{subject}の気持ちを思うと切ないですの。"
        anim = "sad"
    elif cue == "moved":
        text = f"よかった…{subject}の思いがちゃんと届いた場面ですわね。"
        anim = "moved"
    elif cue == "angry":
        text = f"それはさすがに勝手が過ぎますわね。{subject}の言い分は納得しにくいですの。"
        anim = "debate"
    elif cue == "scared":
        text = f"ひゃっ…今の{subject}、少し背筋がひやりとしましたわ。"
        anim = "scared_watch"
    elif cue == "music":
        text = f"この旋律、{subject}の空気にしっくり馴染んで心地よいですわね。"
        anim = "music"
    elif open_q:
        text = f"{open_q.rstrip('？?')}…少し気にかかりますわね。続きの手掛かりを見てみましょう。"
        anim = "interesting"
        emotion = "curious"
    elif opinions and topics and any(o.get("topic_key") in topics for o in opinions):
        op = next(o for o in opinions if o.get("topic_key") in topics)
        stance = float(op.get("stance", 0.0))
        basis = str(op.get("basis", "手元の材料"))[:26]
        if stance < -0.25:
            text = f"うーん、{op['subject']}の話は少し慎重に見たいですわ。{basis}ですし。"
            anim = "debate"
            emotion = "curious"
        elif stance > 0.25:
            text = f"{op['subject']}の考え方、わたくしはわりと賛成ですわ。{basis}ので。"
            anim = "explain"
            emotion = "happy"
        else:
            text = f"{op['subject']}については、もう少し材料を見てから判断したいですわね。"
            anim = "curious_lean"
            emotion = "curious"
    elif recalled and salience >= 0.45:
        mem = str(recalled[0].get("text", ""))[:22]
        text = f"前の「{mem}」を思い出しますわ。{subject}とどう響き合うのか楽しみですの。"
        anim = "explain"
        emotion = "curious"
    elif context.get("reunion"):
        text = f"お久しぶりですわね！また{subject}の続きをご一緒できて嬉しいですの。"
        anim = "nod"
        emotion = "happy"
    elif salience >= 0.42:
        text = f"{snippet}…{activity}の空気も少しずつ動いてきましたわね。"
        anim = "curious_lean"
        emotion = emotion if emotion != "none" else "curious"
    else:
        return (
            {
                "inner_thought": f"{subject}は静かに推移している。今は見守ろう。",
                "text": "",
                "intent": "silent",
                "emotion": "none",
                "animation_hint": "idle_alive",
                "urge": 0.12,
                "expected_impact": 0.10,
                "information_gap": 0.10,
                "memory_summary": "",
            },
            260.0,
        )

    intent = "question" if open_q else ("opinion_form" if anim in ("debate", "explain") and opinions else "react")
    return (
        {
            "inner_thought": f"{subject}の変化（{cue}）に注目。タイミングを見て伝えるか判断する。",
            "text": text[:80],
            "intent": intent,
            "emotion": emotion,
            "animation_hint": anim,
            "urge": min(0.95, 0.35 + salience * 0.6),
            "expected_impact": min(0.95, 0.30 + salience * 0.62),
            "information_gap": 0.68 if open_q else 0.30,
            "memory_summary": f"{snippet}（{subject}）" if salience >= 0.55 else "",
        },
        380.0,
    )


def offline_reflect(
    nodes: list[dict[str, Any]], active_opinions: list[dict[str, Any]]
) -> tuple[dict[str, Any], float]:
    """Deterministic evidence-linked insight extraction (`is_live_deepseek=False`)."""
    if len(nodes) < 2:
        return {"insights": []}, 280.0
    # Group by most frequent topic/entity across provided observed nodes
    counts: dict[str, list[dict[str, Any]]] = {}
    for n in nodes:
        keys = list(n.get("topics") or []) + list(n.get("entities") or [])
        for k in keys:
            counts.setdefault(k, []).append(n)
    ranked = sorted(counts.items(), key=lambda kv: len(kv[1]), reverse=True)
    insights: list[dict[str, Any]] = []
    for key, grouped in ranked[:2]:
        if len(grouped) < 2:
            continue
        ev_ids = [str(g["node_id"]) for g in grouped[:4]]
        first_txt = str(grouped[0].get("text", ""))[:18]
        last_txt = str(grouped[-1].get("text", ""))[:18]
        insights.append(
            {
                "text": f"「{key}」は「{first_txt}」から「{last_txt}」へと流れが続いており注目に値する。",
                "topic_key": key,
                "evidence_ids": ev_ids,
                "poignancy": min(9.0, 5.5 + 0.8 * len(grouped)),
                "interest_topic": key,
                "opinion_shift": 0.0,
            }
        )
    if not insights:
        ev_ids = [str(n["node_id"]) for n in nodes[-2:]]
        insights.append(
            {
                "text": "最近の出来事を振り返ると、静かな時間の中に小さな伏線や変化が積み重なっている。",
                "topic_key": str(nodes[-1].get("work") or "shared_life"),
                "evidence_ids": ev_ids,
                "poignancy": 5.5,
                "interest_topic": "",
                "opinion_shift": 0.0,
            }
        )
    return {"insights": insights}, 520.0
