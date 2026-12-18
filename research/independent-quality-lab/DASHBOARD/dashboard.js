/* Engawa Independent Quality Lab - standalone local dashboard (no external libraries, no network). */
(function () {
  "use strict";
  const $ = (sel, root) => (root || document).querySelector(sel);
  const $$ = (sel, root) => Array.from((root || document).querySelectorAll(sel));
  const esc = (v) => String(v === null || v === undefined ? "" : v)
    .replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;").replace(/"/g, "&quot;").replace(/'/g, "&#39;");
  const fmt = (v, d = 1) => (v === null || v === undefined || Number.isNaN(Number(v))) ? "N/A" : Number(v).toFixed(d);
  const fmtInt = (v) => (v === null || v === undefined) ? "N/A" : Number(v).toLocaleString("ja-JP");
  const pct = (v) => (v === null || v === undefined) ? "N/A" : (Number(v) * 100).toFixed(1) + "%";
  const kb = (v) => (v === null || v === undefined) ? "N/A" : (Number(v) / 1024).toFixed(1) + " KB";
  const ROLE_NAMES = { old: "main (旧)", mid: "Phase 8 (中間)", new: "Phase 9 (新)" };
  const CAP_FALLBACK = { visual_recognition: "視覚認識", audio_recognition: "音声認識", time_sync: "時間同期", spontaneous_speech: "自発的発言",
    long_term_memory: "長期記憶", personality: "人格", emotion: "感情", nonverbal_reaction: "非言語反応", api_usage: "API使用量",
    privacy: "プライバシー", stability: "アプリの安定性", conversation_quality: "会話品質" };
  const STATUS_JP = { measured: "実測", "measured+proxy": "実測+代理", partial: "一部不合格", proxy_only: "代理のみ", not_implemented: "未実装" };
  const EVIDENCE_JP = { measured_jvm: "実測(JVM)", "measured_jvm+proxy_ground_truth": "実測+QA正解", "measured_jvm+static_analysis": "実測+静的",
    static_analysis: "静的解析", proxy: "代理", estimate: "推計", measured_jvm_virtual_time: "実測(仮想時間)", proxy_db: "代理DB", device_unverified: "未検証" };
  const SEV_JP = { critical: "緊急", high: "高", medium: "中", low: "低", info: "情報" };
  const STATUS_CLASS = { measured: "good", "measured+proxy": "good", partial: "warn", proxy_only: "info", not_implemented: "muted" };

  let DATA = null;
  let state = { sev: "all", cap: "all", roleDetail: {}, compareIndex: 0, compareRatings: {}, compareOrder: [] };

  // ---------------------------------------------------------------- data loading
  function normalizeDashboard(d) {
    if (d && d.schema === "engawa-quality-lab/dashboard/1.0") return d;
    if (d && d.schema === "engawa-quality-lab/results/1.0") {
      const versions = d.versions || {};
      const roles = Object.keys(versions);
      const caps = {}; const scenarios = {}; const privacy = {};
      roles.forEach((r) => {
        const v = versions[r];
        caps[r] = v.capabilities || {};
        scenarios[r] = v.scenario || { available: false };
        const probes = v.probes_all || [];
        privacy[r] = { facts: v.static_facts || {}, static_probe: probes.find((p) => p.id === "static.privacy_stability_scan") || null,
          probes: probes.filter((p) => (p.capability === "privacy") || (p.id || "").startsWith("audio.echo_guard") || (p.id || "").startsWith("privacy.")) };
      });
      const capsLabel = CAP_FALLBACK;
      const ltNew = (((d.longterm || {}).roles || {}).new || {});
      const api = { evidence_type: "estimate", note: "推計。実請求ではない。", horizons: (ltNew.horizons || []).map((h) => ({
        key: h.key, gate_asks: h.gate_asks, gate_calls_per_hour: h.gate_calls_per_hour, gate_local_rate: h.gate_local_rate,
        estimated_api_cost_usd: h.estimated_api_cost_usd, estimated_api_cost_jpy: h.estimated_api_cost_jpy, estimated_api_cost_jpy_per_30days: h.estimated_api_cost_jpy_per_30days })) };
      const mem = { evidence_type: "measured_jvm", roles: {} };
      roles.forEach((r) => {
        const pr = {}; (versions[r].probes_all || []).forEach((p) => { pr[p.id] = p; });
        mem.roles[r] = { narrative_recall: (pr["memory.narrative_recall"] || {}).score, archive_core: (pr["memory.archive_core"] || {}).score,
          archive_deletion: (pr["memory.archive_deletion"] || {}).score, salient_index: (pr["memory.salient_index"] || {}).score };
      });
      return {
        schema: "engawa-quality-lab/dashboard/1.0", generated_at: d.environment.run_at, lab_version: d.environment.lab_version,
        artificial_notice: d.environment.artificial_notice, refs: d.environment.refs, phase10: d.environment.phase10,
        scenario_corpus: d.environment.scenario_corpus, capabilities: caps, comparison: d.comparison, failures: d.failures,
        unverified: (d.comparison || {}).unverified || d.unverified_device_items || [], proxy_quality: d.conversation_quality_proxy,
        longterm: d.longterm, scenarios, privacy, api_cost: api, memory_capacity: mem, regression_tests: d.regression_tests,
        evidence_labels: d.evidence_vocabulary, capability_labels: capsLabel, frozen_candidates: null, loaded_from: "evaluation_results.json"
      };
    }
    throw new Error("未対応のJSONスキーマです: " + (d && d.schema));
  }

  function setData(raw, sourceName) {
    const prevFrozen = DATA && DATA.frozen_candidates;
    DATA = normalizeDashboard(raw);
    if (!DATA.frozen_candidates && prevFrozen) DATA.frozen_candidates = prevFrozen;
    if (!DATA.frozen_candidates && window.ENGAWA_QA_DATA) DATA.frozen_candidates = window.ENGAWA_QA_DATA.frozen_candidates;
    state.compareIndex = 0; state.compareRatings = {}; state.compareOrder = [];
    $("#data-source").textContent = sourceName || "embedded data";
    renderAll();
  }

  // ---------------------------------------------------------------- small builders
  function capLabel(cap) { return (DATA.capability_labels || CAP_FALLBACK)[cap] || cap; }
  function roleLabel(r) {
    const m = (DATA.refs || {})[r];
    if (m && (m.role_label || m.label)) return m.role_label || m.label;
    return ROLE_NAMES[r] || r;
  }
  function statusChip(st) { return `<span class="chip ${STATUS_CLASS[st] || "muted"}">${esc(STATUS_JP[st] || st || "N/A")}</span>`; }
  function evChip(e) { return `<span class="chip muted">${esc(EVIDENCE_JP[e] || e || "")}</span>`; }
  function barRow(label, value, max, cls, suffix) {
    const w = max > 0 && value !== null && value !== undefined ? Math.max(0, Math.min(100, (Number(value) / max) * 100)) : 0;
    return `<div class="bar-row"><div title="${esc(label)}">${esc(label)}</div><div class="bar-track"><div class="bar-fill ${cls || ""}" style="width:${w}%"></div></div><div class="num">${esc(suffix !== undefined ? suffix : fmt(value, 1))}</div></div>`;
  }
  function panelTable(headers, rows, cls) {
    return `<div class="table-wrap"><table class="${cls || ""}"><thead><tr>${headers.map((h) => `<th>${h}</th>`).join("")}</tr></thead><tbody>${rows.map((r) => `<tr>${r.map((c) => `<td>${c}</td>`).join("")}</tr>`).join("")}</tbody></table></div>`;
  }

  // ---------------------------------------------------------------- header & overview
  function renderHeader() {
    const refs = DATA.refs || {};
    $("#refs-line").innerHTML = Object.keys(refs).map((r) => {
      const m = refs[r];
      return `<span class="chip info" title="${esc(m.subject || "")}">${esc(roleLabel(r))}: <code>${esc((m.commit || "").slice(0, 12))}</code></span>`;
    }).join(" ");
    $("#generated-at").textContent = `${DATA.generated_at || "?"} / Lab v${DATA.lab_version || "?"}`;
    $("#artificial-notice").textContent = DATA.artificial_notice || "人工データのみ";
  }

  function renderOverview() {
    const roles = Object.keys(DATA.capabilities || {});
    const cards = roles.map((r) => {
      const caps = DATA.capabilities[r] || {};
      const scored = Object.values(caps).filter((c) => c.score !== null && c.score !== undefined && c.status !== "proxy_only");
      const avg = scored.length ? scored.reduce((a, c) => a + c.score, 0) / scored.length : null;
      const measured = scored.filter((c) => c.status === "measured" || c.status === "measured+proxy").length;
      const partial = scored.filter((c) => c.status === "partial").length;
      const ni = Object.values(caps).filter((c) => c.status === "not_implemented").length;
      const m = (DATA.refs || {})[r] || {};
      return `<div class="card"><h4>${esc(roleLabel(r))}</h4><div class="big">${fmt(avg, 1)}<span class="small muted"> / 100 平均</span></div>
        <div class="small mono">${esc((m.commit || "").slice(0, 10))}</div>
        <div style="margin-top:6px"><span class="chip good">実測 ${measured}</span> <span class="chip warn">一部不合格 ${partial}</span> <span class="chip muted">未実装 ${ni}</span></div></div>`;
    }).join("");
    $("#overview-cards").innerHTML = cards;
    const fsum = (DATA.failures || {}).summary || {};
    const sev = fsum.by_severity || {};
    $("#finding-cards").innerHTML = Object.keys(SEV_JP).map((s) => `<div class="card"><h4>${SEV_JP[s]}</h4><div class="big" style="color:${s === "high" || s === "critical" ? "var(--bad)" : s === "medium" ? "var(--warn)" : "var(--ink)"}">${sev[s] || 0}</div><div class="small">${s}</div></div>`).join("");
    const p10 = DATA.phase10 || {};
    $("#phase10-banner").innerHTML = p10.exists
      ? `<div class="banner good">Phase 10 ref が指定されています: <code>${esc((p10.branches || []).join(", "))}</code></div>`
      : `<div class="banner">⚠ Phase 10 はリポジトリに存在しません（origin全ブランチ・全履歴・タグを確認）。本評価は <b>main（旧） / Phase 8（中間） / Phase 9（最新）</b> を比較しています。詳細: <code>F-019</code></div>`;
    const m = DATA.scenario_corpus || {};
    $("#corpus-banner").innerHTML = `<div class="banner info">共同体験シナリオ: <b>${fmtInt(m.total)}</b>件（人工・構造シグネチャ一意 ${fmtInt(m.unique_structural_signatures)} / 重複 ${fmtInt(m.structural_signature_duplicates)}）、総イベント ${fmtInt(m.total_events)}、発言期待 ${fmtInt(m.total_speech_opportunities)}、保留期待 ${fmtInt(m.total_hold_expectations)}、想起プローブ ${fmtInt(m.total_recall_probes)}。すべて架空データです。</div>`;
  }

  // ---------------------------------------------------------------- comparison
  function renderComparison() {
    const caps = DATA.capabilities || {};
    const roles = ["old", "mid", "new"].filter((r) => caps[r]);
    const capIds = Object.keys(CAP_FALLBACK).filter((c) => roles.some((r) => caps[r][c]));
    let html = "";
    const comp = DATA.comparison || {};
    const pairOld = (comp.pairs || {}).old || { capabilities: [] };
    const classOf = {}; pairOld.capabilities.forEach((row) => { classOf[row.capability] = row; });
    html += `<div class="legend"><span><i style="background:#9aa7ab"></i>main (旧)</span><span><i style="background:#6f9aa8"></i>Phase 8 (中間)</span><span><i style="background:#1f4e5f"></i>Phase 9 (新)</span><span>スコア = 合格チェック / 全チェック（件数重み）</span></div>`;
    capIds.forEach((c) => {
      const row = classOf[c];
      let delta = "";
      if (row && row.delta !== null && row.delta !== undefined) {
        const cls = row.delta >= 2 ? "good" : row.delta <= -2 ? "bad" : "muted";
        delta = `<span class="chip ${cls}">旧→新 ${row.delta >= 0 ? "+" : ""}${fmt(row.delta, 1)}</span>`;
      }
      html += `<div class="card" style="margin:8px 0"><div style="display:flex;justify-content:space-between;gap:8px;flex-wrap:wrap;align-items:center">
        <b>${esc(capLabel(c))}</b><div>${roles.map((r) => { const cc = caps[r][c] || {}; return `<span class="chip ${STATUS_CLASS[cc.status] || "muted"}" title="${esc(cc.status || "")}">${r}: ${cc.score === null || cc.score === undefined ? "N/A" : fmt(cc.score, 1)}</span>`; }).join(" ")} ${delta}</div></div>
        <div style="margin-top:6px">${roles.map((r) => { const cc = caps[r][c] || {}; return barRow(roleLabel(r), cc.score === null || cc.score === undefined ? 0 : cc.score, 100, r, cc.score === null || cc.score === undefined ? "N/A" : fmt(cc.score, 1)); }).join("")}</div></div>`;
    });
    $("#cap-bars").innerHTML = html;

    // detailed table
    const rows = capIds.map((c) => {
      const cells = roles.map((r) => { const cc = caps[r][c] || {}; return `${cc.score === null || cc.score === undefined ? "N/A" : fmt(cc.score, 1)} ${statusChip(cc.status)}`; });
      const row = classOf[c];
      const cls = row ? ({ improved: "改善", regressed: "悪化", unchanged: "同等", added: "新規追加", missing_in_new: "新で欠落", both_not_implemented: "両者未実装", coverage_changed: "カバレッジ差" }[row.class] || row.class) : "-";
      const fcount = ((caps.new || {})[c] || {}).failed_checks ? caps.new[c].failed_checks.length : 0;
      return [`<b>${esc(capLabel(c))}</b>`, ...cells, esc(cls), fcount ? `<span class="chip bad">${fcount}件</span>` : `<span class="chip good">0</span>`];
    });
    $("#cap-table").innerHTML = panelTable(["能力", ...roles.map(roleLabel), "旧→新 分類", "新の失敗チェック"], rows);
    renderDeltas(comp);
    renderCapDetails();
  }

  function renderDeltas(comp) {
    const imp = comp.improvements || [], reg = comp.regressions || [], added = comp.added || [], unv = DATA.unverified || [];
    $("#improved-list").innerHTML = (imp.length ? imp : []).map((x) => `<li><b>${esc(x.label)}</b>${x.pair ? ` <span class="chip muted">${esc(x.pair)}</span>` : ""}: ${fmt(x.from, 1)} → ${fmt(x.to, 1)} <span class="chip good">+${fmt(x.delta, 1)}</span></li>`).join("") || `<li class="muted">共通probeでの改善は該当なし（新機能probeと新規追加能力は別掲）</li>`;
    $("#added-list").innerHTML = (added || []).map((x) => `<li><b>${esc(x.label)}</b>: 旧は未実装 → 新 ${fmt(x.to, 1)} <span class="chip info">新規追加</span></li>`).join("") || `<li class="muted">該当なし</li>`;
    $("#regressed-list").innerHTML = (reg || []).map((x) => `<li><b>${esc(x.label)}</b>${x.pair ? ` <span class="chip muted">${esc(x.pair)}</span>` : ""}: ${fmt(x.from, 1)} → ${fmt(x.to, 1)} <span class="chip bad">${fmt(x.delta, 1)}</span></li>`).join("") || `<li class="muted">共通probeでのスコア悪化は検出されず（新機能probeの未合格・未合格チェックは FAILURE_CASES を参照）</li>`;
    $("#unverified-list").innerHTML = unv.map((u) => `<li><b>${esc(u.item)}</b> <span class="chip muted">未検証</span><br><span class="small muted">${esc(u.reason)}</span></li>`).join("") || `<li class="muted">なし</li>`;
    const nfp = comp.new_feature_probes || [];
    const nfpEl = document.getElementById("new-feature-probes");
    if (nfpEl) nfpEl.innerHTML = nfp.length ? `<h4>新機能probe（新バージョンのみ・共通比較に含めない）</h4>` + panelTable(["比較", "能力", "新のみprobe", "合格/全", "合格率"], nfp.map((e) => [esc(e.pair), esc(e.label), e.probes.map((x) => `<code>${esc(x)}</code>`).join(" "), `${e.passed}/${e.checks}`, pct(e.pass_rate / 100)])) : "";
    const fc = comp.failed_checks_in_new || [];
    const uniq = []; const seen = new Set();
    fc.forEach((f) => { const k = (f.probe || "") + "|" + (f.name || ""); if (!seen.has(k)) { seen.add(k); uniq.push(f); } });
    $("#failed-checks-list").innerHTML = uniq.map((f) => `<tr><td>${evChip((((DATA.capabilities || {}).new || {})[f.capability] || {}).evidence_types?.[0])}</td><td>${esc(capLabel(f.capability))}</td><td><code>${esc(f.probe)}</code></td><td>${esc(f.name)}</td><td>${esc(f.expected)}</td><td>${esc(f.actual)}</td><td>${f.finding ? `<a href="#fail-${esc(f.finding)}"><span class="chip bad">${esc(f.finding)}</span></a>` : "-"}</td></tr>`).join("");
  }

  function renderCapDetails() {
    const role = $("#detail-role").value || "new";
    const caps = (DATA.capabilities || {})[role] || {};
    const html = Object.keys(CAP_FALLBACK).filter((c) => caps[c]).map((c) => {
      const cc = caps[c];
      const probes = (cc.probes || []).map((p) => {
        const failed = (p.cases || []).filter((x) => !x.ok).slice(0, 12);
        return `<div class="probe"><div style="display:flex;justify-content:space-between;gap:6px"><span class="name">${esc(p.name || p.id)}</span><span class="score">${p.skipped ? "対象外" : fmt(p.score, 1)}</span></div>
          <div class="small muted"><code>${esc(p.id)}</code> ${p.skipped ? "" : `${p.passed}/${p.total}`} ${evChip(p.evidence_type)}</div>
          ${failed.length ? `<ul class="fail-list">${failed.map((f) => `<li>${f.finding ? `<b>[${esc(f.finding)}]</b> ` : ""}${esc(f.name)} <span class="muted">(期待 ${esc(f.expected)} / 実際 ${esc(f.actual)})</span></li>`).join("")}</ul>` : ""}
          ${p.detail ? `<div class="small muted" style="margin-top:4px">${esc(p.detail)}</div>` : ""}</div>`;
      }).join("");
      return `<details ${c === "visual_recognition" || c === "long_term_memory" ? "" : ""}><summary>${esc(capLabel(c))} — ${cc.score === null || cc.score === undefined ? "N/A" : fmt(cc.score, 1)} ${statusChip(cc.status)} <span class="small muted">${cc.checks_passed}/${cc.checks_total} checks ${(cc.evidence_types || []).map(evChip).join(" ")}</span></summary>
        <div class="muted small">共通probe: ${(cc.probes || []).filter((p) => !p.skipped).length}件 / 全probe: ${(cc.probes || []).length}件</div>
        <div class="probe-grid">${probes || '<div class="muted small">実行可能なプローブなし</div>'}</div></details>`;
    }).join("");
    $("#cap-details").innerHTML = html;
  }

  // ---------------------------------------------------------------- scenarios
  function renderScenarios() {
    const sc = DATA.scenarios || {};
    const roles = ["old", "mid", "new"].filter((r) => sc[r] && sc[r].available);
    if (!roles.length) { $("#scenario-summary").innerHTML = `<div class="banner">長期・共通シナリオ結果はありません（旧バージョンは対象クラス未実装）。</div>`; return; }
    const rows = [
      ["応答率（発言期待に対する発言）", roles.map((r) => pct(sc[r].proposals.response_rate))],
      ["誤って黙った率（発言期待に応えず）", roles.map((r) => pct(sc[r].proposals.erroneous_silence_rate))],
      ["誤って発言した率（保留期待で発言）", roles.map((r) => pct(sc[r].proposals.erroneous_speech_rate))],
      ["保留期待の遵守率", roles.map((r) => pct(sc[r].proposals.hold_compliance_on_hold_expected))],
      ["想起ヒット率", roles.map((r) => pct(sc[r].recall.hit_rate) + ` (${sc[r].recall.hits}/${sc[r].recall.probes})`)],
      ["文脈ゲート consult 率", roles.map((r) => pct(sc[r].gate.consult_rate))],
      ["未捕捉例外", roles.map((r) => fmtInt(sc[r].stability.exceptions))],
      ["画面取得不可 / 復帰イベント", roles.map((r) => `${fmtInt(sc[r].events.screen_unavailable)} / ${fmtInt(sc[r].events.screen_recoveries)}`)],
      ["音声取得不可イベント", roles.map((r) => fmtInt(sc[r].events.audio_unavailable))],
      ["API障害 / ネットワーク切断イベント", roles.map((r) => `${fmtInt(sc[r].events.api_failures)} / ${fmtInt(sc[r].events.network_offline)}`)],
    ];
    $("#scenario-summary").innerHTML = `<div class="legend"><span>回答率・誤回答率・保留率は別々に記録。沈黙を続けるだけでは応答率が下がり高得点にならない設計。</span></div>` +
      panelTable(["指標", ...roles.map((r) => esc(roleLabel(r)).replace(" (新)", " (Phase 9)"))], rows.map((r) => [`${esc(r[0])}`, ...r[1].map((x) => esc(x))]));
    // ext
    const ext = (sc.new || {}).ext;
    if (ext) {
      $("#scenario-ext").innerHTML = `<div class="grid cols-4">
        <div class="card"><h4>ScreenChangeAnalyzer 一致率</h4><div class="big">${pct(ext.visual_accuracy)}</div><div class="small">${ext.visual_match}/${ext.visual_frames} フレーム（合成グリッド）</div></div>
        <div class="card"><h4>ApiCostGate LOCAL 率</h4><div class="big">${pct(ext.gate_local_rate)}</div><div class="small">ASK ${fmtInt(ext.gate_ask)} / LOCAL ${fmtInt(ext.gate_local)}</div></div>
        <div class="card"><h4>CognitionEventBus 最大サイズ</h4><div class="big">${fmtInt(ext.bus_max_size)}</div><div class="small">accepted ${fmtInt(ext.bus_accepted)} / dup ${fmtInt(ext.bus_duplicate)} / merged ${fmtInt(ext.bus_merged)}</div></div>
        <div class="card"><h4>BodyPresence / Archive</h4><div class="big">${fmtInt(ext.presence_motions)} <span class="small">motions</span></div><div class="small">不正ID ${fmtInt(ext.presence_invalid_ids)} / Archive想起 ${ext.archive_recall_hits}/${ext.archive_recall}</div></div></div>`;
    }
    // category table for new
    const bycat = (sc.new || {}).by_category || {};
    const catRows = Object.keys(bycat).map((cat) => {
      const c = bycat[cat];
      return [esc(cat), fmtInt(c.scenarios), pct(c.response_rate), pct(c.hold_compliance), pct(c.recall_hit_rate),
        c.visual_accuracy === null || c.visual_accuracy === undefined ? "-" : pct(c.visual_accuracy),
        c.api_gate_local_rate === null || c.api_gate_local_rate === undefined ? "-" : pct(c.api_gate_local_rate), fmtInt(c.exceptions)];
    });
    $("#scenario-cats").innerHTML = panelTable(["カテゴリ", "件数", "応答率", "保留遵守率", "想起ヒット率", "視覚一致率", "API LOCAL率", "例外"], catRows);
    const bars = Object.keys(bycat).map((cat) => barRow(cat, bycat[cat].response_rate === null ? 0 : bycat[cat].response_rate * 100, 100, (bycat[cat].response_rate || 0) >= 0.99 ? "good" : "warn", pct(bycat[cat].response_rate))).join("");
    $("#scenario-activity").innerHTML = `<h4>カテゴリ別 応答率（Phase 9）</h4>` + bars;
  }

  // ---------------------------------------------------------------- API cost & memory/longterm
  function renderApiCost() {
    const api = DATA.api_cost || {};
    const hs = api.horizons || [];
    if (!hs.length) { $("#api-cost").innerHTML = `<div class="banner">長期シミュレーション未実行のためAPI費用推計はありません（<code>python LONG_TERM_SIMULATOR/run_longterm.py</code>）。</div>`; return; }
    const rows = hs.map((h) => [esc(h.key), fmtInt(h.gate_asks), fmt(h.gate_calls_per_hour, 1), pct(h.gate_local_rate), "$" + fmt(h.estimated_api_cost_usd, 4), "¥" + fmt(h.estimated_api_cost_jpy, 1), "¥" + fmt(h.estimated_api_cost_jpy_per_30days, 1)]);
    const maxYen = Math.max(...hs.map((h) => h.estimated_api_cost_jpy || 0), 1);
    $("#api-cost").innerHTML = `<div class="banner">${esc(api.note || "")} 価格: deepseek-flash (2026-12-16 peak/off-peak 表)・150 JPY/USD・キャッシュヒット0。READMEの59.7 calls/h試算の独立再計算: 約¥${fmt(api.readme_monthly_jpy_recomputed, 1)}/月（README主張 約¥335 と整合）。</div>` +
      `<div class="split"><div>${panelTable(["仮想時間", "ASK", "ASK/時", "LOCAL率", "推定USD", "推定JPY", "30日換算"], rows)}</div><div><h4>推定API費用 (JPY, 仮想時間)</h4>${barRow("peak bar", 0, 1, "", "")}<div class="spark">${hs.map((h) => `<div class="sb alt" style="height:${Math.max(3, 56 * (h.estimated_api_cost_jpy || 0) / maxYen)}px" title="${esc(h.key)}: ¥${fmt(h.estimated_api_cost_jpy, 1)}"></div>`).join("")}</div><div class="sb-labels">${hs.map((h) => `<span>${esc(h.key)}</span>`).join("")}</div><div class="small muted" style="margin-top:8px">人工イベント列（画面変化の一部を重要イベント扱い）に対する推計。実請求・実APIレイテンシ・実会話品質は未検証。</div></div></div>`;
  }

  function renderLongterm() {
    const lt = DATA.longterm || {};
    const roles = Object.keys(lt.roles || {});
    const role = (lt.roles || {}).new && lt.roles.new.available ? "new" : (roles.find((r) => lt.roles[r].available) || null);
    if (!role) { $("#longterm-body").innerHTML = `<div class="banner">長期シミュレーション結果はありません。</div>`; return; }
    const hs = lt.roles[role].horizons || [];
    $("#longterm-note").innerHTML = `<div class="banner">${esc(lt.disclosure || "")}</div>`;
    const rows = hs.map((h) => [esc(h.key), fmtInt(h.active_hours), fmtInt(h.frames_processed), fmtInt(h.story_events_stored), fmtInt(h.memory_unique_added),
      `${fmtInt(h.archive_total_stored)} / ${fmtInt(h.archive_active)}`, kb(h.archive_compressed_bytes), kb(h.archive_ram_bytes_est), fmtInt(h.recall_index_size),
      `${fmt(h.archive_query_mean_us, 0)} µs`, pct(h.archive_hit_rate), pct(h.recall_hit_rate), pct(h.cross_work_top1_rate), fmtInt(h.deletion_resurrection_count),
      h.add_after_deleting_newest_then_reload === undefined ? "-" : `${h.add_after_deleting_newest_then_reload}${h.add_after_newest_delete_fails ? " ❌" : ""}`,
      fmtInt(h.heap_delta_kb_jvm) + " KB", kb((h.db_proxy || {}).sqlite_file_bytes)]);
    $("#longterm-body").innerHTML = panelTable(["仮想時間", "稼働h", "フレーム", "物語イベント", "記憶追加(一意)", "アーカイブ総/active", "圧縮blob", "RAM推計", "想起index", "アーカイブ検索平均", "アーカイブhit", "想起hit", "他作品top1", "復活", "最新削除後add", "ヒープ増(JVM)", "DB代理"], rows);
    // grown charts
    const series = [
      ["記憶(アーカイブ一意追加)", "memory_unique_added", "blue"], ["想起index", "recall_index_size", "alt"], ["物語イベント", "story_events_stored", "alt"],
    ];
    const maxVals = {}; series.forEach(([_, k]) => { maxVals[k] = Math.max(...hs.map((h) => h[k] || 0), 1); });
    const charts = series.map(([label, k, cls]) => `<div class="card"><h4>${esc(label)} の増加（${esc(roleLabel(role))}）</h4><div class="spark">${hs.map((h) => `<div class="sb ${cls === "alt" ? "alt" : ""}" style="height:${Math.max(3, 56 * (h[k] || 0) / maxVals[k])}px" title="${esc(h.key)}: ${fmtInt(h[k])}"></div>`).join("")}</div><div class="sb-labels">${hs.map((h) => `<span>${esc(h.key)}</span>`).join("")}</div></div>`).join("");
    const latChart = `<div class="card"><h4>想起・アーカイブ検索 平均レイテンシ (µs, JVM実測)</h4>${hs.map((h) => barRow(h.key, h.archive_query_mean_us || 0, Math.max(...hs.map((x) => x.archive_query_mean_us || 0), 1), "warn", fmt(h.archive_query_mean_us || 0, 0) + " µs")).join("")}</div>`;
    const qChart = `<div class="card"><h4>キュー・反復抑止（仮想時間）</h4>${panelTable(["仮想時間", "バス最大/容量", "発話proxy", "反復抑止", "音声最大深さ", "音声drop"], hs.map((h) => [esc(h.key), `${fmtInt(h.bus_max_size)}/${fmtInt(h.bus_capacity)}`, `${fmtInt(h.utterances_spoken)}/${fmtInt(h.utterance_attempts)}`, fmtInt(h.utterances_repeat_suppressed), fmtInt(h.audio_max_channel_depth), fmtInt(h.audio_dropped_total)]))}</div>`;
    $("#longterm-charts").innerHTML = charts + latChart + qChart;
    // memory capacity probe summary
    const mc = DATA.memory_capacity || {};
    const mr = Object.keys(mc.roles || {}).map((r) => { const x = mc.roles[r] || {}; return [esc(roleLabel(r)), fmt(x.narrative_recall, 1), fmt(x.archive_core, 1), fmt(x.archive_deletion, 1), fmt(x.salient_index, 1)]; });
    $("#memory-probes").innerHTML = panelTable(["役割", "NarrativeRecall", "MemoryArchive core", "Archive deletion", "SalientIndex"], mr);
  }

  // ---------------------------------------------------------------- failures
  function renderFailures() {
    const fails = DATA.failures || { cases: [], summary: {} };
    const sevs = ["all", "high", "medium", "low", "info"];
    const sel = $("#sev-filter");
    sel.innerHTML = sevs.map((s) => `<option value="${s}">${s === "all" ? "すべての重大度" : SEV_JP[s] + " (" + s + ")"}</option>`).join("");
    sel.value = state.sev;
    const caps = ["all", ...new Set(fails.cases.map((c) => c.capability))];
    const capSel = $("#fail-cap-filter");
    const prevCap = state.cap || "all";
    capSel.innerHTML = caps.map((c) => `<option value="${esc(c)}">${c === "all" ? "すべての能力" : esc(capLabel(c))}</option>`).join("");
    capSel.value = caps.includes(prevCap) ? prevCap : "all";
    const q = ($("#fail-search").value || "").toLowerCase();
    const html = fails.cases.filter((c) => (state.sev === "all" || c.severity === state.sev) && (capSel.value === "all" || c.capability === capSel.value) &&
      (!q || (c.title + " " + c.summary + " " + c.id).toLowerCase().includes(q))).map((c) => {
      const ev = (c.evidence || []).slice(0, 6).map((e) => `<li><code>${esc(e.probe || "")}</code> ${esc(e.case || "")} <span class="muted">期待 ${esc(e.expected)} / 実際 ${esc(e.actual)} (${esc(e.ref_role || "")})</span></li>`).join("");
      return `<div class="finding sev-${esc(c.severity)}" id="fail-${esc(c.id)}"><div class="head">
        <span class="chip bad">${esc(c.id)}</span><span class="chip warn">${esc(SEV_JP[c.severity] || c.severity)}</span>
        <span class="chip info">${esc(capLabel(c.capability))}</span><span class="chip muted">${esc(c.status)}</span>${evChip(c.evidence_type)}
        <span class="chip muted">影響: ${esc((c.affected_roles || []).join(", "))}</span></div>
        <div class="title">${esc(c.title)}</div>
        <div class="body"><p>${esc(c.summary)}</p>
        <p><b>影響範囲:</b> ${esc(c.impact)}</p>
        <p><b>修正候補:</b> ${esc(c.fix_candidate)}</p>
        <details><summary>再現手順・根拠</summary><ol class="tight">${(c.reproduction_steps || []).map((s) => `<li>${esc(s)}</li>`).join("")}</ol>${ev ? `<div class="small"><b>プローブ根拠:</b><ul class="tight">${ev}</ul></div>` : ""}</details>
        <div class="meta">対象ファイル: <code>${esc(c.file)}</code> ${c.lines && c.lines !== "-" ? "(" + esc(c.lines) + ")" : ""}</div></div></div>`;
    }).join("");
    $("#failures-list").innerHTML = html || `<div class="muted">条件に一致する失敗はありません。</div>`;
    const sev = (fails.summary || {}).by_severity || {};
    $("#failure-summary").innerHTML = `<span class="chip bad">再現 ${esc((fails.summary || {}).reproduced || 0)}</span> <span class="chip">全 ${esc((fails.summary || {}).total || 0)}</span> ` +
      Object.keys(SEV_JP).map((s) => `<span class="chip">${SEV_JP[s]} ${sev[s] || 0}</span>`).join(" ");
  }

  // ---------------------------------------------------------------- human evaluation comparison
  function normalizeSetLabel(s) { return s === "A_grounded" ? "セットA" : s === "B_chatty_template" ? "セットB" : s; }
  function buildComparePairs() {
    const fc = DATA.frozen_candidates || { candidates: [] };
    const cands = fc.candidates || [];
    const reqIds = new Set(["A01","A02","A04","A05","A06","B01","B02","B03","B04","B05","B06"]);
    return cands.filter((c) => reqIds.has(c.id) && (c.scene || "").length > 0 && !((c.scene || "").includes("読書中") && c.set === "A_grounded" && c.id === "A04" ) )
      .concat(cands.filter((c) => c.id === "A04"));
  }
  function initCompareOrder() {
    if (!DATA.frozen_candidates) return;
    const pairs = [];
    const cands = (DATA.frozen_candidates.candidates || []);
    const scenes = [];
    const byScene = {};
    cands.forEach((c) => { const key = (c.scene || "").slice(0, 12); if (!byScene[key]) { byScene[key] = []; scenes.push(key); } byScene[key].push(c); });
    // explicit pairings by scene similarity: use index order of scene groups and known pair map
    const pairsSpec = [["A01", "B01"], ["A02", "B02"], ["A03", "B03"], ["A04", "B04"], ["A05", "B05"], ["A06", "B06"]];
    const byId = {}; cands.forEach((c) => { byId[c.id] = c; });
    pairsSpec.forEach(([a, b], i) => {
      if (!byId[a] || !byId[b]) return;
      const flip = (i % 2 === 1);
      pairs.push({ key: `${a}-${b}`, left: flip ? byId[b] : byId[a], right: flip ? byId[a] : byId[b], index: i });
    });
    state.compareOrder = pairs;
  }
  function renderCompare() {
    if (!state.compareOrder.length) {
      if (!DATA.frozen_candidates) { $("#compare-box").innerHTML = `<div class="banner">固定候補データが埋め込まれていません（dashboard_data.js を既定データとして読み込んでください）。</div>`; return; }
      initCompareOrder();
    }
    const idx = state.compareIndex % state.compareOrder.length;
    const pair = state.compareOrder[idx];
    state.compareIndex = idx;
    $("#compare-progress").textContent = `${idx + 1} / ${state.compareOrder.length}`;
    $("#compare-scene").textContent = pair.left.scene || "";
    const dims = (DATA.proxy_quality || {}).dimensions || [];
    function ratingForm(side) {
      return dims.map((d) => `<div class="rating-item"><label for="rate-${side}-${d.id}">${esc(d.label)}</label>
        <select id="rate-${side}-${d.id}" data-side="${side}" data-dim="${d.id}"><option value="">-</option><option value="3">良い</option><option value="2">許容</option><option value="1">問題あり</option><option value="0">重大な問題</option></select></div>`).join("");
    }
    function card(side, c) {
      const isHold = c.is_hold || !(c.candidate_text || "").trim();
      return `<div class="reply-card ${isHold ? "question" : ""}"><div class="lbl">${side === "left" ? "候補 X" : "候補 Y"}</div>
        <div class="reply">${isHold ? "（発話なし・身体表現のみ）" : esc(c.candidate_text)}</div>
        <div class="small muted">候補IDは評価後に表示されます（ブラインド比較）</div></div>`;
    }
    $("#compare-box").innerHTML = card("left", pair.left) + card("right", pair.right);
    const saved = state.compareRatings[pair.key] || {};
    $("#compare-ratings").innerHTML = `<div class="grid cols-2"><div><h4>候補 X の評価</h4>${ratingForm("left")}</div><div><h4>候補 Y の評価</h4>${ratingForm("right")}</div></div>
      <div class="filters" style="margin-top:10px"><label>総合的な好み:
        <select id="compare-preference"><option value="">-</option><option value="left">候補 X が良い</option><option value="right">候補 Y が良い</option><option value="tie">引き分け</option><option value="neither">どちらも不適切</option></select></label>
        <label>この場面で返答すべきか: <select id="compare-should"><option value="">-</option><option value="reply">返答すべき</option><option value="silent">黙る/身体表現のみが適切</option><option value="unsure">判断できない</option></select></label></div>
      <div class="filters"><button class="btn light" id="compare-save">この回答を記録</button><button class="btn light" id="compare-prev">← 前へ</button><button class="btn primary" id="compare-next">次へ →</button><button class="btn light" id="compare-export">回答JSONを書き出す</button><button class="btn light" id="compare-reset">リセット</button></div>`;
    if (saved) {
      Object.keys(saved.left || {}).forEach((dim) => { const el = $(`#rate-left-${dim}`); if (el) el.value = saved.left[dim]; });
      Object.keys(saved.right || {}).forEach((dim) => { const el = $(`#rate-right-${dim}`); if (el) el.value = saved.right[dim]; });
      if (saved.preference) $("#compare-preference").value = saved.preference;
      if (saved.should) $("#compare-should").value = saved.should;
    }
    $("#compare-save").onclick = () => {
      const entry = { left: {}, right: {}, preference: $("#compare-preference").value, should: $("#compare-should").value, at: new Date().toISOString() };
      $$("#compare-ratings select[data-side]").forEach((s) => { if (s.value !== "") entry[s.dataset.side][s.dataset.dim] = Number(s.value); });
      state.compareRatings[pair.key] = entry; renderCompare();
    };
    $("#compare-next").onclick = () => { state.compareIndex = (idx + 1) % state.compareOrder.length; renderCompare(); };
    $("#compare-prev").onclick = () => { state.compareIndex = (idx - 1 + state.compareOrder.length) % state.compareOrder.length; renderCompare(); };
    $("#compare-export").onclick = () => {
      const out = { schema: "engawa-quality-lab/human-ratings/1.0", exported_at: new Date().toISOString(), artificial_inputs: true,
        ratings: state.compareOrder.map((p) => ({ pair: p.key, left_candidate: p.left.id, right_candidate: p.right.id, scene: p.left.scene, ...(state.compareRatings[p.key] || {}) })) };
      const ta = $("#compare-export-area"); ta.value = JSON.stringify(out, null, 2); ta.style.display = "block"; ta.select();
    };
    $("#compare-reset").onclick = () => { state.compareRatings = {}; renderCompare(); };
    $("#compare-reveal").onclick = () => { $("#compare-revealed").innerHTML = `候補 X = <code>${esc(pair.left.id)}</code> (${esc(pair.left.set)}), 候補 Y = <code>${esc(pair.right.id)}</code> (${esc(pair.right.set)})。評価を終えてから開いてください。`; };
  }

  function renderProxyQuality() {
    const pq = DATA.proxy_quality || {};
    const dims = pq.dimensions || [];
    const sets = Object.keys(pq.sets || {});
    if (!sets.length) { $("#proxy-quality").innerHTML = `<div class="banner">代理評価データなし</div>`; return; }
    const summary = panelTable(["候補セット", "候補数", "返答必要", "返答率", "誤回答率", "返答必要時の保留率", "ルーブリック合格率", "品質指数"], sets.map((s) => {
      const x = pq.sets[s]; return [`<b>${esc(normalizeSetLabel(s))}</b> <span class="small muted">${esc(s)}</span>`, fmtInt(x.candidates), fmtInt(x.requires_response), pct(x.response_rate), pct(x.wrong_response_rate), pct(x.held_when_response_required / Math.max(1, x.requires_response)), pct(x.rubric_pass_rate), `<b>${fmt(x.quality_index, 1)}</b>`]; }));
    const dimRows = dims.map((d) => [`${esc(d.label)} <span class="small muted">${esc(d.id)}</span>`, ...sets.map((s) => { const x = pq.sets[s].dimension_pass[d.id] || {}; return `${x.passed}/${x.total}`; })]);
    $("#proxy-quality").innerHTML = `<div class="banner info">${esc(pq.method || "")}</div>` + summary + `<div style="height:10px"></div>` + panelTable(["評価軸", ...sets.map(normalizeSetLabel)], dimRows);
  }

  function renderRegression() {
    const rt = DATA.regression_tests || {};
    const self = rt.lab_self_tests || {};
    const items = rt.cases || rt.tests || [];
    let html = `<div class="grid cols-3"><div class="card"><h4>本ラボ自己テスト</h4><div class="big">${self.passed === null || self.passed === undefined ? "N/A" : `${self.passed}/${self.total}`}</div><div class="small">BENCHMARK_RUNNER/tests</div></div>
      <div class="card"><h4>既存アプリ ユニット/計装テスト再実行</h4><div class="big" style="font-size:16px">${esc(rt.existing_suite_status || "未実施")}</div><div class="small">Gradle/Android SDK/エミュレータでの既存テスト再実行は本ランナー対象外（未検証）</div></div>
      <div class="card"><h4>回帰判定（旧→新）</h4><div class="big" style="font-size:16px">${(DATA.comparison.regressions || []).length ? "悪化 " + DATA.comparison.regressions.length + " 件" : "スコア悪化なし"}</div><div class="small">未合格チェックは FAILURE_CASES を参照</div></div></div>`;
    if (items.length) html += `<div style="height:10px"></div>` + panelTable(["テスト", "結果", "詳細"], items.map((t) => [esc(t.name), t.ok ? `<span class="chip good">PASS</span>` : `<span class="chip bad">FAIL</span>`, esc(t.detail || "")]));
    $("#regression-body").innerHTML = html;
  }

  function renderPrivacy() {
    const pv = (DATA.privacy || {}).new || (DATA.privacy || {})[Object.keys(DATA.privacy || {})[0]] || {};
    const sp = pv.static_probe;
    const facts = pv.facts || {};
    let html = `<div class="grid cols-4">
      <div class="card"><h4>静的チェック</h4><div class="big">${sp ? `${sp.passed}/${sp.total}` : "N/A"}</div><div class="small">Manifest / XML / Javaパターン</div></div>
      <div class="card"><h4>Log 呼び出し</h4><div class="big">${fmtInt(facts.log_statements)}</div><div class="small">機微情報候補 ${(facts.sensitive_log_candidates || []).length} 件</div></div>
      <div class="card"><h4>exported コンポーネント</h4><div class="big" style="font-size:16px">${esc((facts.exported_components || []).join(", "))}</div><div class="small">Activity + AccessibilityService のみ</div></div>
      <div class="card"><h4>allowBackup / cleartext</h4><div class="big" style="font-size:16px">false / 禁止</div><div class="small">no_backup.xml・network_security.xml</div></div></div>`;
    if (sp) html += `<div style="height:10px"></div>` + panelTable(["静的チェック", "結果", "根拠"], sp.cases.map((c) => [`${c.ok ? "✅" : "❌"} ${esc(c.name)}`, c.ok ? "PASS" : "FAIL", `<span class="small muted">${esc(JSON.stringify(c.evidence || c.actual)).slice(0, 100)}</span>`]));
    const prs = ((DATA.privacy || {}).new || {}).probes || [];
    html += `<h3>プライバシー関連プローブ（Phase 9）</h3><div class="probe-grid">` + prs.filter((p) => p && p.id).map((p) => `<div class="probe"><div style="display:flex;justify-content:space-between"><span class="name">${esc(p.name || p.id)}</span><span class="score">${p.skipped ? "対象外" : fmt(p.score, 1)}</span></div><div class="small muted"><code>${esc(p.id)}</code> ${p.skipped ? "" : `${p.passed}/${p.total}`} ${evChip(p.evidence_type)}</div></div>`).join("") + `</div>`;
    $("#privacy-body").innerHTML = html;
  }

  function renderAll() {
    if (!DATA) return;
    renderHeader(); renderOverview(); renderComparison(); renderScenarios(); renderApiCost(); renderLongterm();
    renderFailures(); renderCompare(); renderProxyQuality(); renderRegression(); renderPrivacy();
  }

  // ---------------------------------------------------------------- load events
  function bindLoad() {
    const input = $("#file-input");
    $("#load-btn").onclick = () => input.click();
    input.onchange = () => {
      const f = input.files && input.files[0]; if (!f) return;
      const reader = new FileReader();
      reader.onload = () => {
        try { setData(JSON.parse(reader.result), f.name); $("#load-error").textContent = ""; }
        catch (e) { $("#load-error").textContent = "読み込み失敗: " + e.message; }
      };
      reader.readAsText(f, "utf-8");
    };
    document.addEventListener("dragover", (e) => { e.preventDefault(); });
    document.addEventListener("drop", (e) => {
      e.preventDefault(); const f = e.dataTransfer.files && e.dataTransfer.files[0]; if (!f) return;
      const reader = new FileReader();
      reader.onload = () => { try { setData(JSON.parse(reader.result), f.name); $("#load-error").textContent = ""; } catch (err) { $("#load-error").textContent = "読み込み失敗: " + err.message; } };
      reader.readAsText(f, "utf-8");
    });
    const roleSel = $("#detail-role");
    roleSel.onchange = () => renderCapDetails();
    $("#sev-filter").onchange = (e) => { state.sev = e.target.value; renderFailures(); };
    $("#fail-cap-filter").onchange = (e) => { state.cap = e.target.value; renderFailures(); };
    $("#fail-search").oninput = () => renderFailures();
  }

  // ---------------------------------------------------------------- boot
  function boot() {
    bindLoad();
    if (window.ENGAWA_QA_DATA) { setData(window.ENGAWA_QA_DATA, "dashboard_data.js (embedded)"); return; }
    fetch("data/dashboard_data.json").then((r) => r.json()).then((d) => setData(d, "data/dashboard_data.json"))
      .catch((e) => { $("#overview-cards").innerHTML = `<div class="banner">データを読み込めませんでした: ${esc(e.message)}。<code>data/dashboard_data.js</code> を index.html と同じフォルダ構成で配置するか、JSONを読み込んでください。</div>`; });
  }
  if (document.readyState === "loading") document.addEventListener("DOMContentLoaded", boot); else boot();
})();
