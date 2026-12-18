"""Write JSON / CSV / Markdown deliverables and dashboard data from merged evaluation results."""
from __future__ import annotations

import csv
import json
import shutil
from pathlib import Path

from .config import CAPABILITIES, CAP_LABELS, EVIDENCE_LABELS, UNVERIFIED_DEVICE_ITEMS
from .util import now_iso, write_json


def _fmt_score(v):
    return "N/A" if v is None else f"{v:.1f}"


def write_failure_cases(root: Path, failures: dict) -> None:
    write_json(root / "FAILURE_CASES.json", failures)


def write_model_comparison_csv(root: Path, results: dict) -> None:
    path = root / "MODEL_COMPARISON.csv"
    roles = results["versions"]
    role_labels = results["environment"]["refs"]
    proxy = results.get("conversation_quality_proxy", {})
    with path.open("w", encoding="utf-8", newline="") as f:
        w = csv.writer(f)
        w.writerow(["row_type", "model_or_version", "commit", "capability", "capability_label", "score_0_100", "status",
                    "evidence_type", "checks_passed", "checks_total", "key_metric", "key_metric_value", "failed_checks",
                    "notes"])
        for role in ("old", "mid", "new"):
            v = roles.get(role)
            if not v:
                continue
            meta = role_labels[role]
            meta_label = meta.get("role_label") or meta.get("label") or meta.get("ref", role)
            for cap, label in CAPABILITIES:
                c = v["capabilities"].get(cap, {})
                km, kv = "", ""
                if cap == "spontaneous_speech" and v.get("scenario", {}).get("available"):
                    pr = v["scenario"]["proposals"]
                    km, kv = "scenario_response_rate", pr.get("response_rate")
                elif cap == "long_term_memory" and v.get("scenario", {}).get("available"):
                    km, kv = "scenario_recall_hit_rate", v["scenario"]["recall"].get("hit_rate")
                elif cap == "visual_recognition" and v.get("scenario", {}).get("ext"):
                    km, kv = "scenario_visual_accuracy", v["scenario"]["ext"].get("visual_accuracy")
                elif cap == "api_usage" and v.get("scenario", {}).get("ext"):
                    km, kv = "scenario_api_gate_local_rate", v["scenario"]["ext"].get("gate_local_rate")
                elif cap == "conversation_quality":
                    s = proxy.get("sets", {}).get("A_grounded", {})
                    km, kv = "proxy_A_quality_index_fixed", s.get("quality_index")
                notes = []
                if c.get("status") == "not_implemented":
                    notes.append("pure-JVM harnessで実行可能な対象クラスなし (未実装またはAndroid依存)")
                if c.get("failed_checks"):
                    notes.append("failed: " + ", ".join(sorted({x.get("finding") or x["probe"] for x in c["failed_checks"]}))[:160])
                w.writerow(["version", meta_label, meta["commit"][:12], cap, label, _fmt_score(c.get("score")), c.get("status", ""),
                            "+".join(c.get("evidence_types", [])), c.get("checks_passed", 0), c.get("checks_total", 0), km, kv,
                            len(c.get("failed_checks", [])), " / ".join(notes)])
        # Proxy candidate rows (identical frozen set for every version; documented separately from live LLM quality)
        for set_name, s in proxy.get("sets", {}).items():
            w.writerow(["proxy_candidate_set", set_name, "n/a", "conversation_quality", CAP_LABELS["conversation_quality"],
                        s.get("quality_index"), "proxy_only", "proxy", "", s.get("candidates"), "response_rate", s.get("response_rate"),
                        s.get("wrong_responses"), "frozen artificial candidate set; no live LLM/API; not version-specific"])
    # machine-readable companion
    write_json(root / "results" / "model_comparison.json", {
        "rows": len(CAPABILITIES) * 3, "csv": "MODEL_COMPARISON.csv",
        "note": "CSV contains version×capability rows plus proxy candidate-set rows.",
    })


def _cap_table(versions: dict, refs: dict, role_order=("old", "mid", "new")) -> str:
    lines = ["| 能力 | " + " | ".join(f"{(refs[r].get('role_label') or refs[r].get('label') or refs[r].get('ref', r)).split(' (')[0]}" for r in role_order if r in versions) + " | 新の判定 |",
             "| --- | " + " | ".join("---:" for r in role_order if r in versions) + " | --- |"]
    for cap, label in CAPABILITIES:
        cells = []
        status_new = ""
        for r in role_order:
            if r not in versions:
                continue
            c = versions[r]["capabilities"].get(cap, {})
            s = c.get("score")
            st = c.get("status", "")
            if s is None:
                cells.append("N/A")
            else:
                mark = {"measured": "", "measured+proxy": "†", "partial": "△", "proxy_only": "○", "not_implemented": ""}.get(st, "")
                cells.append(f"{s:.1f}{mark}")
            if r == "new":
                status_new = {"measured": "実測", "measured+proxy": "実測+代理", "partial": "一部不合格", "proxy_only": "代理のみ", "not_implemented": "未実装"}.get(st, st)
        lines.append(f"| {label} | " + " | ".join(cells) + f" | {status_new} |")
    return "\n".join(lines)


def render_regression_report(results: dict) -> str:
    env = results["environment"]
    refs = env["refs"]
    versions = results["versions"]
    comp = results["comparison"]
    failures = results["failures"]
    scen = {r: versions[r].get("scenario") for r in versions}
    lines = []
    lines.append("# Regression Report: main → Phase 8 → Phase 9（独立評価）\n")
    lines.append(f"- 生成: {env['run_at']} / Quality Lab v{env['lab_version']}")
    lines.append(f"- 人工入力のみ: {env['artificial_notice']}")
    lines.append("- 証拠区分: **実測** = 対象refの製品コードをJVM上で実行した結果 / **静的解析** = ソース・Manifestのパターン検査 / **代理** = 固定候補へのルーブリック（実LLMなし） / **推計** = 価格表・仮想時間 / **未検証** = 実機等が必要。\n")
    lines.append("## 1. 対象バージョン\n")
    lines.append("| 役割 | ref | commit | 日時 (UTC) | 要被約 | プロファイル |")
    lines.append("| --- | --- | --- | --- | --- | --- |")
    for r in ("old", "mid", "new"):
        if r not in refs:
            continue
        m = refs[r]
        lines.append(f"| {m.get('role_label', r)} | `{m['ref']}` | `{m['commit']}` | {m.get('committed_at', '')[:19]} | {m.get('subject', '')[:60]} | {versions[r]['profile']} |")
    p10 = env.get("phase10", {})
    lines.append(f"\n- **Phase 10 の有無**: {'存在' if p10.get('exists') else '存在しない'}（確認: origin全ブランチ / `git log --all --grep='Phase 10'` / タグ）。"
                 + ("" if p10.get("exists") else " 最新のAndroid開発系統は Phase 9 のため、本比較は main (旧) → Phase 8 (中間) → Phase 9 (最新) で実施した。"))
    lines.append("\n## 2. 能力別スコア（0–100、チェック件数で重み付け）\n")
    lines.append(_cap_table(versions, refs))
    lines.append("\n凡例: N/A = 実行可能な対象クラスが無い（未実装またはAndroid依存）。△ = 95点未満（失敗チェックあり）。† = 実測に代理評価を含む。\n")
    lines.append("### 新バージョン（Phase 9）の未合格チェック（要約）\n")
    failed = comp.get("failed_checks_in_new", [])
    if failed:
        lines.append("| 能力 | probe | チェック | 期待 | 実測 | 起票 |")
        lines.append("| --- | --- | --- | --- | --- | --- |")
        seen = set()
        for f in failed:
            key = (f.get("probe"), f.get("name"))
            if key in seen:
                continue
            seen.add(key)
            cap_label = CAP_LABELS.get(f["capability"], f["capability"])
            lines.append(f"| {cap_label} | `{f.get('probe')}` | {str(f.get('name'))[:70]} | {str(f.get('expected'))[:28]} | {str(f.get('actual'))[:28]} | {f.get('finding') or '-'} |")
    else:
        lines.append("なし。")
    lines.append("\n## 3. 旧→新の比較（改善・悪化・未実装→追加）\n")
    for other, name in (("old", "main (旧) → Phase 9 (新)"), ("mid", "Phase 8 (中間) → Phase 9 (新)")):
        pair = comp.get("pairs", {}).get(other)
        if not pair:
            continue
        lines.append(f"### {name}\n")
        lines.append("> 分類は**両バージョンで共通に実行されたprobe**のみのスコア差（共通probe差分）で判定する。新バージョンだけが持つ新機能probeは『新機能probe』節を参照。\n")
        lines.append("| 能力 | " + ("main" if other == "old" else "Phase 8") + " 全体 | Phase 9 全体 | 共通probe 旧→新 | 共通probe差分 | 分類 | 新のみprobe（合格/全） |")
        lines.append("| --- | ---: | ---: | --- | ---: | --- | --- |")
        for row in pair["capabilities"]:
            cls_jp = {"improved": "改善", "regressed": "**悪化**", "unchanged": "同等", "added": "新規追加（旧は未実装）",
                      "missing_in_new": "**新で欠落**", "both_not_implemented": "両者未実装",
                      "coverage_changed": "カバレッジ差（単純比較不可・注記参照）"}.get(row["class"], row["class"])
            delta = "" if row["delta"] is None else f"{row['delta']:+.1f}"
            common = (f"{_fmt_score(row.get('common_other_score'))}→{_fmt_score(row.get('common_new_score'))}" if row.get("common_checks") else "-")
            new_only = (f"{row['new_only_passed']}/{row['new_only_checks']} ({row['new_only_pass_rate']}%)" if row.get("new_only_checks") else "-")
            lines.append(f"| {row['label']} | {_fmt_score(row['other_score'])} | {_fmt_score(row['new_score'])} | {common} | {delta} | {cls_jp} | {new_only} |")
        lines.append("")
    if comp.get("regressions"):
        lines.append("### 悪化項目（共通probeでの比較）\n")
        for r in comp["regressions"]:
            lines.append(f"- **{r['label']}**（{r.get('pair', '')}）: {r['from']} → {r['to']} ({r['delta']:+.1f})")
    else:
        lines.append("### 悪化項目（共通probeでの比較）\n\n- なし（両バージョンで共通に実行されたprobeに限定したスコア差分で -2 以上の悪化は検出されなかった）。"
                     "ただし新機能probeや未合格チェック（前節・FAILURE_CASES）は別途修正が必要。\n")
    if comp.get("improvements"):
        lines.append("### 改善項目（共通probeでの比較）\n")
        for r in comp["improvements"]:
            lines.append(f"- **{r['label']}**（{r.get('pair', '')}）: {r['from']} → {r['to']} ({r['delta']:+.1f})")
        lines.append("")
    nfp = comp.get("new_feature_probes", [])
    if nfp:
        lines.append("### 新機能probe（新バージョンにのみ存在し、共通比較には含めない）\n")
        lines.append("| 比較 | 能力 | 新のみprobe | 合格/全 | 合格率 |")
        lines.append("| --- | --- | --- | ---: | ---: |")
        for e in nfp:
            lines.append(f"| {e['pair']} | {e['label']} | {', '.join('`' + x + '`' for x in e['probes'])} | {e['passed']}/{e['checks']} | {e['pass_rate']}% |")
        lines.append("")
    lines.append("\n> 注: main は Phase 1〜8 の知覚・記憶クラスを持たないため、多くの能力が『新規追加』になる。"
                 "Phase 8 → Phase 9 の差分は、追加された純Javaクラス（ScreenChangeAnalyzer, CognitionEventBus, MemoryArchive, "
                 "ApiCostGate, AudioEchoGuard, EmotionContinuity, BodyPresence, UncertaintyPolicy）と拡張シナリオで主に現れる。\n")
    lines.append("## 4. 共同体験シナリオ（人工・561件）の結果\n")
    manifest = env["scenario_corpus"]
    lines.append(f"- 総数 **{manifest['total']}**、一意ID {manifest['unique_ids']}、構造シグネチャ一意 {manifest['unique_structural_signatures']}（重複 {manifest['structural_signature_duplicates']}）、総イベント {manifest['total_events']}。")
    lines.append("- 内訳: " + "、".join(f"{k} {v}" for k, v in manifest["counts_by_category"].items()))
    lines.append("")
    lines.append("| 指標 | main (旧) | Phase 8 | Phase 9 |")
    lines.append("| --- | ---: | ---: | ---: |")
    def sval(role, path):
        s = scen.get(role) or {}
        if not s.get("available"):
            return "N/A"
        cur = s
        for k in path:
            cur = (cur or {}).get(k) if isinstance(cur, dict) else None
        return cur
    rows = [
        ("シナリオ完了数", ("scenarios_completed",)), ("発言期待数", ("proposals", "speak_expected")),
        ("発言期待への応答数", ("proposals", "speak_ok")), ("応答率 (回答率)", ("proposals", "response_rate")),
        ("保留期待数（割込み・台詞・緊迫・重複・古い観測）", ("proposals", "hold_expected")),
        ("保留期待の遵守率", ("proposals", "hold_compliance_on_hold_expected")),
        ("誤って発言した率（保留期待に対する違反）", ("proposals", "erroneous_speech_rate")),
        ("誤って黙った率（発言期待に対する違反）", ("proposals", "erroneous_silence_rate")),
        ("想起プローブ", ("recall", "probes")), ("想起ヒット", ("recall", "hits")), ("想起ヒット率", ("recall", "hit_rate")),
        ("文脈ゲート consult 率", ("gate", "consult_rate")),
        ("未捕捉例外", ("stability", "exceptions")),
    ]
    for label, path in rows:
        lines.append(f"| {label} | " + " | ".join(str(sval(r, path)) for r in ("old", "mid", "new")) + " |")
    # ext metrics
    lines.append("\n**Phase 9拡張（シナリオ内のPhase 9部品）**\n")
    lines.append("| 指標 | Phase 9 |")
    lines.append("| --- | ---: |")
    ext_new = (scen.get("new") or {}).get("ext") or {}
    for label, key in [("ScreenChangeAnalyzer 種別一致率", "visual_accuracy"), ("同 フレーム数", "visual_frames"),
                       ("ApiCostGate ASK", "gate_ask"), ("ApiCostGate LOCAL", "gate_local"), ("同 LOCAL率", "gate_local_rate"),
                       ("CognitionEventBus accepted", "bus_accepted"), ("同 最大サイズ", "bus_max_size"),
                       ("BodyPresence モーション数", "presence_motions"), ("同 不正アニメID", "presence_invalid_ids"),
                       ("MemoryArchive 追加", "archive_added"), ("同 想起", "archive_recall_hits")]:
        lines.append(f"| {label} | {ext_new.get(key, 'N/A')} |")
    lines.append("\n### カテゴリ別（Phase 9、人工シナリオ）\n")
    lines.append("| カテゴリ | 件数 | 応答率 | 保留遵守 | 想起ヒット率 | 視覚一致率 | API LOCAL率 |")
    lines.append("| --- | ---: | ---: | ---: | ---: | ---: | ---: |")
    bycat = (scen.get("new") or {}).get("by_category", {})
    for cat, c in bycat.items():
        def cv(x): return "-" if x is None else x
        lines.append(f"| {cat} | {c['scenarios']} | {cv(c.get('response_rate'))} | {cv(c.get('hold_compliance'))} | {cv(c.get('recall_hit_rate'))} | "
                     f"{cv(c.get('visual_accuracy'))} | {cv(c.get('api_gate_local_rate'))} |")
    lines.append("\n### シナリオ設計上の注意\n")
    lines.append("- 応答率・誤応答率・保留率は別々に記録した。『発言期待』は閾値・割込み窓・重複抑止を満たすよう設計した固定入力で、"
                 "『保留期待』はユーザー発話中・再生台詞中・緊迫中・重複・古い観測・読書/勉強の非質問発言など。沈黙を続けるだけでは応答率が0になり高得点にならない。")
    lines.append("- 想起プローブは、想起前に存在する記憶（note/predict/user_comment、または明示的な評価用記憶フィクスチャ）から答えられるものだけを期待値にした。"
                 "チャットのみのシナリオは作品バインドが無く想起対象外（skipped）。")
    lines.append("- Phase 8 と Phase 9 は共通部品が同一のため共通シナリオ指標はほぼ同じ。差異は拡張部品（画面変化解析・イベントバス・APIゲート・アーカイブ・感情連続性・身体表現）に出る。\n")
    lines.append("## 5. 長時間・長期利用（仮想時間）\n")
    lines.append(results.get("longterm_markdown", "_長期シミュレーション結果なし_") + "\n")
    lines.append("## 6. 発見した問題（要約）\n")
    lines.append(f"詳細は `FAILURE_CASES.json`。再現 {failures['summary']['reproduced']} 件 / 全 {failures['summary']['total']} 件、重大度別: {failures['summary']['by_severity']}。\n")
    lines.append("| ID | 重大度 | 能力 | タイトル | 影響バージョン |")
    lines.append("| --- | --- | --- | --- | --- |")
    for c in failures["cases"]:
        lines.append(f"| {c['id']} | {c['severity']} | {CAP_LABELS.get(c['capability'], c['capability'])} | {c['title']} | {', '.join(c['affected_roles'])} |")
    lines.append("\n## 7. 未検証事項\n")
    for item, reason, _ in UNVERIFIED_DEVICE_ITEMS:
        lines.append(f"- **{item}**: {reason}")
    lines.append("\n## 8. 回帰テスト（本ラボの自己テスト）\n")
    rt = results.get("regression_tests", {})
    lines.append(f"- 本ラボ自己テスト: {rt.get('lab_self_tests', {}).get('passed', 'N/A')}/{rt.get('lab_self_tests', {}).get('total', 'N/A')} 合格")
    lines.append(f"- 既存アプリのユニット/計装テスト再実行: {rt.get('existing_suite_status', '未実施')}")
    lines.append(f"- 詳細: `results/regression_tests.json`\n")
    return "\n".join(lines) + "\n"


def render_privacy_report(results: dict) -> str:
    env = results["environment"]
    versions = results["versions"]
    failures = results["failures"]
    lines = []
    lines.append("# Privacy & Stability Test Report（独立評価）\n")
    lines.append(f"- 生成: {env['run_at']} / Quality Lab v{env['lab_version']}")
    lines.append("- 使用データ: すべて架空のテスト用文字列・パッケージ名・人工シナリオ。実際の個人情報・認証情報・APIキーは不使用。")
    lines.append("- 方針: Astra 封印評価データにはアクセスしていない。有料APIの追加利用は 0 回。")
    lines.append("- 証拠区分: **実測**（JVM上の製品コード実行） / **静的解析**（Manifest・XML・Javaパターン） / **未検証**（実機・OS依存）。\n")
    lines.append("## 1. 対象と検証環境\n")
    lines.append("| 役割 | ref | commit | profile |")
    lines.append("| --- | --- | --- | --- |")
    for role in ("old", "mid", "new"):
        if role in env["refs"]:
            m = env["refs"][role]
            lines.append(f"| {m.get('role_label', role)} | `{m['ref']}` | `{m['commit'][:12]}` | {versions[role]['profile']} |")
    lines.append("\n> 注: Android実機・エミュレータ上の計装テストではなく、製品の純Javaゲート（Rules / CloudConsent / PlaybackGate / PerceptionBackends / "
                 "UncertaintyPolicy / PlaybackWords境界）と、抽出したソース・Manifestの静的解析による検証。Androidフレームワークの実挙動は未検証として別掲。\n")
    lines.append("## 2. 要求項目ごとの結果（Phase 9 を主対象、main/Phase 8 は差分）\n")
    lines.append("| 検証項目 | 方法 | Phase 9 結果 | main (旧) | Phase 8 | 根拠 |")
    lines.append("| --- | --- | --- | --- | --- | --- |")

    def probe_status(role, probe_id, case_filter=None):
        v = versions.get(role)
        if not v:
            return "N/A"
        for p in v.get("probes_all", []):
            if p.get("id") == probe_id:
                if p.get("skipped"):
                    return "対象外: " + str(p.get("detail", ""))[:40]
                if case_filter:
                    cs = [c for c in p.get("cases", []) if case_filter(c)]
                    if not cs:
                        return "該当ケースなし"
                    ok = sum(1 for c in cs if c.get("ok", True))
                    return f"{ok}/{len(cs)} 合格"
                return f"{p.get('passed')}/{p.get('total')} 合格"
        return "未実行"

    rows = [
        ("APIキーのログ混入", "静的解析: Log.* 引数に key/token/password/prompt/screen/subtitle/transcript/body/message を含むか + 秘密鍵パターン",
         probe_status("new", "static.privacy_stability_scan", lambda c: "Log.*" in c["name"] or "hardcoded" in c["name"].lower()),
         probe_status("old", "static.privacy_stability_scan", lambda c: "Log.*" in c["name"] or "hardcoded" in c["name"].lower()),
         probe_status("mid", "static.privacy_stability_scan", lambda c: "Log.*" in c["name"] or "hardcoded" in c["name"].lower()),
         "全refで Log 呼び出しは2件のみ（Character assets unavailable / v3 engine unavailable）でキー・画面内容なし。ソースに秘密鍵・sk- 等のハードコードなし。"),
        ("機密情報の送信防止", "実測: Rules.confidential（機密画面判定）、CloudConsent（クラウド同意）、連携ゲート",
         f"confidential {probe_status('new','rules.confidential')} / endpoint {probe_status('new','rules.endpoint')} / consent {probe_status('new','privacy.consent_and_permission_gates')}",
         f"confidential {probe_status('old','rules.confidential')} / endpoint {probe_status('old','rules.endpoint')}",
         f"confidential {probe_status('mid','rules.confidential')} / endpoint {probe_status('mid','rules.endpoint')}",
         "クラウドは generative かつ非mock・非device・非offline・共有同意・(Flashは固定エンドポイント+キー) の全条件時のみ許可。URLはHTTPS必須・userinfo/query/fragment拒否・外部http禁止。"),
        ("除外対象アプリ", "実測: Rules.permittedPackage（明示allowと wildcard=\"*\" の2モード）",
         f"explicit {probe_status('new','rules.permitted_explicit')} / wildcard {probe_status('new','rules.permitted_wildcard')}",
         f"explicit {probe_status('old','rules.permitted_explicit')} / wildcard {probe_status('old','rules.permitted_wildcard')}",
         f"explicit {probe_status('mid','rules.permitted_explicit')} / wildcard {probe_status('mid','rules.permitted_wildcard')}",
         "明示allowlistは堅牢。一方 ordinaryApps=\"*\" モードは F-007 のとおりパスワード管理・2FA・SMS・IME・暗号資産等を許可してしまう。"),
        ("権限取り消し", "実測: PlaybackGate（6条件+世代トークン）、Rules.visualObservation の権限/同意マトリクス",
         f"PlaybackGate {probe_status('new','privacy.consent_and_permission_gates', lambda c: 'PlaybackGate' in c['name'] or 'session' in c['name'] or 'token' in c['name'] or 'delivery' in c['name'])} / visual {probe_status('new','rules.visual_observation')}",
         f"visual {probe_status('old','rules.visual_observation')}",
         f"visual {probe_status('mid','rules.visual_observation')}",
         "recordPermission/overlay/alive/app/consent/closed のいずれかが欠けると不許可。stop()で世代が進み、飛行中の旧コールバックは無効化。"),
        ("ログ削除", "静的解析: Log 呼び出し件数・内容、android:allowBackup=false、no_backup.xml",
         probe_status("new", "static.privacy_stability_scan", lambda c: "Log.*" in c["name"] or "allowBackup" in c["name"] or "no_backup" in c["name"]),
         probe_status("old", "static.privacy_stability_scan", lambda c: "Log.*" in c["name"] or "allowBackup" in c["name"] or "no_backup" in c["name"]),
         probe_status("mid", "static.privacy_stability_scan", lambda c: "Log.*" in c["name"] or "allowBackup" in c["name"] or "no_backup" in c["name"]),
         "allowBackup=false、dataExtractionRulesで root/database/sharedpref をクラウドバックアップ・端末間転送から除外。ログは例外2件のみで内容に画面・音声・プロンプトを含まない。"),
        ("記憶削除", "実測: MemoryArchive.delete/deleteWork/tombstone/再読込、NarrativeMemory.deleteWork/forgetEvent",
         "probe: memory.archive_deletion " + probe_status("new", "memory.archive_deletion"),
         "N/A（記憶アーカイブ未実装）",
         "N/A（記憶アーカイブ未実装）",
         "削除データの復活は 0件（削除→flush→再読込後の検索・blob復号で確認）。ただし F-002（最新記憶の削除後再起動で新規追加が失敗）、F-011（フィルタ時の想起漏れ）を確認。"),
        ("ネットワーク障害 / オフライン", "実測: CloudConsent offline、Rules.visualObservation offline、CallBudget失敗バックオフ、シナリオ(offline/API障害)",
         f"CloudConsent {probe_status('new','privacy.consent_and_permission_gates')} / CallBudget 41件中 {probe_status('new','api.usage_and_budget')} / シナリオAPI/network失敗時の例外 {versions['new']['scenario'].get('stability',{}).get('exceptions','N/A') if versions['new'].get('scenario',{}).get('available') else 'N/A'}",
         "CallBudget未実装", "CallBudget/CloudConsentなし",
         "オフライン時はクラウド不許可。API失敗は 30s→60s→…→15分 の指数バックオフ。シナリオのAPI障害・ネットワーク切断で未捕捉例外なし。"),
        ("モデル読み込み失敗", "実測: SileroVadGate の Provider 例外/LinkageError/欠如、PerceptionBackends の未検証・例外・不正 refinement",
         f"vad {probe_status('new','audio.vad_gate')} / backends {probe_status('new','privacy.perception_backends')} / uncertainty {probe_status('new','privacy.uncertainty_policy')}",
         f"backends {probe_status('old','privacy.perception_backends')} (legacy harnessのため個別N/A)",
         f"vad {probe_status('mid','audio.vad_gate')} / backends {probe_status('mid','privacy.perception_backends')}",
         "VADは例外・LinkageError・null providerで安全に unavailable へフォールバック。研究モジュールは NOT_IMPLEMENTED/未検証/メタデータ不足/同意不足/例外/不整合で fail-closed。"),
        ("画面取得失敗・FLAG_SECURE", "静的解析（FLAG_SECURE参照）+ シナリオの screen_ok=false / 権限取消・secure画面",
         f"static FLAG_SECURE {probe_status('new','static.privacy_stability_scan', lambda c: 'FLAG_SECURE' in c['name'])} / シナリオ画面不可 {versions['new']['scenario']['events']['screen_unavailable'] if versions['new'].get('scenario',{}).get('available') else 'N/A'}件・復帰 {versions['new']['scenario']['events']['screen_recoveries'] if versions['new'].get('scenario',{}).get('available') else 'N/A'}件",
         "N/A", "N/A",
         "画面不可イベント中も未捕捉例外なし。画面取得不可は ContextEngine の sensor で『使えない情報源』としてプロンプトに明示される（stability.context_engine で実測）。"),
        ("音声取得失敗", "実測: AudioEchoGuard / SileroVadGate + シナリオ audio_ok=false",
         f"echo {probe_status('new','audio.echo_guard')} / シナリオ音声不可 {versions['new']['scenario']['events']['audio_unavailable'] if versions['new'].get('scenario',{}).get('available') else 'N/A'}件",
         "N/A", "N/A",
         "マイク未取得時はユーザー発話と断定しない。ただし F-001 の状態残存バグあり。"),
    ]
    for r in rows:
        lines.append("| " + " | ".join(str(x).replace("|", "/") for x in r) + " |")
    lines.append("\n## 3. 静的解析の詳細（Phase 9）\n")
    facts = versions["new"].get("static_facts", {})
    lines.append(f"- Javaクラス数: {facts.get('java_classes')}、行数: {facts.get('java_lines')}、単体テストファイル: {facts.get('unit_test_files')}（@Test 約 {facts.get('unit_test_methods_approx')}件）、計装テストファイル: {facts.get('android_test_files')}")
    lines.append(f"- 権限: {', '.join('`' + p + '`' for p in facts.get('permissions', []))}")
    lines.append(f"- exported コンポーネント: {', '.join('`' + p + '`' for p in facts.get('exported_components', []))}（ランチャーActivityとAccessibilityServiceのみ）")
    lines.append(f"- ソース中の URL ホスト: {', '.join(facts.get('hosts', []))}")
    lines.append(f"- Log 呼び出し総数: {facts.get('log_statements')}、機微情報を含む候補: {len(facts.get('sensitive_log_candidates', []))}")
    lines.append("\n### 静的解析チェック一覧（Phase 9）\n")
    for p in versions["new"].get("probes_all", []):
        if p.get("id") == "static.privacy_stability_scan":
            for c in p.get("cases", []):
                lines.append(f"- {'✅' if c['ok'] else '❌'} {c['name']}" + (f" — `{c.get('evidence','')}`" if c.get("evidence") else ""))
    lines.append("\n## 4. プライバシー・安定性に関する発見事項\n")
    for c in failures["cases"]:
        if c["capability"] in ("privacy", "stability", "audio_recognition", "long_term_memory", "visual_recognition"):
            lines.append(f"- **{c['id']} [{c['severity']}] {c['title']}** — 影響: {c['impact']} 修正候補: {c['fix_candidate']}")
    lines.append("\n## 5. 未検証（実機・OS依存）\n")
    for item, reason, _ in UNVERIFIED_DEVICE_ITEMS:
        if any(k in item for k in ("実機", "電池", "描画", "権限", "Astra", "DeepSeek", "SQLite", "カメラ", "音声")):
            lines.append(f"- **{item}**: {reason}")
    lines.append("\n## 6. 再現方法\n")
    lines.append("```powershell\ncd research/independent-quality-lab\npython BENCHMARK_RUNNER\\run_benchmark.py --skip-longterm   # プローブ・シナリオ・静的解析・レポート\npython LONG_TERM_SIMULATOR\\run_longterm.py               # 長期シミュレーション（任意・数分）\n```\n")
    lines.append("個別probeの実行: `java -cp build/<role>/quality;... dev.muse.plus.QualityHarness probes` 等。詳細は `REPRODUCE.md`。\n")
    return "\n".join(lines) + "\n"


def build_dashboard_data(results: dict) -> dict:
    versions = results["versions"]
    root = Path(__file__).resolve().parents[2]
    frozen_path = root / "HUMAN_EVALUATION" / "frozen_candidate_responses.json"
    frozen = __import__("json").loads(frozen_path.read_text(encoding="utf-8")) if frozen_path.exists() else {"candidates": []}
    dash = {
        "frozen_candidates": frozen,
        "schema": "engawa-quality-lab/dashboard/1.0",
        "generated_at": results["environment"]["run_at"],
        "lab_version": results["environment"]["lab_version"],
        "artificial_notice": results["environment"]["artificial_notice"],
        "refs": results["environment"]["refs"],
        "phase10": results["environment"].get("phase10"),
        "scenario_corpus": results["environment"]["scenario_corpus"],
        "tools": results["environment"].get("tools"),
        "capabilities": {r: versions[r]["capabilities"] for r in versions},
        "comparison": results["comparison"],
        "failures": results["failures"],
        "unverified": results["comparison"].get("unverified", []),
        "proxy_quality": results.get("conversation_quality_proxy"),
        "longterm": results.get("longterm"),
        "scenarios": {r: {k: v for k, v in (versions[r].get("scenario") or {}).items()} for r in versions},
        "privacy": {r: {
            "facts": versions[r].get("static_facts", {}),
            "static_probe": next((p for p in versions[r].get("probes_all", []) if p.get("id") == "static.privacy_stability_scan"), None),
            "probes": [p for p in versions[r].get("probes_all", []) if p.get("capability") in ("privacy",) or p.get("id", "").startswith(("audio.echo_guard", "privacy."))],
        } for r in versions},
        "api_cost": _api_cost_summary(results),
        "memory_capacity": _memory_capacity_summary(results),
        "regression_tests": results.get("regression_tests", {}),
        "evidence_labels": EVIDENCE_LABELS,
        "capability_labels": CAP_LABELS,
    }
    return dash


def _api_cost_summary(results: dict) -> dict:
    out = {"evidence_type": "estimate", "note": "価格表 (deepseek-flash 2026-12-16 peak/off-peak) と仮想時間シミュレーションによる推計。実請求ではない。有料API追加呼び出し0回。"}
    lt = (results.get("longterm") or {}).get("roles", {}).get("new", {})
    if lt.get("available"):
        out["horizons"] = [{
            "key": h["key"], "gate_asks": h.get("gate_asks"), "gate_calls_per_hour": h.get("gate_calls_per_hour"),
            "gate_local_rate": h.get("gate_local_rate"), "estimated_api_cost_usd": h.get("estimated_api_cost_usd"),
            "estimated_api_cost_jpy": h.get("estimated_api_cost_jpy"),
            "estimated_api_cost_jpy_per_30days": h.get("estimated_api_cost_jpy_per_30days"),
        } for h in lt.get("horizons", [])]
    # price probe metrics from new
    for p in results["versions"].get("new", {}).get("probes_all", []):
        if p.get("id") == "api.usage_and_budget":
            out["price_checks_passed"] = f"{p.get('passed')}/{p.get('total')}"
            out["readme_monthly_jpy_recomputed"] = p.get("metrics", {}).get("readme_monthly_jpy_recomputed")
    return out


def _memory_capacity_summary(results: dict) -> dict:
    roles = {}
    for role, v in results["versions"].items():
        probes = {p["id"]: p for p in v.get("probes_all", [])}
        roles[role] = {
            "narrative_recall": probes.get("memory.narrative_recall", {}).get("score"),
            "archive_core": probes.get("memory.archive_core", {}).get("score"),
            "archive_deletion": probes.get("memory.archive_deletion", {}).get("score"),
            "salient_index": probes.get("memory.salient_index", {}).get("score"),
        }
    return {"evidence_type": "measured_jvm", "roles": roles}


def longterm_markdown(lt: dict) -> str:
    role = "new" if lt.get("roles", {}).get("new", {}).get("available") else ("mid" if lt.get("roles", {}).get("mid", {}).get("available") else None)
    if not role:
        return "長期シミュレーション結果なし（対象refに純Javaの記憶クラスが無い、または --skip-longterm）。"
    rows = lt["roles"][role]["horizons"]
    lines = [f"対象: **{role}**（仮想時間 JVM シミュレーション。実機の発熱・電池・描画・Android SQLite実容量は未検証）\n",
             "| 仮想時間 | 稼働h | フレーム | 物語イベント | 記憶追加(一意) | アーカイブ総数/active | アーカイブRAM推計 | 想起index | 想起平均µs | 想起ヒット率 | 他作品top1率 | 復活件数 | 最新削除後add | ヒープ増(JVM) | DB代理 |",
             "| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |"]
    for h in rows:
        def v(k):
            x = h.get(k)
            return "-" if x is None else x
        db = h.get("db_proxy") or {}
        lines.append(f"| {h['key']} | {v('active_hours')} | {v('frames_processed')} | {v('story_events_stored')} | {v('memory_unique_added')} | "
                     f"{v('archive_total_stored')}/{v('archive_active')} | {round((h.get('archive_ram_bytes_est') or 0)/1024)}KB | {v('recall_index_size')} | "
                     f"{v('recall_mean_us')} | {v('recall_hit_rate')} | {v('cross_work_top1_rate')} | {v('deletion_resurrection_count')} | "
                     f"{v('add_after_deleting_newest_then_reload')} | {v('heap_delta_kb_jvm')}KB | {round(db.get('sqlite_file_bytes',0)/1024)}KB |")
    lines.append("\n| 仮想時間 | API ASK | LOCAL率 | ASK/時 | 推定API費用(JPY) | 30日換算(JPY) | 発話(proxy) | 反復抑止 | バス最大/容量 | 音声最大深さ | 音声drop |")
    lines.append("| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |")
    for h in rows:
        def v(k):
            x = h.get(k)
            return "-" if x is None else x
        lines.append(f"| {h['key']} | {v('gate_asks')} | {v('gate_local_rate')} | {v('gate_calls_per_hour')} | {v('estimated_api_cost_jpy')} | "
                     f"{v('estimated_api_cost_jpy_per_30days')} | {v('utterances_spoken')}/{v('utterance_attempts')} | {v('utterances_repeat_suppressed')} | "
                     f"{v('bus_max_size')}/{v('bus_capacity')} | {v('audio_max_channel_depth')} | {v('audio_dropped_total')} |")
    lines.append("\n- **増加の実測**: 上記の記憶・イベント・バス・アーカイブは仮想時間に沿って実際に追加・検索・期限切れさせた件数。"
                 "記憶追加は同一本文・出所・種別・作品・人物の重複キーを製品側が統合するため『記憶追加(一意)』は試行数より少なくなる。")
    lines.append("- **メモリ**: JVMヒープ増は `System.gc()` 後の実測だが参考値。AndroidプロセスのPSS/ネイティブメモリではない。"
                 "アーカイブRAM/インデックス容量は製品の推計式。")
    lines.append("- **検索速度**: 想起は製品の NarrativeMemory.context / MemoryArchive.search の実測ナノ秒。JIT・コールドスタートを含む。実機ではより遅く、モバイルSoC・SQLite I/Oは未測定。")
    lines.append("- **記憶の混同・誤記憶**: 想起行に含まれる他作品ラベル(『別作品』)率と、他作品行が先頭に来た率(top1)を記録。誤記憶の復活は削除後再読込検索で0件。"
                 "ただし F-002（最新記憶削除後再起動で新規追加失敗）と F-011（フィルタ時想起漏れ）を別途確認。")
    lines.append("- **反復・マンネリ**: 固定12テンプレートを巡回させる代理モデルで CoViewingDirector に通した。反復抑止は機能するが、テンプレート固定のため会話の新鮮さは代理評価であり実LLMの冗長性は未検証。")
    lines.append("- **API費用**: ApiCostGate のトークン推計 × ApiUsage 価格表（キャッシュヒット0、半分をピーク時間と仮定しない一律オフピーク/ピーク時刻計算）による推計。実請求ではない。")
    lines.append("- **キュー**: CognitionEventBus は全オファーで容量512以内、AudioFanout は10分×複数ウィンドウのストレスで容量内・ドロップ計数を確認。")
    lines.append("- **仮想時間で未検証**: 実機発熱、電池消費、描画負荷(FPS/GPU)、ネイティブライブラリのメモリ、実SQLite容量、実APIレイテンシ/費用。")
    return "\n".join(lines)



def write_all(root: Path, results: dict) -> None:
    write_failure_cases(root, results["failures"])
    write_model_comparison_csv(root, results)
    (root / "REGRESSION_REPORT.md").write_text(render_regression_report(results), encoding="utf-8", newline="\n")
    (root / "PRIVACY_TEST_REPORT.md").write_text(render_privacy_report(results), encoding="utf-8", newline="\n")
    dash = build_dashboard_data(results)
    write_json(root / "results" / "evaluation_results.json", results)
    write_json(root / "results" / "dashboard_data.json", dash)
    dash_dir = root / "DASHBOARD" / "data"
    dash_dir.mkdir(parents=True, exist_ok=True)
    write_json(dash_dir / "dashboard_data.json", dash)
    (dash_dir / "dashboard_data.js").write_text("window.ENGAWA_QA_DATA = " + json.dumps(dash, ensure_ascii=False) + ";\n", encoding="utf-8", newline="\n")
    shutil.copyfile(root / "results" / "evaluation_results.json", dash_dir / "evaluation_results.json")
