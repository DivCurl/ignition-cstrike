// Copyright (C) 2026 Mike Dillmann (DivCurl)
// GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries; see LICENSE and LICENSE-EXCEPTION.
//
// The Metrics page: fetches /system/cstrike/metrics/history?range= (the admin's), draws its
// charts as plain SVG (no library), and fills the summary, maps and session cards. The range is
// remembered in this browser; the page fetches again every minute while it's visible. Table View
// lists every step's numbers, for screen readers and for reading exact values.
(() => {
  'use strict';

  const BASE = '/system/cstrike/';
  const NS = 'http://www.w3.org/2000/svg';
  const ACCENT = 'var(--accent)', SECOND = 'var(--second)', STALL = '#e0735f';
  const RANGES = { '24h': 'Last 24 Hours', '7d': 'Last 7 Days', '30d': 'Last 30 Days', '1y': 'Last Year' };
  const $ = (id) => document.getElementById(id);

  let range = '24h';
  try { range = localStorage.getItem('cs.metricsRange') || '24h'; } catch (e) { /* no storage */ }
  if (!RANGES[range]) range = '24h';
  let data = null;
  let showTable = false;

  // ------------------------------------------------------------------ formatting (the browser's time zone)

  const DAYS = ['Sun', 'Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat'];
  const MONTHS = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec'];
  const p2 = (n) => (n < 10 ? '0' : '') + n;
  const date = (t) => new Date(t * 1000);
  const hm = (t) => { const d = date(t); return p2(d.getHours()) + ':' + p2(d.getMinutes()); };
  const md = (t) => { const d = date(t); return MONTHS[d.getMonth()] + ' ' + d.getDate(); };
  const dmd = (t) => DAYS[date(t).getDay()] + ' ' + md(t);
  const sameDay = (a, b) => date(a).toDateString() === date(b).toDateString();
  const esc = (s) => String(s).replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));
  const plural = (n, one, many) => n + ' ' + (n === 1 ? one : (many || one + 's'));

  /** A step's time for tooltips and the table: "Wed Dec 2, 12:30", or the day alone for day steps. */
  function when(t) {
    return data.step >= 86400 ? dmd(t) : dmd(t) + ', ' + hm(t);
  }

  /** A moment in the summary: "12:43" today, "Wed 12:30" this week, else "Nov 17 12:30" (or "Nov 17" for days). */
  function moment(t) {
    if (data.step >= 86400) return dmd(t);
    if (sameDay(t, data.now)) return hm(t);
    if (data.now - t < 6 * 86400) return DAYS[date(t).getDay()] + ' ' + hm(t);
    return md(t) + ' ' + hm(t);
  }

  function duration(min) {
    min = Math.round(min);
    if (min < 60) return min + ' min';
    return Math.floor(min / 60) + ' h ' + (min % 60 ? p2(min % 60) + ' min' : '');
  }

  function hours(min) {
    if (min < 60) return min + ' min';
    const h = min / 60;
    return (h < 10 ? (Math.round(h * 10) / 10).toString() : Math.round(h).toString()) + ' h';
  }

  function size(bytes) {
    return bytes >= 100 * 1024 ? (bytes / 1048576).toFixed(1) + ' MB' : Math.max(1, Math.round(bytes / 1024)) + ' KB';
  }

  // ------------------------------------------------------------------ SVG

  function el(tag, attrs, text) {
    const e = document.createElementNS(NS, tag);
    for (const k in attrs) e.setAttribute(k, attrs[k]);
    if (text != null) e.textContent = text;
    return e;
  }

  /** Index runs of values that aren't null: a gap in the history stays a gap. */
  function runs(vals) {
    const out = [];
    let cur = [];
    vals.forEach((v, i) => {
      if (v == null) { if (cur.length) out.push(cur); cur = []; } else cur.push(i);
    });
    if (cur.length) out.push(cur);
    return out;
  }

  function maxOf(arrs) {
    let m = 0;
    arrs.forEach((a) => a.forEach((v) => { if (v != null && v > m) m = v; }));
    return m;
  }

  /** The x axis's ticks for the range: every 3 hours, each day, every 4 days, each month. */
  function xticks(t0, t1) {
    const out = [];
    const d = date(t0);
    if (data.range === '24h') {
      d.setMinutes(0, 0, 0);
      while (d.getTime() / 1000 <= t1) {
        const t = d.getTime() / 1000;
        if (t >= t0 && d.getHours() % 3 === 0) out.push([t, p2(d.getHours()) + ':00']);
        d.setHours(d.getHours() + 1);
      }
      return out;
    }
    d.setHours(0, 0, 0, 0);
    if (data.range === '1y') {
      d.setDate(1);
      while (d.getTime() / 1000 <= t1) {
        const t = d.getTime() / 1000;
        if (t >= t0) out.push([t, MONTHS[d.getMonth()] + (d.getMonth() === 0 ? ' ' + d.getFullYear() : '')]);
        d.setMonth(d.getMonth() + 1);
      }
      return out;
    }
    let k = 0;
    while (d.getTime() / 1000 <= t1) {
      const t = d.getTime() / 1000;
      if (t > t0) {
        if (data.range === '7d') out.push([t, DAYS[d.getDay()] + ' ' + d.getDate()]);
        else if (k++ % 4 === 0) out.push([t, md(t)]);
      }
      d.setDate(d.getDate() + 1);
    }
    return out;
  }

  /**
   * A line chart drawn to its box's width. o: h, ymax, yticks, yfmt, lines [{vals, color, label}],
   * area (the line index filled under), band {lo, hi}, overlay (a sentence in the middle),
   * tip (i -> [[text, color]]), label (the chart's text alternative).
   */
  function chart(box, o) {
    const w = Math.max(280, box.clientWidth);
    const h = o.h;
    const L = 46, R = 78, T = 10, B = 24;
    const pw = w - L - R, ph = h - T - B;
    const ts = data.t;
    const t0 = ts[0], t1 = ts[ts.length - 1] > t0 ? ts[ts.length - 1] : t0 + 1;
    const x = (i) => L + pw * (ts[i] - t0) / (t1 - t0);
    const y = (v) => T + ph * (1 - Math.min(v, o.ymax) / o.ymax);
    const s = el('svg', { width: w, height: h, viewBox: `0 0 ${w} ${h}`, role: 'img', 'aria-label': o.label });
    o.yticks.forEach((v) => {
      s.appendChild(el('line', { x1: L, x2: L + pw, y1: y(v), y2: y(v), stroke: v === 0 ? '#333' : '#1f1f1f' }));
      s.appendChild(el('text', { x: L - 8, y: y(v) + 4, fill: '#7a7a7a', 'font-size': 11, 'text-anchor': 'end' }, o.yfmt(v)));
    });
    xticks(t0, t1).forEach(([t, lab]) => {
      const xx = L + pw * (t - t0) / (t1 - t0);
      s.appendChild(el('line', { x1: xx, x2: xx, y1: T + ph, y2: T + ph + 4, stroke: '#444' }));
      s.appendChild(el('text', { x: xx + 4, y: h - 6, fill: '#7a7a7a', 'font-size': 11 }, lab));
    });
    if (o.band) {
      const both = o.band.lo.map((v, i) => (v != null && o.band.hi[i] != null ? v : null));
      runs(both).forEach((r) => {
        const pts = r.map((i) => `${x(i).toFixed(1)},${y(o.band.hi[i]).toFixed(1)}`)
          .concat(r.slice().reverse().map((i) => `${x(i).toFixed(1)},${y(o.band.lo[i]).toFixed(1)}`));
        if (r.length === 1) return;
        s.appendChild(el('polygon', { points: pts.join(' '), fill: ACCENT, 'fill-opacity': 0.22 }));
      });
    }
    if (o.area != null) {
      const vals = o.lines[o.area].vals;
      runs(vals).forEach((r) => {
        const pts = [`${x(r[0]).toFixed(1)},${y(0)}`].concat(r.map((i) => `${x(i).toFixed(1)},${y(vals[i]).toFixed(1)}`))
          .concat([`${x(r[r.length - 1]).toFixed(1)},${y(0)}`]);
        s.appendChild(el('polygon', { points: pts.join(' '), fill: o.lines[o.area].color, 'fill-opacity': 0.13 }));
      });
    }
    const ends = [];
    o.lines.forEach((ln) => {
      runs(ln.vals).forEach((r) => {
        if (r.length === 1) {   // a lone step: a dot, as a line needs two
          s.appendChild(el('circle', { cx: x(r[0]), cy: y(ln.vals[r[0]]), r: 1.5, fill: ln.color }));
          return;
        }
        const d = r.map((i, k) => (k ? 'L' : 'M') + x(i).toFixed(1) + ',' + y(ln.vals[i]).toFixed(1)).join(' ');
        s.appendChild(el('path', { d, fill: 'none', stroke: ln.color, 'stroke-width': 2, 'stroke-linejoin': 'round', 'stroke-linecap': 'round' }));
      });
      let last = -1;
      ln.vals.forEach((v, i) => { if (v != null) last = i; });
      if (last >= 0 && ln.label) ends.push([y(ln.vals[last]) + 4, x(last), ln.label]);
    });
    ends.sort((a, b) => a[0] - b[0]);
    for (let k = 1; k < ends.length; k++) if (ends[k][0] - ends[k - 1][0] < 13) ends[k][0] = ends[k - 1][0] + 13;
    ends.forEach(([yy, xx, lab]) => s.appendChild(el('text', { x: xx + 8, y: yy, fill: '#b4b4b4', 'font-size': 11 }, lab)));
    if (o.overlay) {
      s.appendChild(el('text', { x: L + pw / 2, y: T + ph / 2, fill: '#7a7a7a', 'font-size': 12, 'text-anchor': 'middle' }, o.overlay));
    }
    // Hover: a crosshair and the step's values
    const hover = el('g', { 'pointer-events': 'none' });
    s.appendChild(hover);
    const pad = el('rect', { x: L, y: T, width: pw, height: ph, fill: 'transparent' });
    s.appendChild(pad);
    const show = (ev) => {
      const rect = s.getBoundingClientRect();
      const mx = (ev.clientX - rect.left) * (w / rect.width);
      const tt = t0 + (mx - L) / pw * (t1 - t0);
      let i = 0, best = Infinity;
      ts.forEach((t, k) => { const dd = Math.abs(t - tt); if (dd < best) { best = dd; i = k; } });
      hover.textContent = '';
      const rows = o.tip(i);
      if (!rows) return;
      const xx = x(i);
      hover.appendChild(el('line', { x1: xx, x2: xx, y1: T, y2: T + ph, stroke: '#666', 'stroke-dasharray': '3,3' }));
      o.lines.forEach((ln) => {
        if (ln.vals[i] != null) hover.appendChild(el('circle', { cx: xx, cy: y(ln.vals[i]), r: 4, fill: ln.color, stroke: '#111', 'stroke-width': 2 }));
      });
      const bw = 28 + 6.7 * Math.max(...rows.map((r) => r[0].length)), bh = 16 + 16 * rows.length;
      const bx = xx + 14 + bw < L + pw ? xx + 14 : xx - 14 - bw;
      hover.appendChild(el('rect', { x: bx, y: T + 6, width: bw, height: bh, fill: '#0d0d0d', stroke: '#444', rx: 2 }));
      rows.forEach(([text, color], k) => {
        if (color) hover.appendChild(el('rect', { x: bx + 10, y: T + 14 + 16 * k, width: 12, height: 2, fill: color }));
        hover.appendChild(el('text', { x: bx + (color ? 28 : 10), y: T + 22 + 16 * k, fill: color ? '#c8c8c8' : '#9a9a9a', 'font-size': 11 }, text));
      });
    };
    pad.addEventListener('mousemove', show);
    pad.addEventListener('mouseleave', () => { hover.textContent = ''; });
    box.replaceChildren(s);
  }

  /** Stalls as ticks under the frame rate chart, on the same time axis (a strip of its own, not a second y axis). */
  function stallStrip(box) {
    const w = Math.max(280, box.clientWidth);
    const L = 46, R = 78, pw = w - L - R;
    const ts = data.t, t0 = ts[0], t1 = ts[ts.length - 1] > t0 ? ts[ts.length - 1] : t0 + 1;
    const total = data.stalls.reduce((a, b) => a + (b || 0), 0);
    const s = el('svg', { width: w, height: 26, viewBox: `0 0 ${w} 26`, role: 'img',
      'aria-label': total ? plural(total, 'stall') + ' on the match servers in this range' : 'No stalls on the match servers in this range' });
    s.appendChild(el('text', { x: L - 8, y: 16, fill: '#7a7a7a', 'font-size': 11, 'text-anchor': 'end' }, 'Stalls'));
    s.appendChild(el('line', { x1: L, x2: L + pw, y1: 20, y2: 20, stroke: '#262626' }));
    data.stalls.forEach((c, i) => {
      if (!c) return;
      const xx = L + pw * (ts[i] - t0) / (t1 - t0);
      const hh = Math.min(16, 5 + 4 * c);
      s.appendChild(el('line', { x1: xx, x2: xx, y1: 20 - hh, y2: 20, stroke: STALL, 'stroke-width': 2 }));
    });
    box.replaceChildren(s);
  }

  // ------------------------------------------------------------------ the page

  function figures(items) {
    $('mxFigures').innerHTML = items.map(([label, value, small, sub]) =>
      `<div class="figure"><div class="label">${label}</div><div class="value">${esc(value)}${small ? '<small>' + small + '</small>' : ''}</div>`
      + `<div class="sub">${sub}</div></div>`).join('');
  }

  function render() {
    const d = data, s = d.summary;
    // the stats bar
    const days = d.since == null ? 0 : Math.max(0, Math.floor((d.now - d.since) / 86400));
    const since = d.since == null ? 'No history yet'
      : sameDay(d.since, d.now) ? 'History since ' + hm(d.since) + ' today'
        : 'History since ' + md(d.since) + ' (' + plural(days, 'day') + ')';
    const bar = $('mxBar');
    const links = bar.querySelector('.stat-links');
    bar.replaceChildren();
    ['Metrics', since, 'Sampled every minute', size(d.store.bytes) + ' on the gateway'].forEach((t, i) => {
      if (i) { const sp = document.createElement('span'); sp.className = 'sep'; sp.textContent = '|'; bar.appendChild(sp); }
      const x = document.createElement('span'); x.textContent = t; bar.appendChild(x);
    });
    bar.appendChild(links);
    const steps = { 60: '1-minute steps', 900: '15-minute steps', 3600: '1-hour steps', 86400: '1-day steps' };
    $('mxNote').textContent = (steps[d.step] || '') + ' · updated ' + hm(Math.floor(Date.now() / 1000)) + ' · times in this browser’s time zone';
    document.querySelectorAll('.seg button').forEach((b) => b.setAttribute('aria-pressed', String(b.dataset.range === d.range)));

    // the summary
    $('mxSummaryTitle').textContent = RANGES[d.range];
    const g = s.games || {}, run = s.running || {};
    const ended = (g.match || 0) + (g.practice || 0), running = (run.match || 0) + (run.practice || 0);
    const matches = (g.match || 0) + (run.match || 0), practice = (g.practice || 0) + (run.practice || 0);
    let gamesSub;
    if (ended + running === 0) gamesSub = 'none yet';
    else if (ended === 0) gamesSub = plural(running, 'match', 'matches') + ', ' + (running === 1 ? 'still running' : running === 2 ? 'both still running' : 'all still running');
    else gamesSub = plural(matches, 'match', 'matches') + ' &middot; ' + practice + ' bot practice' + (running ? ' &middot; ' + running + ' running' : '');
    const pm = s.playMinutes || 0;
    const play = pm < 60 ? [String(pm), 'min'] : [hours(pm).replace(' h', ''), 'h'];
    figures([
      ['Peak Players', String(s.peak), '', s.peakAt != null ? esc(moment(s.peakAt)) + ', in ' + plural(s.peakGames, 'match', 'matches') : 'nobody has played yet'],
      ['Games', String(ended + running), '', gamesSub],
      ['Play Time', play[0], play[1], s.sessionMedian != null ? 'median session ' + duration(s.sessionMedian) : 'no session has ended yet'],
      ['Frame Rate', s.fps50 != null ? String(s.fps50) : '–', s.fps50 != null ? 'fps' : '',
        s.fps50 != null ? 'median &middot; slowest 5% of seconds ' + s.fps5 : 'no frame rates reported yet'],
    ]);

    // Players and Games
    const fresh = d.since == null || d.since > d.start;
    const peakI = d.players.indexOf(Math.max(...d.players.filter((v) => v != null), -1));
    const ymaxP = niceCount(maxOf([d.players, d.games]));
    chart($('mxPlayers'), {
      h: 230, ymax: ymaxP, yticks: [0, 1, 2, 3, 4].map((k) => k * ymaxP / 4), yfmt: String,
      lines: [{ vals: d.players, color: ACCENT, label: 'Players' }, { vals: d.games, color: SECOND, label: 'Games' }], area: 0,
      overlay: fresh ? (d.since == null ? 'Collecting from now.' : 'Collecting since ' + hm(d.since) + '.') + ' The history fills in a minute at a time.' : null,
      tip: (i) => d.players[i] == null ? null : [[when(d.t[i]), null], ['Players at once ' + d.players[i], ACCENT], ['Games at once   ' + d.games[i], SECOND]],
      label: 'Players and games at once, ' + RANGES[d.range].toLowerCase() + ': peak ' + plural(s.peak, 'player')
        + (peakI >= 0 && s.peakAt != null ? ' at ' + when(s.peakAt) : '') + '. Table View lists every step.',
    });

    // Frame Rate and its stalls
    const fmax = maxOf([d.fps50]);
    const ymaxF = fmax <= 135 ? 150 : Math.ceil((fmax + 15) / 30) * 30;
    const fstep = ymaxF > 300 ? 60 : 30;
    const fticks = [];
    for (let v = 0; v <= ymaxF - fstep; v += fstep) fticks.push(v);
    chart($('mxFps'), {
      h: 190, ymax: ymaxF, yticks: fticks, yfmt: String,
      lines: [{ vals: d.fps50, color: ACCENT, label: 'Median' }], band: { lo: d.fps5, hi: d.fps50 },
      tip: (i) => d.fps50[i] == null ? null : [[when(d.t[i]), null], ['Median     ' + d.fps50[i] + ' fps', ACCENT],
        ['Slowest 5% ' + d.fps5[i] + ' fps', null]].concat(d.stalls[i] ? [[plural(d.stalls[i], 'stall'), null]] : []),
      label: s.fps50 != null ? 'Players’ frame rate: median ' + s.fps50 + ' fps, slowest 5% ' + s.fps5 + ' fps. Table View lists every step.'
        : 'Players’ frame rate: none reported in this range.',
    });
    stallStrip($('mxStalls'));
    $('mxFpsNote').innerHTML = 'In players&#39; browsers. ' + (s.stalls ? '<b>' + plural(s.stalls, 'stall') + '</b> on the match servers (over 100 ms between frames).'
      : 'No stalls on the match servers.');

    // Gateway
    const cmax = maxOf([d.cpu, d.servers]);
    const ymaxC = [10, 20, 40, 60, 80, 100].find((v) => cmax <= v * 0.95) || 100;
    chart($('mxCpu'), {
      h: 216, ymax: ymaxC, yticks: [0, 1, 2, 3, 4].map((k) => k * ymaxC / 4), yfmt: (v) => (Math.round(v * 10) / 10) + '%',
      lines: [{ vals: d.cpu, color: ACCENT, label: 'Gateway' }, { vals: d.servers, color: SECOND, label: 'Matches' }],
      tip: (i) => d.cpu[i] == null ? null : [[when(d.t[i]), null], ['Gateway process ' + d.cpu[i] + '%', ACCENT], ['Match servers   ' + d.servers[i] + '%', SECOND]],
      label: 'The gateway process’s CPU and the match servers’ share, as a percent of all ' + d.cores + ' cores. Table View lists every step.',
    });
    const gb = (mb) => (mb / 1024).toFixed(1);
    $('mxCpuNote').innerHTML = 'Share of the gateway&#39;s ' + d.cores + ' cores. Heap <b>' + gb(s.heapMB) + ' of ' + gb(s.heapMaxMB) + ' GB</b> now'
      + (s.heapPeakMB > s.heapMB ? ', peak ' + gb(s.heapPeakMB) + ' GB' : '') + '; garbage collection ' + s.gcPercent + '% of the time.';

    // Maps Played
    if (!d.maps.length) {
      $('mxMaps').innerHTML = '<div class="empty">No game has ended yet.<br>A map counts here when its game ends.</div>';
    } else {
      const top = d.maps.slice(0, 7), rest = d.maps.slice(7);
      const most = Math.max(1, top[0].minutes);
      $('mxMaps').innerHTML = '<table class="maps"><thead><tr><th scope="col">Map</th><th scope="col" class="num">Games</th><th scope="col" class="num">Play Time</th>'
        + '<th scope="col"><span class="sr">Bar</span></th></tr></thead><tbody>'
        + top.map((m) => `<tr><td>${esc(m.map)}${m.title ? ' <span class="title">' + esc(m.title) + '</span>' : ''}</td><td class="num">${m.games}</td>`
          + `<td class="num">${hours(m.minutes)}</td><td class="barcell"><div class="bar" style="width:${Math.round(100 * m.minutes / most)}%"></div></td></tr>`).join('')
        + '</tbody></table><div class="muted chart-note">'
        + (rest.length ? 'And ' + plural(rest.length, 'more map') + ', ' + hours(rest.reduce((a, m) => a + m.minutes, 0)) + '. ' : '')
        + 'Bot practice counts its map too.</div>';
    }

    // Session Length
    if (!s.sessionCount) {
      $('mxSessions').innerHTML = '<div class="empty">No session has ended yet.<br>Each one counts when its player leaves the play page.</div>';
    } else {
      const top = Math.max(1, ...s.sessions);
      const labels = ['Under 5 min', '5-15', '15-30', '30-60', 'Over 1 h'];
      $('mxSessions').innerHTML = '<div class="hist" role="img" aria-label="Sessions by length: '
        + s.sessions.map((c, i) => labels[i] + ' ' + c).join(', ') + '">'
        + s.sessions.map((c) => `<div class="col"><div class="n">${c}</div><div class="b" style="height:${Math.max(2, Math.round(118 * c / top))}px"></div></div>`).join('')
        + '</div><div class="hist-labels" aria-hidden="true">' + labels.map((l) => '<span>' + l + '</span>').join('') + '</div>'
        + '<div class="muted chart-note">A session is one player on a play page, start to finish. <b>' + plural(s.sessionCount, 'session')
        + '</b>, median ' + duration(s.sessionMedian) + ', longest ' + duration(s.sessionLongest) + '.</div>';
    }
    renderTable();
  }

  /** Players: 4, 8 or 16, else a multiple of 4. */
  function niceCount(v) {
    if (v <= 4) return 4;
    if (v <= 8) return 8;
    if (v <= 16) return 16;
    return Math.ceil(v / 8) * 8;
  }

  function renderTable() {
    $('mxTableCard').hidden = !showTable;
    $('mxTable').setAttribute('aria-expanded', String(showTable));
    $('mxTable').textContent = showTable ? 'Hide Table' : 'Table View';
    if (!showTable || !data) return;
    const d = data;
    const rows = [];
    for (let i = d.t.length - 1; i >= 0; i--) {
      if (d.players[i] == null) continue;
      rows.push(`<tr><td>${esc(when(d.t[i]))}</td><td class="num">${d.players[i]}</td><td class="num">${d.games[i]}</td>`
        + `<td class="num">${d.fps50[i] == null ? '' : d.fps50[i]}</td><td class="num">${d.fps5[i] == null ? '' : d.fps5[i]}</td>`
        + `<td class="num">${d.stalls[i]}</td><td class="num">${d.cpu[i]}%</td><td class="num">${d.servers[i]}%</td></tr>`);
    }
    $('mxTableBody').innerHTML = rows.length ? '<table><caption class="sr">Every step, newest first</caption><thead><tr><th scope="col">Time</th>'
      + '<th scope="col" class="num">Players</th><th scope="col" class="num">Games</th><th scope="col" class="num">Median fps</th>'
      + '<th scope="col" class="num">Slowest 5% fps</th><th scope="col" class="num">Stalls</th><th scope="col" class="num">Gateway CPU</th>'
      + '<th scope="col" class="num">Match Servers CPU</th></tr></thead><tbody>' + rows.join('') + '</tbody></table>'
      : '<div class="muted">No history in this range yet.</div>';
  }

  async function load() {
    try {
      const r = await fetch(BASE + 'metrics/history?range=' + encodeURIComponent(range), { cache: 'no-store' });
      if (r.status === 403) { location.reload(); return; }   // logged out: the page asks for the login
      if (!r.ok) throw new Error('The gateway answered ' + r.status + '.');
      data = await r.json();
      $('mxError').textContent = '';
      render();
    } catch (e) {
      $('mxError').textContent = 'Could not load the history: ' + e.message;
    }
  }

  document.querySelectorAll('.seg button').forEach((b) => b.addEventListener('click', () => {
    range = b.dataset.range;
    try { localStorage.setItem('cs.metricsRange', range); } catch (e) { /* no storage */ }
    document.querySelectorAll('.seg button').forEach((x) => x.setAttribute('aria-pressed', String(x === b)));
    load();
  }));
  $('mxTable').addEventListener('click', () => { showTable = !showTable; renderTable(); });
  let resized = 0;
  addEventListener('resize', () => { clearTimeout(resized); resized = setTimeout(() => { if (data) render(); }, 150); });
  setInterval(() => { if (document.visibilityState === 'visible') load(); }, 60000);
  document.addEventListener('visibilitychange', () => { if (document.visibilityState === 'visible' && data && Date.now() / 1000 - data.now > 60) load(); });
  document.querySelectorAll('.seg button').forEach((x) => x.setAttribute('aria-pressed', String(x.dataset.range === range)));
  load();
})();
