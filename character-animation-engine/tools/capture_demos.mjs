// Capture the four Phase 2 co-viewing demos from the real browser engine (Phase 1 legacy + Phase 2 v2).
// Usage: node tools/capture_demos.mjs [--only game_coplay] [--fps 24] [--legacy-fps 12] [--no-encode] [--keep-frames]
import { launchBrowser, EDGE_CANDIDATES } from './cdp_client.mjs';
import { existsSync, mkdirSync, writeFileSync, readdirSync, rmSync, statSync, createWriteStream } from 'node:fs';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';
import { pathToFileURL } from 'node:url';
import { spawnSync } from 'node:child_process';

const args = process.argv.slice(2);
const opt = (name, def) => { const i = args.indexOf('--' + name); return i >= 0 && args[i + 1] && !args[i + 1].startsWith('--') ? args[i + 1] : def; };
const flag = name => args.includes('--' + name);
const fps = parseInt(opt('fps', '24'), 10);
const legacyFps = parseInt(opt('legacy-fps', '12'), 10);
const only = opt('only', null);
const batchSize = 8;
const root = resolve(process.cwd());
const outDir = join(root, 'demos', 'phase2');
const framesRoot = join(tmpdir(), 'engawa-anim-frames-' + process.pid);
mkdirSync(outDir, { recursive: true });
mkdirSync(framesRoot, { recursive: true });

function saveDataUrl(dataUrl, path) {
  const comma = dataUrl.indexOf(',');
  if (comma < 0) throw new Error('invalid data URL');
  writeFileSync(path, Buffer.from(dataUrl.slice(comma + 1), 'base64'));
}

const exe = EDGE_CANDIDATES.find(p => existsSync(p));
if (!exe) throw new Error('No Edge/Chrome executable found');
const port = 19500 + (process.pid % 300);
const browser = await launchBrowser({ executable: exe, port });
const manifest = { schema: 'engawa-animation-phase2-demo-capture-v1', capturedAt: new Date().toISOString(), browser: browser.version.Browser, fps, legacyFps, demos: [] };
try {
  const runner = pathToFileURL(join(outDir, 'runner.html')).href;
  await browser.client.navigate(runner, 'window.Phase2Demo && window.Phase2Demo.ready === true');
  const scenarios = await browser.client.evaluate('Phase2Demo.scenarioList()');
  const catalog = await browser.client.evaluate('Phase2Demo.catalog()');
  writeFileSync(join(outDir, 'catalog.json'), JSON.stringify(catalog, null, 2) + '\n');
  for (const sc of scenarios) {
    if (only && sc.id !== only) continue;
    const dirs = {};
    for (const version of ['v2', 'v1']) {
      const d = join(framesRoot, sc.id, version);
      mkdirSync(d, { recursive: true });
      dirs[version] = d;
    }
    const t0 = Date.now();
    // --- v2 ---
    await browser.client.evaluate(`Phase2Demo.init('v2', ${JSON.stringify(sc.id)}, {})`);
    const countV2 = Math.max(1, Math.floor(sc.duration * fps) - 1);
    let written = 0;
    let traceEvery = Math.max(1, Math.round(fps / 2));
    const trace = [];
    const transparentAt = Math.floor(countV2 * 0.55);
    while (written < countV2) {
      const n = Math.min(batchSize, countV2 - written);
      const urls = await browser.client.evaluate(`Phase2Demo.renderBatch(${n}, ${fps}, 'color')`);
      for (const url of urls) {
        saveDataUrl(url, join(dirs.v2, `f_${String(written).padStart(5, '0')}.jpg`));
        written++;
      }
      if (written % Math.max(1, traceEvery) < batchSize) {
        const tel = await browser.client.evaluate('Phase2Demo.currentTelemetry()');
        trace.push({ ...tel, approxTime: +(written / fps).toFixed(2) });
      }
    }
    {
      const png = await browser.client.evaluate("Phase2Demo.renderCurrent('transparent')");
      saveDataUrl(png, join(outDir, `${sc.id}_transparent.png`));
    }
    const v2ElapsedMs = Date.now() - t0;
    // --- v1 legacy ---
    const t1 = Date.now();
    await browser.client.evaluate(`Phase2Demo.init('v1', ${JSON.stringify(sc.id)}, {})`);
    const countV1 = Math.max(1, Math.floor(sc.duration * legacyFps) - 1);
    written = 0;
    while (written < countV1) {
      const n = Math.min(batchSize, countV1 - written);
      const urls = await browser.client.evaluate(`Phase2Demo.renderBatch(${n}, ${legacyFps}, 'color')`);
      for (const url of urls) {
        saveDataUrl(url, join(dirs.v1, `f_${String(written).padStart(5, '0')}.jpg`));
        written++;
      }
    }
    const v1ElapsedMs = Date.now() - t1;
    const eventsDoc = {
      schema: 'engawa-animation-phase2-demo-events-v1',
      id: sc.id, title: sc.title, durationSec: sc.duration, background: sc.background || null, accent: sc.accent || null,
      capture: { v2Fps: fps, v2Frames: countV2, legacyFps, legacyFrames: countV1 },
      scripts: { v2: 'actual Phase 2 JS engine rendered in headless Edge Canvas', v1: 'Phase 1 JS engine (6cfc0c4) driven with the same scenario events mapped to Phase 1 capabilities (no layered routines/stage/emotion phases)' },
      scenes: sc.scenes, lines: sc.lines, events: sc.events,
      motionIds: {
        actions: [...new Set((sc.events || []).filter(e => e.type === 'action').map(e => e.id))],
        humorRoutines: [...new Set((sc.events || []).filter(e => e.type === 'humor').map(e => e.id))],
        emotionScenarios: [...new Set((sc.events || []).filter(e => e.type === 'emotion').map(e => e.spec))],
        emergencies: (sc.events || []).filter(e => e.type === 'emergency').map(e => ({ t: e.t, style: e.style, duration: e.duration, recovery: e.recovery }))
      }
    };
    writeFileSync(join(outDir, `${sc.id}_events.json`), JSON.stringify(eventsDoc, null, 2) + '\n');
    writeFileSync(join(framesRoot, sc.id, 'trace.json'), JSON.stringify(trace, null, 2) + '\n');
    manifest.demos.push({ id: sc.id, title: sc.title, durationSec: sc.duration, v2Frames: countV2, legacyFrames: countV1,
      captureV2Ms: v2ElapsedMs, captureV1Ms: v1ElapsedMs, v2MsPerFrame: +(v2ElapsedMs / countV2).toFixed(2), v1MsPerFrame: +(v1ElapsedMs / countV1).toFixed(2) });
    console.log(`captured ${sc.id}: v2 ${countV2} frames (${v2ElapsedMs}ms), legacy ${countV1} frames (${v1ElapsedMs}ms)`);
  }
  writeFileSync(join(outDir, 'capture_manifest.json'), JSON.stringify(manifest, null, 2) + '\n');
  if (!flag('no-encode')) {
    const enc = spawnSync('python', [join(root, 'tools', 'encode_demos.py'), framesRoot, outDir, String(fps), String(legacyFps)], { stdio: 'inherit' });
    if (enc.status !== 0) throw new Error('encode_demos.py failed with ' + enc.status);
  }
} finally {
  await browser.close();
  if (!flag('keep-frames')) { try { rmSync(framesRoot, { recursive: true, force: true }); } catch {} }
  else console.log('frames kept at', framesRoot);
}
