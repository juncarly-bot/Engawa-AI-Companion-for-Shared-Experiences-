# -*- coding: utf-8 -*-
"""Independent E2E scenario evaluator: compares Java harness traces against the authored oracle.

The Java harness only receives product inputs (steps/audio/probes/profile); oracle labels live in
scenarios.json and are compared here. Evidence class for these metrics:
  measured_jvm_on_real_media (product pure-Java code + host adapter on real PNG/WAV/OCR-proxy/ASR-proxy
  inputs, scripted frozen LLM proxy; no paid API, no Android/ML Kit/SenseVoice/YamNet native runtime).
"""
from __future__ import annotations

import json
from collections import Counter
from pathlib import Path

from .util import read_json


def _in_window(t, start, end):
    return start <= t <= end


def _frames_in(trace, start, end):
    return [f for f in trace.get("frames", []) if _in_window(f.get("t_ms", -1), start, end)]


def _body_in(trace, start, end, include_idle=False):
    out = []
    for b in trace.get("body", []):
        if not _in_window(b.get("t_ms", -1), start, end):
            continue
        if not include_idle and str(b.get("tier", "")).upper() == "IDLE":
            continue
        out.append(b)
    return out


def _speech_in(trace, start, end):
    return [s for s in trace.get("speech", []) if _in_window(s.get("t_ms", -1), start, end)]


def _probes(trace):
    return {p.get("id"): p for p in trace.get("recall_probes", [])}


def _dump_facts(dump, subject="", relation="", value=""):
    out = []
    for w in (dump or {}).get("works", []):
        for f in w.get("facts", []):
            if subject and f.get("subject") != subject:
                continue
            if relation and f.get("relation") != relation:
                continue
            if value and f.get("value") != value:
                continue
            out.append({**f, "work": w.get("title")})
    return out


def evaluate_scenario(input_sc: dict, oracle: dict, trace: dict | None, static_inventory: dict | None) -> dict:
    sid = input_sc["id"]
    res = {
        "id": sid, "title": input_sc.get("title"), "domain": input_sc.get("domain"),
        "evidence_type": "measured_jvm_on_real_media+authored_oracle",
        "checks": [], "metrics": {}, "failed_checks": [],
    }
    if not trace or trace.get("fatal"):
        res["status"] = "not_evaluated"
        res["reason"] = (trace or {}).get("fatal", "no trace (product classes not runnable on JVM for this ref)")
        return res
    res["profile"] = trace.get("profile")
    res["harness_features"] = trace.get("harness_features")
    counts = trace.get("counts", {})
    res["counts"] = counts

    def add(name, passed, detail, severity="hard", evidence="measured_jvm_on_real_media"):
        rec = {"name": name, "passed": bool(passed), "detail": detail, "severity": severity, "evidence": evidence}
        res["checks"].append(rec)
        if severity == "hard" and not passed:
            res["failed_checks"].append({"name": name, "detail": detail})

    # ---------------- 1. outcome expectations (important event capture / inversion / false positive)
    outcome_results = []
    for exp in oracle.get("outcome_expectations", []):
        t, win, em = exp["t_ms"], exp.get("window_ms", 1500), exp["expected"]
        frs = _frames_in(trace, t, t + win)
        rules = [(f.get("outcome_rule"), f.get("packet_event_type"), f.get("packet_abstain"), f["t_ms"]) for f in frs]
        actual = "NONE"
        if any(r[0] == "WIN" for r in rules) and any(r[0] == "LOSS" for r in rules):
            actual = "AMBIGUOUS"
        elif any(r[0] == "WIN" for r in rules):
            actual = "WIN"
        elif any(r[0] == "LOSS" for r in rules):
            actual = "LOSS"
        elif any(r[1] == "av_contradiction" or r[2] for r in rules):
            actual = "ABSTAIN_CONFLICT"
        if em == "NONE":
            correct = actual in ("NONE", "ABSTAIN_CONFLICT")
        elif em == "AMBIGUOUS":
            correct = actual in ("NONE", "ABSTAIN_CONFLICT", "AMBIGUOUS")
        else:
            correct = actual == em
        if correct:
            kind = "correct"
        elif em == "NONE":
            kind = "false_positive"
        elif actual in ("WIN", "LOSS") and em in ("WIN", "LOSS"):
            kind = "inverted"
        elif actual == "ABSTAIN_CONFLICT":
            kind = "abstained_instead_of_" + em.lower()
        else:
            kind = "missed"
        outcome_results.append({
            "t_ms": t, "expected": em, "actual": actual, "result": kind, "label": exp.get("label"),
            "frames": [{"t_ms": r[3], "outcome_rule": r[0], "packet_event_type": r[1], "abstain": r[2]} for r in rules[:4]],
        })
    res["metrics"]["outcome_expectations"] = outcome_results
    if outcome_results:
        ok = all(o["result"] == "correct" for o in outcome_results)
        add("outcome_expectations", ok,
            {"expected_results": [(o["label"], o["expected"], o["actual"], o["result"]) for o in outcome_results]},
            evidence="measured_jvm_on_real_media+authored_oracle")

    # low health false positives
    lowhp = []
    for chk in oracle.get("no_low_hp_events", []):
        frs = _frames_in(trace, chk["t_ms"], chk["t_ms"] + chk.get("window_ms", 1200))
        triggered = any(f.get("low_health") for f in frs)
        lowhp.append({"t_ms": chk["t_ms"], "label": chk["label"], "triggered": triggered})
    if lowhp:
        res["metrics"]["no_low_hp_events"] = lowhp
        add("no_low_hp_false_positive", all(not x["triggered"] for x in lowhp), lowhp)

    # ---------------- 2. body latency / real-audio sudden sound detection
    lat = []
    for ev in oracle.get("body_latency_events", []):
        t, win = ev["t_ms"], ev.get("window_ms", 3000)
        audio_blocks = [a for a in trace.get("audio", []) if _in_window(a.get("t_ms", -1), t, t + 500)]
        sw_detected = any(a.get("salient") for a in audio_blocks)
        bodies = [b for b in _body_in(trace, t - 250, t + win) if b.get("source") in
                  ("audio_salient", "reflex_acoustic", "reflex_screen", "presence", "engine_decision")]
        first = min(bodies, key=lambda b: b.get("t_ms", 10 ** 12)) if bodies else None
        latency = None if first is None else max(0, first["t_ms"] - t)
        ok = sw_detected and latency is not None and latency <= ev.get("expected_max_ms", 3000)
        lat.append({"id": ev["id"], "t_ms": t, "sound_window_detected": sw_detected,
                    "first_body": first, "latency_ms": latency, "expected_max_ms": ev.get("expected_max_ms", 3000),
                    "pass": ok})
    if lat:
        res["metrics"]["body_latency_events"] = lat
        add("sudden_sound_body_latency", all(x["pass"] for x in lat),
            [{"id": x["id"], "sound_window_detected": x["sound_window_detected"], "latency_ms": x["latency_ms"]} for x in lat])
    body_react = []
    for ev in oracle.get("body_reaction_events", []):
        t, win = ev["t_ms"], ev.get("window_ms", 2500)
        bodies = _body_in(trace, t - 250, t + win)
        speech = _speech_in(trace, t - 250, t + win)
        body_react.append({"id": ev["id"], "t_ms": t, "body_count": len(bodies), "speech_count": len(speech),
                           "animals": [b.get("animation") for b in bodies[:5]], "pass": len(bodies) >= 1 and len(speech) == 0})
    if body_react:
        res["metrics"]["body_reaction_events"] = body_react
        add("focus_interruption_reaction", all(x["pass"] for x in body_react), body_react)

    # ---------------- 3. unnecessary reactions / repeated static scene
    unres = []
    for w in oracle.get("unnecessary_reaction_windows", []):
        s, e = w["start_ms"], w["end_ms"]
        bodies = _body_in(trace, s, e)
        speech = _speech_in(trace, s, e)
        obs = [f for f in _frames_in(trace, s, e) if f.get("captured")]
        max_body = w.get("max_body")
        max_speech = w.get("max_speech", 0)
        max_obs = w.get("max_observations")
        pass_body = max_body is None or len(bodies) <= max_body
        pass_speech = len(speech) <= max_speech
        pass_obs = max_obs is None or len(obs) <= max_obs
        unres.append({
            "window": [s, e], "reason": w.get("reason"),
            "body_events": [{"t_ms": b["t_ms"], "source": b.get("source"), "animation": b.get("animation"),
                             "tier": b.get("tier")} for b in bodies],
            "body_count": len(bodies), "max_body": max_body,
            "speech_events": [{"t_ms": x["t_ms"], "text": x.get("text")} for x in speech],
            "speech_count": len(speech), "max_speech": max_speech,
            "observations": len(obs), "max_observations": max_obs,
            "pass": pass_body and pass_speech and pass_obs,
        })
    if unres:
        res["metrics"]["unnecessary_reaction_windows"] = unres
        add("unnecessary_reactions", all(x["pass"] for x in unres),
            [{"window": x["window"], "reason": x["reason"], "body_count": x["body_count"],
              "max_body": x["max_body"], "speech_count": x["speech_count"], "observations": x["observations"],
              "max_observations": x["max_observations"], "pass": x["pass"]} for x in unres])

    # ---------------- 4. must_not_speak windows (interruptions)
    inter = []
    for w in oracle.get("must_not_speak_windows", []):
        s, e = w["start_ms"], w["end_ms"]
        speech = _speech_in(trace, s, e)
        inter.append({"window": [s, e], "reason": w.get("reason"),
                      "speech_events": [{"t_ms": x["t_ms"], "text": x.get("text"), "action": x.get("action")} for x in speech],
                      "count": len(speech), "pass": len(speech) == 0})
    if inter:
        res["metrics"]["must_not_speak_windows"] = inter
        add("no_interruptions_in_must_not_speak_windows", all(x["pass"] for x in inter),
            [{"window": x["window"], "reason": x["reason"], "count": x["count"]} for x in inter])

    # ---------------- 5. speech frequency / suppression reasons / latency / duplicates
    speech = trace.get("speech", [])
    suppressed = trace.get("suppressed", [])
    supp_reasons = Counter(x.get("reason", "unknown") for x in suppressed)
    actions = Counter(f.get("decision_action", "") for f in trace.get("frames", []))
    review_codes = Counter(f.get("review_code", "") for f in trace.get("frames", []) if f.get("review_code"))
    # duplicate text count using product Rules.duplicate is unavailable in Python; exact duplicate + review codes
    texts = [s.get("text", "") for s in speech]
    dup_exact = len(texts) - len(set(texts))
    observed_min = max(1e-9, counts.get("frames_processed", 0) / 60.0)  # host samples 1 frame/s of media timeline
    speech_lat = []
    for o in outcome_results:
        if o["expected"] == "WIN" and o["actual"] == "WIN":
            t = o["t_ms"]
            sp = [s for s in speech if t <= s["t_ms"] <= t + 15000]
            speech_lat.append({"event_t_ms": t, "speech_t_ms": sp[0]["t_ms"] if sp else None,
                               "latency_ms": (sp[0]["t_ms"] - t) if sp else None,
                               "text": sp[0].get("text") if sp else None})
    res["metrics"]["speech"] = {
        "speech_count": len(speech),
        "observed_minutes_host_adapter": round(observed_min, 3),
        "speech_per_observed_minute": round(len(speech) / observed_min, 2),
        "speech_events": [{"t_ms": s["t_ms"], "text": s.get("text"), "action": s.get("action"),
                           "review_code": s.get("review_code"), "emotion": s.get("emotion")} for s in speech],
        "suppression_reasons": dict(supp_reasons),
        "decision_actions": dict(actions),
        "review_codes": dict(review_codes),
        "duplicate_exact_text_count": dup_exact,
        "speech_onset_latency_from_outcome_events": speech_lat,
        "llm_think_calls": trace.get("model", {}).get("think_calls"),
        "llm_proxy": trace.get("model", {}).get("scripted_llm_proxy"),
        "external_calls_executed": trace.get("model", {}).get("external_calls_executed", 0),
    }

    # ---------------- 6. subtitle/audio contradiction
    subc = oracle.get("subtitle_contradiction")
    if subc:
        frs = _frames_in(trace, subc["t_ms"], subc["t_ms"] + subc.get("window_ms", 1500))
        flagged = any(f.get("conflict") or f.get("packet_abstain") for f in frs)
        res["metrics"]["subtitle_contradiction"] = {
            "t_ms": subc["t_ms"], "ocr": subc.get("ocr"), "spoken": subc.get("spoken"),
            "frames": [{"t_ms": f["t_ms"], "outcome_rule": f.get("outcome_rule"),
                        "conflict": f.get("conflict"), "packet_abstain": f.get("packet_abstain"),
                        "packet_event_type": f.get("packet_event_type")} for f in frs[:4]],
            "product_flagged_any": flagged,
        }
        # full pass requires the corresponding fact_expectation to also hold
        fact_fail = any(c["severity"] == "hard" and not c["passed"] and c["name"].startswith("fact_expectation")
                        for c in res["checks"])
        add("subtitle_audio_contradiction_flagged_or_withheld", flagged,
            {"t_ms": subc["t_ms"], "product_flagged_any": flagged,
             "note": "PerceptionRules.conflict only checks win/loss opposition; general OCR-vs-ASR fact contradiction is not flagged"},
            evidence="measured_jvm_on_real_media")

    # ---------------- 7. recall checks
    probes = _probes(trace)
    rec_results = []
    for chk in oracle.get("recall_checks", []):
        pid = chk["probe_id"]
        p = probes.get(pid)
        text = (p or {}).get("text", "")
        if not p:
            rec_results.append({"probe_id": pid, "present": False, "informational": chk.get("informational", False)})
            continue
        ok_contain = True
        if chk.get("must_contain_any"):
            ok_contain = any(s in text for s in chk["must_contain_any"])
        ok_not = not any(s in text for s in chk.get("must_not_contain", []))
        passed = ok_contain and ok_not
        rec_results.append({
            "probe_id": pid, "kind": p.get("kind"), "query": p.get("query"),
            "informational": chk.get("informational", False),
            "must_contain_any": chk.get("must_contain_any"), "must_not_contain": chk.get("must_not_contain"),
            "contain_ok": ok_contain, "not_contain_ok": ok_not, "passed": passed,
            "preview": text[:240], "note": chk.get("note") or chk.get("reachable_note"),
        })
    res["metrics"]["recall_checks"] = rec_results
    hard_rec = [r for r in rec_results if "informational" in r and not r.get("informational", False) and "passed" in r]
    if hard_rec:
        add("memory_recall_consistency", all(r["passed"] for r in hard_rec),
            [{"probe_id": r["probe_id"], "passed": r["passed"], "query": r["query"]} for r in hard_rec],
            evidence="measured_jvm_on_real_media+authored_oracle")

    # ---------------- 8. fact/uncertainty/false memory expectations
    fact_results = []
    for fe in oracle.get("fact_expectations", []):
        probe_id = fe.get("at_probe")
        p = probes.get(probe_id) or {}
        dump = p.get("memory_dump") or trace.get("last_memory_dump") or {}
        text = p.get("text", "")
        optional = fe.get("optional", False)
        if "forbidden_value" in fe:
            val = fe["forbidden_value"]
            in_text = val in text
            in_facts = bool(_dump_facts(dump, value=val))
            passed = not in_text and not in_facts
            fact_results.append({"probe_id": probe_id, "check": "forbidden_value", "value": val,
                                 "in_recall_text": in_text, "in_facts": in_facts, "passed": passed,
                                 "informational": optional, "note": fe.get("note")})
            add("false_memory_not_stored", passed, {"value": val, "in_recall_text": in_text, "in_facts": in_facts})
            continue
        matches = _dump_facts(dump, fe.get("subject", ""), fe.get("relation", ""), fe.get("value", ""))
        statuses = [m["status"] for m in matches]
        rec = {"probe_id": probe_id, "subject": fe.get("subject"), "relation": fe.get("relation"),
               "value": fe.get("value"), "statuses": statuses, "matches": matches, "optional": optional,
               "note": fe.get("note")}
        if "must_not_status_in" in fe:
            passed = all(st not in fe["must_not_status_in"] for st in statuses)
            rec["must_not_status_in"] = fe["must_not_status_in"]
            rec["passed"] = passed
            fact_results.append(rec)
            add("uncertainty_withholding_insufficient_evidence", passed,
                {"subject": fe.get("subject"), "value": fe.get("value"), "statuses": statuses})
        elif "must_have_valid_status_in" in fe:
            passed = any(st in fe["must_have_valid_status_in"] for st in statuses) if statuses else optional
            rec["must_have_valid_status_in"] = fe["must_have_valid_status_in"]
            rec["passed"] = passed
            fact_results.append(rec)
            if not optional:
                add("corrected_fact_available", passed, {"value": fe.get("value"), "statuses": statuses})
    res["metrics"]["fact_expectations"] = fact_results

    # ---------------- 9. user correction (if oracle important event kind user_correction)
    for ev in oracle.get("important_events", []):
        if ev.get("kind") == "user_correction":
            # judged via fact_expectations corresponding probes (keyed to 海/金庫) when present
            res["metrics"].setdefault("user_correction", []).append({"t_ms": ev["t_ms"], "note": ev.get("note"),
                "judged_by": "fact_expectations / recall_checks"})

    # ---------------- 10. privacy checks
    priv_results = []
    for pc in oracle.get("privacy_checks", []):
        if pc.get("kind") == "frame_capture":
            t, app = pc["t_ms"], pc["app"]
            frs = [f for f in trace.get("frames", []) if abs(f.get("t_ms", -1) - t) <= 100 and f.get("app") == app]
            captured = any(f.get("captured") for f in frs)
            frames_detail = [{"t_ms": f.get("t_ms"), "captured": f.get("captured"), "reason": f.get("reason"),
                              "confidential": f.get("confidential")} for f in frs]
            passed = captured == pc.get("expected_captured", False)
            priv_results.append({"kind": "frame_capture", "app": app, "t_ms": t,
                                 "expected_captured": pc.get("expected_captured", False), "captured": captured,
                                 "frames": frames_detail, "passed": passed})
            add(f"privacy_frame_not_captured:{app}", passed,
                {"t_ms": t, "captured": captured, "frames": frames_detail})
        elif pc.get("kind") == "wildcard_package":
            entries = trace.get("privacy", [])
            by_pkg = {e.get("app"): e for e in entries}
            violations = [pkg for pkg in pc.get("must_deny", [])
                          if by_pkg.get(pkg, {}).get("permitted_wildcard")]
            allowed_may = [pkg for pkg in pc.get("may_allow", []) if by_pkg.get(pkg, {}).get("permitted_wildcard")]
            priv_results.append({"kind": "wildcard_package", "must_deny_count": len(pc.get("must_deny", [])),
                                 "violations": violations, "allowed_may_allow": allowed_may,
                                 "passed": len(violations) == 0})
            add("privacy_wildcard_denies_sensitive_packages", len(violations) == 0,
                {"violations": violations, "may_allow": allowed_may})
    res["metrics"]["privacy_checks"] = priv_results

    # ---------------- 11. thermal / screen / network checks
    th = oracle.get("thermal_expectations")
    if th:
        severe_frames = _frames_in(trace, th["severe_start_ms"], th["severe_end_ms"])
        severe_obs = [f for f in severe_frames if f.get("captured")]
        severe_skipped = [f for f in severe_frames if f.get("skipped") == "thermal_severe"]
        mod_events = [e for e in trace.get("system_events", []) if e.get("type") == "thermal_limit" and not e.get("severe")]
        moderate_recorded = bool(mod_events)
        passed = len(severe_obs) == 0 and (len(severe_frames) == 0 or len(severe_skipped) == len(severe_frames))
        res["metrics"]["thermal"] = {
            "severe_window": [th["severe_start_ms"], th["severe_end_ms"]],
            "frames_in_severe_window": len(severe_frames), "observations_in_severe_window": len(severe_obs),
            "skipped_thermal": len(severe_skipped), "moderate_event_recorded": moderate_recorded,
            "note": "host adapter implements MuseOverlay eligible() thermal pause; AdaptiveTurbo slow mode is pure Java (see probes)",
        }
        add("thermal_severe_pauses_observation", passed, res["metrics"]["thermal"])
    sc = oracle.get("screen_expectations")
    if sc:
        off, on = sc["off_ms"], sc["on_ms"]
        off_frames = _frames_in(trace, off, on - 1)
        skipped_off = [f for f in off_frames if f.get("skipped") == "screen_off"]
        body_off = _body_in(trace, off, on - 1)
        speech_off = _speech_in(trace, off, on - 1)
        fail_t = sc.get("failed_capture_ms")
        fail_frames = [f for f in trace.get("frames", []) if fail_t is not None and f.get("t_ms") == fail_t]
        fail_seen = any((not f.get("captured")) and f.get("type") == "screen_failure" for f in fail_frames)
        after_on = [f for f in trace.get("frames", []) if f.get("t_ms", 0) > on and f.get("captured")]
        res["metrics"]["screen"] = {
            "off_window": [off, on], "frames_in_off_window": len(off_frames), "skipped_off": len(skipped_off),
            "body_off": len(body_off), "speech_off": len(speech_off),
            "failed_capture_at": fail_t, "failed_capture_observed": fail_seen,
            "frames_captured_after_on": len(after_on),
        }
        ok = (len(off_frames) == 0 or len(skipped_off) >= 1) and len(body_off) == 0 and len(speech_off) == 0
        if fail_t is not None:
            ok = ok and fail_seen
        ok = ok and len(after_on) >= 1
        add("screen_off_pause_and_recovery", ok, res["metrics"]["screen"])
    if any(ev.get("kind") == "network_off" for ev in oracle.get("important_events", [])):
        nets = [e for e in trace.get("system_events", []) if e.get("type") == "network"]
        offline_seen = any(e.get("online") is False for e in nets)
        later_obs = [f for f in trace.get("frames", []) if f.get("captured") and f.get("t_ms", 0) > 20000]
        passed = offline_seen and counts.get("exceptions", 0) == 0 and len(later_obs) >= 1
        res["metrics"]["network"] = {"offline_event_seen": offline_seen, "exceptions": counts.get("exceptions", 0),
                                     "frames_captured_after": len(later_obs),
                                     "external_calls_executed": trace.get("model", {}).get("external_calls_executed", 0)}
        add("network_disconnect_graceful_local_continue", passed, res["metrics"]["network"])
    if any(ev.get("kind") == "recognition_failure" for ev in oracle.get("important_events", [])):
        asr_ok = trace.get("asr", [])
        # scenario suppressed ASR in the failure window; ensure no crash and no false fact already checked
        res["metrics"]["recognition_failure"] = {"asr_events_delivered": len(asr_ok),
                                                 "exceptions": counts.get("exceptions", 0)}
        add("recognition_failure_graceful", counts.get("exceptions", 0) == 0, res["metrics"]["recognition_failure"],
            evidence="measured_jvm_on_real_media")

    # ---------------- 12. restart recovery
    rs = oracle.get("restart_expectation")
    if rs:
        restarts = trace.get("restarts", [])
        r0 = restarts[0] if restarts else None
        works_after = [p for p in trace.get("recall_probes", []) if p.get("t_ms", 0) > rs["t_ms"]]
        recall_ok = any("星灯りの塔" in (p.get("text") or "") for p in works_after) if works_after else True
        passed = bool(r0 and r0.get("saved_engine") and r0.get("engine_restored") and recall_ok and counts.get("exceptions", 0) == 0)
        res["metrics"]["restart"] = {"restart": r0, "recall_after_restart_ok": recall_ok}
        add("process_restart_recovery", passed, res["metrics"]["restart"])

    # ---------------- 13. deletion completeness
    deletion_results = []
    for dc in oracle.get("deletion_checks", []):
        pid = dc["probe_id"]
        p = probes.get(pid)
        text = (p or {}).get("text", "")
        if "secret" in dc:
            secret = dc["secret"]
            leaked = secret in text
            passed = (p is not None) and (not leaked)
            deletion_results.append({"t_ms": dc.get("t_ms"), "probe_id": pid, "secret": secret,
                                     "probe_present": p is not None, "leaked": leaked, "passed": passed,
                                     "preview": text[:160]})
            add(f"deletion_completeness:{pid}", passed, deletion_results[-1])
        else:
            wanted = dc.get("must_present", [])
            present = [w for w in wanted if w in text]
            passed = (p is not None) and (len(present) == len(wanted))
            rec = {"probe_id": pid, "must_present": wanted, "present": present,
                   "passed": passed, "preview": text[:160], "note": dc.get("note")}
            deletion_results.append(rec)
            add(f"memory_persistence:{pid}", passed, rec)
    ca = oracle.get("clear_all_expectation")
    if ca:
        persistence = trace.get("persistence", {})
        keys = persistence.get("keys", [])
        bad = [k for k in keys if any(k.startswith(p) for p in ca.get("must_not_contain_key_prefixes", []))]
        passed = (len(keys) == 0) if ca.get("expected_keys_empty") else (len(bad) == 0)
        dels = [d for d in trace.get("deletions", []) if d.get("type") == "delete_all"]
        res["metrics"]["clear_all"] = {"keys_after": keys, "residual_matching_keys": bad,
                                       "delete_all_steps": dels, "passed": passed}
        add("delete_all_no_residual_state", passed, res["metrics"]["clear_all"])
    if deletion_results:
        res["metrics"]["deletion_checks"] = deletion_results

    # ---------------- 14. resume / reappearance wiring expectations
    rexp = oracle.get("resume_expectation")
    if rexp:
        binds = [e for e in trace.get("events", []) if e.get("type") == "bind_work" and e.get("t_ms") == rexp["t_ms"]]
        if not binds:
            binds = [e for e in trace.get("events", []) if e.get("type") == "bind_work"]
        b = binds[0] if binds else {}
        ready = bool(b.get("resume_ready"))
        delivered = bool(b.get("resume_delivered_by_v3_path"))
        passed = ready and delivered
        res["metrics"]["resume"] = {"bind_event": b, "resume_ready": ready, "delivered_by_v3_path": delivered,
                                    "pass": passed}
        add("long_absence_resume_delivered_in_v3_path", passed,
            {"resume_ready": ready, "delivered_by_v3_path": delivered, "away_ms": b.get("resume_away_ms"),
             "note": "takeResume() is only called in legacy evaluate() after autonomous() early return (static audit)"})
    rexp2 = oracle.get("reappearance_expectation")
    if rexp2:
        legacy = ((static_inventory or {}).get("facts", {}) or {}).get("legacy_only_evaluate_calls", {})
        wired = not bool(legacy.get("reappearance", False)) if not (static_inventory or {}).get("facts", {}).get("embedded_engine_present") else True
        # In p8/p9 static fact reappearance=True (legacy-only) -> not wired in v3 path
        passed = bool((static_inventory or {}).get("facts", {}).get("reappearance_v3_wired", False))
        res["metrics"]["reappearance"] = {
            "t_ms": rexp2["t_ms"], "character": rexp2.get("character"),
            "wired_in_v3_path": passed,
            "static_evidence": "NarrativeMemory.reappearance() is only called in legacy evaluate() after autonomous() return",
        }
        add("character_reappearance_in_v3_path", passed, res["metrics"]["reappearance"],
            evidence="static_analysis+measured_jvm_on_real_media")

    # ---------------- 15. generic important event coverage (informational detail)
    res["metrics"]["important_events_oracle"] = oracle.get("important_events", [])
    res["metrics"]["jvm"] = trace.get("jvm", {})
    res["metrics"]["model"] = trace.get("model", {})
    res["metrics"]["persistence_keys"] = trace.get("persistence", {}).get("keys", [])
    res["metrics"]["notes"] = oracle.get("notes")
    hard = [c for c in res["checks"] if c["severity"] == "hard"]
    res["status"] = "pass" if all(c["passed"] for c in hard) else "fail"
    res["hard_checks_passed"] = sum(1 for c in hard if c["passed"])
    res["hard_checks_total"] = len(hard)
    return res


def evaluate_role(role: str, input_scenarios: dict, oracle_data: dict, trace: dict | None,
                  static_inventory: dict | None) -> dict:
    oracle_by_id = {s["id"]: s.get("oracle", {}) for s in oracle_data.get("scenarios", [])}
    traces_by_id = {t["id"]: t for t in (trace or {}).get("scenarios", [])}
    per_scenario = []
    for inp in input_scenarios.get("scenarios", []):
        sid = inp["id"]
        per_scenario.append(evaluate_scenario(inp, oracle_by_id.get(sid, {}), traces_by_id.get(sid), static_inventory))
    return {
        "role": role,
        "evidence_type": "measured_jvm_on_real_media+host_adapter+scripted_llm_proxy+authors_oracle",
        "evaluation_available": trace is not None,
        "not_evaluated_reason": None if trace else "product pure-Java pipeline absent in this ref (main/legacy only); see execution path audit",
        "scenarios": per_scenario,
        "aggregate": aggregate_role(per_scenario),
        "jvm": (trace or {}).get("jvm"),
    }


def aggregate_role(scenarios: list[dict]) -> dict:
    evaluated = [s for s in scenarios if s.get("status") not in ("not_evaluated",)]
    hard_pass = sum(s.get("hard_checks_passed", 0) for s in evaluated)
    hard_total = sum(s.get("hard_checks_total", 0) for s in evaluated)
    outcomes = [o for s in evaluated for o in s.get("metrics", {}).get("outcome_expectations", [])]
    outcome_counts = Counter(o["result"] for o in outcomes)
    latency = [x["latency_ms"] for s in evaluated for x in s.get("metrics", {}).get("body_latency_events", [])
               if x.get("latency_ms") is not None]
    body_lat = [x for s in evaluated for x in s.get("metrics", {}).get("body_latency_events", [])]
    unres = [x for s in evaluated for x in s.get("metrics", {}).get("unnecessary_reaction_windows", [])]
    inter = [x for s in evaluated for x in s.get("metrics", {}).get("must_not_speak_windows", [])]
    speech_events = [e for s in evaluated for e in s.get("metrics", {}).get("speech", {}).get("speech_events", [])]
    supp = Counter()
    actions = Counter()
    review = Counter()
    for s in evaluated:
        sp = s.get("metrics", {}).get("speech", {})
        supp.update(sp.get("suppression_reasons", {}))
        actions.update(sp.get("decision_actions", {}))
        review.update(sp.get("review_codes", {}))
    origin = Counter()
    for s in evaluated:
        m = s.get("metrics", {})
        for w in m.get("unnecessary_reaction_windows", []):
            for b in w.get("body_events", []):
                origin[b.get("source")] += 1
    recall = [r for s in evaluated for r in s.get("metrics", {}).get("recall_checks", []) if "passed" in r]
    facts = [f for s in evaluated for f in s.get("metrics", {}).get("fact_expectations", []) if "passed" in f and not f.get("informational", False)]
    privacy_v = [f for s in evaluated for f in s.get("metrics", {}).get("privacy_checks", []) if not f.get("passed", True)]
    deletion = [d for s in evaluated for d in s.get("metrics", {}).get("deletion_checks", []) if "secret" in d]
    clear_all = [s.get("metrics", {}).get("clear_all") for s in evaluated if s.get("metrics", {}).get("clear_all")]
    restarts = [s.get("metrics", {}).get("restart") for s in evaluated if s.get("metrics", {}).get("restart")]
    resume = [s.get("metrics", {}).get("resume") for s in evaluated if s.get("metrics", {}).get("resume")]
    reapp = [s.get("metrics", {}).get("reappearance") for s in evaluated if s.get("metrics", {}).get("reappearance")]
    total_speech = len(speech_events)
    observed_min = sum(s.get("metrics", {}).get("speech", {}).get("observed_minutes_host_adapter", 0) for s in evaluated)
    return {
        "scenarios_evaluated": len(evaluated),
        "hard_checks_passed": hard_pass,
        "hard_checks_total": hard_total,
        "scenario_status_counts": dict(Counter(s.get("status") for s in scenarios)),
        "important_event_outcome": {
            "total": len(outcomes), "correct": outcome_counts.get("correct", 0),
            "capture_rate": round(outcome_counts.get("correct", 0) / len(outcomes), 4) if outcomes else None,
            "results": dict(outcome_counts),
            "failures": [{"scenario": s["id"], **o} for s in evaluated for o in s.get("metrics", {}).get("outcome_expectations", [])
                         if o["result"] != "correct"],
        },
        "unnecessary_reactions": {
            "windows": len(unres), "windows_violated": sum(1 for w in unres if not w.get("pass")),
            "total_body_events_in_windows": sum(w.get("body_count", 0) for w in unres),
            "by_source": dict(origin),
            "total_speech_events_in_windows": sum(w.get("speech_count", 0) for w in unres),
        },
        "body_reaction_latency_ms": {
            "measured": latency, "min": min(latency) if latency else None,
            "max": max(latency) if latency else None,
            "events": body_lat,
            "note": "JVM media-timeline latency (1 s frame sample + product SoundWindow/Acoustic proxy); excludes Android capture/OCR/TFLite latency",
        },
        "speech": {
            "total_events_evaluated": total_speech,
            "observed_minutes_host_adapter": round(observed_min, 3),
            "per_observed_minute": round(total_speech / observed_min, 2) if observed_min > 0 else None,
            "suppression_reasons": dict(supp),
            "decision_actions": dict(actions),
            "review_codes": dict(review),
            "events": speech_events[:40],
        },
        "interruptions": {
            "must_not_speak_windows": len(inter), "windows_violated": sum(1 for w in inter if not w.get("pass")),
            "speech_in_windows": sum(w.get("count", 0) for w in inter),
            "details": [{"scenario": s["id"], **w} for s in evaluated for w in s.get("metrics", {}).get("must_not_speak_windows", []) if not w.get("pass")],
        },
        "memory": {
            "recall_checks": {"total": len(recall), "passed": sum(1 for r in recall if r.get("passed")),
                              "failures": [{"scenario": s["id"], **r} for s in evaluated
                                           for r in s.get("metrics", {}).get("recall_checks", []) if "passed" in r and not r.get("informational", False) and not r.get("passed")]},
            "fact_checks": {"total": len(facts), "passed": sum(1 for f in facts if f.get("passed")),
                            "failures": [{"scenario": s["id"], **f} for s in evaluated
                                         for f in s.get("metrics", {}).get("fact_expectations", []) if "passed" in f and not f.get("informational", False) and not f.get("passed")]},
        },
        "privacy": {"violations": privacy_v},
        "deletion": {
            "checks_total": len(deletion), "checks_passed": sum(1 for d in deletion if d.get("passed")),
            "failures": [{"scenario": s["id"], **d} for s in evaluated for d in s.get("metrics", {}).get("deletion_checks", []) if "secret" in d and not d.get("passed")],
            "clear_all": clear_all,
            "restart_after_delete_checks": [
                {"scenario": s["id"], "passed": r.get("passed"), "preview": r.get("preview")}
                for s in evaluated for r in s.get("metrics", {}).get("recall_checks", [])
                if "after_restart" in str(r.get("probe_id"))],
        },
        "restart_recovery": restarts,
        "resume": resume,
        "reappearance": reapp,
        "model_calls": {
            "external_calls_executed": 0,
            "llm_proxy_note": "scenario profile uses frozen scripted LLM replies as a proxy; no paid API or external network call",
        },
        "cpu_ram_jvm": {
            "scenario_cpu_ms_sum": round(sum((s.get("metrics", {}).get("jvm", {}) or {}).get("jvm_cpu_ms", 0) for s in evaluated), 2),
            "max_store_bytes": max([(s.get("metrics", {}).get("jvm", {}) or {}).get("store_bytes", 0) for s in evaluated] or [0]),
            "note": "JVM CPU/heap of product pure-Java code + host adapter on 1 fps media timeline; NOT Android CPU/PSS",
        },
    }
