// Copyright (C) 2026 Mike Dillmann (DivCurl)
// GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries; see LICENSE and LICENSE-EXCEPTION.
//
// The start page's Admin Settings: first-visit setup of the master password (with the setup code
// from the gateway log), login, and the settings dialog (play password, matches at once, learning
// maps for bots, storage per player and for all players, the connection log, game events as tags,
// master password), all saved by one Save Changes. Talks to /system/cstrike/admin/*.
(function () {
  'use strict';

  var API = '/system/cstrike/admin/';
  var state = null;
  var changed = false;   // reload the page when the dialog closes, so it shows the new settings

  function $(id) { return document.getElementById(id); }

  function post(action, params) {
    return fetch(API + action, { method: 'POST', body: new URLSearchParams(params || {}) })
      .then(function (r) {
        return r.json().catch(function () { return {}; }).then(function (j) {
          if (!r.ok) {
            var e = new Error(j.error || ('Request failed (' + r.status + ')'));
            e.field = j.field || null;   // the setting refused (admin/settings)
            throw e;
          }
          return j;
        });
      });
  }

  function loadState() {
    return fetch(API + 'state').then(function (r) {
      if (!r.ok) throw new Error('Admin state unavailable (' + r.status + ')');
      return r.json();
    }).then(function (s) { state = s; return s; });
  }

  // ── building blocks ──────────────────────────────────────────────────────────
  function el(tag, attrs, children) {
    var e = document.createElement(tag);
    Object.keys(attrs || {}).forEach(function (k) {
      if (k === 'text') e.textContent = attrs[k];
      else if (k === 'onclick') e.addEventListener('click', attrs[k]);
      else e.setAttribute(k, attrs[k]);
    });
    (children || []).forEach(function (c) { if (c) e.appendChild(c); });
    return e;
  }

  function input(id, type, attrs) {
    var a = { id: id, type: type || 'text', autocomplete: 'off', spellcheck: 'false' };
    Object.keys(attrs || {}).forEach(function (k) { a[k] = attrs[k]; });
    return el('input', a);
  }

  function field(label, control, hint) {
    return el('div', { 'class': 'd-field' }, [
      el('label', { text: label }), control,
      hint ? el('div', { 'class': 'd-hint', text: hint }) : null
    ]);
  }

  function msg(id) { return el('div', { id: id, 'class': 'd-msg' }); }

  function say(id, text, ok) {
    var m = $(id);
    if (!m) return;
    m.textContent = text || '';
    m.className = 'd-msg' + (ok ? ' ok' : '');
  }

  function show(content) {
    var box = $('adminBox');
    box.innerHTML = '';
    box.appendChild(content);
    $('adminDialog').classList.add('visible');
    var first = box.querySelector('input:not([type=checkbox])');
    if (first) setTimeout(function () { first.focus(); }, 50);
  }

  function close() {
    $('adminDialog').classList.remove('visible');
    if (changed) location.reload();
  }

  function onEnter(ids, fn) {
    ids.forEach(function (id) {
      var i = $(id);
      if (i) i.addEventListener('keydown', function (e) { if (e.key === 'Enter') fn(); });
    });
  }

  // ── setting the master password (first visit, or forgotten) ─────────────────
  function openSetup(reset) {
    show(el('div', {}, [
      el('div', { 'class': 'd-title', text: reset ? 'Reset Master Password' : 'Welcome to Ignition Counter-Strike' }),
      el('p', { 'class': 'd-text', text: reset
        ? 'Enter the setup code from the gateway log and choose a new master password.'
        : 'Choose a master password to finish setting up. It opens Admin Settings, where you can require a password to play (off by default) and set how much each player may keep on the gateway.' }),
      field('Setup Code', input('aCode', 'text', { placeholder: 'XXXX-XXXX-XXXX' }),
        'Printed in the gateway log at every start: search for "setup code". In Docker: docker logs <container> | grep "setup code"'),
      field('New Master Password', input('aPw', 'password', { placeholder: 'At least 8 characters' })),
      field('Confirm Password', input('aPw2', 'password')),
      msg('aMsg'),
      el('div', { 'class': 'd-actions' }, [
        el('button', { 'class': 'btn', text: 'Set Password', onclick: submitSetup }),
        el('button', { 'class': 'd-link', text: reset ? 'Cancel' : 'Not Now', onclick: function () {
          try { sessionStorage.setItem('hlSetupLater', '1'); } catch (x) { }
          close();
        } })
      ])
    ]));
    onEnter(['aCode', 'aPw', 'aPw2'], submitSetup);
  }

  function submitSetup() {
    if ($('aPw').value !== $('aPw2').value) { say('aMsg', 'The passwords do not match.'); return; }
    say('aMsg', 'Saving...', true);
    post('setup', { code: $('aCode').value, password: $('aPw').value })
      .then(function (j) { changed = true; return loadState().then(function () { openSettings(j.warning); }); })
      .catch(function (e) { say('aMsg', e.message); });
  }

  // ── login ────────────────────────────────────────────────────────────────────
  function openLogin() {
    show(el('div', {}, [
      el('div', { 'class': 'd-title', text: 'Admin Settings' }),
      el('p', { 'class': 'd-text', text: 'Enter the master password.' }),
      input('aLogin', 'password', { placeholder: 'Master password' }),
      msg('aMsg'),
      el('div', { 'class': 'd-actions' }, [
        el('button', { 'class': 'btn', text: 'Log In', onclick: submitLogin }),
        el('button', { 'class': 'd-link', text: 'Cancel', onclick: close })
      ]),
      el('button', { 'class': 'd-link block', text: 'Forgot it? Reset with the setup code', onclick: function () { openSetup(true); } })
    ]));
    onEnter(['aLogin'], submitLogin);
  }

  function submitLogin() {
    say('aMsg', 'Checking...', true);
    post('login', { password: $('aLogin').value })
      .then(function () {
        changed = true;
        if (window.csAdminReturn) { location.reload(); return; }   // an admin-only page (Metrics, Connections): back to it
        return loadState().then(function () { openSettings(); });
      })
      .catch(function (e) { say('aMsg', e.message); $('aLogin').select(); });
  }

  // ── the settings dialog ──────────────────────────────────────────────────────
  // Every setting is saved by the one Save Changes at the bottom, in one request (admin/settings):
  // the gateway checks them all before it saves any, and a refusal names its field, shown beside it.
  // Delete All Now is an action, not a setting: it has its own button and second click.

  // The server's parameter for each control, for its refusals
  var FIELD_IDS = { maxMatches: 'sMax', storeMb: 'sStore', totalMb: 'sTotal', playPassword: 'sPlayPw', keepDays: 'cKeep',
    proxies: 'cProxies', tagsEnabled: 'tOn', masterCurrent: 'mCur', masterNew: 'mNew' };
  var base = {};          // each control's value as last loaded or saved
  var connLoaded = false, tagsLoaded = false, masterOpen = false;
  var closeArmed = 0;

  function valueOf(i) { return i.type === 'checkbox' ? i.checked : i.value; }

  function track(ids) { ids.forEach(function (id) { var i = $(id); if (i) base[id] = valueOf(i); }); }

  function isDirty() {
    if (masterOpen && ($('mCur').value || $('mNew').value || $('mNew2').value)) return true;
    return Object.keys(base).some(function (id) { var i = $(id); return i && valueOf(i) !== base[id]; });
  }

  // The bar's state: Save Changes is live only with something to save, and says so beside it
  function refresh(keepMsg) {
    var b = $('sSave');
    if (!b) return;
    var dirty = isDirty();
    b.disabled = !dirty;
    if (closeArmed && !dirty) disarmClose();
    if (keepMsg) return;
    var m = $('sMsg');
    if (dirty) { m.textContent = 'Unsaved changes.'; m.className = 'd-msg pending'; }
    else if (m.className.indexOf('pending') >= 0) { m.textContent = ''; m.className = 'd-msg'; }
  }

  function errEl(id) { return el('div', { id: 'e_' + id, 'class': 'd-err' }); }

  function fieldErr(id, text) {
    var e = $('e_' + id), i = $(id);
    if (e) e.textContent = text || '';
    if (i) i.classList.toggle('bad', !!text);
  }

  function clearErrs() {
    Array.prototype.forEach.call(document.querySelectorAll('#adminBox .d-err[id^="e_"]'), function (e) {
      fieldErr(e.id.slice(2), '');
    });
  }

  function section(text, link, href) {
    var attrs = { 'class': 'd-section' };
    if (link) attrs.style = 'display:flex;align-items:baseline';
    return el('div', attrs, link ? [
      document.createTextNode(text),
      el('a', { href: href, style: 'margin-left:auto;font-size:11px;font-weight:normal;letter-spacing:1px', text: link })
    ] : [document.createTextNode(text)]);
  }

  function openSettings(warning) {
    if (!state || state.setupRequired) { openSetup(false); return; }
    if (!state.admin) { openLogin(); return; }
    var s = state;
    base = {};
    connLoaded = tagsLoaded = masterOpen = false;
    closeArmed = 0;

    var req = el('input', { type: 'checkbox', id: 'sReq' });
    req.checked = !!s.playRequired;
    var pw = input('sPlayPw', 'text', { placeholder: 'No password set' });
    pw.value = s.playPassword || '';
    var learn = el('input', { type: 'checkbox', id: 'sLearn' });
    learn.checked = !!s.learnMaps;
    // The maps learned so far, when the gateway says
    var learned = typeof s.navMaps === 'number'
      ? ' ' + (s.navMaps - s.navMissing) + ' of ' + s.navMaps + ' maps learned' + (s.navMaking ? ', ' + s.navMaking + ' being learned now.' : '.')
      : '';

    var box = el('div', {}, [
      el('div', { 'class': 'd-title', text: 'Admin Settings' }),
      !s.persistent ? el('div', { 'class': 'd-msg', text: 'Settings could not be saved on the gateway; changes last until the next restart.' }) : null,

      section('Play Password'),
      el('label', { 'class': 'check', style: 'margin: 0 0 10px 0' }, [req, document.createTextNode(' Require a password to play')]),
      el('div', { 'class': 'd-row' }, [
        pw,
        el('button', { 'class': 'd-small-btn', type: 'button', text: 'Generate', onclick: function () {
          post('generate').then(function (j) {
            $('sPlayPw').value = j.password;
            fieldErr('sPlayPw', '');
            refresh();
          }).catch(function (e) { fieldErr('sPlayPw', e.message); });
        } }),
        el('button', { 'class': 'd-small-btn', type: 'button', text: 'Copy', onclick: function () { copy($('sPlayPw').value, 'sPlayPwNote'); } })
      ]),
      errEl('sPlayPw'),
      el('div', { id: 'sPlayPwNote', 'class': 'd-err ok' }),
      el('div', { 'class': 'd-hint', text: 'Needed to open the play page and download the game data (case, spaces and dashes are ignored). A new password asks every browser for it again; a match already joined plays on.' }),

      section('Matches'),
      el('div', { 'class': 'fields' }, [
        field('Matches at Once', el('div', {}, [input('sMax', 'number', { min: '1', max: String(s.matchesLimit || 16), value: String(s.maxMatches) }), errEl('sMax')])),
        el('div', { 'class': 'd-field' }, [el('label', { text: ' ' }), el('div', { 'class': 'd-hint', style: 'margin-top:2px',
          text: '1 to ' + (s.matchesLimit || 16) + '. One address may host half of them. Running matches play on when it is lowered.' })])
      ]),
      el('div', { 'class': 'd-hint', style: 'margin-top:-4px', text: "Each match takes up to a third of a CPU core and 140 to 250 MB of the gateway's memory with bots, so raise the gateway's memory before this." }),
      el('label', { 'class': 'check', style: 'margin: 10px 0 6px 0' }, [learn, document.createTextNode(' Learn maps for bots in the background')]),
      el('div', { 'class': 'd-hint', text: 'Bots need each map learned once. Off: a bot match on a map not learned yet starts without its bots, '
        + 'and they join once the gateway has learned that map (a few minutes). On: the gateway learns every map ahead of time, one at a time, '
        + 'at about half a CPU core and never starting one while people play: five or six hours for the 25 stock maps. '
        + 'Turned off, it finishes the map it is on. Learned maps are kept either way.' + learned }),

      section('Player Storage'),
      el('div', { 'class': 'fields' }, [
        field('Storage Per Player (MB)', el('div', {}, [input('sStore', 'number', { min: '16', max: '4096', value: String(s.storeMb) }), errEl('sStore')]),
          'Game settings (keys, mouse, video) kept on the gateway for each signed-in player. Anonymous players keep theirs in their browser.'),
        field('Storage For All Players (MB)', el('div', {}, [input('sTotal', 'number', { min: '64', max: '1048576', value: String(s.totalMb) }), errEl('sTotal')]),
          'The most the gateway keeps for all players together, so its disk can\'t fill up: ' + s.playersMB + ' MB used by '
          + s.players + (s.players === 1 ? ' player' : ' players') + '. When full, new players are refused; delete folders in user-lib/cstrike/players/ to make room.')
      ]),

      // Metrics and the connection log (/system/cstrike/connections/*)
      section('Metrics', '[Open Metrics]', '/system/cstrike/metrics'),
      el('div', { 'class': 'd-hint', text: 'Usage over time: players and games, frame rates, what the games cost the gateway, maps played. Counts only, no names or addresses.' }),
      section('Connection Log', '[Open Connections]', '/system/cstrike/connections'),
      el('div', { id: 'sConn', 'class': 'd-hint', text: 'Loading...' }),

      section('Game Events as Tags'),
      el('div', { id: 'sTags', 'class': 'd-hint', text: 'Loading...' }),

      section('Master Password'),
      el('div', { id: 'sMaster' }, [
        el('button', { 'class': 'd-small-btn', type: 'button', text: 'Change Master Password', onclick: showChangeMaster })
      ]),

      // The one Save Changes, kept in view at the dialog's foot while it scrolls
      el('div', { 'class': 'd-savebar' }, [
        el('button', { 'class': 'btn', id: 'sSave', type: 'button', text: 'Save Changes', onclick: save }),
        msg('sMsg')
      ]),

      el('div', { 'class': 'd-footer' }, [
        el('button', { 'class': 'd-link', type: 'button', text: 'Log Out', onclick: logout }),
        el('button', { 'class': 'd-link', id: 'sClose', type: 'button', text: 'Close', onclick: closeSettings })
      ])
    ]);
    var edited = function (e) {   // an edited field drops its refusal
      if (e.target && e.target.id && e.target.classList.contains('bad')) fieldErr(e.target.id, '');
      refresh();
    };
    box.addEventListener('input', edited);
    box.addEventListener('change', edited);
    show(box);
    track(['sReq', 'sPlayPw', 'sMax', 'sLearn', 'sStore', 'sTotal']);
    refresh();
    if (warning) say('sMsg', warning);
    loadTags();
    loadConnections();
  }

  // Close: with unsaved changes, a second click within 4 s discards them
  function closeSettings() {
    if (!isDirty() || (closeArmed && Date.now() - closeArmed < 4000)) { closeArmed = 0; close(); return; }
    closeArmed = Date.now();
    $('sClose').textContent = 'Discard Changes?';
    say('sMsg', 'Unsaved changes: click Discard Changes? again to close without saving.');
    setTimeout(function () { if (closeArmed && Date.now() - closeArmed >= 3900) { disarmClose(); refresh(); } }, 4000);
  }

  function disarmClose() {
    closeArmed = 0;
    var c = $('sClose');
    if (c) c.textContent = 'Close';
  }

  // The connection log's settings: how long to keep it (or Off), and the trusted proxies
  function loadConnections() {
    fetch('/system/cstrike/connections/state', { cache: 'no-store' }).then(function (r) {
      if (!r.ok) throw new Error('Unavailable (' + r.status + ')');
      return r.json();
    }).then(function (c) {
      var area = $('sConn');
      if (!area) return;
      area.innerHTML = '';
      area.className = '';
      var keep = el('select', { id: 'cKeep' });
      [[7, '7 days'], [30, '30 days'], [90, '90 days'], [365, '365 days'], [0, 'Off']].forEach(function (o) {
        var opt = el('option', { value: String(o[0]), text: o[1] });
        if (o[0] === c.keepDays) opt.selected = true;
        keep.appendChild(opt);
      });
      var kb = c.bytes < 1024 * 1024 ? Math.max(c.bytes ? 1 : 0, Math.round(c.bytes / 1024)) + ' KB' : (c.bytes / 1048576).toFixed(1) + ' MB';
      var b = function (x) { return el('b', { text: x }); };
      var t = function (x) { return document.createTextNode(x); };
      // Delete All Now: an action, not a setting, so it goes at once, on a second click within 4 s
      var del = el('button', { 'class': 'd-small-btn', type: 'button', text: 'Delete All Now' });
      var note = el('span', { 'class': 'd-err ok', style: 'display:inline;margin-left:12px' });
      var armed = 0;
      del.addEventListener('click', function () {
        if (Date.now() - armed > 4000) { armed = Date.now(); del.textContent = 'Click Again to Delete'; return; }
        armed = 0;
        del.disabled = true;
        post('../connections/delete').then(function () {
          del.textContent = 'Deleted';
          note.className = 'd-err ok';
          note.textContent = 'The connection log is empty.';
        }).catch(function (e) {
          del.disabled = false;
          del.textContent = 'Delete All Now';
          note.className = 'd-err';
          note.textContent = e.message;
        });
      });
      setTimeout(function tick() {
        if (armed && Date.now() - armed > 4000) { armed = 0; del.textContent = 'Delete All Now'; }
        if (document.body.contains(del)) setTimeout(tick, 500);
      }, 500);
      area.appendChild(el('div', { 'class': 'fields' }, [
        field('Keep Connections', el('div', {}, [keep, errEl('cKeep')])),
        el('div', { 'class': 'd-field' }, [el('label', { text: ' ' }), el('div', { 'class': 'd-hint', style: 'margin-top:2px', text: '7, 30, 90 or 365 days, or Off. Older days are deleted.' })])
      ]));
      area.appendChild(el('div', { 'class': 'd-hint', style: 'margin-top:-4px' }, [
        t('Each visit and game: address, time, name, browser. '),
        b(c.count.toLocaleString('en-US') + (c.count === 1 ? ' connection, ' : ' connections, ') + kb),
        t(' in user-lib/cstrike/connections/. Off records nothing more (what\'s there stays) and drops the start page\'s notice.')
      ]));
      area.appendChild(el('div', { style: 'margin:8px 0 14px' }, [del, note]));
      var px = input('cProxies', 'text', { placeholder: 'None' });
      px.value = c.proxies || '';
      area.appendChild(field('Trusted Proxies', el('div', {}, [px, errEl('cProxies')])));
      area.appendChild(el('div', { 'class': 'd-hint', style: 'margin-top:-6px' }, [
        t('The reverse proxies in front of the gateway, by their own addresses (10.20.0.5), never a range that holds players: '
          + 'their X-Forwarded-For is believed; anyone else\'s is ignored, as anyone can send it. This browser: '),
        b(c.you || 'unknown'), t(c.via ? ', via proxy ' + c.via + '.' : ', direct.')
      ]));
      connLoaded = true;
      track(['cKeep', 'cProxies']);
      refresh(true);
    }).catch(function (e) {
      var area = $('sConn');
      if (area) area.textContent = e.message;
    });
  }

  // Game events as tags: the matches' rounds, bombs and kills in a tag provider of the module's own
  // (/system/cstrike/gametags/*), for a project's alarms and scripts. Off by default.
  function loadTags() {
    fetch('/system/cstrike/gametags/state', { cache: 'no-store' }).then(function (r) {
      if (!r.ok) throw new Error('Unavailable (' + r.status + ')');
      return r.json();
    }).then(function (t) {
      var area = $('sTags');
      if (!area) return;
      area.innerHTML = '';
      area.className = '';
      if (!t.available) {
        area.appendChild(el('div', { 'class': 'd-hint', text: 'Not available on this gateway: see the gateway log.' }));
        return;
      }
      var on = el('input', { type: 'checkbox', id: 'tOn' });
      on.checked = !!t.enabled;
      var names = el('input', { type: 'checkbox', id: 'tNames' });
      names.checked = !!t.names;
      area.appendChild(el('label', { 'class': 'check', style: 'margin: 0 0 6px 0' }, [on, document.createTextNode(' Publish game events as tags in [' + t.provider + ']')]));
      area.appendChild(errEl('tOn'));
      area.appendChild(el('div', { 'class': 'd-hint', text: 'Rounds won, bombs planted and defused, kills and players, written at most once a second, '
        + "for a project's own alarms, scripts and screens. Game data, not plant data: keep any alarm on them at Diagnostic priority. "
        + (t.exists ? 'Turned off, the tags stay with Bad quality, so what a project put on them is kept.' : 'Off, the gateway has no such tag provider.') }));
      area.appendChild(el('label', { 'class': 'check', style: 'margin: 10px 0 6px 0' }, [names, document.createTextNode(" Include signed-in players' names in event texts")]));
      area.appendChild(el('div', { 'class': 'd-hint', text: "Off: events say \"a player\". On: anyone who can read the gateway's tags can see who played, and when. Anonymous players are never named." }));
      tagsLoaded = true;
      track(['tOn', 'tNames']);
      refresh(true);
    }).catch(function (e) {
      var area = $('sTags');
      if (area) area.textContent = e.message;
    });
  }

  function save() {
    clearErrs();
    var required = $('sReq').checked;
    var p = {
      playRequired: required, playPassword: $('sPlayPw').value.trim(),
      maxMatches: $('sMax').value, learnMaps: $('sLearn').checked, storeMb: $('sStore').value, totalMb: $('sTotal').value
    };
    if (connLoaded) { p.keepDays = $('cKeep').value; p.proxies = $('cProxies').value.trim(); }
    if (tagsLoaded) { p.tagsEnabled = $('tOn').checked; p.tagNames = $('tNames').checked; }
    var master = masterOpen && ($('mCur').value || $('mNew').value || $('mNew2').value);
    if (master) {
      var bad = false;
      if (!$('mCur').value) { fieldErr('mCur', 'Enter the current master password.'); bad = true; }
      if (!$('mNew').value) { fieldErr('mNew', 'Enter the new master password.'); bad = true; }
      else if ($('mNew').value !== $('mNew2').value) { fieldErr('mNew2', 'The passwords do not match.'); bad = true; }
      if (bad) { say('sMsg', 'Not saved: see the marked field.'); return; }
      p.masterCurrent = $('mCur').value;
      p.masterNew = $('mNew').value;
    }
    say('sMsg', 'Saving...', true);
    $('sSave').disabled = true;
    post('settings', p).then(function (j) {
      changed = true;
      return loadState().then(function () {
        // What was saved is the new starting point
        if (master) closeChangeMaster();
        track(Object.keys(base));
        refresh(true);
        disarmClose();
        var done = required ? 'Saved. Players now need the play password.' : 'Saved. No password is needed to play.';
        if (master) done += ' The master password is changed; other admin logins have ended.';
        say('sMsg', j.warning || done, !j.warning);
      });
    }).catch(function (e) {
      var id = e.field && FIELD_IDS[e.field];
      if (id && $('e_' + id)) {
        fieldErr(id, e.message);
        $(id).focus();
        say('sMsg', 'Not saved: see the marked field.');
      } else {
        say('sMsg', e.message);
      }
      refresh(true);
    });
  }

  function showChangeMaster() {
    var area = $('sMaster');
    area.innerHTML = '';
    area.appendChild(el('div', {}, [
      field('Current Password', el('div', {}, [input('mCur', 'password', { autocomplete: 'current-password' }), errEl('mCur')])),
      field('New Password', el('div', {}, [input('mNew', 'password', { placeholder: 'At least 8 characters', autocomplete: 'new-password' }), errEl('mNew')])),
      field('Confirm New Password', el('div', {}, [input('mNew2', 'password', { autocomplete: 'new-password' }), errEl('mNew2')])),
      el('div', { 'class': 'd-hint', style: 'margin-top:-4px' }, [
        document.createTextNode('Changed with Save Changes; other admin logins end then. '),
        el('button', { 'class': 'd-link', type: 'button', style: 'padding:0;font-size:11px', text: 'Keep the Current One', onclick: function () { closeChangeMaster(); refresh(); } })
      ])
    ]));
    masterOpen = true;
    $('mCur').focus();
  }

  function closeChangeMaster() {
    var area = $('sMaster');
    masterOpen = false;
    area.innerHTML = '';
    area.appendChild(el('button', { 'class': 'd-small-btn', type: 'button', text: 'Change Master Password', onclick: showChangeMaster }));
  }

  function logout() {
    post('logout').finally(function () { changed = true; close(); });
  }

  function copy(text, msgId) {
    if (!text) return;
    var done = function () { say(msgId, 'Copied.', true); };
    if (navigator.clipboard && window.isSecureContext) {
      navigator.clipboard.writeText(text).then(done).catch(function () { copyFallback(text); done(); });
    } else { copyFallback(text); done(); }
  }

  function copyFallback(text) {   // the clipboard API needs HTTPS; plain-HTTP gateways land here
    var t = el('textarea', {});
    t.value = text;
    document.body.appendChild(t);
    t.select();
    try { document.execCommand('copy'); } catch (x) { /* nothing more to try */ }
    document.body.removeChild(t);
  }

  var link = $('adminLink');
  if (link) link.addEventListener('click', function (e) { e.preventDefault(); window.openAdminSettings(); });

  window.openAdminSettings = function () {
    loadState().then(function () { openSettings(); }).catch(function () { openLogin(); });
  };

  loadState().then(function (s) {
    var later = false;
    try { later = sessionStorage.getItem('hlSetupLater') === '1'; } catch (x) { }
    if (s.setupRequired && !later) openSetup(false);
    else if (/[?&]settings=1/.test(location.search)) openSettings();
  }).catch(function (e) { console.warn(e.message); });
})();
