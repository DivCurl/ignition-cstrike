# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later; see LICENSE.
#
# Lists a Half-Life map's entities (the BSP's entity lump), for finding camera spots for the
# showcase: python spike/tools/bsp-entities.py MAP.bsp [CLASS-REGEX]
# Prints each entity's classname, origin and angles (and targetname, model), one a line.
import re
import struct
import sys


def entities(path):
    with open(path, "rb") as f:
        data = f.read()
    version, offset, length = struct.unpack_from("<iii", data, 0)
    if version != 30:
        sys.exit("not a Half-Life BSP (version %d)" % version)
    text = data[offset:offset + length].decode("latin-1")
    for block in re.findall(r"\{([^{}]*)\}", text):
        yield dict(re.findall(r'"([^"]*)"\s*"([^"]*)"', block))


def main():
    if len(sys.argv) < 2:
        sys.exit("usage: bsp-entities.py MAP.bsp [CLASS-REGEX]")
    pattern = re.compile(sys.argv[2] if len(sys.argv) > 2 else ".")
    for e in entities(sys.argv[1]):
        c = e.get("classname", "?")
        if not pattern.search(c):
            continue
        extra = " ".join("%s=%s" % (k, e[k]) for k in ("targetname", "model", "message", "m_iszEntity", "m_iszPlay") if k in e)
        print("%-24s origin=(%s) angles=(%s) %s" % (c, e.get("origin", ""), e.get("angles", e.get("angle", "")), extra))


main()
