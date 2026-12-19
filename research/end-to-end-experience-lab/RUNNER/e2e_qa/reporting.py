# -*- coding: utf-8 -*-
"""Generate Markdown reports, FAILURE_CASES.json, comparison CSV and dashboard data from results."""
from __future__ import annotations

import csv
import json
from collections import Counter
from pathlib import Path

from .config import (ARTIFICIAL_NOTICE, CRITICAL_REGRESSION_TARGETS, EVIDENCE_LABELS, LAB_VERSION,
                     STATUS_LABELS, UNVERIFIED_DEVICE_ITEMS)
from .util import write_json

ROLE_ORDER = ["old", "mid", "new", "phase10"]
ROLE_LABELS = {"old": "main (旧)", "mid": "Phase 8 (中間)", "new": "Phase 9 (新)", "phase10": "Phase 10"}
STATUS_SHORT = {
    "reachable": "到達可能",
    "reachable_if_enabled": "設定有効化で到達",
    "research_or_test_only": "研究/テストのみ",
    "unconnected": "未接続",
    "disabled": "無効化",
    "mock_only": "モックのみ",
    "absent": "N/A(未実装)",
}
SEV_LABEL = {"high": "高", "medium": "中", "low": "低", "info": "情報"}


def _role_name(role: str) -> str:
    return ROLE_LABELS.get(role, role)


def _cell(v) -> str:
    return str(v).replace("|", "\\|").replace("\n", " ")


def generate_csv(results: dict, out_path: Path) -> None:
    rows = []
    roles = results["roles"]
    feature_names = []
    for r in ("old", "mid", "new", "phase10"):
        if r in roles:
            for k in (roles[r].get("execution_path") or {}):
                if k not in feature_names:
                    feature_names.append(k)
    for f in feature_names:
        for role in ROLE_ORDER:
            if role not in roles:
                continue
            st = (roles[role].get("execution_path") or {}).get(f)
            rows.append(["execution_path", f, role, roles[role]["commit"][:12],
                         st["status"] if st else "not_analysed",
                         "static_analysis", (st["notes"] if st else "")])
    for role in ("old", "mid", "new", "phase10"):
        if role not in roles:
            continue
        agg = (roles[role].get("e2e") or {}).get("aggregate") or {}
        if not roles[role].get("e2e", {}).get("evaluation_available"):
            rows.append(["e2e", "evaluation", role, roles[role]["commit"][:12], "not_evaluated", "static_analysis",
                         "product pure-Java v3 pipeline absent in this ref"])
            continue
        rows.append(["e2e", "hard_checks_passed", role, roles[role]["commit"][:12],
                     f"{agg.get('hard_checks_passed')}/{agg.get('hard_checks_total')}", "measured_jvm_on_real_media", ""])
        io = agg.get("important_event_outcome", {})
        rows.append(["e2e", "outcome_capture_rate", role, roles[role]["commit"][:12],
                     io.get("capture_rate"), "measured_jvm_on_real_media+authored_oracle", str(io.get("results"))])
        un = agg.get("unnecessary_reactions", {})
        rows.append(["e2e", "unnecessary_reactions", role, roles[role]["commit"][:12],
                     f"windows_violated={un.get('windows_violated')}/{un.get('windows')}; body={un.get('total_body_events_in_windows')}",
                     "measured_jvm_on_real_media+authored_oracle", str(un.get("by_source"))])
        bl = agg.get("body_reaction_latency_ms", {})
        rows.append(["e2e", "body_latency_ms", role, roles[role]["commit"][:12],
                     f"min={bl.get('min')}; max={bl.get('max')}", "measured_jvm_on_real_media",
                     "JVM media timeline; excludes Android capture/OCR latency"])
        sp = agg.get("speech", {})
        rows.append(["e2e", "speech_events", role, roles[role]["commit"][:12],
                     f"{sp.get('total_events_evaluated')} per_min={sp.get('per_observed_minute')}",
                     "measured_jvm_on_real_media+scripted_llm_proxy", str(sp.get("suppression_reasons"))])
        intr = agg.get("interruptions", {})
        rows.append(["e2e", "interruptions", role, roles[role]["commit"][:12],
                     f"violated={intr.get('windows_violated')}/{intr.get('must_not_speak_windows')}",
                     "measured_jvm_on_real_media+authored_oracle", ""])
        mem = agg.get("memory", {})
        rows.append(["e2e", "recall_checks", role, roles[role]["commit"][:12],
                     f"{mem.get('recall_checks', {}).get('passed')}/{mem.get('recall_checks', {}).get('total')}",
                     "measured_jvm_on_real_media+authored_oracle", ""])
        rows.append(["e2e", "fact_checks", role, roles[role]["commit"][:12],
                     f"{mem.get('fact_checks', {}).get('passed')}/{mem.get('fact_checks', {}).get('total')}",
                     "measured_jvm_on_real_media+authored_oracle", ""])
        rows.append(["e2e", "privacy_violations", role, roles[role]["commit"][:12],
                     len(agg.get("privacy", {}).get("violations", [])), "measured_jvm+static_analysis", ""])
        dele = agg.get("deletion", {})
        rows.append(["e2e", "deletion_checks", role, roles[role]["commit"][:12],
                     f"{dele.get('checks_passed')}/{dele.get('checks_total')}",
                     "measured_jvm_on_real_media+authored_oracle", str(dele.get("failures"))[:240]])
        rows.append(["e2e", "restart_recovery", role, roles[role]["commit"][:12],
                     str([r.get("passed") for r in agg.get("restart_recovery", [])]),
                     "measured_jvm_on_real_media", ""])
        rows.append(["e2e", "external_api_calls_executed", role, roles[role]["commit"][:12], 0,
                     "policy", "paid API / external network calls = 0"])
        rows.append(["e2e", "jvm_cpu_ms", role, roles[role]["commit"][:12],
                     agg.get("cpu_ram_jvm", {}).get("scenario_cpu_ms_sum"), "measured_jvm",
                     "JVM only (not Android CPU/PSS)"])
    latest_role = results["failures"].get("latest_role", "new")
    for c in results["failures"]["old_findings"]:
        for role in ("old", "mid", "new", "phase10"):
            if role not in roles:
                continue
            per = c["per_role"].get(role, {})
            rows.append(["old_finding", c["id"] + " " + c["title"], role, roles[role]["commit"][:12],
                         f"{per.get('probe_status')} (latest={c['status']} / reachability={c['reachability']})",
                         "measured_jvm+static_analysis", c["reevaluation"]])
    for c in results["failures"]["new_findings"]:
        rows.append(["new_finding", c["id"] + " " + c["title"], "all", "-",
                     f"{c['severity']}:{c['status']}", c["evidence_type"], c["summary"]])
    out_path.parent.mkdir(parents=True, exist_ok=True)
    with open(out_path, "w", newline="", encoding="utf-8-sig") as f:
        w = csv.writer(f)
        w.writerow(["record_type", "item", "role", "commit", "value", "evidence_type", "notes"])
        w.writerows(rows)


def generate_execution_audit_md(results: dict) -> str:
    roles = results["roles"]
    avail = [r for r in ROLE_ORDER if r in roles]
    lines = ["# EXECUTION_PATH_AUDIT — 実行経路・到達可能性の監査", "",
             "- 評価日: 2026-12-19 (JST) / ラボ版 v1.0.0",
             "- 対象 ref: " + " / ".join(f"{_role_name(r)} `{roles[r]['commit'][:12]}`" for r in avail),
             "- 証拠区分: 静的解析（製品ソースの呼び出しグラフ・設定UI・Manifest）。実機・実APIは未検証。",
             "- 入力はすべて人工データ。製品コード・既存テスト・他ブランチは無変更（git archiveの読み取り専用抽出）。", "",
             "## 1. 判定基準", "",
             "| 記号 | 状態 | 意味 |", "| --- | --- | --- |"]
    for k, v in STATUS_LABELS.items():
        lines.append(f"| `{k}` | {v} | 本ラボの判定基準 |")
    lines += ["", "## 2. 機能×バージョン到達可能性マトリクス（必須15機能＋補助）", ""]
    feature_order = []
    for r in avail:
        for k in (roles[r].get("execution_path") or {}):
            if k not in feature_order:
                feature_order.append(k)
    labels = {
        "screen_recognition": "画面認識", "ocr": "OCR", "vad": "VAD", "asr": "ASR(再生音)",
        "acoustic_classification": "音響分類", "memory_save": "記憶保存", "memory_recall": "記憶検索",
        "personality": "人格", "emotion": "感情", "conversation": "会話", "api_request": "API要求",
        "body_reaction": "身体反応", "restart": "再起動", "deletion": "削除", "battery_control": "電池/熱制御",
        "playback_audio_capture": "再生音キャプチャ", "user_voice_input": "ユーザー音声入力(OS STT)",
        "v3_autonomy_engine": "自律人格v3エンジン", "memory_archive_phase9": "MemoryArchive(Phase9)",
        "audio_echo_guard": "AudioEchoGuard", "uncertainty_policy": "UncertaintyPolicy",
        "narrative_resume_reappearance_recall": "物語想起/再開/再登場",
        "episodic_memory_engine": "Episodic記憶エンジン(Phase10)",
        "personality_conversation_guard": "会話ガード/保留発話(Phase10)",
        "audio_pacing": "AudioPacing(Phase10)",
    }
    lines.append("| 機能 | " + " | ".join(_role_name(r) for r in avail) + " |")
    lines.append("| --- | " + " | ".join("---" for _ in avail) + " |")
    for f in feature_order:
        cells = []
        for r in avail:
            st = (roles[r].get("execution_path") or {}).get(f)
            if not st:
                cells.append("N/A")
            else:
                cells.append(f"`{st['status']}`<br>{STATUS_SHORT.get(st['status'], '')}")
        lines.append(f"| {labels.get(f, f)} (`{f}`) | " + " | ".join(cells) + " |")
    if "phase10" not in roles:
        lines.append("| Phase 10 | " + " | ".join("N/A（未公開: 全ref/履歴/タグに無し）" if r == avail[0] else "—" for r in avail) + " |")
    latest_audit_role = avail[-1]
    lines += ["", f"## 3. 機能別の詳細・根拠（最新={_role_name(latest_audit_role)} / 旧refとの差）", ""]
    for f in feature_order:
        lines.append(f"### {labels.get(f, f)} (`{f}`)")
        seen = set()
        for r in avail:
            st = (roles[r].get("execution_path") or {}).get(f)
            if not st or st["notes"] in seen:
                continue
            seen.add(st["notes"])
            lines.append(f"- **{_role_name(r)}**: `{st['status']}` — {st['notes']}")
        # evidence from latest role that has it
        evs = []
        for r in reversed(avail):
            st = (roles[r].get("execution_path") or {}).get(f)
            if st and st.get("evidence"):
                evs = [(r, x) for x in st["evidence"]]
                break
        if evs:
            lines.append("  - 根拠: " + "; ".join(f"`{x['file']}:{x['line']}` {x['snippet'][:110]}" for _, x in evs[:4]))
        lines.append("")
    lines += ["## 4. 設定フラグの到達可能性（読み取り vs UI書き込み）", "",
              "UIから書き込めないフラグ、デバッグビルド限定フラグ、オンボーディング時のみ設定されるフラグを機械抽出した。", ""]
    for r in avail:
        fl = (roles[r].get("static") or {}).get("flags", {})
        lines.append(f"### {_role_name(r)}")
        ob = fl.get("onboarding_defaults", {})
        lines.append("- オンボーディング既定: " + ", ".join(f"{k}={v}" for k, v in ob.items() if v is not None))
        lines.append("- UI書き込みなし（読むだけ）: `" + "`, `".join(fl.get("read_only_flags", [])) + "`")
        lines.append("- DEBUG開発者設定のみ: `" + "`, `".join(fl.get("debug_only_flags", [])) + "`")
        lines.append("- オンボーディング時のみ書き込み: `" + "`, `".join(fl.get("onboarding_only_flags", [])) + "`")
        important = ["extract", "screenCandidates", "workTitle", "narrativeMemory", "ordinaryApps", "yamnet", "playbackWords",
                     "sampleViewing", "ocrChinese", "shareContext", "speakProactive", "researchPerceptionModules", "legacyCompanion"]
        rows = []
        for k in important:
            rec = (fl.get("flags", {}) or {}).get(k)
            if not rec:
                continue
            writers = "; ".join(f"{w['file']}:{w['line']}({w['method']}/{w['kind']})" for w in rec.get("writers", [])[:3])
            rows.append(f"| `{k}` | `{rec['classification']}` | {writers or '—'} |")
        if rows:
            lines += ["", "| フラグ | 分類 | UI書き込み箇所 |", "| --- | --- | --- |"] + rows
        lines.append("")
    lines += ["## 5. 呼び出しグラフ・配線の機械検査結果", ""]
    facts_keys = ["legacy_only_evaluate_calls", "presence_requires_autonomous", "echo_mic_false_constant", "echo_decision_consumed",
                  "microphone_capture_present", "memory_archive_connected", "uncertainty_connected", "work_title_debug_only",
                  "extract_never_written", "screen_candidates_debug_only", "ordinary_apps_wildcard_default", "onboarding_sets_mode",
                  "stop_all_sets_observe_false", "reappearance_v3_wired", "take_resume_v3_wired", "narrative_context_v3_wired"]
    lines.append("| 検査項目 | " + " | ".join(_role_name(r) for r in avail) + " |")
    lines.append("| --- | " + " | ".join("---" for _ in avail) + " |")
    for k in facts_keys:
        cells = []
        for r in avail:
            v = ((roles[r].get("static") or {}).get("facts") or {}).get(k)
            cells.append("—" if v is None else str(v))
        lines.append(f"| `{k}` | " + " | ".join(cells) + " |")
    lines += ["", f"### 主要な呼び出し箇所（最新={_role_name(latest_audit_role)}）", ""]
    cg = (roles.get(latest_audit_role, {}).get("static") or {}).get("call_graph", {})
    if cg:
        ma = cg.get("memory_archive", {})
        lines.append(f"- `Store.memoryArchive()` のStore外呼び出し: **{len(ma.get('callers_outside_store', []))} 件**（未接続={not ma.get('connected')}）")
        if ma.get("mark_deleted_fallback"):
            lines.append("  - 削除時のみ `MemoryArchive.markDeleted` が呼ばれる: " + "; ".join(f"`{h['file']}:{h['line']}`" for h in ma["mark_deleted_fallback"][:2]))
        ae = cg.get("audio_echo", {})
        lines.append("- `AudioEchoGuard.Inputs(false, ...)` 固定呼び出し: " + ("; ".join(f"`{h['file']}:{h['line']}` {h['snippet'][:80]}" for h in ae.get("inputs_mic_false_call", [])) or "なし"))
        lines.append("- `echoDecision()/echoSummary()` の参照（定義以外）: " + (", ".join(f"`{h['file']}:{h['line']}`" for h in ae.get("decision_consumed_outside_playback", [])[:4]) or "なし（未消費）"))
        lp = cg.get("legacy_path", {})
        if lp.get("present"):
            lines.append(f"- `MuseOverlay.evaluate()` 行 {lp.get('evaluate_line')} / `if (autonomous())` 行 {lp.get('autonomous_early_return_line')}: "
                         f"takeResume={[(h['line'], h.get('inside_legacy_after_autonomous_return')) for h in lp.get('takeResume_calls', [])]}, "
                         f"reappearance={[(h['line'], h.get('inside_legacy_after_autonomous_return')) for h in lp.get('reappearance_calls', [])]}, "
                         f"context={[(h['line'], h.get('inside_legacy_after_autonomous_return')) for h in lp.get('narrative_context_calls', [])]}")
        do = cg.get("deletion_order", {})
        lines.append("- 全削除と onDestroy の順序（静的）: " + "; ".join(f"`{h['file']}:{h['line']}` {h['snippet'][:95]}" for h in do.get("muse_overlay_on_destroy", [])[:6]))
        lines.append("- `AutonomyHost.close/save`: " + "; ".join(f"`{h['file']}:{h['line']}` {h['snippet'][:95]}" for h in do.get("autonomy_close", [])[:4]))
    lf = (roles.get(latest_audit_role, {}).get("static") or {}).get("facts") or {}
    lfl = (roles.get(latest_audit_role, {}).get("static") or {}).get("flags") or {}
    lcg = (roles.get(latest_audit_role, {}).get("static") or {}).get("call_graph") or {}
    has_p10 = "phase10" in roles
    ma_conn = bool(lf.get("memory_archive_connected"))
    summary = ["", "## 6. 監査上の要点（要約・最新ref基準）", ""]
    if has_p10:
        summary.append("1. **Phase 10 で接続・修正された領域**: `CompanionMemory` が `Store.memoryArchive()` を呼び、`MemoryArchive`/`EpisodicMemoryEngine` が配線された（`memory_archive_connected="
                       + str(ma_conn) + "`）。`Rules.permittedPackage` の wildcard 機密除外、`PerceptionRules` の勝敗語彙・否定、`MemoryArchive` の tombstone、`UncertaintyPolicy`/`PersonaLines` 等は回帰プローブで behavior_ok（詳細は `REGRESSION_REPORT.md`）。")
        summary.append("2. **未接続のまま残る領域**: `AudioEchoGuard` は最新でも `micAvailable=false` 固定（`echo_mic_false_constant=" + str(lf.get("echo_mic_false_constant"))
                       + "`）・返り値未消費（`echo_decision_consumed=" + str(lf.get("echo_decision_consumed")) + "`）、マイクキャプチャ経路なし（`microphone_capture_present=" + str(lf.get("microphone_capture_present")) + "`）。"
                       "`NarrativeMemory.context()/takeResume()/reappearance()` と `workTitle` 自動提案は最新でも legacy `evaluate()` の `if (autonomous()) return;` より後（`legacy_only_evaluate_calls=" + json.dumps(lf.get("legacy_only_evaluate_calls") or {}, ensure_ascii=False) + "`）。")
    else:
        summary.append("1. **Phase 9 の主要新機能の一部は本番未接続**: `MemoryArchive`/`MemorySalientIndex` は本番呼び出し0件、`UncertaintyPolicy` は未使用ヘルパーからのみ参照。`AudioEchoGuard` は `micAvailable=false` 固定でヒステリシス分岐に入らず、返り値も未消費。")
        summary.append("2. **v3実行経路とlegacy経路の断絶**: `NarrativeMemory.context()` / `takeResume()` / `reappearance()` / `workTitle` 自動提案は `evaluate()` の `if (autonomous()) return;` より後（legacy専用）。既定 mock か隠し設定 `legacyCompanion` でしか動かない。")
    summary.append(f"3. **既定のプライバシー設定**: 最新refの新規オンボーディングは `ordinaryApps` wildcard 既定=`{lf.get('ordinary_apps_wildcard_default')}`、observe/audioContext を既定ON。rules の wildcard 機密除外は `Rules.permittedPackage` の回帰プローブ（`REG-F007`）で確認。main は allow リスト既定空で wildcard なし。")
    ro = lfl.get("read_only_flags", [])
    summary.append(f"4. **通常UIから書けない設定（最新ref）**: UI書き込みなしフラグ=`{ro}`、デバッグ限定=`{lfl.get('debug_only_flags', [])}`、オンボーディング時のみ=`{lfl.get('onboarding_only_flags', [])}`。`extract_never_written={lf.get('extract_never_written')}`, `work_title_debug_only={lf.get('work_title_debug_only')}`, `screen_candidates_debug_only={lf.get('screen_candidates_debug_only')}`。")
    summary.append(f"5. **停止と削除（最新ref）**: `stopAll` が observe/audioContext を false にする=`{lf.get('stop_all_sets_observe_false')}`。全削除後の `AutonomyHost.close` 遅延保存による `autonomy:v3` 再作成は最新でも回帰 `REG-E2E07` / S8 で再現（`REGRESSION_REPORT.md`）。")
    summary.append("6. **未検証（実機）**: ML Kit OCR、SenseVoice/Silero/YAMNetネイティブ、AudioPlaybackCapture/MediaProjection、実マイク/AEC、描画/FPS/発熱/電池/PSS、実Android SQLite（Phase 10の `EpisodicMemoryEngine`/`AndroidSqliteStore` 含む）、実LLM API、既存Gradleテスト。Phase 10固有の `PersonalityLayer`/`PendingSpeechQueue`/`ConversationGuard`/`AudioPacing` は静的監査のみ。")
    summary.append("")
    lines += summary
    return "\n".join(lines)


def generate_e2e_md(results: dict) -> str:
    roles = results["roles"]
    ev = results["e2e_inputs_summary"]
    lines = ["# E2E_SCENARIO_REPORT — 実メディア共同体験シナリオ評価", "",
             "- 評価日: 2026-12-19 (JST) / ラボ版 v1.0.0",
             "- 証拠区分: **実測(JVM・実メディア)**。実PNG画素（640×360）と実16kHz PCM WAVを製品純Javaコードで処理した。",
             "- **代理の明示**: OCRテキストは著者作のOCR/字幕代理、ASRテキストは著者作の発話代理、YAMNet音響ラベルは代理、LLMは固定スクリプト応答代理（有料API/外部通信0回）。",
             "- **AndroidホストはJVMアダプタ**: MuseOverlay/AutonomyHost/PlaybackService/ML Kit/SenseVoice/YamNet/SileroネイティブはJVMで動かないため、記録された呼び出し順序をアダプタで再現。詳細は `RUNNER/CALL_MAPPING.md`。",
             "- **オラクルは著者作成**: メディア脚本と人間向けルーブリックから作成し、製品の閾値や出力はコピーしていない。**人手GTではない**（人手確認・評価者実施は未完了）。",
             "- 入力はすべて架空（作品・人物・パッケージ・記憶）。メディアはCC0（自作・合成音、第三者の映像/音声/音声合成なし）。", "",
             "## 1. メディアパック", "",
             f"- クリップ数: {ev.get('clips')} / PNG: {ev.get('pngs')} / WAV: {ev.get('wavs')} / 字幕: {ev.get('subtitle_files')}",
             "- 作品: ゲーム『星灯りの塔』 / アニメ『風待ちの図書館 第3話』 / 読書『静かなページ 第4章』 / 物理『運動量保存則』 / 英語クイズ / 雑談・機密画面（架空）",
             "- 意図的に含む現実的入力: 敗北複合表示（K.O.+YOU LOSE）、曖昧K.O.、逆転勝利(BOSS DEFEATED)、誤字幕（海 vs 金庫）、会話字幕の勝敗語（負けね）、突然音（爆発/扉/警報：実WAV）、同一静的リザルト反復、画面オフ/取得失敗、機密アプリ切替、通信断、熱制限。", "",
             "## 2. バージョン別サマリー", "",
             "| 指標 | " + " | ".join(_role_name(r) for r in ("old", "mid", "new", "phase10") if r in roles) + " |",
             "| --- | " + " | ".join("---" for r in ("old", "mid", "new", "phase10") if r in roles) + " |"]
    def row(label, fn):
        cells = []
        for r in ("old", "mid", "new", "phase10"):
            if r not in roles:
                continue
            e = roles[r].get("e2e") or {}
            if not e.get("evaluation_available"):
                cells.append("N/A（対象クラス未実装）")
            else:
                cells.append(str(fn(e)))
        lines.append(f"| {label} | " + " | ".join(cells) + " |")
    row("評価シナリオ数", lambda e: e["aggregate"]["scenarios_evaluated"])
    row("ハードチェック合格", lambda e: f"{e['aggregate']['hard_checks_passed']}/{e['aggregate']['hard_checks_total']}")
    row("重要イベント（勝敗）捕捉率", lambda e: f"{e['aggregate']['important_event_outcome']['capture_rate']} ({e['aggregate']['important_event_outcome']['results']})")
    row("不要反応ウィンドウ違反", lambda e: f"{e['aggregate']['unnecessary_reactions']['windows_violated']}/{e['aggregate']['unnecessary_reactions']['windows']} / body計{e['aggregate']['unnecessary_reactions']['total_body_events_in_windows']}")
    row("身体反応遅延 (JVM内, ms)", lambda e: f"min={e['aggregate']['body_reaction_latency_ms']['min']}, max={e['aggregate']['body_reaction_latency_ms']['max']}")
    row("発言回数 / 観測分", lambda e: f"{e['aggregate']['speech']['total_events_evaluated']} / {e['aggregate']['speech']['per_observed_minute']}/min")
    row("割り込み（禁止窓での発言）", lambda e: f"{e['aggregate']['interruptions']['speech_in_windows']}件 / 窓違反{e['aggregate']['interruptions']['windows_violated']}")
    row("想起チェック", lambda e: f"{e['aggregate']['memory']['recall_checks']['passed']}/{e['aggregate']['memory']['recall_checks']['total']}")
    row("事実・保留チェック", lambda e: f"{e['aggregate']['memory']['fact_checks']['passed']}/{e['aggregate']['memory']['fact_checks']['total']}")
    row("プライバシー違反", lambda e: len(e['aggregate']['privacy']['violations']))
    row("削除チェック", lambda e: f"{e['aggregate']['deletion']['checks_passed']}/{e['aggregate']['deletion']['checks_total']}")
    row("再起動回復", lambda e: [x.get('passed') for x in e['aggregate']['restart_recovery']])
    row("モデル外部呼び出し実行", lambda e: 0)
    e2e_latest = next((r for r in ("phase10", "new", "mid", "old") if r in roles and (roles[r].get("e2e") or {}).get("evaluation_available")), "new")
    lines += ["", "> **重要**: シナリオS1/S2のE2Eは、有料APIを使わず固定スクリプト化LLM応答プロキシでv3決定経路を動かした。実LLMの会話品質・実機のOCR/ASR/描画性能は未検証。", "",
              f"## 3. シナリオ別詳細（最新={_role_name(e2e_latest)}）", ""]
    new_e2e = (roles.get(e2e_latest, {}).get("e2e") or {})
    for s in new_e2e.get("scenarios", []):
        lines.append(f"### {s['id']} — {s.get('title')}")
        lines.append(f"- 状態: **{s.get('status')}** / ハードチェック {s.get('hard_checks_passed')}/{s.get('hard_checks_total')} / 証拠: `{s.get('evidence_type')}`")
        m = s.get("metrics", {})
        if m.get("outcome_expectations"):
            lines.append("- 勝敗期待:")
            lines.append("  | t(ms) | 期待 | 製品 | 結果 | ラベル |")
            lines.append("  | ---: | --- | --- | --- | --- |")
            for o in m["outcome_expectations"]:
                lines.append(f"  | {o['t_ms']} | {o['expected']} | {o['actual']} | {o['result']} | {_cell(o.get('label'))} |")
        if m.get("body_latency_events"):
            lines.append("- 突然音の身体反応: " + "; ".join(f"{x['id']}: SoundWindow検出={x['sound_window_detected']}, 遅延={x['latency_ms']}ms, pass={x['pass']}" for x in m["body_latency_events"]))
        if m.get("unnecessary_reaction_windows"):
            for w in m["unnecessary_reaction_windows"]:
                lines.append(f"- 不要反応窓 {w['window']} ({w['reason']}): body={w['body_count']} (max {w['max_body']}), speech={w['speech_count']} (max {w['max_speech']}), observations={w.get('observations')} (max {w.get('max_observations')}) -> **{'pass' if w['pass'] else 'FAIL'}**")
                if not w["pass"] and w.get("body_events"):
                    lines.append("  - 反応内訳: " + ", ".join(f"t={b['t_ms']} {b.get('source')}:{b.get('animation')}({b.get('tier')})" for b in w["body_events"][:8]))
        if m.get("must_not_speak_windows") is not None:
            bad = [w for w in m["must_not_speak_windows"] if not w["pass"]]
            lines.append(f"- 発言禁止窓での割り込み: 違反 {len(bad)} / {len(m['must_not_speak_windows'])}" + ("" if not bad else " → " + str(bad)))
        if m.get("speech"):
            sp = m["speech"]
            lines.append(f"- 発言: {sp.get('speech_count')}件 / 抑制理由={sp.get('suppression_reasons')} / review={sp.get('review_codes')} / LLM proxy={sp.get('llm_proxy')}")
        if m.get("subtitle_contradiction"):
            sc = m["subtitle_contradiction"]
            lines.append(f"- 字幕/音声矛盾: 製品が競合検出={sc.get('product_flagged_any')} (OCR={sc.get('ocr')} / 発話={sc.get('spoken')})")
        for r in m.get("recall_checks", []):
            if "passed" in r:
                lines.append(f"- 想起 `{r['probe_id']}`: {'pass' if r['passed'] else 'FAIL'} (contain={r.get('contain_ok')}, not_contain={r.get('not_contain_ok')}; 抜粋: {_cell(r.get('preview','')[:110])})")
        for fe in m.get("fact_expectations", []):
            lines.append(f"- 事実/保留: value={fe.get('value','')} statuses={fe.get('statuses', fe.get('in_facts'))} -> {'pass' if fe.get('passed') else 'FAIL'} {fe.get('note','')}")
        if m.get("privacy_checks"):
            for p in m["privacy_checks"]:
                lines.append(f"- プライバシー {p.get('kind')}: pass={p.get('passed')} " + (f"captured={p.get('captured')} app={p.get('app')}" if p.get("kind") == "frame_capture" else f"violations={p.get('violations')}"))
        if m.get("clear_all"):
            ca = m["clear_all"]
            lines.append(f"- 全削除後の残存キー: {ca.get('keys_after')} -> {'pass' if ca.get('passed') else 'FAIL'}")
        if m.get("resume"):
            rr = m["resume"]
            lines.append(f"- 長期不在再開: resume_ready={rr.get('resume_ready')}, v3経路で配信={rr.get('delivered_by_v3_path')} -> {'pass' if rr.get('pass') else 'FAIL'}")
        if m.get("reappearance"):
            ra = m["reappearance"]
            lines.append(f"- 人物再登場: v3経路で配線={ra.get('wired_in_v3_path')} -> {'pass' if ra.get('pass') else 'FAIL'}")
        if m.get("restart"):
            rs = m["restart"]
            lines.append(f"- 再起動回復: {rs.get('restart')} -> {'pass' if rs.get('passed') else 'FAIL'}")
        if s.get("failed_checks"):
            lines.append("- **不合格チェック**:")
            for f in s["failed_checks"]:
                lines.append(f"  - `{f['name']}`: {_cell(str(f['detail'])[:320])}")
        lines.append("")
    lines += ["## 4. 指標の定義・証拠区分", "",
              "- 重要イベント捕捉率: 著者オラクルの勝敗期待（敗北/勝利/曖昧/会話字幕はNONE）に対する製品 outcome_rule/packet event_type の一致率。捕捉・見逃し・逆転・誤発火・保留を分けて表示。",
              "- 不要な反応回数: 同一静的結果画面・敗北画面・画面オフ・熱制限中の身体反応（IDLE以外的presence/reflex/engine decision）と発言の数。",
              "- 身体反応開始遅延: 実WAVの突然音（爆発/扉/警報）のオラクル時刻から、SoundWindow実測のsalient/身体反応までの仮想メディア時間。JVM 1fpsサンプル＋ホストアダプタであり、Androidの取得/OCR/ネイティブ遅延は含まない。",
              "- 発言開始遅延・発言頻度・抑制理由: スクリプト化LLM代理で生成されたv3決定の発言時刻・回数・decision_reason/review_code/抑制理由。実LLMの発言頻度ではない。",
              "- ユーザーへの割り込み: 作中ダイアログ・ユーザー発話・読書/勉強集中・画面オフの各窓での自発発言数。",
              "- 会話の重複: 完全一致発言数と CoViewingDirector review code（監査対象）。",
              "- 過去の記憶との整合／誤記憶／保留: 著者オラクルの想起期待文字列、Fact status（OBSERVED等）、訂正・矛盾後の期待。",
              "- プライバシー違反: wildcard許可で機密パッケージが許可された件数と、機密画面がcaptured=trueになった件数。",
              "- 記憶削除の完全性: 単一記憶削除後・再起動後・作品削除後・全削除後の想起/永続キー。",
              "- 再起動回復: 永続化ストアから NarrativeMemory/AutonomyEngine を新インスタンスで再構築し、想起・状態が回復したか。",
              "- CPU/RAM/モデル呼び出し: JVMのシナリオCPU時間・永続化バイト数・engine think/reflect呼び出し回数、外部API実行0回。**Android CPU/PSS・電池・発熱ではない。**", ""]
    return "\n".join(lines)


def generate_regression_md(results: dict) -> str:
    roles = results["roles"]
    failures = results["failures"]
    roles_tbl = [r for r in ("old", "mid", "new", "phase10") if r in roles]
    latest = failures.get("latest_role", "new")
    lines = ["# REGRESSION_REPORT — 旧15件の再評価と重大4件の回帰テスト", "",
             "- 評価日: 2026-12-19 (JST) / ラボ版 v1.0.0",
             "- 旧ラボ `research/independent-quality-lab` の発見15件（F-001〜F-019）を、同じ製品クラスに対して再実行＋現在の実行経路で再評価した。",
             "- 重大4件の回帰ターゲット（前回重大3件＋本ラボ最高影響の新規E2E欠陥）を常設テスト化。**すべての15件は個別に再評価可能**。",
             f"- Phase 10 が存在する場合は同一ランナー・同一プローブで再評価する（最新評価対象: {_role_name(latest)}）。",
             "- 証拠区分: 実測(JVM: 反射ベース回帰ハーネス) + 静的解析（配線・到達可能性）。", "",
             "## 1. 重大4件の回帰テスト（CRITICAL REGRESSION SUITE）", "",
             "| ID | 対象 | プローブ | " + " | ".join(_role_name(r) for r in roles_tbl) + " | 最新判定 | 追加根拠 |",
             "| --- | --- | --- | " + " | ".join("---" for _ in roles_tbl) + " | --- | --- |"]
    for c in failures["critical_regression_targets"]:
        per = c.get("per_role_probe_status", {})
        extra = c.get("extra_evidence", {})
        extra_s = ", ".join(f"{k}={str(v)[:140]}" for k, v in extra.items() if v not in (None, [], ""))
        lines.append(f"| {c['id']} | **{c['finding_id']}** {_cell(c['title'])} | `{c['probe']}` | " +
                     " | ".join(per.get(r, "—") for r in roles_tbl) +
                     f" | `{c['regression_test_state']}` | {_cell(extra_s[:260])} |")
    lines += ["", "> 回帰テストは「望ましい製品挙動が成立すれば緑、欠陥が再現すれば赤」で判定する。`green_fixed_in_phase10` は Phase 10 で修正が確認できたことを示す。`red_defect_reproduced` は最新refでも未修正である。",
              "> 前回報告の重大は3件（F-001/F-002/F-007）だったため、4件目は本ラボが新規検出した最高影響の **E2E-003（全削除後のautonomy:v3再作成）** を重大回帰対象に追加した。旧15件すべてと新規所見も同じランナーで毎回実行される。", "",
              "## 2. 旧15件の再評価（クラス実測＋到達可能性）", "",
              "| ID | 旧重大度 | タイトル | クラス再現 (" + "/".join("main" if r == "old" else "P8" if r == "mid" else "P9" if r == "new" else "P10" for r in roles_tbl) + ") | 最新の到達性/状態 | 再評価 |",
              "| --- | --- | --- | --- | --- | --- |"]
    for c in failures["old_findings"]:
        per = c.get("per_role", {})
        cells = []
        for r in roles_tbl:
            p = per.get(r, {})
            st = p.get("probe_status", "—")
            cells.append("N/A" if st in ("not_applicable_missing_class", "role_not_present", "no_phase10_role") else st.replace("defect_reproduced", "再現").replace("behavior_ok", "正常"))
        lines.append(f"| {c['id']} | {SEV_LABEL.get(c['original_severity'], c['original_severity'])} | {_cell(c['title'])} | {' / '.join(cells)} | `{c['reachability']}` / `{c['status']}` | {_cell(c['reevaluation'])} |")
    lines += ["", f"## 3. JVM回帰プローブ詳細（最新={_role_name(latest)} / main・P8・P9列は `results/regression_probes.json`）", "",
              "| プローブ | 発見ID | 状態 | 合格/総数 | 主要実測 |", "| --- | --- | --- | --- | --- |"]
    new_rd = roles.get(latest, {})
    for p in (new_rd.get("regression") or {}).get("probes", []):
        metrics = p.get("metrics", {})
        short = json.dumps(metrics, ensure_ascii=False)[:150]
        lines.append(f"| `{p['id']}` | {p['finding_id']} | {p['status']} | {p.get('passed')}/{p.get('total')} | {_cell(short)} |")
    lines += ["", "## 4. 新規E2E所見（重要度順）", "",
              "| ID | 重大度 | 能力 | 状態 | タイトル |", "| --- | --- | --- | --- | --- |"]
    order = {"high": 0, "medium": 1, "low": 2, "info": 3}
    for c in sorted(failures["new_findings"], key=lambda x: order.get(x["severity"], 9)):
        lines.append(f"| {c['id']} | {SEV_LABEL.get(c['severity'], c['severity'])} | {c['capability']} | {c['status']} | {_cell(c['title'])} |")
    lines += ["", "## 5. 旧ラボ・Phase 9との比較メモ", "",
              "- 旧ラボは純Javaクラス単体のprobe（45 probe）と、製品規則に合わせた固定提案561シナリオで高得点を出した。",
              "- 本ラボは実PNG画素/WAV入力の8統合シナリオ、呼び出しグラフ静的監査、旧15件＋新規E2E 7プローブ（REG-E2E01〜07）の反射回帰プローブを追加し、"
              "『クラスでは動くが本番経路では未接続』『既定mockで実会話不能』『敗北→勝利アニメ』『削除後残存』を検出した。",
              "- Phase 9 では F-001/F-002 は前回重大だが未接続（潜在バグ）として回帰テストを保持し、Phase 10 では修正を確認した。"]
    if "phase10" in roles:
        p10_commit = roles["phase10"]["commit"][:12]
        old_fixed = [c["id"] for c in failures["old_findings"] if c["status"] == "fixed_in_phase10"]
        still = [c["id"] for c in failures["new_findings"] if c["status"] in ("reproduced", "partially_fixed_in_phase10")]
        crit_red = [c["finding_id"] for c in failures.get("critical_regression_targets", []) if str(c.get("regression_test_state", "")).startswith("red")]
        lf_old = next((c for c in failures["old_findings"] if c["id"] == "F-018"), None)
        f18_note = ""
        if lf_old and lf_old.get("status") != "fixed_in_phase10":
            f18_note = f" 旧F-018は依然 `{lf_old.get('status')}`（Phase 10でarchive側は改善したが到達可能なRules/MemoryRankの1漢字検索が失敗）。"
        lines.append(f"- **Phase 10 `{p10_commit}` の再評価**: 旧15件のうち {len(old_fixed)} 件が `fixed_in_phase10`（{', '.join(old_fixed)}）。"
                     f"一方、新規E2E所見の未修正は {', '.join(still)}。重大回帰ターゲットの最新で赤のものは {', '.join(crit_red) or 'なし'}（上表参照）。{f18_note}")
    else:
        lines.append("- Phase 10 は未公開。`--phase10-ref <SHA>` で同じ回帰・E2E・静的監査・レポートを再実行できる。")
    lines.append("")
    return "\n".join(lines)


def generate_final_report(results: dict) -> str:
    roles = results["roles"]
    failures = results["failures"]
    env = results["environment"]
    latest_role = failures.get("latest_role", "new")
    latest_label = _role_name(latest_role)
    new_hi = [c for c in failures["new_findings"] if c["severity"] == "high" and c["status"] in ("reproduced", "partially_fixed_in_phase10")]
    old_hi_reach = [c for c in failures["old_findings"] if c["original_severity"] == "high" and c["status"] == "reproduced_reachable"]
    old_hi_latent = [c for c in failures["old_findings"] if c["original_severity"] == "high" and "latent" in c["status"]]
    old_fixed_p10 = [c for c in failures["old_findings"] if c["status"] == "fixed_in_phase10"]
    old_other = [c for c in failures["old_findings"] if c["original_severity"] == "high" and c["status"] not in
                 ("reproduced_reachable", "fixed_in_phase10") and "latent" not in c["status"]]
    new_rd = roles.get("new", {})
    new_e2e = new_rd.get("e2e") or {}
    agg = new_e2e.get("aggregate") or {}
    lines = ["# FINAL_REPORT — Engawa End-to-End Shared Experience Evaluation Lab", "",
             "- 評価日: 2026-12-19 (JST) / ラボ版 v1.0.0",
             "- 独立評価担当として、製品コード・Android本体・他担当実装を変更せずに検証した。Gradle・エミュレーターは実行していない（競合回避）。",
             "- 有料API呼び出し **0回** / 封印評価データ（Astra） **未使用** / PC連携 **未使用**。",
             "- 証拠区分は常に明示: 実測(JVM)/実測(JVM・実メディア)/静的分析/代理(スクリプトLLM等)/未検証(実機)。**単一の総合点で重大な不具合を隠さない**。", "",
             "## 1. エグゼクティブ・サマリー", ""]
    phase10_meta = env.get("phase10", {})
    p10_exists = bool(phase10_meta.get("exists"))
    p10_evaluated = "phase10" in roles
    p10_sha = (env.get("refs", {}).get("phase10", {}) or {}).get("commit", "")[:12]
    p10_ref = phase10_meta.get("selected_ref") or phase10_meta.get("manual_ref") or ",".join(phase10_meta.get("branches", []))
    latest_rd = roles.get(latest_role, {})
    latest_agg = ((latest_rd.get("e2e") or {}).get("aggregate") or {})
    crit_targets = failures.get("critical_regression_targets", [])
    crit_red = [c for c in crit_targets if str(c.get("regression_test_state", "")).startswith("red")]
    crit_green = [c for c in crit_targets if c.get("regression_test_state") == "green_fixed_in_phase10"]
    summary = []
    summary.append(f"1. **評価対象**: main `{env['refs'].get('old', {}).get('commit', '')[:12]}` / Phase 8 `{env['refs'].get('mid', {}).get('commit', '')[:12]}` / Phase 9 `{env['refs'].get('new', {}).get('commit', '')[:12]}`。"
                   + (f"Phase 10 は `{p10_ref}` `{p10_sha or '(roles未評価)'}` として同一条件で評価した（評価中に公開された場合はそのSHAを記録）。"
                      if p10_evaluated else ("Phase 10 は存在する（" + str(p10_ref) + "）が roles に含まれないため未評価。`--phase10-ref <SHA>` で再実行が必要。"
                                             if p10_exists else "Phase 10 はリポジトリの全ref・履歴・タグに存在しない（未公開）。"))
                   + " 任意のSHAは `--phase10-ref <SHA>` で全評価を再実行できる。")
    summary.append(f"2. **最新（{latest_label}）で到達可能な高重要度問題** ({len(new_hi) + len(old_hi_reach)}件): " +
                   " / ".join([f"**{c['id']}** {c['title']}" for c in new_hi] + [f"**{c['id']}** {c['title']}" for c in old_hi_reach]) + "。"
                   "これらは総合点に埋め込まず、ダッシュボード上部の重大バナーと `FAILURE_CASES.json` の `current_reachable_high_ids` に列挙している。")
    if old_hi_latent:
        summary.append("3. **潜在的（未接続）**: " + ", ".join(f"**{c['id']}**（{c['reachability']}）" for c in old_hi_latent) +
                       "。クラス単体の欠陥は回帰テストで再現するが、現行の本番呼び出し経路からは到達しない。")
    else:
        summary.append("3. **旧高重要度の潜在バグ**: 最新refでは該当なし（Phase 10 で F-001/F-002 の回帰プローブが behavior_ok）。")
    if old_fixed_p10:
        summary.append(f"4. **{latest_label}で修正確認された旧所見** ({len(old_fixed_p10)}件): " +
                       ", ".join(f"**{c['id']}**" for c in old_fixed_p10) +
                       "。回帰プローブが behavior_ok になり、重大回帰ターゲットの一部も緑化した（詳細は `REGRESSION_REPORT.md`）。"
                       + (" 旧F-018は部分修正（REGRESSION_REPORT参照）。" if any(c["id"] == "F-018" and c["status"] != "fixed_in_phase10" for c in failures["old_findings"]) else ""))
    else:
        summary.append("4. **旧所見の修正確認**: 旧15件で behavior_ok に転じたものは該当なし（Phase 9時点の状態を維持）。")
    summary.append(f"5. **実メディアE2E（{latest_label}）**: 8シナリオのハードチェック {latest_agg.get('hard_checks_passed')}/{latest_agg.get('hard_checks_total')}。"
                   f"重要イベント（勝敗）捕捉率 {latest_agg.get('important_event_outcome', {}).get('capture_rate')} {latest_agg.get('important_event_outcome', {}).get('results')}。"
                   f"不要反応ウィンドウ違反 {latest_agg.get('unnecessary_reactions', {}).get('windows_violated')}/{latest_agg.get('unnecessary_reactions', {}).get('windows')}。"
                   f"想起チェック {latest_agg.get('memory', {}).get('recall_checks', {}).get('passed')}/{latest_agg.get('memory', {}).get('recall_checks', {}).get('total')}。"
                   f"事実・保留チェック {latest_agg.get('memory', {}).get('fact_checks', {}).get('passed')}/{latest_agg.get('memory', {}).get('fact_checks', {}).get('total')}。"
                   f"削除チェック {latest_agg.get('deletion', {}).get('checks_passed')}/{latest_agg.get('deletion', {}).get('checks_total')}。"
                   f"プライバシー違反 {len(latest_agg.get('privacy', {}).get('violations', []))} 件。"
                   "これは実PNG/WAV入力＋OCR/ASR/LLM代理＋JVMホストアダプタの実測であり、実機性能・実LLM品質ではない。")
    summary.append("6. **静的実行経路監査**: Phase 9 では MemoryArchive は本番呼び出し0件、UncertaintyPolicy は未使用ヘルパー参照のみ、AudioEchoGuard は micAvailable=false 固定・返り値未消費だった。"
                   + (" Phase 10 では CompanionMemory 経由で MemoryArchive/EpisodicMemoryEngine が接続され、Rules の機密除外・PerceptionRules の語彙/否定・MemoryArchiveのtombstone等が修正された。"
                      if p10_evaluated else "")
                   + " 一方、NarrativeMemory の想起・再開・再登場は最新でも v3 経路ではなく legacy evaluate() 内のみ、AudioEchoGuard は mic/返り値未接続、新規オンボーディングは mode=mock のまま。")
    summary.append("7. **重大4件の回帰テスト**: F-001 / F-002 / F-007 / E2E-003 を常設。全15件の旧所見と新規所見も毎回のランナーで再評価される（`REGRESSION_REPORT.md`）。"
                   f" 最新（{latest_label}）の赤: {', '.join(c['finding_id'] for c in crit_red) or 'なし'}。"
                   f" Phase 10 で緑化: {', '.join(c['finding_id'] for c in crit_green) or 'なし'}。")
    lines += summary

    lines += ["", "## 2. 結論（重要度順）", "", f"### 2.1 最新（{latest_label}）で到達可能な高重要度（未修正）", ""]
    for c in new_hi:
        lines.append(f"- **{c['id']} [高] {c['title']}** — {c['impact']}")
    for c in old_hi_reach:
        lines.append(f"- **{c['id']} [高・旧所見] {c['title']}** — {c['reevaluation']}")
    lines += ["", "### 2.2 中程度（未修正。体験・記憶・プライバシー品質に影響）", ""]
    for c in sorted(failures["new_findings"], key=lambda x: order_sev(x["severity"])):
        if c["severity"] == "medium":
            if c["status"] in ("reproduced", "partially_fixed_in_phase10"):
                tag = "中・Phase10で一部修正" if c["status"] == "partially_fixed_in_phase10" else "中"
                lines.append(f"- **{c['id']} [{tag}] {c['title']}** — {c['summary'][:220]}…")
    for c in failures["old_findings"]:
        if c["original_severity"] == "medium" and c["status"] == "reproduced_reachable":
            lines.append(f"- **{c['id']} [中・旧所見] {c['title']}** — {c['reevaluation']}")
    lines += ["", "### 2.3 潜在バグ（現行経路では未接続。回帰テストは保持）", ""]
    for c in old_hi_latent + [x for x in failures["old_findings"] if x["original_severity"] == "medium" and "latent" in x["status"]]:
        lines.append(f"- **{c['id']} [{SEV_LABEL.get(c['original_severity'], c['original_severity'])}・潜在] {c['title']}** — {c['reevaluation']}")
    if not old_hi_latent and not [x for x in failures["old_findings"] if x["original_severity"] == "medium" and "latent" in x["status"]]:
        lines.append("- 該当なし。")
    lines += ["", "### 2.4 低重要度・情報", ""]
    for c in sorted(failures["new_findings"], key=lambda x: order_sev(x["severity"])):
        if c["severity"] in ("low", "info") and c["status"] in ("reproduced", "partially_fixed_in_phase10", "info"):
            lines.append(f"- **{c['id']} [{SEV_LABEL[c['severity']]}] {c['title']}**")
    for c in failures["old_findings"]:
        if c["original_severity"] in ("low", "info") and c["id"] != "F-019" and c["status"] not in ("fixed_in_phase10",):
            lines.append(f"- **{c['id']} [{SEV_LABEL[c['original_severity']]}・旧所見] {c['title']}** — {c['reevaluation']}")
    lines += ["", f"### 2.5 {latest_label}で修正確認された旧所見（回帰プローブ behavior_ok）", ""]
    if old_fixed_p10:
        for c in old_fixed_p10:
            p10 = c["per_role"].get(latest_role, {})
            lines.append(f"- **{c['id']}（旧{SEV_LABEL.get(c['original_severity'], c['original_severity'])}）{c['title']}** — プローブ `{c['regression_probe']}` が Phase 10 で合格 {p10.get('passed')}/{p10.get('total')}。{c['reevaluation'][:340]}")
    else:
        lines.append("- 該当なし。")
    if not p10_exists:
        lines.append("- Phase 10 は未公開のため、上記は該当なし（公開後に `--phase10-ref <SHA>` で再評価可能）。")

    lines += ["", "## 3. バージョン比較（main / Phase 8 / Phase 9 / Phase 10）", "",
              "| 対象 | 結果 |", "| --- | --- |"]
    for r in ("old", "mid", "new", "phase10"):
        if r not in roles:
            if r == "phase10":
                lines.append("| Phase 10 | " + ("refは存在するが roles 未評価。`--phase10-ref SHA` で再実行可能。" if p10_exists else "未公開（存在しない）。`--phase10-ref SHA` で再実行可能。") + " |")
            continue
        rd = roles[r]
        feat = rd.get("execution_path") or {}
        reach = sum(1 for v in feat.values() if v["status"] in ("reachable", "reachable_if_enabled"))
        e2 = rd.get("e2e") or {}
        if e2.get("evaluation_available"):
            ag = e2["aggregate"]
            e2s = f"E2E {ag['hard_checks_passed']}/{ag['hard_checks_total']}, 重要イベント捕捉率 {ag['important_event_outcome']['capture_rate']}, 削除 {ag['deletion']['checks_passed']}/{ag['deletion']['checks_total']}"
        else:
            e2s = "E2E N/A（v3純Javaパイプライン未実装: mainは旧経路のみ）"
        lines.append(f"| {_role_name(r)} `{rd['commit'][:12]}` | 到達可能/設定有効 {reach}/{len(feat)} 機能。{e2s}。 |")
    lines += ["", f"## 4. 実行経路監査の主要事実（最新={latest_label}基準）", "",
              "- 必須15機能のバージョン別状態は `EXECUTION_PATH_AUDIT.md` と `results/execution_path_inventory.json` に全根拠付きで収録。",
              "- **画面認識/OCR**: Phase 8/9/10 は Accessibility + takeScreenshotOfWindow + ML Kit。オンボーディングで observe 既定ON（要ユーザー補助権限）。mainは allow リスト既定空。実機OCRは未検証。",
              "- **VAD/ASR/音響分類**: Phase 8/9/10 は PlaybackService の再生音キャプチャ専用（Silero VAD/SenseVoice/YamNet、モデルは初回ダウンロード）。マイク入力経路なし。mainは再生音系なし・OS音声入力のみ。",
              "- **記憶**: " + ("Phase 10 は CompanionMemory 経由で MemoryArchive/EpisodicMemoryEngine が接続され、検索方式UI（従来/新方式/併記）が追加された（実機SQLite・移行は未検証）。" if p10_evaluated else "Phase 9の MemoryArchive/MemorySalientIndex は未接続。")
              + " v3経路は NarrativeMemory の想起/再開/再登場を呼ばない。extract はUI書き込みなし、screenCandidates/workTitleはDEBUG開発者設定のみ（Phase 10でも同様）。",
              "- **会話/API**: 既定は mode=mock（固定文）。実会話は cloud+APIキー+shareContext（有料API）またはlocalhostローカルサーバー。deviceモードは会話拒否。mainは内蔵Qwenモデルをダウンロードすればローカル会話可（ただし本ラボ未実行）。Phase 10でも既定modeはmock・組み込みエンジンなし。",
              "- **身体反応/感情**: Mood/Appraisal/EmotionContinuityは全モードで動作。Phase 9/10 BodyPresence は v3（mode != mock）時のみで、敗北を勝利アニメ win として扱う欠陥が残る。",
              "- **再起動/削除**: 永続化はSQLite+prefs。再起動回復はJVMで確認。単一記憶削除は同一プロセスの想起indexに残存、全削除は AutonomyHost.close の遅延保存で autonomy:v3 が再作成（Phase 10でも再現）。",
              "- **電池/熱**: power save/battery<=20/thermalで観察減速・停止・ASRドロップの論理あり（AdaptiveTurbo純Java）。実機発熱・電池は未検証。", "",
              "## 5. 実メディア試験と証拠区分", "",
              "- CC0自作の実PNGフレーム（640×360、字幕/HUD焼き込み、実際の画素変化）、実16kHz PCM WAV（合成音楽/環境音/爆発/扉/警報、人間音声ではない）、実SRT/VTT字幕を `research/end-to-end-experience-lab/MEDIA/` に同梱。",
              "- **直接実行した製品コード**: VisualStats / ScreenChangeAnalyzer / SoundWindow / ContextEngine / PerceptionRules / PerceptionPacket / NarrativeLink / NarrativeMemory / StoryGraph / Diary.Book / MemoryRank / Rules / BodyReflex / BodyPresence / CoViewingDirector / CompanionPolicy / AutonomyBridge / AutonomyEngine / AutonomyState 等（Android非依存の純Java）。",
              "- **代理（明示）**: ML Kit OCR→著者作OCRテキスト、SenseVoice ASR→著者作発話代理（誤認識/失敗/誤字幕を含む）、YamNet→著者作音響ラベル、LLM→固定スクリプト応答（外部API0回）、永続化→メモリ内Persistence、Androidホスト→呼び出し順序を再現するJVMアダプタ。",
              "- **未検証**: 実機Android 14+、ML Kit/SenseVoice/Silero/YamNetネイティブ、MediaProjection/AudioPlaybackCapture、実マイク/AEC、描画/FPS/発熱/電池/PSS、実Android SQLite（Phase 10のEpisodicMemoryEngine/AndroidSqliteStore含む）、Phase 10 PersonalityLayer/ConversationGuard/AudioPacingの実機統合、実DeepSeek APIの品質/費用、人手評価、既存Gradleテスト。", "",
              "## 6. 推奨アクション（優先順・最新refの未修正所見基準）", ""]
    if p10_evaluated:
        recs = [
            "1. **E2E-003 [重大回帰CR-04/赤]**: `AutonomyHost.close()` の非同期保存を全削除後に抑止（削除世代/所有チェック）。clearAll後に `narrative` が空であることをAndroid計装テスト化。回帰 `REG-E2E07` とS8を維持。",
            "2. **E2E-001 [高]**: v3経路へ物語記憶の想起・長期不在再開・人物再登場を接続し、共通StoryRecall層としてテスト。legacy専用コードパスを整理。S2のresume/reappearance/recallを回帰化。",
            "3. **E2E-002 [高]**: `presenceTick`/`BodyPresence` に勝敗を区別して渡し、敗北に lose/frustrated、省電力時は大反応禁止。同一フレームloss→win上書きを禁止（`REG-E2E01`）。",
            "4. **E2E-004 [高]**: 初回起動のモック状態と実会話要件（クラウド課金/ローカル環境）をUIで明確化し、端末内会話の扱いを製品方針として決定。オンボーディングでmodeと実会話条件を明示。",
            "5. **E2E-007 [中]**: OCR vs ASRの一般矛盾検出と、ユーザー訂正による既存事実のINVALIDATE・新値登録を実装（S2の海OBSERVED・訂正不反映を回帰化）。",
            "6. **E2E-008 [中]**: 字幕帯・本文を勝敗判定から除外し、会話字幕『負けね』等の文脈誤判定を解消。Phase 10で改善したゲーム画面の語彙・否定の回帰（旧F-004/5/15/16）を維持。",
            "7. **E2E-009 [中]**: outcome反射とBodyPresenceをエッジトリガ化（同一結果表示で反復しない）。S1の反復静的画面の不要反応窓を回帰化。",
            "8. **E2E-005 [中]**: マイク音声会話を要件とするならマイク経路・AEC消費・ユーザー発話VADを実装。不要なら未接続のAudioEchoGuardと機能説明を整理し、UI/ドキュメントで押して話すOS入力のみと明示。",
            "9. **E2E-006 / E2E-010 / E2E-011・F-018部分残 [中]**: extract/screenCandidates/workTitleを通常UIへ復帰。単一記憶削除時のNarrativeMemory index無効化。1文字漢字クエリを到達可能なRules/MemoryRank側でも修正（Phase 10はarchive側のみ改善）。",
            "10. **E2E-012 / E2E-013 [低]**: lively中のuserSpeaking吹き出し抑止、停止時のobserve/audioContext解除。",
            "11. **Phase 10実機検証**: Phase 10のAPKを `ANDROID_DEVICE/ANDROID_DEVICE_TEST_PROCEDURE.md`（T13含む）で検証し、EpisodicMemoryEngine/AndroidSqliteStoreの移行・検索方式切替・全削除、PersonalityLayer/ConversationGuard/AudioPacingを実機で確認。実機OCR/再生音キャプチャ/ネイティブASR/削除/熱/電池も未検証。",
            "12. **評価プロセス**: `HUMAN_EVALUATION/` のブラインド比較で人手評価を実施し、オラクルの妥当性を確認。Phase 10の任意SHAは `python RUNNER/run_e2e_lab.py --phase10-ref <SHA>` で再評価し、CR-01〜04と旧15件プローブを継続実行。",
        ]
    else:
        recs = [
            "1. **F-007 / E2E-006**: wildcard許可の既定を廃止し、パスワード管理・2FA・SMS・IME・暗号資産・証券・決済をカテゴリ別に既定拒否。機密アプリは個別オプトイン。回帰 `REG-F007` とS6相当をAndroid計装へ。",
            "2. **E2E-003**: `AutonomyHost.close()` の非同期保存を全削除後に抑止（削除世代/所有チェック）。clearAll後に `narrative` が空であることを計装テスト化。回帰 `REG-E2E07`。",
            "3. **E2E-001**: v3経路へ物語記憶の想起・長期不在再開・人物再登場を接続し、共通のStoryRecall層としてテスト。legacy専用コードパスを整理。",
            "4. **E2E-002**: `presenceTick`/`BodyPresence` に勝敗を区別して渡し、敗北に lose/frustrated、省電力時は大反応禁止。同一フレームloss→win上書きを禁止（`REG-E2E01`）。",
            "5. **E2E-007 / E2E-008 / F-004/005/015/016**: 字幕・本文を勝敗判定から除外し、画面結果領域・主語・否定を考慮。OCR vs ASRの一般矛盾検出とユーザー訂正による事実INVALIDATEを追加。",
            "6. **E2E-009**: outcome反射とBodyPresenceをエッジトリガ化（同一結果表示で反復しない）。",
            "7. **E2E-004 / E2E-005**: 初回起動のモック状態と実会話要件（クラウド課金/ローカル環境）をUIで明確化。音声会話を要件とするならマイク経路・AEC消費・ユーザー発話VADを実装。不要なら未接続のAudioEchoGuard/機能説明を整理。",
            "8. **E2E-006 / E2E-010 / E2E-011**: extract/screenCandidates/workTitleを通常UIへ復帰。単一記憶削除時のNarrativeMemory index無効化。MemoryArchive配線または削除。1文字漢字クエリの索引/フォールバック。",
            "9. **E2E-012 / E2E-013 / F-001/F-002/F-003/F-010/F-011/F-017/F-018**: lively中のuserSpeaking吹き出し抑止、停止時のobserve/audioContext解除、潜在バグの修正または未接続コード削除。",
            "10. **Phase 10 / 実機**: 公開されたSHAで `python RUNNER/run_e2e_lab.py --phase10-ref <SHA>` を実行。`ANDROID_DEVICE/ANDROID_DEVICE_TEST_PROCEDURE.md` に従い実機でOCR/再生音キャプチャ/ネイティブASR/削除/熱/電池を検証。`HUMAN_EVALUATION/` で人手評価を実施。",
        ]
    lines += recs
    lines += ["",
              "## 7. 成果物マップ", "",
              "| パス | 内容 |", "| --- | --- |",
              "| `RUNNER/run_e2e_lab.py` | 独立評価ランナー（ref解決→静的監査→JVM回帰→実メディアE2E→集計→レポート/ダッシュボード→SHA256SUMS） |",
              "| `RUNNER/e2e_qa/` | config/refs/util/java_runner/source_audit/e2e_metrics/findings/reporting |",
              "| `RUNNER/java/dev/muse/plus/` | E2EHarness / E2EPhase9Ext / RegressionHarness（製品コード無変更） |",
              "| `MEDIA/` | CC0実メディアパック（PNG/WAV/SRT/VTT）、生成器、media_manifest.json、LICENSE |",
              "| `SCENARIOS/` | 8統合E2Eシナリオ（入力と独立オラクル）、生成器 |",
              "| `FAILURE_CASES.json` | 旧15件再評価＋新規所見＋重大4件回帰ターゲット |",
              "| `EXECUTION_PATH_AUDIT.md` | 機能×バージョン到達可能性・フラグ・呼び出しグラフ監査 |",
              "| `E2E_SCENARIO_REPORT.md` | 実メディアシナリオ結果・指標定義・証拠区分 |",
              "| `REGRESSION_REPORT.md` | 旧15件＋重大4件＋新規所見の回帰結果 |",
              "| `SCORING_RATIONALE.md` | 採点根拠・ハードゲート・総合点非使用の方針 |",
              "| `DASHBOARD/index.html` | 独立ローカルHTML比較ダッシュボード（重大バナー、経路表、E2E、旧15件、新規所見） |",
              "| `HUMAN_EVALUATION/` | 人間評価フォーム・テンプレート・比較プロトコル |",
              "| `ANDROID_DEVICE/` | Android実機試験手順・記録テンプレート（未実施） |",
              "| `REPRODUCE.md` / `README.md` | 再現手順・構成・限界 |",
              "| `results/` | evaluation_results.json ほか全生データ |",
              "| `SHA256SUMS` | 全成果物のSHA-256（本ファイル自身を除く） |", ""]
    return "\n".join(lines)


def order_sev(s: str) -> int:
    return {"high": 0, "medium": 1, "low": 2, "info": 3}.get(s, 9)


def generate_dashboard_data(results: dict) -> dict:
    roles = results["roles"]
    return {
        "schema": "engawa-e2e-dashboard/1.0",
        "label": "Engawa End-to-End Shared Experience Evaluation Lab",
        "generated_for": results["environment"].get("evaluated_at", "2026-12-19"),
        "artificial_notice": ARTIFICIAL_NOTICE,
        "evidence_labels": EVIDENCE_LABELS,
        "status_labels": STATUS_LABELS,
        "unverified_items": [{"item": a, "reason": b, "evidence_type": c} for a, b, c in UNVERIFIED_DEVICE_ITEMS],
        "refs": results["environment"]["refs"],
        "phase10": results["environment"]["phase10"],
        "roles": {
            r: {
                "label": roles[r]["label"], "commit": roles[r]["commit"], "ref": roles[r]["ref"]["ref"],
                "subject": roles[r]["ref"].get("subject"), "profile": roles[r]["profile"],
                "execution_path": roles[r].get("execution_path"),
                "e2e_aggregate": (roles[r].get("e2e") or {}).get("aggregate"),
                "e2e_available": (roles[r].get("e2e") or {}).get("evaluation_available", False),
                "regression_probes": [
                    {"id": p["id"], "finding_id": p["finding_id"], "status": p["status"],
                     "passed": p.get("passed"), "total": p.get("total"), "metrics": p.get("metrics")}
                    for p in (roles[r].get("regression") or {}).get("probes", [])
                ],
                "build": roles[r].get("build"),
            } for r in roles
        },
        "failures": results["failures"],
        "e2e_scenarios": {
            r: [{
                "id": s["id"], "title": s.get("title"), "status": s.get("status"),
                "hard": f"{s.get('hard_checks_passed')}/{s.get('hard_checks_total')}",
                "failed_checks": s.get("failed_checks", []),
                "metrics": s.get("metrics", {}),
            } for s in ((roles[r].get("e2e") or {}).get("scenarios") or [])]
            for r in roles if roles[r].get("e2e")
        },
        "scoring_rationale": results["environment"].get("scoring_note"),
    }


def write_all(root: Path, results: dict) -> None:
    out_dir = root / "results"
    write_json(out_dir / "evaluation_results.json", results)
    write_json(root / "FAILURE_CASES.json", results["failures"])
    # markdown reports
    (root / "EXECUTION_PATH_AUDIT.md").write_text(generate_execution_audit_md(results), encoding="utf-8")
    (root / "E2E_SCENARIO_REPORT.md").write_text(generate_e2e_md(results), encoding="utf-8")
    (root / "REGRESSION_REPORT.md").write_text(generate_regression_md(results), encoding="utf-8")
    (root / "FINAL_REPORT.md").write_text(generate_final_report(results), encoding="utf-8")
    generate_csv(results, root / "MODEL_COMPARISON.csv")
    # dashboard data
    dash = generate_dashboard_data(results)
    write_json(root / "DASHBOARD" / "data" / "dashboard_data.json", dash)
    write_json(root / "DASHBOARD" / "data" / "evaluation_results.json", results)
    (root / "DASHBOARD" / "data" / "dashboard_data.js").write_text(
        "window.ENGAWA_E2E_DATA = " + json.dumps(dash, ensure_ascii=False, separators=(",", ":")) + ";\n", encoding="utf-8")
