# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries; see LICENSE and LICENSE-EXCEPTION.
"""Check that a set of WebAssembly shared modules (wasm-ld -shared) links: every function or data
symbol a module imports ("env", "GOT.mem", "GOT.func") is exported by one of the modules, and every
other import is one the host provides (WASI, and the gateway's "ignition" functions).

The gateway's linker (server/java) resolves symbols the same way, at run time; this finds a missing
one at build time instead.

Usage: python -I wasm-link-check.py MODULE.so [...]
Exit status 1, and a list per module, when something is missing.
"""
import importlib.util
import os
import sys

sys.dont_write_bytecode = True   # importing wasm-imports.py: no __pycache__ beside the scripts
spec = importlib.util.spec_from_file_location("wasm_imports", os.path.join(os.path.dirname(__file__), "wasm-imports.py"))
# wasm-imports.py runs its command line on import; give it none
argv, sys.argv = sys.argv, [sys.argv[0]]
wi = importlib.util.module_from_spec(spec)
spec.loader.exec_module(wi)
sys.argv = argv

# Provided by the linker itself: the shared memory, table and stack pointer, each module's bases,
# and what libc asks of the program (heap and stack bounds; no main: the host calls in directly)
LINKER = {"memory", "__indirect_function_table", "__memory_base", "__table_base", "__stack_pointer",
          "__heap_base", "__heap_end", "__stack_low", "__stack_high", "__main_argc_argv",
          "__cxa_thread_atexit_impl"}   # weak: thread_local destructors (one thread here)
HOST_MODULES = {"wasi_snapshot_preview1", "ignition"}

paths = sys.argv[1:]
exports = {p: set(wi.exported(p)) for p in paths}
everything = set().union(*exports.values())
bad = 0
for p in paths:
    missing = sorted({nm for mod, nm, kind in wi.imports(p)
                      if mod in ("env", "GOT.mem", "GOT.func") and nm not in LINKER and nm not in everything}
                     | {f"{mod}.{nm}" for mod, nm, kind in wi.imports(p)
                        if mod not in ("env", "GOT.mem", "GOT.func") and mod not in HOST_MODULES})
    if missing:
        bad += 1
        print(f"{os.path.basename(p)}: {len(missing)} unresolved: " + ", ".join(missing))
if bad:
    sys.exit(1)
print(f"{len(paths)} modules link")
