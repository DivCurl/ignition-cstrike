# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later; see LICENSE.
"""Plan the browser's data packs from the files the engine opened (analyze-maps.sh) and report sizes.

Usage: python -I plan-packs.py <data dir> <runs dir> [--navs DIR] [--chain]
  <data dir> holds cstrike/ and valve/ (assets/cstrike-data); <runs dir> holds maps/core/opened.json
  and maps/MAP/opened-load.json, opened-play.json; --navs DIR (default assets/cstrike-navs, next to
  the data) the bots' navigation files, MAP.nav, packed as cstrike/maps/MAP.nav.

Paths keep their game folder (cstrike/... or valve/...): a pack is mounted as one archive per game
folder, so the engine finds Counter-Strike's files before Half-Life's as it does on disk.

Packs, in download order:
  core      files opened from start to the menu, files used by at least half of the maps, the HUD
            and menu images chosen by screen size, and the engine's small WADs (decals, fonts, gfx)
  shared    files two or more maps use that core doesn't have (4.9 MB deflated)
  MAP       one per map, most played first: what only that map uses (load and 45 s of bots
            playing), its navigation file, its overview, and the texture WADs only it uses
            (--chain instead drops the shared pack: a file goes to the first map that uses it, and
            later maps wait for those maps' packs; a worse median and maximum, measured)
  wad_NAME  a texture WAD more than one map uses
  rest      files no map opened, fetched during play (anything the analysis missed is there)
  music     Half-Life's soundtrack (valve/media): Counter-Strike never plays it, so nothing fetches it
  backgrounds  Half-Life's menu backgrounds (valve/resource/background): the menu takes
            Counter-Strike's own (cstrike/resource/background, found first), and Half-Life's
            widescreen set is only for a game whose gameinfo asks for it (hd_background), which
            Counter-Strike's doesn't; nothing fetches them
The engine opens every WAD at start, so a map's WADs come from its map file instead: the WADs its
worldspawn names that hold a texture the map doesn't embed (the renderer looks only in those).
Sizes: raw and deflated (zlib level 6, as in a .pk3).
Writes runs/packs.json (the packs' files) and runs/needs.json (the packs each map needs to start).
"""
import json, os, re, struct, sys, zlib

args = sys.argv[1:]
navs_dir = None
if "--navs" in args:
    i = args.index("--navs")
    navs_dir = args[i + 1]
    del args[i:i + 2]
SHARED = "--chain" not in args   # --chain: no shared pack; a map waits for the earlier maps' packs
if not SHARED:
    args.remove("--chain")
DATA, RUNS = args[0], args[1]
navs_dir = navs_dir or os.path.join(os.path.dirname(os.path.abspath(DATA)), "cstrike-navs")
GAMES = ("cstrike", "valve")
SKIP_EXT = {".dll", ".so", ".dylib", ".exe", ".avi", ".icns", ".bak"}
# The install owner's own settings and files the game writes: never packed
PERSONAL = re.compile(r"^(cstrike|valve)/(config\.cfg|userconfig\.cfg|server\.cfg|listenserver\.cfg|banned\.cfg|"
                      r"listip\.cfg|custom\.hpk|tempdecal\.wad|(save|logs|downloads|dlls|cl_dlls)/)", re.I)
# Most played first: a file two maps share goes into the earlier one's pack
ORDER = ["de_dust2", "de_inferno", "de_nuke", "de_train", "de_aztec", "de_dust", "cs_italy", "cs_office",
         "de_cbble", "cs_assault", "de_prodigy", "cs_militia", "de_vertigo", "de_survivor", "cs_estate",
         "cs_havana", "cs_siege", "cs_747", "cs_backalley", "de_chateau", "de_airstrip", "de_piranesi",
         "de_storm", "de_torn", "as_oilrig"]

all_files = {}
for game in GAMES:
    root = os.path.join(DATA, game)
    for dp, _, fs in os.walk(root):
        for f in fs:
            p = os.path.join(dp, f)
            rel = game + "/" + os.path.relpath(p, root).replace(os.sep, "/")
            if os.path.splitext(f)[1].lower() not in SKIP_EXT and not PERSONAL.match(rel):
                all_files[rel] = p
maps_dir = os.path.join(DATA, "cstrike", "maps")
maps = sorted(f[:-4].lower() for f in os.listdir(maps_dir) if f.lower().endswith(".bsp"))
navs = {}
for m in maps:
    p = os.path.join(navs_dir, m + ".nav")
    if os.path.isfile(p) and f"cstrike/maps/{m}.nav" not in all_files:
        all_files[f"cstrike/maps/{m}.nav"] = p
        navs[m] = f"cstrike/maps/{m}.nav"
lower = {k.lower(): k for k in all_files}
order = [m for m in ORDER if m in maps] + [m for m in maps if m not in ORDER]


def norm(paths):
    return {lower[p.lower()] for p in paths if p.lower() in lower}


def is_wad(f):
    return f.lower().endswith(".wad") and f.count("/") == 1


ENGINE_WADS = {f for f in all_files if is_wad(f) and os.path.basename(f).lower()
               in ("decals.wad", "fonts.wad", "gfx.wad", "cached.wad", "spraypaint.wad")}
TEXTURE_WADS = {f for f in all_files if is_wad(f)} - ENGINE_WADS
wad_names = {}


def wad_textures(wad):
    """Texture names in a WAD3 file's directory (lower case)."""
    if wad not in wad_names:
        d = open(all_files[wad], "rb").read()
        n, at = struct.unpack_from("<ii", d, 4)
        wad_names[wad] = {d[at + 32 * i + 16:at + 32 * i + 32].split(b"\0")[0].decode("latin-1").lower()
                          for i in range(n)}
    return wad_names[wad]


def map_wads(m):
    """The WADs the map's worldspawn names that hold textures the map doesn't embed."""
    d = open(os.path.join(maps_dir, m + ".bsp"), "rb").read()
    off, ln = struct.unpack_from("<ii", d, 4)       # lump 0: entities
    key = re.search(r'"wad"\s*"([^"]*)"', d[off:off + ln].decode("latin-1"))
    named = {os.path.basename(w.replace("\\", "/")).lower() for w in (key.group(1).split(";") if key else []) if w}
    off, _ = struct.unpack_from("<ii", d, 4 + 8 * 2)   # lump 2: textures
    count = struct.unpack_from("<i", d, off)[0]
    external = set()
    for k in range(count):
        mo = struct.unpack_from("<i", d, off + 4 + 4 * k)[0]
        if mo < 0:
            continue
        name = d[off + mo:off + mo + 16].split(b"\0")[0].decode("latin-1").lower()
        if struct.unpack_from("<I", d, off + mo + 24)[0] == 0:   # no pixel data in the map
            external.add(name)
    # cstrike's copy of a WAD hides valve's of the same name, as the engine's search path does
    found, out = set(), set()
    for w in sorted(TEXTURE_WADS, key=lambda w: (not w.startswith("cstrike/"), w)):
        base = os.path.basename(w).lower()
        if base in named and base not in found and external & wad_textures(w):
            out.add(w)
            found.add(base)
    return out, external - set().union(*(wad_textures(w) for w in out)) if out else external


core_open = norm(json.load(open(os.path.join(RUNS, "maps", "core", "opened.json"))))
needs, missing_tex = {}, {}
for m in order:
    files = set()
    for kind in ("opened-load.json", "opened-play.json"):
        p = os.path.join(RUNS, "maps", m, kind)
        if os.path.exists(p):
            files |= norm(json.load(open(p)))
    if not files:
        continue
    wads, unfound = map_wads(m)
    if unfound:
        missing_tex[m] = sorted(unfound)
    files = {f for f in files if not is_wad(f)} | wads | {f"cstrike/maps/{m}.bsp"}
    if m in navs:
        files.add(navs[m])
    # the map's own small files (team menu text, overview for the radar) whether opened or not
    files |= {f for f in all_files if re.match(rf"^cstrike/(maps|overviews)/{re.escape(m)}(_detail)?\.(txt|res|bmp|tga)$", f, re.I)}
    needs[m] = files
missing = [m for m in order if m not in needs]

count = {}
for m in needs:
    for f in needs[m]:
        count[f] = count.get(f, 0) + 1
common = {f for f, n in count.items() if n >= len(needs) / 2 and not f.startswith("cstrike/maps/")
          and not f.startswith("cstrike/overviews/") and not is_wad(f)}
# Files chosen by screen size (menu backgrounds, VGUI images, the HUD's sprite sets): the analysis
# ran at one size, so the others go into core too
by_size = re.compile(r"^(cstrike|valve)/(resource/background/|gfx/vgui/|sprites/(320|640)hud|sprites/\d+_)", re.I)
# The radio messages every round has (loaded when first heard, so a short analysis misses some): 1.6 MB
by_size = re.compile(by_size.pattern + r"|^cstrike/sound/radio/", re.I)
core = ({f for f in core_open if not is_wad(f)} | common | ENGINE_WADS
        | {f for f in all_files if (by_size.match(f) and not f.lower().startswith("valve/resource/background/"))
           or f.lower() in ("valve/default.cfg", "cstrike/default.cfg")})
# Never fetched: Half-Life's soundtrack and its menu backgrounds (4.1 MB deflated, see above)
music = {f for f in all_files if f.lower().startswith("valve/media/")} - core
backgrounds = {f for f in all_files if f.lower().startswith("valve/resource/background/")} - core
idle_files = music | backgrounds

# texture WADs more than one map uses get packs of their own; a map's only-its-own WAD rides with it
wad_users = {}
for m in needs:
    for f in needs[m]:
        if f in TEXTURE_WADS:
            wad_users.setdefault(f, []).append(m)
shared_wads = sorted(w for w, us in wad_users.items() if len(us) > 1)

csize = {}


def sizes(files):
    raw = comp = 0
    for f in files:
        if f not in csize:
            d = open(all_files[f], "rb").read()
            csize[f] = (len(d), len(zlib.compress(d, 6)))
        raw += csize[f][0]
        comp += csize[f][1]
    return raw, comp


def wad_pack(w):
    return "wad_" + os.path.splitext(os.path.basename(w))[0].lower()


packs = [("core", set(core))]
have = set(core) | set(shared_wads)
if SHARED:
    # files two or more maps use (and core doesn't have) in one pack every map waits for
    shared = {f for f, n in count.items() if n >= 2 and f not in have and f not in idle_files}
    packs.append(("shared", shared))
    have |= shared
for m in order:
    if m not in needs:
        continue
    new = needs[m] - have - idle_files
    have |= new
    packs.append((m, new))
for w in shared_wads:
    packs.append((wad_pack(w), {w}))
packs.append(("rest", set(all_files) - have - idle_files))
packs.append(("music", music))
packs.append(("backgrounds", backgrounds))
pack_of = {f: name for name, files in packs for f in files}

MB = 1e6
print(f"maps analyzed: {len(needs)} of {len(order)}; missing: {missing}; navs: {len(navs)}")
print(f"core: {len(core_open)} files opened to the menu, {len(common - core_open)} more used by half the maps")
if missing_tex:
    print(f"textures in no WAD the map names: {dict((m, len(t)) for m, t in missing_tex.items())}")
print(f"{'pack':16} {'files':>6} {'raw MB':>8} {'deflated MB':>12}")
rows, tot = [], [0, 0, 0]
for name, files in packs:
    r, c = sizes(files)
    rows.append((name, len(files), r, c))
    tot[0] += len(files); tot[1] += r; tot[2] += c
for name, n, r, c in rows:
    print(f"{name:16} {n:6} {r / MB:8.1f} {c / MB:12.1f}")
print(f"{'(all ' + str(len(rows)) + ' packs)':16} {tot[0]:6} {tot[1] / MB:8.1f} {tot[2] / MB:12.1f}")
json.dump({name: sorted(files) for name, files in packs}, open(os.path.join(RUNS, "packs.json"), "w"), indent=0)

# Packs each map needs before it starts (the data gate, and patch 22's hold for a client joining a
# server): core and the packs holding the files it opened. rest, music and backgrounds are never waited for.
size_of = {name: c for name, _, _, c in rows}
LAZY = {"rest", "music", "backgrounds"}
map_needs = {}
for m in needs:
    want = {pack_of[f] for f in needs[m] if f in pack_of} - LAZY
    map_needs[m] = [name for name, _ in packs if name in want or name in ("core", "shared")]
s = sorted((sum(size_of[p] for p in map_needs[m]), m) for m in needs)
print(f"a map's packs to start: median {s[len(s) // 2][0] / MB:.1f} MB, min {s[0][0] / MB:.1f} MB ({s[0][1]}), "
      f"max {s[-1][0] / MB:.1f} MB ({s[-1][1]}), de_dust2 {sum(size_of[p] for p in map_needs.get('de_dust2', [])) / MB:.1f} MB")
for m in order:
    if m in map_needs:
        extra = [p for p in map_needs[m] if p not in ("core", m)]
        print(f"  {m:14} {sum(size_of[p] for p in map_needs[m]) / MB:6.1f} MB  {' '.join(extra)}")
json.dump({"map": map_needs}, open(os.path.join(RUNS, "needs.json"), "w"), indent=0)
