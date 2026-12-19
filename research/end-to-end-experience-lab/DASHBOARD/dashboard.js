/* Engawa End-to-End Shared Experience Lab — independent local dashboard (no external deps/network). */
(function () {
  const D = window.ENGAWA_E2E_DATA;
  if (!D) {
    document.getElementById('app').innerHTML = '<section class="panel"><h2>データがありません</h2><p>results/dashboard_data.json から生成された data/dashboard_data.js を配置してください。</p></section>';
    return;
  }
  const el = (id) => document.getElementById(id);
  const esc = (v) => String(v === null || v === undefined ? '' : v)
    .replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;');
  const stLabel = (s) => (D.status_labels && D.status_labels[s]) || s || '';
  const badgeStatus = (s) => `<span class="badge st-${esc(s)}">${esc(stLabel(s) || s)}</span>`;
  const badgeSev = (s) => `<span class="badge sev-${esc(s)}">${esc({high:'高',medium:'中',low:'低',info:'情報'}[s] || s)}</span>`;
  const roleOrder = ['old', 'mid', 'new', 'phase10'].filter(r => D.roles && D.roles[r]);
  const roleName = (r) => (D.roles[r] && D.roles[r].label) || ({old:'main',mid:'Phase 8',new:'Phase 9',phase10:'Phase 10'}[r] || r);
  const fmt = (v) => typeof v === 'object' ? JSON.stringify(v) : String(v);

  el('lab-title').textContent = D.label || 'Engawa End-to-End Lab';
  const latest = D.failures.latest_role || (D.roles.phase10 ? 'phase10' : 'new');
  el('subtitle').textContent = `評価日 ${D.generated_for} · 最新評価対象: ${roleName(latest)} · 人工データのみ・有料API 0回・封印データ未使用`;

  // Evidence legend
  el('evidence-legend').innerHTML = Object.entries(D.evidence_labels || {}).map(([k, v]) =>
    `<span title="${esc(v)}">${esc(k)}</span>`).join('');

  // Critical banner: current reachable high + critical regression red
  const hiIds = D.failures.current_reachable_high_ids || [];
  const critRed = (D.failures.critical_regression_targets || []).filter(c => String(c.regression_test_state).startsWith('red'));
  const findById = (id) => (D.failures.new_findings || []).find(c => c.id === id) || (D.failures.old_findings || []).find(c => c.id === id);
  el('critical-banner').innerHTML = `
    <h2>重大バナー — 最新（${esc(roleName(latest))}）で到達可能な高重要度 ${hiIds.length}件 / 未修正の重大回帰 ${critRed.length}件</h2>
    <div class="muted small">単一の総合点には集約していません。重大・潜在・修正済み・未検証を分離して表示します。</div>
    <ul>
      ${hiIds.map(id => { const f = findById(id) || {}; return `<li><b>${esc(id)}</b> ${esc(f.title || '')}</li>`; }).join('') || '<li>該当なし</li>'}
    </ul>
    <p class="small" style="margin-top:8px">未修正の重大回帰: ${critRed.map(c => `<b>${esc(c.id)} ${esc(c.finding_id)}</b>`).join(' / ') || 'なし'}。
    Phase 10 で修正確認: ${(D.failures.critical_regression_targets || []).filter(c => c.regression_test_state === 'green_fixed_in_phase10').map(c => `${c.id}(${c.finding_id})`).join(', ') || 'なし'}。</p>`;

  // Phase 10 status
  const p10 = D.phase10 || {};
  el('phase10-status').innerHTML = `<h2>Phase 10 の公開状況</h2>` +
    (D.roles.phase10
      ? `<p>Phase 10 を同一条件で評価済み: <code>${esc(D.roles.phase10.ref)}</code> @ <code>${esc(D.roles.phase10.commit.slice(0,12))}</code>（${esc(D.roles.phase10.subject || '')}）</p>
         <p class="muted small">${esc((D.environment || {}).phase10 ? '' : '')}任意SHAは <code>python RUNNER/run_e2e_lab.py --phase10-ref &lt;SHA&gt;</code> で再評価できます。</p>`
      : `<p>評価時点で Phase 10 は未公開（${esc(p10.method || 'refs/history/tags')}）。<code>--phase10-ref &lt;SHA&gt;</code> を指定すると同一評価を再実行できます。</p>`);

  // Role cards
  el('role-cards').innerHTML = roleOrder.map(r => {
    const R = D.roles[r];
    const agg = R.e2e_aggregate || {};
    const ep = R.execution_path || {};
    const reach = Object.values(ep).filter(x => x.status === 'reachable' || x.status === 'reachable_if_enabled').length;
    const oldFixed = (D.failures.old_findings || []).filter(c => c.per_role[r] && c.per_role[r].probe_status === 'behavior_ok').length;
    const oldRepro = (D.failures.old_findings || []).filter(c => c.per_role[r] && c.per_role[r].probe_status === 'defect_reproduced').length;
    const slides = R.build && R.build.e2e && R.build.e2e.phase9_ext && R.build.e2e.phase9_ext.compiled ? 'Phase9拡張あり' : 'Phase9拡張なし';
    const avail = R.e2e_available;
    return `<div class="card">
      <h3>${esc(R.label)} ${r === latest ? '<span class="badge st-fixed_in_phase10">最新</span>' : ''}</h3>
      <div class="commit">${esc(R.ref)} @ ${esc((R.commit || '').slice(0, 12))}</div>
      <div class="muted small">${esc(R.subject || '')}</div>
      <dl class="kv">
        <dt>実行ハーネス</dt><dd>${esc(slides)}</dd>
        <dt>機能到達</dt><dd>${reach}/${Object.keys(ep).length} 機能（到達/設定有効）</dd>
        <dt>E2E</dt><dd>${avail ? `ハード ${agg.hard_checks_passed}/${agg.hard_checks_total} / 勝敗捕捉率 ${(agg.important_event_outcome || {}).capture_rate} / 削除 ${(agg.deletion || {}).checks_passed}/${(agg.deletion || {}).checks_total}` : 'N/A（v3純Javaパイプライン未実装）'}</dd>
        <dt>旧15件(このref)</dt><dd>正常 ${oldFixed} / 再現 ${oldRepro}</dd>
      </dl>
    </div>`;
  }).join('');

  // Critical regression targets
  el('critical-regression').innerHTML = `<div class="table-wrap"><table>
    <thead><tr><th>ID</th><th>対象</th><th>プローブ</th>${roleOrder.map(r => `<th>${esc(roleName(r))}</th>`).join('')}<th>最新判定</th><th>追加根拠</th></tr></thead>
    <tbody>${(D.failures.critical_regression_targets || []).map(c => `<tr>
      <td><b>${esc(c.id)}</b></td><td><b>${esc(c.finding_id)}</b><br>${esc(c.title)}<div class="muted small">${esc(c.why || '')}</div></td>
      <td><code>${esc(c.probe)}</code></td>
      ${roleOrder.map(r => `<td>${badgeStatus((c.per_role_probe_status || {})[r] || 'not_run')}</td>`).join('')}
      <td>${badgeStatus(c.regression_test_state)}</td>
      <td class="small">${esc(JSON.stringify(c.extra_evidence || {})).slice(0, 240)}</td>
    </tr>`).join('')}</tbody></table></div>`;

  // Execution path matrix
  const features = Object.keys((D.roles[roleOrder[roleOrder.length - 1]] || {}).execution_path || D.roles[roleOrder[0]].execution_path || {});
  const featureOrder = [...new Set(features.concat(...roleOrder.map(r => Object.keys(D.roles[r].execution_path || {}))))];
  el('execution-matrix').innerHTML = `<div class="table-wrap"><table>
    <thead><tr><th>機能</th>${roleOrder.map(r => `<th>${esc(roleName(r))}</th>`).join('')}</tr></thead>
    <tbody>${featureOrder.map(f => {
      const cells = roleOrder.map(r => {
        const st = (D.roles[r].execution_path || {})[f];
        if (!st) return '<td>N/A</td>';
        return `<td>${badgeStatus(st.status)}<div class="muted small">${esc((st.notes || '').slice(0, 180))}${(st.notes || '').length > 180 ? '…' : ''}</div>
          ${(st.evidence || []).slice(0, 2).map(e => `<div class="small mono">${esc(e.file)}:${esc(e.line)}</div>`).join('')}</td>`;
      }).join('');
      return `<tr><td><code>${esc(f)}</code></td>${cells}</tr>`;
    }).join('')}</tbody></table></div>`;

  // E2E summary & scenarios
  const e2eRoles = roleOrder.filter(r => D.roles[r].e2e_available);
  el('e2e-summary').innerHTML = e2eRoles.length ? `<div class="table-wrap"><table>
    <thead><tr><th>指標</th>${e2eRoles.map(r => `<th>${esc(roleName(r))}</th>`).join('')}</tr></thead>
    <tbody>${[
      ['ハードチェック合格', a => `${a.hard_checks_passed}/${a.hard_checks_total}`],
      ['勝敗イベント捕捉率', a => `${(a.important_event_outcome || {}).capture_rate} (${esc(JSON.stringify((a.important_event_outcome || {}).results || {}))})`],
      ['不要反応ウィンドウ違反', a => `${(a.unnecessary_reactions || {}).windows_violated}/${(a.unnecessary_reactions || {}).windows} / body=${(a.unnecessary_reactions || {}).total_body_events_in_windows}`],
      ['身体反応遅延(JVM内,ms)', a => `min=${(a.body_reaction_latency_ms || {}).min}, max=${(a.body_reaction_latency_ms || {}).max}`],
      ['発言回数(/観測分)', a => `${(a.speech || {}).total_events_evaluated} / ${(a.speech || {}).per_observed_minute}/min`],
      ['割り込み(禁止窓違反)', a => `違反窓=${(a.interruptions || {}).windows_violated} / 発言=${(a.interruptions || {}).speech_in_windows}`],
      ['想起チェック', a => `${((a.memory || {}).recall_checks || {}).passed}/${((a.memory || {}).recall_checks || {}).total}`],
      ['事実・保留チェック', a => `${((a.memory || {}).fact_checks || {}).passed}/${((a.memory || {}).fact_checks || {}).total}`],
      ['プライバシー違反', a => `${((a.privacy || {}).violations || []).length}`],
      ['削除チェック', a => `${(a.deletion || {}).checks_passed}/${(a.deletion || {}).checks_total}`],
      ['再起動回復', a => JSON.stringify((a.restart_recovery || []).map(x => x.passed))],
      ['JVM CPU時間(ms)', a => (a.cpu_ram_jvm || {}).scenario_cpu_ms_sum],
      ['外部API実行', () => '0'],
    ].map(([label, fn]) => `<tr><td>${esc(label)}</td>${e2eRoles.map(r => `<td>${fn(D.roles[r].e2e_aggregate || {})}</td>`).join('')}</tr>`).join('')}</tbody></table></div>
    <p class="muted small">証拠: 実測(JVM・実メディア)＋著者オラクル＋スクリプト化LLM代理。実機/実LLM性能ではない。mainはv3パイプライン未実装のためN/A。</p>` : '<p>E2Eを実行できるrefがありません。</p>';

  el('e2e-scenarios').innerHTML = (e2eRoles.includes(latest) ? latest : e2eRoles[0]) ? (() => {
    const r = e2eRoles.includes(latest) ? latest : e2eRoles[0];
    const list = (D.e2e_scenarios || {})[r] || [];
    return `<h3>${esc(roleName(r))} のシナリオ</h3>` + list.map(s => `<details>
      <summary>${esc(s.id)} — ${esc(s.title)} <span class="badge st-${s.status === 'pass' ? 'pass' : 'fail'}">${esc(s.status)}</span> <span class="muted">(${esc(s.hard)})</span></summary>
      <pre>${esc(JSON.stringify({failed_checks: s.failed_checks, outcome: (s.metrics || {}).outcome_expectations, unnecessary: (s.metrics || {}).unnecessary_reaction_windows, speech: (s.metrics || {}).speech, recall_checks: (s.metrics || {}).recall_checks, fact_expectations: (s.metrics || {}).fact_expectations, privacy_checks: (s.metrics || {}).privacy_checks, deletion_checks: (s.metrics || {}).deletion_checks, clear_all: (s.metrics || {}).clear_all, resume: (s.metrics || {}).resume, reappearance: (s.metrics || {}).reappearance, restart: (s.metrics || {}).restart}, null, 2))}</pre>
    </details>`).join('');
  })() : '';

  // New findings
  const sevOrder = {high:0, medium:1, low:2, info:3};
  el('new-findings').innerHTML = [...(D.failures.new_findings || [])].sort((a,b) => (sevOrder[a.severity]-sevOrder[b.severity]) || a.id.localeCompare(b.id)).map(c => `<div class="finding ${esc(c.severity)}">
    <h3>${badgeSev(c.severity)} <b>${esc(c.id)}</b> ${esc(c.title)} ${badgeStatus(c.status)}</h3>
    <p>${esc(c.summary)}</p>
    <p><b>影響:</b> ${esc(c.impact)}</p>
    <details><summary>根拠・動的証拠・再現・修正候補</summary>
      <p><b>証拠区分:</b> <code>${esc(c.evidence_type)}</code></p>
      <ul>${(c.evidence || []).map(x => `<li>${esc(x)}</li>`).join('')}</ul>
      <pre>${esc(JSON.stringify(c.dynamic_evidence || {}, null, 2))}</pre>
      <p><b>再現:</b></p><ol>${(c.reproduction || []).map(x => `<li>${esc(x)}</li>`).join('')}</ol>
      <p><b>修正候補:</b> ${esc(c.fix_candidate)}</p>
    </details>
  </div>`).join('');

  // Old findings
  el('old-findings').innerHTML = `<div class="table-wrap"><table>
    <thead><tr><th>ID</th><th>旧重大度</th><th>タイトル</th>${roleOrder.map(r => `<th>${esc(roleName(r))}</th>`).join('')}<th>最新状態 / 到達性</th><th>再評価</th></tr></thead>
    <tbody>${(D.failures.old_findings || []).map(c => `<tr>
      <td><b>${esc(c.id)}</b></td><td>${esc({high:'高',medium:'中',low:'低',info:'情報'}[c.original_severity] || c.original_severity)}</td>
      <td>${esc(c.title)}</td>
      ${roleOrder.map(r => { const p = (c.per_role || {})[r] || {}; return `<td>${badgeStatus(p.probe_status || 'not_run')}<div class="muted small">${esc(p.passed ?? '')}${p.total !== undefined && p.total !== null ? '/' + esc(p.total) : ''}</div></td>`; }).join('')}
      <td>${badgeStatus(c.status)}<div class="small mono">${esc(c.reachability)}</div></td>
      <td>${esc(c.reevaluation)}<details><summary class="small">実測値</summary><pre>${esc(JSON.stringify((c.per_role[latest] || {}).metrics || {}, null, 2))}</pre></details></td>
    </tr>`).join('')}</tbody></table></div>`;

  // Static facts summary from latest role
  const facts = {};
  roleOrder.forEach(r => { const b = (D.roles[r] || {}).build || {}; if (b.regression || b.e2e) facts[r] = 'build logs present'; });
  const keyFacts = (D.failures.old_findings || []).flatMap(c => {
    const ev = c.dynamic_evidence && c.dynamic_evidence.static_facts ? c.dynamic_evidence.static_facts : null; return ev ? [c] : [];
  });
  const staticRows = roleOrder.map(r => {
    const feats = Object.entries(D.roles[r].execution_path || {});
    const counts = {};
    feats.forEach(([, v]) => { counts[v.status] = (counts[v.status] || 0) + 1; });
    const probes = D.roles[r].regression_probes || [];
    const defect = probes.filter(p => p.status === 'defect_reproduced').length;
    const ok = probes.filter(p => p.status === 'behavior_ok').length;
    const na = probes.filter(p => String(p.status).startsWith('not_applicable')).length;
    return `<tr><td>${esc(roleName(r))}</td><td><code>${esc((D.roles[r].commit || '').slice(0,12))}</code></td>
      <td>${esc(Object.entries(counts).map(([k,v]) => `${k}:${v}`).join(', '))}</td>
      <td>再現 ${defect} / 正常 ${ok} / N/A ${na}</td>
      <td>${esc(JSON.stringify((D.roles[r].build || {}).e2e ? {harness_ok: D.roles[r].build.e2e.harness && D.roles[r].build.e2e.harness.ok, ext: D.roles[r].build.e2e.phase9_ext && D.roles[r].build.e2e.phase9_ext.compiled, compiled: D.roles[r].build.e2e.product && D.roles[r].build.e2e.product.compiled_files} : {}))}</td></tr>`;
  }).join('');
  el('static-facts').innerHTML = `<div class="table-wrap"><table><thead><tr><th>ref</th><th>commit</th><th>機能状態内訳(静的)</th><th>回帰プローブ</th><th>ビルド/実行</th></tr></thead><tbody>${staticRows}</tbody></table></div>`;

  // Unverified
  el('unverified').innerHTML = `<ul>${(D.unverified_items || []).map(u => `<li><b>${esc(u.item)}</b> <span class="muted">[${esc(u.evidence_type)}]</span> — ${esc(u.reason)}</li>`).join('')}</ul>`;

  el('footer').innerHTML = `${esc(D.artificial_notice || '')}<br>ダッシュボードは data/dashboard_data.js を読み込む独立ローカルHTMLです（外部通信なし）。詳細: FINAL_REPORT.md / FAILURE_CASES.json / EXECUTION_PATH_AUDIT.md / E2E_SCENARIO_REPORT.md / REGRESSION_REPORT.md / results/evaluation_results.json`;
})();
