// Copyright (C) 2026 Mike Dillmann (DivCurl)
// GNU General Public License v3 or later; see LICENSE.
//
// Checks static/ready-wait.js: a start page drawn while the gateway's game data isn't ready reloads on
// its own once it is, with the Host a Match controls enabled. Restart the test gateway first, then:
//   node spike/pages/ready-wait-check.mjs [http://localhost:18092]
// Opens the start page as soon as the gateway answers (headless Chrome on a free DevTools port).
import { spawn } from 'node:child_process';
import { mkdtempSync, readFileSync, existsSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';

const GW = process.argv[2] || 'http://localhost:18092';
const PAGE = GW + '/system/cstrike/';
const CHROME = 'C:/Program Files/Google/Chrome/Application/chrome.exe';
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

// 1. wait for the gateway to serve the start page at all
const t0 = Date.now();
for (;;) {
  try { if ((await fetch(PAGE)).status === 200) break; } catch (e) { /* not up yet */ }
  if (Date.now() - t0 > 240000) throw new Error('gateway never answered');
  await sleep(250);
}
console.log(`gateway answered after ${((Date.now() - t0) / 1000).toFixed(1)} s`);

// 2. Chrome, on a free port
const dir = mkdtempSync(join(tmpdir(), 'cs-ready-'));
const chrome = spawn(CHROME, ['--headless=new', '--remote-debugging-port=0', `--user-data-dir=${dir}`,
  '--no-first-run', '--no-default-browser-check', 'about:blank'], { stdio: 'ignore' });
let port;
for (let i = 0; i < 100 && !port; i++) {
  const f = join(dir, 'DevToolsActivePort');
  if (existsSync(f)) port = readFileSync(f, 'utf8').split('\n')[0].trim();
  else await sleep(100);
}
const target = (await (await fetch(`http://127.0.0.1:${port}/json/list`)).json()).find((t) => t.type === 'page');
const ws = new WebSocket(target.webSocketDebuggerUrl);
await new Promise((r) => ws.addEventListener('open', r));
let id = 0;
const pending = new Map();
let loads = 0;
ws.addEventListener('message', (ev) => {
  const m = JSON.parse(ev.data);
  if (m.id && pending.has(m.id)) { pending.get(m.id)(m.result); pending.delete(m.id); }
  if (m.method === 'Page.loadEventFired') loads++;
});
const send = (method, params = {}) => new Promise((r) => { const n = ++id; pending.set(n, r); ws.send(JSON.stringify({ id: n, method, params })); });
const evalJs = async (expr) => (await send('Runtime.evaluate', { expression: expr, returnByValue: true })).result.value;
const state = () => evalJs(`({ data: (document.getElementById('gwData')||{}).textContent || '',
  mapDisabled: !!(document.getElementById('mpMap')||{}).disabled,
  waiting: !!document.querySelector('script[src*="ready-wait.js"]') })`);

let rc = 0;
try {
  await send('Page.enable');
  await send('Page.navigate', { url: PAGE });
  while (loads < 1) await sleep(50);
  const first = await state();
  console.log('first load:', JSON.stringify(first));
  if (!first.waiting) {
    console.log(first.mapDisabled ? 'FAIL: controls disabled but no ready-wait.js' : 'MISSED: the data was already ready (restart the gateway and run at once)');
    rc = first.mapDisabled ? 1 : 2;
  } else {
    const t1 = Date.now();
    while (loads < 2 && Date.now() - t1 < 120000) {
      await sleep(250);
      const s = await state().catch(() => null);
      if (s && s.data) process.stdout.write(`\r  waiting: ${s.data}            `);
    }
    console.log();
    const after = await state();
    console.log(`after ${((Date.now() - t1) / 1000).toFixed(1)} s, load ${loads}:`, JSON.stringify(after));
    const ok = loads >= 2 && !after.mapDisabled && /Ready/.test(after.data) && !after.waiting;
    console.log(ok ? 'PASS: reloaded on its own with the controls enabled' : 'FAIL');
    rc = ok ? 0 : 1;
  }
} finally {
  ws.close();
  chrome.kill();
  await sleep(500);
  try { rmSync(dir, { recursive: true, force: true }); } catch (e) { /* Chrome still letting go */ }
}
process.exit(rc);
