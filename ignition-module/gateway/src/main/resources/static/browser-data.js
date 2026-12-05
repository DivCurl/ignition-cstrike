// Copyright (C) 2026 Mike Dillmann (DivCurl)
// GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries; see LICENSE and LICENSE-EXCEPTION.
//
// The start page's This Browser line: gets the game data every map needs (the core and shared
// packs) into this browser quietly, as soon as the page opens, and says how that goes in one line.
// It stops at once when a game starts (Host and Play, Join), so the game's tab has the bandwidth;
// the game goes on from where it stopped (client/packs.js). Never a gate: when the browser can't
// keep the data, only the wording changes.
'use strict';
(() => {
  const line = document.getElementById('csData');
  const P = window.CsPacks;
  if (!line || !P) return;
  const lsGet = (k) => { try { return localStorage.getItem(k); } catch (e) { return null; } };
  const mb = (n) => (n / 1e6).toFixed(1);
  const esc = (s) => String(s).replace(/[&<>"]/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;' })[c]);
  const manage = `<span class="links"><a class="stat-link" href="${P.BASE}data">[Manage]</a></span>`;
  const title = '<span class="bar-title">This Browser</span>';
  const set = (html) => { if (line.__html !== html) { line.innerHTML = html; line.__html = html; } };

  // What the line shows: checking, buffering, game (paused for a game here), ready, notKept,
  // saveData, password, preparing, nodata, failed
  let state = 'checking', why = '', dl = null, summary = null, smallQuota = false, kiosk = false, t0 = 0;

  function draw() {
    const now = performance.now();
    // the Game Data page downloading in another tab: its progress here
    const peer = P.peers.progress && now - P.peers.progressAt < 4000 && P.peers.progress.state === 'running' ? P.peers.progress : null;
    if (peer && state !== 'buffering') {
      set(`${title}<span class="beat live"></span><span>${esc(peer.what || 'Downloading')}: ${peer.pct}%${peer.left ? ` &middot; about ${peer.left} s left` : ''}</span>`
        + `<div class="track"><div class="fill" style="width:${peer.pct}%"></div></div><span class="grow"></span>${manage}`);
      return;
    }
    if (state === 'buffering' && dl) {
      const pct = dl.total ? Math.min(100, Math.floor(dl.done * 100 / dl.total)) : 0;
      const quiet = P.net.last ? (now - P.net.last) / 1000 : (now - t0) / 1000;
      const stalled = quiet > 5;
      const left = P.net.rate > 0 ? Math.ceil((dl.total - dl.done) / P.net.rate) : 0;
      const what = kiosk ? 'Keep downloading: getting every map' : 'Getting the core game data every map needs';
      set(`${title}<span class="beat ${stalled ? 'stalled' : 'live'}"></span>`
        + (stalled ? `<span class="warn">No data from the gateway for ${quiet.toFixed(0)} s. Still trying${P.net.retries ? ` (retry ${P.net.retries})` : ''}.</span>`
          : `<span>${what}</span>`)
        + `<div class="track"><div class="fill" style="width:${pct}%"></div></div><span class="num">${pct}%</span>`
        + `<span class="minor">&middot; ${mb(dl.done)} of ${mb(dl.total)} MB${P.net.rate > 1000 ? ` &middot; ${mb(P.net.rate)} MB/s` : ''}</span>`
        + (left > 0 && left < 3600 && !stalled ? `<span>&middot; about ${left} s left</span>` : '') + `<span class="grow"></span>${manage}`);
      return;
    }
    if (state === 'game' && dl) {
      const pct = dl.total ? Math.min(100, Math.floor(dl.done * 100 / dl.total)) : 0;
      set(`${title}<span class="beat off"></span><span>A game is playing in this browser: the core game data waits until it ends</span>`
        + `<div class="track"><div class="fill paused" style="width:${pct}%"></div></div><span class="num">${pct}%</span><span class="grow"></span>${manage}`);
      return;
    }
    const text = {
      checking: "Looking at this browser's game data...",
      game: 'A game is playing in this browser.',
      ready: summary ? `Game data ready in this browser: the core (${mb(summary.core)} MB${P.hdPack() ? ', with the HD models' : ''}) and ${summary.maps} of ${summary.of} maps. `
        + (summary.maps === summary.of ? 'Every map starts from here.' : 'Any other map downloads as its match starts.')
        + (kiosk ? ' Keep downloading: on.' : '') : '',
      notKept: '<span class="warn">Game data isn\'t kept in this browser</span> (a private window, or its storage is full). '
        + 'Matches still play: each downloads what it needs, every time.',
      saveData: `This browser asks to save data: the core game data (${summary ? mb(summary.minimum) : '?'} MB) downloads as a match starts. `
        + '<button class="link-btn" id="csDataNow">[Get It Now]</button>',
      off: 'The core game data was removed from this browser on the Game Data page: matches download what they need as they start.',
      password: 'The game data comes to this browser once it has the play password.',
      preparing: 'The gateway is still preparing the game data.',
      nodata: 'No game data on the gateway yet.',
      failed: `<span class="warn">Getting the core game data stopped</span> (${esc(why)}). Matches still play: each downloads what it needs.`,
    }[state] || '';
    const beat = state === 'ready' ? 'idle' : state === 'failed' ? 'stalled' : 'off';
    set(`${title}<span class="beat ${beat}"></span><span class="grow">${text}</span>${manage}`);
    const now2 = document.getElementById('csDataNow');
    if (now2 && !now2.__on) {
      now2.__on = true;
      now2.addEventListener('click', () => { start(true); });
    }
  }
  setInterval(draw, 250);

  /** The index, the store and what's here; then the minimum (or, with keep downloading on, everything) if missing. */
  async function check() {
    state = 'checking';
    draw();
    try {
      await P.loadIndex();
      await P.prune();   // an earlier data's archives, and those no game used for a month
    } catch (e) {
      state = e.status === 401 ? 'password' : e.status === 503 ? 'preparing' : 'nodata';
      draw();
      if (e.status === 503) setTimeout(check, 30000);
      return;
    }
    kiosk = lsGet('cs.packs.keep') === '1';
    const kept = await P.probe();
    try {
      // a private window's small quota: the core is still fetched (this session's game needs it), but not kept
      if (navigator.storage && navigator.storage.estimate) smallQuota = ((await navigator.storage.estimate()).quota || Infinity) < 300e6;
    } catch (e) { /* not reported */ }
    await summarize();
    if (kept !== 'ok' && kept !== 'full') {   // no store at all: nothing to buffer into
      state = 'notKept';
      draw();
      return;
    }
    start(false);
  }

  async function summarize() {
    const h = await P.held();
    const idx = P.index;
    const min = P.minimum();
    const maps = Object.keys(idx.maps || {});
    summary = {
      minimum: P.sizeOf(min),
      core: min.reduce((s, n) => s + (P.packState(h, n).done ? P.sizeOf([n]) : 0), 0),
      of: maps.length,
      maps: maps.filter(m => (P.needsFor(m) || []).every(n => P.idle(n) || P.packState(h, n).done)).length,
      missing: (kiosk ? P.fetchable() : min).filter(n => !P.packState(h, n).done),
    };
    return summary;
  }

  async function start(now) {
    if (!summary.missing.length) {
      state = smallQuota ? 'notKept' : 'ready';
      draw();
      return;
    }
    if (!now && lsGet('cs.packs.noBuffer') === '1' && !kiosk) { state = 'off'; draw(); return; }
    if (!now && navigator.connection && navigator.connection.saveData) { state = 'saveData'; draw(); return; }
    if (await P.ask()) { state = 'game'; draw(); return; }
    dl = new P.Downloader(summary.missing, { onChange: draw });
    state = 'buffering';
    t0 = performance.now();
    draw();
    await dl.run();
    if (dl.state === 'done') {
      await summarize();
      state = smallQuota ? 'notKept' : 'ready';
    } else if (dl.state === 'error') {
      const e = dl.error || {};
      state = P.store.state === 'full' || P.store.state === 'none' || e.name === 'QuotaExceededError' ? 'notKept' : 'failed';
      why = e.status === 401 ? 'the play password changed' : e.status === 404 ? "the gateway's game data changed" : (e.message || String(e));
      if (e.status === 404) setTimeout(check, 2000);
      else if (state === 'failed') setTimeout(check, 60000);
    }
    draw();
  }

  /** Stops at once for a game in this browser; goes on if none starts after all. */
  let resumeTimer = 0;
  function yieldToGame() {
    if (!dl || state !== 'buffering') return;
    dl.pause('yielded');
    state = 'game';
    draw();
    clearTimeout(resumeTimer);
    resumeTimer = setTimeout(() => { if (state === 'game' && !P.gameRunning()) resume(); }, 15000);   // a click that didn't start one
  }
  async function resume() {
    if (state !== 'game') return;
    await summarize();
    start(false);
  }
  // Host and Play, Join (the card's and the Matches list's), the name dialog's
  // button: the game's tab opens with these
  document.addEventListener('click', (e) => {
    const b = e.target && e.target.closest ? e.target.closest('#mpHost, #joinGo, #nameOk, #playOk, button.join') : null;
    if (b) yieldToGame();
  }, true);
  P.onMessage((m) => {
    if (m.type === 'playing') yieldToGame();
    if (m.type === 'ended') setTimeout(() => (state === 'game' ? resume() : check()), 1000);
  });
  // Models on the Player bar: HD gets the HD models with the core; Original removes them from this
  // browser (they come back with HD)
  const models = document.getElementById('csModels');
  if (models) {
    models.addEventListener('change', async () => {
      if (state === 'game') return;   // looked at again when the game ends
      if (dl && state === 'buffering') dl.pause();
      if (!P.wantHd() && P.index && P.info('hd')) await P.remove(['hd']);
      check();
    });
  }

  check();
})();
