# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later; see LICENSE.
"""M0 test data: the imported game data (scripts/import-game-data) as one uncompressed zip the
test page unpacks into the engine's virtual file system. Not the real data packs (M2): only the
maps the tests need, and cs16-client's extras.pk3 (the bots' profiles, the menu's images).

Usage: python -I make-test-data.py [--navs DIR] <data dir> <extras.pk3> <out.zip> [map ...]
<data dir> holds cstrike/ and valve/ (default assets/cstrike-data). Default map: de_dust2.
--navs DIR: the bots' navigation files (NAME.nav) generated in earlier runs, added as
cstrike/maps/NAME.nav for the maps in the list (the bots spend a while making one otherwise).
Left out: every other map (with its overview and bot navigation file) and valve/media
(Half-Life's music).
"""
import os, sys, zipfile

args = sys.argv[1:]
navs = None
if args[:1] == ["--navs"]:
    navs, args = args[1], args[2:]
data, extras, out = args[0], args[1], args[2]
maps = {m.lower() for m in args[3:]} or {"de_dust2"}
SKIP_DIRS = {("valve", "media")}


def wanted(game, rel):
    parts = rel.split("/")
    if (game, parts[0]) in SKIP_DIRS:
        return False
    # a map's own files: maps/NAME.bsp, .txt, .nav, .res; overviews/NAME.bmp, .txt
    if parts[0] in ("maps", "overviews") and len(parts) == 2:
        name = os.path.splitext(parts[1])[0]
        if name.endswith("_detail"):
            name = name[:-len("_detail")]
        if os.path.splitext(parts[1])[1] in (".bsp", ".txt", ".nav", ".res", ".bmp", ".tga"):
            return name in maps
    if parts[0] == "maps" and len(parts) == 3 and parts[1] == "graphs":
        return os.path.splitext(parts[2])[0] in maps
    return True


n = size = 0
os.makedirs(os.path.dirname(os.path.abspath(out)), exist_ok=True)
with zipfile.ZipFile(out, "w", zipfile.ZIP_STORED, allowZip64=False) as z:
    for game in ("valve", "cstrike"):
        root = os.path.join(data, game)
        for dp, ds, fs in os.walk(root):
            ds.sort()
            for f in sorted(fs):
                p = os.path.join(dp, f)
                rel = os.path.relpath(p, root).replace(os.sep, "/")
                if wanted(game, rel):
                    z.write(p, game + "/" + rel)
                    n += 1
                    size += os.path.getsize(p)
    z.write(extras, "cstrike/extras.pk3")
    n += 1
    size += os.path.getsize(extras)
    for m in sorted(maps):
        nav = os.path.join(navs, m + ".nav") if navs else ""
        if nav and os.path.isfile(nav) and not os.path.isfile(os.path.join(data, "cstrike", "maps", m + ".nav")):
            z.write(nav, "cstrike/maps/" + m + ".nav")
            n += 1
            size += os.path.getsize(nav)
print(f"{out}: {n} files, {size / 1e6:.1f} MB, maps {', '.join(sorted(maps))}")
