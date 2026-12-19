# -*- coding: utf-8 -*-
"""Re-evaluation of the previous 15 findings + new End-to-End findings, derived from actual run results.

Phase 10 (when present in the evaluated refs) is evaluated with the same probes and scenarios; this module
reports per-role status and whether each finding is fixed in Phase 10 or still reproduced.
"""
from __future__ import annotations

from .config import CRITICAL_REGRESSION_TARGETS, NEW_FINDINGS, OLD_FINDINGS


def _probes_for_role(role_data: dict | None, probe_id: str) -> dict | None:
    if not role_data:
        return None
    for p in (role_data.get("regression") or {}).get("probes", []):
        if p.get("id") == probe_id:
            return p
    return None


def _static(role_data: dict | None) -> dict:
    return ((role_data or {}).get("static") or {}).get("facts", {}) or {}


def _e2e_checks(role_data: dict | None, check_substr: str) -> list[dict]:
    out = []
    for s in ((role_data or {}).get("e2e") or {}).get("scenarios", []):
        for c in s.get("checks", []):
            if check_substr in c.get("name", ""):
                out.append({"scenario": s["id"], **c})
    return out


def _e2e_failed(role_data: dict | None, check_substr: str) -> list[dict]:
    return [c for c in _e2e_checks(role_data, check_substr) if not c.get("passed")]


def _probe_status(role_data: dict | None, probe_id: str) -> str:
    p = _probes_for_role(role_data, probe_id)
    return (p or {}).get("status", "not_run")


def _e2e_clear_all(role_data: dict | None) -> dict:
    for s in ((role_data or {}).get("e2e") or {}).get("scenarios", []):
        if s.get("id", "").startswith("S8"):
            return (s.get("metrics", {}) or {}).get("clear_all") or {}
    return {}


def build_failure_cases(roles: dict, phase10: dict, refs_meta: dict) -> dict:
    present_roles = [r for r in ("old", "mid", "new", "phase10") if r in roles]
    latest = "phase10" if "phase10" in roles else "new"
    latest_rd = roles.get(latest)
    latest_commit = (refs_meta.get(latest) or {}).get("commit", "")[:12]

    # ---------------- old 15 findings ----------------
    old_cases = []
    for fid, meta in OLD_FINDINGS.items():
        probe_id = meta["probe"]
        per_role = {}
        for role in present_roles:
            rd = roles.get(role)
            p = _probes_for_role(rd, probe_id)
            per_role[role] = {
                "probe": probe_id,
                "probe_status": (p or {}).get("status", "not_run"),
                "passed": (p or {}).get("passed"),
                "total": (p or {}).get("total"),
                "metrics": (p or {}).get("metrics", {}),
            }
        new_rd, mid_rd, old_rd, p10_rd = roles.get("new"), roles.get("mid"), roles.get("old"), roles.get("phase10")
        sf_new, sf_mid, sf_latest = _static(new_rd), _static(mid_rd), _static(latest_rd)
        probe_new = _probe_status(new_rd, probe_id)
        probe_mid = _probe_status(mid_rd, probe_id)
        probe_p10 = _probe_status(p10_rd, probe_id) if p10_rd else "no_phase10_role"
        reproduced_new = probe_new == "defect_reproduced"
        reproduced_mid = probe_mid == "defect_reproduced"
        status, reachability, notes = "unknown", "unknown", ""
        if fid == "F-001":
            reachability = "unconnected"
            status = "reproduced_latent_unconnected" if reproduced_new else ("fixed" if probe_new == "behavior_ok" else "not_present")
            notes = "Phase 9: クラス単体の欠陥は再現。ただし PlaybackService は常に micAvailable=false を渡し echoDecision は未消費のため、現行のユーザー可視経路には到達しない（潜在バグ）。"
        elif fid == "F-002":
            reachability = "unconnected"
            status = "reproduced_latent_unconnected" if reproduced_new else ("fixed" if probe_new == "behavior_ok" else "not_present")
            notes = "Phase 9: クラス単体の欠陥は再現。Store.memoryArchive() は本番呼び出し0件で MemoryArchive 自体が未接続（潜在バグ）。"
        elif fid == "F-007":
            reachable_default = bool(sf_new.get("ordinary_apps_wildcard_default")) or bool(sf_mid.get("ordinary_apps_wildcard_default"))
            reachability = "reachable_default_onboarding_wildcard" if reachable_default else "reachable_if_manually_wildcard"
            status = "reproduced_reachable" if (reproduced_new or reproduced_mid) else "fixed"
            notes = ("Phase 8/9: 新規オンボーディングで ordinaryApps=true が既定設定され、通常アプリ一括許可が有効。"
                     "S6の架空パスワード管理画面が captured=true、wildcard検査で機密パッケージが許可された。main は wildcard 既定なし（手動で '*' を入力した場合のみ同様）。"
                     if reachable_default else "main は allow リスト既定が空のため、ユーザーが明示的に '*' を設定した場合のみ到達。")
        elif fid == "F-003":
            reachability = "limited_latent"
            status = "reproduced_latent_unconnected" if reproduced_new else ("fixed" if probe_new == "behavior_ok" else "not_present")
            notes = "Phase 8/9: NarrativeRecall.protect の容量回避は再現。ただし実容量は5000で、NarrativeMemory.context は v3 経路未接続のため影響は限定的（旧probeはcapacity=100に短縮）。"
        elif fid == "F-004":
            reachability = "reachable"
            status = "reproduced_reachable" if reproduced_new else "fixed"
            notes = "Phase 8/9: S1実メディアで確認。『K.O.』単体はWINだが、典型的敗北画面『K.O.+YOU LOSE+GAME OVER』は win/loss 両立とみなされ av_contradiction/保留となり LOSS を捕捉できない。"
        elif fid == "F-005":
            reachability = "reachable"
            status = "reproduced_reachable" if reproduced_new else "fixed"
            notes = "Phase 8/9: S1実メディアの逆転勝利バナー『BOSS DEFEATED』が LOSS と逆判定され、lose 反射が発火した。"
        elif fid == "F-006":
            reachability = "reachable"
            status = "reproduced_reachable" if reproduced_new else "fixed"
            notes = "Phase 8/9: S1の『CRITICAL HIT!』フレームで low_health=true が実測された。"
        elif fid in ("F-015", "F-016"):
            reachability = "reachable_via_ocr_text"
            status = "reproduced_reachable" if reproduced_new else "fixed"
            notes = "Phase 8/9: OCR/字幕テキストにそのまま適用されるため到達可能。"
        elif fid == "F-010":
            reachability = "unconnected"
            status = "reproduced_latent_unconnected" if reproduced_new else ("fixed" if probe_new == "behavior_ok" else "not_applicable_missing_ref")
            notes = "Phase 9: UncertaintyPolicy は PerceptionIntegration の未使用ヘルパーからのみ参照され、製品判断・記憶保存には使われていない（未接続）。"
        elif fid == "F-011":
            reachability = "unconnected"
            status = "reproduced_latent_unconnected" if reproduced_new else ("fixed" if probe_new == "behavior_ok" else "not_present")
            notes = "Phase 9: MemoryArchive.search のバグは再現するが MemoryArchive は未接続。"
        elif fid == "F-018":
            reachability = "reachable"
            status = "reproduced_reachable" if reproduced_new else "fixed"
            notes = "Phase 8/9: 未接続の MemoryArchive だけでなく、到達可能な Rules.tokens/MemoryRank.score でも『鍵』が0件/-1になることを REG-F018・REG-E2E03 で確認。"
        elif fid == "F-017":
            reachability = "reachable_if_enabled"
            status = "reproduced_reachable" if reproduced_new else "fixed"
            notes = "Phase 8/9: 通常人格の device 文生成で『ますの』が残存。"
        elif fid == "F-008":
            reachability = "reachable"
            status = "reproduced" if reproduced_new else "fixed"
            notes = "Phase 8/9: 一意アニメーションIDは52件のまま（ドキュメント53との不一致）。"
        elif fid == "F-019":
            if phase10.get("exists"):
                ref = phase10.get("selected_ref") or phase10.get("manual_ref") or (phase10.get("branches") or ["?"])[0]
                sha = (refs_meta.get("phase10") or {}).get("commit", "")
                status, reachability = "resolved_phase10_available", "reachable"
                notes = f"Phase 10 が存在する: {ref} {sha[:12]} ({phase10.get('branches')})。同一ランナーで評価対象に含めた。--phase10-ref <SHA> で任意SHAを再評価可能。"
                if not sha:
                    notes += " （評価対象rolesにphase10が含まれていないため、SHA指定で再実行が必要）"
            else:
                status, reachability, notes = "open_missing_ref", "not_applicable", "ローカル/リモートのブランチ・タグ・履歴にPhase 10は存在しない。--phase10-ref SHA で再実行可能。"

        # Phase 10 re-evaluation for old findings (F-019 handled above)
        if fid != "F-019" and p10_rd is not None:
            pp = per_role.get("phase10", {})
            if probe_p10 == "behavior_ok" and status.startswith("reproduced"):
                status = "fixed_in_phase10"
                reachability = "fixed_in_phase10"
                notes += f" Phase 10 ({latest_commit}) の回帰プローブは behavior_ok（修正確認: 合格 {pp.get('passed')}/{pp.get('total')}）。"
                if fid == "F-002":
                    notes += " Phase 10 では CompanionMemory から Store.memoryArchive() が呼ばれ接続済み。"
                if fid == "F-001":
                    notes += " ただし Phase 10 でも AudioEchoGuard は micAvailable=false 固定・返り値未消費のまま（音声経路の未接続は E2E-005）。"
                if fid == "F-007":
                    s6_new = len(_e2e_failed(new_rd, "privacy"))
                    s6_p10 = len(_e2e_failed(p10_rd, "privacy"))
                    notes += f" S6プライバシー不合格: Phase 9={s6_new}件 → Phase 10={s6_p10}件。"
            elif probe_p10 == "defect_reproduced":
                notes += f" Phase 10 ({latest_commit}) でも回帰プローブは依然 defect_reproduced（合格 {pp.get('passed')}/{pp.get('total')}）。"
                if fid == "F-018":
                    m = pp.get("metrics", {})
                    notes += f" Phase 10 で MemoryArchive の1文字検索は改善（archive_hits={m.get('archive_hits_kanji')}）だが、到達可能な Rules.relevance={m.get('rules_relevance_kanji')} / MemoryRank.score={m.get('memory_rank_score_kanji')} は依然として失敗。"
            elif probe_p10 in ("not_applicable_missing_class",):
                notes += " Phase 10 では対象クラスなし。"
        old_cases.append({
            "id": fid, "title": meta["title"], "original_severity": meta["old_severity"],
            "capability": meta["capability"], "regression_probe": probe_id,
            "status": status, "reachability": reachability,
            "per_role": per_role, "reevaluation": notes,
            "evidence_type": "measured_jvm+static_analysis",
        })

    # ---------------- new E2E findings ----------------
    def role_status(probe_id):
        return {r: _probe_status(roles.get(r), probe_id) for r in present_roles}

    def latest_failed(substr):
        return _e2e_failed(latest_rd, substr)

    new_cases = []
    for fid, meta in NEW_FINDINGS.items():
        evidence = {"evidence_type": meta["evidence_type"], "affected_refs": meta["refs_affected"], "latest_role": latest}
        latest_reproduced = False
        status = "not_reproduced"
        if fid == "E2E-001":
            legacy = {r: _static(roles.get(r)).get("legacy_only_evaluate_calls") for r in present_roles if r in ("mid", "new", "phase10")}
            resume_fail = latest_failed("long_absence_resume")
            reapp_fail = latest_failed("character_reappearance")
            evidence.update({"static_legacy_only_calls": legacy, "scenario_resume_failures": len(resume_fail),
                             "scenario_reappearance_failures": len(reapp_fail)})
            any_legacy_latest = any(any(bool(x) for x in (legacy.get(latest) or {}).values()) for _ in [0])
            latest_reproduced = any_legacy_latest or bool(resume_fail or reapp_fail) or bool(latest_failed("memory_persistence"))
            status = "reproduced" if latest_reproduced else ("fixed_in_latest" if any(any(bool(x) for x in (v or {}).values()) for v in legacy.values()) else "not_reproduced")
        elif fid == "E2E-002":
            ps = role_status("REG-E2E01"); evidence["regression"] = ps
            p = _probes_for_role(latest_rd, "REG-E2E01"); evidence["metrics"] = (p or {}).get("metrics", {})
            latest_reproduced = ps.get(latest) == "defect_reproduced"
            status = "reproduced" if latest_reproduced else ("fixed_in_latest" if ps.get("new") == "defect_reproduced" else "not_reproduced")
        elif fid == "E2E-003":
            ps = role_status("REG-E2E07"); evidence["regression"] = ps
            ca = _e2e_clear_all(latest_rd); evidence["scenario_clear_all"] = ca
            evidence["static_on_destroy_order"] = ((roles.get(latest) or {}).get("static") or {}).get("call_graph", {}).get("deletion_order", {}).get("muse_overlay_on_destroy", [])[:6]
            latest_reproduced = ps.get(latest) == "defect_reproduced" or bool(ca.get("residual_matching_keys"))
            status = "reproduced" if latest_reproduced else ("fixed_in_latest" if ps.get("new") == "defect_reproduced" else "not_reproduced")
        elif fid == "E2E-004":
            evidence["static_facts"] = {r: {k: _static(roles.get(r)).get(k) for k in ("default_mode", "embedded_engine_present", "onboarding_sets_mode", "onboarding")} for r in present_roles if r in ("mid", "new", "phase10")}
            latest_reproduced = (_static(latest_rd).get("default_mode") == "mock" and not _static(latest_rd).get("embedded_engine_present"))
            status = "reproduced" if latest_reproduced else "fixed_in_latest"
        elif fid == "E2E-005":
            evidence["static_facts"] = {r: {k: _static(roles.get(r)).get(k) for k in ("microphone_capture_present", "echo_mic_false_constant", "echo_decision_consumed")} for r in present_roles if r in ("mid", "new", "phase10")}
            evidence["regression"] = role_status("REG-E2E05")
            latest_reproduced = bool(_static(latest_rd).get("echo_mic_false_constant")) and not bool(_static(latest_rd).get("microphone_capture_present"))
            status = "reproduced" if latest_reproduced else "fixed_in_latest"
        elif fid == "E2E-006":
            flags = {r: ((roles.get(r) or {}).get("static") or {}).get("flags", {}) for r in present_roles}
            def cls(role, key):
                return (flags.get(role, {}).get("flags", {}).get(key, {}) or {}).get("classification")
            evidence["flag_classification"] = {r: {"extract": cls(r, "extract"), "screenCandidates": cls(r, "screenCandidates"), "workTitle": cls(r, "workTitle")} for r in present_roles}
            latest_reproduced = cls(latest, "extract") == "read_only_never_written_in_ui" and cls(latest, "screenCandidates") == "ui_debug_only"
            status = "reproduced" if latest_reproduced else "fixed_in_latest"
        elif fid == "E2E-007":
            failed = latest_failed("subtitle_audio_contradiction") + latest_failed("uncertainty_withholding")
            evidence["failed_checks"] = failed[:4]
            latest_reproduced = bool(failed)
            status = "reproduced" if latest_reproduced else ("fixed_in_latest" if _e2e_failed(roles.get("new"), "uncertainty_withholding") else "not_reproduced")
        elif fid == "E2E-008":
            failed = latest_failed("outcome_expectations")
            evidence["failed_outcome_checks"] = failed[:4]
            evidence["old_rule_probes"] = {k: role_status(f"REG-{k}") for k in ("F-004", "F-005", "F-015", "F-016")}
            evidence["reg_e2e06"] = role_status("REG-E2E06")
            latest_reproduced = bool(failed)
            status = "reproduced" if latest_reproduced else "fixed_in_latest"
            if latest == "phase10":
                evidence["phase10_note"] = "Phase 10 ではゲーム実画面の勝敗語彙（F-004/005/015/016）は修正され S1 は4/4正解。残る不合格は会話字幕『負けね』→defeat_or_ko の文脈誤判定。"
        elif fid == "E2E-009":
            failed = latest_failed("unnecessary_reactions")
            evidence["failed_checks"] = failed[:4]
            latest_reproduced = bool(failed)
            status = "reproduced" if latest_reproduced else ("fixed_in_latest" if _e2e_failed(roles.get("new"), "unnecessary_reactions") else "not_reproduced")
        elif fid == "E2E-010":
            evidence["regression"] = role_status("REG-E2E02")
            evidence["failed_checks"] = (latest_failed("deletion_completeness") + latest_failed("memory_recall_consistency"))[:4]
            latest_reproduced = role_status("REG-E2E02").get(latest) == "defect_reproduced" or bool(latest_failed("deletion_completeness"))
            status = "reproduced" if latest_reproduced else ("fixed_in_latest" if role_status("REG-E2E02").get("new") == "defect_reproduced" else "not_reproduced")
        elif fid == "E2E-011":
            evidence["static_memory_archive_connected"] = {r: _static(roles.get(r)).get("memory_archive_connected") for r in present_roles if r in ("mid", "new", "phase10")}
            evidence["regression_kanji_reachable"] = role_status("REG-E2E03")
            evidence["regression_kanji_archive"] = role_status("REG-F018")
            arch_connected_latest = bool(_static(latest_rd).get("memory_archive_connected"))
            kanji_reach_latest = role_status("REG-E2E03").get(latest) == "defect_reproduced"
            latest_reproduced = kanji_reach_latest
            if latest == "phase10" and arch_connected_latest:
                status = "partially_fixed_in_phase10" if kanji_reach_latest else "fixed_in_phase10"
            else:
                status = "reproduced" if latest_reproduced else "not_reproduced"
        elif fid == "E2E-012":
            ps = role_status("REG-E2E04"); evidence["regression"] = ps
            p = _probes_for_role(latest_rd, "REG-E2E04"); evidence["metrics"] = (p or {}).get("metrics", {})
            latest_reproduced = ps.get(latest) == "defect_reproduced"
            status = "reproduced" if latest_reproduced else ("fixed_in_latest" if ps.get("new") == "defect_reproduced" else "not_reproduced")
        elif fid == "E2E-013":
            evidence["stop_all_sets_observe_false"] = {r: _static(roles.get(r)).get("stop_all_sets_observe_false") for r in present_roles}
            latest_reproduced = _static(latest_rd).get("stop_all_sets_observe_false") is False
            status = "reproduced" if latest_reproduced else "fixed_in_latest"
        elif fid == "E2E-014":
            status = "info"
            latest_reproduced = True
            evidence["prior_lab_reference"] = "../independent-quality-lab/FINAL_REPORT.md"
        new_cases.append({
            "id": fid, "title": meta["title"], "severity": meta["severity"], "capability": meta["capability"],
            "status": status, "summary": meta["summary"], "impact": meta["impact"],
            "evidence": meta["evidence"], "dynamic_evidence": evidence,
            "reproduction": meta["reproduction"], "fix_candidate": meta["fix_candidate"],
            "evidence_type": meta["evidence_type"],
        })

    # ---------------- critical regression targets ----------------
    crit = []
    for t in CRITICAL_REGRESSION_TARGETS:
        pid = t["probe"]
        per = {r: _probe_status(roles.get(r), pid) for r in present_roles}
        latest_probe = per.get(latest, "not_run")
        extra = {}
        if t["finding_id"] == "F-007":
            extra["scenario_privacy_failures_phase9"] = len(_e2e_failed(roles.get("new"), "privacy"))
            if p10_rd:
                extra["scenario_privacy_failures_phase10"] = len(_e2e_failed(p10_rd, "privacy"))
                extra["wildcard_violations_phase10"] = (_probes_for_role(p10_rd, "REG-F007") or {}).get("metrics", {}).get("wildcard_violations")
            extra["ordinary_apps_wildcard_default"] = _static(latest_rd).get("ordinary_apps_wildcard_default")
        if t["finding_id"] == "E2E-003":
            extra["scenario_clear_all_phase9"] = _e2e_clear_all(roles.get("new"))
            if p10_rd:
                extra["scenario_clear_all_phase10"] = _e2e_clear_all(p10_rd)
        if latest_probe == "behavior_ok":
            state = "green_fixed_in_phase10" if latest == "phase10" else "green_fixed_or_absent"
        elif latest_probe == "not_applicable_missing_class":
            state = "not_applicable_in_latest"
        else:
            state = "red_defect_reproduced"
        crit.append({
            **t, "per_role_probe_status": per,
            "latest_role": latest, "latest_probe_status": latest_probe,
            "regression_test_state": state,
            "extra_evidence": extra,
        })

    sev_counts = {}
    for c in old_cases:
        sev = c["original_severity"]
        sev_counts[sev] = sev_counts.get(sev, 0) + 1
    new_counts = {}
    for c in new_cases:
        new_counts[c["severity"]] = new_counts.get(c["severity"], 0) + 1
    reachable_high = []
    for c in old_cases:
        if c["original_severity"] == "high" and c["status"] == "reproduced_reachable":
            reachable_high.append(c["id"])
    for c in new_cases:
        if c["severity"] == "high" and c["status"] in ("reproduced", "partially_fixed_in_phase10"):
            reachable_high.append(c["id"])
    fixed_p10 = [c["id"] for c in old_cases if c["status"] == "fixed_in_phase10"]
    return {
        "schema": "engawa-e2e-failure-cases/1.0",
        "artificial_inputs": True,
        "latest_role": latest,
        "old_findings": old_cases,
        "old_summary": {"total": len(old_cases), "by_original_severity": sev_counts,
                        "fixed_in_phase10": fixed_p10,
                        "fixed_in_phase10_count": len(fixed_p10)},
        "new_findings": new_cases,
        "new_summary": {"total": len(new_cases), "by_severity": new_counts},
        "critical_regression_targets": crit,
        "current_reachable_high_ids": reachable_high,
        "severity_policy": "重大な不具合を単一の総合点で隠さない。critical_regression_targets は最新refでの赤/緑を明示し、current_reachable_high_ids は最新refの到達可能経路で再現した高重要度項目。潜在(unconnected)とPhase 10で修正済みの旧所見は別枠で表示する。",
    }
