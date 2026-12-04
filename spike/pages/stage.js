// Copyright (C) 2026 Mike Dillmann (DivCurl)
// GNU General Public License v3 or later; see LICENSE.
//
// Stages a page for a screenshot (serve.py adds this script to every page): ?stage=join opens the
// start page's Join Match dialog; ?stage=play and ?stage=lost put the play page in a match (no
// engine runs: serve.py's xash.js is empty) or show its Connection lost overlay. Sample data.
'use strict';
(() => {
  const stage = new URLSearchParams(location.search).get('stage') || '';
  const done = () => document.documentElement.setAttribute('data-h', document.documentElement.scrollHeight);
  if (stage === 'join') {
    localStorage.setItem('cs.matchName', 'Rook');
    const name = document.getElementById('mpName');
    if (name) name.value = '';
    const b = document.querySelector('.mp-join');
    if (b) b.click();
  }
  if (stage === 'joinid') {   // the Join card: an ID read out, then the name dialog
    localStorage.setItem('cs.matchName', 'Rook');
    document.getElementById('joinId').value = '7BE0';
    document.getElementById('joinGo').click();
  }
  if (stage === 'more') document.getElementById('mpMore').click();
  if (stage === 'play' || stage === 'lost') {
    /* global load, hl, index, match, net, matchName, ended */
    load.phase = 'playing';
    hl.map = 'de_dust2';
    matchName = 'Kestrel';
    hl.fps = 120;
    hl.renderer = 'OpenGL';
    match.rtt = 4;
    index = { fingerprint: 'sample', packs: [{ name: 'core', size: 412e6 }] };
    hl.dataBytes = 88e6;
    net.active = 1;
    setInterval(() => { net.last = performance.now(); }, 100);
    document.getElementById('btnLeave').disabled = false;
    if (stage === 'lost') {
      load.phase = 'ended';
      ended('Connection lost', 'The connection to the gateway was lost. Reload to go back in.', true);
    }
  }
  addEventListener('load', done);
  setTimeout(done, 300);
})();
