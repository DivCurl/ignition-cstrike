# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later; see LICENSE.
"""What a browser with an empty cache downloads from a gateway before each map starts: the client
(the engine and the modules the play page fetches, from client/build.json) plus the start packs and
the map's own (the gateway's packs/index.json), every file fetched once as a browser would
(Accept-Encoding: gzip), counting the bytes on the wire.

Usage: python -I pack-download.py http://127.0.0.1:18092/system/cstrike [--json OUT]
"""
import json, sys, urllib.request

args = sys.argv[1:]
out_json = None
if "--json" in args:
    i = args.index("--json")
    out_json = args[i + 1]
    del args[i:i + 2]
base = args[0].rstrip("/") + "/"


def get(url):
    req = urllib.request.Request(url, headers={"Accept-Encoding": "gzip, deflate, br"})
    with urllib.request.urlopen(req) as r:
        return r.geturl(), r.read()


wire = {}


def fetch(url):
    if url not in wire:
        wire[url] = len(get(url)[1])
    return wire[url]


ix_url, ix = get(base + "packs/index.json")
index = json.loads(ix)
packs_base = ix_url.rsplit("/", 1)[0] + "/"
build = json.loads(get(base + "client/build.json")[1])
# The play page's files: the engine, its JavaScript, and the side modules it loads (not the
# server's game code, which the play page never fetches)
client_files = ["play.js", "xash.js", "xash.wasm", "filesystem_stdio.wasm", "libref_gles3compat.wasm",
                "client_emscripten_wasm32.wasm", "menu_emscripten_wasm32.wasm"]
client = sum(fetch(base + "client/" + f) for f in client_files)
info = {p["name"]: p for p in index["packs"]}


def pack_wire(name):
    return sum(fetch(packs_base + f"{name}.{game}.pk3") for game in info[name].get("parts", {}))


result = {"client": client, "packs": {}, "maps": {}}
for name in info:
    if name not in index.get("idle", []):
        result["packs"][name] = pack_wire(name)
print(f"client {client / 1e6:.1f} MB (wire)")
print(f"{'map':14} {'packs MB':>9} {'+client':>8}  packs")
for m in sorted(index["maps"]):
    need = index["needs"].get(m) or [n for n in info if n not in index.get("idle", [])]
    need = list(dict.fromkeys(index["start"] + need))
    b = sum(result["packs"][n] for n in need)
    result["maps"][m] = {"packs": need, "bytes": b}
    print(f"{m:14} {b / 1e6:9.1f} {(b + client) / 1e6:8.1f}  {' '.join(need)}")
vals = sorted(v["bytes"] for v in result["maps"].values())
med = vals[len(vals) // 2]
print(f"median {med / 1e6:.1f} MB, min {vals[0] / 1e6:.1f}, max {vals[-1] / 1e6:.1f} (packs only); "
      f"all packs but idle {sum(result['packs'].values()) / 1e6:.1f} MB")
if out_json:
    json.dump(result, open(out_json, "w"), indent=1)
