// Smoke test of the rebuilt Phase 2 single-file HTML UI (Engawa-Animation-Engine.html) in headless Edge.
import { launchBrowser, EDGE_CANDIDATES } from '../tools/cdp_client.mjs';
import { existsSync } from 'node:fs';
import { resolve, join } from 'node:path';
import { pathToFileURL } from 'node:url';

const root = resolve(process.cwd());
const exe = EDGE_CANDIDATES.find(p => existsSync(p));
const browser = await launchBrowser({ executable: exe, port: 19700 + (process.pid % 90) });
try {
  const url = pathToFileURL(join(root, 'Engawa-Animation-Engine.html')).href;
  await browser.client.navigate(url, 'document.readyState === "complete" && document.querySelectorAll("#scenarioBar button").length === 4');
  const info = await browser.client.evaluate(`(async () => {
    const chips = [...document.querySelectorAll('#scenarioBar button')].map(b => b.textContent);
    document.querySelectorAll('#scenarioBar button')[2].click();
    await new Promise(r => setTimeout(r, 600));
    const tel = document.getElementById('telemetry').innerText;
    const clock = document.getElementById('demoClock').textContent;
    const routines = [...document.querySelectorAll('#selRoutine option')].map(o => o.value);
    document.getElementById('btnRoutine').click();
    await new Promise(r => setTimeout(r, 300));
    return { chips, clock, telemetry: tel.slice(0, 200), routineOptions: routines.length, routineNote: document.getElementById('routineNote').textContent.slice(0, 80), scene: document.getElementById('sceneLabel').textContent };
  })()`);
  const problems = browser.client.events.filter(e => e.method === 'Runtime.exceptionThrown');
  console.log(JSON.stringify({ info, exceptions: problems.length }, null, 2));
  if (problems.length || info.chips.length !== 4 || info.routineOptions !== 10) process.exitCode = 1;
} finally {
  await browser.close();
}
