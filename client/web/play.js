// Copyright (C) 2026 Mike Dillmann (DivCurl)
// GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries; see LICENSE and LICENSE-EXCEPTION.
//
// The play page: fetches the engine, its modules and the game data packs from the gateway (with
// progress and a heartbeat), keeps the packs in this browser (IndexedDB), joins a match on the
// gateway, gets the next map in the match's rotation while it plays, keeps the player's settings
// (on the gateway when signed in, else in this browser) and tells the gateway who is playing what.
// The packs and the browser's store are packs.js's (shared with the start page and the Game Data
// page): a pack the start page began downloading goes on from where it stopped.
//
// Query string: match=ID (the match to join), named=1 (the start page asked the name),
// res=native|half.
'use strict';

const BASE = '/system/cstrike/';

// The tab keeps the page's own title ("Ignition Counter-Strike"): the engine sets its window title, which
// Emscripten writes to document.title
{
  const title = document.title;
  Object.defineProperty(document, 'title', { configurable: true, get: () => title, set: () => {} });
}
const q = new URLSearchParams(location.search);
// This browser's storage (a browser can block it: the page still runs, without its settings)
const ls = (k) => { try { return localStorage.getItem(k); } catch (e) { return null; } };
const lsSet = (k, v) => { try { localStorage.setItem(k, v); } catch (e) { /* this visit only */ } };
// The signed-in player's name (the start page's); "" anonymous
const playerName = (ls('cs.name') || '').replace(/[^A-Za-z0-9 _.-]/g, '').slice(0, 15).trim();
// This page's id (game=): the gateway binds the settings it keeps to it, the player signed in when
// it opened. A page opened without one gets one (kept in the address, so a reload is the same page)
const GAME = /^[a-f0-9]{32}$/.test(q.get('game') || '') ? q.get('game')
  : [...crypto.getRandomValues(new Uint8Array(16))].map(b => b.toString(16).padStart(2, '0')).join('');
if (q.get('game') !== GAME) {
  q.set('game', GAME);
  history.replaceState(null, '', location.pathname + '?' + q.toString());
}
const anonymous = !playerName;
const $ = (id) => document.getElementById(id);
const hl = window.hl = {
  t0: performance.now(), frames: 0, firstFrameMs: 0, map: '', dataBytes: 0,
  mounted: new Set(),   // packs in the engine's file system
  scanned: new Set(),   // ... that the engine has seen (mounted before its start or a rescan)
  waits: [],            // maps the game waited for: { map, ms, mb }
  sync: { restored: 0, up: 0, deleted: 0, errors: 0 }, log: [],
};

// ------------------------------------------------------------------ page status and heartbeat

// The downloads' numbers, shared with packs.js (it counts the packs' bytes, this page the client's)
const net = Object.assign(CsPacks.net, { error: '' });
// Tells the browser's other pages (the start page, the Game Data page) a game runs here: they stop
// their downloads, so this one gets the bandwidth, and go on when it ends
CsPacks.announcePlaying();
try { localStorage.removeItem('cs.packs.noBuffer'); } catch (e) { /* not kept anyway */ }
// What the page does that can hold up a frame, counted for the stall diagnostics (client/web/csdiag.js)
const act = { mounts: 0, rescans: 0, storeWrites: 0, storeWriting: 0, syncs: 0, syncing: 0, waiting: 0, prints: 0, lastPrint: '' };
const diagOn = ls('cs.diag') === 'on';
const START_LIBS = {   // engine side modules: file -> names the engine opens them by
  'filesystem_stdio.wasm': ['/filesystem_stdio.so'],
  'libref_gles3compat.wasm': ['/libref_gles3compat.so'],
  // the game's own code (cs16-client): its client and its menu (with the team and buy menus).
  // Its server code (cs_emscripten_wasm32) isn't fetched: the server is the match's, on the gateway
  'menu_emscripten_wasm32.wasm': ['/libmenu.so', '/rodir/cstrike/cl_dlls/menu_emscripten_wasm32.so'],
  'client_emscripten_wasm32.wasm': ['/rodir/cstrike/cl_dlls/client_emscripten_wasm32.so'],
};
const ENGINE_WASM = 'xash.wasm';
const load = { phase: 'starting', total: 0, done: 0, client: 0, title: 'Loading Counter-Strike', steps: [
  { text: 'Engine and game code', state: 'now' },
  { text: 'Game data: core pack', state: 'next' },
  { text: 'Map', state: 'next' },
  { text: 'Join the match', state: 'next' },
] };

// The maps' names as players know them (the map names alone are cryptic)
const MAP_NAMES = {
  de_airstrip: 'Airstrip', de_aztec: 'Aztec', de_cbble: 'Cobblestone', de_chateau: 'Chateau', de_dust: 'Dust', de_dust2: 'Dust II',
  de_inferno: 'Inferno', de_nuke: 'Nuke', de_piranesi: 'Piranesi', de_prodigy: 'Prodigy', de_storm: 'Storm', de_survivor: 'Survivor',
  de_torn: 'Torn', de_train: 'Train', de_vertigo: 'Vertigo', cs_747: '747', cs_assault: 'Assault', cs_backalley: 'Back Alley',
  cs_estate: 'Estate', cs_havana: 'Havana', cs_italy: 'Italy', cs_militia: 'Militia', cs_office: 'Office', cs_siege: 'Siege',
  as_oilrig: 'Oilrig',
};
/** "de_dust2 (Dust II)" */
function mapName(map) {
  return Object.prototype.hasOwnProperty.call(MAP_NAMES, map) ? `${map} (${MAP_NAMES[map]})` : map;
}

function mb(n) { return (n / 1e6).toFixed(n >= 1e8 ? 0 : 1); }
function esc(s) { return String(s).replace(/[&<>"]/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;' })[c]); }

function beatClass() {
  if (net.active === 0) return 'idle';
  return performance.now() - net.last > 5000 ? 'stalled' : 'live';
}

/** Sets an element's HTML only when it changed (a rewrite drops its tooltips and hover). */
function setHtml(el, html) {
  if (el.__html !== html) { el.innerHTML = html; el.__html = html; }
}

function render() {
  const now = performance.now();   // (net.rate: packs.js's, sampled each second)
  const beat = beatClass();
  const quiet = net.last ? ((now - net.last) / 1000).toFixed(1) : '-';
  const st = $('status');
  if (load.phase === 'ended') {
    // what ended it: a quit is closed; anything else is trouble (Connection lost, Graphics reset...)
    const what = load.endedTitle || 'Game closed';
    setHtml(st, what === 'Game closed' ? '<span>Game closed</span>' : `<span class="warn">${esc(what)}</span><span class="beat stalled"></span>`);
    return;
  }
  if (load.phase === 'name') return;   // the Join card waits for the player's name
  if (load.phase !== 'playing') {
    const pct = loadPct();
    const left = net.rate > 0 ? Math.ceil((load.total - load.done) / net.rate) : 0;
    const stalled = beat === 'stalled';
    setHtml(st, (stalled ? `<span class="warn">Loading &middot; no data for ${quiet} s</span>` : `<span>Loading &middot; ${pct}%</span>`)
      + `<span class="beat ${beat}"></span>`);
    const steps = load.steps.map(s => `<div class="${s.state}">${s.state === 'done' ? '&#10003;' : s.state === 'now' ? '&#9656;' : s.state === 'fail' ? '!' : '&middot;'} ${esc(s.text)}</div>`).join('');
    const heart = load.phase === 'error'
      ? `<span class="warn">${esc(net.error)}</span>`
      : stalled
        ? `<span class="warn">No data from the gateway for ${quiet} s. Still trying${net.retries ? ` (retry ${net.retries})` : ''}.</span>`
        : `<span>${net.active ? `Receiving data &middot; last block ${quiet} s ago` : 'Starting the game'} &middot; ${((now - hl.t0) / 1000).toFixed(0)} s elapsed</span>`;
    setHtml($('overlay'), `<div class="load"><div class="load-title">${esc(load.title)}</div>
      <div class="pct-row"><span class="pct">${pct}%</span><span class="amount">${mb(load.done)} of ${mb(load.total)} MB
      ${net.rate > 1000 ? `&middot; ${mb(net.rate)} MB/s` : ''}${left > 0 && left < 3600 && !stalled ? ` &middot; about ${left} s left` : ''}${load.resumed
        ? ` &middot; resumed: ${mb(load.resumed)} MB was already here` : ''}</span></div>
      <div class="track"><div class="fill" style="width:${pct}%"></div></div><div class="steps">${steps}</div>
      <div class="heart"><span class="beat ${stalled || load.phase === 'error' ? 'stalled' : beat}"></span>${heart}</div>
      ${load.phase === 'error' ? '<div class="ended-row"><a class="bar-link" href="" onclick="location.reload();return false">[Reload]</a>'
        + '<a class="bar-link" href="/system/cstrike/">[Back to the start page]</a></div>' : `<div class="tip">${CTRL_TIP}</div>`}</div>
      ${keepsFiles ? '<div class="note">Your keys and settings come from the gateway before the game starts.</div>' : ''}`);
    return;
  }
  // Playing: one status line in the bar; a card over the game only while it waits for data
  if (wait) {
    const total = wait.bytes, done = Math.min(total, waitDone());
    const pct = total ? Math.floor(done * 100 / total) : 100;
    const stalled = beat === 'stalled';
    setHtml($('overlay'), `<div class="load small"><div class="load-title">Loading ${esc(mapName(wait.map))}</div>
      <div class="pct-row"><span class="pct">${pct}%</span><span class="amount">${mb(done)} of ${mb(total)} MB
      ${net.rate > 1000 ? `&middot; ${mb(net.rate)} MB/s` : ''}</span></div>
      <div class="track"><div class="fill" style="width:${pct}%"></div></div>
      <div class="heart"><span class="beat ${stalled || wait.error ? 'stalled' : beat}"></span>${wait.error
        ? `<span class="warn">${esc(wait.error)}</span>` : stalled
        ? `<span class="warn">No data from the gateway for ${quiet} s. Still trying${net.retries ? ` (retry ${net.retries})` : ''}.</span>`
        : `<span>The game goes on when this map's data is in &middot; ${((now - wait.t0) / 1000).toFixed(0)} s</span>`}</div></div>`);
  } else if ($('overlay').firstChild && !match.rejoin) {
    setHtml($('overlay'), '');
  }
  const fps = hl.fps ? `${Math.round(hl.fps)} fps` : '';
  const saved = hl.syncError ? `<span class="sep">|</span><span class="warn" title="${esc(hl.syncError)}">Settings not on the gateway</span>` : '';
  setHtml(st, `<span class="minor">${esc(hl.renderer || 'OpenGL')} &middot; ${hl.width}x${hl.height}${fps ? ' &middot; ' + fps : ''}</span><span class="sep minor">|</span>`
    // in a match, Ping matters more than the data: the data goes first on a narrow window
    + `<span class="${beat === 'stalled' ? 'warn' : matchId ? 'minor' : ''}">Data ${mb(hl.dataBytes)} / ${mb(packTotal())} MB</span><span class="beat ${beat}${matchId && beat !== 'stalled' ? ' minor' : ''}"></span>${saved}`
    + (diagOn && Module.csdiag ? `<span class="sep">|</span><span title="Freezes of 250 ms or more; F8 marks a moment for the gateway's metrics log">Stalls ${Module.csdiag.stalls.count} &middot; F8: mark${Module.csdiag.marks.length ? ' (' + Module.csdiag.marks.length + ')' : ''}</span>` : '')
    + (hl.shared ? `<span class="sep">|</span><span class="warn" title="Another browser is playing as ${esc(playerName)} right now: your settings may overwrite each other">Also playing elsewhere</span>` : '')
    + (matchId && match.rtt && !match.reconnecting ? `<span class="sep minor">|</span><span title="The round trip to the gateway${LAG ? ' (with lag=' + esc(q.get('lag')) + ')' : ''}">Ping ${Math.round(match.rtt)} ms</span>` : '')
    + (match.reconnecting ? `<span class="sep">|</span><span class="warn">Reconnecting to the match...</span>` : ''));
  const who = matchName || playerName;
  setHtml($('where'), (who ? ` &middot; ${esc(who)}` : '') + (hl.map ? ` &middot; Map: ${esc(mapName(hl.map))}` : ''));
  $('where').title = $('where').textContent.replace(/^ · /, '');
}
setInterval(render, 250);
function loadPct() { return load.total ? Math.min(100, Math.floor(load.done * 100 / load.total)) : 0; }
// Ctrl is Duck: in a window, Ctrl held while pressing W is Ctrl+W, which closes the tab
const CTRL_TIP = "Ctrl is Duck: [Fullscreen] keeps Ctrl+W and the browser's other shortcuts in the game.";

// ------------------------------------------------------------------ downloads

/**
 * Fetches a URL with progress; retries with backoff and aborts a transfer that goes quiet. While
 * hold() is true the transfer stops reading (TCP slows the sender), so a map the game waits for
 * gets the bandwidth.
 */
async function fetchBytes(url, expected, onProgress, hold, info) {
  const t0 = performance.now();
  for (let attempt = 0; ; attempt++) {
    const ctl = new AbortController();
    let quietTimer;
    const arm = () => { clearTimeout(quietTimer); quietTimer = setTimeout(() => ctl.abort(), 20000); };
    net.active++;
    try {
      arm();
      const r = await fetch(url, { signal: ctl.signal });
      if (info) { info.firstByteMs = Math.round(performance.now() - t0); info.retries = attempt; }
      if (!r.ok) {
        const err = new Error(url + ': HTTP ' + r.status);
        err.status = r.status;
        err.fatal = r.status === 401 || r.status === 404;   // the password or the data changed: no retry helps
        throw err;
      }
      // a compressed response's Content-Length counts the compressed bytes: check plain ones only
      const len = r.headers.get('Content-Encoding') ? 0 : Number(r.headers.get('Content-Length')) || expected || 0;
      const reader = r.body.getReader();
      const parts = [];
      let got = 0;
      for (;;) {
        if (hold && hold()) {
          clearTimeout(quietTimer);
          while (hold()) await new Promise(res => setTimeout(res, 200));
          arm();
        }
        const { done, value } = await reader.read();
        if (done) break;
        arm();
        parts.push(value);
        got += value.length;
        net.bytes += value.length;
        net.last = performance.now();
        if (onProgress) onProgress(value.length);
      }
      if (len && got !== len) throw new Error(url + ': got ' + got + ' of ' + len + ' bytes');
      const out = new Uint8Array(got);
      let p = 0;
      for (const part of parts) { out.set(part, p); p += part.length; }
      net.retries = 0;
      return out;
    } catch (e) {
      if (e.fatal || attempt >= 30) throw e;
      net.retries = attempt + 1;
      if (onProgress) onProgress(0, true);   // the caller rewinds its count for this file
      await new Promise(res => setTimeout(res, Math.min(15000, 1000 * 2 ** Math.min(attempt, 4))));
    } finally {
      clearTimeout(quietTimer);
      net.active--;
    }
  }
}

let index;            // the gateway's pack index (packs/FINGERPRINT/index.json; packs.js loads it)
// Models: HD (the start page's Player bar, kept in this browser; HD unless it chose Original): the
// gateway's optional hd pack, the HD models from cstrike_hd/. Mounted before the engine starts or
// not at all, never during a game: a model loaded before it came would stay original. A gateway
// without cstrike_hd has no hd pack: the original models, then
const wantHd = (q.get('models') || ls('cs.models') || 'hd') === 'hd';
let hdInfo = null;    // the hd pack's entry in the index, when this page plays with it
function packTotal() {
  return index ? index.packs.filter(p => !idle(p.name)).reduce((s, p) => s + p.size, 0) + (hdInfo ? hdInfo.size : 0) : 0;
}
function packInfo(name) { return index.packs.find(p => p.name === name) || (hdInfo && name === hdInfo.name ? hdInfo : undefined); }

/**
 * A pack's archives, one per game folder ({ cstrike: bytes, valve: bytes }; the gateway's
 * NAME.GAME.pk3): from this browser's store, else from the gateway (kept as they arrive). An archive
 * another page of this browser began goes on from where it stopped. o.hold, o.maxRate, o.priority,
 * o.idleWrites: packs.js's getPart.
 */
async function getPack(name, onProgress, o = {}) {
  const out = {};
  let done = 0;   // bytes of this pack's finished archives
  for (const a of CsPacks.parts(name)) {
    const part = name + '.' + a.game;
    const t0 = performance.now();
    act.storeWriting++;
    let r;
    try {
      r = await CsPacks.getPart(a, Object.assign({ keep: true, owner: 'play',
        onProgress: (got) => { if (onProgress) onProgress(done + got); },
        // held while the game waits for a map that doesn't need this pack
        hold: () => !!wait && !wait.need.includes(name) }, o));
    } finally {
      act.storeWriting--;
    }
    const ms = performance.now() - t0;
    report.packs.push(r.from === 'browser'
      ? { name: part, mb: +(a.size / 1e6).toFixed(2), from: 'browser', ms: Math.round(ms) }
      : { name: part, mb: +(a.size / 1e6).toFixed(2), from: r.from, resumedMB: +(r.resumed / 1e6).toFixed(2), ms: Math.round(ms),
        mbps: +((a.size - r.resumed) * 8 / 1e6 / (ms / 1000)).toFixed(1), retries: r.retries || 0 });
    if (r.from !== 'browser') {
      if (r.stored) act.storeWrites++;
      else report.storeErrors++;   // storage full or refused: played anyway
    }
    if (r.from === 'resumed') load.resumed = (load.resumed || 0) + r.resumed;
    out[a.game] = r.bytes;
    done += a.size;
  }
  return out;
}

/**
 * Files the engine needs loose before it mounts archives: it recognizes a game folder by its
 * liblist.gam (gameinfo.txt) on disk. Extracted from that folder's archive of the core pack
 * (deflate, DecompressionStream).
 */
const LOOSE = ['liblist.gam', 'gameinfo.txt'];
async function extractLoose(bytes, game) {
  const dv = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
  let eocd = bytes.length - 22;
  while (eocd >= 0 && dv.getUint32(eocd, true) !== 0x06054b50) eocd--;
  if (eocd < 0) return;
  const count = dv.getUint16(eocd + 10, true);
  let p = dv.getUint32(eocd + 16, true);
  const dec = new TextDecoder();
  for (let i = 0; i < count; i++) {
    const method = dv.getUint16(p + 10, true), csize = dv.getUint32(p + 20, true);
    const nameLen = dv.getUint16(p + 28, true), extraLen = dv.getUint16(p + 30, true);
    const commentLen = dv.getUint16(p + 32, true), local = dv.getUint32(p + 42, true);
    const name = dec.decode(bytes.subarray(p + 46, p + 46 + nameLen));
    p += 46 + nameLen + extraLen + commentLen;
    if (!LOOSE.includes(name.toLowerCase())) continue;
    const start = local + 30 + dv.getUint16(local + 26, true) + dv.getUint16(local + 28, true);
    let data = bytes.subarray(start, start + csize);
    if (method === 8) {
      const stream = new Blob([data]).stream().pipeThrough(new DecompressionStream('deflate-raw'));
      data = new Uint8Array(await new Response(stream).arrayBuffer());
    }
    put('/rodir/' + game + '/' + name.toLowerCase(), data);   // (the packs' layout: see PackBuilder)
  }
}

/**
 * A pack's archives into their game folders (/rodir/cstrike/pak_NAME.pk3, /rodir/valve/...). The HD
 * models go to cstrike_hd/ under the engine's base dir (/rwdir), where it looks for that folder
 * with fs_mount_hd on (over cstrike/ and its packs); the settings sync covers only /rwdir/cstrike/,
 * so it's never uploaded.
 */
function mountPack(name, parts) {
  act.mounts++;
  for (const game of Object.keys(parts)) put((game === 'cstrike_hd' ? '/rwdir/' : '/rodir/') + game + '/pak_' + name + '.pk3', parts[game]);
  hl.mounted.add(name);
  hl.dataBytes += packInfo(name).size;
}

// One fetch per pack, whoever asks first (the start, a waiting map or the next map's fetch)
const inflight = new Map();   // pack name -> promise (fetched and mounted)
const got = new Map();        // pack name -> bytes held so far
function ensurePack(name, o) {
  if (hl.mounted.has(name)) return Promise.resolve();
  if (!inflight.has(name)) {
    got.set(name, 0);
    inflight.set(name, getPack(name, (n) => got.set(name, n), o)
      .then(bytes => mountPack(name, bytes))
      .finally(() => { inflight.delete(name); got.delete(name); }));
  }
  return inflight.get(name);
}
/** Bytes of these packs held or received so far. */
function packsDone(names) {
  return names.reduce((s, n) => s + (hl.mounted.has(n) ? packInfo(n).size : got.get(n) || 0), 0);
}

/** obj[key] when obj has it as its own property (index keys are map names: "constructor" is a name). */
function prop(obj, key) { return obj && Object.prototype.hasOwnProperty.call(obj, key) ? obj[key] : undefined; }

/**
 * Packs nothing downloads whole (the index's idle list: Half-Life's music and menu backgrounds,
 * which this game never uses; and its demand list: the rest pack, read a file at a time).
 */
function idle(name) { return CsPacks.idle(name); }

/**
 * The packs a map needs before it starts, in download order (the gateway's index: from the files
 * the engine opened on each map). A map the index lists without them (not in the manifest) needs
 * every pack but the idle ones; an unknown map, none (the engine reports it missing).
 */
function needsFor(map) { return index ? CsPacks.needsFor(map) : null; }

/**
 * The rest pack (files none of the maps opened in the analysis: 77 MB) isn't downloaded: it's
 * mounted as an archive the engine reads a file at a time, each file fetched from the gateway as
 * the engine asks for it (packs.js lazyPart). Its directory is fetched first, so the engine's
 * start needs nothing more.
 */
const lazy = [];
async function mountOnDemand() {
  for (const name of index.demand || []) {
    for (const a of CsPacks.parts(name)) {
      const lz = CsPacks.lazyPart(a);
      try {
        await lz.warm();
      } catch (e) {
        console.warn('pack ' + name + ' not mounted: ' + e.message);
        continue;
      }
      const dir = '/rodir/' + a.game, file = 'pak_' + name + '.pk3';
      mkdirs(dir + '/' + file);
      const node = FS.createFile(dir, file, {}, true, false);
      node.contents = { length: a.size, get: (i) => lz.read(i, 1)[0] };   // looks loaded to the file system
      Object.defineProperty(node, 'usedBytes', { get: () => a.size });
      const ops = Object.assign({}, node.stream_ops);
      ops.read = (stream, buffer, offset, length, position) => {
        if (position >= a.size) return 0;
        const n = Math.min(a.size - position, length);
        let bytes;
        try {
          bytes = lz.read(position, n);   // fewer at a file's local header
          buffer.set(bytes, offset);
        } catch (e) {
          console.warn('reading ' + file + ': ' + e.message);
          throw new FS.ErrnoError(29);   // EIO: the engine reports the file missing
        }
        act.lazyReads = (act.lazyReads || 0) + 1;
        return bytes.length;
      };
      ops.mmap = () => { throw new FS.ErrnoError(19); };   // ENODEV: read only
      node.stream_ops = ops;
      lazy.push({ name: a.name + '.' + a.game, counts: lz.counts });
    }
  }
}

/** Has the engine rescan its packs (fs_rescan), then run `then` (console commands). */
function rescan(then) {
  act.rescans++;
  hl.cmd('fs_rescan' + (then ? '\n' + then : ''));
  hl.mounted.forEach(n => hl.scanned.add(n));
}

// ------------------------------------------------------------------ the data gate (patch 07)

// The engine asks before it starts a map, and a client joining a server asks before it checks the
// server's resources (patch 22: on joining and at each map change of the match, with the retry
// `cl_dataready`). When the map's packs aren't all in, it gets false and the page fetches them
// first, then rescans and runs the engine's command again. (A saved game: there are none in
// matches; it goes ahead.)
let wait = null;   // { map, need, retry, bytes (still to come at the start), t0 }
function waitDone() { return wait ? packsDone(wait.missing) : 0; }

function dataKnown(map) { return !!(index && prop(index.maps, String(map).toLowerCase())); }
function dataReady(kind, name, retry) {
  try {
    return gate(kind, name, retry);
  } catch (e) {   // never stop the engine over the page's own trouble: it reports a missing map itself
    console.warn('data gate: ' + e.message);
    return true;
  }
}
function gate(kind, name, retry) {
  if (kind === 'save') return true;
  const map = String(name).toLowerCase();
  const need = needsFor(map);
  if (!need || need.every(n => hl.scanned.has(n))) {
    // A request that can go ahead replaces a wait still open (the player loaded something else
    // meanwhile): that wait's retry must not run in this game
    if (wait) { wait = null; act.waiting = 0; }
    return true;
  }
  const missing = need.filter(n => !hl.scanned.has(n));
  const prev = wait;
  wait = { map, need, retry, missing, bytes: missing.reduce((s, n) => s + packInfo(n).size, 0),
    t0: prev && !prev.error ? prev.t0 : performance.now() };
  console.log(`data gate: ${map} waits for ${missing.length} pack(s): ${missing.join(' ')}`);
  act.waiting = 1;
  runWait(wait);
  return false;
}

/** Fetches what wait w needs, then rescans and runs its retry; stops when another wait (or none) replaces it. */
async function runWait(w) {
  while (wait === w && !hl.stopped && !hl.quit) {
    const next = w.need.find(n => !hl.mounted.has(n));
    if (!next) {
      wait = null;
      act.waiting = 0;
      hl.waits.push({ map: w.map, ms: Math.round(performance.now() - w.t0), mb: +(w.bytes / 1e6).toFixed(1) });
      if (hl.waits.length > 100) hl.waits.splice(0, 50);
      rescan(w.retry);
      return;
    }
    try {
      await ensurePack(next);
    } catch (e) {
      console.warn('pack ' + next + ' failed: ' + e.message);
      if (wait !== w) return;
      if (e.fatal) {   // stays waiting: the player reloads
        w.error = e.status === 401
          ? 'The play password changed. Open the start page, enter it, then join the match again.'
          : 'The game data on the gateway changed. Reload the page to join the match again.';
        return;
      }
      await new Promise(res => setTimeout(res, 5000));
    }
  }
}

// ------------------------------------------------------------------ virtual file system

function mkdirs(path) {
  let cur = '';
  for (const part of path.split('/').slice(1, -1)) {
    cur += '/' + part;
    try { FS.mkdir(cur); } catch (e) { /* exists */ }
  }
}
function put(path, bytes) { mkdirs(path); FS.writeFile(path, bytes); }

// ------------------------------------------------------------------ start-up

// play?match=ID joins that match on the gateway (every game is a match's)
const matchId = (q.get('match') || '').replace(/[^0-9a-f]/g, '').slice(0, 32);
let matchMap = '', matchName = '';
// A signed-in player's settings are kept on the gateway; an anonymous player's in this browser
const keepsFiles = !anonymous;

// The match's network (patch 09: the engine's UDP socket is this): the server is 10.0.0.1:27015,
// each of its packets one binary WebSocket message, both ways. Without a match, nothing goes out.
const SERVER_IP = ((10 << 24) | 1) >>> 0, SERVER_PORT = 27015;
const match = { ws: null, queue: [], up: 0, down: 0, closed: null, reconnects: 0, reconnecting: false, lastHeard: 0, silences: 0,
  t0: 0, joinMs: 0, rtt: 0, rtts: [], pktUp: 0, pktDown: 0, drops: 0, rejoins: 0, rejoin: null, rejoinTimes: [], joinTries: 0, refusedAt: 0 };

// Testing over the internet from a LAN: lag=RTT[,JITTER[,SPIKES[,SPIKEMS[,KBPS]]]] (milliseconds;
// SPIKES: the chance in percent, each second, of a stall of SPIKEMS, as TCP's resend of a lost packet
// holds up everything behind it; KBPS: the line's rate each way, in kilobits a second) delays the
// match's packets both ways, half the round trip each, plus up to JITTER at random. On a line with a
// rate, each packet (with about 50 bytes of WebSocket, TCP and IP around it) waits its turn on the
// wire; past 640 ms of packets waiting to the page, newer ones are lost, as the gateway drops them
// for a connection that stops taking them. Packets keep their order, as on a WebSocket. Off without
// lag=.
const LAG = (() => {
  const v = (q.get('lag') || '').split(',').map(Number);
  if (!matchId || !(v[0] > 0)) return null;
  return { rtt: Math.min(v[0], 2000), jitter: Math.min(v[1] || 0, 1000), spikes: Math.min(v[2] || 0, 100), spikeMs: Math.min(v[3] || 300, 5000),
    kbps: v[4] > 0 ? Math.max(v[4], 16) : 0 };
})();
const lagDir = (down) => ({ last: 0, spikeEnd: 0, wire: 0, down, lost: 0 });
const lagUp = lagDir(false), lagDown = lagDir(true);
function lagged(dir, fn, bytes) {
  if (!LAG) { fn(); return; }
  const now = performance.now();
  let sent = now;
  if (LAG.kbps && bytes) {
    const wait = Math.max(0, dir.wire - now);
    if (dir.down && wait > 640) { dir.lost++; return; }
    sent = now + wait + (bytes + 50) * 8 / LAG.kbps;
    dir.wire = sent;
  }
  let at = sent + LAG.rtt / 2 + Math.random() * LAG.jitter;
  if (now < dir.spikeEnd) at = Math.max(at, dir.spikeEnd + LAG.rtt / 2);
  at = Math.max(at, dir.last);   // in order
  dir.last = at;
  setTimeout(fn, at - now);
}
if (LAG && LAG.spikes) {
  setInterval(() => {
    for (const d of [lagUp, lagDown]) if (Math.random() * 100 < LAG.spikes) d.spikeEnd = performance.now() + LAG.spikeMs;
  }, 1000);
}

const matchNet = {
  send(ip, port, bytes) {
    const ws = match.ws;
    if (!ws || ws.readyState !== 1 || ip !== SERVER_IP || port !== SERVER_PORT) return -1;
    const copy = bytes.slice();   // a copy: the engine's memory may move or change
    lagged(lagUp, () => { if (ws.readyState === 1) ws.send(copy); }, copy.length);
    match.up += bytes.length;
    match.pktUp++;
    return bytes.length;
  },
  recv() { return match.queue.shift() || null; },
};

// The round trip to the match's gateway (its WebSocket's ping and pong, every 2 s): the play bar's
// Ping, and the session report's
setInterval(() => {
  const ws = match.ws;
  if (!ws || ws.readyState !== 1 || document.hidden) return;
  const t = performance.now().toFixed(1);
  lagged(lagUp, () => { if (ws.readyState === 1) ws.send('ping:' + t); }, 20);
}, 2000);
function pong(text) {
  const rtt = performance.now() - Number(text.slice(5));
  if (!(rtt >= 0 && rtt < 60000)) return;
  match.rtt = match.rtt ? match.rtt * 0.7 + rtt * 0.3 : rtt;
  match.rtts.push(Math.round(rtt));
  if (match.rtts.length > 2000) match.rtts.splice(0, 1000);
}

const NAME_OK = /^[A-Za-z0-9 _.-]{1,15}$/;
let askedName = '';   // the name chosen here (also when the browser's storage is blocked)
/**
 * Anonymous, the player names themselves before joining (everyone in the match sees it): the name
 * this browser used last, to keep or change. Not asked when the start page just did (named=1) or
 * the player is signed in (their player name). The engine's script is in by now; its data waits.
 */
function askMatchName() {
  const last = (ls('cs.matchName') || '').trim();
  if (playerName || (q.get('named') === '1' && NAME_OK.test(last))) {
    askedName = last;
    return Promise.resolve();
  }
  return new Promise((resolve) => {
    load.phase = 'name';
    setHtml($('status'), '<span>Joining a match</span>');
    setHtml($('overlay'), `<div class="load"><div class="load-title">Join the Match</div>
      <div class="ended-text">Your name in the match, which the other players see:</div>
      <form class="ended-row" id="nameForm" autocomplete="off"><input class="name-in" id="nameIn" maxlength="15" value="${esc(last)}"
        placeholder="Up to 15 letters, digits, spaces, _ . -"><button class="bar-link" type="submit">[Join]</button></form>
      <div class="ended-text warn" id="nameErr"></div>
      <div class="ended-text minor-text">Sign in on the start page to play under your player name.</div></div>`);
    const input = $('nameIn');
    input.focus();
    input.select();
    $('nameForm').addEventListener('submit', (e) => {
      e.preventDefault();
      const n = input.value.trim().replace(/\s+/g, ' ');
      if (!NAME_OK.test(n)) {
        $('nameErr').textContent = 'Up to 15 letters, digits, spaces, _ . or -.';
        input.focus();
        return;
      }
      lsSet('cs.matchName', n);
      askedName = n;
      setHtml($('overlay'), '');
      load.phase = 'starting';
      resolve();
    });
  });
}

/**
 * Joins the match: a ticket (this path has the browser's cookies), then the WebSocket. Its map.
 * A gateway that can't be reached is tried again for up to two minutes (a connection that's down
 * for a while), the join step saying so.
 */
async function joinMatch() {
  const t0 = performance.now();
  for (let wait = 1000, tries = 1; ; wait = Math.min(wait * 2, 8000), tries++) {
    try {
      const list = await (await fetch(BASE + 'mp/matches', { cache: 'no-store' })).json();
      const m = (list.matches || []).find(x => x.id === matchId);
      if (!m) throw new Error('This match has ended. Start or join another from the start page.');
      await openMatchSocket();
      load.steps[3].text = 'Join the match';
      return m.map;
    } catch (e) {
      const network = e instanceof TypeError || e instanceof SyntaxError || /^Could not reach/.test(e.message);
      if (!network || match.done || performance.now() - t0 > 120000) throw e;
      report.errors.push('join: ' + e.message.slice(0, 100));
      load.steps[3].text = 'Join the match: the gateway does not answer, trying again (' + tries + ')';
      await new Promise(r => setTimeout(r, wait));
    }
  }
}

/**
 * A ticket and the match's WebSocket. The gateway closes it on purpose with 4000 (the match ended,
 * or another tab of this browser took its place): the end screen. Any other close is the network:
 * a new ticket and socket, for up to a minute (the server keeps the player for 65 s; the address
 * is this browser's, so the game goes on where it was).
 */
async function openMatchSocket() {
  if (match.done) throw new Error('left');
  const ac = new AbortController();
  const ticketTimer = setTimeout(() => ac.abort(), 10000);
  let t;
  try {
    t = await fetch(BASE + 'mp/ticket', { method: 'POST', body: new URLSearchParams({ id: matchId, name: ls('cs.matchName') || askedName }), signal: ac.signal });
  } catch (e) {
    throw new Error('Could not reach the gateway.');
  } finally {
    clearTimeout(ticketTimer);
  }
  const tj = await t.json().catch(() => ({}));
  if (!t.ok) throw new Error(tj.error || 'Could not join the match (' + t.status + ').');
  // The player's name in the match: the signed-in player's (the gateway has it), else the one asked
  matchName = (tj.name || '').replace(/[^A-Za-z0-9 _.-]/g, '').slice(0, 15).trim();
  const url = (location.protocol === 'https:' ? 'wss://' : 'ws://') + location.host + '/system/cstrike-ws?ticket=' + encodeURIComponent(tj.ticket);
  await new Promise((resolve, reject) => {
    const ws = new WebSocket(url);
    ws.binaryType = 'arraybuffer';
    let opened = false;
    const openTimer = setTimeout(() => {   // a socket that neither opens nor fails: given up
      if (opened) return;
      ws.onclose = null;
      try { ws.close(); } catch (e) { /* closed */ }
      reject(new Error('Could not reach the match.'));
    }, 10000);
    ws.onopen = () => {
      opened = true;
      clearTimeout(openTimer);
      if (match.done) {   // the page left the match meanwhile
        ws.onclose = null;
        ws.close(1000, 'left');
        resolve();
        return;
      }
      match.ws = ws;
      match.reconnecting = false;
      match.lastHeard = performance.now();   // the watchdog counts from here
      resolve();
    };
    ws.onmessage = (e) => {
      match.lastHeard = performance.now();
      if (typeof e.data === 'string') {
        if (e.data.startsWith('pong:')) lagged(lagDown, () => pong(e.data), 20);
        return;
      }
      match.down += e.data.byteLength;
      match.pktDown++;
      const packet = { ip: SERVER_IP, port: SERVER_PORT, data: new Uint8Array(e.data) };
      lagged(lagDown, () => { if (match.queue.length < 2000) { match.queue.push(packet); packetArrived(); } }, e.data.byteLength);
    };
    ws.onclose = (e) => {
      clearTimeout(openTimer);
      if (match.ws === ws) match.ws = null;
      if (!opened) { reject(new Error(e.reason || 'Could not reach the match.')); return; }
      if (e.code !== 4000 && !hl.quit && !match.done && load.phase !== 'ended') { reconnectMatch(); return; }
      matchOver('Match over', e.reason || 'The connection to the gateway closed.', false);
    };
  });
}

/**
 * The watchdog: the server sends every player something many times a second, so 20 s without a
 * word means the connection is gone even if the socket looks open (a network that dropped it
 * silently). The socket is closed and a new one tried, as for any lost connection. Time the page
 * itself was frozen (the browser can freeze a hidden tab) doesn't count.
 */
const SILENCE_MS = 20000;
let watchLast = 0;
setInterval(() => {
  const now = performance.now();
  const frozen = watchLast && now - watchLast > 5000;
  watchLast = now;
  if (!matchId || load.phase !== 'playing' || hl.quit || !match.ws || match.reconnecting) return;
  if (frozen || !match.lastHeard) { match.lastHeard = now; return; }
  if (now - match.lastHeard > SILENCE_MS) {
    match.silences++;
    report.errors.push('match silent for ' + Math.round((now - match.lastHeard) / 1000) + ' s at ' + Math.round(now / 1000) + ' s');
    match.lastHeard = now;
    // The old socket's close event can take a minute on a dead network: dropped now, a new one tried
    const ws = match.ws;
    match.ws = null;
    ws.onclose = null;
    try { ws.close(4001, 'silent'); } catch (e) { /* closed */ }
    reconnectMatch();
  }
}, 1000);

/**
 * Interpolation to the link. The game draws the other players ex_interp seconds in the past, so an
 * update that comes late still has one after it to move toward. 0.1 (the engine's default, and its
 * cap) rides over a gap of about 90 ms between the server's updates; 0.05 shows the others 50 ms
 * sooner but rides over only about 40 ms, and on a stalling line they stutter more. So 0.1 unless the
 * line has earned 0.05: 30 s in the level without a gap over 45 ms between the match's packets. Two
 * such gaps within 30 s, or one over 100 ms, put it back to 0.1 for at least a minute: a borderline
 * line settles at 0.1 and stays there.
 */
const interp = { value: 0.1, lastPacket: 0, late: [], cleanSince: 0, holdUntil: 0, switches: 0, lowMs: 0, tick: 0,
  fixed: q.get('interp') === 'fixed' };   // tests: interp=fixed keeps 0.1, to compare
function packetArrived() {
  const now = performance.now();
  if (interp.lastPacket && match.inLevel && now - interp.lastPacket > 45) interp.late.push({ at: now, gap: now - interp.lastPacket });
  interp.lastPacket = now;
}
function setInterp(v) {
  if (v === interp.value) return;
  interp.value = v;
  interp.switches++;
  hl.cmd('ex_interp ' + v);
}
setInterval(() => {
  const now = performance.now();
  if (interp.value === 0.05 && interp.tick) interp.lowMs += now - interp.tick;
  interp.tick = now;
  if (interp.fixed || !matchId || !match.inLevel || hl.quit || document.hidden || (typeof Module !== 'undefined' && Module.cspace && Module.cspace.background)) {
    // Out of the level, or hidden (the game runs 20 frames a second then): start over when back
    interp.lastPacket = 0;
    interp.late = [];
    interp.cleanSince = 0;
    return;
  }
  if (!interp.cleanSince) interp.cleanSince = now;
  interp.late = interp.late.filter(l => now - l.at < 30000);
  if (interp.late.length >= 2 || interp.late.some(l => l.gap > 100)) {
    interp.cleanSince = now;
    interp.late = [];
    if (interp.value !== 0.1) {
      setInterp(0.1);
      interp.holdUntil = now + 60000;
    }
  } else if (interp.value !== 0.05 && now - interp.cleanSince >= 30000 && now >= interp.holdUntil) {
    setInterp(0.05);
  }
}, 1000);

/**
 * The match is over for this page (the gateway closed it on purpose, or a reconnect gave up): its
 * socket goes, and the page says why; before the game runs, the loading screen does.
 */
function matchOver(title, text, reload) {
  match.closed = text;
  closeMatch();
  if (hl.quit) return;
  if (load.phase === 'playing') {
    load.phase = 'ended';   // the overlay stays (render() leaves an ended page alone)
    hl.cmd('disconnect');   // the engine stops calling a server that's gone
    ended(title, reload ? text + ' Reload to go back in.' : text, reload);
  } else if (load.phase !== 'ended' && load.phase !== 'error') {
    fail(new Error(text));
  }
}

/**
 * The page is done with the match (left it, quit, crashed, stopped): its socket closes, so the
 * gateway frees the player's place at once, and nothing reconnects.
 */
function closeMatch() {
  CsPacks.announceEnded();   // the browser's other pages may download again
  if (!matchId) return;
  sayLeft();
  match.done = true;
  const ws = match.ws;
  match.ws = null;
  if (ws) {
    ws.onclose = null;
    try { ws.close(1000, 'left'); } catch (e) { /* closed */ }
  }
}

/**
 * The server's notice to a player it kicks (the engine's kick command: an idle player, an admin),
 * sent just before the disconnect, which the engine counts as a drop like any other: the page
 * remembers it, so the drop that follows shows the reason and waits for the player instead of
 * rejoining by itself (which would undo the kick).
 */
function noticeKick(line) {
  const s = String(line).replace(/\^\d/g, '').trim();
  if (hl.kickNext) {   // the line after "Kicked with message:" is the reason
    hl.kickNext = false;
    kicked(s);
    return;
  }
  if (/^Kicked with message:$/.test(s)) { hl.kickNext = true; return; }
  const m = /You were kicked from the game(?: with message: "([^"]*)")?/.exec(s);
  if (m) kicked(m[1] || '');
}

/**
 * The server kicked this player. Its out-of-band notice ("Kicked with message:" and the reason) comes
 * at once; its disconnect may come later or, from a server without engine patch 31, not at all (it
 * waits behind unacknowledged reliable messages and the server frees the place first), leaving the
 * game in a dead match until its own 60 s timeout. So the page doesn't wait: it disconnects the game
 * and says why, and rejoining is the player's choice.
 */
function kicked(reason) {
  hl.kick = { at: performance.now(), reason };
  if (!matchId || match.done || match.rejoin || !match.inLevel || hl.quit) return;   // the watcher sees to it
  setTimeout(() => {
    if (!match.inLevel || match.rejoin || match.done || hl.quit) return;
    const kick = hl.kick;
    hl.kick = null;
    rejoinSoon(kick || { reason });   // out of the level first, so the Disconnect below isn't leaving the match
    hl.cmd('disconnect');
  }, 500);
}

/**
 * The game was put out of the match without asking (the server dropped it, or its connection
 * timed out): the page takes it back in, in place, once the match's socket is open again: the
 * engine connects as it did at the start (the gateway gives this browser its old address), with
 * its data already here. The player can stay out instead. On its own at most three times in ten
 * minutes: after that the player rejoins with the button, so a match that keeps dropping them
 * doesn't loop.
 */
const REJOIN_DELAY = 3000;
function rejoinSoon(kick) {
  if (match.rejoin || load.phase !== 'playing' || hl.quit) return;
  match.drops++;
  report.errors.push((kick ? 'kicked' : 'dropped') + ' from the match at ' + Math.round(performance.now() / 1000) + ' s');
  match.inLevel = false;
  match.connecting = false;
  match.droppedAt = 0;
  if (document.pointerLockElement) document.exitPointerLock();
  const now = Date.now();
  match.rejoinTimes = match.rejoinTimes.filter(t => now - t < 600000);
  const auto = !kick && match.rejoinTimes.length < 3;
  match.rejoin = { auto, kick: !!kick, at: performance.now() + REJOIN_DELAY, t0: performance.now() };
  sendReport('dropped');
  $('canvas').style.visibility = 'hidden';
  $('overlay').__html = null;
  const text = kick ? "The match's server removed you" + (kick.reason ? ' ("' + esc(kick.reason) + '")' : '') + '. The match goes on: rejoin when you are ready.'
    : 'The connection to the match dropped. The match goes on: you go back in once the connection is back.';
  $('overlay').innerHTML = `<div class="load"><div class="load-title">${kick ? 'Removed from the match' : 'Dropped from the match'}</div>
    <div class="ended-text">${text}</div>
    <div class="ended-text" id="rejoinNote"></div>
    <div class="ended-row"><a class="bar-link" href="" id="btnRejoin">[Rejoin]</a><a class="bar-link" href="" id="btnStayOut">[Stay out]</a>
    <a class="bar-link" href="/system/cstrike/" id="btnHome">[Back to the start page]</a></div></div>`;
  $('btnRejoin').addEventListener('click', (e) => { e.preventDefault(); if (match.rejoin) { match.rejoin.auto = true; match.rejoin.at = 0; } });
  $('btnStayOut').addEventListener('click', (e) => { e.preventDefault(); stayOut(); });
  $('btnHome').addEventListener('click', (e) => { e.preventDefault(); match.rejoin = null; backToStart(); });
  const timer = setInterval(() => {
    const r = match.rejoin;
    if (!r || match.done || hl.quit || load.phase !== 'playing') { clearInterval(timer); match.rejoin = null; return; }
    const ready = match.ws && match.ws.readyState === 1 && !match.reconnecting;
    if (!ready && !match.ws && !match.reconnecting) reconnectMatch();   // no socket and none coming: one is tried
    const note = $('rejoinNote');
    const t = performance.now();
    if (!ready) {
      if (note) note.textContent = 'Waiting for the connection to the gateway (' + Math.round((t - r.t0) / 1000) + ' s).';
    } else if (!r.auto) {
      if (note) note.textContent = r.kick ? '' : 'Dropped three times in ten minutes: rejoin when you are ready.';
    } else if (t < r.at) {
      if (note) note.textContent = 'Rejoining in ' + Math.ceil((r.at - t) / 1000) + ' s.';
    } else {
      clearInterval(timer);
      match.rejoin = null;
      match.rejoinTimes.push(Date.now());
      match.rejoins++;
      $('overlay').innerHTML = '';
      $('overlay').__html = '';
      $('canvas').style.visibility = '';
      match.connecting = true;   // a refusal (the place taken meanwhile) is asked again, as at the start
      match.refusedAt = 0;
      hl.cmd('connect 10.0.0.1:27015');   // as the engine's +connect at the start
    }
  }, 250);
}

/** The player stays out after a drop: the page leaves the match, and a reload joins it again. */
function stayOut() {
  match.rejoin = null;
  report.ended = 'dropped';
  closeMatch();
  load.phase = 'ended';
  ended('Dropped from the match', 'You stayed out of the match. Reload to rejoin.', true);
}

/**
 * The network dropped the match's socket: a new one, for up to a minute (the match's server keeps
 * the player that long), or five while the page waits to rejoin after a drop.
 */
async function reconnectMatch() {
  if (match.reconnecting) return;
  match.reconnecting = true;
  match.reconnects++;
  const t0 = performance.now();
  const LOST = 'lost';
  let why = LOST;
  for (let wait = 500; performance.now() - t0 < (match.rejoin ? 300000 : 60000) && !hl.quit && !match.done; wait = Math.min(wait * 2, 5000)) {
    await new Promise(r => setTimeout(r, wait));
    try {
      await openMatchSocket();
      return;
    } catch (e) {
      if (/ended/.test(e.message)) { why = e.message; break; }   // the gateway says the match is over (or restarted)
    }
  }
  match.reconnecting = false;
  if (match.done) return;
  if (why === LOST) matchOver('Connection lost', 'The connection to the gateway was lost.', true);
  else matchOver('Match over', why, false);
}
async function loadAll() {
  if (!matchId) throw new Error('No match to join. Host or join one on the start page.');
  await askMatchName();
  // The pack index (the redirect leads to the current data's folder); archives of earlier data go
  index = await CsPacks.loadIndex();
  // Archives of earlier data, and those unused for a month, go. The store stays best effort (no
  // persist() here): the browser may clear it when its disk runs low; the Game Data page's Ask to
  // Keep is the player's own choice
  await CsPacks.prune();

  // The player's settings first (small)
  try { FS.mkdir('/rwdir'); } catch (e) { /* exists */ }
  if (keepsFiles) await restoreFromGateway();
  else restoreLocal();
  hdInfo = (wantHd && (index.optional || []).find(p => p.name === 'hd')) || null;
  report.models = hdInfo ? 'hd' : 'original';
  // The engine reads cstrike/vfs.cfg as it starts, before the game's folders are mounted: whether to
  // mount cstrike_hd/ (fs_mount_hd; engine patch 27). Written after the player's files are
  // restored, so a vfs.cfg kept with them (the engine writes one) can't override this setting
  put(SYNC_ROOT + '/vfs.cfg', new TextEncoder().encode(`fs_mount_hd "${hdInfo ? 1 : 0}"\n`));
  {
    matchMap = await joinMatch();
    // The engine reads its arguments as it starts, after this: the player's name before +connect,
    // and 100 updates a second from the server and 100 commands to it (the engine's defaults are 20
    // and 30; a Steam install's config has 60 and 60; the server's frame rate is 100, and GameServer
    // lets players ask for that). On the test bed 100 took 10-20 ms off the slowest responses for
    // about a quarter more of the gateway's CPU (NOTES 31); the server's limit per player is
    // sv_lan_rate. And the interpolation at the engine's 0.1, which the player's config may have
    // kept at 0.05 from the last game: the page lowers it once the line has earned it (interp)
    args.splice(args.indexOf('+connect'), 0, '+name', '"' + matchName + '"', '+cl_updaterate', '100', '+cl_cmdrate', '100',
      '+ex_interp', '0.1');
  }
  startHeartbeat();
  const map = matchMap;
  hl.startMap = map;
  // Core and the map's packs: nothing else is downloaded whole (the next map in the match's
  // rotation comes during play, the rest pack a file at a time, the idle ones never)
  const need = needsFor(map) || [...index.start, ...(prop(index.maps, map) ? [prop(index.maps, map)] : [])];
  const first = index.packs.map(p => p.name).filter(n => index.start.includes(n) || need.includes(n));
  if (hdInfo) first.push(hdInfo.name);   // the HD models: in before the engine starts, like the map's own
  const firstBytes = first.reduce((s, n) => s + packInfo(n).size, 0);
  load.total = firstBytes + load.client;
  load.steps[1].text = `Game data: core pack (${mb(packInfo('core').size)} MB)`;
  load.steps[2].text = `Map: ${map ? mapName(map) : '?'} (${mb(firstBytes - packInfo('core').size - (hdInfo ? hdInfo.size : 0))} MB)`
    + (hdInfo ? `, HD models (${mb(hdInfo.size)} MB)` : '');

  const libs = Object.keys(START_LIBS);
  const count = (n, rewind) => { if (rewind) return; load.done += n; };
  const libBytes = await Promise.all(libs.map(n => fetchBytes(BASE + 'client/' + n, 0, count)));
  libs.forEach((n, i) => START_LIBS[n].forEach(p => put(p, libBytes[i])));
  await engineWasm;
  load.steps[0].state = 'done';
  load.steps[1].state = 'now';
  const clientDone = load.done;
  const tick = setInterval(() => { load.done = clientDone + packsDone(first); }, 100);
  try {
    for (const name of first) {
      await ensurePack(name);
      if (name === 'core') {
        for (const game of Object.keys(packInfo('core').parts || {})) {
          await extractLoose(FS.readFile('/rodir/' + game + '/pak_core.pk3'), game);
        }
        load.steps[1].state = 'done';
        load.steps[2].state = 'now';
      }
    }
  } finally {
    clearInterval(tick);
  }
  load.done = clientDone + firstBytes;
  await mountOnDemand();
  // The game's default keys, which the engine runs after default.cfg (see args)
  try {
    const b = await fetch(BASE + 'binds.cfg', { cache: 'no-store' });
    if (b.ok) put('/rodir/cstrike/browser-binds.cfg', new Uint8Array(await b.arrayBuffer()));
  } catch (e) { /* default.cfg's keys only */ }
  hl.mounted.forEach(n => hl.scanned.add(n));   // the engine mounts them as it starts
  load.steps[2].state = 'done';
  load.steps[3].state = 'now';
}

// The engine module, fetched here so it counts in the progress; Emscripten gets it compiled
let resolveEngine;
const engineWasm = new Promise(res => { resolveEngine = res; });
function instantiateEngine(imports, success) {
  // build.json lists the client's files and sizes: the progress bar's total from the start
  fetch(BASE + 'client/build.json', { cache: 'no-store' }).then(r => r.ok ? r.json() : { files: {} }).catch(() => ({ files: {} }))
    .then(b => {
      report.build = String(b.build || '');
      // the files this page fetches (not the server's game code)
      const files = b.files || {};
      load.client = [ENGINE_WASM, ...Object.keys(START_LIBS)].reduce((s, f) => s + (files[f] || 0), 0) || 5e6;
      load.total = load.client;
      return fetchBytes(BASE + 'client/' + ENGINE_WASM, 0, (n, rewind) => { if (!rewind) load.done += n; });
    })
    .then(bytes => WebAssembly.instantiate(bytes, imports))
    .then(r => { resolveEngine(); success(r.instance, r.module); })
    .catch(e => fail(e));
  return {};
}

/** The engine quit (its menu's Quit, or it left the match): the last sync and report, then a page that says so. */
function quitted(code) {
  if (hl.quit) return;
  closeMatch();
  if (code) {   // not the menu's Quit: an error ended the engine
    crashed('exit code ' + code);
    hl.quit = true;
    return;
  }
  hl.quit = true;
  load.phase = 'ended';
  if (document.pointerLockElement) document.exitPointerLock();
  if (document.fullscreenElement) document.exitFullscreen().catch(() => {});
  $('btnLeave').disabled = true;
  sendReport('quit', true);   // a beacon: it goes even when the network is what failed
  saveSettings(false);   // the config the engine wrote as it shut down
  ended('Game closed', 'The game has quit. The match goes on without you: reload to join it again, or close this tab.', true);
  closeSoon();
}

/**
 * The engine failed while playing (an error it reported, or a WebAssembly trap that stopped its
 * frames): the picture would freeze with the mouse captured. Says so.
 */
function crashed(what) {
  if (hl.stopped || hl.quit || load.phase !== 'playing') {
    if (load.phase !== 'playing' && load.phase !== 'ended') fail(new Error('The game stopped: ' + what));
    return;
  }
  report.errors.push(('crash: ' + what).slice(0, 300));
  sendReport('crash');
  closeMatch();
  saveSettings(false).finally(() => { hl.stopped = 'crashed'; });
  load.phase = 'ended';
  if (document.pointerLockElement) document.exitPointerLock();
  if (document.fullscreenElement) document.exitFullscreen().catch(() => {});
  $('btnLeave').disabled = true;
  ended('The game stopped', 'The game ran into an error and stopped (' + what + '). Reload to join the match again.', true);
}

// Back to the start page: the start page opens games in a tab of its own and stays open, so from
// that tab this closes it, back to the start page (refreshed); opened any other way, the start
// page comes here
function startPage() {
  try { return window.opener && !window.opener.closed && window.opener.location.pathname.startsWith(BASE) ? window.opener : null; }
  catch (x) { return null; }   // another site's page
}
let leaving = false;
async function backToStart() {
  if (leaving) return;
  leaving = true;
  // A match: the engine tells the server it's leaving (its next frames send that), so its player
  // goes from the game at once, not after the server's timeout (a minute)
  if (matchId && !match.done && !hl.quit && !hl.stopped && load.phase === 'playing') {
    match.leaving = true;
    hl.cmd('disconnect');
    await new Promise(res => setTimeout(res, 300));
  }
  // Settings still uploading would be lost with the tab: first a last sync, then what is
  // uploading (at most 20 s)
  closeMatch();
  if (!hl.stopped && !hl.quit) saveSettings(false);
  if (uploading.size) {
    const label = $('closeLabel');
    if (label) label.textContent = 'Keeping your settings on the gateway...';
    await Promise.race([Promise.all([...uploading.values()]), new Promise(res => setTimeout(res, 20000))]);
  }
  const home = startPage();
  if (!home) {
    location.href = BASE;
    return;
  }
  home.location.reload();
  home.focus();
  window.close();
  setTimeout(() => { location.href = BASE; }, 300);   // still open (the browser refused): here instead
}

/** After a quit from the game's menu: back to the start page in 5 s (the game tab closes), unless the player stays. */
function closeSoon() {
  let left = 5;
  const note = document.createElement('div');
  note.className = 'ended-row';
  note.style.alignItems = 'baseline';
  note.innerHTML = '<span id="closeLabel" style="color:#9a9a9a;font-size:12px"></span><a class="bar-link" href="" id="btnStay">[Stay on this page]</a>';
  const box = $('overlay').querySelector('.load');
  if (!box) return;
  box.appendChild(note);
  const show = () => {
    $('closeLabel').textContent = (startPage() ? 'Closing this tab in ' : 'Back to the start page in ') + left + ' s.';
  };
  show();
  const timer = setInterval(() => {
    if (--left > 0) { show(); return; }
    clearInterval(timer);
    backToStart();
  }, 1000);
  $('btnStay').addEventListener('click', (e) => {
    e.preventDefault();
    clearInterval(timer);
    note.remove();
  });
}

/**
 * The gateway won't keep this page's settings any more: the player signed out on the start page
 * (or in as someone else). The match plays on; only the syncing stops.
 */
function stopGame() {
  storeOff = true;
}
const stopReason = (status) => status === 409 ? 'signedOut' : '';
let storeOff = false;   // the store refused this page (signed out meanwhile): no more syncing

/** The game has stopped: a title, what happened, and the way on (reload, or back to the start page). */
function ended(title, text, reload) {
  load.endedTitle = title;
  report.endedTitle = title;   // the session report says how the page ended
  $('canvas').style.visibility = 'hidden';   // black at once, not the last frame fading
  $('overlay').__html = null;
  $('overlay').innerHTML = `<div class="load"><div class="load-title">${esc(title)}</div>
    <div class="ended-text">${esc(text)}</div>
    <div class="ended-row">${reload ? '<a class="bar-link" href="" id="btnReload">[Reload]</a>' : ''}
    <a class="bar-link" href="/system/cstrike/" id="btnHome">[Back to the start page]</a></div></div>`;
  if (reload) $('btnReload').addEventListener('click', (e) => { e.preventDefault(); reloadFromNewestSave(); });
  $('btnHome').addEventListener('click', (e) => { e.preventDefault(); backToStart(); });
}

/** Reload: the match is joined again (named=1: under the name chosen before). */
function reloadFromNewestSave() {
  location.reload();
}

function fail(e) {
  load.phase = 'error';
  closeMatch();   // a match's page that can't start holds no place in it (nor its name in the list)
  net.error = (e && e.message) || String(e);
  report.errors.push(net.error.slice(0, 300));
  sendReport('error');
  load.steps.forEach(s => { if (s.state === 'now') s.state = 'fail'; });
  console.error(e);
}

// ------------------------------------------------------------------ after the start

// ------------------------------------------------------------------ the next map, ahead of time

// During a match the gateway says which map its server plays next (the map after this one in its
// rotation), and the page gets that map's packs meanwhile, so the next map starts from this
// browser's own data instead of a wait on the loading card. Gently: low fetch priority, at most
// NEXT_RATE bytes a second, writes to the store in idle moments, and only in a round's quiet part
// (not from a round's end through 10 s after the next one starts, when the game is busiest), never
// while frames run long, and never while the game waits for a map. nextmap=0 turns it off (tests),
// nextmap=now starts it at once instead of after a minute.
const NEXT_RATE = 1e6;
const nextMap = { map: '', packs: [], fetched: 0, bytes: 0, held: 0, phase: '', phaseAge: 0, checked: 0, done: [] };
hl.nextMap = nextMap;
async function matchInfo() {
  try {
    const list = await (await fetch(BASE + 'mp/matches', { cache: 'no-store' })).json();
    const m = (list.matches || []).find(x => x.id === matchId);
    if (m) {
      if (m.current) matchMap = String(m.current).toLowerCase();   // the map it plays now (the bar's)
      nextMap.phase = m.phase || '';
      nextMap.phaseAge = Number(m.phaseAge) || 0;
      nextMap.checked = performance.now();
    }
    return m || null;
  } catch (e) {
    return null;
  }
}
/** A quiet moment: the round under way for 10 s or more, frames short, the match's state fresh. */
function quietMoment() {
  if (wait || load.phase !== 'playing') return false;
  if (performance.now() - nextMap.checked > 12000) return false;   // not known lately
  const age = nextMap.phaseAge + (performance.now() - nextMap.checked) / 1000;
  if (nextMap.phase && !(nextMap.phase === 'live' && age >= 10)) return false;
  return !(hl.longFrameMs > 50);
}
async function nextMapLoop() {
  const mode = q.get('nextmap');
  if (!matchId || mode === '0') return;
  await new Promise(res => setTimeout(res, mode === 'now' ? 1000 : 60000));
  while (!hl.quit && !hl.stopped && !match.done && load.phase === 'playing') {
    const m = await matchInfo();
    const next = m && m.next ? String(m.next).toLowerCase() : '';
    const need = next && next !== hl.map ? (needsFor(next) || []).filter(n => !hl.mounted.has(n)) : [];
    if (need.length) {
      nextMap.map = next;
      nextMap.packs = need;
      nextMap.bytes = need.reduce((s, n) => s + packInfo(n).size, 0);
      // the match's state every 5 s while this runs: the round's quiet part
      const watch = setInterval(matchInfo, 5000);
      try {
        for (const name of need) {
          if (hl.quit || hl.stopped || match.done) break;
          await ensurePack(name, {
            priority: 'low', idleWrites: true,
            hold: () => (wait ? !wait.need.includes(name) : !quietMoment()),
            maxRate: () => (wait ? 0 : NEXT_RATE),
          });
          nextMap.fetched += packInfo(name).size;
          nextMap.done.push(name);
        }
      } catch (e) {
        console.warn('next map ' + next + ': ' + e.message);
      } finally {
        clearInterval(watch);
      }
      report.nextMap = { map: next, packs: nextMap.done.slice(), mb: +(nextMap.fetched / 1e6).toFixed(1) };
    }
    await new Promise(res => setTimeout(res, 30000));
  }
}

// Frames: animation frames in which the engine drew; and the frame rate over the last second
function countFrames(canvas) {
  const orig = canvas.getContext;
  let draws = 0, seen = 0, window0 = performance.now(), frames0 = 0, lastFrame = 0, longest = 0;
  canvas.getContext = function (type, attrs) {
    const ctx = orig.call(this, type, Object.assign({}, attrs, { alpha: false }));
    if (ctx && !ctx.__hl && typeof ctx.drawArrays === 'function') {
      try {   // the GPU, for the session's report
        const info = ctx.getExtension('WEBGL_debug_renderer_info');
        report.gpu = String(ctx.getParameter(info ? info.UNMASKED_RENDERER_WEBGL : ctx.RENDERER)).slice(0, 160);
      } catch (e) { /* not available */ }
      const da = ctx.drawArrays.bind(ctx), de = ctx.drawElements.bind(ctx);
      ctx.drawArrays = (m, first, n) => { draws++; return da(m, first, n); };
      ctx.drawElements = (m, n, type, offset) => { draws++; return de(m, n, type, offset); };
      ctx.__hl = true;
    }
    return ctx;
  };
  const tick = () => {
    if (draws !== seen) {
      seen = draws;
      hl.frames++;
      const t = performance.now();
      if (lastFrame) longest = Math.max(longest, t - lastFrame);
      lastFrame = t;
      if (!hl.firstFrameMs) {
        hl.firstFrameMs = Math.round(performance.now() - hl.t0);
        started();
      }
    }
    const now = performance.now();
    if (now - window0 >= 1000) {
      hl.fps = (hl.frames - frames0) * 1000 / (now - window0);
      hl.longFrameMs = longest;   // the longest frame of the last second (the next map's fetch waits on long ones)
      longest = 0;
      window0 = now;
      frames0 = hl.frames;
    }
    requestAnimationFrame(tick);
  };
  requestAnimationFrame(tick);
}

// ------------------------------------------------------------------ the session's report

// Loading and play, measured and posted to the gateway (its metrics log): at the first frame, once
// every pack is in, and when the page closes. Stalls and level loads come from csdiag.js.
const report = {
  page: Math.random().toString(36).slice(2, 10), build: '', ua: navigator.userAgent, gpu: '',
  window: `${innerWidth}x${innerHeight}`, start: 'match ' + matchId, diagnostics: diagOn,
  firstFrameS: 0, allPacksS: 0, packs: [], storeWriteMs: 0, storeErrors: 0, maps: [], waits: hl.waits,
  fps: null, stalls: null, loads: null, syncErrors: 0, glContextLost: 0, audio: '', errors: [],
};
const fpsSamples = [];
setInterval(() => {   // the frame rate each second while a map is shown and the page visible
  if (load.phase === 'playing' && hl.map && !document.hidden && hl.fps) {
    fpsSamples.push(Math.round(hl.fps));
    if (fpsSamples.length > 7200) fpsSamples.splice(0, 3600);
  }
}, 1000);
$('canvas').addEventListener('webglcontextlost', () => {
  report.glContextLost++;
  report.errors.push('WebGL context lost at ' + Math.round(performance.now() / 1000) + ' s');
  if (load.phase !== 'playing' || hl.stopped || hl.quit) return;
  load.phase = 'ended';
  if (document.pointerLockElement) document.exitPointerLock();
  if (document.fullscreenElement) document.exitFullscreen().catch(() => {});
  $('btnLeave').disabled = true;
  ended('Graphics reset', 'The browser reset its graphics (WebGL context lost). Reload to carry on: the match is joined again.', true);
  closeMatch();
  // its last settings kept, then the engine stops
  saveSettings(false).finally(() => { hl.stopped = 'graphics'; hl.cmd('quit'); });
});

function summary() {
  const d = Module.csdiag;
  const sorted = fpsSamples.slice().sort((a, b) => a - b);
  report.fps = sorted.length ? { seconds: sorted.length, avg: Math.round(sorted.reduce((a, b) => a + b, 0) / sorted.length),
    p5: sorted[Math.floor(sorted.length * 0.05)], min: sorted[0], max: sorted[sorted.length - 1] } : null;
  report.stalls = d ? d.stalls : null;
  report.loads = d ? d.loads.slice(-40) : null;
  report.marks = d && d.marks.length ? d.marks.length : 0;
  report.syncErrors = hl.sync.errors;
  report.audio = [...audioContexts].map(c => c.state).join(',');
  report.dataMB = Math.round(hl.dataBytes / 1e6);
  // the rest pack's files read on demand: requests and bytes
  report.onDemand = lazy.map(l => ({ name: l.name, requests: l.counts.requests, mb: +(l.counts.bytes / 1e6).toFixed(2) }));
  const pace = Module.cspace;   // the frame rate cap and the display's measured rate
  report.pace = pace ? { cap: pace.cap || 'display', refreshHz: pace.refreshHz, every: pace.every } : null;
  report.seconds = Math.round(performance.now() / 1000);
  report.phase = load.phase;   // playing, ended, error...
  if (matchId) {
    const r = match.rtts.slice().sort((a, b) => a - b);
    report.match = { lag: LAG, joinMs: Math.round(match.joinMs), reconnects: match.reconnects, silences: match.silences,
      drops: match.drops, rejoins: match.rejoins, joinTries: match.joinTries,
      up: match.up, down: match.down, pktUp: match.pktUp, pktDown: match.pktDown, net: hl.netStats(),
      interp: { now: interp.value, switches: interp.switches, lowSec: Math.round(interp.lowMs / 1000) },
      lagLost: LAG && LAG.kbps ? lagDown.lost : undefined,
      rtt: r.length ? { n: r.length, min: r[0], median: r[r.length >> 1], p95: r[Math.floor(r.length * 0.95)], max: r[r.length - 1] } : null };
  }
  return report;
}

/** Posts to the gateway's metrics log (an event, or the report). */
function hlSend(body, beacon) {
  const data = JSON.stringify(Object.assign({ page: report.page, name: matchName || playerName }, body));
  if (beacon && navigator.sendBeacon) navigator.sendBeacon(BASE + 'metrics', new Blob([data], { type: 'application/json' }));
  else fetch(BASE + 'metrics', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: data, keepalive: data.length < 60000 }).catch(() => {});
}
function sendReport(when, beacon) { hlSend({ event: 'report', when, report: summary() }, beacon); }
addEventListener('pagehide', () => sendReport('end', true));

// Settings for the browser, after the player's own config (which archives them and would put the
// old values back): sound mixed 60 ms ahead instead of 120 (a browser adds about 50 ms of its own),
// and the HUD's size for the game's resolution (hudTuning). The HUD reads them every frame, so they
// apply at once.
function browserTuning() {
  if (canvas.width > 1) { hl.width = canvas.width; hl.height = canvas.height; }
  hl.hudTuning = hudTuning(hl.width, hl.height);
  return '_snd_mixahead 0.06; ' + hl.hudTuning;
}

// The HUD's sprites were made for 640x480, so on a big screen unscaled they're tiny. cs16-client's
// own "Auto scale HUD" (Video Options) sets hud_scale 1024: the HUD drawn as on a 1024-wide screen,
// then stretched. Here the stretch is the whole number nearest that (crisp sprites), never to less
// than 640 wide (the engine's hud_scale_minimal_width): 1920 and 3840 wide draw it as on 960 (2x and
// 4x), 2560 as on 853 (3x), 1280 unscaled. The engine's own text (the chat line being typed, the notify
// lines at the top left) isn't stretched with it: from 4K up its font is doubled (con_fontscale),
// and the HUD's text then takes the smaller font (con_fontsize 0) so the chat and kill notices
// keep their size.
// Sent again only when a new size changes it: hud_scale is a setting the engine applies at its next
// change of size, and says so in the corner of the screen each time it's set during a match
function retuneHud(w, h) {
  const t = hudTuning(w, h);
  if (t === hl.hudTuning) return;
  hl.hudTuning = t;
  hl.cmd(t);
}
function hudTuning(w, h) {
  let k = Math.max(1, Math.round(w / 1024));
  while (k > 1 && w / k < 640) k--;
  const font = Math.max(1, Math.round(h / 1080));
  return 'hud_scale ' + (k > 1 ? (w / k).toFixed(2) : '0')
    + '; con_fontscale ' + font + '; con_fontsize ' + (font > 1 ? 0 : 1);
}

function started() {
  if (matchId && (match.done || load.phase === 'error')) {
    hl.cmd('disconnect');
    return;
  }
  if (matchId) {
    match.t0 = performance.now();   // the engine connects with its first frames: the join's time starts
    // Connecting from now: a server that turns the player away answers within one round trip,
    // between two of watchMap's looks, so the page never sees the client connecting
    match.connecting = true;
    const bg = () => { if (Module.cspace && Module.cspace.setBackground) Module.cspace.setBackground(document.hidden); };
    document.addEventListener('visibilitychange', bg);
    bg();
  }
  hl.cmd(browserTuning());
  report.firstFrameS = +(hl.firstFrameMs / 1000).toFixed(1);
  sendReport('first frame');
  load.phase = 'playing';
  $('overlay').innerHTML = '';
  $('btnLeave').disabled = false;
  watchMap();
  startSync();
  nextMapLoop();
}

let beating = false;
function startHeartbeat() {
  if (beating) return;
  beating = true;
  heartbeat();
  setInterval(heartbeat, 5000);
}

// Console commands (Cbuf_AddText is on the engine's export list)
hl.cmd = (text) => {
  const fn = Module._Cbuf_AddText;
  if (!fn || hl.quit) return;   // after the engine has shut down, nothing may run in it
  // nor before its runtime starts (a match ended while the game loads: malloc would abort it)
  if (typeof runtimeInitialized !== 'undefined' && !runtimeInitialized) return;
  const ptr = stringToNewUTF8(text + '\n');
  fn(ptr);
  if (Module._free) Module._free(ptr);
};
// The client's signs of network trouble so far (patch 11): prediction corrections and
// interpolation clamps; the latency checks compare them with a direct player's. And (patch 29) the
// times the client was put out of a server it didn't choose to leave: the server disconnected it,
// or the connection timed out
hl.netStats = () => {
  const fn = Module._Host_EmscriptenNetStat;
  // not before the engine's runtime starts (its functions abort then: a failed start's report would
  // replace the reason it failed with that)
  if (typeof runtimeInitialized !== 'undefined' && !runtimeInitialized) return null;
  const drops = Module._Host_EmscriptenDrops;
  return fn && !hl.quit ? { predictionErrors: fn(0), clamps: fn(1), drops: drops ? drops() : -1, response: hl.response() } : null;
};
/**
 * How the game answered its player (patch 30): the time from sending a command until the server's
 * answer to it came, each update's (median, p95, p99, in 10 ms steps: the step's top), and the
 * prediction corrections over 8, 32 and 64 units (a visible nudge, a jump back, a snap).
 */
hl.response = () => {
  const fn = Module._Host_EmscriptenResponse;
  if (!fn) return null;
  const h = [];
  for (let i = 0; i <= 100; i++) h.push(fn(i));
  const n = h.reduce((a, b) => a + b, 0);
  const at = (p) => {
    let k = 0;
    for (let i = 0; i <= 100; i++) { k += h[i]; if (k >= n * p) return i === 100 ? 1000 : (i + 1) * 10; }
    return 0;
  };
  // The mean from the steps' middles (5 ms, 15 ms...; the last step, a second or more, as a second):
  // finer than the 10 ms steps for comparing settings
  let sum = 0;
  for (let i = 0; i <= 100; i++) sum += h[i] * (i === 100 ? 1000 : i * 10 + 5);
  return { n, mean: n ? Math.round(sum / n * 10) / 10 : 0, median: n ? at(0.5) : 0, p95: n ? at(0.95) : 0, p99: n ? at(0.99) : 0,
    over8: fn(101), over32: fn(102), over64: fn(103) };
};
/** Drops so far (patch 29), or -1 when the engine can't say */
hl.drops = () => {
  const s = hl.netStats();
  return s && typeof s.drops === 'number' ? s.drops : -1;
};

// The map being played: the match's
function watchMap() {
  setInterval(() => {
    const fn = Module._Host_EmscriptenMapName;
    const m = matchId ? matchMap : fn ? UTF8ToString(fn()).toLowerCase() : '';
    if (m && m !== hl.map) {
      report.maps.push({ map: m, t: Math.round(performance.now() / 1000),
        heapMB: typeof wasmMemory !== 'undefined' && wasmMemory ? Math.round(wasmMemory.buffer.byteLength / 1048576) : -1 });
      if (report.maps.length > 200) report.maps.splice(0, 100);
    }
    hl.map = m;
    const inGame = Module._Host_EmscriptenInGame ? Module._Host_EmscriptenInGame() !== 0 : !!m;
    // A match: the game's own Disconnect (or a New Game or Load from its menu, a local server) takes
    // it out of the match: the page leaves it too ("Left the match"), so its place isn't held
    if (matchId && !match.done && !match.leaving && !hl.quit && Module._Host_EmscriptenClientState) {
      const cs = Module._Host_EmscriptenClientState();
      if (cs === 2 && !inGame) {
        match.inLevel = true;
        match.droppedAt = 0;
        match.refusedAt = 0;
        match.dropsSeen = hl.drops();
      } else if (cs === 1) {
        match.connecting = true;
        match.droppedAt = 0;
      } else if (match.inLevel && inGame) {
        hl.cmd('quit');   // a New Game or Load from its menu: a game of its own, not the match
      } else if (cs === 0 && (match.inLevel || match.connecting)) {
        // Out of the match: its own Disconnect, or the server dropped it (an error, a kick, a
        // timeout). A few seconds first: when the match itself ended, the gateway's reason comes
        // on the socket (matchOver), which says more. A drop the player didn't choose (patch 29
        // counts them) is never a quit: the page takes the game back in (rejoinSoon)
        if (!match.droppedAt) match.droppedAt = performance.now();
        else if (performance.now() - match.droppedAt > (match.inLevel ? 7000 : 3000)) {
          const dropped = hl.drops() > (match.dropsSeen || 0);
          const kick = hl.kick && performance.now() - hl.kick.at < 30000 ? hl.kick : null;
          hl.kick = null;
          if (match.inLevel && dropped && kick) rejoinSoon(kick);
          else if (match.reconnecting || (match.inLevel && dropped)) rejoinSoon();
          else if (!match.inLevel) {
            // Turned away before it was ever in, most often a full match: bots filling it keep
            // one place free and give up another only once a newcomer is in the game, so friends
            // joining together find it full for a few seconds. The page asks again for a minute
            if (!match.refusedAt) {
              match.refusedAt = performance.now();
              report.errors.push('turned away at ' + Math.round(performance.now() / 1000) + ' s');
            }
            if (performance.now() - match.refusedAt < 60000) {
              match.joinTries++;
              match.droppedAt = 0;
              hl.cmd('connect 10.0.0.1:27015');   // as the engine's +connect at the start
            } else matchOver('Could not join', "The match's server turned this player away (it may be full).", true);
          } else hl.cmd('quit');
        }
      }
    }
    // A match: joined once the player is in the level (the client active, in the game, not a menu)
    if (matchId && !match.joinMs && match.t0 && Module._Host_EmscriptenWantsMouse && Module._Host_EmscriptenWantsMouse()) {
      match.joinMs = performance.now() - match.t0;
    }
  }, 1000);
}

// ------------------------------------------------------------------ settings

// The game's config files (config.cfg: keys, mouse, crosshair; video.cfg and the like), which the
// engine writes to its game folder: kept on the gateway for a signed-in player, else in this browser
const SYNC_ROOT = '/rwdir/cstrike';
const STORE = BASE + 'store/';
// This page's store (the gateway knows whose: the player signed in when it opened)
const GAME_Q = 'game=' + GAME;
const storeUrl = (path) => STORE + path + '?' + GAME_Q;
const synced = new Map();     // path -> hash the gateway has (as far as this page knows)
const stored = new Set();     // paths on the gateway: deleted there when the game deletes them
const failed = new Map();     // path -> { hash, until }: uploads that failed, not retried before `until`
const uploading = new Map();  // path -> its PUT or DELETE in flight (one at a time per file)
const syncErrors = new Map(); // path -> why its last upload failed

function fnv(d) {
  let h = 0x811c9dc5;
  for (let i = 0; i < d.length; i++) h = Math.imul(h ^ d[i], 0x01000193) >>> 0;
  return h.toString(16).padStart(8, '0');
}

/** The files kept: path (relative to the game folder) -> file in the virtual file system. */
function syncedFiles() {
  const out = new Map();
  let names = [];
  try { names = FS.readdir(SYNC_ROOT); } catch (e) { return out; }
  for (const n of names) {
    if (/^[A-Za-z0-9_.-]{1,64}\.cfg$/.test(n) && FS.isFile(FS.stat(SYNC_ROOT + '/' + n).mode)) out.set(n, SYNC_ROOT + '/' + n);
  }
  return out;
}

// An anonymous player's settings: this browser's storage (cs.settings: file name -> text)
const LOCAL_MAX = 256 * 1024;
function restoreLocal() {
  let files = {};
  try { files = JSON.parse(ls('cs.settings') || '{}') || {}; } catch (e) { files = {}; }
  for (const [name, text] of Object.entries(files)) {
    if (!/^[A-Za-z0-9_.-]{1,64}\.cfg$/.test(name) || typeof text !== 'string') continue;
    let bytes = new TextEncoder().encode(text);
    if (name === 'config.cfg') bytes = repairConfig(bytes);
    put(SYNC_ROOT + '/' + name, bytes);
    synced.set(name, fnv(bytes));
    hl.sync.restored++;
  }
}
function syncLocal() {
  const files = {};
  let size = 0, changed = false;
  for (const [path, file] of syncedFiles()) {
    const h = fileHash(path, file);
    if (synced.get(path) !== h) changed = true;
    synced.set(path, h);
    const text = new TextDecoder().decode(FS.readFile(file));
    size += text.length;
    if (size <= LOCAL_MAX) files[path] = text;
  }
  if (changed) lsSet('cs.settings', JSON.stringify(files));
}
/** Keeps the settings: on the gateway, or in this browser. */
function saveSettings(keepalive) {
  if (!keepsFiles) {
    try { syncLocal(); } catch (e) { /* the file system is gone */ }
    return Promise.resolve();
  }
  return syncToGateway(keepalive);
}

// Each file's hash as last read, by modification time and size: a sync reads and hashes only the
// files that changed
const hashes = new Map();   // path -> { key, hash }
function fileHash(path, file) {
  const st = FS.stat(file);
  const key = (+st.mtime) + ':' + st.size;
  const h = hashes.get(path);
  if (h && h.key === key) return h.hash;
  const hash = fnv(FS.readFile(file));
  hashes.set(path, { key, hash });
  return hash;
}

/**
 * A config saved by an earlier version, when default.cfg wasn't run, has no movement keys and starts
 * with unbindall, which would clear the defaults again: that line goes, the player's binds stay.
 */
function repairConfig(bytes) {
  const text = new TextDecoder().decode(bytes);
  const letterBinds = /^bind\s+"?[a-z]"?\s/im.test(text);   // the defaults bind many letters (WASD ...)
  if (letterBinds || !/^unbindall/m.test(text)) return bytes;
  return new TextEncoder().encode(text.replace(/^unbindall\s*$/m, '// unbindall (removed: saved without the default key bindings)'));
}

/**
 * A store request, tried again on a network error, a 5xx (the gateway restarting) or no answer in
 * 30 s: up to 4 times.
 */
async function storeFetch(url) {
  for (let attempt = 0; ; attempt++) {
    let r = null;
    const ctl = new AbortController();
    const timer = setTimeout(() => ctl.abort(), 30000);
    try {
      r = await fetch(url, { cache: 'no-store', signal: ctl.signal });
      if (r.status < 500) {
        // the body too, within the time (a stalled transfer would hold the start for good)
        const body = new Uint8Array(await r.arrayBuffer());
        return { ok: r.ok, status: r.status, json: async () => JSON.parse(new TextDecoder().decode(body)), arrayBuffer: async () => body.buffer };
      }
    } catch (e) {
      r = null;
      if (attempt >= 3) throw new Error('The gateway did not answer (' + (e.name === 'AbortError' ? 'timed out' : e.message) + '). Reload to try again.');
    } finally {
      clearTimeout(timer);
    }
    if (r && attempt >= 3) return r;
    await new Promise(res => setTimeout(res, 1000 * 2 ** attempt));
  }
}

async function restoreFromGateway() {
  const r = await storeFetch(storeUrl(''));
  if (stopReason(r.status) === 'signedOut') throw new Error('You signed out on the start page. Join the match from there again.');
  if (r.status === 401) throw new Error('The play password is needed: enter it on the start page, then join the match again.');
  if (!r.ok) {
    const j = await r.json().catch(() => ({}));
    throw new Error((j.error || 'The gateway could not list your settings (HTTP ' + r.status + ').') + ' Reload to try again.');
  }
  // Every file or none: a game started without the player's config would write its defaults
  // over it at the first sync
  for (const [path, info] of Object.entries(await r.json())) {
    const f = await storeFetch(storeUrl(path));
    if (!f.ok) throw new Error('Your settings could not be loaded from the gateway (' + path + ': HTTP ' + f.status + '). Reload to try again.');
    let bytes = new Uint8Array(await f.arrayBuffer());
    if (path === 'config.cfg') bytes = repairConfig(bytes);
    const file = SYNC_ROOT + '/' + path;
    put(file, bytes);
    synced.set(path, path === 'config.cfg' ? fnv(bytes) === info.hash ? info.hash : '' : info.hash);
    stored.add(path);
    hl.sync.restored++;
  }
}

async function syncToGateway(keepalive) {
  act.syncs++;
  act.syncing++;
  try {
    await syncFiles(keepalive);
  } finally {
    act.syncing--;
  }
}

/** One request per file at a time (two PUTs of a file could finish out of order and leave the older). */
function track(path, promise) {
  const p = promise.finally(() => { if (uploading.get(path) === p) uploading.delete(path); });
  uploading.set(path, p);
  return p;
}

function showSyncError() {
  hl.syncError = syncErrors.size ? syncErrors.values().next().value : '';
}

async function syncFiles(keepalive) {
  if (hl.stopped || storeOff) return;
  const files = syncedFiles();
  const jobs = [];
  for (const [path, file] of files) {
    if (uploading.has(path)) continue;   // the next sync looks again
    const h = fileHash(path, file);
    if (synced.get(path) === h) continue;
    const f = failed.get(path);
    if (f && f.hash === h && performance.now() < f.until) continue;   // failed lately: not every 3 s
    const data = FS.readFile(file);
    synced.set(path, h);
    hl.sync.up++;
    jobs.push(track(path, fetch(storeUrl(path), { method: 'PUT', body: data, keepalive: keepalive && data.length < 60000 })
      .then(async r => {
        if (stopReason(r.status)) stopGame(stopReason(r.status));
        if (!r.ok) {
          const j = await r.json().catch(() => ({}));
          throw Object.assign(new Error(j.error || 'HTTP ' + r.status), { status: r.status });
        }
        failed.delete(path);
        stored.add(path);
        syncErrors.delete(path);
        showSyncError();
      })
      .catch((e) => {
        hl.sync.errors++;
        if (synced.get(path) === h) synced.delete(path);
        // full or too big: tried again when the file changes; anything else in 30 s
        failed.set(path, { hash: h, until: e.status === 507 || e.status === 413 ? Infinity : performance.now() + 30000 });
        syncErrors.set(path, e.status === 401 ? 'The play password changed: settings are not reaching the gateway'
          : e.status ? e.message : 'The gateway can\'t be reached: settings are kept in this tab for now');
        showSyncError();
      })));
  }
  // Files the game deleted: deleted on the gateway too (kept to try again until it answers)
  for (const path of new Set([...synced.keys(), ...stored])) {
    if (files.has(path) || uploading.has(path)) continue;
    const h = synced.get(path);
    synced.delete(path);
    hashes.delete(path);
    failed.delete(path);
    jobs.push(track(path, fetch(storeUrl(path), { method: 'DELETE', keepalive })
      .then(r => {
        if (stopReason(r.status)) stopGame(stopReason(r.status));
        if (!r.ok && r.status !== 404) throw new Error('HTTP ' + r.status);
        stored.delete(path);
        syncErrors.delete(path);
        hl.sync.deleted++;
      })
      .catch(() => {
        hl.sync.errors++;
        stored.add(path);   // the next sync tries again
        if (h && !synced.has(path)) synced.set(path, h);
      })));
  }
  await Promise.all(jobs);
}

function startSync() {
  setInterval(() => {
    if (hl.quit || hl.stopped) return;
    hl.cmd('host_writeconfig');
    setTimeout(() => saveSettings(false), 250);
  }, 5000);
  addEventListener('pagehide', () => saveSettings(true));
}

function beatBody(extra) {
  return JSON.stringify(Object.assign({
    map: hl.map || matchMap, match: matchId, name: matchName || askedName, ping: Math.round(match.rtt || 0),
    status: load.phase === 'name' ? 'Choosing a name' : load.phase === 'error' ? 'Could not start'
      : load.phase !== 'playing' ? 'Loading ' + loadPct() + '%' : wait ? 'Loading ' + wait.map : 'Playing',
    fps: Math.round(hl.fps || 0), data: hl.dataBytes,
    stalls: Module.csdiag ? Module.csdiag.stalls.count : 0,
  }, extra || {}));
}

function heartbeat() {
  // A closed page isn't playing (its match place is free)
  if (hl.stopped || hl.quit || match.done || saidLeft) return;
  fetch(BASE + 'heartbeat', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: beatBody(),
    keepalive: true,
  }).then(r => {
    if (stopReason(r.status)) stopGame(stopReason(r.status));
    return r.ok ? r.json() : null;
  }).then(j => { if (j) hl.shared = !!j.shared; }).catch(() => {});
}

// The page's last report: it left the match (Leave, the game's Quit, an error) or the tab is
// closing. The Players card shows it gone at once, not when its reports stop coming. A beacon,
// which the browser still sends as the page unloads
let saidLeft = false;
function sayLeft() {
  if (saidLeft || !beating) return;
  saidLeft = true;
  const body = beatBody({ left: 1 });
  try {
    if (navigator.sendBeacon && navigator.sendBeacon(BASE + 'heartbeat', new Blob([body], { type: 'application/json' }))) return;
  } catch (e) { /* refused: the fetch below */ }
  fetch(BASE + 'heartbeat', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body, keepalive: true }).catch(() => {});
}
addEventListener('pagehide', (e) => { CsPacks.announceEnded(); if (!e.persisted) sayLeft(); });

// ------------------------------------------------------------------ bar buttons

const audioContexts = new Set();
{
  const AC = window.AudioContext || window.webkitAudioContext;
  if (AC) {
    window.AudioContext = class extends AC {
      constructor(...a) { super(...a); audioContexts.add(this); }
      resume() { return silent() ? Promise.resolve() : super.resume(); }
    };
  }
}
let muted = ls('cs.muted') === '1';
// Sound off, or the page hidden (a hidden match plays on, silently: a player who looks away doesn't
// hear it, and the browser would keep an audible page's timers at full rate for nothing)
const silent = () => muted || document.hidden;
function applySound() {
  $('btnSound').textContent = muted ? '[Sound: Off]' : '[Sound: On]';
  for (const c of audioContexts) (silent() ? c.suspend() : c.resume()).catch(() => {});
}
document.addEventListener('visibilitychange', applySound);
$('btnSound').addEventListener('click', () => { muted = !muted; lsSet('cs.muted', muted ? '1' : '0'); applySound(); $('canvas').focus(); });
setInterval(() => { if (silent()) applySound(); }, 2000);   // contexts the engine makes later
applySound();
$('btnFull').addEventListener('click', async () => {
  if (document.fullscreenElement) { document.exitFullscreen(); return; }
  try {
    await $('stage').requestFullscreen();
    if (navigator.keyboard && navigator.keyboard.lock) navigator.keyboard.lock().catch(() => {});
  } catch (e) { /* refused */ }
  $('canvas').focus();
});
// Leave: out of the match (the server frees the player's place at once; the match goes on: its
// host or the admin ends it), back to the start page's own tab when it opened this one, else here
$('btnLeave').addEventListener('click', () => {
  if (load.phase !== 'playing' || hl.quit || hl.stopped) return;
  backToStart();
});
// Ctrl is Duck: the first time it's held in a window (not full screen), a reminder that a
// window's Ctrl+W closes the tab and [Fullscreen] keeps it in the game
{
  let shown = false;
  window.addEventListener('keydown', (e) => {
    if (shown || e.key !== 'Control' || document.fullscreenElement || load.phase !== 'playing') return;
    shown = true;
    const t = document.createElement('div');
    t.className = 'toast';
    t.textContent = CTRL_TIP;
    $('stage').appendChild(t);
    setTimeout(() => t.remove(), 6000);
  }, true);
}

// The mouse: the game wants it captured (pointer lock) while in a level, but the browser lets it go
// when the page loses focus (another window, another tab, Esc). Until the player clicks the game
// again, a hint says so; that click only captures the mouse (it doesn't reach the game, where it
// would fire). In its menu and console the game lets the mouse go on purpose: no hint then
{
  const hint = document.createElement('div');
  hint.id = 'mouseHint';
  hint.textContent = 'Click to capture the mouse';
  hint.style.cssText = 'position:absolute;left:50%;top:50%;transform:translate(-50%,-50%);display:none;'
    + 'background:rgba(0,0,0,.7);border:1px solid #5b8fc7;color:#d8e6f4;padding:10px 18px;font-size:13px;'
    + 'letter-spacing:2px;text-transform:uppercase;pointer-events:none;z-index:5';
  $('stage').appendChild(hint);
  const wantsMouse = () => load.phase === 'playing' && !hl.stopped && !hl.quit && !document.hidden && !wait
    && !!Module._Host_EmscriptenWantsMouse && Module._Host_EmscriptenWantsMouse() !== 0;
  const showHint = () => { hint.style.display = wantsMouse() && !document.pointerLockElement ? 'block' : 'none'; };
  document.addEventListener('pointerlockchange', () => { lockErrors = 0; showHint(); });
  setInterval(showHint, 250);   // the game takes or lets go of the mouse as menus open and close
  // Where the browser refuses pointer lock again and again (some embedded pages), clicks go to the game
  let lockErrors = 0;
  document.addEventListener('pointerlockerror', () => { lockErrors++; });
  window.addEventListener('mousedown', (e) => {
    if (e.target !== $('canvas') || document.pointerLockElement || !wantsMouse() || lockErrors >= 3) return;
    e.stopImmediatePropagation();
    e.preventDefault();
    $('canvas').focus();
    try {
      const p = $('canvas').requestPointerLock();
      if (p && p.catch) p.catch(() => {});   // too soon after Esc: the next click
    } catch (x) { /* the next click */ }
  }, true);
}

// ------------------------------------------------------------------ the engine

const canvas = $('canvas');
countFrames(canvas);

// The picture's size. The engine's window (SDL) takes the canvas's size on the page times the
// browser's devicePixelRatio, and follows it when the browser window resizes: Native draws one game
// pixel per screen pixel (3840x2160 on a 4K screen at Windows' 150% or 200% as at 100%). Half tells
// it a ratio half the screen's, so it draws a quarter of the pixels, stretched.
//
// The canvas's size on the page is a whole number of CSS pixels that is also a whole number of screen
// pixels (an even number at 150%), at most a few pixels short of the stage: the engine's buffer is
// then exactly the screen pixels it covers, not one row more or less, which the browser would
// stretch, blurring the whole picture.
const half = q.get('res') === 'half';
const dprProp = Object.getOwnPropertyDescriptor(window, 'devicePixelRatio')
  || Object.getOwnPropertyDescriptor(Window.prototype, 'devicePixelRatio');
const screenRatio = () => (dprProp && dprProp.get && dprProp.get.call(window)) || 1;
if (half) {
  try {
    Object.defineProperty(window, 'devicePixelRatio', { configurable: true, get: () => screenRatio() / 2 });
  } catch (e) { /* Native then */ }
}
function fitCanvas() {
  const r = $('stage').getBoundingClientRect(), dpr = screenRatio();
  const whole = (v) => {
    for (let n = Math.floor(v); n > v - 8 && n > 0; n--) if (Math.abs(n * dpr - Math.round(n * dpr)) < 1e-3) return n;
    return Math.floor(v);
  };
  const w = Math.max(320, whole(r.width)) + 'px', h = Math.max(240, whole(r.height)) + 'px';
  if (canvas.style.width !== w || canvas.style.height !== h) { canvas.style.width = w; canvas.style.height = h; }
}
fitCanvas();
// The game's size in pixels (the status bar, the HUD's scale) from the canvas the engine sized
function sizeKnown() {
  if (!canvas.width || canvas.width < 2 || (canvas.width === hl.width && canvas.height === hl.height)) return;
  hl.width = canvas.width;
  hl.height = canvas.height;
  if (load.phase === 'playing' && !hl.quit && !hl.stopped) retuneHud(hl.width, hl.height);
}
// A resize while playing (the window, full screen, another screen): this listener runs before the
// engine's own (added as it starts), which reads the canvas's new size. The HUD takes its scale when
// the engine tells it of a new size, which happens in the engine's next frame before any console
// command, so when the new size needs other HUD settings they go first, and the engine hears of the
// resize a moment later (its frames meanwhile are the old size, stretched).
let resizeForEngine = false;
addEventListener('resize', (e) => {
  if (resizeForEngine) return;
  fitCanvas();
  if (load.phase === 'playing' && !hl.quit && !hl.stopped) {
    const k = screenRatio() * (half ? 0.5 : 1);
    const w = Math.floor(parseFloat(canvas.style.width) * k + 1e-6), h = Math.floor(parseFloat(canvas.style.height) * k + 1e-6);
    if ((w !== hl.width || h !== hl.height) && hudTuning(w, h) !== hl.hudTuning) {
      e.stopImmediatePropagation();
      hl.width = w;
      hl.height = h;
      retuneHud(w, h);
      setTimeout(() => {
        resizeForEngine = true;
        try { dispatchEvent(new Event('resize')); } finally { resizeForEngine = false; }
        sizeKnown();
      }, 100);
      return;
    }
  }
  setTimeout(sizeKnown, 0);
});
// A new devicePixelRatio (the window moved to another screen, or the browser's zoom) doesn't
// always resize the window: then the engine is told as if it had
{
  let mq = null;
  const watch = () => {
    if (mq) mq.removeEventListener('change', changed);
    mq = matchMedia(`(resolution: ${screenRatio()}dppx)`);
    mq.addEventListener('change', changed);
  };
  const changed = () => { watch(); dispatchEvent(new Event('resize')); };
  watch();
}
{
  const r = canvas.getBoundingClientRect(), k = half ? 0.5 : 1;
  hl.width = Math.round(r.width * screenRatio() * k);
  hl.height = Math.round(r.height * screenRatio() * k);
}
// -game cstrike: Counter-Strike, on top of Half-Life's valve folder
// -vao: WebGL needs vertex arrays in buffers; scr_drawversion 0: no engine version text over the
// game (it shows for a few seconds after each map load otherwise)
// +exec default.cfg: the base key bindings; on Steam an existing config.cfg holds them, which a new
// player doesn't have yet. The player's own config.cfg runs after it and keeps their changes
// +exec browser-binds.cfg: Counter-Strike's own default keys on top (the buy menu on B, the radio on
// Z, X and C, Duck on Ctrl...; from the gateway, which reads cstrike/gfx/shell/kb_def.lst)
const args = ['-game', 'cstrike', '-vao', '-windowed', '-width', String(parseInt(canvas.style.width, 10)),
  '-height', String(parseInt(canvas.style.height, 10)), '+scr_drawversion', '0',
  '+exec', 'default.cfg', '+exec', 'browser-binds.cfg'];
if (q.get('dev')) args.push('-dev', String(Number(q.get('dev')) || 1));   // troubleshooting: engine output in the console
// (the name comes from the gateway with the ticket, so +name is set as the engine starts, in preRun)
args.push('-noip6', '+connect', '10.0.0.1:27015');   // the match's network is IPv4

var Module = {
  canvas,
  arguments: args,
  print: (s) => { act.prints++; act.lastPrint = s; hl.log.push(s); if (hl.log.length > 300) hl.log.shift(); noticeKick(s); console.log(s); },
  onExit: (code) => quitted(code),
  printErr: (s) => {
    if (/^program exited \(with status: (-?\d+)\)/.test(s)) quitted(Number(RegExp.$1));
    // The engine looks for two libraries this page leaves out on purpose, and goes on without them:
    // the server's game code (matches run on the gateway) and Valve's VGUI library. Nothing is
    // fetched for them (the loader can't fetch a library while the engine waits), so their
    // "error loading dynamic library" lines say nothing worth showing
    if (/^error loading dynamic library (dlls\/cs_emscripten_wasm32|vgui)\.so: /.test(s)) return;
    act.prints++; act.lastPrint = s; hl.log.push(s); if (hl.log.length > 300) hl.log.shift(); console.warn(s); },
  hlActivity: act,   // shared with csdiag.js
  hlSend: (body) => hlSend(body),
  instantiateWasm: instantiateEngine,
  hlDataReady: dataReady,   // patch 07's data gate
  hlNet: matchNet,          // patch 09: the match's network
  hlDataKnown: dataKnown,
  preRun: [() => {
    ENV.XASH3D_BASEDIR = '/rwdir';
    ENV.XASH3D_RODIR = '/rodir';
    ENV.LD_LIBRARY_PATH = '/';
    addRunDependency('hl-data');
    loadAll().then(() => removeRunDependency('hl-data'), fail);
  }],
  onAbort: (what) => (load.phase === 'playing' ? crashed(String(what)) : fail(new Error('The game stopped: ' + what))),
};
window.addEventListener('error', (e) => {
  if (load.phase !== 'playing') { if (load.phase !== 'ended') fail(e.error || new Error(e.message)); return; }
  // While playing: an error from the engine (a trap stops its frames); the page's own are logged only
  if ((typeof WebAssembly !== 'undefined' && e.error instanceof WebAssembly.RuntimeError) || /xash\.js/.test(e.filename || '')) {
    crashed(e.error && e.error.message ? e.error.message : String(e.message));
  }
});
