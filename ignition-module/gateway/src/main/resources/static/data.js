// Copyright (C) 2026 Mike Dillmann (DivCurl)
// GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries; see LICENSE and LICENSE-EXCEPTION.
//
// The Game Data page: what this browser keeps of the gateway's game data, map by map; Download All
// (or one map) with the loading card's progress; Remove; Update after the gateway's data changed;
// the browser's storage and Ask to Keep; and Keep downloading, for a display left on this page.
// Downloads wait while a game plays in this browser. Nothing here is needed to play.
'use strict';
(() => {
  const P = window.CsPacks;
  const $ = (id) => document.getElementById(id);
  const lsGet = (k) => { try { return localStorage.getItem(k); } catch (e) { return null; } };
  const lsSet = (k, v) => { try { if (v === null) localStorage.removeItem(k); else localStorage.setItem(k, v); } catch (e) { /* this visit only */ } };
  const esc = (s) => String(s).replace(/[&<>"]/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;' })[c]);
  const mb = (n) => (n / 1e6).toFixed(1);
  const size = (n) => (n >= 1e9 ? (n / 1e9).toFixed(n >= 1e11 ? 0 : 1) + ' GB' : mb(n) + ' MB');
  const set = (el, html) => { if (el && el.__html !== html) { el.innerHTML = html; el.__html = html; } };
  if (!P) return;

  const GROUPS = window.CS_MAP_GROUPS || [];
  const friendly = {};
  GROUPS.forEach(g => g.maps.forEach(([m, n]) => { friendly[m] = n; }));
  const label = (m) => (friendly[m] ? `${m} (${friendly[m]})` : m);

  let h = null;               // what the store holds (CsPacks.held)
  let storeState = 'unknown';
  let est = null, persisted = false;
  let dl = null, job = null;  // the download and what it is: { kind: all|map|update|base, map, names, staleKeys }
  let notKept = new Set();    // maps whose write the browser refused this visit
  let matchesOn = {};         // map -> [short match ids]
  let error = '';             // the page's own trouble (no index...)
  let units = [], unitOf = {}, mapPack = {}, minimum = [], textures = [], extras = [];

  // ---------------------------------------------------------------- the index's shape

  /** Maps in download order (the index's), each with the packs it brings: its textures the first time, then its own. */
  function plan() {
    const idx = P.index;
    minimum = P.minimum();
    mapPack = {};
    for (const [m, p] of Object.entries(idx.maps || {})) mapPack[m] = p;
    const own = new Set(Object.values(mapPack));
    textures = P.fetchable().filter(n => !own.has(n) && !minimum.includes(n));
    extras = (idx.demand || []).slice();
    units = [{ key: 'core', names: minimum.slice() }];
    unitOf = {};
    minimum.forEach(n => { unitOf[n] = 'core'; });
    const seen = new Set(minimum);
    const order = idx.packs.map(p => p.name);
    for (const pack of order) {
      const maps = Object.keys(mapPack).filter(m => mapPack[m] === pack && !P.idle(pack));
      for (const m of maps) {
        const names = (P.needsFor(m) || []).filter(n => !seen.has(n) && !P.idle(n));
        names.forEach(n => { seen.add(n); unitOf[n] = m; });
        units.push({ key: m, names });
      }
    }
    const left = P.fetchable().filter(n => !seen.has(n));
    if (left.length) {
      left.forEach(n => { unitOf[n] = 'other'; });
      units.push({ key: 'other', names: left });
    }
  }
  // whole in the store (or just finished by this page's download: the store's records are read again after it)
  const done = (n) => P.packState(h, n).done || !!(dl && dl.finished.includes(n));
  const mapHere = (m) => (P.needsFor(m) || []).every(n => P.idle(n) || done(n));
  /** Bytes a map would download now (its own pack and textures; the core counted on its own). */
  const mapMissing = (m) => (P.needsFor(m) || []).filter(n => !P.idle(n) && !minimum.includes(n) && !done(n))
    .reduce((s, n) => s + P.sizeOf([n]) - P.packState(h, n).have, 0);
  const allNames = () => P.fetchable();
  const heldBytes = () => allNames().reduce((s, n) => s + P.packState(h, n).have, 0);
  const totalBytes = () => P.sizeOf(allNames());
  /** Pack names with an older copy here and no current one. */
  const staleNames = () => [...new Set(h.stale.map(m => m.name))].filter(n => P.info(n) && !done(n));

  // ---------------------------------------------------------------- refresh

  async function refresh() {
    try {
      await P.loadIndex();
      await P.prune();
      error = '';
    } catch (e) {
      error = e.message;
      draw();
      return;
    }
    plan();
    storeState = await P.probe();
    h = await P.held();
    try {
      if (navigator.storage && navigator.storage.estimate) est = await navigator.storage.estimate();
      if (navigator.storage && navigator.storage.persisted) persisted = await navigator.storage.persisted();
    } catch (e) { /* not reported */ }
    draw();
  }
  async function matches() {
    try {
      const list = await (await fetch(P.BASE + 'mp/matches', { cache: 'no-store' })).json();
      matchesOn = {};
      for (const x of list.matches || []) (matchesOn[x.current || x.map] = matchesOn[x.current || x.map] || []).push(String(x.id).slice(0, 4));
    } catch (e) { matchesOn = {}; }
  }

  // ---------------------------------------------------------------- downloads

  const gameHere = () => P.gameRunning();
  async function download(kind, names, extra = {}) {
    if (gameHere()) return;
    if (dl && (dl.state === 'running' || dl.state === 'yielded')) return;
    h = await P.held();
    names = names.filter(n => !done(n));
    if (!names.length && !extra.staleKeys) return;
    job = Object.assign({ kind, names, t0: performance.now() }, extra);
    if (kind === 'all') lsSet('cs.packs.all', '1');
    dl = new P.Downloader(names, { onChange: () => draw() });
    await dl.run();
    await after();
  }
  /** After a run: a refused write marks its map, a changed index is fetched again, a finished job is put away. */
  async function after() {
    if (!dl) return;
    if (dl.state === 'error') {
      if (dl.error && (dl.error.name === 'QuotaExceededError' || P.store.state === 'full')) {
        for (const u of units) if (u.names.includes(dl.failed)) notKept.add(u.key);
      }
      if (dl.error && dl.error.status === 404) {   // the data changed meanwhile: the new index, then on
        await refresh();
        if (job.kind === 'all') { dl = null; return downloadAll(); }
      }
    }
    if (dl.state === 'done') {
      if (job.staleKeys) await P.removeKeys(job.staleKeys);
      if (job.kind === 'all') lsSet('cs.packs.all', null);
      dl = null;
    }
    h = await P.held();
    try { if (navigator.storage && navigator.storage.estimate) est = await navigator.storage.estimate(); } catch (e) { /* not reported */ }
    draw();
  }
  // map by map in the index's order (the most played first), each with the textures it needs, so each is playable as soon as it's in
  const downloadAll = () => download('all', units.flatMap(u => u.names));
  const downloadMap = (m) => download('map', (P.needsFor(m) || []).filter(n => !P.idle(n)), { map: m });
  const update = () => download('update', staleNames(), { staleKeys: h.stale.map(m => m.key) });
  async function removeMap(m) {
    if (gameHere() || busy()) return;
    // its own pack, and textures no other map here needs
    const keepNeeds = new Set();
    for (const other of Object.keys(mapPack)) if (other !== m && mapHere(other)) (P.needsFor(other) || []).forEach(n => keepNeeds.add(n));
    const drop = (P.needsFor(m) || []).filter(n => !minimum.includes(n) && !keepNeeds.has(n) && !P.idle(n));
    await P.remove(drop);
    notKept.delete(m);
    await refresh();
  }
  async function removeAll() {
    if (gameHere() || busy()) return;
    await P.remove(allNames());
    await P.removeKeys(h.stale.map(m => m.key));
    lsSet('cs.packs.noBuffer', '1');   // the start page leaves the core alone until a game runs
    notKept.clear();
    await refresh();
  }
  const busy = () => dl && (dl.state === 'running' || dl.state === 'paused' || dl.state === 'yielded');

  // ---------------------------------------------------------------- drawing

  function draw() {
    if (error) {
      set($('dpHeld'), `<div class="card-title">In This Browser</div><div class="muted">${esc(error)}</div>`);
      return;
    }
    if (!h) return;
    drawHeld();
    drawStorage();
    drawMaps();
  }

  function drawHeld() {
    const el = $('dpHeld');
    if (dl && (busy() || dl.state === 'error')) return drawLoading(el);
    const total = totalBytes(), have = heldBytes();
    const maps = Object.keys(mapPack), here = maps.filter(mapHere).length;
    const coreHere = minimum.every(done);
    const stale = staleNames();
    let what, note, btn, warn = '';
    const missing = total - have;
    if (storeState === 'none') {
      what = "This browser doesn't keep game data";
      note = 'A private window, or its storage is blocked. Matches still play: each downloads what it needs, every time.';
      btn = '<button class="btn" disabled>Download All</button>';
    } else if (stale.length) {
      const upd = P.sizeOf(stale);
      what = `Out of date: ${stale.length} pack${stale.length === 1 ? '' : 's'}`;
      warn = `<div class="warnbox"><b>The gateway's game data changed.</b> ${stale.length} pack${stale.length === 1 ? '' : 's'} here `
        + `${stale.length === 1 ? 'is' : 'are'} from the earlier data, and no game uses ${stale.length === 1 ? 'it' : 'them'}: `
        + `${esc(stale.join(', '))}, ${mb(upd)} MB. Update gets the new ones and removes the old; the rest is unchanged. `
        + 'The start page updates the core on its own.</div>';
      note = minimum.some(n => stale.includes(n)) ? 'Until then a match downloads the new core first, as on a first visit.'
        : 'Until then a match on those maps downloads them first.';
      btn = `<button class="btn" id="dpUpdate">Update (${mb(upd)} MB)</button>`;
    } else if (!missing) {
      what = `Everything: the core and ${here === 1 ? 'the map' : `all ${here} maps`}`;
      note = 'Every map starts from this browser.';
      btn = '<button class="btn" disabled>All Here</button>';
    } else if (here) {
      what = `The core and ${here} of ${maps.length} maps`;
      note = 'These came from matches played in this browser or from here. The rest download as their matches start, or all now.';
      btn = `<button class="btn" id="dpAll">Download the Rest (${mb(missing)} MB)</button>`;
    } else if (coreHere) {
      what = 'The core, no maps yet';
      note = 'The start page got the core quietly. Download All gets every map now, so no match waits.';
      btn = `<button class="btn" id="dpAll">Download All (${mb(missing)} MB)</button>`;
    } else {
      what = 'Nothing yet';
      note = 'Matches download what they need as they start. Download All gets every map now.';
      btn = `<button class="btn" id="dpAll">Download All (${mb(missing)} MB)</button>`;
    }
    const game = gameHere() ? '<div class="muted" style="margin-top:8px">A game is playing in this browser: downloads and removals wait until it ends.</div>' : '';
    set(el, `<div class="card-title">In This Browser</div>
      <div class="held-line"><span>${what}</span><span class="amount">${mb(have)} of ${mb(total)} MB</span></div>
      <div class="track"><div class="fill" style="width:${total ? (have * 100 / total).toFixed(1) : 0}%"></div></div>
      <div class="muted" style="margin-top:12px">${note}</div>${warn}${game}
      <div class="acts">${btn.replace('<button', gameHere() ? '<button disabled' : '<button')}<button class="btn second" id="dpRemoveAll"${have || h.stale.length ? '' : ' disabled'}${gameHere() ? ' disabled' : ''}>Remove All</button></div>`);
    if ($('dpAll')) $('dpAll').onclick = downloadAll;
    if ($('dpUpdate')) $('dpUpdate').onclick = update;
    if ($('dpRemoveAll')) {
      let armed = 0;
      $('dpRemoveAll').onclick = (e) => {   // a second click within 4 s confirms
        if (performance.now() - armed < 4000) { removeAll(); return; }
        armed = performance.now();
        e.target.textContent = 'Click Again to Remove';
        setTimeout(() => { if ($('dpRemoveAll')) $('dpRemoveAll').textContent = 'Remove All'; }, 4000);
      };
    }
  }

  function unitLabel(key, bytes) {
    if (key === 'core') return `Core and shared (${mb(bytes)} MB)`;
    if (key === 'other') return `Other packs (${mb(bytes)} MB)`;
    const own = mapPack[key];
    const tex = bytes - P.sizeOf([own]) > 0;
    return `${esc(label(key))}${tex ? ', with its textures' : ''} (${mb(bytes)} MB)`;
  }

  function drawLoading(el) {
    const now = performance.now();
    const pct = dl.total ? Math.min(100, Math.floor(dl.done * 100 / dl.total)) : 100;
    const quiet = P.net.last ? (now - P.net.last) / 1000 : (now - job.t0) / 1000;
    const running = dl.state === 'running', paused = dl.state === 'paused', yielded = dl.state === 'yielded', failed = dl.state === 'error';
    const stalled = running && quiet > 5;
    const left = running && P.net.rate > 0 ? Math.ceil((dl.total - dl.done) / P.net.rate) : 0;
    const titles = { all: 'Downloading All', map: 'Downloading ' + (job.map || ''), update: 'Updating', base: 'Downloading' };
    const title = failed ? 'Download Stopped' : paused ? 'Download Paused' : yielded ? 'Waiting for the Game' : titles[job.kind];
    let amount = `${mb(dl.done)} of ${mb(dl.total)} MB`;
    if (running && P.net.rate > 1000) amount += ` &middot; ${mb(P.net.rate)} MB/s`;
    if (left > 0 && left < 3600 && !stalled) amount += ` &middot; about ${left} s left`;
    if (dl.already > 0) amount += ` &middot; resumed: ${mb(dl.already)} MB was already here`;
    // the steps: units in this download, at most five lines
    const mine = units.map(u => ({ key: u.key, names: u.names.filter(n => job.names.includes(n)) })).filter(u => u.names.length);
    const steps = [];
    const unitDone = (u) => u.names.every(n => dl.finished.includes(n) || done(n));
    const firstDone = mine.filter(unitDone);
    const pending = mine.filter(u => !unitDone(u));
    const already = units.find(u => u.key === 'core');
    if (already && minimum.every(done) && !job.names.some(n => minimum.includes(n)) && job.kind === 'all') {
      steps.push(['done', `Core and shared (${mb(P.sizeOf(minimum))} MB): already here`]);
    }
    firstDone.slice(-2).forEach(u => steps.push(['done', unitLabel(u.key, P.sizeOf(u.names))]));
    const cur = pending[0];
    if (cur) {
      const got = cur.names.reduce((s, n) => s + (done(n) || dl.finished.includes(n) ? P.sizeOf([n]) : dl.cur && dl.cur.name === n ? dl.cur.got : P.packState(h, n).have), 0);
      const bytes = P.sizeOf(cur.names);
      steps.push([failed ? 'fail' : 'now', failed
        ? `${unitLabel(cur.key, bytes).replace(/ \([\d.]+ MB\)$/, '')}: ${esc(reason(dl.error))}`
        : `${unitLabel(cur.key, bytes).replace(/ \([\d.]+ MB\)$/, '')} (${mb(got)} of ${mb(bytes)} MB)`]);
      const rest = pending.slice(1);
      if (rest.length) {
        const maps = rest.filter(u => u.key !== 'core' && u.key !== 'other').length;
        const restBytes = rest.reduce((s, u) => s + P.sizeOf(u.names), 0);
        steps.push(['next', failed ? `${maps} more map${maps === 1 ? '' : 's'}: not started` : `${maps} more map${maps === 1 ? '' : 's'} (${mb(restBytes)} MB)`]);
      }
    }
    const icon = { done: '&#10003;', now: '&#9656;', next: '&middot;', fail: '!' };
    const heart = failed
      ? `<span class="beat stalled"></span><span class="warn">${esc(reason(dl.error))} Nothing stops a match: maps not here download as their matches start, as before.</span>`
      : paused ? `<span class="beat off"></span><span>Paused &middot; ${mb(dl.done)} MB kept in this browser. Resume goes on where it stopped.</span>`
        : yielded ? '<span class="beat off"></span><span>A game is playing in this browser: the download waits until it ends.</span>'
          : stalled ? `<span class="beat stalled"></span><span class="warn">No data from the gateway for ${quiet.toFixed(0)} s. Still trying${P.net.retries ? ` (retry ${P.net.retries})` : ''}.</span>`
            : `<span class="beat live"></span><span>Receiving data &middot; last block ${quiet.toFixed(1)} s ago &middot; ${((now - job.t0) / 1000).toFixed(0)} s elapsed</span>`;
    const links = failed ? ['Retry', 'Close'] : paused ? ['Resume', 'Cancel'] : yielded ? ['Cancel'] : ['Pause', 'Cancel'];
    set(el, `<div class="card-title">${esc(title)}</div>
      <div class="pct-row"><span class="pct">${pct}%</span><span class="amount">${amount}</span></div>
      <div class="track"><div class="fill${paused || yielded || failed ? ' paused' : ''}" style="width:${pct}%"></div></div>
      <div class="steps">${steps.map(([c, t]) => `<div class="${c}">${icon[c]} ${t}</div>`).join('')}</div>
      <div class="heart">${heart}<span class="links">${links.map(l => `<button class="link-btn" data-act="${l}">[${l}]</button>`).join('')}</span></div>`);
    el.querySelectorAll('button[data-act]').forEach(b => { b.onclick = () => act(b.dataset.act); });
  }
  function reason(e) {
    if (!e) return 'It stopped.';
    if (e.name === 'QuotaExceededError' || P.store.state === 'full') return 'The browser refused to keep it: this browser is out of room.';
    if (e.status === 401) return 'The play password changed: enter it on the start page.';
    if (e.status === 404) return "The gateway's game data changed.";
    return 'The gateway could not be reached (' + (e.message || e) + ').';
  }
  async function act(what) {
    if (what === 'Pause') dl.pause();
    if (what === 'Resume' || what === 'Retry') { job.t0 = performance.now(); await dl.run(); await after(); }
    if (what === 'Cancel') { dl.cancel(); lsSet('cs.packs.all', null); dl = null; h = await P.held(); }
    if (what === 'Close') { dl = null; lsSet('cs.packs.all', null); h = await P.held(); }
    draw();
  }

  function drawStorage() {
    const el = $('dpStorage');
    const secure = !!(navigator.storage && navigator.storage.estimate) && est;
    const here = heldBytes() + h.stale.reduce((s, m) => s + (m.done ? m.size : m.have || 0), 0);
    let rows, warn = '';
    if (!secure) {
      rows = `<tr><td>This site uses</td><td>${mb(here)} MB <span class="muted">(counted from the packs here)</span></td></tr>`
        + '<tr><td>Free for it</td><td><span class="muted">Not reported: a browser tells a page its free space only over HTTPS.</span></td></tr>'
        + '<tr><td>Kept</td><td><span class="warn">Best effort</span><div class="muted">Persistent storage needs HTTPS too: '
        + 'the browser may clear this data when its disk runs low. Games download it again then.</div></td></tr>';
    } else {
      const used = est.usage || 0, quota = est.quota || 0, free = Math.max(0, quota - used);
      const keep = persisted ? '<span class="ok">Kept</span><div class="muted">The browser keeps this data until you clear it, or no game uses it for ' + P.KEEP_DAYS + ' days.</div>'
        : '<span class="warn">Best effort</span> <button class="link-btn" id="dpKeep">[Ask to Keep]</button>'
          + '<div class="muted">The browser may clear it when the disk runs low.</div>';
      rows = `<tr><td>This site uses</td><td>${mb(used)} MB<div class="meter"><div style="width:${quota ? Math.min(100, used * 100 / quota).toFixed(1) : 0}%"></div></div></td></tr>`
        + `<tr><td>Free for it</td><td>${free < totalBytes() - heldBytes() ? `<span class="warn">${size(free)}</span>` : size(free)} <span class="muted">(the browser's estimate)</span></td></tr>`
        + `<tr><td>Kept</td><td>${keep}</td></tr>`;
      if (free < totalBytes() - heldBytes()) {
        warn = `<div class="warnbox"><b>Nearly full.</b> Room for ${size(free)} more. The browser sets its limit per site from the disk's `
          + "free space, so freeing disk space helps; so does removing maps you don't play.</div>";
      }
    }
    const kiosk = lsGet('cs.packs.keep') === '1';
    set(el, `<div class="card-title">Storage</div><table class="kv">${rows}</table>${warn}
      <label class="kiosk"><input type="checkbox" id="dpKiosk"${kiosk ? ' checked' : ''}><span>Keep downloading while this page is open
      <span class="muted">For a display left on this page: gets whatever is missing, again whenever the gateway's game data changes, and waits while a game plays in this browser.</span></span></label>
      <div class="muted" style="margin-top:8px">${kiosk ? 'Kept whatever its age while Keep downloading is on.'
        : `Maps no game here has used for ${P.KEEP_DAYS} days are removed from this browser.`}</div>`);
    if ($('dpKeep')) $('dpKeep').onclick = async () => {
      try { persisted = await navigator.storage.persist(); } catch (e) { persisted = false; }
      if (!persisted) $('dpKeep').textContent = '[Ask to Keep] (refused)';
      el.__html = null;
      if (persisted) drawStorage();
    };
    $('dpKiosk').onchange = (e) => {
      lsSet('cs.packs.keep', e.target.checked ? '1' : null);
      if (e.target.checked) keepGoing();
    };
  }

  function status(word, cls, fill, fcls) {
    return `<span class="st"><span class="mini"><span class="${fcls || ''}" style="width:${fill}%"></span></span><span class="${cls}">${word}</span></span>`;
  }
  function row(code, name, sizeText, st, action) {
    return `<tr><td>${esc(code)}</td><td class="muted">${name}</td><td class="r">${sizeText}</td><td>${st}</td><td class="r">${action || ''}</td></tr>`;
  }
  const btn = (act, arg, text) => (gameHere() || busy() ? '' : `<button class="link-btn" data-row="${act}" data-arg="${esc(arg)}">[${text}]</button>`);

  /** A pack in flight or waiting in this download: its percent, or Queued. */
  function inJob(names) {
    if (!dl || !busy() || !job) return null;
    const want = names.filter(n => job.names.includes(n) && !done(n) && !dl.finished.includes(n));
    if (!want.length) return null;
    const curName = dl.cur && want.includes(dl.cur.name) ? dl.cur.name : null;
    if (!curName) return status('Queued', 'w-none', 0);
    const bytes = P.sizeOf(want), got = want.reduce((s, n) => s + (n === curName ? dl.cur.got : P.packState(h, n).have), 0);
    const pct = bytes ? Math.floor(got * 100 / bytes) : 0;
    return status(`${pct}%`, 'w-now', pct);
  }

  function baseRow(name, code, text) {
    const s = P.packState(h, name);
    const sizeText = `${mb(s.size)} MB`;
    const j = inJob([name]);
    if (j) return row(code, text, sizeText, j, '');
    if (s.stale) return row(code, text, sizeText, status('Stale', 'w-stale', 100, 'stale'), btn('update', '', 'Update'));
    if (s.done) return row(code, text, sizeText, status('Here', 'w-here', 100, 'here'), '');
    if (s.have) {
      const pct = Math.floor(s.have * 100 / s.size);
      return row(code, text, sizeText, status(`${pct}%`, 'w-none', pct), btn('base', name, 'Download'));
    }
    return row(code, text, sizeText, status('&ndash;', 'w-none', 0), btn('base', name, 'Download'));
  }

  function mapRow(m, name) {
    const own = mapPack[m];
    const tags = (matchesOn[m] || []).map(id => ` &middot; <span class="w-tag">match ${esc(id)}</span>`).join('');
    const text = esc(name || '') + tags;
    if (!own || P.idle(own)) return row(m, text, '&ndash;', status('On demand', 'w-none', 0), '');   // a map the admin added: read from the rest
    const needs = (P.needsFor(m) || []).filter(n => !P.idle(n));
    const s = P.packState(h, own);
    const j = inJob(needs.filter(n => !minimum.includes(n)));
    const missing = mapMissing(m);
    if (j) return row(m, text, `${mb(missing)} MB`, j, '');
    if (notKept.has(m)) return row(m, text, `${mb(missing)} MB`, status('Not kept', 'w-err', 40, 'err'), btn('map', m, 'Download'));
    if (s.stale) return row(m, text, `${mb(s.size)} MB`, status('Stale', 'w-stale', 100, 'stale'), btn('update', '', 'Update'));
    if (needs.every(done)) return row(m, text, `${mb(s.size)} MB`, status('Here', 'w-here', 100, 'here'), btn('remove', m, 'Remove'));
    if (needs.filter(n => !minimum.includes(n)).every(done) && minimum.some(n => P.packState(h, n).stale)) {
      return row(m, text, `${mb(s.size)} MB`, status('Needs core', 'w-stale', 100, 'stale'), '');
    }
    if (s.have > 0) {   // its own pack part way in (a download stopped there)
      const pct = Math.floor(s.have * 100 / s.size);
      return row(m, text, `${mb(missing)} MB`, status(`${pct}%`, 'w-none', pct), btn('map', m, 'Download'));
    }
    return row(m, text, `${mb(missing)} MB`, status('&ndash;', 'w-none', 0), btn('map', m, 'Download'));
  }

  function drawMaps() {
    const head = '<tr><th>Map</th><th></th><th class="r">Size</th><th>Status</th><th></th></tr>';
    const grp = (t) => `<tr class="grp"><td colspan="5">${esc(t)}</td></tr>`;
    const known = new Set();
    const groupRows = (g) => {
      const maps = g.maps.filter(([m]) => Object.prototype.hasOwnProperty.call(mapPack, m));
      maps.forEach(([m]) => known.add(m));
      return maps.length ? grp(g.title) + maps.map(([m, n]) => mapRow(m, n)).join('') : '';
    };
    // Every Map Needs: the core and shared packs, the textures, the extras
    const texHere = textures.filter(done).length;
    const texJob = inJob(textures);
    const base = minimum.map(n => baseRow(n, n === 'hd' ? 'HD Models' : n.charAt(0).toUpperCase() + n.slice(1),
      n === 'core' ? 'Every map: weapons, players' : n === 'shared' ? 'What 2 or more maps use'
        : n === 'hd' ? 'Sharper players and buy menu (Models: HD)' : '')).join('')
      + (textures.length ? row('Textures', `${textures.length} WADs, with their maps`, `${mb(P.sizeOf(textures))} MB`,
        texJob || status(`${texHere} of ${textures.length}`, texHere === textures.length ? 'w-here' : 'w-none',
          Math.round(texHere * 100 / textures.length), texHere === textures.length ? 'here' : ''), '') : '')
      + extras.map(n => row('Extras', 'Files no map opened', `${mb(P.sizeOf([n]))} MB`,
        status('On demand', 'w-none', 0), '')).join('');
    const [first, ...others] = GROUPS;
    const left = `<table class="dt">${head}${grp('Every Map Needs')}${base}${others.map(groupRows).join('')}</table>`;
    let right = `<table class="dt">${head}${first ? groupRows(first) : ''}`;
    const extra = Object.keys(mapPack).filter(m => !known.has(m)).sort();
    if (extra.length) right += grp('Other Maps') + extra.map(m => mapRow(m, '')).join('');
    right += '</table>';
    const el = $('dpMaps');
    set(el, `<div>${left}</div><div>${right}</div>`);
    el.querySelectorAll('button[data-row]').forEach(b => {
      b.onclick = () => {
        const a = b.dataset.row, arg = b.dataset.arg;
        if (a === 'map') downloadMap(arg);
        if (a === 'base') download('base', [arg]);
        if (a === 'remove') removeMap(arg);
        if (a === 'update') update();
      };
    });
  }

  // ---------------------------------------------------------------- the browser's other tabs

  // A game in this browser comes first: the download waits, and goes on when it ends
  P.onMessage(async (m) => {
    if (m.type === 'playing' && dl && dl.state === 'running') dl.pause('yielded');
    if (m.type === 'ended') {
      setTimeout(async () => {
        await refresh();
        if (dl && dl.state === 'yielded') { job.t0 = performance.now(); await dl.run(); await after(); }
        else if (lsGet('cs.packs.keep') === '1') keepGoing();
      }, 1000);
    }
  });
  // The start page's line shows this page's download
  setInterval(() => {
    if (!dl || !job) return;
    const pct = dl.total ? Math.min(100, Math.floor(dl.done * 100 / dl.total)) : 0;
    const left = dl.state === 'running' && P.net.rate > 0 ? Math.ceil((dl.total - dl.done) / P.net.rate) : 0;
    P.post({ type: 'progress', state: dl.state, pct, left: left < 3600 ? left : 0,
      what: job.kind === 'all' ? 'Downloading all' : job.kind === 'update' ? 'Updating' : 'Downloading' });
  }, 1000);
  setInterval(() => { if (dl && busy()) drawHeld(); drawMapsSoon(); }, 250);
  let mapsDue = 0;
  function drawMapsSoon() { if (dl && busy() && performance.now() - mapsDue > 500) { mapsDue = performance.now(); drawMaps(); } }

  /** Keep downloading (a kiosk): everything missing now, and again when the gateway's data changes. */
  async function keepGoing() {
    if (lsGet('cs.packs.keep') !== '1' || gameHere() || busy()) return;
    await refresh();
    if (staleNames().length) await update();
    if (lsGet('cs.packs.keep') === '1' && !gameHere()) await downloadAll();
  }
  setInterval(() => { if (lsGet('cs.packs.keep') === '1') keepGoing(); }, 10 * 60000);

  (async () => {
    await refresh();
    matches().then(draw);
    setInterval(() => matches().then(() => { if (!busy()) drawMaps(); }), 15000);
    if (await P.ask()) { draw(); return; }
    if (lsGet('cs.packs.keep') === '1') keepGoing();
    else if (lsGet('cs.packs.all') === '1') downloadAll();   // a Download All a reload interrupted
  })();
})();
