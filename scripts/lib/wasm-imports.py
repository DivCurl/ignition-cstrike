# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries; see LICENSE and LICENSE-EXCEPTION.
"""List what Emscripten side modules import from the main module, for its export list.

Usage: python -I wasm-imports.py [--exports MAIN.wasm] side.wasm [...]
Without --exports: one line per import (module, name, kind). With --exports: the sorted, unique
names the main module has to export, one per line with Emscripten's leading underscore, ready for
-sEXPORTED_FUNCTIONS=@file. Those are the functions and data each side module imports (from "env",
or by address through GOT.mem / GOT.func), less what that module defines itself, kept only where
MAIN.wasm (built with MAIN_MODULE=1, which exports everything) has the name. Another side module's
definitions don't count: the engine opens each library privately (no RTLD_GLOBAL).
"""
import sys

KINDS = {0: "func", 1: "table", 2: "memory", 3: "global", 4: "tag"}


def leb(b, i):
    r = s = 0
    while True:
        x = b[i]
        i += 1
        r |= (x & 0x7F) << s
        s += 7
        if x < 0x80:
            return r, i


def name(b, i):
    n, i = leb(b, i)
    return b[i:i + n].decode("utf-8"), i + n


def exported(path):
    b = open(path, "rb").read()
    i = 8
    while i < len(b):
        sid = b[i]
        size, i = leb(b, i + 1)
        end = i + size
        if sid == 7:
            count, i = leb(b, i)
            for _ in range(count):
                nm, i = name(b, i)
                i += 1                                   # kind
                _, i = leb(b, i)                         # index
                yield nm
            return
        i = end


def imports(path):
    b = open(path, "rb").read()
    if b[:4] != b"\0asm":
        raise SystemExit(f"{path}: not a WebAssembly module")
    i = 8
    while i < len(b):
        sid = b[i]
        size, i = leb(b, i + 1)
        end = i + size
        if sid == 2:
            count, i = leb(b, i)
            for _ in range(count):
                mod, i = name(b, i)
                nm, i = name(b, i)
                kind = b[i]
                i += 1
                if kind == 0:
                    _, i = leb(b, i)                     # type index
                elif kind == 1:
                    i += 1                               # reftype
                    flags, i = leb(b, i)
                    _, i = leb(b, i)
                    if flags & 1:
                        _, i = leb(b, i)
                elif kind == 2:
                    flags, i = leb(b, i)
                    _, i = leb(b, i)
                    if flags & 1:
                        _, i = leb(b, i)
                elif kind == 3:
                    i += 2                               # valtype, mutability
                elif kind == 4:
                    i += 1
                    _, i = leb(b, i)
                yield mod, nm, KINDS.get(kind, str(kind))
            return
        i = end


args = sys.argv[1:]
exports = args and args[0] == "--exports"
main = None
if exports:
    main, args = set(exported(args[1])), args[2:]
# Provided by the dynamic linker itself, not exports of the main module
LINKER = {"memory", "__indirect_function_table", "__memory_base", "__table_base", "__stack_pointer"}
want = set()
for path in args:
    own = set(exported(path)) if exports else set()
    for mod, nm, kind in imports(path):
        if not exports:
            print(f"{path}\t{mod}\t{nm}\t{kind}")
        elif mod in ("env", "GOT.mem", "GOT.func") and nm not in LINKER and nm not in own:
            want.add(nm)
if exports:
    missing = sorted(want - main)
    if missing:
        print(f"note: {len(missing)} imported names the main module doesn't define: "
              + ", ".join(missing[:20]), file=sys.stderr)
    for nm in sorted(want & main):
        print("_" + nm)
