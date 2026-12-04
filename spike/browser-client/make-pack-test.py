# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later; see LICENSE.
"""Test packs: every pack of a plan (runs/packs.json and needs.json from plan-packs.py) as the
browser would get it, for the test page's packs mode (loader.js ?packs=1). Not the gateway's packs
(its PackBuilder makes those from the manifest): the same split, built here from the imported data.

Usage: python -I make-pack-test.py <data dir> <runs dir> <extras.pk3> <out dir> [--navs DIR]
Output in OUT: NAME.cstrike.pk3 and NAME.valve.pk3 (a pack's files under each game folder; paths
inside relative to it; texture WADs stored, everything else deflated), loose.zip (stored: the files
the engine reads from the folders themselves before it mounts archives: liblist.gam), extras.pk3
(cs16-client's), and index.json {start, late, packs: [{name, parts: {game: bytes}}], maps, needs}.
"""
import json, os, sys, zipfile

args = sys.argv[1:]
navs = None
if "--navs" in args:
    i = args.index("--navs")
    navs = args[i + 1]
    del args[i:i + 2]
data, runs, extras, out = args
navs = navs or os.path.join(os.path.dirname(os.path.abspath(data)), "cstrike-navs")
plan = json.load(open(os.path.join(runs, "packs.json")))
needs = json.load(open(os.path.join(runs, "needs.json")))["map"]
os.makedirs(out, exist_ok=True)


def source(f):
    p = os.path.join(data, f)
    if not os.path.exists(p) and f.startswith("cstrike/maps/") and f.endswith(".nav"):
        p = os.path.join(navs, os.path.basename(f))
    return p


index = {"start": ["core"], "late": ["rest"], "packs": [], "maps": {}, "needs": needs}
for name, files in plan.items():
    parts = {}
    for game in ("cstrike", "valve"):
        mine = [f for f in files if f.startswith(game + "/")]
        if not mine:
            continue
        pk3 = os.path.join(out, f"{name}.{game}.pk3")
        with zipfile.ZipFile(pk3, "w", zipfile.ZIP_DEFLATED, compresslevel=6) as z:
            for f in mine:
                method = zipfile.ZIP_STORED if f.lower().endswith(".wad") else zipfile.ZIP_DEFLATED
                z.write(source(f), f[len(game) + 1:], compress_type=method)
        parts[game] = os.path.getsize(pk3)
    index["packs"].append({"name": name, "parts": parts})
    for f in files:
        if f.startswith("cstrike/maps/") and f.endswith(".bsp") and f.count("/") == 2:
            index["maps"][f[13:-4].lower()] = name
with zipfile.ZipFile(os.path.join(out, "loose.zip"), "w", zipfile.ZIP_STORED) as z:
    for game in ("cstrike", "valve"):
        for n in ("liblist.gam", "gameinfo.txt"):
            if os.path.exists(os.path.join(data, game, n)):
                z.write(os.path.join(data, game, n), f"{game}/{n}")
with open(extras, "rb") as s, open(os.path.join(out, "extras.pk3"), "wb") as d:
    d.write(s.read())
json.dump(index, open(os.path.join(out, "index.json"), "w"), indent=0)
total = sum(sum(p["parts"].values()) for p in index["packs"])
print(f"{out}: {len(index['packs'])} packs, {total / 1e6:.1f} MB, {len(index['maps'])} maps")
