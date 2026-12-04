// Copyright (C) 2026 Mike Dillmann (DivCurl)
// GNU General Public License v3 or later; see LICENSE.
//
// M1 test page's match network (match.html: loader.js, this, then the engine). The engine's UDP
// socket is a WebSocket to the stand-in gateway's match (tools/MatchBridge.java), one packet per
// binary message, as the play page does on the gateway (engine patch 09's Module.hlNet). The
// server is 10.0.0.1:27015 on the match's own network.
//
// Query string: as loader.js, plus ?match=ws://127.0.0.1:PORT/?name=NAME (the bridge's socket);
// the page then starts with +connect 10.0.0.1:27015 unless args says otherwise.
// window.hl.match: packets and bytes each way, the round trip (ms) of the socket's pings.
// hl.autoplay(SECONDS): the player runs, strafes, turns, jumps and fires for that long (console
// commands, which move the player whatever menu is open; match-test.sh).
'use strict';

(function () {
  const url = q.get('match');
  if (!url) return;
  const SERVER_IP = ((10 << 24) | 1) >>> 0, SERVER_PORT = 27015;
  const m = hl.match = { up: 0, down: 0, pktUp: 0, pktDown: 0, rtt: 0, open: false, closed: '', queue: [] };
  const ws = new WebSocket(url);
  ws.binaryType = 'arraybuffer';
  ws.onopen = () => { m.open = true; out('match: connected to ' + url); };
  ws.onclose = (e) => { m.open = false; m.closed = e.code + ' ' + e.reason; out('match: closed ' + m.closed); };
  ws.onmessage = (e) => {
    if (typeof e.data === 'string') {
      if (e.data.startsWith('pong:')) {
        const rtt = performance.now() - Number(e.data.slice(5));
        m.rtt = m.rtt ? m.rtt * 0.7 + rtt * 0.3 : rtt;
      }
      return;
    }
    m.down += e.data.byteLength;
    m.pktDown++;
    if (m.queue.length < 2000) m.queue.push({ ip: SERVER_IP, port: SERVER_PORT, data: new Uint8Array(e.data) });
  };
  setInterval(() => { if (ws.readyState === 1) ws.send('ping:' + performance.now().toFixed(1)); }, 2000);
  Module.hlNet = {
    send(ip, port, bytes) {
      if (ws.readyState !== 1 || ip !== SERVER_IP || port !== SERVER_PORT) return -1;
      ws.send(bytes.slice());
      m.up += bytes.length;
      m.pktUp++;
      return bytes.length;
    },
    recv() { return m.queue.shift() || null; },
  };
  const PLAY = [['+forward', 1500], ['+attack', 600], ['+moveleft', 700], ['+right', 500], ['+forward', 1500],
    ['+moveright', 700], ['+attack', 400], ['+left', 700], ['+back', 500], ['+jump', 200]];
  hl.autoplay = (seconds) => {
    const end = performance.now() + seconds * 1000;
    let i = 0;
    const step = () => {
      if (performance.now() >= end) return;
      const [cmd, ms] = PLAY[i++ % PLAY.length];
      hl.cmd(cmd);
      setTimeout(() => { hl.cmd('-' + cmd.slice(1)); setTimeout(step, 50); }, ms);
    };
    step();
    return 'playing for ' + seconds + ' s';
  };
  // Connect once the socket is open (the engine's first connect packet would otherwise go nowhere)
  if (!/\+connect/.test(q.get('args') || '')) {
    let waiting = true, held = false;
    Module.preRun.push(() => { if (waiting) { held = true; addRunDependency('match-socket'); } });
    ws.addEventListener('open', () => { waiting = false; if (held) removeRunDependency('match-socket'); });
    Module.arguments.push('+connect', '10.0.0.1:27015');
  }
})();
