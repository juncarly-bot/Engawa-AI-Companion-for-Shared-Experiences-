"""Aggregation, capability scoring, version comparison and failure-case collection."""
from __future__ import annotations

from collections import defaultdict

from .config import (CAPABILITIES, CAP_LABELS, EVIDENCE_LABELS, FINDINGS, LAB_VERSION, RESULTS_SCHEMA,
                     UNVERIFIED_DEVICE_ITEMS, ARTIFICIAL_NOTICE)
from .util import now_iso, pct, rnd, safe_div

LEGACY_CAP_OVERRIDE = {
    "rules.permitted_explicit": "privacy",
    "rules.permitted_wildcard": "privacy",
    "rules.confidential": "privacy",
    "rules.endpoint": "privacy",
    "rules.visual_observation": "privacy",
    "rules.response_gates": "conversation_quality",
    "timeline.bounds": "time_sync",
    "emotion.math": "emotion",
    "stability.observation_decision": "stability",
    "stability.attention_signals": "stability",
}
PROBE_CAP_OVERRIDE = {
    "privacy.perception_backends": "privacy",
    "privacy.consent_and_permission_gates": "privacy",
    "privacy.uncertainty_policy": "privacy",
    "stability.malformed_inputs": "stability",
    "stability.audio_queues": "stability",
    "stability.context_engine": "stability",
    "stability.cognition_bus_stress": "stability",
}


def normalize_probe(p: dict, harness: str) -> dict:
    q = dict(p)
    pid = q.get("id", "?")
    cap = PROBE_CAP_OVERRIDE.get(pid) or q.get("capability") or "stability"
    if harness == "legacy":
        cap = LEGACY_CAP_OVERRIDE.get(pid, cap)
    if pid.startswith("visual."):
        cap = "visual_recognition"
    elif pid.startswith("audio."):
        cap = "audio_recognition"
    elif pid.startswith("time."):
        cap = "time_sync"
    elif pid.startswith("speech."):
        cap = "spontaneous_speech"
    elif pid.startswith("memory."):
        cap = "long_term_memory"
    elif pid.startswith("personality."):
        cap = "personality"
    elif pid.startswith("emotion."):
        cap = "emotion"
    elif pid.startswith("nonverbal."):
        cap = "nonverbal_reaction"
    elif pid.startswith("api."):
        cap = "api_usage"
    elif pid.startswith("stability."):
        cap = "stability"
    q["capability"] = cap
    q["harness"] = harness
    return q


def collect_probes(ref_result: dict, static: dict | None) -> list[dict]:
    out = []
    legacy = ref_result.get("legacy") or {}
    for p in legacy.get("probes", []):
        out.append(normalize_probe(p, "legacy"))
    for p in ref_result.get("probes", []):
        out.append(normalize_probe(p, "quality"))
    if static and static.get("probe"):
        out.append(normalize_probe(static["probe"], "static"))
    return out


def scenario_aggregate(results: list[dict]) -> dict:
    if not results:
        return {"available": False}
    agg = defaultdict(int)
    cats = defaultdict(lambda: defaultdict(int))
    ext_agg = defaultdict(int)
    ext_pairs = defaultdict(lambda: defaultdict(int))
    n_ok = 0
    for x in results:
        if "error" in x:
            agg["scenario_errors"] += 1
            continue
        n_ok += 1
        cat = x.get("category", "?")
        p = x.get("proposals", {})
        for k in ("speak_expected", "speak_ok", "hold_expected", "hold_ok", "body_expected", "body_ok", "any", "spoken", "body_only", "held", "wrong_speech_or_missed_hold"):
            agg[k] += p.get(k, 0)
            cats[cat][k] += p.get(k, 0)
        for k in ("frames", "screen_unavailable_events", "audio_unavailable_events", "words", "sounds", "user_speech", "user_chat",
                  "notes", "note_stored", "predictions", "checks", "rounds", "recalls", "recall_hits", "recall_skipped_no_work",
                  "resume_moments", "gate_checks", "gate_consult", "gate_local", "api_failures", "network_offline_events",
                  "screen_recoveries", "exceptions"):
            agg[k] += x.get(k, 0)
            cats[cat][k] += x.get(k, 0)
        cats[cat]["scenarios"] += 1
        ext = x.get("ext")
        if isinstance(ext, dict) and "visual_frames" in ext:
            cats[cat]["ext_present"] = 1
            for k in ("visual_frames", "visual_match", "visual_invalid_interval", "gate_ask", "gate_local", "gate_important_asks",
                      "bus_accepted", "bus_duplicate", "bus_merged", "bus_rejected_future", "bus_max_size", "emotion_events",
                      "presence_motions", "presence_invalid_ids", "archive_added", "archive_recall", "archive_recall_hits",
                      "archive_recall_skipped"):
                v = ext.get(k, 0)
                if k in ("bus_max_size", "bus_rejected_future", "presence_invalid_ids", "visual_invalid_interval"):
                    ext_agg[k] = max(ext_agg[k], v)
                    cats[cat]["ext_" + k] = max(cats[cat]["ext_" + k], v)
                else:
                    ext_agg[k] += v
                    cats[cat]["ext_" + k] += v
            for k, v in (ext.get("visual_pairs") or {}).items():
                ext_pairs[k][v] += v
                cats[cat]["ext_pair:" + k] += v
    agg["scenarios_total"] = len(results)
    agg["scenarios_completed"] = n_ok
    ext_available = ext_agg.get("visual_frames", 0) > 0
    out = {
        "available": True,
        "evidence_type": "measured_jvm",
        "scenarios_total": len(results),
        "scenarios_completed": n_ok,
        "proposals": {
            "speak_expected": agg["speak_expected"], "speak_ok": agg["speak_ok"],
            "hold_expected": agg["hold_expected"], "hold_ok": agg["hold_ok"],
            "spoken_total": agg["spoken"], "body_only_total": agg["body_only"], "held_total": agg["held"],
            "response_rate": rnd(safe_div(agg["speak_ok"], agg["speak_expected"]), 4),
            "erroneous_silence_rate": rnd(safe_div(agg["speak_expected"] - agg["speak_ok"], agg["speak_expected"]), 4),
            "erroneous_speech_rate": rnd(safe_div(agg["hold_expected"] - agg["hold_ok"], agg["hold_expected"]), 4),
            "hold_compliance_on_hold_expected": rnd(safe_div(agg["hold_ok"], agg["hold_expected"]), 4),
            "other_proactive_proposals": agg["any"],
        },
        "recall": {"probes": agg["recalls"], "hits": agg["recall_hits"],
                   "hit_rate": rnd(safe_div(agg["recall_hits"], agg["recalls"]), 4),
                   "skipped_no_bound_work": agg["recall_skipped_no_work"]},
        "gate": {"checks": agg["gate_checks"], "consult": agg["gate_consult"], "local": agg["gate_local"],
                 "consult_rate": rnd(safe_div(agg["gate_consult"], agg["gate_checks"]), 4)},
        "events": {"frames": agg["frames"], "words": agg["words"], "sounds": agg["sounds"], "user_speech": agg["user_speech"],
                   "user_chat": agg["user_chat"], "notes": agg["notes"], "note_stored": agg["note_stored"],
                   "predictions": agg["predictions"], "checks": agg["checks"], "rounds": agg["rounds"],
                   "screen_unavailable": agg["screen_unavailable_events"], "audio_unavailable": agg["audio_unavailable_events"],
                   "api_failures": agg["api_failures"], "network_offline": agg["network_offline_events"],
                   "screen_recoveries": agg["screen_recoveries"], "resume_moments": agg["resume_moments"]},
        "stability": {"exceptions": agg["exceptions"], "scenario_errors": agg["scenario_errors"]},
        "ext": None if not ext_available else {
            "evidence_type": "measured_jvm",
            "visual_frames": ext_agg["visual_frames"], "visual_match": ext_agg["visual_match"],
            "visual_accuracy": rnd(safe_div(ext_agg["visual_match"], ext_agg["visual_frames"]), 4),
            "visual_invalid_interval": ext_agg["visual_invalid_interval"],
            "visual_pairs": dict(ext_pairs),
            "gate_ask": ext_agg["gate_ask"], "gate_local": ext_agg["gate_local"],
            "gate_local_rate": rnd(safe_div(ext_agg["gate_local"], ext_agg["gate_ask"] + ext_agg["gate_local"]), 4),
            "bus_accepted": ext_agg["bus_accepted"], "bus_duplicate": ext_agg["bus_duplicate"], "bus_merged": ext_agg["bus_merged"],
            "bus_rejected_future": ext_agg["bus_rejected_future"], "bus_max_size": ext_agg["bus_max_size"],
            "emotion_events": ext_agg["emotion_events"], "presence_motions": ext_agg["presence_motions"],
            "presence_invalid_ids": ext_agg["presence_invalid_ids"],
            "archive_added": ext_agg["archive_added"], "archive_recall": ext_agg["archive_recall"],
            "archive_recall_hits": ext_agg["archive_recall_hits"],
        },
        "by_category": {
            cat: {
                "scenarios": c.get("scenarios", 0),
                "speak_expected": c.get("speak_expected", 0), "speak_ok": c.get("speak_ok", 0),
                "response_rate": rnd(safe_div(c.get("speak_ok", 0), c.get("speak_expected", 0)), 4) if c.get("speak_expected", 0) else None,
                "hold_expected": c.get("hold_expected", 0), "hold_ok": c.get("hold_ok", 0),
                "hold_compliance": rnd(safe_div(c.get("hold_ok", 0), c.get("hold_expected", 0)), 4) if c.get("hold_expected", 0) else None,
                "recalls": c.get("recalls", 0), "recall_hits": c.get("recall_hits", 0),
                "recall_hit_rate": rnd(safe_div(c.get("recall_hits", 0), c.get("recalls", 0)), 4) if c.get("recalls", 0) else None,
                "gate_consult_rate": rnd(safe_div(c.get("gate_consult", 0), c.get("gate_checks", 0)), 4),
                "visual_accuracy": rnd(safe_div(c.get("ext_visual_match", 0), c.get("ext_visual_frames", 0)), 4) if c.get("ext_visual_frames") else None,
                "api_gate_local_rate": rnd(safe_div(c.get("ext_gate_local", 0), c.get("ext_gate_ask", 0) + c.get("ext_gate_local", 0)), 4) if (c.get("ext_gate_ask", 0) + c.get("ext_gate_local", 0)) else None,
                "exceptions": c.get("exceptions", 0),
            } for cat, c in sorted(cats.items())
        },
    }
    return out


def scenario_derived_probes(scen: dict) -> list[dict]:
    if not scen.get("available"):
        return []
    p = scen["proposals"]
    out = []

    def mk(pid, cap, name, passed, total, evidence="measured_jvm", detail=""):
        return {"id": pid, "capability": cap, "name": name, "passed": passed, "total": total, "skipped": total == 0,
                "score": rnd(pct(passed, total), 1) if total else -1, "evidence_type": evidence, "detail": detail,
                "cases": [], "harness": "scenario", "metrics": {}}

    out.append(mk("scenario.expected_speech_response", "spontaneous_speech",
                  "Artificial scenarios: response at expected speech opportunities", p["speak_ok"], p["speak_expected"]))
    out.append(mk("scenario.hold_expectation_compliance", "spontaneous_speech",
                  "Artificial scenarios: silence/body at expected hold (user speech/dialogue/tense/repeat/stale)", p["hold_ok"], p["hold_expected"]))
    out.append(mk("scenario.no_uncaught_exceptions", "stability", "Artificial scenarios: no uncaught exception",
                  scen["scenarios_completed"] - scen["stability"]["exceptions"],
                  scen["scenarios_completed"], detail=f"exceptions={scen['stability']['exceptions']}"))
    out.append(mk("scenario.memory_recall_hits", "long_term_memory", "Artificial scenarios: memory recall probes",
                  scen["recall"]["hits"], scen["recall"]["probes"],
                  detail=f"skipped_no_bound_work={scen['recall']['skipped_no_bound_work']}"))
    ext = scen.get("ext")
    if ext:
        out.append(mk("scenario.visual_analyzer_consistency", "visual_recognition",
                      "Artificial scenarios: ScreenChangeAnalyzer kind vs scenario visual event",
                      ext["visual_match"], ext["visual_frames"]))
        out.append(mk("scenario.archive_recall_hits", "long_term_memory",
                      "Artificial scenarios: MemoryArchive recall probes (Phase 9 ext)",
                      ext["archive_recall_hits"], ext["archive_recall"]))
        valid_ids = ext["presence_motions"] - ext["presence_invalid_ids"]
        out.append(mk("scenario.body_animation_ids", "nonverbal_reaction",
                      "Artificial scenarios: BodyPresence emits shipped animation ids", valid_ids, ext["presence_motions"]))
        intervals_ok = ext["visual_frames"] - ext["visual_invalid_interval"]
        out.append(mk("scenario.adaptive_interval_bounds", "visual_recognition",
                      "Artificial scenarios: suggested observation interval within [1100, 20000] ms",
                      intervals_ok, ext["visual_frames"]))
    return out


def proxy_derived_probes(proxy: dict | None) -> list[dict]:
    if not proxy:
        return []
    out = []
    for set_name, s in proxy.get("sets", {}).items():
        passed = sum(v["passed"] for v in s["dimension_pass"].values())
        total = sum(v["total"] for v in s["dimension_pass"].values())
        out.append({"id": f"proxy.rubric.{set_name}", "capability": "conversation_quality",
                    "name": f"Proxy rubric on frozen candidates ({set_name})", "passed": passed, "total": total,
                    "skipped": False, "score": rnd(pct(passed, total), 1), "evidence_type": "proxy",
                    "detail": "Proxy evaluation on frozen artificial candidate replies; no live LLM.", "cases": [],
                    "harness": "proxy",
                    "metrics": {"quality_index": s["quality_index"], "response_rate": s["response_rate"],
                                "wrong_response_rate": s["wrong_response_rate"]}})
        # anti-silence check as a separate weighted case group
        anti_ok = 1 if s["responded"] >= max(1, int(0.8 * s["requires_response"])) else 0
        out.append({"id": f"proxy.anti_silence.{set_name}", "capability": "conversation_quality",
                    "name": f"Proxy anti-silence gate ({set_name}): >=80% replies on required-response scenes",
                    "passed": anti_ok, "total": 1, "skipped": False, "score": 100.0 if anti_ok else 0.0,
                    "evidence_type": "proxy",
                    "detail": "Silence-only behaviour is penalised: quality_index also multiplies by response coverage.",
                    "cases": [], "harness": "proxy", "metrics": {"quality_index": s["quality_index"]}})
    return out


def aggregate_capabilities(probes: list[dict], scen: dict, proxy: dict | None) -> dict:
    all_probes = list(probes) + scenario_derived_probes(scen) + proxy_derived_probes(proxy)
    by_cap = defaultdict(list)
    for p in all_probes:
        by_cap[p.get("capability", "stability")].append(p)
    caps = {}
    for cap, label in CAPABILITIES:
        ps = by_cap.get(cap, [])
        active = [p for p in ps if not p.get("skipped") and (p.get("total") or 0) > 0]
        if not active:
            caps[cap] = {"label": label, "score": None, "status": "not_implemented", "checks_passed": 0, "checks_total": 0,
                         "probes": [{"id": p["id"], "skipped": True, "detail": p.get("detail", "")} for p in ps],
                         "evidence_types": [], "failed_checks": []}
            continue
        passed = sum(p.get("passed", 0) for p in active)
        total = sum(p.get("total", 0) for p in active)
        score = rnd(100.0 * passed / total, 1)
        ev_types = sorted({p.get("evidence_type", "measured_jvm") for p in active})
        has_proxy = any(e == "proxy" for e in ev_types)
        has_measured = any(e != "proxy" for e in ev_types)
        failed = []
        for p in active:
            for c in p.get("cases", []):
                if not c.get("ok", True):
                    failed.append({"probe": p["id"], "name": c.get("name"), "expected": c.get("expected"),
                                   "actual": c.get("actual"), "finding": c.get("finding", "")})
        if has_proxy and not has_measured:
            status = "proxy_only"
        elif not failed and not has_proxy:
            status = "measured"
        elif not failed and has_proxy:
            status = "measured+proxy"
        else:
            status = "partial"
        caps[cap] = {
            "label": label, "score": score, "status": status,
            "checks_passed": passed, "checks_total": total,
            "evidence_types": ev_types,
            "evidence_labels": [EVIDENCE_LABELS.get(e, e) for e in ev_types],
            "probes": [{
                "id": p["id"], "name": p.get("name", ""), "harness": p.get("harness", ""),
                "passed": p.get("passed", 0), "total": p.get("total", 0), "score": p.get("score"),
                "skipped": bool(p.get("skipped")), "evidence_type": p.get("evidence_type"),
                "detail": p.get("detail", ""), "metrics": p.get("metrics", {}),
                "failed_count": sum(1 for c in p.get("cases", []) if not c.get("ok", True)),
                "cases": p.get("cases", []) if len(p.get("cases", [])) <= 80 else p.get("cases", [])[:80],
            } for p in ps],
            "failed_checks": failed,
        }
    return caps


def collect_failures(refs: dict) -> dict:
    """Group reproduced failed probe cases under the findings catalogue."""
    grouped = defaultdict(lambda: {"affected": [], "evidence": []})
    for role, r in refs.items():
        for p in r.get("probes_all", []):
            for c in p.get("cases", []):
                fid = c.get("finding") or ""
                if not fid or c.get("ok", True):
                    continue
                g = grouped[fid]
                if role not in g["affected"]:
                    g["affected"].append(role)
                g["evidence"].append({"ref_role": role, "ref": r["ref"]["ref"], "commit": r["ref"]["commit"],
                                      "probe": p["id"], "case": c.get("name"), "expected": c.get("expected"),
                                      "actual": c.get("actual"), "evidence_type": p.get("evidence_type", "measured_jvm")})
    cases = []
    for fid in FINDINGS:
        meta = FINDINGS[fid]
        g = grouped.get(fid)
        if fid == "F-019":
            g = {"affected": ["all"], "evidence": [{"note": "no Phase 10 branch/commit/tag found; see environment.phase10"}]}
        if not g:
            continue
        cases.append({
            "id": fid, "title": meta["title"], "severity": meta["severity"], "capability": meta["capability"],
            "status": "reproduced" if fid != "F-019" else "not_applicable_missing_ref",
            "file": meta["file"], "lines": meta["lines"], "summary": meta["summary"], "impact": meta["impact"],
            "fix_candidate": meta["fix_candidate"], "reproduction_steps": meta["reproduction"],
            "affected_roles": g["affected"], "evidence": g["evidence"][:12], "evidence_type": meta["evidence_type"],
        })
    sev_rank = {"critical": 0, "high": 1, "medium": 2, "low": 3, "info": 4}
    cases.sort(key=lambda c: (sev_rank.get(c["severity"], 9), c["id"]))
    counts = defaultdict(int)
    for c in cases:
        counts[c["severity"]] += 1
    return {"schema": "engawa-quality-lab/failure-cases/1.0", "generated_at": now_iso(), "artificial_inputs": True,
            "summary": {"total": len(cases), "by_severity": dict(counts),
                        "reproduced": sum(1 for c in cases if c["status"] == "reproduced")},
            "cases": cases}


def compare_versions(roles: dict, roles_meta: dict) -> dict:
    """Compare new vs old/mid. Like-for-like classification uses only probes active in BOTH versions;
    probes that exist only in new (new feature probes) and only in other are reported separately."""
    new = roles.get("new")
    out = {"pairs": {}, "improvements": [], "regressions": [], "unchanged": [], "added": [], "missing_in_new": [],
           "failed_checks_in_new": [], "new_feature_probes": [],
           "unverified": [{"item": i[0], "reason": i[1], "evidence_type": i[2]} for i in UNVERIFIED_DEVICE_ITEMS]}
    if not new:
        return out

    def active_probes(cap_obj):
        return {p.get("id"): p for p in cap_obj.get("probes", []) if not p.get("skipped") and (p.get("total") or 0) > 0}

    for other in ("old", "mid"):
        o = roles.get(other)
        if not o:
            continue
        pair = {"vs": other, "old_ref": roles_meta[other], "new_ref": roles_meta["new"],
                "capabilities": [], "improvements": [], "regressions": [], "new_feature_probes": []}
        for cap, label in CAPABILITIES:
            nc = new["capabilities"].get(cap, {})
            oc = o["capabilities"].get(cap, {})
            ns, os_ = nc.get("score"), oc.get("score")
            full_delta = round(ns - os_, 1) if (ns is not None and os_ is not None) else None
            np_, op_ = active_probes(nc), active_probes(oc)
            common_ids = sorted(set(np_) & set(op_))
            new_only_ids = sorted(set(np_) - set(op_))
            other_only_ids = sorted(set(op_) - set(np_))
            common_total = sum(int(np_[i].get("total", 0)) for i in common_ids)
            common_pass_new = sum(int(np_[i].get("passed", 0)) for i in common_ids)
            common_pass_other = sum(int(op_[i].get("passed", 0)) for i in common_ids)
            common_new = round(100.0 * common_pass_new / common_total, 1) if common_total else None
            common_other = round(100.0 * common_pass_other / common_total, 1) if common_total else None
            common_delta = round(common_new - common_other, 1) if common_total else None
            new_only_total = sum(int(np_[i].get("total", 0)) for i in new_only_ids)
            new_only_pass = sum(int(np_[i].get("passed", 0)) for i in new_only_ids)
            new_only_score = round(100.0 * new_only_pass / new_only_total, 1) if new_only_total else None
            if os_ is None and ns is None:
                cls = "both_not_implemented"
            elif os_ is None and ns is not None:
                cls = "added"
            elif ns is None and os_ is not None:
                cls = "missing_in_new"
            else:
                # like-for-like delta: common probes if any exist in both; otherwise fall back to full scores
                basis = common_delta if common_total else full_delta
                cls = "improved" if basis >= 2 else "regressed" if basis <= -2 else "unchanged"
            row = {"capability": cap, "label": label, "other_role": other, "other_score": os_, "new_score": ns,
                   "other_status": oc.get("status"), "new_status": nc.get("status"),
                   "delta": common_delta if common_total else full_delta, "full_delta": full_delta,
                   "common_other_score": common_other, "common_new_score": common_new, "common_checks": common_total,
                   "common_probe_ids": common_ids, "new_only_probe_ids": new_only_ids, "other_only_probe_ids": other_only_ids,
                   "new_only_checks": new_only_total, "new_only_passed": new_only_pass, "new_only_pass_rate": new_only_score,
                   "class": cls, "other_evidence": oc.get("evidence_types", []), "new_evidence": nc.get("evidence_types", [])}
            pair["capabilities"].append(row)
            if cls == "improved":
                pair["improvements"].append(row)
            elif cls == "regressed":
                pair["regressions"].append(row)
            if new_only_total:
                entry = {"pair": f"{other}→new", "capability": cap, "label": label, "probes": new_only_ids,
                         "checks": new_only_total, "passed": new_only_pass, "pass_rate": new_only_score}
                pair["new_feature_probes"].append(entry)
        out["pairs"][other] = pair

    primary = out["pairs"].get("old") or out["pairs"].get("mid") or {}
    for row in primary.get("capabilities", []):
        cls = row["class"]
        base = {"capability": row["capability"], "label": row["label"], "from": row["other_score"], "to": row["new_score"], "delta": row["delta"]}
        if cls == "improved":
            out["improvements"].append({**base, "pair": "old→new"})
        elif cls == "regressed":
            out["regressions"].append({**base, "pair": "old→new"})
        elif cls == "unchanged":
            out["unchanged"].append({"capability": row["capability"], "label": row["label"], "score": row["new_score"]})
        elif cls == "added":
            out["added"].append({"capability": row["capability"], "label": row["label"], "to": row["new_score"]})
        elif cls == "missing_in_new":
            out["missing_in_new"].append({"capability": row["capability"], "label": row["label"], "from": row["other_score"]})
    # include improvements / regressions from every pair (e.g. Phase 8 → Phase 9)
    for other, pair in out["pairs"].items():
        for row in pair.get("improvements", []):
            if not any(x["capability"] == row["capability"] and x.get("pair") == f"{other}→new" for x in out["improvements"]):
                out["improvements"].append({"capability": row["capability"], "label": row["label"], "from": row["other_score"],
                                            "to": row["new_score"], "delta": row["delta"], "pair": f"{other}→new"})
        for row in pair.get("regressions", []):
            if not any(x["capability"] == row["capability"] and x.get("pair") == f"{other}→new" for x in out["regressions"]):
                out["regressions"].append({"capability": row["capability"], "label": row["label"], "from": row["other_score"],
                                           "to": row["new_score"], "delta": row["delta"], "pair": f"{other}→new"})
        for e in pair.get("new_feature_probes", []):
            out["new_feature_probes"].append({**e, "pair": f"{other}→new"})
    for cap, nc in new["capabilities"].items():
        for f in nc.get("failed_checks", []):
            out["failed_checks_in_new"].append({"capability": cap, **f})
    return out


def build_environment_info(refs_meta: dict, phase10: dict, tools: dict, corpus_manifest: dict, longterm_cfg: dict | None) -> dict:
    return {
        "lab_version": LAB_VERSION,
        "run_at": now_iso(),
        "artificial_inputs": True,
        "artificial_notice": ARTIFICIAL_NOTICE,
        "wrong_label_for": {"old": "main (Phase 8 以前の基盤)", "mid": "Phase 8 (feature/perception-integration)", "new": "Phase 9 (feature/phase9-cognition)"},
        "refs": refs_meta,
        "phase10": phase10,
        "tools": tools,
        "scenario_corpus": {k: corpus_manifest.get(k) for k in ("total", "unique_ids", "unique_structural_signatures", "structural_signature_duplicates",
                                                                "counts_by_category", "total_events", "total_speech_opportunities",
                                                                "total_hold_expectations", "total_recall_probes", "required_topics_coverage")},
        "longterm_config": longterm_cfg,
        "sealed_data_policy": "Astra 封印評価データ・Stage3独立提出データ・実在の個人情報/認証情報にはアクセスしていない。",
        "paid_api_policy": "有料APIの追加利用なし (0 calls)。費用は保存済み価格表による推計のみ。",
    }
