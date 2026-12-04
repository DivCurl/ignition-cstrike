# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries; see LICENSE and LICENSE-EXCEPTION.
#
# Checks that gateway.jar's browser client (client/ inside the jar) is exactly the client build
# (client/build/web), and its multiplayer server (server/ inside the jar) exactly the server build
# (server/build/*.so): the same files, byte for byte. A jar built without "clean" can keep a file
# a build no longer makes; a jar built before the last build has old files; a jar built before
# the server was (scripts/build-server.sh) has no server, and its first match would fail.
#
# With GAME_CODE_DIR (build/gamecode, scripts/lib/game-code.py), also that the jar's list of the game
# code (gamecode.properties) is that folder's, file for file: the module only uses game code that
# matches it. The game code itself must not be in the jar.
#
#   python -I check-jar-client.py GATEWAY_JAR CLIENT_WEB_DIR [SERVER_BUILD_DIR [GAME_CODE_DIR]]
import hashlib
import os
import sys
import zipfile

jar, web = sys.argv[1], sys.argv[2]
server = sys.argv[3] if len(sys.argv) > 3 else None
gamecode = sys.argv[4] if len(sys.argv) > 4 else None


def compare(prefix, built, what, problems):
    with zipfile.ZipFile(jar) as z:
        inside = {n[len(prefix):]: z.read(n) for n in z.namelist() if n.startswith(prefix) and not n.endswith("/")}
    for name in sorted(set(inside) - set(built)):
        problems.append("in the jar, not in the " + what + ": " + name)
    for name in sorted(set(built) - set(inside)):
        problems.append("in the " + what + ", not in the jar: " + name)
    for name in sorted(set(inside) & set(built)):
        if inside[name] != built[name]:
            problems.append("differs from the " + what + ": " + name)


def files(d, suffix=""):
    out = {}
    for name in os.listdir(d) if os.path.isdir(d) else []:
        p = os.path.join(d, name)
        if os.path.isfile(p) and name.endswith(suffix):
            out[name] = open(p, "rb").read()
    return out


problems = []
built = files(web)
compare("client/", built, "client build", problems)
if server is not None:
    modules = files(server, ".so")
    if not modules:
        problems.append("no multiplayer server build in " + server + " (run scripts/build-server.sh)")
    else:
        compare("server/", modules, "server build", problems)
if gamecode is not None:
    with zipfile.ZipFile(jar) as z:
        names = set(z.namelist())
        listed = z.read("gamecode.properties").decode("utf-8") if "gamecode.properties" in names else None
    if listed is None:
        problems.append("no gamecode.properties in the jar (scripts/lib/game-code.py, after both builds)")
    else:
        want = {}
        for line in listed.splitlines():
            if line and not line.startswith("#"):
                k, v = line.split("=", 1)
                if k == "source":   # the hash of the source the game code came from
                    own = os.path.join(gamecode, "gamecode.properties")
                    if not os.path.isfile(own) or open(own, encoding="utf-8").read() != listed:
                        problems.append("build/gamecode/gamecode.properties isn't the jar's list (scripts/lib/game-code.py)")
                    continue
                want[k] = v.split()
        for name, (size, sha) in sorted(want.items()):
            p = os.path.join(gamecode, name)
            if not os.path.isfile(p):
                problems.append("game code in the jar's list, not in " + gamecode + ": " + name)
                continue
            b = open(p, "rb").read()
            if len(b) != int(size) or hashlib.sha256(b).hexdigest() != sha:
                problems.append("the game code differs from the jar's list: " + name)
            if "client/" + name in names or "server/" + name in names:
                problems.append("game code inside the jar (the module mustn't carry it): " + name)
        if not want:
            problems.append("the jar's gamecode.properties lists no files")
if problems:
    print("gateway.jar doesn't match the builds:")
    for p in problems:
        print("  " + p)
    print("Rebuild the jar: cd ignition-module && mvn -o clean package")
    sys.exit(1)
print("gateway.jar's browser client matches the client build (%d files)" % len(built)
      + ("" if server is None else ", its server the server build (%d modules)" % len(modules))
      + ("" if gamecode is None else ", its game code list build/gamecode"))
