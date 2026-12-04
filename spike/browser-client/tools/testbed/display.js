// Copyright (C) 2026 Mike Dillmann (DivCurl)
// GNU General Public License v3 or later; see LICENSE.
//
// The test bed's display: requestAnimationFrame on a grid of window.__testbedHz refreshes a second
// (60 if unset), for a headless Chrome whose own frames come at whatever rate its compositor picks
// (180 to 240 Hz measured). Run before the page's own scripts (Page.addScriptToEvaluateOnNewDocument);
// Testbed.java's launch and attach put it in every page.
//
// Built on the browser's real frames: a callback runs on the first real frame at or after its
// refresh on the grid, so a 60 Hz grid over 240 Hz frames runs every 4th frame. A pass that runs
// long misses refreshes, as on a real display. Emscripten's main loop and the play page's frame
// rate cap look requestAnimationFrame up on each call, so they see this one.
(function () {
  'use strict';
  if (window.__testbedDisplay) return;
  const HZ = window.__testbedHz || 60, PERIOD = 1000 / HZ, EARLY = 1;   // ms of slack for frame jitter
  const realRaf = window.requestAnimationFrame.bind(window);
  let queue = new Map(), nextId = 1, pending = false, next = 0, refreshes = 0;

  function tick(t) {
    pending = false;
    if (!queue.size) return;
    if (next === 0) next = t;
    if (t + EARLY < next) { request(); return; }
    while (next <= t + EARLY) next += PERIOD;
    refreshes++;
    const due = queue;
    queue = new Map();
    for (const f of due.values()) {
      try { f(t); } catch (e) { setTimeout(() => { throw e; }); }
    }
  }
  function request() {
    if (!pending) { pending = true; realRaf(tick); }
  }
  window.requestAnimationFrame = function (f) {
    const id = nextId++;
    queue.set(id, f);
    request();
    return id;
  };
  window.cancelAnimationFrame = function (id) { queue.delete(id); };
  window.__testbedDisplay = { hz: HZ, refreshes: () => refreshes };
})();
