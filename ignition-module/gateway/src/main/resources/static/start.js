// Copyright (C) 2026 Mike Dillmann (DivCurl)
// GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries; see LICENSE and LICENSE-EXCEPTION.
//
// Start page: keeps the Player bar's settings and the host's choices in this browser, signs players
// in and out, hosts and joins matches, and opens the play page in a tab of its own.
'use strict';
(() => {
  const $ = (id) => document.getElementById(id);
  const BASE = '/system/cstrike/';
  // The browser's storage may be blocked: the page still works, without remembering
  const lsGet = (k) => { try { return localStorage.getItem(k); } catch (e) { return null; } };
  const lsPut = (k, v) => { try { localStorage.setItem(k, v); } catch (e) { /* this visit only */ } };
  const keepValue = (el, key) => {
    const v = lsGet(key);
    if (v !== null && (el.tagName !== 'SELECT' || [...el.options].some(o => o.value === v && !o.disabled))) el.value = v;
    el.addEventListener('change', () => lsPut(key, el.value));
  };
  // The Player bar's settings, for the play page (cspace.js reads cs.fps, csdiag.js cs.diag). Models:
  // the page's default is HD where the gateway has the HD pack; a choice of Original is kept here
  for (const [id, key] of Object.entries({ csRenderer: 'cs.renderer', csRes: 'cs.res', csFps: 'cs.fps', csModels: 'cs.models', csDiag: 'cs.diag' })) {
    if ($(id)) keepValue($(id), key);
  }
  // The host's last choices (the map, the limits, the bots), so hosting again is one click
  const HOST_FIELDS = { mpMap: 'map', mpMax: 'maxPlayers', mpFF: 'friendlyFire', mpTime: 'timeLimit', mpRound: 'roundTime',
    mpWin: 'winLimit', mpFreeze: 'freezeTime', mpBuy: 'buyTime', mpMoney: 'startMoney', mpSteps: 'footsteps', mpCam: 'deathCamera',
    mpBotFill: 'bots', mpBotSkill: 'botDifficulty' };
  for (const [id, name] of Object.entries(HOST_FIELDS)) {
    if ($(id)) keepValue($(id), 'cs.host.' + name);
  }
  // Fill With Bots To: at most Max Players (the gateway caps it there anyway), and the hint says
  // what it'll do
  const MAX_BOTS = 16;
  const capBots = () => {
    const fill = $('mpBotFill'), max = $('mpMax');
    if (!fill || !max) return;
    const slots = Number(max.value) || 12;
    const top = Math.min(slots, MAX_BOTS);
    const want = Number(lsGet('cs.host.bots') || fill.value) || 0;
    const counts = [...new Set([4, 6, 8, 10, 12, MAX_BOTS].filter(n => n < top).concat(top))];
    fill.innerHTML = '<option value="0">No bots</option>' + counts.map(n => `<option value="${n}">${n} players</option>`).join('');
    fill.value = String(want > 0 ? counts.reduce((best, n) => (n <= want ? n : best), counts[0]) : 0);
    const n = Number(fill.value);
    // The game keeps one place free for people joining (bot_auto_vacate): a fill to every place
    // leaves one bot fewer
    const withYou = Math.min(n - 1, slots - 2), alone = Math.min(n, slots - 1);
    $('mpBotHint').textContent = n === 0
      ? `No bots: only people play. At most ${MAX_BOTS} bots: each one costs the gateway's processor.`
      : `Fills the match to ${n} players: ${withYou} bots and you (${alone} bots with Start Server Only), one bot fewer for each person who joins. `
        + (n >= slots ? 'The game keeps one place free for people joining. ' : '')
        + (top < MAX_BOTS ? `Max Players caps it at ${top}.` : `At most ${MAX_BOTS} bots: each one costs the gateway's processor.`)
        + (n > 0 && navPending.includes($('mpMap').value) ? ' ' + BOTS_WAITING : '');
  };
  // Maps the gateway hasn't made the bots' navigation file for yet: their bots join later
  const navPending = (($('mpMap') && $('mpMap').dataset.navPending) || '').split(',').filter(Boolean);
  const BOTS_WAITING = 'Bots join once the gateway has learned this map (the first time only, a few minutes).';
  if ($('mpBotFill') && $('mpBotHint')) {
    capBots();
    $('mpMax').addEventListener('change', capBots);
    $('mpMap').addEventListener('change', capBots);
    $('mpBotFill').addEventListener('change', () => { lsPut('cs.host.bots', $('mpBotFill').value); capBots(); });
  }
  if ($('mpMore')) {
    $('mpMore').addEventListener('click', (e) => {
      e.preventDefault();
      const open = $('mpMoreFields').classList.toggle('open');
      $('mpMore').textContent = open ? '[Fewer Settings]' : '[More Settings]';
    });
  }

  // The name in the game (cs.name, for the play page): the signed-in player's; anonymous, none
  const signedAs = ($('acct') && $('acct').dataset.player) || '';
  lsPut('cs.name', signedAs);

  // Games open in their own tab, so this page stays as it is. One tab for the game: joining another
  // match while one runs replaces it there. A tab may only be opened during the click itself (else
  // the browser blocks it as a pop-up), so the play password's state is read when this page loads.
  const GAME_TAB = 'cstrike-game';
  // This page in the game's own tab (its Back where the tab can't close, the play password asked
  // again, a typed address) would find itself by that name, and the next game would load over it
  if (window.name === GAME_TAB) window.name = '';
  const openGame = (url, tab) => {
    const w = tab || window.open(url, GAME_TAB);
    if (!w) { location.href = url; return; }   // tabs blocked: play here
    if (tab) w.location.href = url;
    w.focus();
  };
  let access = null;   // { playRequired, playAllowed }
  fetch(BASE + 'admin/state', { cache: 'no-store' }).then(r => r.json()).then(s => { access = s; }).catch(() => {});
  const needsPassword = () => access && access.playRequired && !access.playAllowed;

  // The play password (when the admin turned it on): asked once, then a pass kept 30 days
  const dialog = $('playDialog');
  let pending = null;   // a play page to open, or a function to run, once the password is in
  const askPassword = (then) => {
    pending = then;
    $('playMsg').textContent = '';
    $('playPw').value = '';
    dialog.classList.add('visible');
    setTimeout(() => $('playPw').focus(), 50);
  };
  const sendPassword = () => {
    $('playMsg').textContent = '';
    // The game's tab opens now, during the click, and gets the play page once the password is in
    // (pending.game: a start that opens a game, given that tab)
    const tab = typeof pending === 'string' || (pending && pending.game) ? window.open('', GAME_TAB) : null;
    fetch(BASE + 'auth', { method: 'POST', body: new URLSearchParams({ password: $('playPw').value }) })
      .then(r => r.json().catch(() => ({})).then(j => { if (!r.ok) throw new Error(j.error || 'Request failed (' + r.status + ')'); }))
      .then(() => {
        dialog.classList.remove('visible');
        if (access) access.playAllowed = true;
        const then = pending;
        pending = null;
        if (typeof then === 'function') then(tab);
        else if (then) openGame(then, tab);
      })
      .catch(e => {
        if (tab) tab.close();
        $('playMsg').textContent = e.message;
        $('playPw').select();
      });
  };
  $('playOk').addEventListener('click', sendPassword);
  $('playPw').addEventListener('keydown', (e) => { if (e.key === 'Enter') sendPassword(); });
  $('playCancel').addEventListener('click', () => dialog.classList.remove('visible'));
  $('playAdmin').addEventListener('click', () => { dialog.classList.remove('visible'); if (window.openAdminSettings) window.openAdminSettings(); });
  if (/[?&]play=1/.test(location.search)) askPassword(null);   // sent back from the play page

  const post = async (path, fields) => {
    const r = await fetch(BASE + path, { method: 'POST', body: new URLSearchParams(fields) });
    const j = await r.json().catch(() => ({}));
    if (r.status === 401 && j.needPassword) throw Object.assign(new Error('The play password is needed.'), { needPassword: true });
    if (!r.ok) throw Object.assign(new Error(j.error || 'Request failed (' + r.status + ')'), { status: r.status });
    return j;
  };

  // ---- A name for matches: the signed-in player's, else Name in Matches (cs.matchName) ----
  // An anonymous player is asked for one when it is empty, and always when arriving by a shared
  // link (prefilled with the name used before), before joining. The dialog's button is a click,
  // so the game's tab can open.
  const NAME_OK = /^[A-Za-z0-9 _.-]{1,15}$/;
  const storedName = () => lsGet('cs.matchName') || '';
  const keepName = (n) => lsPut('cs.matchName', n);
  if ($('mpName') && !signedAs) {
    $('mpName').value = storedName();
    $('mpName').addEventListener('change', () => { if (NAME_OK.test(typedName())) keepName(typedName()); });
  }
  const typedName = () => ($('mpName') && !signedAs ? $('mpName').value.trim().replace(/\s+/g, ' ') : '');
  let nameThen = null, nameOnCancel = null;
  // always: the dialog even when a name is known (a shared link: nothing joins without a click)
  const askName = (title, button, match, then, always, onCancel) => {
    const typed = typedName();
    if (!always && (signedAs || NAME_OK.test(typed))) {
      if (!signedAs) keepName(typed);
      then();
      return;
    }
    nameThen = then;
    nameOnCancel = onCancel || null;
    $('nameTitle').textContent = title;
    $('nameOk').textContent = button;
    $('nameMatch').textContent = match || '';
    $('nameAsk').value = signedAs || typed || storedName();
    $('nameAsk').readOnly = !!signedAs;   // a signed-in player plays under their sign-in name
    $('nameSignIn').style.display = signedAs ? 'none' : '';
    $('nameMsg').textContent = '';
    $('nameDialog').classList.add('visible');
    setTimeout(() => { (signedAs ? $('nameOk') : $('nameAsk')).focus(); if (!signedAs) $('nameAsk').select(); }, 50);
  };
  const closeName = () => $('nameDialog').classList.remove('visible');
  const cancelName = () => { closeName(); if (nameOnCancel) nameOnCancel(); };
  const submitName = () => {
    const v = $('nameAsk').value.trim().replace(/\s+/g, ' ');
    if (!signedAs) {
      if (!NAME_OK.test(v)) {
        $('nameMsg').textContent = 'A name is 1 to 15 letters, digits, spaces, dots, dashes or underscores.';
        return;
      }
      if ($('mpName')) $('mpName').value = v;
      keepName(v);
    }
    closeName();
    const then = nameThen;
    nameThen = null;
    if (then) then();
  };
  $('nameOk').addEventListener('click', submitName);
  $('nameAsk').addEventListener('keydown', (e) => {
    if (e.key === 'Enter') submitName();
    if (e.key === 'Escape') cancelName();
  });
  $('nameCancel').addEventListener('click', cancelName);
  // Signing in reloads the page; a shared link's ?match= is kept, so it joins under the sign-in name
  $('nameSignIn').addEventListener('click', () => { closeName(); openSignIn(); });

  // ---- Host a Match ----
  const playMatch = (id) => BASE + 'play?match=' + encodeURIComponent(id) + '&named=1&res=' + encodeURIComponent(($('csRes') || {}).value || 'native')
    + '&models=' + (($('csModels') || {}).value === 'hd' ? 'hd' : 'original');
  const mpErr = (t) => { if ($('mpErr')) $('mpErr').textContent = t; };
  const listErr = (t) => { if ($('mpListErr')) $('mpListErr').textContent = t; };
  // A match's server runs on the gateway: the first one compiles it (a few seconds), so creating
  // retries meanwhile
  const createMatch = async (say) => {
    const fields = { name: signedAs || typedName(), persistent: $('mpPersist') && $('mpPersist').checked ? '1' : '0' };
    for (const [id, name] of Object.entries(HOST_FIELDS)) if ($(id)) fields[name] = $(id).value;
    for (let i = 0; ; i++) {
      try {
        return (await post('mp/create', fields)).id;
      } catch (e) {
        if (e.status !== 409 || !/getting ready/.test(e.message) || i >= 60) throw e;
        say('Getting the game server ready (the first match takes a few seconds)...');
        await new Promise(r => setTimeout(r, 1000));
      }
    }
  };
  const withPassword = (fn) => (needsPassword() ? askPassword(fn) : fn());
  if ($('mpHost')) {
    $('mpHost').addEventListener('click', () => {
      mpErr('');
      // held: the tab the play password's click opened
      const host = (held) => {
        const tab = held || window.open('', GAME_TAB);   // now, during the click: a tab opened later is a blocked pop-up
        createMatch(mpErr).then(id => {
          mpErr('');
          openGame(playMatch(id), tab);
          setTimeout(() => location.reload(), 1500);
        }).catch(e => {
          if (tab) tab.close();
          if (e.needPassword) askPassword(host);
          else mpErr(e.message);
        });
      };
      host.game = true;
      askName('Host a Match', 'Host and Play', '', () => withPassword(host));
    });
    // Start Server Only: back here with the match in view (hosted=1: its host chooses whether to join)
    $('mpServer').addEventListener('click', () => {
      mpErr('');
      const start = () => createMatch(mpErr).then(id => { location.href = BASE + '?match=' + encodeURIComponent(id) + '&hosted=1'; })
        .catch(e => (e.needPassword ? askPassword(start) : mpErr(e.message)));
      withPassword(start);
    });
  }

  // ---- Joining: the Matches card's Join, the Join card, and shared links ----
  const rowOf = (id) => [...document.querySelectorAll('tr[data-match]')].find(r => r.dataset.match === id);
  const joinMatch = (id) => {
    const url = playMatch(id);
    if (needsPassword()) askPassword(url);
    else openGame(url);
  };
  const askAndJoin = (id, always, onCancel) => {
    const row = rowOf(id);
    askName('Join Match', 'Join', row ? row.dataset.label : '', () => joinMatch(id), always, onCancel);
  };
  document.addEventListener('click', (e) => {
    const b = e.target.closest('.mp-join, .mp-link, .mp-end');
    if (!b) return;
    const id = b.dataset.match;
    if (b.classList.contains('mp-join')) {
      askAndJoin(id);
    } else if (b.classList.contains('mp-link')) {
      // The shared link opens this page, which asks the name before joining
      const url = location.origin + BASE + 'join?match=' + encodeURIComponent(id);
      const done = () => { b.textContent = 'Copied'; setTimeout(() => { b.textContent = 'Link'; }, 2000); };
      if (navigator.clipboard && window.isSecureContext) navigator.clipboard.writeText(url).then(done, () => window.prompt('Link to this match:', url));
      else window.prompt('Link to this match:', url);   // the clipboard needs HTTPS (or localhost)
    } else if (!b.classList.contains('confirm')) {   // End: a second click within 4 s ends it
      b.classList.add('confirm');
      b.textContent = 'Sure?';
      setTimeout(() => { b.classList.remove('confirm'); b.textContent = 'End'; }, 4000);
    } else {
      b.disabled = true;
      post('mp/end', { id }).then(() => location.reload()).catch(err => { b.disabled = false; listErr(err.message); });
    }
  });

  // The Join card: a pasted link (its match=) or an ID read out (the start of the match's id)
  const joinErr = (t) => { $('joinErr').textContent = t; };
  const joinTyped = async () => {
    joinErr('');
    const text = $('joinId').value.trim();
    const m = /[?&]match=([0-9a-fA-F]{1,32})/.exec(text) || /^#?([0-9a-fA-F]{1,32})$/.exec(text);
    if (!m) { joinErr('Paste a match link, or type its ID (such as a41c).'); return; }
    const want = m[1].toLowerCase();
    let list;
    try {
      list = (await (await fetch(BASE + 'mp/matches', { cache: 'no-store' })).json()).matches || [];
    } catch (e) {
      joinErr('The gateway could not be reached.');
      return;
    }
    const found = list.filter(x => x.id.startsWith(want));
    if (!found.length) { joinErr('No match with that ID is running.'); return; }
    if (found.length > 1) { joinErr('More than one match starts with that ID: type more of it.'); return; }
    // the name dialog's click opens the game's tab (this one came after a fetch)
    const row = rowOf(found[0].id);
    askName('Join Match', 'Join', row ? row.dataset.label : '', () => joinMatch(found[0].id), true);
  };
  $('joinGo').addEventListener('click', joinTyped);
  $('joinId').addEventListener('keydown', (e) => { if (e.key === 'Enter') joinTyped(); });

  // A shared link (?match=ID): that match in view, joined once a name is chosen (or why not). The
  // link is then taken out of the address, so a reload or the Back button doesn't join again;
  // signing in from the name dialog keeps it, to join under the new sign-in after the reload
  {
    const q = new URLSearchParams(location.search);
    const linked = (q.get('match') || '').toLowerCase().replace(/[^0-9a-f]/g, '').slice(0, 32);
    const dropLink = () => { if (location.search) history.replaceState(null, '', location.pathname); };
    if (linked) {
      const row = [...document.querySelectorAll('tr[data-match]')].find(r => r.dataset.match.startsWith(linked));
      if (row) {
        row.classList.add('picked');
        row.scrollIntoView({ block: 'center' });
        const b = row.querySelector('.mp-join');
        if (b && !b.disabled && !q.has('hosted')) {
          askName('Join Match', 'Join', row.dataset.label, () => { dropLink(); joinMatch(row.dataset.match); }, true, dropLink);
        } else {
          if (b && b.disabled) listErr("That match can't be joined right now (it's full).");
          dropLink();
        }
      } else {
        listErr('That match has ended.');
        dropLink();
      }
    }
  }

  // ---- Sign In: a name and a password find the player's settings on the gateway, from any browser ----
  // A pair the gateway hasn't seen asks before making a new player (a mistyped password shows there)
  const sd = $('signDialog');
  const signPane = (pane) => {
    $('signForm').style.display = pane === 'form' ? '' : 'none';
    $('signNew').style.display = pane === 'new' ? '' : 'none';
  };
  const say = (el, text, ok) => { el.className = 'd-msg' + (ok ? ' ok' : ''); el.textContent = text; };
  function openSignIn() {
    signPane('form');
    say($('signMsg'), '');
    $('signPw').value = '';
    sd.classList.add('visible');
    setTimeout(() => ($('signName').value ? $('signPw') : $('signName')).focus(), 50);
  }
  const closeSignIn = () => sd.classList.remove('visible');
  const signIn = async (create) => {
    const msg = create ? $('signNewMsg') : $('signMsg');
    const buttons = [$('signOk'), $('signCreate')];
    say(msg, create ? 'Creating the player...' : 'Checking...', true);
    buttons.forEach((b) => { b.disabled = true; });
    try {
      const j = await post('player/signin', { name: $('signName').value.trim(), password: $('signPw').value, create: create ? '1' : '0' });
      if (j.new) {
        $('signNewName').textContent = j.name;
        $('signNewName2').textContent = j.name;
        $('signCreate').textContent = 'Create Player ' + j.name;
        say($('signNewMsg'), '');
        signPane('new');
        return;
      }
      say(msg, j.created ? 'Welcome, ' + j.name + '. Your keys and game settings are kept on the gateway from now on.'
        : 'Welcome back, ' + j.name + '.', true);
      setTimeout(() => location.reload(), 1400);   // the Player bar, signed in
    } catch (e) {
      if (e.needPassword) {
        closeSignIn();
        askPassword(() => { sd.classList.add('visible'); signIn(create); });
      } else {
        say(msg, e.message);
      }
    } finally {
      buttons.forEach((b) => { b.disabled = false; });
    }
  };
  if ($('signIn')) $('signIn').addEventListener('click', openSignIn);
  if ($('signOut')) {
    $('signOut').addEventListener('click', async () => {
      await post('player/signout', {}).catch(() => {});
      location.reload();
    });
  }
  $('signOk').addEventListener('click', () => signIn(false));
  $('signCreate').addEventListener('click', () => signIn(true));
  $('signBack').addEventListener('click', openSignIn);
  $('signCancel').addEventListener('click', closeSignIn);
  for (const id of ['signName', 'signPw']) {
    $(id).addEventListener('keydown', (e) => {
      if (e.key === 'Enter') signIn(false);
      if (e.key === 'Escape') closeSignIn();
    });
  }
})();
