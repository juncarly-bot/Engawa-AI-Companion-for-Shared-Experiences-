// Headless Edge CPU-only performance benchmark of the actual browser engine (Canvas 2D, software rendering).
// Measures virtual per-frame JS+canvas cost for Phase 2 v2 (all 4 scenarios, full/low-power) and Phase 1 legacy,
// plus a requestAnimationFrame real-time loop and JS heap samples. Not an Android device measurement.
import { launchBrowser, EDGE_CANDIDATES } from './cdp_client.mjs';
import { existsSync, mkdirSync, writeFileSync } from 'node:fs';
import { join, resolve } from 'node:path';
import { pathToFileURL } from 'node:url';

const root = resolve(process.cwd());
const outDir = join(root, 'measurements');
mkdirSync(outDir, { recursive: true });
const exe = EDGE_CANDIDATES.find(p => existsSync(p));
if (!exe) throw new Error('No Edge/Chrome executable found');
const port = 19800 + (process.pid % 100);
const browser = await launchBrowser({ executable: exe, port });

const benchExpr = `(async () => {
  const S = window.Phase2Demo;
  const V2 = window.EngawaEngine;
  const V1 = window.EngawaEngineV1;
  const cv = document.createElement('canvas'); cv.width = 640; cv.height = 640;
  const ctx = cv.getContext('2d', { alpha: true });

  function quantile(sorted, q) { const i = Math.min(sorted.length - 1, Math.max(0, Math.ceil(q * sorted.length) - 1)); return +sorted[i].toFixed(4); }
  function stats(values) {
    const s = values.slice().sort((a, b) => a - b);
    const sum = s.reduce((a, b) => a + b, 0);
    return { frames: s.length, meanMs: +(sum / s.length).toFixed(4), p50Ms: quantile(s, 0.5), p95Ms: quantile(s, 0.95), p99Ms: quantile(s, 0.99), maxMs: +s[s.length - 1].toFixed(4) };
  }

  // 1) Virtual fixed-dt benchmark (actual engine.update + engine.render to 640x640 canvas)
  async function virtualRun(version, scenarioId, frames, dt, lowPower) {
    S.init(version, scenarioId, {});
    const engine = S.getEngine();
    if (version === 'v2' && lowPower) engine.setLowPower(true);
    const times = [];
    let restarts = 0;
    for (let i = 0; i < frames; i++) {
      const t0 = performance.now();
      engine.update(dt);
      engine.render(ctx, 640, 640);
      times.push(performance.now() - t0);
      if (version === 'v2' && engine.scenario && engine.scenarioTime >= engine.scenario.duration - 1e-6) {
        engine.startScenario(scenarioId); restarts++;
      }
    }
    return { version, scenarioId, frames, dt, lowPower: !!lowPower, restarts, stats: stats(times) };
  }

  const virtual = [];
  for (const sc of S.scenarioList()) {
    virtual.push(await virtualRun('v2', sc.id, Math.round(sc.duration * 60), 1 / 60, false));
  }
  virtual.push(await virtualRun('v2', 'game_coplay', 3600, 1 / 60, true));
  virtual.push(await virtualRun('v2', 'humor_inside_joke', 3600, 1 / 60, true));
  virtual.push(await virtualRun('v1', 'game_coplay', 1800, 1 / 60, false));

  // 2) Real-time requestAnimationFrame loop (~8s each) using the real wall-clock delta
  function rafRun(version, scenarioId, durationMs) {
    return new Promise(resolveRun => {
      S.init(version, scenarioId, {});
      const engine = S.getEngine();
      const intervals = [], costs = [];
      let prev = null, start = null, over25 = 0;
      function tick(now) {
        if (start == null) { start = now; prev = now; requestAnimationFrame(tick); return; }
        const dt = Math.min(0.1, (now - prev) / 1000);
        intervals.push(now - prev); prev = now;
        const t0 = performance.now();
        engine.update(dt);
        engine.render(ctx, 640, 640);
        const c = performance.now() - t0;
        costs.push(c); if (now - prev > 25) over25++;
        if (now - start < durationMs) requestAnimationFrame(tick);
        else {
          const st = stats(intervals);
          const effectiveFps = +(1000 / st.meanMs).toFixed(1);
          const cs = stats(costs);
          resolveRun({ version, scenarioId, durationMs: +(now - start).toFixed(1), effectiveFps, frameInterval: st, updateRenderCost: cs, framesOver25ms: over25 });
        }
      }
      requestAnimationFrame(tick);
    });
  }
  const realtimeV2 = await rafRun('v2', 'game_coplay', 8000);
  const realtimeV2Anime = await rafRun('v2', 'anime_coview', 8000);
  const realtimeV1 = await rafRun('v1', 'game_coplay', 8000);

  // 3) Render-only cost excluding update
  S.init('v2', 'anime_coview', {});
  const e = S.getEngine();
  const renderOnly = [];
  for (let i = 0; i < 600; i++) { e.update(1 / 60); const t0 = performance.now(); e.render(ctx, 640, 640); renderOnly.push(performance.now() - t0); }

  // 4) Lifecycle checks in actual engine (lowPower, pause, stop)
  const lifecycle = {};
  {
    S.init('v2', 'game_coplay', {});
    const en = S.getEngine();
    en.update(1); en.setLowPower(true); const t0 = en.time; en.update(0.5); en.setLowPower(false); en.update(0.5);
    lifecycle.lowPowerToggleAdvancedTime = +(en.time - t0).toFixed(3);
    en.setPaused(true); const tp = en.time; en.update(0.5); lifecycle.pausedTimeDelta = +(en.time - tp).toFixed(4); lifecycle.pausedFlag = en.paused;
    en.setPaused(false); en.update(0.25); lifecycle.resumedTimeDelta = +(en.time - tp).toFixed(3);
    en.stop(); const ts = en.time; en.update(0.5); lifecycle.stoppedTimeDelta = +(en.time - ts).toFixed(4); lifecycle.stoppedFlag = en.stopped;
  }

  return {
    userAgent: navigator.userAgent,
    canvas: '640x640 RGBA, software Canvas2D in headless browser',
    virtual, renderOnlyStats: stats(renderOnly), realtimeV2, realtimeV2Anime, realtimeV1, lifecycle
  };
})()`;

const result = {
  schema: 'engawa-animation-phase2-edge-perf-v1',
  measuredAt: new Date().toISOString(),
  browser: browser.version,
  flagSet: 'headless=new, --disable-gpu (software raster), --enable-precise-memory-info',
  note: 'Actual engine JS executed in headless Edge on this PC (CPU software Canvas 2D). Virtual-mode numbers are per-frame JS cost excluding JPEG/GIF encoding; rAF numbers reflect headless frame pacing and are NOT Android device/GUI FPS.',
  data: null
};
try {
  const runner = pathToFileURL(join(root, 'demos', 'phase2', 'runner.html')).href;
  await browser.client.navigate(runner, 'window.Phase2Demo && window.Phase2Demo.ready === true');
  console.log('benchmarking (virtual + realtime rAF; takes ~45s) ...');
  result.data = await browser.client.evaluate(benchExpr);
  writeFileSync(join(outDir, 'edge_perf.json'), JSON.stringify(result, null, 2) + '\n');
  const v = result.data.virtual;
  for (const r of v) console.log(`${r.version} ${r.scenarioId} low=${r.lowPower}: mean=${r.stats.meanMs}ms p95=${r.stats.p95Ms}ms p99=${r.stats.p99Ms}ms max=${r.stats.maxMs}ms`);
  console.log('render-only v2 mean', result.data.renderOnlyStats.meanMs, 'ms p99', result.data.renderOnlyStats.p99Ms);
  console.log('realtime v2 (game):', JSON.stringify(result.data.realtimeV2));
  console.log('realtime v2 (anime):', JSON.stringify(result.data.realtimeV2Anime));
  console.log('realtime v1 (legacy):', JSON.stringify(result.data.realtimeV1));
  console.log('lifecycle', JSON.stringify(result.data.lifecycle));
} finally {
  await browser.close();
}
