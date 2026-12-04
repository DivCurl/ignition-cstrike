// Copyright (C) 2026 Mike Dillmann (DivCurl)
// GNU General Public License v3 or later; see LICENSE.
//
// Renders Admin Settings on a test gateway in headless Chrome: logs in (or sets the master password
// with the setup code from the container's log on a fresh gateway), opens the dialog, then for each
// step runs a bit of the page's JavaScript and saves the whole dialog as a PNG.
//
// Usage: node spike/pages/admin-dialog.mjs BASE CONTAINER OUT_DIR NAME=JS [NAME=JS ...]
//   (a NAME starting with view- saves the 1280x900 window instead of the whole dialog)
//   BASE e.g. http://127.0.0.1:18144/system/cstrike; JS runs in the page before the shot ('' for none)
// Environment: MASTER, the master password (default players-test-pw, as spike/players-test.sh).
// Chrome draws with the GPU and picks a free DevTools port.
import { spawn, execSync } from 'node:child_process';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';

const [BASE, CONTAINER, OUT, ...steps] = process.argv.slice(2);
const MASTER = process.env.MASTER || 'players-test-pw';
const CHROME = process.env.CHROME || 'C:/Program Files/Google/Chrome/Application/chrome.exe';
fs.mkdirSync(OUT, { recursive: true });

const profile = fs.mkdtempSync(path.join(os.tmpdir(), 'cs-admin-'));
const chrome = spawn(CHROME, ['--headless=new', '--remote-debugging-port=0', '--user-data-dir=' + profile,
  '--window-size=1280,900', '--use-angle=d3d11', '--enable-gpu', '--ignore-gpu-blocklist', 'about:blank'], { stdio: 'ignore' });
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

let port = null;
for (let i = 0; i < 100 && !port; i++) {
  await sleep(100);
  try { port = fs.readFileSync(path.join(profile, 'DevToolsActivePort'), 'utf8').split('\n')[0].trim() || null; } catch (e) { /* not yet */ }
}
const targets = await (await fetch(`http://127.0.0.1:${port}/json`)).json();
const ws = new WebSocket(targets.find((t) => t.type === 'page').webSocketDebuggerUrl);
await new Promise((r) => ws.addEventListener('open', r));
let id = 0;
const pending = new Map();
ws.addEventListener('message', (e) => {
  const m = JSON.parse(e.data);
  if (m.id && pending.has(m.id)) { pending.get(m.id)(m); pending.delete(m.id); }
});
const call = (method, params = {}) => new Promise((r) => { const i = ++id; pending.set(i, r); ws.send(JSON.stringify({ id: i, method, params })); });
const evaluate = async (expr) => {
  const r = await call('Runtime.evaluate', { expression: expr, awaitPromise: true, returnByValue: true });
  if (r.result && r.result.exceptionDetails) throw new Error(JSON.stringify(r.result.exceptionDetails));
  return r.result && r.result.result ? r.result.result.value : undefined;
};

try {
  await call('Page.enable');
  await call('Page.navigate', { url: BASE + '/' });
  await sleep(2500);
  const state = await evaluate(`fetch('${BASE}/admin/state').then(r => r.json())`);
  if (state.setupRequired) {
    const log = execSync(`docker logs ${CONTAINER} 2>&1`, { encoding: 'utf8', maxBuffer: 1 << 28 });
    const code = [...log.matchAll(/setup code for the master password[^:]*: ([A-Z0-9-]+)/g)].pop()[1];
    console.log('setup:', await evaluate(`fetch('${BASE}/admin/setup', { method: 'POST', body: new URLSearchParams({ code: '${code}', password: '${MASTER}' }) }).then(r => r.status)`));
  } else if (!state.admin) {
    console.log('login:', await evaluate(`fetch('${BASE}/admin/login', { method: 'POST', body: new URLSearchParams({ password: '${MASTER}' }) }).then(r => r.status)`));
  }
  await call('Page.navigate', { url: BASE + '/' });
  await sleep(2500);
  await evaluate('window.openAdminSettings(); 1');
  await sleep(1500);
  for (const s of steps) {
    const eq = s.indexOf('=');
    const name = s.slice(0, eq), js = s.slice(eq + 1);
    if (js) console.log(name + ':', await evaluate(`(async () => { ${js} })()`));
    await sleep(1200);
    if (name.startsWith('view-')) {   // the window as it is (1280x900), the dialog scrolled as the step left it
      const shot = await call('Page.captureScreenshot', { format: 'png' });
      fs.writeFileSync(path.join(OUT, name + '.png'), Buffer.from(shot.result.data, 'base64'));
      console.log('saved', path.join(OUT, name + '.png'));
      continue;
    }
    const box = await evaluate(`(() => { const r = document.getElementById('adminBox').getBoundingClientRect();
      return { x: r.left + scrollX, y: r.top + document.getElementById('adminDialog').scrollTop, w: r.width, h: r.height }; })()`);
    // The dialog scrolls within its overlay: render it at its full height for the shot
    const full = Math.ceil(box.h + 80);
    await call('Emulation.setDeviceMetricsOverride', { width: 1280, height: Math.max(900, full), deviceScaleFactor: 1, mobile: false });
    await sleep(400);
    const r = await evaluate(`(() => { const r = document.getElementById('adminBox').getBoundingClientRect(); return [r.left, r.top, r.width, r.height]; })()`);
    const shot = await call('Page.captureScreenshot', { format: 'png', clip: { x: r[0] - 12, y: Math.max(0, r[1] - 12), width: r[2] + 24, height: r[3] + 24, scale: 1 } });
    fs.writeFileSync(path.join(OUT, name + '.png'), Buffer.from(shot.result.data, 'base64'));
    await call('Emulation.clearDeviceMetricsOverride');
    console.log('saved', path.join(OUT, name + '.png'));
  }
} finally {
  ws.close();
  chrome.kill();
}
