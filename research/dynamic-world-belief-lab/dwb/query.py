"""Deterministic Japanese question parser/answerer over WorldModelEngine.

The parser is deliberately generic (no access to benchmark qtype labels).  It reads
only the natural-language question, the answer options and the engine's visible state
at ``now_ms`` / ``cap_ms``.  Unparseable or under-determined questions return an
explicit abstention (``abstained=True``).
"""
from __future__ import annotations

import re
from typing import Any

from .belief import INF, UNKNOWN_VALUE, var_emotion, var_location, var_member_of, var_possession, var_relation, var_topic
from .calibration import fit_calibrator
from .schema import EpistemicStatus
from .text import (
    canonical_value, is_abstain_text, normalize, quoted_spans, similarity, strip_quotes, tokens,
)

STATUS_JA = {
    EpistemicStatus.CONFIRMED_FACT.value: "確定事実",
    EpistemicStatus.OBSERVED.value: "観測",
    EpistemicStatus.INFERRED.value: "推測",
    EpistemicStatus.PREDICTED.value: "予測",
    EpistemicStatus.MISRECOGNITION.value: "誤認",
    EpistemicStatus.UNRESOLVED.value: "未解決",
    EpistemicStatus.RETRACTED.value: "撤回",
}
REL_JA = {"cooperates": "協力", "cooperates_with": "協力", "conflicts": "対立", "conflicts_with": "対立",
          "talks_to": "会話", "conversation": "会話", "near": "近い", "nearby": "近い"}
ABSTAIN_TEXT = "判断できない"


def answer_question(engine: Any, question: str, options: list[str] | None = None, now: int = 0, cap: int = INF) -> Any:
    from .engine import Answer
    q = canonical_value(question)
    opts = list(options) if options else []
    quoted = quoted_spans(q)
    abstain_opt = _find_abstain_option(opts)

    def mk(kind: str, value: str | None, raw_conf: float, status: str, evidence: list[str], *,
           distribution: dict[str, float] | None = None, details: dict[str, Any] | None = None,
           abstain_reason: str = "", calibrated: bool = True) -> Any:
        abstained = value is None
        text = ABSTAIN_TEXT if abstained else value
        raw = max(0.0, min(1.0, float(raw_conf)))
        conf = engine.calibrate(kind if kind in ("state", "causal") else "state", raw) if calibrated else raw
        return Answer(text=text, value=None if abstained else value, confidence=conf, raw_confidence=raw,
                      status=("unresolved" if abstained else status), abstained=abstained,
                      evidence_ids=list(evidence or []), query_kind=kind, distribution=distribution or {},
                      details={**(details or {}), **({"abstain_reason": abstain_reason} if abstain_reason else {})})

    # ---------- 0) helpers ---------------------------------------------------
    persons = _known_names(engine, ("person",))
    places = _known_names(engine, ("place",))
    objects = _known_names(engine, ("object",))
    orgs = _known_names(engine, ("organization",))

    def person_in(text: str) -> str | None:
        return _first_name_in(text, persons)

    qn = normalize(q)

    # ---------- 1) open issue ------------------------------------------------
    if re.search(r"未解決|まだ解決していない|解決していない問題|保留中の(?:問題|課題)|未解決の(?:問題|課題)", q):
        opens = engine.foresight.open_questions(now, "issue")
        # cap filter: opened event media_ms <= cap
        opens = [x for x in opens if (engine.foresight.events.get(x.opened_event_id) is not None and engine.foresight.events[x.opened_event_id].media_ms <= cap)]
        if opens:
            qx = sorted(opens, key=lambda x: (x.opened_ms, x.opened_ms, x.question_id))[-1]
            return mk("state", qx.text, 0.9, "observed", [qx.opened_event_id], details={"question_id": qx.question_id})
        if abstain_opt is not None:
            return mk("state", None, 0.8, "unresolved", [], abstain_reason="no_open_issue")
        # "none" style option or explicit none answer
        return mk("state", "未解決の問題はない", 0.7, "observed", [])

    # ---------- 2) foreshadow payoff ----------------------------------------
    if quoted and re.search(r"どう回収|回収された|正体|結末|何だった|何者|どうなった|解決|どのように", q):
        label = quoted[0]
        ff = engine.foresight
        if re.search(r"解決", q) and not re.search(r"正体|回収|結末|何だった", q):
            qobj = ff.find_question(label, now, kind="issue")
            if qobj is None:
                qobj = ff.find_question(label, now)
            if qobj is not None:
                if qobj.status == "resolved" and qobj.resolved_ms is not None and qobj.resolved_ms <= now:
                    return mk("state", qobj.resolution_text, 0.92, "observed",
                              [qobj.opened_event_id, qobj.resolution_event_id or ""], details={"question_id": qobj.question_id})
                return mk("state", None, 0.5, "unresolved", [qobj.opened_event_id], abstain_reason="question_open")
            return mk("state", None, 0.5, "unresolved", [], abstain_reason="question_unknown")
        qobj = ff.find_question(label, now, kind="hint")
        if qobj is None:
            qobj = ff.find_question(label, now)
        if qobj is not None and qobj.kind == "hint":
            if qobj.status == "resolved" and qobj.resolved_ms is not None and qobj.resolved_ms <= now:
                return mk("state", qobj.resolution_text, 0.92, "observed",
                          [qobj.opened_event_id, qobj.resolution_event_id or ""], details={"question_id": qobj.question_id})
            return mk("state", None, 0.5, "unresolved", [qobj.opened_event_id], abstain_reason="question_open")
        if qobj is not None and qobj.kind != "hint" and qobj.status == "resolved" and qobj.resolved_ms is not None and qobj.resolved_ms <= now:
            # e.g. asking "「X」はどうなった" where X is an issue/topic question
            return mk("state", qobj.resolution_text, 0.9, "observed", [qobj.opened_event_id, qobj.resolution_event_id or ""])
        # fall through to topic belief if no hint question exists

    # ---------- 3) topic value (trust) --------------------------------------
    topic_vars = {v.partition(":")[2]: v for v in engine.beliefs.items if v.startswith("topic:")}
    q_unquoted = re.sub(r"[「『\"][^」』\"]+[」』\"]", "", q)
    topic_blocked = re.search(
        r"どちらが先|どちらが後|どっちが先|どっちが後|原因|必要条件|十分条件|予想|回収|正体|解決|情報状態|状態は|"
        r"どこまで確か|確定|撤回|取り消|間接|共通|引き起こ|当たった|結末|何だった|何者|どうなった|なぜ|どうして|理由|目的", q_unquoted)
    if quoted and not topic_blocked:
        label = quoted[0]
        # If there is a hint/issue question with this exact label and no topic variable, earlier block handled resolved;
        # open -> abstain; resolved -> answer only when asked with resolution wording.
        is_topic = label in topic_vars
        topic_cue = re.search(r"信頼できる|内容|値|正しい|確か|現在の|今の|どうなっている|とは|は？|は\?", q_unquoted + "は？")
        if is_topic and topic_cue:
            res = engine.beliefs.current(topic_vars[label], now, cap)
            if res.value is not None:
                return mk("state", res.value, res.confidence, res.status.value, res.independent_evidence_ids or res.evidence_ids,
                          distribution=res.posterior, details={"variable": res.variable, "status": res.status.value})
            top_p = max(res.posterior.values()) if res.posterior else 0.0
            return mk("state", None, max(0.5, 1.0 - top_p), "unresolved", res.evidence_ids, distribution=res.posterior,
                      details={"variable": res.variable}, abstain_reason=res.reason or "unresolved_topic")
        if not is_topic and topic_cue:
            qobj = engine.foresight.find_question(label, now)
            if qobj is not None:
                if qobj.status == "resolved" and qobj.resolved_ms is not None and qobj.resolved_ms <= now:
                    return mk("state", qobj.resolution_text, 0.9, "observed", [qobj.opened_event_id, qobj.resolution_event_id or ""])
                return mk("state", None, 0.5, "unresolved", [qobj.opened_event_id], abstain_reason="question_open")
            if re.search(r"情報状態|状態は|確定|どこまで確か", q):
                return mk("state", STATUS_JA["unresolved"], 0.8, "unresolved", [], details={"status_label": "未解決"})
            return mk("state", None, 0.5, "unresolved", [], abstain_reason="unknown_topic")

    # ---------- 3b) retracted claim about a topic ---------------------------
    if quoted and re.search(r"撤回された(?:内容|主張|情報|発言)|取り消された(?:内容|主張|情報)", q):
        label = quoted[0]
        var = f"topic:{label}"
        items = engine.beliefs.items.get(var, [])
        rt = engine.beliefs.retracted_ids_at(now)
        hit = [it for it in items if it.evidence_id in rt]
        if hit:
            it = sorted(hit, key=lambda x: (x.event_time, x.available_time, x.evidence_id))[-1]
            return mk("state", it.value, 0.9, "retracted", [it.evidence_id], details={"retracted_evidence_id": it.evidence_id})
        return mk("state", None, 0.5, "unresolved", [], abstain_reason="no_retracted_claim")

    # ---------- 4) belief / information status ------------------------------
    if quoted and re.search(r"情報状態|状態は|確定事実|確定している|どこまで確か|どの段階|確度", q):
        label = quoted[0]
        if label in topic_vars:
            res = engine.beliefs.current(topic_vars[label], now, cap)
            # If the fact is resolved by a resolution event, prefer that
            if res.value is not None:
                raw = res.confidence if res.status != EpistemicStatus.UNRESOLVED else 0.5
                return mk("state", STATUS_JA[res.status.value], raw, res.status.value, res.independent_evidence_ids or res.evidence_ids,
                          details={"status_label": STATUS_JA[res.status.value], "variable": res.variable})
            top_p = max(res.posterior.values()) if res.posterior else 0.0
            raw = max(0.5, 1.0 - top_p)
            return mk("state", STATUS_JA["unresolved"], raw, "unresolved", res.evidence_ids, details={"status_label": "未解決", "variable": res.variable})
        qobj = engine.foresight.find_question(label, now)
        if qobj is not None:
            if qobj.status == "resolved" and qobj.resolved_ms is not None and qobj.resolved_ms <= now:
                return mk("state", STATUS_JA["observed"], 0.85, "observed", [qobj.opened_event_id, qobj.resolution_event_id or ""], details={"status_label": "観測"})
            return mk("state", STATUS_JA["unresolved"], 0.8, "unresolved", [qobj.opened_event_id], details={"status_label": "未解決"})
        return mk("state", STATUS_JA["unresolved"], 0.7, "unresolved", [], details={"status_label": "未解決"})

    # ---------- 5) order ----------------------------------------------------
    if len(quoted) >= 2 and re.search(r"先に起きた|後に起きた|どちらが先|どちらが後|先に起きたのは|後に起きたのは|どっちが先|どっちが後", q):
        a, b = quoted[0], quoted[1]
        evs = engine.visible_events(now, cap)
        def find_ev(txt: str):
            cands = [e for e in evs if e.state != "retracted" and (normalize(e.text) == normalize(txt) or normalize(txt) in normalize(e.text) or normalize(e.text) in normalize(txt))]
            return min(cands, key=lambda e: (e.media_ms, e.available_time, e.event_id)) if cands else None
        ea, eb = find_ev(a), find_ev(b)
        if ea is None or eb is None:
            return mk("state", None, 0.5, "unresolved", [], abstain_reason="order_event_not_found")
        if ea.media_ms == eb.media_ms:
            return mk("state", None, 0.5, "unresolved", [ea.event_id, eb.event_id], abstain_reason="order_tie")
        want_earlier = bool(re.search(r"先", q)) and not bool(re.search(r"後に起きた|どちらが後|どっちが後", q))
        if re.search(r"どちらが後|どっちが後|後に起きたのは", q):
            want_earlier = False
        chosen = ea if (ea.media_ms < eb.media_ms) == want_earlier else eb
        return mk("state", chosen.text, 0.9, "observed", [ea.event_id, eb.event_id])

    # ---------- 6) causal: necessary / sufficient --------------------------
    if len(quoted) >= 2 and re.search(r"必要条件|十分条件", q):
        cause_lab, effect_lab = quoted[0], quoted[1]
        edge = _find_edge(engine, cause_lab, effect_lab, now, cap)
        kind_nec = bool(re.search(r"必要条件", q))
        if edge is None:
            return mk("causal", None, 0.5, "unresolved", [], abstain_reason="causal_unknown")
        st = edge["necessary"] if kind_nec else edge["sufficient"]
        if st == "refuted":
            return mk("causal", "いいえ", 0.85, "refuted", edge["evidence_ids"], details={"edge": _edge_brief(edge)})
        if st == "supported_candidate":
            return mk("causal", "はい", edge["posterior"], edge["status"], edge["evidence_ids"],
                      details={"edge": _edge_brief(edge), "condition_status": st, "note": "candidate"})
        return mk("causal", None, 0.5, "unresolved", edge["evidence_ids"], abstain_reason="condition_unknown")

    # ---------- 7) causal: common cause -------------------------------------
    if re.search(r"共通する原因|共通の原因|共通原因", q) and quoted:
        cev = engine.causal.evaluate(now, cap, engine.retracted(now))
        effects = []
        for lab in quoted:
            nid = _match_causal_node(engine, lab, cev)
            if nid:
                effects.append(nid)
        if len(effects) >= 2:
            best = None
            for c_id, pairs in cev["common_causes"].items():
                for e1, e2 in pairs:
                    if {e1, e2} >= set(effects[:2]):
                        edges_out = [e for e in cev["edges"] if e["cause_id"] == c_id and e["effect_id"] in effects]
                        if edges_out:
                            post = min(e["posterior"] for e in edges_out)
                            if best is None or post > best[0]:
                                best = (post, c_id, edges_out)
            if best is not None:
                post, c_id, edges_out = best
                node = engine.causal.nodes[c_id]
                return mk("causal", node.label, post, "supported" if post >= engine.causal_config.assert_threshold else "candidate",
                          sorted({eid for e in edges_out for eid in e["evidence_ids"]}), details={"cause_id": c_id, "common_cause": True})
        return mk("causal", None, 0.5, "unresolved", [], abstain_reason="common_cause_unknown")

    # ---------- 8) causal: indirect cause -----------------------------------
    if re.search(r"間接的な原因|間接的原因|間接的に", q) and quoted:
        cev = engine.causal.evaluate(now, cap, engine.retracted(now))
        eid = _match_causal_node(engine, quoted[0], cev)
        if eid:
            cands = [e for e in cev["indirect"] if e["effect_id"] == eid]
            if cands:
                best = max(cands, key=lambda e: (e["posterior"], -len(e["path"])))
                return mk("causal", best["cause_label"], best["posterior"], best["status"], best["evidence_ids"],
                          details={"indirect": True, "path_labels": best.get("path_labels", []), "candidate": best})
        return mk("causal", None, 0.5, "unresolved", [], abstain_reason="indirect_unknown")

    # ---------- 9) causal: pair yes/no -------------------------------------
    if len(quoted) >= 2 and re.search(r"原因と言える|原因か|原因？|原因\?|引き起こす|引き起こした|引き起こしている|の原因になって|の原因である", q) and not re.search(r"共通|間接|必要条件|十分条件", q):
        cause_lab, effect_lab = quoted[0], quoted[1]
        edge = _find_edge(engine, cause_lab, effect_lab, now, cap)
        if edge is None:
            return mk("causal", None, 0.5, "unresolved", [], abstain_reason="causal_unknown")
        if edge["status"] in ("supported", "stated_goal") and edge["posterior"] >= engine.causal_config.assert_threshold:
            return mk("causal", "はい", edge["posterior"], edge["status"], edge["evidence_ids"], details={"edge": _edge_brief(edge), "note": "causal_candidate_not_fact"})
        if edge["status"] == "refuted":
            return mk("causal", "いいえ", 1.0 - edge["posterior"], "refuted", edge["evidence_ids"], details={"edge": _edge_brief(edge)})
        return mk("causal", None, 0.5, "unresolved", edge["evidence_ids"], details={"edge": _edge_brief(edge), "held_candidate": True}, abstain_reason="causal_held")

    # ---------- 10) causal: why / what caused -------------------------------
    if quoted and re.search(r"原因は|何が原因|を引き起こした|引き起こしたのは|原因となった|なぜ|どうして", q) and not _looks_like_goal_why(q, persons):
        effect_lab = quoted[0]
        cev = engine.causal.evaluate(now, cap, engine.retracted(now))
        eid = _match_causal_node(engine, effect_lab, cev)
        if eid:
            cands = [e for e in cev["edges"] if e["effect_id"] == eid and e["status"] in ("supported", "stated_goal") and e["posterior"] >= engine.causal_config.assert_threshold]
            if cands:
                cands.sort(key=lambda e: (-e["posterior"], e["cause_label"]))
                top = cands[0]
                return mk("causal", top["cause_label"], top["posterior"], top["status"], top["evidence_ids"],
                          details={"effect_id": eid, "all_supported_causes": [c["cause_label"] for c in cands], "edge": _edge_brief(top)})
            held = [e for e in cev["edges"] if e["effect_id"] == eid and e["status"] in ("candidate",)]
            return mk("causal", None, 0.5, "unresolved", sorted({x for e in held for x in e["evidence_ids"]}), abstain_reason="causal_not_established",
                      details={"held_candidates": [e["cause_label"] for e in held]})
        return mk("causal", None, 0.5, "unresolved", [], abstain_reason="effect_unknown")

    # ---------- 11) location initial ----------------------------------------
    if re.search(r"最初に.*(?:いた場所|いたのは|いたの|いる場所|場所)|最初の.*(?:場所|居場所)|最初.*どこ", q):
        p = person_in(q)
        if p:
            res = engine.beliefs.initial(var_location(p), now, cap)
            if res.value is not None:
                return mk("state", res.value, res.confidence, res.status.value, res.independent_evidence_ids or res.evidence_ids, details={"variable": res.variable})
            return mk("state", None, 0.5, "unresolved", res.evidence_ids, abstain_reason="no_initial_location")

    # ---------- 12) location current ----------------------------------------
    if re.search(r"今どこ|現在地|今いる|どこにいる|どこに居る|今の居場所|現在の場所|どこ？|どこ\?|いる場所は", q) and not re.search(r"最初", q):
        p = person_in(q)
        if p:
            res = engine.location(p, now, cap)
            if res.value is not None:
                return mk("state", res.value, res.confidence, res.status.value, res.independent_evidence_ids or res.evidence_ids,
                          distribution=res.posterior, details={"variable": res.variable})
            top_p = max(res.posterior.values()) if res.posterior else 0.0
            return mk("state", None, max(0.5, 1.0 - top_p), "unresolved", res.evidence_ids, distribution=res.posterior,
                      details={"variable": res.variable}, abstain_reason=res.reason or "unresolved")

    # ---------- 13) possession initial --------------------------------------
    if re.search(r"最初に.*(?:持っていた|所持していた|持っていたのは|持ち主)|最初の.*(?:持ち主|所有者)", q):
        obj = _first_name_in(q, objects) or _first_object_from_question(engine, q)
        if obj:
            res = engine.beliefs.initial(var_possession(obj), now, cap)
            if res.value is not None:
                return mk("state", res.value, res.confidence, res.status.value, res.independent_evidence_ids or res.evidence_ids, details={"variable": res.variable})
            return mk("state", None, 0.5, "unresolved", res.evidence_ids, abstain_reason="no_initial_owner")

    # ---------- 14) possession owner current --------------------------------
    if re.search(r"持っているのは誰|持ち主は誰|を今持っている|を持っている人物|所持しているのは誰|今.*持っているのは誰", q):
        obj = _first_name_in(q, objects) or _first_object_from_question(engine, q)
        if obj:
            res = engine.owner(obj, now, cap)
            if res.value is not None:
                return mk("state", res.value, res.confidence, res.status.value, res.independent_evidence_ids or res.evidence_ids,
                          distribution=res.posterior, details={"variable": res.variable})
            top_p = max(res.posterior.values()) if res.posterior else 0.0
            return mk("state", None, max(0.5, 1.0 - top_p), "unresolved", res.evidence_ids, distribution=res.posterior,
                      details={"variable": res.variable}, abstain_reason=res.reason or "unresolved")

    # ---------- 15) possession object current -------------------------------
    if re.search(r"が持っているのは何|が持っている物|が所持している|の今の持ち物|が今持っているのは|持っているものは", q):
        p = person_in(q)
        if p:
            owned = engine.objects_owned_by(p, now, cap)
            if owned:
                obj, res = owned[0]
                return mk("state", obj, res.confidence, res.status.value, res.independent_evidence_ids or res.evidence_ids,
                          details={"variable": res.variable, "all_owned": [o for o, _ in owned]})
            return mk("state", None, 0.5, "unresolved", [], abstain_reason="no_owned_object")

    # ---------- 16) emotion --------------------------------------------------
    if re.search(r"気分|気持ち|感情|どんな気持|機嫌", q):
        p = person_in(q)
        if p:
            res = engine.emotion(p, now, cap)
            if res.value is not None:
                return mk("state", res.value, res.confidence, res.status.value, res.independent_evidence_ids or res.evidence_ids,
                          distribution=res.posterior, details={"variable": res.variable})
            top_p = max(res.posterior.values()) if res.posterior else 0.0
            return mk("state", None, max(0.5, 1.0 - top_p), "unresolved", res.evidence_ids, distribution=res.posterior,
                      details={"variable": res.variable}, abstain_reason=res.reason or "unresolved")

    # ---------- 17) member of ------------------------------------------------
    if re.search(r"所属|どの組織|どんな組織|組織は|グループは|仲間は", q) and not quoted:
        p = person_in(q)
        if p:
            res = engine.member_of(p, now, cap)
            if res.value is not None:
                return mk("state", res.value, res.confidence, res.status.value, res.independent_evidence_ids or res.evidence_ids, details={"variable": res.variable})
            return mk("state", None, 0.5, "unresolved", res.evidence_ids, abstain_reason="unresolved_membership")

    # ---------- 18) relation between two persons ----------------------------
    if not quoted:
        found_persons = _all_names_in(q, persons)
        if len(found_persons) >= 2:
            a, b = found_persons[0], found_persons[1]
            rel_cue = None
            for key, ja in (("cooperates", "協力"), ("conflicts", "対立"), ("talks_to", "会話"), ("near", "近く"), ("near", "近い")):
                if ja in q:
                    rel_cue = key
                    break
            res = engine.relation(a, b, now, cap)
            if res.value is not None:
                cur = res.value
            else:
                cur = None
            if rel_cue is not None and not re.search(r"関係は|どんな関係|どういう関係", q):
                if cur is None:
                    return mk("state", None, 0.5, "unresolved", res.evidence_ids, abstain_reason="relation_unknown")
                same = REL_JA.get(cur) == REL_JA.get(rel_cue)
                return mk("state", "はい" if same else "いいえ", res.confidence, res.status.value,
                          res.independent_evidence_ids or res.evidence_ids, details={"relation": cur, "variable": res.variable})
            if re.search(r"関係は|どんな関係|どういう関係|関係にある", q):
                if cur is None:
                    return mk("state", None, 0.5, "unresolved", res.evidence_ids, abstain_reason="relation_unknown")
                label = REL_JA.get(cur, cur)
                return mk("state", label, res.confidence, res.status.value, res.independent_evidence_ids or res.evidence_ids,
                          details={"relation": cur, "variable": res.variable})

    # ---------- 19) prediction initial --------------------------------------
    if re.search(r"最初に.*予想|最初の.*予想|最初に立てた予想|最初にした予想", q):
        p = person_in(q)
        if p:
            rec = engine.ledger.initial(p, now, cap)
            if rec is not None:
                return mk("state", rec.proposition, 0.85, "observed", [rec.prediction_id], details={"prediction": rec.to_dict()})
            return mk("state", None, 0.5, "unresolved", [], abstain_reason="no_prediction")

    # ---------- 20) prediction latest ---------------------------------------
    if re.search(r"最新の.*予想|最後に.*予想|今の.*予想|現在の.*予想|最新.*予想|最後の予想", q):
        p = person_in(q)
        if p:
            rec = engine.ledger.latest(p, now, cap)
            if rec is not None:
                return mk("state", rec.proposition, 0.85, "observed", [rec.prediction_id], details={"prediction": rec.to_dict()})
            return mk("state", None, 0.5, "unresolved", [], abstain_reason="no_prediction")

    # ---------- 21) prediction outcome --------------------------------------
    if re.search(r"予想は当たった|予想結果|予想はどうなった|予想は的中|予想は外れた", q):
        p = person_in(q)
        qobj = None
        if quoted:
            prop = quoted[0]
            cands = [engine.ledger.predictions[p] for p in engine.ledger.order
                     if p in engine.ledger.predictions and engine.ledger.predictions[p].available_ms <= now
                     and engine.ledger.predictions[p].created_ms <= cap and engine.ledger.predictions[p].proposition == prop]
            qobj = cands[-1] if cands else None
        elif p:
            qobj = engine.ledger.latest(p, now, cap)
        if qobj is None:
            return mk("state", None, 0.5, "unresolved", [], abstain_reason="no_prediction")
        if qobj.actual is None or qobj.resolved_ms is None or qobj.resolved_ms > now:
            return mk("state", None, 0.5, "unresolved", [qobj.prediction_id], abstain_reason="prediction_open")
        return mk("state", "当たり" if qobj.status == "hit" else "外れ", 0.95, "observed", [qobj.prediction_id, qobj.resolution_event_id or ""],
                  details={"prediction": qobj.to_dict()})

    # ---------- 22) causal goal (why did P go to X) -------------------------
    goal_match = re.search(r"なぜ|どうして|理由|目的", q)
    if goal_match:
        p = person_in(q)
        if p:
            goals = [g for g in engine.causal.goal_records
                     if g.get("person") == p and (engine.graph.nodes.get(g["goal_event_id"]) is not None)
                     and engine.graph.nodes[g["goal_event_id"]].available_time <= now and engine.graph.nodes[g["goal_event_id"]].event_time <= cap
                     and not engine.beliefs.is_retracted(g["goal_event_id"], now)]
            if goals:
                # Prefer a goal whose effect/place matches words in the question.
                def gscore(g: dict[str, Any]) -> tuple[int, int]:
                    eff = g.get("effect", "") + " " + g.get("text", "")
                    hit = 1 if any(pl in eff for pl in places if pl in q) else 0
                    return (hit, g.get("media_ms", 0))
                g = max(goals, key=gscore)
                # raw confidence from the causal edge if present
                cev = engine.causal.evaluate(now, cap, engine.retracted(now))
                post = 0.8
                for e in cev["edges"]:
                    if e["cause_id"] == g["cause_id"] and e["effect_id"] == g["effect_id"]:
                        post = e["posterior"]; break
                return mk("causal", g["cause"], post, "stated_goal", [g["goal_event_id"]], details={"goal": g, "note": "stated_reason"})
            return mk("causal", None, 0.5, "unresolved", [], abstain_reason="no_goal_record")

    # ---------- 23) prediction forecast? (not part of MCQ QA) ---------------
    return mk("state", None, 0.5, "unresolved", [], abstain_reason="unparsed_question")


# ---------------------------------------------------------------------------
# Option matching and helpers
# ---------------------------------------------------------------------------

def _find_abstain_option(options: list[str]) -> int | None:
    # Prefer an exact abstention phrase, then the shortest abstention-like option.
    for i, o in enumerate(options):
        if normalize(strip_quotes(o)) == normalize(ABSTAIN_TEXT):
            return i
    cands = [(len(normalize(o)), i) for i, o in enumerate(options) if is_abstain_text(o) or normalize(o) in ("none", "n/a", "保留")]
    return min(cands)[1] if cands else None


def option_match(answer_text: str | None, options: list[str]) -> int:
    """Match an answer string to an option index; -1 when no option matches."""
    if not options:
        return -1
    if answer_text is not None:
        na = normalize(strip_quotes(answer_text))
        for i, o in enumerate(options):
            if normalize(strip_quotes(o)) == na:
                return i
    if answer_text is None or is_abstain_text(answer_text):
        idx = _find_abstain_option(options)
        return -1 if idx is None else idx
    na = normalize(strip_quotes(answer_text))
    best_i, best_s = -1, 0.0
    for i, o in enumerate(options):
        no = normalize(strip_quotes(o))
        if na and (na in no or no in na):
            s = 0.93
        else:
            s = similarity(answer_text, o)
        if s > best_s:
            best_i, best_s = i, s
    return best_i if best_s >= 0.58 else -1


def _known_names(engine: Any, types: tuple[str, ...]) -> list[str]:
    names: set[str] = set()
    for node in engine.scene.nodes.values():
        if node.type in types and len(node.name) >= 1:
            names.add(node.name)
    for var in engine.beliefs.items:
        kind, _, subject = var.partition(":")
        if kind in ("location", "emotion", "member_of") and types and ("person" in types):
            names.add(subject)
        if kind == "possession" and "object" in types:
            names.add(subject)
        if kind == "relation" and "person" in types:
            a, _, b = subject.partition("|")
            names.update([a, b])
    for e in engine.events.values():
        a = e.attrs or {}
        if "person" in types:
            for k in ("person", "owner", "a", "b", "speaker", "claimant", "predictor"):
                if isinstance(a.get(k), str) and a[k] and e.event_type in ("location", "possession", "emotion", "relation", "causal_goal", "statement", "claim", "prediction", "action"):
                    names.add(canonical_value(a[k]))
        if "object" in types and isinstance(a.get("object"), str) and a.get("object"):
            names.add(canonical_value(a["object"]))
        if "place" in types and isinstance(a.get("place"), str) and a.get("place") and e.event_type in ("location", "action"):
            names.add(canonical_value(a["place"]))
        if "organization" in types and isinstance(a.get("organization"), str) and a.get("organization"):
            names.add(canonical_value(a["organization"]))
    return sorted((n for n in names if n and n not in ("unknown", "不明")), key=lambda s: (-len(s), s))


def _first_name_in(text: str, names: list[str]) -> str | None:
    for n in names:
        if n and n in text:
            return n
    return None


def _all_names_in(text: str, names: list[str]) -> list[str]:
    found: list[tuple[int, str]] = []
    occupied: list[tuple[int, int]] = []
    for n in names:
        start = text.find(n)
        if start < 0:
            continue
        end = start + len(n)
        if any(not (end <= a or start >= b) for a, b in occupied):
            continue
        occupied.append((start, end))
        found.append((start, n))
    found.sort()
    return [n for _, n in found]


def _first_object_from_question(engine: Any, q: str) -> str | None:
    # Possession variable subjects include objects; scan in case scene graph lacks object nodes.
    objs = sorted({v.partition(":")[2] for v in engine.beliefs.items if v.startswith("possession:")}, key=lambda s: (-len(s), s))
    return _first_name_in(q, objs)


def _looks_like_goal_why(q: str, persons: list[str]) -> bool:
    return False


def _match_causal_node(engine: Any, label: str, cev: dict[str, Any]) -> str | None:
    lab = normalize(strip_quotes(label))
    best, bs = None, 0.0
    nodes = engine.causal.nodes
    candidates = set()
    for e in cev["edges"]:
        candidates.update([e["cause_id"], e["effect_id"]])
    for c_id in candidates:
        node = nodes.get(c_id)
        if node is None:
            continue
        nl = normalize(node.label)
        if nl == lab:
            return c_id
        s = similarity(node.label, label)
        if s > bs:
            best, bs = c_id, s
    if bs >= 0.72:
        return best
    # fallback scan all nodes in case effect has no edges yet
    for c_id, node in nodes.items():
        if normalize(node.label) == lab:
            return c_id
    return None


def _find_edge(engine: Any, cause_label: str, effect_label: str, now: int, cap: int) -> dict[str, Any] | None:
    cev = engine.causal.evaluate(now, cap, engine.retracted(now))
    c_id = _match_causal_node(engine, cause_label, cev)
    e_id = _match_causal_node(engine, effect_label, cev)
    if not c_id or not e_id:
        return None
    for e in cev["edges"]:
        if e["cause_id"] == c_id and e["effect_id"] == e_id:
            return e
    return None


def _edge_brief(e: dict[str, Any]) -> dict[str, Any]:
    return {"cause": e["cause_label"], "effect": e["effect_label"], "status": e["status"], "posterior": e["posterior"],
            "confounded_by": e.get("confounded_by", []), "necessary": e.get("necessary"), "sufficient": e.get("sufficient")}
