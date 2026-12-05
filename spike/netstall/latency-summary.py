# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries; see LICENSE and LICENSE-EXCEPTION.
#
# Summarizes latency-test.sh runs: a row per player, the added lag, the round trip, the game's
# response (from a command to the server's answer: median, p95, p99), prediction corrections a
# minute by size (8-32 units: a nudge; 32-64: a jump back; over 64: a snap, which also counts
# respawns and the death camera), interpolation clamps a minute (another player's update came too
# late to move them smoothly), frame rate and the longest frame, actions a minute, and what went
# wrong (drops, silences, reconnects), with each player's machine (a test bed profile, or "full": the RTX
# 5090); then a line per run on what the machine did meanwhile (CPU, GPU, the gateway). Markdown.
#   python -I latency-summary.py SECONDS RUN_DIR [...]
import csv, json, os, re, sys

secs = float(sys.argv[1])
mins = secs / 60


def profile(d, f):
    """The player's machine: the test bed profile's label from its Chrome log, else "full" (the RTX 5090)."""
    try:
        for line in open(os.path.join(d, f[:-4], 'chrome.log'), encoding='utf-8', errors='replace'):
            m = re.match(r'\[testbed\] (.+?) \(profiles', line)
            if m:
                return m.group(1)
    except OSError:
        pass
    return 'full'


def mean(xs):
    return sum(xs) / len(xs) if xs else float('nan')


def host(d):
    """What the machine did meanwhile: CPUs 0-15 and 16-31 busy (percent), the RTX 5090's use, the gateway's CPU."""
    out = []
    try:
        rows = list(csv.reader(open(os.path.join(d, 'host-cpu.csv'), encoding='utf-8', errors='replace')))
        head, body = rows[0], [r for r in rows[1:] if len(r) == len(rows[0])]
        cols = {int(m.group(1)): i for i, h in enumerate(head) for m in [re.search(r'Processor\((\d+)\)', h)] if m}
        def busy(cpus):
            v = [float(r[cols[c]]) for r in body for c in cpus if c in cols and r[cols[c]].strip()]
            return mean(v)
        out.append('CPUs 0-15 %.0f%%, 16-31 %.0f%%' % (busy(range(16)), busy(range(16, 32))))
    except (OSError, IndexError, ValueError):
        pass
    try:
        g = [float(r[1].strip().rstrip(' %')) for r in csv.reader(open(os.path.join(d, 'gpu.csv'), encoding='utf-8'))
             if len(r) > 1 and r[1].strip().rstrip(' %').replace('.', '').isdigit()]
        out.append('RTX 5090 %.0f%% (max %.0f%%)' % (mean(g), max(g)))
    except (OSError, ValueError):
        pass
    try:
        c = [float(m.group(1)) for line in open(os.path.join(d, 'gateway.txt'), encoding='utf-8', errors='replace')
             for m in [re.search(r' ([\d.]+)%', line)] if m]
        out.append('gateway %.0f%% of a core (max %.0f%%)' % (mean(c), max(c)))
    except (OSError, ValueError):
        pass
    return ', '.join(out) or 'no samples'


print('| Run | Player | Machine | Added lag | Round trip median / p95 / max | Response mean / median / p95 / p99 | Nudges /min | Jump backs /min | Snaps /min | Clamps /min | Interp (s at 0.05, switches) | Frame rate, longest frame | Actions /min | Trouble |')
print('|---|---|---|---|---|---|---|---|---|---|---|---|---|---|')
hosts = []
for d in sys.argv[2:]:
    run = os.path.basename(d.rstrip('/\\'))
    logs = sorted((f for f in os.listdir(d) if re.fullmatch(r'p\d+\.log', f)), key=lambda f: int(f[1:-4]))
    for f in logs:
        text = open(os.path.join(d, f), encoding='utf-8', errors='replace').read()
        m = re.findall(r' = (\{"p":.*\})\s*$', text, re.M)
        st = re.findall(r'stats (\{.*\})\s*$', text, re.M)
        if not m:
            print('| %s | %s | %s | | | | | | | | | | | no result (see the log) |' % (run, f[:-4], profile(d, f)))
            continue
        r = json.loads(m[-1])
        mt = r.get('match') or {}
        net = mt.get('net') or {}
        resp = net.get('response') or {}
        rtt = mt.get('rtt') or {}
        o8, o32, o64 = resp.get('over8', 0), resp.get('over32', 0), resp.get('over64', 0)
        fps = long = ''
        if st:
            try:
                s = json.loads(st[-1])
                fps, long = round(s.get('fps', 0)), round(s.get('longFrameMs', 0))
            except ValueError:
                pass
        trouble = []
        for k in ('drops', 'silences', 'reconnects', 'rejoins'):
            if mt.get(k):
                trouble.append('%s %d' % (k, mt[k]))
        if r.get('ended'):
            trouble.append('ended: ' + r['ended'])
        if not r.get('inLevel'):
            trouble.append('not in the level')
        trouble += [e for e in r.get('errors', []) if not e.startswith('dropped')]
        if mt.get('lagLost'):
            trouble.append('%d packets lost on the line' % mt['lagLost'])
        ip = mt.get('interp') or {}
        interp = '%s, %s' % (ip.get('lowSec', ''), ip.get('switches', '')) if ip else ''
        print('| %s | %d | %s | %s | %s / %s / %s | %s / %s / %s / %s | %.1f | %.1f | %.1f | %.0f | %s | %s, %s ms | %s | %s |' % (
            run, r['p'], profile(d, f), r.get('lag'), rtt.get('median', ''), rtt.get('p95', ''), rtt.get('max', ''),
            resp.get('mean', ''), resp.get('median', ''), resp.get('p95', ''), resp.get('p99', ''),
            (o8 - o32) / mins, (o32 - o64) / mins, o64 / mins, net.get('clamps', 0) / mins, interp,
            fps, long, r.get('apm', ''), ', '.join(trouble) or 'none'))
    hosts.append((run, host(d)))
print()
for run, h in hosts:
    print('- %s: %s' % (run, h))
