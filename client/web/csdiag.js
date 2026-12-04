// Copyright (C) 2026 Mike Dillmann (DivCurl)
// GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries; see LICENSE and LICENSE-EXCEPTION.
//
// Stalls and diagnostics (linked into the engine's script with --pre-js, so it reaches Emscripten's
// main loop). A stall is a gap of 250 ms or more between two of the engine's frames while a map is
// shown and the page is visible: the picture freezes. Each frame is timed with the main loop's own
// hooks (MainLoop.preMainLoop and postMainLoop), two clock reads a frame, so a gap splits into the
// engine's own frame and the time outside it (the browser: drawing, the GPU, other scripts, garbage
// collection). A long engine frame in which the map changed is a level load, kept apart.
//
// Always: stalls and level loads are counted for the session's report (play.js); nothing is shown
// or logged. With the Player bar's Diagnostics on (cs.diag in this browser), each stall is recorded
// in detail and posted to the gateway at once, with what the page was doing meanwhile (packs
// mounted, a rescan, a write to the browser's store, the save sync, a wait for map data, the
// memory's growth, the engine's last console line) and, in Chrome and Edge, the Long Animation
// Frames over it with their scripts; F8 marks a moment ("that felt wrong").
(function () {
  var STALL_MS = 250, MAX_DETAILS = 100;
  var on = false;
  try { on = localStorage.getItem('cs.diag') === 'on'; } catch (e) { /* off */ }

  // The page's side of what happened (counters play.js increments), read at each frame's start
  var act = Module.hlActivity || (Module.hlActivity = { mounts: 0, rescans: 0, storeWrites: 0, storeWriting: 0,
    syncs: 0, syncing: 0, waiting: 0, prints: 0, lastPrint: '' });
  var diag = Module.csdiag = { on: on, stalls: { count: 0, worstMs: 0, totalMs: 0 }, loads: [], list: [], marks: [] };

  function round(n) { return Math.round(n); }
  function heapBytes() {
    return typeof wasmMemory !== 'undefined' && wasmMemory ? wasmMemory.buffer.byteLength : 0;
  }
  function mapName() {
    try { return Module._Host_EmscriptenMapName ? UTF8ToString(Module._Host_EmscriptenMapName()).toLowerCase() : ''; }
    catch (e) { return ''; }
  }

  // ---- Frames ----

  var lastStart = 0, frameStart = 0, lastFrameMs = 0, hiddenAt = 0, mapAtStart = '', checkedMap = 0;
  var at = {}, heapAt = 0, frames = [];
  document.addEventListener('visibilitychange', function () { if (document.hidden) hiddenAt = performance.now(); });

  function snapshot() {
    return { mounts: act.mounts, rescans: act.rescans, storeWrites: act.storeWrites, syncs: act.syncs, prints: act.prints };
  }

  function preFrame() {
    var now = performance.now();
    if (lastStart && mapAtStart && !document.hidden && hiddenAt < lastStart) {
      var gap = now - lastStart;
      if (gap >= STALL_MS) stalled(lastStart, now, gap);
    }
    lastStart = frameStart = now;
    at = snapshot();
    at.storeWriting = act.storeWriting;
    at.syncing = act.syncing;
    at.waiting = act.waiting;
    heapAt = heapBytes();
    if (on) {
      frames.push(now);
      if (frames.length > 400) frames.splice(0, 200);
    }
  }

  function postFrame() {
    var now = performance.now();
    lastFrameMs = now - frameStart;
    // The map, read twice a second, and after any long frame (a level load is one)
    if (lastFrameMs >= STALL_MS || now - checkedMap > 500) {
      var m = mapName();
      if (lastFrameMs >= STALL_MS && m && m !== mapAtStart) {
        diag.loads.push({ map: m, from: mapAtStart, ms: round(lastFrameMs), t: round(frameStart / 100) / 10 });
        lastFrameMs = -1;   // the next gap is this load, not a stall
      }
      mapAtStart = m;
      checkedMap = now;
    }
  }

  // The main loop's hooks exist once Emscripten's library is in (before main runs)
  function hook() {
    if (typeof MainLoop === 'undefined' || !MainLoop.preMainLoop || !MainLoop.postMainLoop) {
      console.warn('csdiag: the main loop has no hooks; stalls are not measured');
      return;
    }
    MainLoop.preMainLoop.push(preFrame);
    MainLoop.postMainLoop.push(postFrame);
  }
  Module.preRun = [].concat(Module.preRun || [], [hook]);

  // ---- Stalls ----

  function stalled(start, end, gap) {
    if (lastFrameMs < 0) return;   // a level load (counted in diag.loads)
    var st = diag.stalls;
    st.count++;
    st.totalMs += round(gap);
    if (gap > st.worstMs) st.worstMs = round(gap);
    if (!on || diag.list.length >= MAX_DETAILS) return;
    var now = snapshot();
    var s = {
      t: round(start / 100) / 10,                 // seconds since the page opened
      at: new Date(Date.now() - (performance.now() - start)).toISOString(),
      ms: round(gap),
      engineMs: round(lastFrameMs),               // the last frame's own time, in the engine
      outsideMs: round(Math.max(0, gap - lastFrameMs)),   // the rest: the browser
      map: mapAtStart,
      // What the page did meanwhile
      packsMounted: now.mounts - at.mounts,
      rescans: now.rescans - at.rescans,
      storeWrites: now.storeWrites - at.storeWrites + (at.storeWriting ? 1 : 0),
      saveSync: now.syncs - at.syncs + (at.syncing ? 1 : 0),
      waitingForData: !!at.waiting,
      heapGrewMB: round((heapBytes() - heapAt) / 1048576),
      heapMB: round(heapBytes() / 1048576),
      printed: now.prints > at.prints ? String(act.lastPrint).slice(0, 160) : ''
    };
    s.kind = s.engineMs >= s.outsideMs ? 'engine' : 'browser';
    s.marked = pressedAt.some(function (p) { return p >= start && p <= end; });
    diag.list.push(s);
    // The Long Animation Frames arrive just after the frame: wait for them
    setTimeout(function () {
      s.longFrames = longFramesIn(start, end);
      console.warn('csdiag: stall ' + s.ms + ' ms (' + s.kind + ': engine ' + s.engineMs + ' ms, browser '
        + s.outsideMs + ' ms) on ' + s.map, s);
      if (Module.hlSend) Module.hlSend({ event: 'stall', stall: s, stalls: st });
    }, 600);
  }

  // Chrome and Edge: Long Animation Frames (150 ms or more), with the scripts each ran
  var longFrames = [];
  if (on && window.PerformanceObserver && PerformanceObserver.supportedEntryTypes
      && PerformanceObserver.supportedEntryTypes.indexOf('long-animation-frame') >= 0) {
    try {
      new PerformanceObserver(function (l) {
        l.getEntries().forEach(function (e) {
          if (e.duration < 150) return;
          longFrames.push(e);
          if (longFrames.length > 30) longFrames.shift();
        });
      }).observe({ type: 'long-animation-frame', buffered: false });
    } catch (e) { /* not available */ }
  }

  function longFramesIn(start, end) {
    var out = [];
    longFrames.forEach(function (e) {
      if (e.startTime > end || e.startTime + e.duration < start) return;
      var scripts = (e.scripts || []).slice().sort(function (a, b) { return b.duration - a.duration; }).slice(0, 3);
      out.push({
        ms: round(e.duration),
        blockingMs: round(e.blockingDuration || 0),
        layoutMs: e.styleAndLayoutStart ? round(e.startTime + e.duration - e.styleAndLayoutStart) : 0,
        scripts: scripts.map(function (x) {
          return { ms: round(x.duration), invoker: String(x.invoker || '').slice(0, 80),
            fn: x.sourceFunctionName || '', src: String(x.sourceURL || '').split('/').pop() };
        })
      });
    });
    return out;
  }

  // ---- Marks (F8) ----

  var pressedAt = [];
  if (on) {
    // Before the game's own key handling (the capture phase)
    window.addEventListener('keydown', function (e) {
      if (e.key !== 'F8' && e.code !== 'F8') return;
      e.preventDefault();
      e.stopImmediatePropagation();
      if (e.repeat) return;
      var now = performance.now();
      // A key pressed during a freeze waits in the browser's queue: take the key's own time
      var pressed = e.timeStamp > 0 && e.timeStamp <= now && now - e.timeStamp < 60000 ? e.timeStamp : now;
      var m = {
        t: round(pressed / 100) / 10,
        at: new Date(Date.now() - (now - pressed)).toISOString(),
        handledLateMs: round(now - pressed),   // 250 or more: pressed during a freeze
        map: mapAtStart,
        fps: frames.filter(function (t) { return t <= pressed && pressed - t < 1000; }).length,
        stalls: diag.stalls.count
      };
      pressedAt.push(pressed);
      diag.marks.push(m);
      console.warn('csdiag: mark ' + diag.marks.length, m);
      if (Module.hlSend) Module.hlSend({ event: 'mark', mark: m, n: diag.marks.length });
    }, true);
    window.addEventListener('keyup', function (e) {
      if (e.key === 'F8' || e.code === 'F8') { e.preventDefault(); e.stopImmediatePropagation(); }
    }, true);
  }
})();
