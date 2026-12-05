// Copyright (C) 2026 Mike Dillmann (DivCurl)
// GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries; see LICENSE and LICENSE-EXCEPTION.
//
// Fast-twitch play for the latency tests, run in the play page (latency-test.sh evals it): the
// game's own commands through its console (hl.cmd), so each becomes the engine's usercmds as keys
// would. Strafes that flip every 150-400 ms, forward and back, jumps, crouches, aim flicks (bursts
// of fast turning) and small pitch moves, fire bursts, weapon switches and reloads, at several
// hundred actions a minute. window.twitch.stop() ends it; window.twitch.count is the actions done.
(() => {
  if (window.twitch) return 'running';
  const cmd = (c) => { try { hl.cmd(c); } catch (e) { /* the engine stopped */ } };
  const rnd = (a, b) => a + Math.random() * (b - a);
  const pick = (xs) => xs[Math.floor(Math.random() * xs.length)];
  const t = { count: 0, t0: performance.now(), stopped: false, timers: [] };
  const later = (ms, fn) => { const id = setTimeout(() => { if (!t.stopped) fn(); }, ms); t.timers.push(id); };
  const act = (c) => { cmd(c); t.count++; };
  // Each loop: an action, then itself again after a random wait
  const loop = (min, max, fn) => { const go = () => { fn(); later(rnd(min, max), go); }; later(rnd(0, max), go); };
  let strafe = '';
  loop(150, 400, () => {   // strafe: left, right, or none (A/D)
    const next = pick(['moveleft', 'moveright', 'moveleft', 'moveright', '']);
    if (strafe) act('-' + strafe);
    if (next) act('+' + next);
    strafe = next;
  });
  let walk = '';
  loop(400, 1200, () => {   // forward mostly, sometimes back or still
    const next = pick(['forward', 'forward', 'forward', 'back', '']);
    if (walk) act('-' + walk);
    if (next) act('+' + next);
    walk = next;
  });
  loop(700, 2500, () => { act('+jump'); later(80, () => act('-jump')); });
  loop(1500, 4000, () => { act('+duck'); later(rnd(150, 600), () => act('-duck')); });
  loop(120, 500, () => {   // aim flicks: a burst of fast turning, either way
    const dir = pick(['left', 'right']);
    act('cl_yawspeed ' + Math.round(rnd(600, 2400)) + '; +' + dir);
    later(rnd(30, 120), () => act('-' + dir));
  });
  loop(600, 1800, () => {   // small pitch moves, up or down
    const dir = pick(['lookup', 'lookdown']);
    act('cl_pitchspeed ' + Math.round(rnd(150, 450)) + '; +' + dir);
    later(rnd(30, 90), () => act('-' + dir));
  });
  loop(250, 1200, () => { act('+attack'); later(rnd(60, 400), () => act('-attack')); });
  loop(4000, 9000, () => act(pick(['slot1', 'slot2', 'slot3', 'lastinv', 'invnext'])));
  loop(8000, 15000, () => { act('+reload'); later(100, () => act('-reload')); });
  t.stop = () => {
    t.stopped = true;
    t.timers.forEach(clearTimeout);
    cmd('-moveleft; -moveright; -forward; -back; -jump; -duck; -left; -right; -lookup; -lookdown; -attack; -reload');
  };
  t.perMinute = () => Math.round(t.count * 60000 / Math.max(1, performance.now() - t.t0));
  // The timers list stays small: finished ones go every few seconds
  setInterval(() => { if (t.timers.length > 2000) t.timers.splice(0, t.timers.length - 200); }, 5000);
  window.twitch = t;
  return 'started';
})()
