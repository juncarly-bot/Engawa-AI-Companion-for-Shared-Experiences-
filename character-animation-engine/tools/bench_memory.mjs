// JS heap measurement in headless Edge (Phase 2 v2 vs Phase 1 legacy) after GC.
import { launchBrowser, EDGE_CANDIDATES } from './cdp_client.mjs';
import { existsSync, mkdirSync, writeFileSync } from 'node:fs';
import { join, resolve } from 'node:path';
import { pathToFileURL } from 'node:url';

const root = resolve(process.cwd());
const outDir = join(root, 'measurements');
mkdirSync(outDir, { recursive: true });
const exe = EDGE_CANDIDATES.find(p => existsSync(p));
const browser = await launchBrowser({ executable: exe, port: 19910 + (process.pid % 80) });
const expr = `(async () => {
  const S = window.Phase2Demo;
  const cv = document.createElement('canvas'); cv.width = 640; cv.height = 640;
  const ctx = cv.getContext('2d', { alpha: true });
  const MB = 1024 * 1024;
  const heap = () => (performance.memory ? +(performance.memory.usedJSHeapSize / MB).toFixed(2) : null);
  const out = {};
  for (const version of ['v2', 'v1']) {
    S.init(version, 'anime_coview', {});
    const engine = S.getEngine();
    const edits = []; let esc = 0, events = 0;
    const orig = engine.render.bind(engine);
    engine.render = (...a) => { const r = orig(...a); esc++; return r; };
    gc(); gc(); const base = heap();
    const t0 = performance.now();
    for (let i = 0; i < 2400; i++) { engine.update(1 / 60); engine.render(ctx, 640, 640); }
    const ms = performance.now() - t0;
    gc(); gc(); const after = heap();
    const shadow = engine.shadowCtx || engine.shadow || null;
    out[version] = { heapBaseMB: base, heapAfter2400FramesMB: after, growthMB: base != null ? +(after - base).toFixed(2) : null,
      frames: 2400, totalMs: +ms.toFixed(1), msPerFrame: +(ms / 2400).toFixed(3), renderCalls: esc };
  }
  return { userAgent: navigator.userAgent, memory: out,
    domNodes: document.getElementsByTagName('*').length, heapLimitMB: performance.memory ? +(performance.memory.jsHeapSizeLimit / MB).toFixed(1) : null };
})()`;
try {
  await browser.client.navigate(pathToFileURL(join(root, 'demos', 'phase2', 'runner.html')).href, 'window.Phase2Demo && window.Phase2Demo.ready === true');
  const data = await browser.client.evaluate(expr);
  const result = { schema: 'engawa-animation-phase2-edge-memory-v1', measuredAt: new Date().toISOString(), browser: browser.version, note: 'Headless Edge JS heap after forced GC; includes embedded 27 WebP data URLs loaded once in the runner page (not Android ART heap).', data };
  writeFileSync(join(outDir, 'edge_memory.json'), JSON.stringify(result, null, 2) + '\n');
  console.log(JSON.stringify(result, null, 2));
} finally {
  await browser.close();
}
