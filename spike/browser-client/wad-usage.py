# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later; see LICENSE.
"""How much of each texture WAD the maps use: for every map in DATA/cstrike/maps, the textures its
BSP takes from WADs (miptex entries without pixel data) and which WAD of its worldspawn `wad` list
holds each one (the last listed WAD holding it, as the engine searches the list in reverse; a game
folder's own copy before valve's). Prints per map: the WAD bytes a map's packs carry now (whole
WADs) and the bytes of the textures it uses; then per WAD: its size, and the union the maps use.

Usage: python -I wad-usage.py <data dir> [--json OUT]
"""
import json, os, struct, sys, zlib

args = sys.argv[1:]
out_json = None
if "--json" in args:
    i = args.index("--json")
    out_json = args[i + 1]
    del args[i:i + 2]
data = args[0]


def wad_dir(path):
    """{lower-case name: (offset, disk size)} of a WAD3's lumps."""
    with open(path, "rb") as f:
        head = f.read(12)
        magic, n, ofs = struct.unpack("<4sii", head)
        if magic not in (b"WAD3", b"WAD2"):
            return {}
        f.seek(ofs)
        info = f.read(32 * n)
    lumps = {}
    for k in range(n):
        filepos, disksize, size, typ, comp = struct.unpack_from("<iiibb", info, 32 * k)
        name = info[32 * k + 16:32 * k + 32].split(b"\0")[0].decode("latin-1").lower()
        lumps[name] = (filepos, disksize)
    return lumps


def bsp_info(path):
    with open(path, "rb") as f:
        b = f.read()
    version = struct.unpack_from("<i", b, 0)[0]
    lumps = [struct.unpack_from("<ii", b, 4 + 8 * k) for k in range(15)]
    # BSP30: lump 0 entities, lump 2 textures (Blue Shift swaps 0 and 1; not in Counter-Strike)
    eo, el = lumps[0]
    ents = b[eo:eo + el].decode("latin-1", "replace")
    first = ents[:ents.find("}")]
    wads = []
    for line in first.splitlines():
        line = line.strip()
        if line.startswith('"wad"'):
            v = line.split('"')[3]
            for w in v.split(";"):
                w = w.strip().replace("\\", "/")
                if w:
                    wads.append(os.path.basename(w).lower())
    to, tl = lumps[2]
    n = struct.unpack_from("<i", b, to)[0]
    offs = struct.unpack_from("<%di" % n, b, to + 4)
    external, internal = [], 0
    for o in offs:
        if o < 0:
            continue
        name = b[to + o:to + o + 16].split(b"\0")[0].decode("latin-1").lower()
        mip0 = struct.unpack_from("<I", b, to + o + 24)[0]
        if mip0 == 0:
            external.append(name)
        else:
            internal += 1
    return version, wads, external, internal


def find_wad(name):
    for game in ("cstrike", "valve"):
        p = os.path.join(data, game, name)
        if os.path.isfile(p):
            return game + "/" + name, p
    return None, None


dirs = {}
maps_dir = os.path.join(data, "cstrike", "maps")
report = {"maps": {}, "wads": {}}
union = {}   # wad rel -> set of lumps used
print(f"{'map':14} {'ext':>4} {'int':>4}  wads (whole, MB) -> used (MB)  missing")
for fn in sorted(os.listdir(maps_dir)):
    if not fn.endswith(".bsp"):
        continue
    m = fn[:-4]
    version, wads, external, internal = bsp_info(os.path.join(maps_dir, fn))
    found, used, missing = {}, {}, []
    for t in external:
        hit = None
        for w in reversed(wads):
            rel, p = find_wad(w)
            if not p:
                continue
            if rel not in dirs:
                dirs[rel] = (wad_dir(p), os.path.getsize(p))
            if t in dirs[rel][0]:
                hit = rel
                break
        if hit is None:
            missing.append(t)
            continue
        used.setdefault(hit, set()).add(t)
    whole = sum(dirs[w][1] for w in used)
    part = sum(dirs[w][0][t][1] for w, ts in used.items() for t in ts)
    for w, ts in used.items():
        union.setdefault(w, set()).update(ts)
    report["maps"][m] = {"wads": {w: sorted(ts) for w, ts in used.items()}, "whole": whole, "used": part,
                         "missing": missing}
    print(f"{m:14} {len(external):4} {internal:4}  {' '.join(w.split('/')[1] for w in used) or '-'} "
          f"({whole / 1e6:.1f}) -> {part / 1e6:.2f}  {' '.join(missing)}")
print()
print(f"{'wad':24} {'textures':>8} {'MB':>7} {'used by maps':>12} {'MB used':>8}")
for w, (lumps, size) in sorted(dirs.items()):
    u = union.get(w, set())
    ub = sum(lumps[t][1] for t in u)
    report["wads"][w] = {"textures": len(lumps), "size": size, "used": len(u), "usedBytes": ub}
    print(f"{w:24} {len(lumps):8} {size / 1e6:7.2f} {len(u):12} {ub / 1e6:8.2f}")
if out_json:
    json.dump(report, open(out_json, "w"), indent=1)
