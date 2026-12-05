// Copyright (C) 2026 Mike Dillmann (DivCurl)
// GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries; see LICENSE and LICENSE-EXCEPTION.
//
// The game data in this browser, for the start page, the Game Data page and the play page alike:
// the gateway's pack index, the browser's store (IndexedDB: each pack's archives kept in chunks as
// they arrive, keyed by their content), downloads that go on where any page stopped (HTTP ranges),
// a queue with the progress the pages draw, and the word between tabs (a game running in this
// browser comes first). Nothing here may stop a game: a store that's missing or refuses a write
// only means the data isn't kept, and the game downloads what it needs as before.
'use strict';
window.CsPacks = (() => {
  const BASE = '/system/cstrike/';
  const DB = 'ignition-cstrike', DB_VERSION = 2;
  // A pack's archive is kept in chunks of this size, each written with how far the archive got
  const CHUNK = 1 << 20;
  // Archives no game has used for this long go (prune): game data doesn't sit in a browser for
  // good after its player stopped playing. Not with Keep downloading on (a display kept ready)
  const KEEP_DAYS = 30, KEEP_MS = KEEP_DAYS * 86400000;
  const sleep = (ms) => new Promise(res => setTimeout(res, ms));
  const prop = (o, k) => (o && Object.prototype.hasOwnProperty.call(o, k) ? o[k] : undefined);
  const pad = (i) => String(i).padStart(5, '0');
  // This page's id in the store's records (another page's partial archive is left to settle)
  const PAGE = Math.random().toString(36).slice(2, 10);

  // Bytes received (for the pages' rate and heartbeat), and what this page got where
  const net = { bytes: 0, last: 0, active: 0, retries: 0, rate: 0 };
  const stats = { received: 0, fromStore: 0, requests: [] };
  {
    let sample = { t: performance.now(), bytes: 0 };
    setInterval(() => {
      const now = performance.now();
      const r = (net.bytes - sample.bytes) * 1000 / (now - sample.t);
      net.rate = net.rate ? net.rate * 0.6 + r * 0.4 : r;
      if (!net.active && net.rate < 1000) net.rate = 0;
      sample = { t: now, bytes: net.bytes };
    }, 1000);
  }

  // ---------------------------------------------------------------- the store

  // 'unknown' until probe(); 'ok'; 'none' (no IndexedDB: a private window in some browsers, or
  // blocked); 'full' (a write refused for room)
  const store = { state: 'unknown', error: '' };
  let dbp = null;
  function open() {
    if (dbp) return dbp;
    dbp = new Promise((res, rej) => {
      let r;
      try {
        r = indexedDB.open(DB, DB_VERSION);
      } catch (e) {
        rej(e);
        return;
      }
      // An older page of this game holding version 1 open delays the upgrade: given up after 5 s
      const timer = setTimeout(() => rej(new Error('The browser\'s store did not open (another tab holds an older version).')), 5000);
      r.onupgradeneeded = () => {
        const d = r.result;
        // Version 1 kept whole archives keyed by the data's fingerprint: dropped, the content keys replace them
        if (d.objectStoreNames.contains('packs')) d.deleteObjectStore('packs');
        if (!d.objectStoreNames.contains('meta')) d.createObjectStore('meta');
        if (!d.objectStoreNames.contains('chunks')) d.createObjectStore('chunks');
      };
      r.onsuccess = () => {
        clearTimeout(timer);
        const d = r.result;
        d.onversionchange = () => { d.close(); dbp = null; };
        res(d);
      };
      r.onerror = () => { clearTimeout(timer); rej(r.error || new Error('IndexedDB refused')); };
    });
    dbp.catch(() => { dbp = null; });
    return dbp;
  }
  /** One transaction over one or more object stores; resolves with fn's request's result once committed. */
  async function tx(names, mode, fn) {
    const d = await open();
    return new Promise((res, rej) => {
      const list = [].concat(names);
      const t = d.transaction(list, mode);
      const req = fn(...list.map(n => t.objectStore(n)));
      t.oncomplete = () => res(req && typeof req === 'object' && 'result' in req ? req.result : undefined);
      t.onerror = () => rej(t.error);
      t.onabort = () => rej(t.error || new Error('IndexedDB transaction aborted'));
    });
  }
  /** A test write: whether this browser keeps anything (what the start page's line says). */
  async function probe() {
    try {
      const k = 'probe/' + PAGE;
      await tx('meta', 'readwrite', s => s.put({ probe: 1 }, k));
      await tx('meta', 'readwrite', s => s.delete(k));
      if (store.state !== 'full') store.state = 'ok';
    } catch (e) {
      store.state = e && e.name === 'QuotaExceededError' ? 'full' : 'none';
      store.error = String((e && e.message) || e);
    }
    return store.state;
  }
  async function getMeta(key) {
    try { return await tx('meta', 'readonly', s => s.get(key)); } catch (e) { return undefined; }
  }
  /** Deletes archives (their records and chunks) by key. */
  async function removeKeys(keys) {
    for (const k of keys) {
      try {
        await tx(['meta', 'chunks'], 'readwrite', (m, c) => {
          m.delete(k);
          c.delete(IDBKeyRange.bound(k + '/', k + '/￿'));
          return null;
        });
      } catch (e) { /* not kept anyway */ }
    }
  }

  // ---------------------------------------------------------------- the gateway's index

  let index = null, base = '';
  /** packs/index.json (the redirect leads to the current data's folder). */
  async function loadIndex() {
    const r = await fetch(BASE + 'packs/index.json', { cache: 'no-store' });
    if (!r.ok) {
      const e = new Error(r.status === 401 ? 'The play password is needed.'
        : r.status === 503 ? 'The gateway is still preparing the game data; try again in a minute.'
          : 'No game data on the gateway (HTTP ' + r.status + ').');
      e.status = r.status;
      throw e;
    }
    base = r.url.replace(/index\.json$/, '');
    index = await r.json();
    return index;
  }
  function info(name) { return index.packs.find(p => p.name === name) || (index.optional || []).find(p => p.name === name); }
  /**
   * The HD models: the index's optional hd pack (the gateway's cstrike_hd/, when it has one), which
   * a browser set to HD (the start page's Models, kept as cs.models; HD unless it chose Original)
   * fetches with the core. Null when this browser plays the original models.
   */
  function wantHd() {
    const el = document.getElementById('csModels');
    let v = el && !el.disabled ? el.value : null;
    if (!v) { try { v = localStorage.getItem('cs.models'); } catch (e) { v = null; } }
    return (v || 'hd') === 'hd';
  }
  function hdPack() { return (wantHd() && index && (index.optional || []).find(p => p.name === 'hd')) || null; }
  /** Packs nothing downloads whole: idle ones (music, Half-Life's menu backgrounds) and the rest, read a file at a time. */
  function idle(name) { return (index.idle || []).includes(name) || (index.demand || []).includes(name); }
  function demand(name) { return (index.demand || []).includes(name); }
  /** A pack's archives, one per game folder, each with its content key. */
  function parts(name) {
    const p = info(name);
    if (!p) return [];
    return Object.keys(p.parts || {}).map(game => {
      const sha = prop(p.sha, game) || index.fingerprint;   // an index without content hashes: the data's fingerprint
      return { name, game, size: p.parts[game], sha, key: sha + '/' + name + '.' + game, url: base + name + '.' + game + '.pk3' };
    });
  }
  function sizeOf(names) { return names.reduce((s, n) => s + (info(n) ? info(n).size : 0), 0); }
  /** Pack names in the index's (download) order. */
  function inOrder(set) { return index.packs.map(p => p.name).filter(n => set.has(n)); }
  /**
   * The packs a map needs before it starts, in download order. A map the index lists without them
   * needs every pack but the idle ones; an unknown map, none (null).
   */
  function needsFor(map) {
    map = String(map || '').toLowerCase();
    if (!index || !prop(index.maps, map)) return null;
    const own = prop(index.needs, map);
    return inOrder(own ? new Set([...(index.start || []), ...own]) : new Set(index.packs.map(p => p.name).filter(n => !idle(n))));
  }
  /** The minimum a game needs whatever its map: the start packs and what every map needs (core, shared). */
  function minimum() {
    const lists = Object.values(index.needs || {});
    const common = lists.length ? lists.reduce((a, l) => a.filter(n => l.includes(n))) : [];
    const out = inOrder(new Set([...(index.start || []), ...common].filter(n => !idle(n))));
    if (hdPack()) out.push(hdPack().name);   // the HD models: a match mounts them before it starts
    return out;
  }
  /** Every pack a browser can hold (all but the idle ones; the HD models when it plays them). */
  function fetchable() { return index.packs.map(p => p.name).filter(n => !idle(n)).concat(hdPack() ? [hdPack().name] : []); }

  /**
   * What this browser holds, from the records alone (no archive read): byKey, the records of this
   * index's archives; stale, records of archives the index no longer names.
   */
  async function held() {
    let all = [];
    try { all = (await tx('meta', 'readonly', s => s.getAll())) || []; } catch (e) { all = []; }
    const current = new Set();
    for (const p of index.packs.concat(index.optional || [])) for (const a of parts(p.name)) current.add(a.key);
    const out = { byKey: new Map(), stale: [] };
    for (const m of all) {
      if (!m || !m.key) continue;
      if (current.has(m.key)) out.byKey.set(m.key, m);
      else out.stale.push(m);
    }
    return out;
  }
  /** One archive's bytes held. */
  function haveOf(h, a) {
    const m = h.byKey.get(a.key);
    return !m ? 0 : m.done ? a.size : Math.min(m.have || 0, a.size);
  }
  /** A pack's state: bytes held of its size, whether whole, whether an older copy of it is here. */
  function packState(h, name) {
    const as = parts(name);
    const have = as.reduce((s, a) => s + haveOf(h, a), 0);
    const size = sizeOf([name]);
    const done = as.length > 0 && have === size;
    return { have, size, done, stale: !done && h.stale.some(m => m.name === name) };
  }
  /** Removes these packs (their current archives). */
  function remove(names) { return removeKeys(names.flatMap(n => parts(n).map(a => a.key))); }
  /** Marks an archive used by a game now (its record's used time), best effort. */
  async function markUsed(key) {
    try {
      await tx('meta', 'readwrite', s => {
        const r = s.get(key);
        r.onsuccess = () => { if (r.result) s.put(Object.assign(r.result, { used: Date.now() }), key); };
        return null;
      });
    } catch (e) { /* not kept anyway */ }
  }
  /** Whether this browser keeps the data whatever its age (the Game Data page's Keep downloading). */
  function keptForGood() {
    try { return localStorage.getItem('cs.packs.keep') === '1'; } catch (e) { return false; }
  }
  /**
   * Removes archives the index doesn't name (an earlier data's), and those no game has used for
   * KEEP_DAYS (downloaded and never played counts from the download).
   */
  async function prune() {
    const h = await held();
    const now = Date.now();
    const old = keptForGood() ? [] : [...h.byKey.values()].filter(m => now - (m.used || m.at || 0) > KEEP_MS);
    await removeKeys(h.stale.concat(old).map(m => m.key));
    return h.stale.length + old.length;
  }

  // ---------------------------------------------------------------- one archive, kept as it arrives

  function abortError() { const e = new Error('Stopped'); e.name = 'AbortError'; return e; }

  /**
   * One archive of a pack: from the store, else from the gateway, from where the store stopped
   * (a range request; the gateway's validator restarts it cleanly when the archive changed). Kept in
   * chunks as it arrives, with a record of how far it got, so any page can go on from there.
   * o.keep: the bytes are wanted (the play page mounts them), else only stored; o.onProgress(got):
   * bytes of the archive held so far; o.hold(): stop reading meanwhile; o.maxRate(): bytes a second
   * at most (0: no cap); o.priority; o.signal (stops it, keeping what came); o.idleWrites: writes
   * wait for an idle moment (the game's frames first).
   */
  async function getPart(a, o = {}) {
    const out = o.keep ? new Uint8Array(a.size) : null;
    let meta = store.state === 'none' ? undefined : await getMeta(a.key);
    if (meta && meta.size !== a.size) {
      await removeKeys([a.key]);
      meta = undefined;
    }
    // Another page may be writing it this moment (it stops as a game starts): let it settle
    for (let i = 0; meta && !meta.done && meta.owner !== PAGE && Date.now() - meta.at < 1500 && i < 10; i++) {
      await sleep(300);
      meta = await getMeta(a.key);
    }
    let got = 0;
    if (meta && (meta.done || meta.have > 0)) {
      const want = meta.done ? a.size : Math.min(meta.have, a.size);
      if (out) {
        try {
          const vals = (await tx('chunks', 'readonly', s => s.getAll(IDBKeyRange.bound(a.key + '/', a.key + '/￿')))) || [];
          let pos = 0;
          for (const v of vals) {
            const b = v instanceof Uint8Array ? v : new Uint8Array(v);
            const n = Math.min(b.length, want - pos);
            if (n <= 0) break;
            out.set(b.subarray(0, n), pos);
            pos += n;
          }
          got = pos === want ? want : 0;
        } catch (e) {
          got = 0;
        }
        if (!got) await removeKeys([a.key]);
      } else {
        got = want;
      }
      stats.fromStore += got;
      if (o.onProgress) o.onProgress(got);
      if (meta.done && got === a.size) {
        if (o.keep) markUsed(a.key);
        return { bytes: out, from: 'browser', resumed: 0, stored: true };
      }
    }
    const resumed = got;
    // The chunk being filled: a partial last chunk from before is filled on
    let bufStart = Math.floor(got / CHUNK) * CHUNK, bufLen = got - bufStart;
    let buf = new Uint8Array(CHUNK);
    if (bufLen) {
      if (out) {
        buf.set(out.subarray(bufStart, got));
      } else {
        let v;
        try { v = await tx('chunks', 'readonly', s => s.get(a.key + '/' + pad(bufStart / CHUNK))); } catch (e) { v = undefined; }
        if (v && v.byteLength >= bufLen) {
          buf.set(new Uint8Array(v.buffer || v, v.byteOffset || 0, bufLen));
        } else {
          got = bufStart;   // that chunk is gone: from its start
          bufLen = 0;
        }
      }
    }
    // Writes go in order, each with the record of how far the archive got (one transaction, so the
    // record never claims bytes the store doesn't have)
    let writes = Promise.resolve(), pending = 0, storeErr = store.state === 'none' ? new Error('no store') : null;
    const write = (i, bytes, have, done) => {
      pending++;
      writes = writes.then(async () => {
        if (storeErr) return;
        if (o.idleWrites && window.requestIdleCallback) await new Promise(res => requestIdleCallback(res, { timeout: 1000 }));
        await tx(['meta', 'chunks'], 'readwrite', (m, c) => {
          if (bytes) c.put(bytes, a.key + '/' + pad(i));
          m.put({ key: a.key, name: a.name, game: a.game, sha: a.sha, size: a.size, have, done, at: Date.now(), owner: PAGE,
            used: o.keep ? Date.now() : (meta && meta.used) || Date.now() }, a.key);
          return null;
        });
      }).catch((e) => {
        storeErr = e;
        if (e && e.name === 'QuotaExceededError') store.state = 'full';
        store.error = String((e && e.message) || e);
      }).finally(() => { pending--; });
    };
    const flush = (final) => {
      if (bufLen) write(bufStart / CHUNK, buf.slice(0, bufLen), bufStart + bufLen, final && bufStart + bufLen === a.size);
      else if (final) write(0, null, a.size, true);
    };
    const stop = async (e) => {
      flush(false);
      await writes;
      throw e;
    };
    const t0 = performance.now();
    for (let attempt = 0; ; attempt++) {
      if (o.signal && o.signal.aborted) await stop(abortError());
      const ctl = new AbortController();
      const onAbort = () => ctl.abort();
      if (o.signal) o.signal.addEventListener('abort', onAbort);
      let quiet;
      const arm = () => { clearTimeout(quiet); quiet = setTimeout(() => ctl.abort(), 20000); };
      net.active++;
      let complete = false;
      const req = { url: a.url.slice(a.url.lastIndexOf('/') + 1), from: got, status: 0, bytes: 0 };
      try {
        arm();
        const headers = got > 0 ? { Range: 'bytes=' + got + '-', 'If-Range': '"' + a.sha + '"' } : {};
        const r = await fetch(a.url, { signal: ctl.signal, headers, cache: 'no-store', priority: o.priority || 'auto' });
        req.status = r.status;
        stats.requests.push(req);
        if (stats.requests.length > 400) stats.requests.splice(0, 200);
        if (!r.ok) {
          const e = new Error(a.url + ': HTTP ' + r.status);
          e.status = r.status;
          e.fatal = r.status === 401 || r.status === 404;   // the password or the data changed: no retry helps
          throw e;
        }
        if (got > 0 && r.status !== 206) {   // the whole archive came back (it changed): from the start
          got = 0;
          bufStart = 0;
          bufLen = 0;
          if (o.onProgress) o.onProgress(0);
        } else if (r.status === 206) {
          const m = /^bytes (\d+)-/.exec(r.headers.get('Content-Range') || '');
          if (!m || Number(m[1]) !== got) throw new Error(a.url + ': the gateway sent another range');
        }
        const reader = r.body.getReader();
        let paceT = performance.now(), paceBytes = 0;
        for (;;) {
          if (o.hold && o.hold()) {
            clearTimeout(quiet);
            while (o.hold() && !(o.signal && o.signal.aborted)) await sleep(200);
            arm();
            paceT = performance.now();
            paceBytes = 0;
          }
          const { done, value } = await reader.read();
          if (done) break;
          arm();
          if (got + value.length > a.size) throw new Error(a.url + ': more bytes than the index says');
          if (out) out.set(value, got);
          for (let off = 0; off < value.length;) {
            const n = Math.min(CHUNK - bufLen, value.length - off);
            buf.set(value.subarray(off, off + n), bufLen);
            bufLen += n;
            off += n;
            if (bufLen === CHUNK) {
              flush(false);
              bufStart += CHUNK;
              bufLen = 0;
            }
          }
          got += value.length;
          req.bytes += value.length;
          stats.received += value.length;
          net.bytes += value.length;
          net.last = performance.now();
          if (o.onProgress) o.onProgress(got);
          if (storeErr && !o.keep) throw storeErr;
          if (pending > 6) await writes;   // the store can't keep up: the network waits
          const cap = o.maxRate ? o.maxRate() : 0;
          if (cap > 0) {
            paceBytes += value.length;
            const ahead = paceBytes * 1000 / cap - (performance.now() - paceT);
            if (ahead > 5) await sleep(ahead);
          }
        }
        if (got !== a.size) throw new Error(a.url + ': got ' + got + ' of ' + a.size + ' bytes');
        complete = true;
        flush(true);
        await writes;
        net.retries = 0;
        if (storeErr && !o.keep) throw storeErr;
        return { bytes: out, from: resumed ? 'resumed' : 'gateway', resumed, stored: !storeErr, ms: Math.round(performance.now() - t0), retries: attempt };
      } catch (e) {
        if (o.signal && o.signal.aborted) await stop(abortError());
        if (e === storeErr || e.fatal || attempt >= 30) await stop(e);
        net.retries = attempt + 1;
        await sleep(Math.min(15000, 1000 * 2 ** Math.min(attempt, 4)));
      } finally {
        clearTimeout(quiet);
        if (!complete) ctl.abort();   // a transfer given up (an error, a refused write) stops on the wire too
        net.active--;
        if (o.signal) o.signal.removeEventListener('abort', onAbort);
      }
    }
  }

  // ---------------------------------------------------------------- a queue with progress

  /**
   * Downloads packs one archive at a time, at low priority, for the pages to draw: total (bytes of
   * every pack asked for), done (held so far), already (held when it began), cur (the archive in
   * flight), finished (packs that came in), state: running, paused, yielded (a game in this browser
   * came first), done, error, canceled.
   */
  class Downloader {
    constructor(names, o = {}) {
      this.names = names;
      this.o = o;
      this.state = 'idle';
      this.total = sizeOf(names);
      this.done = 0;
      this.already = -1;
      this.cur = null;
      this.finished = [];
      this.error = null;
      this.failed = '';
      this.t0 = 0;
      this.ctl = null;
    }
    run() {
      if (this.state === 'running') return this.runP;
      this.state = 'running';
      this.error = null;
      this.failed = '';
      const prev = this.runP || Promise.resolve();
      this.ctl = new AbortController();
      const ctl = this.ctl;
      // a run stopped a moment ago may still be writing what it had: this one starts after it
      this.runP = prev.catch(() => {}).then(() => this.go(ctl));
      return this.runP;
    }
    async go(ctl) {
      if (ctl.signal.aborted) return;
      if (!this.t0) this.t0 = performance.now();
      const h = await held();
      const have = new Map();
      for (const n of this.names) for (const a of parts(n)) have.set(a.key, haveOf(h, a));
      this.done = [...have.values()].reduce((s, x) => s + x, 0);
      if (this.already < 0) this.already = this.done;
      this.changed();
      for (const name of this.names) {
        for (const a of parts(name)) {
          if (ctl.signal.aborted) return;
          const before = have.get(a.key);
          if (before === a.size) continue;
          const rest = this.done - before;
          this.cur = { name, game: a.game, size: sizeOf([name]), got: 0 };
          const packBefore = parts(name).reduce((s, x) => s + (x.key === a.key ? 0 : have.get(x.key)), 0);
          try {
            await getPart(a, {
              signal: ctl.signal, priority: 'low',
              onProgress: (got) => {
                have.set(a.key, got);
                this.done = rest + got;
                this.cur.got = packBefore + got;
              },
            });
          } catch (e) {
            if (ctl.signal.aborted || (e && e.name === 'AbortError')) return;
            this.state = 'error';
            this.error = e;
            this.failed = name;
            this.cur = null;
            this.changed();
            return;
          }
          have.set(a.key, a.size);
        }
        if (parts(name).every(a => have.get(a.key) === a.size) && !this.finished.includes(name)) this.finished.push(name);
        this.changed();
      }
      this.cur = null;
      this.state = 'done';
      this.changed();
    }
    pause(why) {
      if (this.state !== 'running') return;
      this.state = why || 'paused';
      if (this.ctl) this.ctl.abort();
      this.changed();
    }
    cancel() {
      this.state = 'canceled';
      if (this.ctl) this.ctl.abort();
      this.changed();
    }
    changed() { if (this.o.onChange) this.o.onChange(this); }
  }

  // ---------------------------------------------------------------- between tabs

  // The game's tab says "playing" (now and every 2 s, and when asked) and "ended"; the other pages
  // pause while a game plays here, and look at the store again when it ends. The Game Data page says
  // how its download goes, for the start page's line.
  const chan = typeof BroadcastChannel === 'function' ? new BroadcastChannel('ignition-cstrike-packs') : null;
  const peers = { playingAt: 0, progress: null, progressAt: 0 };
  const listeners = new Set();
  let playing = false;
  if (chan) {
    chan.onmessage = (e) => {
      const m = e.data || {};
      if (m.type === 'ask' && playing) chan.postMessage({ type: 'playing' });
      if (m.type === 'playing') peers.playingAt = performance.now();
      if (m.type === 'ended') peers.playingAt = 0;
      if (m.type === 'progress') { peers.progress = m; peers.progressAt = performance.now(); }
      listeners.forEach(fn => { try { fn(m); } catch (x) { /* a page's own trouble */ } });
    };
  }
  function post(m) { if (chan) chan.postMessage(m); }
  /** A game runs in another tab of this browser (it said so in the last 5 s). */
  function gameRunning() { return peers.playingAt > 0 && performance.now() - peers.playingAt < 5000; }
  /** Asks the other tabs whether a game runs; resolves after a moment for the answer. */
  async function ask() {
    post({ type: 'ask' });
    await sleep(400);
    return gameRunning();
  }
  /** The game's tab: playing until ended(). */
  function announcePlaying() {
    if (playing) return;
    playing = true;
    post({ type: 'playing' });
    const t = setInterval(() => { if (playing) post({ type: 'playing' }); else clearInterval(t); }, 2000);
  }
  function announceEnded() {
    if (!playing) return;
    playing = false;
    post({ type: 'ended' });
  }

  // ---------------------------------------------------------------- an archive read a file at a time

  /**
   * An archive the play page mounts without downloading it (the rest pack: files no map opened):
   * the engine reads it through read(), which fetches the ranges it asks for, synchronously (the
   * engine's file reads can't wait), a block at a time, kept for the session. warm() gets the
   * archive's directory first (its last bytes), so the engine's start fetches nothing.
   */
  function lazyPart(a) {
    const BLOCK = 1 << 18;
    const blocks = new Map();
    const heads = new Map();   // a file's offset -> its local header, made from the archive's directory
    const counts = { requests: 0, bytes: 0 };
    const keep = (from, bytes) => {
      for (let p = 0; p < bytes.length; p += BLOCK) blocks.set((from + p) / BLOCK, bytes.subarray(p, Math.min(bytes.length, p + BLOCK)));
    };
    const missingRuns = (b0, b1) => {
      const runs = [];
      for (let b = b0; b <= b1; b++) {
        if (blocks.has(b)) continue;
        if (runs.length && runs[runs.length - 1][1] === b - 1) runs[runs.length - 1][1] = b;
        else runs.push([b, b]);
      }
      return runs;
    };
    function fetchSync(from, to) {   // [from, to)
      const x = new XMLHttpRequest();
      x.open('GET', a.url, false);
      x.setRequestHeader('Range', 'bytes=' + from + '-' + (to - 1));
      x.overrideMimeType('text/plain; charset=x-user-defined');
      x.send(null);
      if (x.status !== 206 && !(x.status === 200 && from === 0)) throw new Error(a.url + ': HTTP ' + x.status);
      const s = x.responseText;
      const n = Math.min(s.length, to - from);
      const u = new Uint8Array(n);
      for (let i = 0; i < n; i++) u[i] = s.charCodeAt(i) & 0xff;
      if (n !== to - from) throw new Error(a.url + ': short range');
      counts.requests++;
      counts.bytes += n;
      stats.received += n;
      net.bytes += n;
      net.last = performance.now();
      return u;
    }
    async function fetchAsync(from, to) {
      const r = await fetch(a.url, { headers: { Range: 'bytes=' + from + '-' + (to - 1) }, cache: 'no-store' });
      if (r.status !== 206 && !(r.status === 200 && from === 0)) throw new Error(a.url + ': HTTP ' + r.status);
      const u = new Uint8Array(await r.arrayBuffer()).subarray(0, to - from);
      counts.requests++;
      counts.bytes += u.length;
      stats.received += u.length;
      return u;
    }
    /**
     * Reads [pos, pos + len) (fewer bytes at a file's local header: see heads). The engine reads
     * every file's local header as it mounts an archive: those come from the directory, without a
     * request each (which would fetch the whole archive, block by block).
     */
    function read(pos, len) {
      const end = Math.min(a.size, pos + len);
      if (end <= pos) return new Uint8Array(0);
      if (heads.has(pos) && !blocks.has(Math.floor(pos / BLOCK))) {
        const hd = heads.get(pos);
        return hd.subarray(0, Math.min(hd.length, len));
      }
      const b0 = Math.floor(pos / BLOCK), b1 = Math.floor((end - 1) / BLOCK);
      for (const [r0, r1] of missingRuns(b0, b1)) keep(r0 * BLOCK, fetchSync(r0 * BLOCK, Math.min(a.size, (r1 + 1) * BLOCK)));
      const out = new Uint8Array(end - pos);
      for (let b = b0; b <= b1; b++) {
        const blk = blocks.get(b), bs = b * BLOCK;
        const from = Math.max(pos, bs), to = Math.min(end, bs + blk.length);
        out.set(blk.subarray(from - bs, to - bs), from - pos);
      }
      return out;
    }
    async function warm() {
      const tailFrom = Math.max(0, Math.floor((a.size - 65536) / BLOCK) * BLOCK);
      keep(tailFrom, await fetchAsync(tailFrom, a.size));
      // the end of central directory record: where the directory starts
      const tail = read(Math.max(0, a.size - 65557), Math.min(a.size, 65557));
      const dv = new DataView(tail.buffer, tail.byteOffset, tail.byteLength);
      for (let i = tail.length - 22; i >= 0; i--) {
        if (dv.getUint32(i, true) !== 0x06054b50) continue;
        const count = dv.getUint16(i + 10, true), cdSize = dv.getUint32(i + 12, true), cd = dv.getUint32(i + 16, true);
        const cdFrom = Math.floor(cd / BLOCK) * BLOCK;
        if (cdFrom < tailFrom) keep(cdFrom, await fetchAsync(cdFrom, tailFrom));
        // each file's local header, as the archive's writer (the gateway's) makes it: the
        // directory's fields, its name and extra field
        const dir = read(cd, cdSize);
        const d = new DataView(dir.buffer, dir.byteOffset, dir.byteLength);
        for (let p = 0, n = 0; n < count && p + 46 <= dir.length && d.getUint32(p, true) === 0x02014b50; n++) {
          const nameLen = d.getUint16(p + 28, true), extraLen = d.getUint16(p + 30, true), commentLen = d.getUint16(p + 32, true);
          const hd = new Uint8Array(30 + nameLen + extraLen);
          const h = new DataView(hd.buffer);
          h.setUint32(0, 0x04034b50, true);
          for (let k = 0; k < 22; k++) hd[4 + k] = dir[p + 6 + k];   // version needed .. uncompressed size
          h.setUint16(26, nameLen, true);
          h.setUint16(28, extraLen, true);
          hd.set(dir.subarray(p + 46, p + 46 + nameLen + extraLen), 30);
          heads.set(d.getUint32(p + 42, true), hd);
          p += 46 + nameLen + extraLen + commentLen;
        }
        break;
      }
    }
    return { size: a.size, read, warm, counts };
  }

  return {
    BASE, CHUNK, net, stats, store,
    probe, loadIndex, get index() { return index; }, info, wantHd, hdPack, idle, demand, parts, sizeOf, needsFor, minimum, fetchable,
    held, haveOf, packState, remove, removeKeys, prune, KEEP_DAYS, getPart, Downloader,
    post, ask, gameRunning, announcePlaying, announceEnded, peers, onMessage: (fn) => listeners.add(fn),
    lazyPart,
  };
})();
