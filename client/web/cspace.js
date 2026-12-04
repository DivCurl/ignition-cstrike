// Copyright (C) 2026 Mike Dillmann (DivCurl)
// GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries; see LICENSE and LICENSE-EXCEPTION.
//
// The frame rate cap (--pre-js). The browser runs the game's main loop once per display refresh
// (requestAnimationFrame), so a 240 Hz monitor gets 240 frames a second: four times the GPU and
// CPU work of 60, for little to see. The Player bar's Frame Rate (cs.fps: "120", the default,
// "60", or "display" for no cap) runs the loop on every Nth refresh instead, N the whole number
// that brings the display's rate nearest the cap: Emscripten's main loop timing
// (emscripten_set_main_loop_timing(EM_TIMING_RAF, N), reached lexically as this is a --pre-js),
// which skips whole refreshes, so every frame stays on screen equally long. The engine's own
// fps_max would time frames by the clock instead, and judder whenever the cap doesn't divide
// the refresh rate.
//
//   display    60 Hz   120 Hz   144 Hz   165 Hz   240 Hz
//   Up to 120   60      120      144      165      120
//   Up to 60    60       60       72       55       60
//
// The display's rate is measured from the loop's own frame times (60 frames at a time), so a
// window moved to another monitor is followed. The page's session report carries the cap, the
// measured rate and the frames drawn (Module.cspace).
(function () {
  var MAIN_LOOP_RAF = 1;   // EM_TIMING_RAF
  var cap = 120;
  try {
    var v = localStorage.getItem('cs.fps');
    cap = v === 'display' ? 0 : v === '60' ? 60 : 120;
  } catch (e) { /* the default */ }
  var pace = Module.cspace = { cap: cap, refreshHz: 0, every: 1, background: false };

  // A match in a hidden tab: the browser runs no animation frames there, so the game would stop
  // talking to its server (which drops a silent player after 65 s), and it slows a hidden page's
  // own timers to once a second (once a minute after 5 minutes). A Worker's timer isn't slowed: its
  // tick runs a frame every 50 ms while hidden. Back on display frames when visible.
  //
  // One chain of frames at a time: each frame schedules the next, and the display frame asked for
  // before the page was hidden is still pending (a hidden page runs none). So in the background a
  // frame runs only from the Worker's tick, and when visible only from a display frame (that
  // pending one carries on); a frame from the other source is dropped, which ends its chain.
  var ticker = null, tickerUrl = null, due = false, fromTick = false;
  pace.frames = 0;
  function wrapRunner() {
    if (!MainLoop.runner || MainLoop.runner.hlPaced) return;
    var inner = MainLoop.runner;
    var runner = function () {
      if (pace.background !== fromTick) return;   // a frame from the other source: dropped
      inner();
    };
    runner.hlPaced = true;
    MainLoop.runner = runner;
  }
  function tick() {
    if (!MainLoop.func) {   // the engine has stopped
      ticker.terminate();
      ticker = null;
      pace.background = false;
      return;
    }
    if (!pace.background || !due) return;
    due = false;
    fromTick = true;
    try {
      MainLoop.runner();
    } finally {
      fromTick = false;
    }
  }
  pace.setBackground = function (on) {
    if (typeof _emscripten_set_main_loop_timing !== 'function' || typeof MainLoop === 'undefined' || !MainLoop.func
        || on === pace.background) return;
    if (on && !ticker) {
      try {
        // One script for every hidden spell (not a new blob URL each time, never freed)
        tickerUrl = tickerUrl || URL.createObjectURL(new Blob(['setInterval(function () { postMessage(0); }, 50);'],
          { type: 'text/javascript' }));
        ticker = new Worker(tickerUrl);
        ticker.onmessage = tick;
      } catch (e) {
        console.warn('cspace: no Worker for a hidden match (' + e + '): the game pauses while hidden');
        return;
      }
    }
    wrapRunner();
    pace.background = on;
    if (on) {
      _emscripten_set_main_loop_timing(0, 50);   // EM_TIMING_SETTIMEOUT: no skipped refreshes
      MainLoop.scheduler = function () { due = true; };   // the Worker's next tick runs it
      due = true;   // the chain starts at the next tick
    } else {
      due = false;
      if (ticker) {   // no ticks while visible
        ticker.terminate();
        ticker = null;
      }
      _emscripten_set_main_loop_timing(MAIN_LOOP_RAF, pace.every || 1);
      // The display frame pending since the page was hidden carries on; if there's none, a new one
      var frames = pace.frames;
      setTimeout(function () {
        if (!pace.background && pace.frames === frames && !document.hidden && MainLoop.func) MainLoop.scheduler();
      }, 1000);
    }
  };

  var last = 0, gaps = [], want = 1;

  function median(a) {
    var b = a.slice().sort(function (x, y) { return x - y; });
    return b[b.length >> 1];
  }

  function preFrame() {
    pace.frames++;
    // Display frames whenever visible: the game's own VSync off (gl_vsync 0, kept in its config)
    // would put the loop on setTimeout(0), past the cap, and on in a hidden single-player tab
    if (!pace.background && MainLoop.timingMode !== MAIN_LOOP_RAF) {
      _emscripten_set_main_loop_timing(MAIN_LOOP_RAF, cap ? want : 1);
      pace.every = cap ? want : 1;
    }
    if (!cap) return;
    var now = performance.now();
    if (last && !document.hidden) {
      var gap = now - last;
      if (gap > 0 && gap < 200) gaps.push(gap);   // not a stall, nor a hidden page
    }
    last = now;
    var every = MainLoop.timingMode === MAIN_LOOP_RAF ? Math.max(1, MainLoop.timingValue) : 1;
    if (gaps.length >= 60) {
      var hz = 1000 * every / median(gaps);   // each frame is "every" refreshes now
      gaps = [];
      pace.refreshHz = Math.round(hz);
      want = Math.max(1, Math.round(hz / cap));
    }
    // Also after the engine sets its main loop again (which resets the timing to every refresh)
    if (MainLoop.timingMode === MAIN_LOOP_RAF && MainLoop.timingValue !== want) {
      _emscripten_set_main_loop_timing(MAIN_LOOP_RAF, want);
      gaps = [];   // the frame times change with it
      pace.every = want;
    }
  }

  // The main loop's hooks exist once Emscripten's library is in (before main runs)
  function hook() {
    if (typeof MainLoop === 'undefined' || !MainLoop.preMainLoop || typeof _emscripten_set_main_loop_timing !== 'function') {
      console.warn('cspace: no main loop timing; the frame rate is not capped');
      return;
    }
    MainLoop.preMainLoop.push(preFrame);
  }
  Module.preRun = [].concat(Module.preRun || [], [hook]);
})();
