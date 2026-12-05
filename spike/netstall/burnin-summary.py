# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries; see LICENSE and LICENSE-EXCEPTION.
#
# Summarizes a burn-in run (burnin.sh): per player, the run in 5-minute pieces (frame rate, the
# slowest frames, long tasks, memory, the match's numbers), then the trends that tell a leak or a
# tiring browser (each memory's growth an hour, frame rate first piece against last), the browsers'
# processes from outside (memory and CPU by process type), and the machine and the gateway. Markdown.
#   python -I burnin-summary.py RUN_DIR
import csv, json, os, re, sys

d = sys.argv[1]
BUCKET = 300


def mean(xs):
    xs = [x for x in xs if x is not None]
    return sum(xs) / len(xs) if xs else None


def slope(pts):
    """Least-squares growth per hour of (seconds, value) points."""
    pts = [(t, v) for t, v in pts if v is not None]
    if len(pts) < 3:
        return None
    mt = sum(t for t, _ in pts) / len(pts)
    mv = sum(v for _, v in pts) / len(pts)
    den = sum((t - mt) ** 2 for t, _ in pts)
    return sum((t - mt) * (v - mv) for t, v in pts) / den * 3600 if den else None


def f(x, fmt='%.0f'):
    return '-' if x is None else fmt % x


def profile_of(log):
    """The test bed label (from the Chrome log) and the temp profile's number (from the driver's log)."""
    bed, num = 'full', None
    try:
        for line in open(os.path.join(d, log[:-4], 'chrome.log'), encoding='utf-8', errors='replace'):
            m = re.match(r'\[testbed\] (.+?) \(profiles', line)
            if m:
                bed = m.group(1)
                break
    except OSError:
        pass
    m = re.search(r'profile hlspike-chrome-(\d+)', open(os.path.join(d, log), encoding='utf-8', errors='replace').read())
    if m:
        num = m.group(1)
    return bed, num


logs = sorted((x for x in os.listdir(d) if re.fullmatch(r'p\d+\.log', x)), key=lambda x: int(x[1:-4]))
procs_of = {}
print('# Burn-in: %s\n' % os.path.basename(d.rstrip('/\\')))
for log in logs:
    p = log[:-4]
    bed, num = profile_of(log)
    if num:
        procs_of[num] = p
    text = open(os.path.join(d, log), encoding='utf-8', errors='replace').read()
    end = re.findall(r' = (\{"p":.*\})\s*$', text, re.M)
    end = json.loads(end[-1]) if end else {}
    try:
        burn = json.load(open(os.path.join(d, p, 'samples.json'), encoding='utf-8'))
    except (OSError, ValueError):
        burn = {}
    S = burn.get('samples', [])
    print('## %s (%s, lag %s)\n' % (p, bed, end.get('lag', '?')))
    m = end.get('match') or {}
    print('Ended %s; %d samples; buys %s, map rejoins %s; drops %s, reconnects %s, silences %s; errors: %s\n' % (
        'in the level' if end.get('inLevel') else ('out of the level (%s)' % (end.get('ended') or 'no overlay')),
        len(S), (end.get('player') or {}).get('buys', '-'), (end.get('player') or {}).get('rejoins', '-'),
        m.get('drops', '-'), m.get('reconnects', '-'), m.get('silences', '-'),
        '; '.join(end.get('errors') or []) or 'none'))
    if burn.get('noLongTasks'):
        print('(No long-task observer: %s)\n' % burn['noLongTasks'])
    if not S:
        print('No samples.\n')
        continue
    print('| Minutes | Map | Frame rate | Frame p99 / max ms | Frames over 50 / 100 ms | Long tasks (ms, longest) | JS heap MB | Game memory MB | Elements | Storage MB | Round trip | Response mean | Clamps | Interp |')
    print('|---|---|---|---|---|---|---|---|---|---|---|---|---|---|')
    buckets = {}
    for s in S:
        buckets.setdefault(s['t'] // BUCKET, []).append(s)
    for k in sorted(buckets):
        b = buckets[k]
        last = b[-1]
        maps = sorted({s.get('map') or '-' for s in b})
        print('| %d-%d | %s | %s | %s / %s | %d / %d | %d (%d, %d) | %s | %s | %s | %s | %s | %s | %s | %s |' % (
            k * BUCKET // 60, (k + 1) * BUCKET // 60, ', '.join(maps),
            f(mean([s['fps'] for s in b if s.get('inLevel')]), '%.1f'),
            f(max(s['frameP99'] for s in b)), f(max(s['frameMax'] for s in b)),
            sum(s['over50'] for s in b), sum(s['over100'] for s in b),
            sum(s['longTasks'] for s in b), sum(s['longTaskMs'] for s in b), max(s['longTaskMax'] for s in b),
            f(last.get('jsHeapMB'), '%.1f'), f(last.get('wasmMB')), f(last.get('dom')), f(last.get('storageMB')),
            f(mean([s.get('rtt') for s in b])), f(mean([s.get('respMean') for s in b])),
            f(sum(s.get('clampsDelta') or 0 for s in b)),
            ', '.join(sorted({str(s.get('interp')) for s in b}))))
    # Per visit of a map: the game's memory only grows (to the largest map so far), and storage with each
    # map's data, so the leak test is a map's second visit against its first: the same map, later
    visits = []
    for s in S:
        if not visits or visits[-1]['map'] != s.get('map'):
            visits.append({'map': s.get('map'), 'n': 0, 'list': []})
        visits[-1]['list'].append(s)
    if len(visits) > 1:
        print('\n| Visit | Map | Minutes | Frame rate | Frame p99 ms (worst) | Long tasks | JS heap MB at the end | Game memory MB | JS heap vs the first visit to the map |')
        print('|---|---|---|---|---|---|---|---|---|')
        seen = {}
        for i, v in enumerate(visits, 1):
            L = v['list']
            heap = L[-1].get('jsHeapMB')
            first = seen.setdefault(v['map'], heap)
            print('| %d | %s | %d-%d | %s | %s | %d | %s | %s | %s |' % (
                i, v['map'] or '-', L[0]['t'] // 60, L[-1]['t'] // 60,
                f(mean([s['fps'] for s in L if s.get('inLevel')]), '%.1f'), f(max(s['frameP99'] for s in L)),
                sum(s['longTasks'] for s in L), f(heap, '%.1f'), f(L[-1].get('wasmMB')),
                'first' if first is heap or first is None or heap is None else '%+.1f MB' % (heap - first)))
    warm = [s for s in S if s['t'] >= BUCKET] or S   # past the first 5 minutes: loading and the first map settle
    first = [s['fps'] for s in S if s['t'] < 2 * BUCKET and s.get('inLevel')]
    lastf = [s['fps'] for s in S if s['t'] >= S[-1]['t'] - 2 * BUCKET and s.get('inLevel')]
    print('\nTrends past the first 5 minutes, an hour: JS heap %s MB, game memory %s MB, elements %s, storage %s MB; frame rate first 10 min %s, last 10 min %s\n' % (
        f(slope([(s['t'], s.get('jsHeapMB')) for s in warm]), '%+.1f'),
        f(slope([(s['t'], s.get('wasmMB')) for s in warm]), '%+.0f'),
        f(slope([(s['t'], s.get('dom')) for s in warm]), '%+.0f'),
        f(slope([(s['t'], s.get('storageMB')) for s in warm]), '%+.0f'),
        f(mean(first), '%.1f'), f(mean(lastf), '%.1f')))

# The browsers' processes from outside
try:
    rows = list(csv.DictReader(open(os.path.join(d, 'procs.csv'), encoding='utf-8-sig')))
except OSError:
    rows = []
if rows:
    print('## Browser processes\n')
    print('Working set and private memory at the start (the first sample) and the end, growth an hour past the first 5 minutes, and CPU over the run (percent of one core).\n')
    print('| Player | Type | Count | Working set MB start / end | Private MB start / end | Private growth MB/h | CPU % of a core |')
    print('|---|---|---|---|---|---|---|')
    series = {}
    t0 = None
    for r in rows:
        h, m_, s_ = (int(x) for x in r['time'].split(':'))
        t = h * 3600 + m_ * 60 + s_
        if t0 is None:
            t0 = t
        if t < t0:
            t += 86400   # past midnight
        series.setdefault((r['profile'], r['type']), []).append((t - t0, r))
    # Only this run's browsers: the sampler sees every test browser on the machine, other tests' too
    for (prof, typ) in sorted((k for k in series if not procs_of or k[0] in procs_of), key=lambda k: (procs_of.get(k[0], k[0]), k[1])):
        pts = series[(prof, typ)]
        a, z = pts[0][1], pts[-1][1]
        dt = pts[-1][0] - pts[0][0]
        cpu = (float(z['cpuSec']) - float(a['cpuSec'])) / dt * 100 if dt > 0 else None
        warm = [(t, float(r['privateMB'])) for t, r in pts if t - pts[0][0] >= BUCKET]
        print('| %s | %s | %s | %s / %s | %s / %s | %s | %s |' % (
            procs_of.get(prof, 'profile ' + prof), typ, z['count'], a['workingSetMB'], z['workingSetMB'],
            a['privateMB'], z['privateMB'], f(slope(warm), '%+.0f'), f(cpu)))
    print()

# The machine and the gateway, in 5-minute pieces
print('## Machine and gateway\n')
cpu_b, gpu_b, gw_b = {}, {}, {}
try:
    rows = list(csv.reader(open(os.path.join(d, 'host-cpu.csv'), encoding='utf-8', errors='replace')))
    head = rows[0]
    cols = {int(m.group(1)): i for i, h in enumerate(head) for m in [re.search(r'Processor\((\d+)\)', h)] if m}
    for n, r in enumerate(x for x in rows[1:] if len(x) == len(head)):
        try:
            lo = mean([float(r[cols[c]]) for c in range(16) if c in cols])
            hi = mean([float(r[cols[c]]) for c in range(16, 32) if c in cols])
        except ValueError:
            continue
        cpu_b.setdefault(n * 2 // BUCKET, []).append((lo, hi))
except (OSError, IndexError):
    pass
try:
    n = 0
    for r in csv.reader(open(os.path.join(d, 'gpu.csv'), encoding='utf-8', errors='replace')):
        if len(r) < 5 or not r[1].strip().rstrip(' %').replace('.', '').isdigit():
            continue
        gpu_b.setdefault(n * 2 // BUCKET, []).append((float(r[1].strip().rstrip(' %')), float(r[4].strip().split()[0])))
        n += 1
except OSError:
    pass
try:
    n = 0
    for line in open(os.path.join(d, 'gateway.txt'), encoding='utf-8', errors='replace'):
        m = re.search(r' ([\d.]+)% ([\d.]+)(GiB|MiB)', line)
        if not m:
            continue
        mem = float(m.group(2)) * (1024 if m.group(3) == 'GiB' else 1)
        gw_b.setdefault(n * 10 // BUCKET, []).append((float(m.group(1)), mem))
        n += 1
except OSError:
    pass
print('| Minutes | CPUs 0-15 % | CPUs 16-31 % | RTX 5090 % | GPU memory MB | Gateway % of a core (max) | Gateway memory MB |')
print('|---|---|---|---|---|---|---|')
for k in sorted(set(cpu_b) | set(gpu_b) | set(gw_b)):
    c, g, w = cpu_b.get(k, []), gpu_b.get(k, []), gw_b.get(k, [])
    print('| %d-%d | %s | %s | %s | %s | %s (%s) | %s |' % (
        k * BUCKET // 60, (k + 1) * BUCKET // 60,
        f(mean([x[0] for x in c])), f(mean([x[1] for x in c])),
        f(mean([x[0] for x in g])), f(g[-1][1] if g else None),
        f(mean([x[0] for x in w])), f(max([x[0] for x in w]) if w else None), f(w[-1][1] if w else None)))
if gw_b:
    pts = [(k * BUCKET + i * 10, x[1]) for k in sorted(gw_b) for i, x in enumerate(gw_b[k])]
    print('\nGateway memory growth past the first 5 minutes: %s MB an hour' % f(slope([p for p in pts if p[0] >= BUCKET]), '%+.0f'))
