// Copyright (C) 2026 Mike Dillmann (DivCurl)
// GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries; see LICENSE and LICENSE-EXCEPTION.
//
// The burn-in test's sampler, evaluated once in the play page (burnin.sh): every 30 s a sample of
// how the browser and the game are doing, kept in window.__burn.samples. Frame times are the game's
// own frames (an animation frame in which the engine drew, as the page counts them), not the
// display's. Also long tasks (the main thread busy 50 ms or more), the JavaScript heap (Chrome's
// performance.memory), the game's WebAssembly memory, the page's element count, the site's storage,
// and the match's numbers: round trip, response, stutters, interpolation, drops.
(function () {
  if (window.__burn) return 'already';
  var B = window.__burn = { samples: [], t0: performance.now() };
  var M = (typeof match !== 'undefined') ? match : null;   // the page's match (a const: not on window)
  var gaps = [], seen = -1, last = 0;
  function frame() {
    var f = window.hl ? hl.frames : 0;
    var now = performance.now();
    if (f !== seen) {
      if (last && seen >= 0) gaps.push(now - last);
      last = now;
      seen = f;
    }
    requestAnimationFrame(frame);
  }
  requestAnimationFrame(frame);
  var lt = { n: 0, ms: 0, max: 0 };
  try {
    new PerformanceObserver(function (list) {
      list.getEntries().forEach(function (e) {
        lt.n++;
        lt.ms += e.duration;
        if (e.duration > lt.max) lt.max = e.duration;
      });
    }).observe({ type: 'longtask', buffered: false });
  } catch (e) { B.noLongTasks = String(e); }
  var prev = null;
  function q(a, p) {
    if (!a.length) return 0;
    var b = a.slice().sort(function (x, y) { return x - y; });
    return b[Math.min(b.length - 1, Math.floor(b.length * p))];
  }
  function r1(x) { return Math.round(x * 10) / 10; }
  function sample() {
    var now = performance.now();
    var g = gaps;
    gaps = [];
    var net = null, resp = null;
    try { net = hl.netStats(); resp = net && net.response; } catch (e) { }
    var rtts = (M && M.rtts) ? M.rtts.slice(-15) : [];
    var s = {
      t: Math.round((now - B.t0) / 1000),
      map: window.hl ? hl.map : '',
      inLevel: !!(M && M.inLevel),
      frames: g.length,
      fps: r1(g.length / 30),
      frameP50: r1(q(g, 0.5)), frameP99: r1(q(g, 0.99)), frameMax: r1(q(g, 1)),
      over50: g.filter(function (x) { return x > 50; }).length,
      over100: g.filter(function (x) { return x > 100; }).length,
      longTasks: lt.n, longTaskMs: Math.round(lt.ms), longTaskMax: Math.round(lt.max),
      jsHeapMB: performance.memory ? r1(performance.memory.usedJSHeapSize / 1048576) : null,
      jsHeapTotalMB: performance.memory ? r1(performance.memory.totalJSHeapSize / 1048576) : null,
      wasmMB: (typeof wasmMemory !== 'undefined' && wasmMemory) ? Math.round(wasmMemory.buffer.byteLength / 1048576) : null,
      dom: document.getElementsByTagName('*').length,
      queue: M ? M.queue.length : null,
      rtt: rtts.length ? Math.round(rtts.slice().sort(function (x, y) { return x - y; })[rtts.length >> 1]) : null,
      clamps: net ? net.clamps : null,
      over32: resp ? resp.over32 : null,
      respMean: resp ? resp.mean : null,
      interp: (typeof interp !== 'undefined') ? interp.value : null,
      drops: M ? M.drops : null,
      reconnects: M ? M.reconnects : null,
      silences: M ? M.silences : null
    };
    lt = { n: 0, ms: 0, max: 0 };
    if (prev && s.clamps != null && prev.clampsTotal != null) s.clampsDelta = s.clamps - prev.clampsTotal;
    s.clampsTotal = s.clamps;
    prev = s;
    B.samples.push(s);
    if (navigator.storage && navigator.storage.estimate) {
      navigator.storage.estimate().then(function (e) { s.storageMB = Math.round(e.usage / 1048576); }, function () { });
    }
  }
  B.timer = setInterval(sample, 30000);
  return 'sampling';
})()
