// Copyright (C) 2026 Mike Dillmann (DivCurl)
// GNU General Public License v3 or later; see LICENSE.
//
// The test bed's frame meter for the play page: evaluated in the page once the game runs (no page
// changes needed), it wraps requestAnimationFrame to time the frames the page asks for, and watches
// long tasks. Emscripten's main loop looks requestAnimationFrame up on each call, so it goes
// through it.
//
//   __tbMeasure.start(OPTIONS); ...; __tbMeasure.stop()  ->  { fps, frames, seconds, intervalMs:
//   {p50, p95, p99, max}, stalls250 (gaps of 250 ms or more), longTasks: {count, totalMs, maxMs},
//   shown (with OPTIONS.image) }
//
// OPTIONS (all optional):
//   drive: true    the meter asks for every refresh itself, for a page with no animation loop of
//                  its own: fps is then how often the page's main thread kept up with the display
//   image: 'SEL'   an <img> whose picture changes: each refresh samples it on a tiny canvas, and
//                  "shown" times the pictures that changed
//
// With a frame-rate cap under the display's rate, the page still asks for every refresh: fps here
// is then the refresh rate the game kept up with, not the engine's own frames (hl.frames, read
// beside it, has those).
(function () {
  'use strict';
  if (window.__tbMeasure) return;
  const real = window.requestAnimationFrame.bind(window);
  let on = false, times = [], last = -1, longs = [], observer = null;
  let opts = {}, shownTimes = [], lastSig = null, ctx = null, img = null;
  window.requestAnimationFrame = function (f) {
    return real(function (t) {
      if (on && t !== last) { times.push(performance.now()); last = t; }
      f(t);
    });
  };
  const pct = (a, p) => a.length ? a[Math.min(a.length - 1, Math.floor(a.length * p))] : null;
  const r1 = (v) => v === null ? null : Math.round(v * 10) / 10;
  function series(ts) {
    const gaps = ts.slice(1).map((v, i) => v - ts[i]).sort((a, b) => a - b);
    return {
      frames: ts.length,
      fps: ts.length > 1 ? r1((ts.length - 1) * 1000 / (ts[ts.length - 1] - ts[0])) : 0,
      intervalMs: { p50: r1(pct(gaps, 0.5)), p95: r1(pct(gaps, 0.95)), p99: r1(pct(gaps, 0.99)), max: r1(gaps.length ? gaps[gaps.length - 1] : null) },
      stalls250: gaps.filter((g) => g >= 250).length,
    };
  }
  // A picture's signature: a 32x20 sample of it, summed in strips
  function sample() {
    if (!img || !img.naturalWidth) return;
    try {
      ctx.drawImage(img, 0, 0, 32, 20);
      const d = ctx.getImageData(0, 0, 32, 20).data;
      let sig = '';
      for (let row = 0; row < 20; row += 2) {
        let s = 0;
        for (let i = row * 128; i < (row + 2) * 128; i++) s = (s * 31 + d[i]) | 0;
        sig += s + ',';
      }
      if (sig !== lastSig) { shownTimes.push(performance.now()); lastSig = sig; }
    } catch (e) { img = null; }
  }
  function drive() {
    if (!on) return;
    if (img) sample();
    window.requestAnimationFrame(drive);
  }
  window.__tbMeasure = {
    start(o) {
      opts = o || {};
      times = []; longs = []; last = -1; shownTimes = []; lastSig = null; on = true;
      img = opts.image ? document.querySelector(opts.image) : null;
      if (img) {
        const c = document.createElement('canvas');
        c.width = 32; c.height = 20;
        ctx = c.getContext('2d', { willReadFrequently: true });
      }
      try {
        observer = new PerformanceObserver((list) => { for (const e of list.getEntries()) longs.push(e.duration); });
        observer.observe({ type: 'longtask' });
      } catch (e) { observer = null; }
      this.t0 = performance.now();
      if (opts.drive || img) window.requestAnimationFrame(drive);
    },
    stop() {
      on = false;
      if (observer) observer.disconnect();
      const s = series(times);
      const out = {
        seconds: r1((performance.now() - this.t0) / 1000), frames: s.frames, fps: s.fps, intervalMs: s.intervalMs,
        stalls250: s.stalls250,
        longTasks: { count: longs.length, totalMs: Math.round(longs.reduce((a, b) => a + b, 0)), maxMs: Math.round(Math.max(0, ...longs)) },
        hidden: document.hidden,
      };
      if (opts.drive) out.driven = true;
      if (opts.image) out.shown = series(shownTimes);
      return out;
    },
  };
})();
