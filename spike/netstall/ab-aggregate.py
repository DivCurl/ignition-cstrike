# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries; see LICENSE and LICENSE-EXCEPTION.
#
# ab-borderline.sh's runs boiled down: per profile, the old settings' players against the new ones'
# (a run's arms.txt says which player had which: "alt" is the old; a run named -old or -new is all
# one), each number the mean over the arm's players across the runs. Prediction corrections are
# given a minute and per 1,000 packets from the gateway too: the engine checks its prediction on
# each update, so one error lasting several updates counts once each, and more updates a second
# count more. Markdown.
#   python -I ab-aggregate.py SECONDS RUN_DIR [...]
import json, os, re, sys

mins = float(sys.argv[1]) / 60


def bed_of(d, p):
    try:
        for line in open(os.path.join(d, p, 'chrome.log'), encoding='utf-8', errors='replace'):
            m = re.match(r'\[testbed\] (.+?) \(profiles', line)
            if m:
                return m.group(1)
    except OSError:
        pass
    return None


def mean(xs):
    xs = [x for x in xs if x is not None]
    return sum(xs) / len(xs) if xs else float('nan')


groups = {}   # (profile, arm) -> [player rows]
order = []
for d in sys.argv[2:]:
    run = os.path.basename(d.rstrip('/\\'))
    m = re.match(r'lat-[^-]+-(.+?)-(old|new|\d+)$', run)
    prof, tail = (m.group(1), m.group(2)) if m else (run, '')
    arms = {}
    try:
        for line in open(os.path.join(d, 'arms.txt'), encoding='utf-8'):
            p, a = line.split()
            arms[p] = 'old' if a == 'alt' else 'new'
    except OSError:
        pass
    for f in sorted((x for x in os.listdir(d) if re.fullmatch(r'p\d+\.log', x)), key=lambda x: int(x[1:-4])):
        p = f[:-4]
        arm = tail if tail in ('old', 'new') else arms.get(p, 'new')
        key = (prof, arm)
        if key not in groups:
            groups[key] = []
            if prof not in [k for k, _ in order]:
                order.append((prof, None))
        text = open(os.path.join(d, f), encoding='utf-8', errors='replace').read()
        ends = re.findall(r' = (\{"p":.*\})\s*$', text, re.M)
        if not ends:
            groups[key].append({'run': run, 'p': p, 'missing': True})
            continue
        r = json.loads(ends[-1])
        mt = r.get('match') or {}
        net = mt.get('net') or {}
        resp = net.get('response') or {}
        st = re.findall(r'stats (\{.*\})\s*$', text, re.M)
        fps = None
        if st:
            try:
                fps = json.loads(st[-1]).get('fps')
            except ValueError:
                pass
        trouble = [k for k in ('drops', 'silences', 'reconnects', 'rejoins') if mt.get(k)]
        if not r.get('inLevel'):
            trouble.append('not in the level')
        pk = mt.get('pktDown') or 0
        o8, o32, o64 = resp.get('over8', 0), resp.get('over32', 0), resp.get('over64', 0)
        groups[key].append({
            'run': run, 'p': p, 'bed': bed_of(d, p), 'rtt': (mt.get('rtt') or {}).get('median'),
            'mean': resp.get('mean'), 'p95': resp.get('p95'), 'p99': resp.get('p99'),
            'nudge': (o8 - o32) / mins, 'jump': (o32 - o64) / mins,
            'nudgeK': (o8 - o32) * 1000 / pk if pk else None, 'jumpK': (o32 - o64) * 1000 / pk if pk else None,
            'pktS': pk / (mins * 60 + 35), 'clamps': net.get('clamps', 0) / mins, 'fps': fps,
            'lowSec': (mt.get('interp') or {}).get('lowSec'), 'trouble': trouble})

print('| Profile | Settings | Players | Round trip | Response mean / p95 / p99 | Nudges /min (per 1000 updates) | Jump backs /min (per 1000 updates) | Clamps /min | Interp at 0.05 (s) | Frame rate | Test bed players: response mean, clamps /min | Trouble |')
print('|---|---|---|---|---|---|---|---|---|---|---|---|')
for prof, _ in order:
    for arm in ('old', 'new'):
        R = [x for x in groups.get((prof, arm), []) if not x.get('missing')]
        miss = len(groups.get((prof, arm), [])) - len(R)
        if not R and not miss:
            continue
        g = lambda k: mean([x.get(k) for x in R])
        beds = [x for x in R if x.get('bed')]
        trouble = ['%s %s: %s' % (x['run'][4:], x['p'], ', '.join(x['trouble'])) for x in R if x['trouble']]
        if miss:
            trouble.append('%d without a result' % miss)
        print('| %s | %s | %d | %.0f | %.1f / %.0f / %.0f | %.0f (%.0f) | %.1f (%.1f) | %.0f | %.0f | %.0f | %s | %s |' % (
            prof, arm, len(R), g('rtt'), g('mean'), g('p95'), g('p99'), g('nudge'), g('nudgeK'), g('jump'), g('jumpK'),
            g('clamps'), g('lowSec'), g('fps'),
            '; '.join('%.1f, %.0f' % (x['mean'], x['clamps']) for x in beds) or '-', '; '.join(trouble) or 'none'))
