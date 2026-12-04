// Copyright (C) 2026 Mike Dillmann (DivCurl)
// GNU General Public License v3 or later; see LICENSE.
//
// M0 test loader: fetches the engine's side modules, cs16-client's game libraries and one
// uncompressed zip of game data, writes them into the engine's virtual file system before main()
// runs, and keeps some numbers for the test driver (window.hl). The game is started with
// -game cstrike.
//
// Query string: ?args=-dev 2 +map de_dust2 (engine arguments; default: none, the menu)
//               &data=NAME (the test data zip, NAME.zip; default cstrike-m0)
//               &ref=gles3compat|soft
'use strict';

const q = new URLSearchParams(location.search);
const hl = window.hl = {
  log: [], t0: performance.now(), dataMs: 0, dataBytes: 0, firstFrameMs: 0, frames: 0,
  libs: {}, missing: [],
};

function status(s) { document.getElementById('status').textContent = s; }
function out(s) { hl.log.push(s); if (hl.log.length > 5000) hl.log.shift(); console.log(s); }

// Engine side modules: file in the build -> every name the engine might ask for
const ENGINE_LIBS = {
  'filesystem_stdio.wasm': ['/filesystem_stdio.so', '/filesystem_stdio.wasm'],
  'libref_gles3compat.wasm': ['/libref_gles3compat.so', '/libref_gles3compat.wasm', '/ref_gles3compat.so'],
};
// Game libraries (cs16-client: its client, the server from ReGameDLL_CS, and its menu, which holds
// the team and buy menus): separate files, loaded by the engine from the game folder
const GAME_LIBS = {
  'cs_emscripten_wasm32.wasm': ['/rodir/cstrike/dlls/cs_emscripten_wasm32.so'],
  'client_emscripten_wasm32.wasm': ['/rodir/cstrike/cl_dlls/client_emscripten_wasm32.so'],
  'menu_emscripten_wasm32.wasm': ['/rodir/cstrike/cl_dlls/menu_emscripten_wasm32.so', '/libmenu.so'],
};

// ?base=PATH: where the libraries and data are, for a page in a subfolder (a comparison build)
const BASE = q.get('base') || '';

async function fetchBytes(url) {
  const r = await fetch(BASE + url);
  if (!r.ok) throw new Error(url + ': HTTP ' + r.status);
  return new Uint8Array(await r.arrayBuffer());
}

function mkdirs(path) {
  let cur = '';
  for (const part of path.split('/').slice(1, -1)) {
    cur += '/' + part;
    try { FS.mkdir(cur); } catch (e) { /* exists */ }
  }
}

function put(path, bytes) { mkdirs(path); FS.writeFile(path, bytes); }

// Stored (uncompressed) zip: read the central directory, write each file's bytes
function unzipStored(buf, root) {
  const dv = new DataView(buf.buffer, buf.byteOffset, buf.byteLength);
  let eocd = buf.length - 22;
  while (eocd >= 0 && dv.getUint32(eocd, true) !== 0x06054b50) eocd--;
  if (eocd < 0) throw new Error('not a zip');
  const count = dv.getUint16(eocd + 10, true);
  let p = dv.getUint32(eocd + 16, true);
  const dec = new TextDecoder();
  let files = 0;
  for (let i = 0; i < count; i++) {
    if (dv.getUint32(p, true) !== 0x02014b50) throw new Error('bad central directory');
    const method = dv.getUint16(p + 10, true), size = dv.getUint32(p + 24, true);
    const nameLen = dv.getUint16(p + 28, true), extraLen = dv.getUint16(p + 30, true);
    const commentLen = dv.getUint16(p + 32, true), local = dv.getUint32(p + 42, true);
    const name = dec.decode(buf.subarray(p + 46, p + 46 + nameLen));
    p += 46 + nameLen + extraLen + commentLen;
    if (name.endsWith('/')) continue;
    if (method !== 0) throw new Error(name + ': compressed entries are not supported');
    const start = local + 30 + dv.getUint16(local + 26, true) + dv.getUint16(local + 28, true);
    // ?latewads=1: hold the big texture archives back (hl.addWads() adds them later); decals,
    // fonts and gfx stay (HUD, console)
    if (q.has('latewads') && /^cstrike\/(cstrike|de_[a-z]+|cs_[a-z0-9]+)\.wad$/i.test(name)) {
      hl.heldWads.push([root + '/' + name, buf.subarray(start, start + size)]);
      continue;
    }
    if (hl.heldFiles && hl.heldFiles.has(name)) continue;
    put(root + '/' + name, buf.subarray(start, start + size));
    files++;
  }
  return files;
}

// ------------------------------------------------------------------ packs mode (?packs=1)
// The game data as the browser gets it from the gateway: the packs in build/site/packs/
// (make-pack-test.py), one archive per game folder, mounted as pak_NAME.pk3 in that folder. At start
// only the start packs and those the map needs (?map=, else the +map argument); the rest come through
// the data gate (patch 07 for the server's map command, patch 22 for the client's resource check),
// which fetches what's missing, has the engine rescan and runs its command again.
// Test switches: &holdclient=PACK,... leaves those packs out at start and lets only the client's gate
// wait for them (the server side passes, as a match's server on the gateway has its data);
// &packdelay=S delays their fetch; &nohold=1 answers the client's gate at once (no wait: the control).
const packs = hl.packs = { index: null, mounted: new Set(), bytes: 0, log: [], waits: 0 };
const holdClient = new Set((q.get('holdclient') || '').split(',').filter(Boolean));
function packLog(s) { packs.log.push(Math.round(performance.now()) + ' ms ' + s); out('packs: ' + s); }

async function mountPack(name) {
  if (packs.mounted.has(name)) return;
  const info = packs.index.packs.find(p => p.name === name);
  if (!info) throw new Error('no pack ' + name);
  for (const game of Object.keys(info.parts)) {
    const bytes = await fetchBytes('packs/' + name + '.' + game + '.pk3');
    put('/rodir/' + game + '/pak_' + name + '.pk3', bytes);
    packs.bytes += bytes.length;
  }
  packs.mounted.add(name);
  packLog('mounted ' + name);
}

function needsFor(map) {
  const ix = packs.index;
  if (!Object.prototype.hasOwnProperty.call(ix.maps, map)) return null;   // unknown: the engine says so
  return ix.needs[map] || ix.packs.map(p => p.name).filter(n => n !== 'music');
}

function dataReady(kind, name, retry) {
  if (!packs.index) return true;
  const map = String(name).toLowerCase(), client = retry === 'cl_dataready';
  const need = needsFor(map);
  if (!need) return true;
  if (client && q.has('nohold')) { packLog('client gate for ' + map + ': answered at once (nohold)'); return true; }
  const missing = need.filter(n => !packs.mounted.has(n) && (client || !holdClient.has(n)));
  if (!missing.length) { packLog((client ? 'client' : 'server') + ' gate for ' + map + ': ready'); return true; }
  packs.waits++;
  packLog((client ? 'client' : 'server') + ' gate for ' + map + ': waits for ' + missing.join(' '));
  const delay = client ? Number(q.get('packdelay') || 0) * 1000 : 0;
  setTimeout(async () => {
    for (const n of missing) await mountPack(n);
    packLog('rescan, then ' + retry);
    hl.cmd('fs_rescan\n' + retry);
  }, delay);
  return false;
}

async function loadPacks() {
  packs.index = JSON.parse(new TextDecoder().decode(await fetchBytes('packs/index.json')));
  const map = (q.get('map') || (args[args.indexOf('+map') + 1] || '')).toLowerCase();
  const need = needsFor(map) || [];
  const first = packs.index.packs.map(p => p.name)
    .filter(n => (packs.index.start.includes(n) || need.includes(n)) && !holdClient.has(n));
  unzipStored(await fetchBytes('packs/loose.zip'), '/rodir');
  put('/rodir/cstrike/extras.pk3', await fetchBytes('packs/extras.pk3'));
  for (const n of first) await mountPack(n);
  packLog('start: ' + first.join(' ') + ' (' + (packs.bytes / 1e6).toFixed(1) + ' MB) for ' + (map || 'the menu'));
}

async function loadAll() {
  const t = performance.now();
  status('downloading');
  const libNames = [...Object.keys(ENGINE_LIBS), ...Object.keys(GAME_LIBS)];
  const [libs, data] = await Promise.all([
    Promise.all(libNames.map(n => fetchBytes(n))),
    q.has('packs') ? loadPacks().then(() => null) : fetchBytes((q.get('data') || 'cstrike-m0') + '.zip'),
  ]);
  hl.dataBytes = (data ? data.length : packs.bytes) + libs.reduce((s, b) => s + b.length, 0);
  libNames.forEach((n, i) => {
    hl.libs[n] = libs[i].length;
    for (const path of (ENGINE_LIBS[n] || GAME_LIBS[n])) put(path, libs[i]);
  });
  try { FS.mkdir('/rwdir'); } catch (e) { /* exists */ }
  // The bots write the navigation file they generate for a map into maps/ under the writable game
  // folder with a plain creat(), which fails where the folder is missing
  mkdirs('/rwdir/cstrike/maps/x');
  // A demo for timedemo/playdemo (?demo=NAME fetches NAME.dem into the game folder)
  if (q.get('demo')) put('/rodir/cstrike/' + q.get('demo') + '.dem', await fetchBytes(q.get('demo') + '.dem'));
  // ?holdpack=NAME: leave that pack's files out of the loose data (hl.addPack() mounts pak_NAME.pk3)
  if (q.get('holdpack')) hl.heldFiles = new Set(JSON.parse(new TextDecoder().decode(await fetchBytes('pak_' + q.get('holdpack') + '.json'))));
  if (data) hl.files = unzipStored(data, '/rodir');
  await restoreFromGateway();
  hl.dataMs = Math.round(performance.now() - t);
  status('starting');
}

// Presented frames: animation frames in which the engine drew something (the menu doesn't clear
// the screen, so draw calls are the signal). The canvas gets no alpha channel: the engine draws
// with alpha 0 in places, which the page would show as transparent.
function countFrames(canvas) {
  const orig = canvas.getContext;
  let draws = 0, seen = 0;
  canvas.getContext = function (type, attrs) {
    const ctx = orig.call(this, type, Object.assign({}, attrs, { alpha: false, preserveDrawingBuffer: q.has('preserve') }));
    if (ctx && !ctx.__hlWrapped && typeof ctx.drawArrays === 'function') {
      for (const fn of ['drawArrays', 'drawElements']) {
        const f = ctx[fn].bind(ctx);
        ctx[fn] = (...a) => { draws++; return f(...a); };
      }
      ctx.__hlWrapped = true;
      if (q.has('glcheck')) traceGlErrors(ctx);
      hl.context = type;
    }
    return ctx;
  };
  const tick = () => {
    if (draws !== seen) {
      seen = draws;
      hl.frames++;
      if (!hl.firstFrameMs) hl.firstFrameMs = Math.round(performance.now() - hl.t0);
    }
    hl.draws = draws;
    requestAnimationFrame(tick);
  };
  requestAnimationFrame(tick);
}

// ?glcheck=1: find which WebGL call raises an error. Every call is followed by getError; the first
// few errors of each call and arguments are logged (hl.glErrors) with the call's arguments and a
// stack. The engine's own error checks then see none (the error was taken here). Slow: tests only.
const GL_NAMES = {};
function traceGlErrors(ctx) {
  for (const k in ctx) if (typeof ctx[k] === 'number' && /^[A-Z0-9_]+$/.test(k)) (GL_NAMES[ctx[k]] ||= []).push(k);
  const name = (v) => typeof v === 'number' && GL_NAMES[v] && v > 0x100 ? GL_NAMES[v].join('|') : v;
  hl.glErrors = [];
  const seen = new Map();
  const getError = ctx.getError.bind(ctx);
  for (const fn of Object.getOwnPropertyNames(Object.getPrototypeOf(ctx))) {
    if (fn === 'getError' || typeof ctx[fn] !== 'function') continue;
    const f = ctx[fn].bind(ctx);
    ctx[fn] = (...a) => {
      const r = f(...a);
      const e = getError();
      if (e) {
        const args = a.map(v => (v && typeof v === 'object') ? (v.constructor && v.constructor.name) : name(v));
        const key = fn + '(' + args.join(',') + ')';
        const n = (seen.get(key) || 0) + 1;
        seen.set(key, n);
        if (n <= 3) {
          const line = `GL ${GL_NAMES[e] ? GL_NAMES[e][0] : e} from ${key} (#${n})`;
          hl.glErrors.push(line + '\n' + new Error().stack.split('\n').slice(2, 9).join('\n'));
          out(line);
        }
      }
      return r;
    };
  }
}

// Frame rate over a window: hl.fps(seconds) resolves to frames per second
hl.fps = (seconds) => new Promise(res => {
  const f0 = hl.frames, t0 = performance.now();
  setTimeout(() => res(Math.round((hl.frames - f0) * 10000 / (performance.now() - t0)) / 10), seconds * 1000);
});

// Late WADs (M0.4 test): write the held-back WADs and have the engine rescan its search paths
hl.heldWads = [];
hl.addWads = () => {
  for (const [path, bytes] of hl.heldWads) put(path, bytes);
  const n = hl.heldWads.length;
  hl.heldWads = [];
  hl.cmd('fs_rescan');
  return n + ' WADs added, fs_rescan';
};

// Progressive data (M0.4 test): fetch a pack, put it in the game folder, rescan
hl.addPack = async (name) => {
  put('/rodir/cstrike/pak_' + name + '.pk3', await fetchBytes('pak_' + name + '.pk3'));
  hl.cmd('fs_rescan');
  return 'pak_' + name + '.pk3 added, fs_rescan';
};

// Run a console command (Cbuf_AddText is on the engine's export list; it copies the text, so the
// few bytes allocated here are a small leak per call)
hl.cmd = (text) => {
  const fn = Module._Cbuf_AddText || (typeof _Cbuf_AddText !== 'undefined' && _Cbuf_AddText);
  if (!fn) return 'Cbuf_AddText not exported';
  fn(stringToNewUTF8(text + '\n'));
  return 'ok';
};

// Saves and settings on the gateway, per player (?player=ID, else a random id kept in this
// browser). Restored into the writable folder before the engine starts; every few seconds the
// engine writes its config and changed files are uploaded (deleted ones removed). Only real saves
// and the top-level .cfg files.
const PLAYER = q.get('player') || localStorage.getItem('hl.player') || (() => {
  const id = crypto.randomUUID();
  localStorage.setItem('hl.player', id);
  return id;
})();
const SYNC_ROOT = '/rwdir/cstrike';
const STORE = '/store/' + PLAYER + '/';
const synced = new Map();                 // path -> hash last stored on the gateway
hl.sync = { player: PLAYER, restored: 0, up: 0, bytesUp: 0, deleted: 0, errors: 0, last: 0 };

function fnv(d) {
  let h = 0x811c9dc5;
  for (let i = 0; i < d.length; i++) h = Math.imul(h ^ d[i], 0x01000193) >>> 0;
  return h.toString(16).padStart(8, '0');
}

function syncedFiles() {
  const out = new Map();
  const add = (rel) => { out.set(rel, FS.readFile(SYNC_ROOT + '/' + rel)); };
  let names = [];
  try { names = FS.readdir(SYNC_ROOT); } catch (e) { return out; }
  for (const n of names) {
    if (n.endsWith('.cfg') && FS.isFile(FS.stat(SYNC_ROOT + '/' + n).mode)) add(n);
  }
  try {
    for (const n of FS.readdir(SYNC_ROOT + '/save')) {
      if (/\.(sav|tga|bmp|png)$/i.test(n)) add('save/' + n);
    }
  } catch (e) { /* no saves yet */ }
  return out;
}

async function restoreFromGateway() {
  const r = await fetch(STORE);
  if (!r.ok) return;
  for (const [path, info] of Object.entries(await r.json())) {
    const f = await fetch(STORE + path);
    if (!f.ok) continue;
    put(SYNC_ROOT + '/' + path, new Uint8Array(await f.arrayBuffer()));
    synced.set(path, info.hash);
    hl.sync.restored++;
  }
}

async function syncToGateway(keepalive) {
  const files = syncedFiles();
  const jobs = [];
  for (const [path, data] of files) {
    const h = fnv(data);
    if (synced.get(path) === h) continue;
    synced.set(path, h);
    hl.sync.up++;
    hl.sync.bytesUp += data.length;
    jobs.push(fetch(STORE + path, { method: 'PUT', body: data, keepalive }).then(r => { if (!r.ok) throw r.status; })
      .catch(() => { hl.sync.errors++; synced.delete(path); }));
  }
  for (const path of [...synced.keys()]) {
    if (files.has(path)) continue;
    synced.delete(path);
    hl.sync.deleted++;
    jobs.push(fetch(STORE + path, { method: 'DELETE', keepalive }).catch(() => hl.sync.errors++));
  }
  hl.sync.last = Math.round(performance.now());
  await Promise.all(jobs);
}

function startSync() {
  setInterval(() => {
    hl.cmd('host_writeconfig');
    setTimeout(() => syncToGateway(false), 250);       // after the engine's next frames wrote it
  }, 3000);
  // A closing tab: upload what changed since the last round (saves are usually there already)
  addEventListener('pagehide', () => syncToGateway(true));
}

// Proof recordings: the canvas and the game's sound into one WebM. Every audio node the engine
// connects to the speakers is also connected to a stream the recorder takes.
const audioTaps = new Map();
const connect = AudioNode.prototype.connect;
AudioNode.prototype.connect = function (target, ...rest) {
  const r = connect.call(this, target, ...rest);
  if (target instanceof AudioDestinationNode) {
    let tap = audioTaps.get(target.context);
    if (!tap) { tap = target.context.createMediaStreamDestination(); audioTaps.set(target.context, tap); }
    connect.call(this, tap);
  }
  return r;
};
hl.recordStart = () => {
  const tracks = [...canvas.captureStream(30).getVideoTracks()];
  for (const tap of audioTaps.values()) tracks.push(...tap.stream.getAudioTracks());
  const chunks = [];
  const rec = new MediaRecorder(new MediaStream(tracks), { mimeType: 'video/webm;codecs=vp9,opus', videoBitsPerSecond: 4e6 });
  rec.ondataavailable = (e) => e.data.size && chunks.push(e.data);
  rec.start(1000);
  // Loudest level heard while recording (0 = silence), as proof the sound is in the file
  const meters = [...audioTaps.keys()].map(ctx => {
    const a = ctx.createAnalyser(); a.fftSize = 2048;
    ctx.createMediaStreamSource(audioTaps.get(ctx).stream).connect(a);
    return a;
  });
  const buf = new Float32Array(2048);
  hl.recorder = { rec, chunks, audio: tracks.length - 1, peak: 0 };
  hl.recorder.timer = setInterval(() => {
    for (const a of meters) {
      a.getFloatTimeDomainData(buf);
      for (const v of buf) hl.recorder.peak = Math.max(hl.recorder.peak, Math.abs(v));
    }
  }, 50);
  return 'recording, audio tracks: ' + (tracks.length - 1);
};
// Resolves to the recording as base64 (the test driver saves it)
hl.recordStop = () => new Promise(res => {
  const { rec, chunks } = hl.recorder;
  clearInterval(hl.recorder.timer);
  rec.onstop = async () => {
    const buf = new Uint8Array(await new Blob(chunks, { type: 'video/webm' }).arrayBuffer());
    let s = '';
    for (let i = 0; i < buf.length; i += 32768) s += String.fromCharCode.apply(null, buf.subarray(i, i + 32768));
    res(btoa(s));
  };
  rec.stop();
});

const canvas = document.getElementById('canvas');
countFrames(canvas);
const args = (q.get('args') || '').split(' ').filter(Boolean);
if (q.get('ref')) args.unshift('-ref', q.get('ref'));
// WebGL needs vertex arrays in buffers (gl2_shim's "-vao" mode); the game fills the window
args.unshift('-game', 'cstrike', '-vao', '-windowed', '-width', String(innerWidth), '-height', String(innerHeight));

var Module = {
  canvas,
  hlDataReady: dataReady,   // the data gate (patches 07 and 22), packs mode only
  arguments: args,
  print: out,
  printErr: out,
  preRun: [() => {
    // Data analysis: every game data file the engine opens (hl.opened, in order of first open)
    hl.opened = new Map();
    const fsOpen = FS.open;
    FS.open = function (path, flags, ...rest) {
      const s = typeof path === 'string' ? path : '';
      // reads only (O_RDONLY, 'r'); the loader's own unpacking opens for writing
      const readOnly = typeof flags === 'string' ? flags === 'r' : (flags & 3) === 0;
      if (readOnly && s.startsWith('/rodir/') && !hl.opened.has(s)) hl.opened.set(s, Math.round(performance.now()));
      return fsOpen.call(this, path, flags, ...rest);
    };
    // ... and every one it only looked up: the client checks a server's resources by existence
    // (stat) and loads some only when first used (the shell casings' sounds), so they count too
    for (const fn of ['stat', 'lstat']) {
      const orig = FS[fn];
      FS[fn] = function (path, ...rest) {
        const r = orig.call(this, path, ...rest);
        if (typeof path === 'string' && path.startsWith('/rodir/') && !hl.opened.has(path) && FS.isFile(r.mode)) {
          hl.opened.set(path, Math.round(performance.now()));
        }
        return r;
      };
    }
    hl.openedList =() => JSON.stringify([...hl.opened.keys()].map(p => p.slice('/rodir/'.length)));
    // Emscripten's asynchronous dlopen (always used with ASYNCIFY) lets a missing library's error
    // escape instead of returning NULL like the synchronous path, and the engine never resumes. The
    // engine probes optional libraries (vgui.so), so fail those the synchronous path's way.
    const dlopenAsync = dlopenInternal;
    dlopenInternal = (handle, jsflags) => {
      if (!jsflags.loadAsync) return dlopenAsync(handle, jsflags);
      const name = UTF8ToString(handle + 36);
      return Promise.resolve().then(() => dlopenAsync(handle, jsflags)).catch(e => {
        hl.missing.push(name);
        out('dlopen ' + name + ': not available (' + (e && e.message || e) + ')');
        dlSetError('could not load dynamic lib: ' + name);
        return 0;
      });
    };
    // Writable root (config, saves) and read-only game data; the engine reads these variables
    ENV.XASH3D_BASEDIR = '/rwdir';
    ENV.XASH3D_RODIR = '/rodir';
    // dlopen of a bare name searches these folders in the virtual file system before the network
    ENV.LD_LIBRARY_PATH = '/';
    // Software renderer: SDL's native framebuffer (a 2D canvas), not one emulated with a GL texture
    if (q.get('fbaccel') !== null) ENV.SDL_FRAMEBUFFER_ACCELERATION = q.get('fbaccel');
    addRunDependency('hl-data');
    loadAll().then(() => removeRunDependency('hl-data'), e => { out('LOADER ERROR: ' + e.message); status('error: ' + e.message); });
  }],
  onRuntimeInitialized: () => { status('running'); startSync(); },
  onAbort: (what) => { out('ABORT: ' + what); status('aborted'); },
};
window.onerror = (msg, src, line) => out('JS ERROR: ' + msg + ' (' + src + ':' + line + ')');
