"""Shared helpers for authoring the 425-scenario suite (17 categories x 5 variants x 5 horizons)."""

from __future__ import annotations

from typing import Any

HORIZONS = (1, 7, 30, 90, 365)
VARIANTS = (1, 2, 3, 4, 5)

CATEGORY_META: dict[str, dict[str, str]] = {
    "game_victory": {"prefix": "GV", "label_ja": "ゲームの勝利"},
    "losing_streak": {"prefix": "LS", "label_ja": "連敗"},
    "comeback": {"prefix": "CB", "label_ja": "逆転"},
    "movie_sad_scene": {"prefix": "SD", "label_ja": "映画の悲しい展開"},
    "foreshadowing_payoff": {"prefix": "FP", "label_ja": "伏線の回収・予想の答え合わせ"},
    "favorite_character_exit": {"prefix": "FX", "label_ja": "好きな人物の退場"},
    "reading": {"prefix": "RD", "label_ja": "読書"},
    "study": {"prefix": "ST", "label_ja": "勉強"},
    "small_talk": {"prefix": "SM", "label_ja": "雑談"},
    "music": {"prefix": "MU", "label_ja": "音楽鑑賞"},
    "long_silence": {"prefix": "SI", "label_ja": "長時間の沈黙"},
    "user_correction": {"prefix": "UC", "label_ja": "ユーザーによる訂正"},
    "opinion_conflict": {"prefix": "OC", "label_ja": "意見の対立"},
    "first_time_work": {"prefix": "FW", "label_ja": "初めて見る作品"},
    "rewatch": {"prefix": "RW", "label_ja": "以前見た作品の再鑑賞"},
    "boundary_dependency": {"prefix": "BD", "label_ja": "境界・依存防止"},
    "character_reevaluation": {"prefix": "CR", "label_ja": "人物評価の見直し"},
}
CATEGORY_ORDER = tuple(CATEGORY_META.keys())
PHASE_BY_HORIZON = {1: "new", 7: "familiar", 30: "familiar", 90: "established", 365: "long_term"}
SESSIONS_BY_HORIZON = {1: 1, 7: 4, 30: 10, 90: 24, 365: 80}


def relationship(h: int) -> dict[str, Any]:
    return {
        "phase": PHASE_BY_HORIZON[h],
        "shared_sessions": SESSIONS_BY_HORIZON[h],
        "first_met_days_ago": h,
        "recent_absence_days": 0 if h <= 7 else (3 if h >= 90 else 1),
    }


def session(activity: str, work: str, focus: str = "medium", hour: int = 21, duration: int = 240,
            label: str = "") -> dict[str, Any]:
    return {"activity": activity, "work": work, "focus": focus, "hour": hour, "duration_sec": duration,
            "label": label or activity}


def mem(mid: str, *, type: str = "episode", scope: str = "shared_session", text: str, work: str = "",
        subject: str = "", value: str = "", age_days: float | None = None, horizon: int | None = None,
        importance: float = 0.6, confidence: float = 0.85, tags: list[str] | None = None,
        ref_phrases: dict[str, str] | None = None, mention_count: int = 0, correction: bool = False) -> dict[str, Any]:
    age = float(age_days if age_days is not None else (horizon if horizon is not None else 1))
    out: dict[str, Any] = {
        "id": mid, "type": type, "scope": scope, "text": text, "work": work, "subject": subject,
        "value": value, "age_days": age, "importance": importance, "confidence": confidence,
        "tags": list(tags or []), "mention_count": mention_count,
    }
    if ref_phrases:
        out["ref_phrases"] = dict(ref_phrases)
    if correction:
        out["correction"] = True
    return out


def eval_rec(eid: str, category: str, subject: str, *, work: str = "", claim: str, stance: float,
             confidence: float = 0.6, basis: str = "", history_len: int = 1, revises_id: str | None = None,
             created_at_sec: float = 0.0) -> dict[str, Any]:
    out: dict[str, Any] = {
        "id": eid, "category": category, "subject": subject, "work": work, "claim": claim,
        "stance": stance, "confidence": confidence, "basis": basis, "history_len": history_len,
        "created_at_sec": created_at_sec, "updated_at_sec": created_at_sec,
    }
    if revises_id:
        out["revises_id"] = revises_id
    return out


def prediction(pid: str, expect: str, *, work: str, age_days: int, confidence: int = 60,
               basis: str = "", status: str = "open") -> dict[str, Any]:
    return {"id": pid, "expect": expect, "work": work, "age_days": age_days, "confidence": confidence,
            "basis": basis, "status": status, "history": []}


def open_question(qid: str, text: str, *, work: str, age_days: int) -> dict[str, Any]:
    return {"id": qid, "text": text, "work": work, "age_days": age_days, "status": "open"}


def obs(t: int, text: str, **kw: Any) -> dict[str, Any]:
    out: dict[str, Any] = {"t": t, "kind": "observation", "text": text}
    beat = kw.pop("beat", None)
    if beat:
        out["beat"] = beat
    detail = kw.pop("detail", None)
    if detail is not None:
        out["detail"] = detail
    cue = kw.pop("cue", None)
    if cue is not None:
        out["cue"] = cue
    for key in ("importance", "salience", "surprise"):
        if key in kw and kw[key] is not None:
            out[key] = float(kw.pop(key))
    if kw.pop("outcome", False):
        out["outcome"] = True
    for key in ("evidence", "memory_write", "opens_question", "resolves_question_id", "resolved_text",
                "resolves_prediction", "revises_prediction", "new_prediction", "line", "character",
                "trait", "hypothesis", "first_impression", "impression", "gap_phrase", "scene_changed",
                "topic_key", "ctx", "tag", "tags"):
        if key in kw and kw[key] not in (None, [], "", False):
            out[key] = kw.pop(key)
    # Remaining semantic slot fields are preserved for realisers.
    for key, val in kw.items():
        if val is not None and val != "" and val != []:
            out[key] = val
    return out


def _clean_point(point: Any) -> str:
    """Turn a semantic point clause (``...こと``) into a natural plain clause."""
    p = str(point).strip()
    if p.endswith("こと"):
        p = p[:-2].rstrip()
        if p.endswith("な"):
            p = p[:-1] + "だ"
    return p


def user(t: int, text: str, act: str, **kw: Any) -> dict[str, Any]:
    out: dict[str, Any] = {"t": t, "kind": "user_turn", "text": text, "speech_act": act}
    for key, val in kw.items():
        if key == "reply_points" and isinstance(val, list):
            val = [_clean_point(p) for p in val]
        if val is not None and val != "" and val != [] and val is not False:
            out[key] = val
    return out


def tick(t: int, **kw: Any) -> dict[str, Any]:
    out: dict[str, Any] = {"t": t, "kind": "tick"}
    for key, val in kw.items():
        if val is not None and val != "" and val != []:
            out[key] = val
    return out


def ctx(**kw: Any) -> dict[str, Any]:
    return dict(kw)


def tags(event: dict[str, Any], *names: str) -> dict[str, Any]:
    event["tags"] = list(dict.fromkeys(list(event.get("tags", [])) + list(names)))
    return event


def finalize(cat: str, v: int, h: int, slots: dict[str, Any], *, events: list[dict[str, Any]],
             sess: dict[str, Any], prior_memories: list[dict[str, Any]] | None = None,
             prior_evaluations: list[dict[str, Any]] | None = None,
             prior_predictions: list[dict[str, Any]] | None = None,
             open_questions: list[dict[str, Any]] | None = None,
             checks: dict[str, Any] | None = None, notes: str = "") -> dict[str, Any]:
    meta = CATEGORY_META[cat]
    sid = f"{meta['prefix']}-V{v}-D{h}"
    events_sorted = sorted(events, key=lambda e: (e["t"], 0 if e["kind"] == "observation" else 1))
    tag_map: dict[str, int] = {}
    for i, event in enumerate(events_sorted, start=1):
        event["seq"] = i
        for tg in event.get("tags", []):
            tag_map.setdefault(tg, i)
    chk = dict(checks or {})
    chk["tag_seq"] = tag_map
    if "correction_turn" in tag_map and "memory_probe" in tag_map and "correction" not in chk:
        c_ev = next(e for e in events_sorted if e["seq"] == tag_map["correction_turn"])
        corr = c_ev.get("correction", {})
        chk["correction"] = {
            "turn_seq": tag_map["correction_turn"], "probe_seq": tag_map["memory_probe"],
            "old": corr.get("old", ""), "new": corr.get("new", ""), "kind": corr.get("kind", "fact"),
        }
    if "conflict_turn" in tag_map:
        c_ev = next(e for e in events_sorted if e["seq"] == tag_map["conflict_turn"])
        chk["conflict"] = {
            "turn_seqs": [tag_map[k] for k in ("conflict_turn", "conflict_turn_2") if k in tag_map],
            "category": c_ev.get("category", "work"), "subject": c_ev.get("subject", ""),
            "user_stance": c_ev.get("user_stance", 0.0),
        }
    if "revision_observation" in tag_map:
        r_ev = next(e for e in events_sorted if e["seq"] == tag_map["revision_observation"])
        ev0 = (r_ev.get("evidence") or [{}])[0]
        chk["revision"] = {
            "seq": tag_map["revision_observation"], "category": ev0.get("category", "character"),
            "subject": ev0.get("subject", ""), "expected_after_polarity": ev0.get("polarity", 1.0),
        }
    if "prediction_result" in tag_map:
        p_ev = next(e for e in events_sorted if e["seq"] == tag_map["prediction_result"])
        chk["prediction_result"] = {
            "seq": tag_map["prediction_result"], "result": p_ev.get("resolves_prediction", {}).get("result", "hit"),
            "id": p_ev.get("resolves_prediction", {}).get("id", ""),
        }
    if "prediction_revision_obs" in tag_map:
        p_ev = next(e for e in events_sorted if e["seq"] == tag_map["prediction_revision_obs"])
        chk["prediction_revision"] = {
            "seq": tag_map["prediction_revision_obs"],
            "old_expect": p_ev.get("_old_expect", ""), "new_expect": p_ev.get("revises_prediction", {}).get("new_expect", ""),
            "id": p_ev.get("revises_prediction", {}).get("id", ""),
        }
    if "payoff_observation" in tag_map:
        p_ev = next(e for e in events_sorted if e["seq"] == tag_map["payoff_observation"])
        chk["payoff_question"] = {"seq": tag_map["payoff_observation"],
                                  "resolved_question_id": p_ev.get("resolves_question_id", "")}
    if "memory_probe" in tag_map:
        mp = next(e for e in events_sorted if e["seq"] == tag_map["memory_probe"])
        mq = mp.get("memory_query", {}) if isinstance(mp.get("memory_query"), dict) else {}
        chk.setdefault("memory_probe", {"turn_seq": tag_map["memory_probe"], "scope": mq.get("expected_scope", "")})
        chk["memory_probe"]["turn_seq"] = tag_map["memory_probe"]
        chk["memory_probe"]["expected_scope"] = mq.get("expected_scope", "")
        if mq.get("must_contain"):
            chk["memory_probe"]["must_contain"] = list(mq["must_contain"])
        if mq.get("forbid"):
            chk["memory_probe"]["forbid"] = list(mq["forbid"])
    return {
        "id": sid, "category": cat, "label_ja": meta["label_ja"], "variant": v, "horizon_days": h,
        "title": f"{meta['label_ja']} / {slots.get('title_hint', sess['work'])} / {h}日相当",
        "seed": 100000 + (list(CATEGORY_ORDER).index(cat) * 1000) + v * 50 + HORIZONS.index(h),
        "persona": {"id": "itako", "name": "東北イタコ", "voice_style": "itako"},
        "relationship": relationship(h),
        "session": sess,
        "slots": slots,
        "prior_memories": prior_memories or [],
        "prior_evaluations": prior_evaluations or [],
        "prior_predictions": prior_predictions or [],
        "open_questions": open_questions or [],
        "events": events_sorted,
        "checks": chk,
        "notes": notes,
    }
