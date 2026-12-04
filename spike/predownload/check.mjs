// Copyright (C) 2026 Mike Dillmann (DivCurl)
// GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries; see LICENSE and LICENSE-EXCEPTION.
//
// Tests of the game data in the browser (client/packs.js, the start page's line, the Game Data
// page, the play page's downloads) in headless Chrome over the DevTools protocol, with every pack
// request counted from the browser's own network events (bytes decoded and bytes on the wire,
// per tab). Node 22 or later (its WebSocket); no packages.
//
//   node check.mjs SCENARIO BASE OUT [--chrome PATH] [--cmd]
//
// SCENARIO: buffer, resume, nostore, refused, all, stale-before, stale-after, nextmap, nextmap-cost.
// BASE: the gateway, e.g. http://127.0.0.1:18145. OUT: a folder for the log and screenshots.
// --chrome: the browser (default Chrome); --cmd: it's a .cmd (the test bed's
// spike/browser-client/tools/testbed/chrome-testbed.cmd, with CS_TESTBED's profile).
// CHECK_GPU=0 leaves Chrome's own GPU choice (default: ANGLE on D3D11, the machine's GPU).
import { spawn, execSync } from 'node:child_process';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';

const [scenario, BASE, OUT] = process.argv.slice(2);
const argv = process.argv.slice(5);
const opt = (k, d) => { const i = argv.indexOf(k); return i >= 0 ? argv[i + 1] : d; };
const CHROME = opt('--chrome', 'C:/Program Files/Google/Chrome/Application/chrome.exe');
const IS_CMD = argv.includes('--cmd');
const START = BASE + '/system/cstrike/';
fs.mkdirSync(OUT, { recursive: true });
const logFile = path.join(OUT, 'log.txt');
fs.writeFileSync(logFile, '');
const t0 = Date.now();
const log = (...a) => {
  const line = `[${((Date.now() - t0) / 1000).toFixed(1)}] ` + a.map(x => (typeof x === 'string' ? x : JSON.stringify(x))).join(' ');
  console.log(line);
  fs.appendFileSync(logFile, line + '\n');
};
// in the level (asked only once the engine draws: its functions abort before its runtime starts)
const INLEVEL = '!!(window.hl && hl.firstFrameMs && Module._Host_EmscriptenClientState() === 2)';
const sleep = (ms) => new Promise(r => setTimeout(r, ms));

// ---------------------------------------------------------------- the browser

let proc, ws, msgId = 0;
const pending = new Map(), handlers = new Set();
async function launch(width = 1920, height = 1080) {
  const profile = fs.mkdtempSync(path.join(os.tmpdir(), 'cs-predl-'));
  const args = ['--headless=new', '--remote-debugging-port=0', `--user-data-dir=${profile}`, `--window-size=${width},${height}`,
    '--mute-audio', '--autoplay-policy=no-user-gesture-required', '--no-first-run'];
  if (process.env.CHECK_GPU !== '0') args.push('--use-angle=d3d11', '--enable-gpu', '--ignore-gpu-blocklist');
  args.push('about:blank');
  proc = IS_CMD ? spawn('cmd.exe', ['/c', CHROME, ...args], { stdio: ['ignore', 'pipe', 'pipe'] })
    : spawn(CHROME, args, { stdio: ['ignore', 'pipe', 'pipe'] });
  const clog = fs.createWriteStream(path.join(OUT, 'chrome.log'));
  proc.stdout.pipe(clog);
  proc.stderr.pipe(clog);
  const active = path.join(profile, 'DevToolsActivePort');
  for (let i = 0; i < 300 && !(fs.existsSync(active) && fs.readFileSync(active, 'utf8').split('\n')[1]); i++) await sleep(100);
  const [port, wsPath] = fs.readFileSync(active, 'utf8').split('\n');
  ws = new WebSocket(`ws://127.0.0.1:${port.trim()}${wsPath.trim()}`);
  await new Promise((res, rej) => { ws.onopen = res; ws.onerror = rej; });
  ws.onmessage = (e) => {
    const m = JSON.parse(e.data);
    if (m.id && pending.has(m.id)) {
      const { res, rej } = pending.get(m.id);
      pending.delete(m.id);
      if (m.error) rej(new Error(m.error.message));
      else res(m.result);
    } else {
      handlers.forEach(h => h(m));
    }
  };
  log('chrome', CHROME, 'port', port.trim());
}
function send(method, params = {}, sessionId) {
  const id = ++msgId;
  ws.send(JSON.stringify({ id, method, params, sessionId }));
  return new Promise((res, rej) => pending.set(id, { res, rej }));
}
function close() {
  try { execSync(`taskkill /T /F /PID ${proc.pid}`, { stdio: 'ignore' }); } catch (e) { /* gone */ }
}

// ---------------------------------------------------------------- pages and their network

const pages = [];   // { sid, targetId, url, net: Map(requestId -> req) }
async function setupPage(sid, targetId, inject) {
  const page = { sid, targetId, net: new Map(), console: [] };
  pages.push(page);
  await send('Network.enable', {}, sid);
  await send('Page.enable', {}, sid);
  await send('Runtime.enable', {}, sid);
  if (inject) await send('Page.addScriptToEvaluateOnNewDocument', { source: inject }, sid);
  return page;
}
const evCount = {};
handlers.add((m) => {
  if (m.method && m.method.startsWith('Network.')) evCount[(m.sessionId || 'browser').slice(0, 6) + ' ' + m.method] = (evCount[(m.sessionId || 'browser').slice(0, 6) + ' ' + m.method] || 0) + 1;
  const page = pages.find(p => p.sid === m.sessionId);
  if (!page) return;
  const p = m.params || {};
  if (m.method === 'Network.requestWillBeSent') {
    page.net.set(p.requestId, { url: p.request.url, range: p.request.headers.Range || p.request.headers.range || '', status: 0, decoded: 0, wire: 0, done: false, failed: '' });
  } else if (m.method === 'Network.responseReceived') {
    const r = page.net.get(p.requestId);
    if (r) { r.status = p.response.status; r.encoding = (p.response.headers['Content-Encoding'] || p.response.headers['content-encoding'] || ''); }
  } else if (m.method === 'Network.dataReceived') {
    const r = page.net.get(p.requestId);
    if (r) { r.decoded += p.dataLength; r.wire += p.encodedDataLength; }
  } else if (m.method === 'Network.loadingFinished') {
    const r = page.net.get(p.requestId);
    if (r) { r.done = true; r.wireTotal = p.encodedDataLength; }
  } else if (m.method === 'Network.loadingFailed') {
    const r = page.net.get(p.requestId);
    if (r) r.failed = p.errorText + (p.canceled ? ' (canceled)' : '');
  } else if (m.method === 'Runtime.exceptionThrown') {
    const d = p.exceptionDetails || {};
    page.console.push('exception: ' + (d.exception ? d.exception.description : d.text));
  } else if (m.method === 'Runtime.consoleAPICalled') {
    page.console.push(p.type + ': ' + (p.args || []).map(a => a.value !== undefined ? a.value : a.description).join(' '));
    if (page.console.length > 2000) page.console.splice(0, 1000);
  }
});
// New tabs (the game's, opened by the start page): attached before they run
// the gateway's first-start dialog (a master password) left for later, as its Not Now does
const NOT_NOW = "try { sessionStorage.setItem('hlSetupLater', '1'); } catch (e) {};";
let inject = NOT_NOW;
handlers.add(async (m) => {
  if (m.method === 'Target.attachedToTarget' && m.params.targetInfo.type === 'page') {
    const sid = m.params.sessionId;
    if (pages.some(p => p.sid === sid)) return;
    const page = await setupPage(sid, m.params.targetInfo.targetId, inject);
    page.url = m.params.targetInfo.url;
    log('new tab', m.params.targetInfo.url);
    await send('Runtime.runIfWaitingForDebugger', {}, sid).catch(() => {});
  }
});
async function firstPage() {
  // auto-attach takes the page open now too, and every tab opened later
  await send('Target.setAutoAttach', { autoAttach: true, waitForDebuggerOnStart: true, flatten: true });
  for (let i = 0; i < 100 && !pages.length; i++) await sleep(50);
  await sleep(200);
  return pages[0];
}
/** The game's tab: a page of another target than this one. */
async function otherTab(page) {
  for (let i = 0; i < 150; i++) {
    const g = pages.find(p => p.targetId !== page.targetId);
    if (g) return g;
    await sleep(100);
  }
  throw new Error('no game tab');
}
async function evaluate(page, expr, o = {}) {
  const r = await send('Runtime.evaluate', { expression: expr, awaitPromise: true, returnByValue: true, userGesture: !!o.gesture }, page.sid);
  if (r.exceptionDetails) throw new Error('eval: ' + (r.exceptionDetails.exception ? r.exceptionDetails.exception.description : r.exceptionDetails.text));
  return r.result.value;
}
async function waitFor(page, expr, seconds, what) {
  const end = Date.now() + seconds * 1000;
  for (;;) {
    let v;
    try { v = await evaluate(page, expr); } catch (e) { v = undefined; }
    if (v) return v;
    if (Date.now() > end) throw new Error('timed out waiting for ' + (what || expr));
    await sleep(250);
  }
}
async function go(page, url) { await send('Page.navigate', { url }, page.sid); await sleep(500); }
async function throttle(page, bytesPerSecond) {
  await send('Network.emulateNetworkConditions', { offline: false, latency: 0, downloadThroughput: bytesPerSecond || -1, uploadThroughput: -1 }, page.sid);
}
async function shot(page, name, width) {
  if (width) await send('Emulation.setDeviceMetricsOverride', { width, height: 900, deviceScaleFactor: 1, mobile: false }, page.sid);
  await sleep(width ? 600 : 100);
  const m = await send('Page.getLayoutMetrics', {}, page.sid);
  const h = Math.ceil(m.cssContentSize ? m.cssContentSize.height : m.contentSize.height);
  const w = width || Math.ceil(m.cssLayoutViewport ? m.cssLayoutViewport.clientWidth : 1920);
  const r = await send('Page.captureScreenshot', { format: 'png', captureBeyondViewport: true, clip: { x: 0, y: 0, width: w, height: h, scale: 1 } }, page.sid);
  fs.writeFileSync(path.join(OUT, name + '.png'), Buffer.from(r.data, 'base64'));
  if (width) await send('Emulation.clearDeviceMetricsOverride', {}, page.sid);
  log('screenshot', name);
}
async function key(page, k) {
  const code = /^\d$/.test(k) ? 'Digit' + k : k;
  await send('Input.dispatchKeyEvent', { type: 'keyDown', key: k, code, text: k.length === 1 ? k : undefined, windowsVirtualKeyCode: k.charCodeAt(0) }, page.sid);
  await sleep(60);
  await send('Input.dispatchKeyEvent', { type: 'keyUp', key: k, code, windowsVirtualKeyCode: k.charCodeAt(0) }, page.sid);
}
/** Pack requests of a page: archive name, range asked, status, decoded and wire bytes. */
function packReqs(page) {
  return [...page.net.values()].filter(r => /\/packs\/[0-9a-f]{16}\/[a-z0-9_]+\.(cstrike|valve)\.pk3/.test(r.url))
    .map(r => ({ file: r.url.replace(/.*\//, ''), range: r.range, status: r.status, encoding: r.encoding || '', decoded: r.decoded, wire: r.wireTotal || r.wire, done: r.done, failed: r.failed }));
}
const index = async () => (await fetch(START + 'packs/index.json')).json();
const sizeOf = (idx, names) => names.reduce((s, n) => s + idx.packs.find(p => p.name === n).size, 0);
const mb = (n) => (n / 1e6).toFixed(2);
function summarize(label, page) {
  const reqs = packReqs(page);
  if (!reqs.length) log(label, 'requests seen:', [...page.net.values()].slice(-5).map(r => r.url), 'pages', pages.map(p => p.sid.slice(0, 6)), 'me', page.sid.slice(0, 6), evCount);
  const dec = reqs.reduce((s, r) => s + r.decoded, 0), wire = reqs.reduce((s, r) => s + r.wire, 0);
  log(label, `${reqs.length} pack requests, ${mb(dec)} MB decoded, ${mb(wire)} MB on the wire`);
  fs.writeFileSync(path.join(OUT, label + '-requests.json'), JSON.stringify(reqs, null, 1));
  return reqs;
}
const lineText = (page) => evaluate(page, "document.getElementById('csData') ? document.getElementById('csData').innerText.replace(/\\s+/g, ' ') : ''");

// ---------------------------------------------------------------- scenarios

/** The start page buffers the minimum, then says Ready. */
async function buffer() {
  const idx = await index();
  const page = await firstPage();
  await throttle(page, 6e6);   // so it's seen buffering
  await go(page, START);
  await waitFor(page, "/Getting the core/.test(document.getElementById('csData').innerText)", 20, 'buffering');
  await waitFor(page, "(() => { const f = document.querySelector('#csData .fill'); return f && parseFloat(f.style.width) >= 35; })()", 60, '35%');
  log('line:', await lineText(page));
  await shot(page, 'start-buffering-1920', 1920);
  await shot(page, 'start-buffering-1280', 1280);
  await waitFor(page, "/ready in this browser/.test(document.getElementById('csData').innerText)", 120, 'ready');
  log('line:', await lineText(page));
  await shot(page, 'start-ready-1920', 1920);
  await shot(page, 'start-ready-1280', 1280);
  const reqs = summarize('start', page);
  const want = sizeOf(idx, ['core', 'shared']);
  const dec = reqs.reduce((s, r) => s + r.decoded, 0);
  log(`minimum ${mb(want)} MB, decoded ${mb(dec)} MB: ${dec === want ? 'PASS' : 'FAIL'}`);
  const held = await evaluate(page, "CsPacks.held().then(h => [...h.byKey.values()].map(m => m.key + ' ' + m.have + '/' + m.size + (m.done ? ' done' : '')))");
  log('store:', held);
  return page;
}

/** Host and Play while the start page buffers: the game's tab goes on from where it stopped. */
async function resume() {
  const idx = await index();
  const page = await firstPage();
  await throttle(page, 4e6);
  await go(page, START);
  await evaluate(page, "localStorage.setItem('cs.matchName', 'Resumer'); document.getElementById('mpName').value = 'Resumer'; true");
  await evaluate(page, "document.getElementById('mpBotFill').value = '0'; true");
  await waitFor(page, "(() => { const f = document.querySelector('#csData .fill'); return f && parseFloat(f.style.width) >= 45; })()", 90, '45%');
  const stored = await evaluate(page, "CsPacks.held().then(h => Object.fromEntries([...h.byKey.values()].map(m => [m.key.replace(/^.*\\//, ''), m.have])))");
  log('start page stored before Host:', stored);
  await evaluate(page, "document.getElementById('mpHost').click(); true", { gesture: true });
  const game = await otherTab(page);
  await sleep(1500);
  log('line after Host:', await lineText(page).catch(() => '(reloaded)'));
  await waitFor(game, '!!(window.hl && hl.firstFrameMs)', 180, 'the game drawing');
  log('game: first frame', await evaluate(game, 'hl.firstFrameMs'), 'ms');
  await waitFor(game, INLEVEL, 120, 'in the level');
  await sleep(3000);
  await shot(game, 'resume-game-in-level');
  const a = summarize('start', page), b = summarize('game', game);
  // per archive: bytes each tab got, and where the game's range began
  const names = ['core', 'shared'];
  let ok = true;
  for (const n of names) {
    for (const g of Object.keys(idx.packs.find(p => p.name === n).parts)) {
      const file = `${n}.${g}.pk3`, size = idx.packs.find(p => p.name === n).parts[g];
      const sa = a.filter(r => r.file === file), sb = b.filter(r => r.file === file);
      const da = sa.reduce((s, r) => s + r.decoded, 0), db = sb.reduce((s, r) => s + r.decoded, 0);
      const ranges = sb.map(r => r.range || '(whole)').join(' ');
      const pass = da + db === size;
      ok = ok && pass;
      log(`${file}: size ${size}, start page ${da} (${sa.map(r => r.status + (r.failed ? ' ' + r.failed : '')).join(',')}), game tab ${db} ${ranges}: ${pass ? 'nothing fetched twice' : 'FETCHED TWICE: ' + (da + db - size)}`);
    }
  }
  const report = await evaluate(game, "JSON.stringify(window.hl ? { packs: hl.mounted.size } : {})");
  log('game', report, 'resume', ok ? 'PASS' : 'FAIL');
  await evaluate(game, "document.getElementById('btnLeave').click(); true").catch(() => {});
  await sleep(2000);
}

/** Never a gate: no IndexedDB at all, or every write refused; a game still starts. */
async function noStore(kind) {
  inject = NOT_NOW + (kind === 'nostore'
    ? "Object.defineProperty(window, 'indexedDB', { get() { return undefined; } });"
    : "(() => { const put = IDBObjectStore.prototype.put; IDBObjectStore.prototype.put = function (v, k) { if (String(k).startsWith('probe/')) return put.call(this, v, k); throw new DOMException('The quota has been exceeded.', 'QuotaExceededError'); }; })();");
  const page = await firstPage();
  await go(page, START);
  await evaluate(page, "localStorage.setItem('cs.matchName', 'NoStore'); document.getElementById('mpName').value = 'NoStore'; document.getElementById('mpBotFill').value = '0'; true");
  await waitFor(page, "/isn't kept|ready in this browser|Getting/.test(document.getElementById('csData').innerText)", 30, 'the line');
  await waitFor(page, "/isn't kept/.test(document.getElementById('csData').innerText)", 60, 'not kept');
  log('line:', await lineText(page));
  await shot(page, kind + '-start-1920', 1920);
  await shot(page, kind + '-start-1280', 1280);
  await evaluate(page, "document.getElementById('mpHost').click(); true", { gesture: true });
  const game = await otherTab(page);
  try {
    await waitFor(game, INLEVEL, Number(process.env.LEVEL_WAIT || 180), 'in the level');
  } catch (e) {
    log('game tab errors:', await evaluate(game, 'JSON.stringify({ errors: report.errors, url: location.href, phase: load.phase })').catch(x => x.message));
    log('game tab log:', await evaluate(game, 'hl.log.slice(-15)').catch(x => x.message));
    throw e;
  }
  log(kind, 'game in the level: PASS; store errors', await evaluate(game, 'JSON.stringify({ state: CsPacks.store.state, packs: hl.mounted.size })'));
  await sleep(2000);
  await shot(game, kind + '-game');
  summarize(kind + '-start', page);
  summarize(kind + '-game', game);
  await evaluate(game, "document.getElementById('btnLeave').click(); true").catch(() => {});
  await sleep(2000);
}

/** The Game Data page: idle with the core, Download All with progress, everything here. */
async function all() {
  const idx = await index();
  const page = await firstPage();
  await go(page, START);
  await waitFor(page, "/ready in this browser/.test(document.getElementById('csData').innerText)", 120, 'core ready');
  await go(page, START + 'data');
  await waitFor(page, "/The core, no maps yet/.test(document.body.innerText)", 30, 'data page idle');
  await shot(page, 'data-idle-1920', 1920);
  await shot(page, 'data-idle-1280', 1280);
  const before = packReqs(page).length;
  await throttle(page, 8e6);
  await evaluate(page, "document.getElementById('dpAll').click(); true", { gesture: true });
  await waitFor(page, "(() => { const p = document.querySelector('#dpHeld .pct'); return p && parseInt(p.textContent) >= 20; })()", 120, '20%');
  await shot(page, 'data-downloading-1920', 1920);
  await shot(page, 'data-downloading-1280', 1280);
  // pause and resume: nothing fetched twice
  await evaluate(page, "document.querySelector('#dpHeld button[data-act=Pause]').click(); true");
  await sleep(1500);
  await shot(page, 'data-paused-1920', 1920);
  await evaluate(page, "document.querySelector('#dpHeld button[data-act=Resume]').click(); true");
  await throttle(page, 0);
  await waitFor(page, "/Everything: the core/.test(document.body.innerText)", 300, 'everything here');
  await shot(page, 'data-all-here-1920', 1920);
  const reqs = summarize('data', page).slice(0);
  const want = sizeOf(idx, idx.packs.map(p => p.name).filter(n => !idx.idle.includes(n) && !(idx.demand || []).includes(n) && n !== 'core' && n !== 'shared'));
  const dec = reqs.slice(before).reduce((s, r) => s + r.decoded, 0) - reqs.slice(0, before).reduce((s, r) => s, 0);
  const all2 = reqs.filter(r => !/^(core|shared)\./.test(r.file)).reduce((s, r) => s + r.decoded, 0);
  log(`Download All: the maps' packs ${mb(want)} MB, decoded ${mb(all2)} MB (pause and resume included): ${all2 === want ? 'PASS' : 'FAIL'}`);
  log('requests with a range:', reqs.filter(r => r.range).map(r => r.file + ' ' + r.range + ' ' + r.status));
  log('start line now:', await (async () => { await go(page, START); await sleep(3000); return lineText(page); })());
  await shot(page, 'start-ready-all-1920', 1920);
}

/** A data change on the gateway: the Game Data page shows what's stale; Update fetches only those. */
async function staleBefore() {
  // the browser profile is kept for stale-after: a fixed folder
  const page = await firstPage();
  await go(page, START);
  await waitFor(page, "/ready in this browser/.test(document.getElementById('csData').innerText)", 120, 'core ready');
  await go(page, START + 'data');
  await waitFor(page, "!!document.getElementById('dpAll')", 30, 'data page');
  for (const m of ['de_dust2', 'de_inferno', 'cs_office', 'de_nuke']) {
    await evaluate(page, `document.querySelector('button[data-row=map][data-arg=${m}]').click(); true`);
    await waitFor(page, `!document.querySelector('#dpHeld .pct')`, 120, m);
    await sleep(500);
  }
  await shot(page, 'stale-before-1920', 1920);
  return page;
}

async function main() {
  await launch(1920, 1080);
  try {
    if (scenario === 'buffer') await buffer();
    else if (scenario === 'resume') await resume();
    else if (scenario === 'nostore' || scenario === 'refused') await noStore(scenario);
    else if (scenario === 'all') await all();
    else if (scenario === 'stale') await stale();
    else if (scenario === 'direct') await direct();
    else if (scenario === 'botcard') await botcard();
    else if (scenario === 'nextmap') await nextmap(false);
    else if (scenario === 'nextmap-cost') await nextmap(true);
    else throw new Error('no such scenario: ' + scenario);
    log('done');
  } catch (e) {
    log('ERROR', e.stack || e.message);
    for (const p of pages) {
      try { await shot(p, 'error-' + pages.indexOf(p)); } catch (x) { /* gone */ }
      fs.writeFileSync(path.join(OUT, `console-${pages.indexOf(p)}.txt`), p.console.join('\n'));
    }
    process.exitCode = 1;
  } finally {
    for (const p of pages) fs.writeFileSync(path.join(OUT, `console-${pages.indexOf(p)}.txt`), p.console.join('\n'));
    close();
  }
}

/** Stale: hold some maps, change two packs' files on the gateway, then the page and Update. */
async function stale() {
  const page = await staleBefore();
  const idx1 = await index();
  // the gateway's data changes: a file in core and de_inferno's map touched (new times: new archives)
  const C = process.env.CONTAINER || 'cstrike-test-data';
  execSync(`docker exec ${C} sh -c "touch -d '2026-11-30 12:00' /usr/local/bin/ignition/user-lib/cstrike/cstrike/maps/de_inferno.bsp /usr/local/bin/ignition/user-lib/cstrike/cstrike/delta.lst"`);
  log('touched de_inferno.bsp and delta.lst on the gateway; waiting for new packs');
  let idx2;
  for (let i = 0; i < 120; i++) {
    await sleep(2000);
    try { idx2 = await index(); } catch (e) { continue; }
    if (idx2.fingerprint !== idx1.fingerprint) break;
  }
  const changed = [];
  for (const p of idx2.packs) {
    const old = idx1.packs.find(x => x.name === p.name);
    for (const g of Object.keys(p.sha || {})) if (!old || old.sha[g] !== p.sha[g]) changed.push(p.name + '.' + g);
  }
  log('new data', idx2.fingerprint, 'archives changed:', changed);
  await go(page, START + 'data');
  await waitFor(page, "/Out of date/.test(document.body.innerText)", 30, 'stale shown');
  await shot(page, 'data-stale-1920', 1920);
  await shot(page, 'data-stale-1280', 1280);
  const before = packReqs(page).length;
  await evaluate(page, "document.getElementById('dpUpdate').click(); true");
  await waitFor(page, "!/Out of date/.test(document.body.innerText) && !document.querySelector('#dpHeld .pct')", 120, 'updated');
  await shot(page, 'data-updated-1920', 1920);
  const reqs = packReqs(page).slice(before);
  log('Update fetched:', reqs.map(r => `${r.file} ${r.decoded}`));
  const stale = await evaluate(page, 'CsPacks.held().then(h => h.stale.length)');
  log('stale records left:', stale, reqs.every(r => changed.includes(r.file.replace(/\.pk3$/, ''))) && stale === 0 ? 'PASS: only the changed archives' : 'FAIL');
}

/** The next map in the rotation fetched during a match; cost: frames measured with and without it. */
async function nextmap(cost) {
  const page = await firstPage();
  await go(page, START);
  await evaluate(page, "localStorage.setItem('cs.matchName', 'Rotator'); true");
  await waitFor(page, "/ready in this browser/.test(document.getElementById('csData').innerText)", 180, 'core ready');
  const mode = process.env.NEXTMAP || 'now';
  const minutes = process.env.TIMELIMIT || '3';
  const id = await evaluate(page, `fetch('/system/cstrike/mp/create', { method: 'POST', body: new URLSearchParams({ map: 'de_dust2', rotation: 'cs_havana', maxPlayers: '8', bots: '6',
    botDifficulty: '1', timeLimit: '${minutes}', roundTime: '1', freezeTime: '3', name: 'Rotator' }) }).then(r => r.json()).then(j => j.id)`);
  log('match', id, 'nextmap=' + mode);
  await go(page, START + 'play?match=' + id + '&named=1&nextmap=' + mode);
  await waitFor(page, INLEVEL, 240, 'in the level');
  await sleep(3000);
  await send('Runtime.evaluate', { expression: "document.getElementById('canvas').focus()" }, page.sid);
  await key(page, '2');
  await sleep(1000);
  await key(page, '5');
  await sleep(4000);
  await shot(page, 'nextmap-in-level');
  if (cost) {
    const meter = fs.readFileSync(process.env.MEASURE || new URL('../browser-client/tools/testbed/measure.js', import.meta.url), 'utf8');
    await evaluate(page, meter + '; true');
    // 60 s of frames from here: the next map's fetch (nextmap=now) runs in it, or not (nextmap=0)
    await evaluate(page, '__tbMeasure.start(); true');
    const samples = [];
    for (let i = 0; i < 12; i++) {
      await sleep(5000);
      samples.push(await evaluate(page, 'JSON.stringify({ t: Math.round(performance.now() / 1000), fetched: hl.nextMap.fetched, phase: hl.nextMap.phase, fps: Math.round(hl.fps), long: Math.round(hl.longFrameMs || 0) })'));
    }
    const r = await evaluate(page, 'JSON.stringify(__tbMeasure.stop())');
    log('frames (60 s):', r);
    log('gpu:', await evaluate(page, 'report.gpu'));
    log('samples:', samples);
    fs.writeFileSync(path.join(OUT, 'measure.json'), r);
  } else {
    await waitFor(page, 'hl.nextMap.done.length && hl.nextMap.done.length === hl.nextMap.packs.length', 300, 'the next map fetched');
    log('next map fetched:', await evaluate(page, 'JSON.stringify(hl.nextMap)'));
    const held = await evaluate(page, "CsPacks.held().then(h => [...h.byKey.values()].filter(m => m.done).map(m => m.name + '.' + m.game))");
    log('store holds:', held);
    // the map change at the time limit: the next map from this browser's data
    // the data gate at the map change: the next map's packs already mounted, so only a rescan
    const before = packReqs(page).length;
    await waitFor(page, "hl.waits.some(w => w.map === 'cs_havana')", Number(minutes) * 60 + 180, 'the map change');
    await sleep(8000);
    log('requests at the change:', packReqs(page).slice(before).map(r => r.file));
    log('waits:', await evaluate(page, 'JSON.stringify(hl.waits)'));
    await shot(page, 'nextmap-after-change');
  }
  const reqs = summarize('play', page);
  log('next-map requests:', reqs.filter(r => /havana|chateau|halflife/.test(r.file)).map(r => `${r.file} ${r.decoded}`));
  await evaluate(page, "document.getElementById('btnLeave').click(); true").catch(() => {});
  await sleep(1500);
  await fetch(START + 'mp/end', { method: 'POST' }).catch(() => {});
}

/** The host card's bot fill under Max Players: 12 places and "to 16" gives 12, and the hint says so. */
async function botcard() {
  const page = await firstPage();
  await go(page, START);
  await evaluate(page, "localStorage.setItem('cs.host.bots', '16'); true");
  await go(page, START);
  await sleep(1500);
  for (const max of ['12', '32', '4']) {
    const r = await evaluate(page, `(() => { const m = document.getElementById('mpMax'); m.value = '${max}'; m.dispatchEvent(new Event('change'));
      const f = document.getElementById('mpBotFill'); return { max: m.value, fill: f.value, options: [...f.options].map(o => o.value).join(' '), hint: document.getElementById('mpBotHint').textContent }; })()`);
    log('max players', max, r);
    if (max === '12') await shot(page, 'botcard-1920', 1920);
  }
}

/** Debugging: the play page in this tab, with the store blocked (NOSTORE=1) or not. */
async function direct() {
  if (process.env.NOSTORE) inject = NOT_NOW + "Object.defineProperty(window, 'indexedDB', { get() { return undefined; } });";
  const page = await firstPage();
  await go(page, START);
  const id = await evaluate(page, "fetch('/system/cstrike/mp/create', { method: 'POST', body: new URLSearchParams({ map: 'de_dust2', maxPlayers: '8', bots: '0', name: 'Direct' }) }).then(r => r.json()).then(j => j.id)");
  await evaluate(page, "localStorage.setItem('cs.matchName', 'Direct'); true");
  await go(page, START + 'play?match=' + id + '&named=1');
  await sleep(40000);
  log('error:', await evaluate(page, 'typeof net !== "undefined" ? net.error : "?"').catch(e => e.message));
  log('hl.log:', await evaluate(page, 'hl.log.slice(-25).join("\n")').catch(e => e.message));
  log('state:', await evaluate(page, 'Module._Host_EmscriptenClientState ? Module._Host_EmscriptenClientState() : -1').catch(e => e.message));
  await shot(page, 'direct');
}

main();
