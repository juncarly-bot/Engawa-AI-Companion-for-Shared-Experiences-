"""Spontaneous deliberation candidates.

Each candidate bundles three output channels required by Engawa's shared-experience loop:
  * conversation candidate (hedged Japanese utterance; never states a guess as fact),
  * non-verbal reaction candidate (body/face reaction with intensity),
  * long-term memory candidate (what may be worth retaining, with provenance and importance).

Candidate kinds:
  earlier_prediction_wrong / statement_action_contradiction / possible_concealment /
  related_to_previous_event / cannot_judge_yet

All candidates are generated strictly from events visible at ``now_ms`` and carry
``spoiler_safe`` validation metadata.
"""
from __future__ import annotations

from dataclasses import dataclass, field
from typing import Any

from .belief import INF
from .schema import EpistemicStatus
from .text import canonical_value, normalize, similarity, tokens

NONVERBAL_BY_TYPE = {
    "earlier_prediction_wrong": "thoughtful_pause",
    "statement_action_contradiction": "head_tilt",
    "possible_concealment": "curious_gaze",
    "related_to_previous_event": "quiet_nod",
    "cannot_judge_yet": "thinking_pause",
}


@dataclass
class DeliberationCandidate:
    candidate_id: str
    type: str
    created_ms: int
    subject: str
    summary: str
    confidence: float
    status: str                       # "hypothesis" | "confirmed_error" | "open"
    evidence_ids: list[str]
    conversation: dict[str, Any]
    nonverbal: dict[str, Any]
    memory: dict[str, Any]
    spoiler_safe: bool = True
    requires_confirmation: bool = True
    priority: float = 0.5
    target_key: str = ""
    attributes: dict[str, Any] = field(default_factory=dict)

    def to_dict(self) -> dict[str, Any]:
        return {
            "candidate_id": self.candidate_id, "type": self.type, "created_ms": self.created_ms,
            "subject": self.subject, "summary": self.summary, "confidence": round(self.confidence, 5),
            "status": self.status, "evidence_ids": list(self.evidence_ids),
            "conversation": dict(self.conversation), "nonverbal": dict(self.nonverbal),
            "memory": dict(self.memory), "spoiler_safe": self.spoiler_safe,
            "requires_confirmation": self.requires_confirmation, "priority": round(self.priority, 5),
            "target_key": self.target_key, "attributes": dict(self.attributes),
        }


def _claim_speaker(attrs: dict[str, Any]) -> str:
    for k in ("speaker", "claimant", "person", "predictor", "actor"):
        v = attrs.get(k)
        if isinstance(v, str) and v.strip():
            return canonical_value(v)
    return ""


class DeliberationEngine:
    def __init__(self, *, structured_related: bool = True, error_memory: bool = True, related_window_ms: int = 600_000,
                 max_candidates: int = 12) -> None:
        self.structured_related = structured_related
        self.error_memory = error_memory
        self.related_window_ms = related_window_ms
        self.max_candidates = max_candidates

    def generate(
        self, now: int, cap: int, *, beliefs: Any, ledger: Any, foresight: Any, causal: Any, graph: Any,
        events: dict[str, Any], source_tracker: Any = None,
    ) -> list[DeliberationCandidate]:
        cands: list[DeliberationCandidate] = []
        visible_events = [e for e in events.values() if e.available_time <= now and e.media_ms <= cap
                          and e.state not in ("retracted", "misrecognition")]
        visible_ids = {e.event_id for e in visible_events}
        ev_by_id = {e.event_id: e for e in visible_events}
        retracted_ids = beliefs.retracted_ids_at(now) if hasattr(beliefs, "retracted_ids_at") else set(getattr(beliefs, "retracted_ids", set()))

        def add(ctype: str, subject: str, summary: str, confidence: float, status: str, evidence_ids: list[str],
                conversation_text: str, memory_summary: str, memory_kind: str, importance: int,
                *, hedge: bool = True, requires_confirmation: bool = True, priority: float = 0.5,
                target_key: str = "", attributes: dict[str, Any] | None = None, tone: str = "gentle",
                intensity: float = 0.5, nonverbal_type: str | None = None) -> None:
            evidence_ids = [e for e in dict.fromkeys(evidence_ids) if e in visible_ids]
            if not evidence_ids:
                return
            if any(e in retracted_ids for e in evidence_ids):
                return
            idx = len(cands) + 1
            nv = nonverbal_type or NONVERBAL_BY_TYPE.get(ctype, "quiet_nod")
            mem_kind = memory_kind
            mem_summary = memory_summary + ("（未確認の推測）" if hedge else "")
            cands.append(DeliberationCandidate(
                candidate_id=f"delib-{ctype}-{now}-{idx}", type=ctype, created_ms=now, subject=subject,
                summary=summary, confidence=max(0.0, min(1.0, confidence)), status=status, evidence_ids=evidence_ids,
                conversation={"text": conversation_text, "hedge": hedge, "tone": tone,
                              "must_not_assert_as_fact": hedge},
                nonverbal={"type": nv, "intensity": round(max(0.1, min(1.0, intensity)), 3),
                           "duration_ms_hint": 600 if nv in ("head_tilt", "curious_gaze") else 450,
                           "trigger": ctype},
                memory={"summary": mem_summary, "importance": int(max(0, min(100, importance))), "kind": mem_kind,
                        "retention": "long_term_candidate", "hedge": hedge, "evidence_ids": evidence_ids,
                        "confidence": round(max(0.0, min(1.0, confidence)), 5), "spoiler_safe": True},
                spoiler_safe=True, requires_confirmation=requires_confirmation, priority=priority,
                target_key=target_key or f"{ctype}|{subject}", attributes=attributes or {},
            ))

        # ---- 1) earlier prediction was wrong (error memory) ------------------
        if self.error_memory:
            for mem in ledger.recent_errors(now, limit=4):
                if mem["correct_direction"]:
                    continue
                pid = mem.get("prediction_id", "")
                prop = mem.get("proposition", "")
                who = mem.get("predictor", "誰か")
                prob = float(mem.get("probability", 0.5))
                actual_txt = "起きた" if mem.get("actual", 0.0) >= 0.5 else "起きなかった"
                res_ev = mem.get("resolution_event_id") or ""
                evid = [pid] + ([res_ev] if res_ev in visible_ids else [])
                if pid not in visible_ids:
                    # prediction event may be stored in ledger order; check visibility via available time
                    continue
                add(
                    "earlier_prediction_wrong", prop,
                    f"以前の予想『{prop}』は外れた（予測確率 {prob:.2f}、実際は{actual_txt}）",
                    confidence=1.0, status="confirmed_error", evidence_ids=evid,
                    conversation_text=f"さっきの『{prop}』の予想、外れちゃったね。{actual_txt}ってことみたい。次の予想は少し慎重にしよう。",
                    memory_summary=f"予想の誤り: 『{prop}』（{who}、確率{prob:.2f}、結果: {actual_txt}）",
                    memory_kind="prediction_error", importance=65, hedge=False, requires_confirmation=False,
                    priority=0.85, target_key=f"prediction_error|{pid}", tone="reflective", intensity=0.45,
                    attributes={"prediction_id": pid, "predicted_probability": prob, "actual": mem.get("actual")},
                )

        # ---- 2/3) statement-action contradiction and possible concealment -----
        current_cache: dict[str, Any] = {}
        claim_events = [e for e in visible_events if e.event_type in ("statement", "claim") and (e.attrs or {}).get("topic") is not None and (e.attrs or {}).get("value") is not None]
        # retraction of own earlier claim -> concealment cue
        for e in visible_events:
            if e.event_type != "retraction":
                continue
            target_id = e.retracts_event_id
            target = ev_by_id.get(target_id or "")
            speaker = _claim_speaker(e.attrs or {})
            if target is not None and target.event_type in ("statement", "claim"):
                speaker = speaker or _claim_speaker(target.attrs or {})
                topic = canonical_value((target.attrs or {}).get("topic", ""))
                claimed = canonical_value((target.attrs or {}).get("value", ""))
                cur = self._current_topic(beliefs, topic, now, cap, current_cache)
                cur_val = cur.value if cur and cur.value is not None else "（別の内容）"
                add(
                    "possible_concealment", f"{speaker}:{topic}",
                    f"{speaker}は『{topic}』について以前『{claimed}』と述べたが、後に撤回した。現在の観測は『{cur_val}』。",
                    confidence=0.62, status="hypothesis", evidence_ids=[target.event_id, e.event_id] + ([cur.evidence_ids[0]] if cur and cur.evidence_ids else []),
                    conversation_text=f"{speaker}は{topic}について前は「{claimed}」と言っていたけど、今は話を戻したね。何か事情があるのかな？",
                    memory_summary=f"{speaker}が{topic}に関する発言（『{claimed}』）を撤回。現在は『{cur_val}』。隠している可能性あり（未確認）。",
                    memory_kind="hypothesis_concealment", importance=62, priority=0.7,
                    target_key=f"conceal_retract|{speaker}|{topic}", tone="curious", intensity=0.5,
                    attributes={"speaker": speaker, "topic": topic, "claimed": claimed, "current": cur_val},
                )
        # claims contradicted by current trusted belief
        for e in claim_events:
            a = e.attrs or {}
            speaker = _claim_speaker(a)
            if not speaker:
                continue
            topic = canonical_value(a.get("topic", ""))
            claimed = canonical_value(a.get("value", ""))
            cur = self._current_topic(beliefs, topic, now, cap, current_cache)
            if cur is None or cur.value is None or normalize(cur.value) == normalize(claimed):
                continue
            if cur.confidence < 0.70 or cur.status not in (EpistemicStatus.OBSERVED, EpistemicStatus.CONFIRMED_FACT, EpistemicStatus.INFERRED):
                continue
            cur_t = cur.transition_time if cur.transition_time is not None else 0
            if cur_t <= e.media_ms:
                # the claim is not earlier than the state it contradicts; skip
                if not any((graph.nodes.get(eid) and graph.nodes[eid].event_time > e.media_ms) for eid in cur.evidence_ids):
                    continue
            support_ids = [eid for eid in (cur.independent_evidence_ids or cur.evidence_ids)
                           if graph.nodes.get(eid) and graph.nodes[eid].event_time >= e.media_ms]
            if not support_ids:
                continue
            support_ids = support_ids[:3]
            # direct action by the speaker reveals the opposite -> statement-action contradiction
            action_evidence = [eid for eid in support_ids if ev_by_id.get(eid) is not None and ev_by_id[eid].event_type == "action"
                               and _claim_speaker(ev_by_id[eid].attrs or {}) in ("", "unknown", speaker)]
            posterior_claimed = cur.posterior.get(claimed, 0.0) if claimed in cur.posterior else 0.0
            evid = [e.event_id] + support_ids
            if action_evidence:
                add(
                    "statement_action_contradiction", f"{speaker}:{topic}",
                    f"{speaker}は以前『{topic}は{claimed}』と述べたが、後の行動は『{cur.value}』を示している。",
                    confidence=min(0.95, cur.confidence), status="hypothesis", evidence_ids=evid,
                    conversation_text=f"{speaker}は前は{topic}は{claimed}と言っていたけど、今の行動を見ると{cur.value}みたいだね。発言と行動が少し食い違っているかも？",
                    memory_summary=f"発言と行動の矛盾: {speaker}は『{topic}は{claimed}』と発言後、『{cur.value}』を示す行動。",
                    memory_kind="contradiction_observation", importance=70, priority=0.9,
                    target_key=f"stmt_action|{speaker}|{topic}|{claimed}|{cur.value}", tone="thoughtful", intensity=0.6,
                    attributes={"speaker": speaker, "topic": topic, "claimed": claimed, "current": cur.value,
                                "claim_event_id": e.event_id, "support_event_ids": support_ids},
                )
            else:
                # Independent evidence contradicts the person's claim -> concealment hypothesis.
                add(
                    "possible_concealment", f"{speaker}:{topic}",
                    f"{speaker}は『{topic}は{claimed}』と述べたが、独立した観測は『{cur.value}』を示している（主張の事後確率 {posterior_claimed:.2f}）。",
                    confidence=max(0.35, min(0.85, cur.confidence * (1.0 - posterior_claimed))), status="hypothesis",
                    evidence_ids=evid,
                    conversation_text=f"{speaker}は{topic}について「{claimed}」と言っていたけど、別の観測では{cur.value}みたい。何か隠しているのかな？",
                    memory_summary=f"{speaker}の『{topic}は{claimed}』という主張は独立観測（{cur.value}）と矛盾。隠している可能性（未確認）。",
                    memory_kind="hypothesis_concealment", importance=58, priority=0.65,
                    target_key=f"conceal|{speaker}|{topic}|{claimed}|{cur.value}", tone="curious", intensity=0.5,
                    attributes={"speaker": speaker, "topic": topic, "claimed": claimed, "current": cur.value,
                                "claim_event_id": e.event_id, "posterior_claimed": round(posterior_claimed, 4)},
                )

        # ---- 4) related to previous event / open hint -------------------------
        if self.structured_related:
            open_hints = foresight.open_questions(now, "hint")
            recent_events = [e for e in visible_events if e.event_type in ("action", "dialogue", "observation", "confirmation", "statement", "claim", "location", "possession")
                             and now - e.available_time <= self.related_window_ms and e.media_ms <= cap]
            recent_events.sort(key=lambda e: (e.available_time, e.event_id))
            for q in open_hints:
                if q.available_ms > now:
                    continue
                qe = ev_by_id.get(q.opened_event_id)
                if qe is None:
                    continue
                q_tokens = set(tokens(q.text))
                q_entities = set(q.entity_ids) | ({qe.entity_ids[0]} if qe.entity_ids else set())
                best = None
                for e in recent_events:
                    if e.event_id == q.opened_event_id or e.media_ms <= qe.media_ms:
                        continue
                    e_tokens = set(tokens(e.text))
                    ov = len(q_tokens & e_tokens) / max(1, len(q_tokens))
                    sim = similarity(q.text, e.text)
                    a = e.attrs or {}
                    e_ent = set(e.entity_ids) | {canonical_value(a[k]) for k in ("person", "place", "object", "hint") if a.get(k)}
                    ent_ov = len(q_entities & e_ent) / max(1, len(q_entities)) if q_entities else 0.0
                    # entity+token association: require more than a single generic shared token
                    score = 0.45 * sim + 0.35 * ov + 0.20 * ent_ov
                    related_explicit = e.event_id in (q.related_event_ids or []) or bool((a.get("related_to") or ""))
                    if not related_explicit and (sim < 0.16 or (ov < 0.25 and ent_ov < 0.5)):
                        continue
                    if best is None or score > best[0]:
                        best = (score, e)
                if best is not None:
                    score, e = best
                    add(
                        "related_to_previous_event", f"{q.text}->{e.event_id}",
                        f"以前の伏線『{q.text}』と今回の出来事『{e.text[:60]}』が関連していそう（関連スコア {score:.2f}）。",
                        confidence=max(0.3, min(0.8, score + 0.15)), status="hypothesis", evidence_ids=[q.opened_event_id, e.event_id],
                        conversation_text=f"さっきの『{q.text}』の話、今の『{e.text[:40]}』とどこか繋がっている気がするよ。",
                        memory_summary=f"関連候補: 伏線『{q.text}』と出来事『{e.text[:80]}』。未回収の伏線として追跡中。",
                        memory_kind="association", importance=55, priority=0.6,
                        target_key=f"related|{q.opened_event_id}|{e.event_id}", tone="curious", intensity=0.5,
                        attributes={"hint_question_id": q.question_id, "hint_event_id": q.opened_event_id, "new_event_id": e.event_id,
                                    "relation_score": round(score, 4)},
                    )
                break  # one related-to-previous candidate per call is enough

        # ---- 5) cannot judge yet ---------------------------------------------
        # (a) contested / unresolved belief variables with meaningful evidence
        unresolved_vars = []
        for var in beliefs.active_variables(now, cap):
            kind = var.partition(":")[0]
            if kind not in ("topic", "location", "possession", "emotion", "relation", "member_of"):
                continue
            res = beliefs.current(var, now, cap)
            if not res.evidence_ids:
                continue
            if res.status == EpistemicStatus.UNRESOLVED and len(res.evidence_ids) >= 2 and max(res.posterior.values() or [0]) >= 0.2:
                unresolved_vars.append((var, res))
            elif res.contested and res.value is not None and (res.confidence - (res.hypotheses[1][1] if len(res.hypotheses) > 1 else 0.0)) < 0.25:
                unresolved_vars.append((var, res))
        unsettled_causal = []
        if causal is not None:
            cev = causal.evaluate(now, cap, retracted_ids)
            for ce in cev["edges"]:
                if ce["status"] == "candidate" and ce["posterior"] >= 0.3:
                    unsettled_causal.append(ce)
            unsettled_causal.sort(key=lambda x: -x["posterior"])
        for var, res in unresolved_vars[:3]:
            kind, subject = var.partition(":")[0], var.partition(":")[2]
            hyps = " / ".join(f"{k}({v:.2f})" for k, v in res.hypotheses[:3] if k != "__unknown__")
            label = {"topic": "話題", "location": "居場所", "possession": "持ち物", "emotion": "気分", "relation": "関係", "member_of": "所属"}.get(kind, kind)
            add(
                "cannot_judge_yet", var,
                f"{label}『{subject}』は証拠が割れている（{hyps or '不明'}）。現段階では判断できない。",
                confidence=0.5, status="open", evidence_ids=res.independent_evidence_ids or res.evidence_ids,
                conversation_text=f"{label}『{subject}』のこと、今のところ情報が割れていて判断できないみたい。もう少し様子を見よう。",
                memory_summary=f"保留中の問い: {label}『{subject}』（候補: {hyps or '不明'}）。証拠が揃うまで断定しない。",
                memory_kind="open_question", importance=50, hedge=True, requires_confirmation=False, priority=0.55,
                target_key=f"cannot_judge|{var}", tone="calm", intensity=0.4,
                attributes={"variable": var, "hypotheses": [[k, round(v, 4)] for k, v in res.hypotheses[:4]]},
            )
        for ce in unsettled_causal[:1]:
            add(
                "cannot_judge_yet", f"{ce['cause_label']}->{ce['effect_label']}",
                f"『{ce['cause_label']}』が『{ce['effect_label']}』の原因かは現段階では判断できない（因果の候補、確率 {ce['posterior']:.2f}）。",
                confidence=0.5, status="open", evidence_ids=ce["evidence_ids"],
                conversation_text=f"『{ce['cause_label']}』が『{ce['effect_label']}』の原因かどうかは、まだ判断できないね。時間的前後はあるけど、それだけでは原因とは言えないから。",
                memory_summary=f"因果保留: 『{ce['cause_label']}』→『{ce['effect_label']}』（事後確率 {ce['posterior']:.2f}、候補）。",
                memory_kind="open_question", importance=55, hedge=True, requires_confirmation=False, priority=0.6,
                target_key=f"cannot_judge_causal|{ce['candidate_id']}", tone="calm", intensity=0.4,
                attributes={"candidate_id": ce["candidate_id"], "posterior": ce["posterior"]},
            )
        # (c) open hint / issue without resolution yet (only when there is at least one clue already)
        for q in foresight.open_questions(now, "hint")[:1]:
            if now >= q.available_ms:
                add(
                    "cannot_judge_yet", q.text,
                    f"伏線『{q.text}』はまだ回収されていない。現段階では正体・結末を判断できない。",
                    confidence=0.5, status="open", evidence_ids=[q.opened_event_id],
                    conversation_text=f"『{q.text}』が何を意味するのかは、まだ判断できないね。覚えておいて、後で答え合わせしよう。",
                    memory_summary=f"未回収の伏線: 『{q.text}』（{q.opened_ms} に観測）。回収まで保留。",
                    memory_kind="open_question", importance=52, hedge=True, requires_confirmation=False, priority=0.5,
                    target_key=f"cannot_judge_hint|{q.question_id}", tone="calm", intensity=0.4,
                    attributes={"question_id": q.question_id, "kind": "hint"},
                )

        # Deduplicate by (type, target_key) and rank by priority.
        dedup: dict[tuple[str, str], DeliberationCandidate] = {}
        for c in cands:
            k = (c.type, c.target_key)
            if k not in dedup or c.priority > dedup[k].priority:
                dedup[k] = c
        ranked = sorted(dedup.values(), key=lambda c: (-c.priority, c.type, c.target_key))[: self.max_candidates]
        # final spoiler-safety validation: all evidence ids must be visible at now
        for c in ranked:
            c.spoiler_safe = all(e in visible_ids for e in c.evidence_ids) and c.created_ms <= now
        return [c for c in ranked if c.spoiler_safe]

    def _current_topic(self, beliefs: Any, topic: str, now: int, cap: int, cache: dict[str, Any]) -> Any:
        var = f"topic:{topic}"
        if var not in cache:
            cache[var] = beliefs.current(var, now, cap) if var in beliefs.items else None
        return cache[var]
