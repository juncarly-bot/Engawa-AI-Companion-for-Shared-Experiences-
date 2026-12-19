// Minimal Chrome DevTools Protocol client for headless Edge (Node 22+ global fetch/WebSocket; no npm deps).
import { spawn } from 'node:child_process';
import { mkdtempSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { setTimeout as sleep } from 'node:timers/promises';

export const EDGE_CANDIDATES = [
  'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe',
  'C:/Program Files/Microsoft/Edge/Application/msedge.exe',
  'C:/Program Files/Google/Chrome/Application/chrome.exe',
  'C:/Program Files (x86)/Google/Chrome/Application/chrome.exe'
];

export async function launchBrowser({ executable, port }) {
  const userDataDir = mkdtempSync(join(tmpdir(), 'engawa-anim-edge-'));
  const args = [
    '--headless=new', '--disable-gpu', '--disable-extensions', '--no-first-run', '--no-default-browser-check',
    '--hide-scrollbars', '--mute-audio', '--allow-file-access-from-files', '--disable-background-timer-throttling',
    '--disable-renderer-backgrounding', '--disable-backgrounding-occluded-windows',
    '--enable-precise-memory-info', '--js-flags=--expose-gc',
    `--remote-debugging-port=${port}`, `--user-data-dir=${userDataDir}`, 'about:blank'
  ];
  const child = spawn(executable, args, { stdio: 'ignore', windowsHide: true });
  let version = null;
  for (let i = 0; i < 150; i++) {
    await sleep(100);
    try {
      const res = await fetch(`http://127.0.0.1:${port}/json/version`);
      if (res.ok) { version = await res.json(); break; }
    } catch {}
    if (child.exitCode != null) throw new Error(`browser exited early: ${child.exitCode}`);
  }
  if (!version) {
    try { child.kill(); } catch {}
    throw new Error('browser did not expose CDP endpoint');
  }
  let list = [];
  for (let i = 0; i < 50; i++) {
    const res = await fetch(`http://127.0.0.1:${port}/json/list`);
    list = await res.json();
    if (list.some(t => t.type === 'page')) break;
    await sleep(100);
  }
  const page = list.find(t => t.type === 'page');
  if (!page) throw new Error('no page target');
  const client = new CdpClient(page.webSocketDebuggerUrl);
  await client.open();
  await client.send('Page.enable');
  await client.send('Runtime.enable');
  const close = async () => {
    try { await client.send('Browser.close'); } catch {}
    try { client.close(); } catch {}
    try { child.kill(); } catch {}
    await sleep(150);
    try { rmSync(userDataDir, { recursive: true, force: true }); } catch {}
  };
  return { child, client, close, version, port };
}

export class CdpClient {
  constructor(wsUrl) {
    this.wsUrl = wsUrl;
    this.ws = null;
    this.nextId = 1;
    this.pending = new Map();
    this.events = [];
  }
  open() {
    return new Promise((resolve, reject) => {
      const ws = new WebSocket(this.wsUrl);
      this.ws = ws;
      ws.addEventListener('open', () => resolve());
      ws.addEventListener('error', e => reject(new Error('websocket error: ' + (e.message || e.type))));
      ws.addEventListener('message', ev => {
        let msg;
        try { msg = JSON.parse(ev.data); } catch { return; }
        if (msg.id) {
          const p = this.pending.get(msg.id);
          if (!p) return;
          this.pending.delete(msg.id);
          if (msg.error) p.reject(new Error(`${msg.error.message} (${JSON.stringify(msg.error.data || '')})`));
          else p.resolve(msg.result);
        } else if (msg.method) {
          this.events.push(msg);
        }
      });
      ws.addEventListener('close', () => {
        for (const p of this.pending.values()) p.reject(new Error('websocket closed'));
        this.pending.clear();
      });
    });
  }
  send(method, params = {}) {
    const id = this.nextId++;
    return new Promise((resolve, reject) => {
      this.pending.set(id, { resolve, reject });
      this.ws.send(JSON.stringify({ id, method, params }));
    });
  }
  async evaluate(expression, { awaitPromise = true, returnByValue = true } = {}) {
    const res = await this.send('Runtime.evaluate', { expression, awaitPromise, returnByValue });
    if (res.exceptionDetails) {
      const d = res.exceptionDetails;
      throw new Error('JS exception: ' + (d.exception?.description || d.text || 'unknown'));
    }
    return res.result?.value;
  }
  async navigate(url, readyExpr = 'document.readyState === "complete"', timeoutMs = 30000) {
    await this.send('Page.navigate', { url });
    const until = Date.now() + timeoutMs;
    while (Date.now() < until) {
      await sleep(100);
      try {
        if (await this.evaluate(`!!(${readyExpr})`)) return true;
      } catch {}
    }
    throw new Error('navigate timeout: ' + url);
  }
  close() { try { this.ws?.close(); } catch {} }
}
