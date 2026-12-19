// Regression tests for the Phase 2 browser engine (engine.js) using Node's built-in test-free assertion runner.
// Run: node character-animation-engine/tests/engine_v2.test.mjs
import assert from 'node:assert/strict';
import { createRequire } from 'node:module';
import { fileURLToPath } from 'node:url';
import { dirname, join } from 'node:path';

const here = dirname(fileURLToPath(import.meta.url));
const require = createRequire(import.meta.url);
const src = require('node:fs').readFileSync(join(here, '..', 'engine.js'), 'utf8');
// Node has no Path2D; the renderer only constructs them for ctx.clip()/stroke()/fill(), which the fake context records.
globalThis.Path2D = class Path2D { constructor(d) { this.d = d; } };
const sandbox = { window: {} };
new Function('window', src)(sandbox.window); // engine.js sets global.EngawaEngine and module.exports; module absent here
assert.ok(sandbox.window.EngawaEngine, 'window.EngawaEngine exported');
const E = sandbox.window.EngawaEngine;
const { STYLES, ACTIONS_53, COVIEWING_DEMO, EMOTION_SPECS, HUMOR_ROUTINES, DEMO_SCENARIOS, EmotionDynamics, CharacterAnimationEngine } = E;

// Minimal 27-style fake art: each asset is a 1x1-like object usable by renderer drawImage and pattern helpers.
const fakeArt = new Proxy({}, { get: (t, k) => (k === 'width' ? 512 : k === 'height' ? 512 : {}) });
function fakeCtx() {
  const calls = [];
  const target = { calls, canvas: { width: 640, height: 640 } };
  const handler = {
    get(t, prop) {
      if (prop in t) return t[prop];
      if (prop === 'createLinearGradient' || prop === 'createRadialGradient') return () => ({ addColorStop() {} });
      if (prop === 'measureText') return () => ({ width: 42 });
      if (prop === 'createPattern') return () => ({});
      if (prop === 'getImageData') return () => ({ data: new Uint8ClampedArray(4) });
      return (...args) => { calls.push([prop, ...args]); };
    },
    set(t, prop, v) { t[prop] = v; return true; }
  };
  return new Proxy(target, handler);
}

let passed = 0, failed = 0;
function test(name, fn) {
  try { fn(); passed++; console.log('PASS', name); }
  catch (e) { failed++; console.log('FAIL', name, '-', e.message.split('\n')[0]); }
}

test('catalog keeps 27 styles, 54 action definitions (53 legacy IDs + sad_extra alias) and 36s legacy co-viewing demo', () => {
  assert.equal(Object.keys(STYLES).length, 27);
  assert.equal(ACTIONS_53.length, 54);
  const ids = new Set(ACTIONS_53.map(a => a.id));
  assert.equal(ids.size, 54, 'all action definitions have unique IDs');
  const legacy = [...ids].filter(id => id !== 'sad_extra');
  assert.equal(legacy.length, 53, '53 legacy IDs exclude the sad_extra alias');
  for (const id of ['idle_alive', 'pet', 'tea', 'read', 'walk', 'hide_peek', 'lifted', 'sad', 'sad_extra', 'clap', 'victory_comeback']) assert.ok(ids.has(id), 'missing action ' + id);
  assert.equal(Math.max(...COVIEWING_DEMO.map(d => d.t1)), 36, 'legacy 36s co-viewing demo preserved');
});

test('20 emotion specs, 10 humor routines and 4 demo scenarios within 30-60s', () => {
  assert.equal(EMOTION_SPECS.length, 20);
  assert.equal(HUMOR_ROUTINES.length, 10);
  assert.equal(DEMO_SCENARIOS.length, 4);
  for (const s of DEMO_SCENARIOS) { assert.ok(s.duration >= 30 && s.duration <= 60, s.id + ' duration'); assert.ok(s.events.length >= 10); }
  assert.deepEqual(DEMO_SCENARIOS.map(s => s.id), ['game_coplay', 'anime_coview', 'study_focus', 'humor_inside_joke']);
});

test('emotion episode runs through onset/peak/sustain/release/afterglow and returns to baseline', () => {
  const d = new EmotionDynamics();
  const spec = EMOTION_SPECS.find(s => s.id === 'joy_small');
  const ep = d.trigger('joy_small', 0, 1.0, 1.0);
  assert.ok(ep);
  const seen = new Set();
  const phases = [];
  for (let t = 0; t <= (spec.attack + spec.peak + spec.sustain + spec.release + spec.afterglow) + 0.5; t += 0.02) {
    const o = d.evaluate(t);
    if (o.phase !== 'baseline' && !o.active) phases.push(o.phase);
    seen.add(o.phase);
  }
  for (const p of ['onset', 'peak', 'sustain', 'release', 'afterglow', 'baseline']) assert.ok(seen.has(p), 'phase ' + p + ' seen: ' + [...seen]);
  assert.equal(d.evaluate(ep.start + 999).active, false);
});

test('pre-start evaluate is baseline and does not advance the episode', () => {
  const d = new EmotionDynamics();
  d.trigger('surprise', 5, 1);
  const pre = d.evaluate(4.9);
  assert.equal(pre.active, false); assert.equal(pre.phase, 'baseline'); assert.equal(pre.style, 'idle');
  const on = d.evaluate(5.01);
  assert.equal(on.active, true); assert.equal(on.phase, 'onset');
});

test('intensity and duration scale produce bounded weights and clamp invalid input', () => {
  const d = new EmotionDynamics();
  const spec = EMOTION_SPECS.find(s => s.id === 'anger');
  const base = spec.attack + spec.peak + spec.sustain + spec.release + spec.afterglow;
  assert.equal(d.trigger('unknown', 0, 1, 1), null);
  assert.ok(d.trigger('anger', NaN, 99, -5), 'trigger returns spec');
  const o = d.evaluate(0.3);
  assert.ok(Number.isFinite(o.weight) && Number.isFinite(o.effectivePower));
  assert.equal(o.intensityScale, 1.5, 'intensity clamped to upper bound');
  assert.ok(Math.abs(o.totalDuration - base * 0.25) < 1e-6, 'duration clamped to lower bound');
  assert.ok(o.effectivePower > 0 && o.effectivePower <= 1.5);
  const d2 = new EmotionDynamics();
  d2.trigger('anger', 0, 1.0, 0.8);
  const low = d2.evaluate(0.3);
  const d3 = new EmotionDynamics();
  d3.trigger('anger', 0, 1.4, 0.8);
  const high = d3.evaluate(0.3);
  assert.ok(high.effectivePower > low.effectivePower, 'intensity scales effective power');
  assert.ok(Math.abs(high.totalDuration - base * 0.8) < 1e-6, 'duration scale applied');
});

test('numeric OCC interface maps deterministically (18 scenarios)', () => {
  // triggerFromOcc(intensity, valence, arousal, expectationGap, payoff, predictionHit, predictionMiss, correction, now)
  const d = new EmotionDynamics();
  const cases = [
    [[0.6, 0.2, 0.3, 0, false, false, false, false], 'joy_small'],
    [[0.85, -0.7, 0.8, 0.2, false, false, false, true], 'surprise'],
    [[0.9, 0.9, 0.85, 0, true, false, false, false], 'comeback_victory'],
    [[0.85, 0.8, 0.8, 0.2, true, false, false, false], 'comeback_victory'],
    [[0.8, 0.85, 0.7, 0, true, false, false, false], 'comeback_victory'],
    [[0.8, 0.7, 0.65, 0, false, true, false, false], 'joy_big'],
    [[0.5, 0.2, 0.3, 0, false, true, false, false], 'joy_big'],
    [[0.6, -0.2, 0.4, 0, false, false, true, false], 'prediction_miss'],
    [[0.7, -0.5, 0.6, 0, false, false, false, false], 'anger'],
    [[0.7, -0.3, 0.4, 0, false, false, false, false], 'unexpected_defeat'],
    [[0.6, -0.3, 0.35, 0, false, false, false, false], 'disappointment'],
    [[0.75, 0.3, 0.7, 0.6, false, false, false, false], 'surprise'],
    [[0.8, 0.1, 0.65, 0.8, false, false, false, false], 'surprise'],
    [[0.6, -0.1, 0.4, 0.6, false, false, false, false], 'confusion'],
    [[0.75, 0.0, 0.75, 0, false, false, false, false], 'surprise'],
    [[0.5, 0.3, 0.4, 0, false, false, false, false], 'joy_small'],
    [[0.35, 0.0, 0.25, 0, false, false, false, false], 'focus'],
    [[0.45, 0.1, 0.5, 0.3, false, false, false, false], 'curiosity']
  ];
  for (const [args, expected] of cases) {
    d.clear();
    const out = d.triggerFromOcc(...args, 0);
    assert.equal(out, expected, JSON.stringify(args) + ' -> ' + out + ' expected ' + expected);
    assert.equal(d.active.spec.id, expected, 'active episode set');
  }
});

test('engine boots, keeps 8+ independent channels, runs all four scenarios without NaN', () => {
  for (const sc of DEMO_SCENARIOS) {
    const eng = new CharacterAnimationEngine(fakeArt, { blinkSeed: 20261220 });
    eng.startScenario(sc.id);
    const ctx = fakeCtx();
    const frames = Math.round(sc.duration * 30);
    for (let i = 0; i < frames; i++) {
      eng.update(1 / 30); eng.render(ctx, 640, 640);
      if (i === Math.floor(frames / 2)) assert.ok(eng.scenarioTime > sc.duration * 0.45 && eng.scenarioTime < sc.duration * 0.6, sc.id + ' mid scenarioTime ' + eng.scenarioTime);
      const t = eng.getTelemetry();
      for (const k of ['gazeX', 'browLift', 'ear', 'hairSway', 'bodySway', 'stageX', 'bodyTilt', 'mouthOpenEffective', 'recovery']) assert.ok(Number.isFinite(t[k]), sc.id + ' ' + k + '=' + t[k]);
    }
    // scenarios loop seamlessly: after the duration the scenario resets to 0 and keeps playing
    assert.equal(eng.scenario && eng.scenario.id, sc.id, sc.id + ' scenario still active (looping)');
    assert.ok(eng.scenarioTime >= 0 && eng.scenarioTime < 0.06, sc.id + ' looped to start: ' + eng.scenarioTime);
    assert.ok(Math.abs(eng.time - sc.duration) < 0.05, sc.id + ' elapsed ' + eng.time + ' vs ' + sc.duration);
    assert.ok(ctx.calls.length > 5000, 'render ops ' + ctx.calls.length);
  }
});

test('all 54 action definitions and 10 humor routines trigger without error', () => {
  const eng = new CharacterAnimationEngine(fakeArt);
  for (const def of ACTIONS_53) { const r = eng.triggerAction53(def.id, def.id.length); assert.ok(r, 'action ' + def.id); eng.update(0.05); }
  for (const r of HUMOR_ROUTINES) { const out = eng.playHumorRoutine(r.id, 0.9); assert.ok(out, 'routine ' + r.id); for (let i = 0; i < 12; i++) eng.update(0.05); }
});

test('lip-sync protection keeps mouth open while speaking and hands control back on release', () => {
  const eng = new CharacterAnimationEngine(fakeArt);
  eng.setTalkLevel(0.8);
  for (let i = 0; i < 30; i++) eng.update(1 / 60);
  eng.triggerEmotion('anger', 1.0);
  for (let i = 0; i < 30; i++) { eng.update(1 / 60); assert.ok(eng.mouthOpenEffective >= 5.0, 'mouth stays open: ' + eng.mouthOpenEffective); assert.equal(eng.lipsyncProtected, true); }
  eng.setTalkLevel(0);
  for (let i = 0; i < 120; i++) eng.update(1 / 60);
  assert.equal(eng.speaking, false);
  assert.ok(eng.mouthOpenEffective < 10, 'mouth relaxes after speech: ' + eng.mouthOpenEffective);
});

test('emergency preempts humor routine and action, then recovery restores lower layers', () => {
  const eng = new CharacterAnimationEngine(fakeArt);
  eng.triggerAction53('clap', 1);
  eng.playHumorRoutine('exasperated_shake', 1.0, 2);
  eng.triggerEmergency('surprise', 1.0, 0.4, 0.5);
  eng.update(1 / 60);
  const t1 = eng.getTelemetry();
  assert.equal(t1.emergency, true);
  assert.equal(t1.routinePhase, 'none');
  assert.equal(t1.routine, '');
  // total = duration 0.4 + release 0.28 + recovery 0.5 = 1.18s; recovery phase starts at 0.68s
  for (let i = 0; i < 30; i++) eng.update(1 / 60); // ~0.5s: emergency still held
  assert.equal(eng.getTelemetry().emergency, true);
  for (let i = 0; i < 15; i++) eng.update(1 / 60); // ~0.75s: recovery phase
  const t2 = eng.getTelemetry();
  assert.equal(t2.emergency, false);
  assert.ok(t2.recovery > 0, 'recovery phase active: ' + t2.recovery);
});

test('deterministic with seed; pause/stop freeze time; low power reduces secondary amplitude', () => {
  const run = (low) => {
    const eng = new CharacterAnimationEngine(fakeArt, { blinkSeed: 777 });
    eng.setLowPower(low); eng.startScenario('anime_coview');
    for (let i = 0; i < 300; i++) eng.update(1 / 60);
    const t = eng.getTelemetry();
    return JSON.stringify([t.gazeX, t.browLift, t.bodySway, t.hairSway, t.ear, t.blink]);
  };
  assert.equal(run(false), run(false), 'same seed same motion');
  const full = JSON.parse(run(false)), low = JSON.parse(run(true));
  assert.notDeepEqual(full, low);
  const eng = new CharacterAnimationEngine(fakeArt);
  eng.startScenario('study_focus');
  eng.setPaused(true); const t = eng.time; eng.update(0.5); assert.equal(eng.time, t);
  eng.setPaused(false); eng.update(0.25); assert.ok(eng.time > t);
  eng.stop(); const s = eng.time; eng.update(0.5); assert.equal(eng.time, s);
});

test('legacy 36s demo and manual steady emotion API still work', () => {
  const eng = new CharacterAnimationEngine(fakeArt);
  eng.setEmotion('happy', 0.9);
  eng.startDemo();
  for (let i = 0; i < 36 * 30; i++) eng.update(1 / 30);
  assert.ok(eng.time >= 36);
  assert.equal(eng.activeAction === undefined, false);
});

console.log(`\n${passed} passed, ${failed} failed`);
process.exit(failed ? 1 : 0);
