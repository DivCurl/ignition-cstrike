// Copyright (C) 2026 Mike Dillmann (DivCurl)
// GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries; see LICENSE and LICENSE-EXCEPTION.
//
// The start page and the Game Data page while the gateway's game data isn't ready yet (preparing its
// packs, the data being copied in, the module starting): their controls are drawn disabled, so ask
// the gateway how it's going, show that in the stats bar, and reload once the data is ready.
// Only on a page drawn before the data was ready (Pages.java includes it then).
'use strict';
(() => {
  const BASE = '/system/cstrike/';
  const line = document.getElementById('gwData');
  let wait = 2000;
  const show = (html) => { if (line) line.innerHTML = html; };

  async function check() {
    if (document.hidden) return;   // looked at again when the tab shows
    let h;
    try {
      h = await (await fetch(BASE + 'health', { cache: 'no-store' })).json();
    } catch (e) {
      wait = Math.min(wait * 2, 15000);   // the gateway restarting: try again, less often
      return;
    }
    if (h.status === 'ready' && h.maps > 0) {
      show('<span class="ok">Ready</span> (loading...)');
      location.reload();
      return;
    }
    // under way: look often; waiting on the admin (no data, no maps, an error): now and then
    wait = h.status === 'building packs' || h.status === 'waiting for data' || h.status === 'not running' ? 2000 : 10000;
    if (h.status === 'building packs') {
      const [built, total] = String(h.building || '').split('/');
      show('<span class="warn">Preparing</span>' + (total ? ` (${built} of ${total} packs)` : ''));
    }
    // other states ("no data", "waiting for data", an error) keep the gateway's own wording
  }

  let timer = 0;
  const loop = async () => { await check(); timer = setTimeout(loop, wait); };
  timer = setTimeout(loop, wait);
  document.addEventListener('visibilitychange', () => {
    if (!document.hidden) { clearTimeout(timer); loop(); }
  });
})();
