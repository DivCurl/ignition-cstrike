/*
 * Copyright (C) 2026 Mike Dillmann (DivCurl)
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * With an additional permission for the Half-Life SDK's game libraries (GNU GPL version 3
 * section 7); see LICENSE-EXCEPTION.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.cstrike.server;

import com.dylibso.chicory.runtime.ByteArrayMemory;
import com.dylibso.chicory.runtime.GlobalInstance;
import com.dylibso.chicory.runtime.HostFunction;
import com.dylibso.chicory.runtime.ImportGlobal;
import com.dylibso.chicory.runtime.ImportMemory;
import com.dylibso.chicory.runtime.ImportTable;
import com.dylibso.chicory.runtime.ImportValues;
import com.dylibso.chicory.runtime.Instance;
import com.dylibso.chicory.runtime.Machine;
import com.dylibso.chicory.runtime.Memory;
import com.dylibso.chicory.runtime.TableInstance;
import com.dylibso.chicory.wasm.Parser;
import com.dylibso.chicory.wasm.WasmModule;
import com.dylibso.chicory.wasm.types.Export;
import com.dylibso.chicory.wasm.types.ExternalType;
import com.dylibso.chicory.wasm.types.FunctionImport;
import com.dylibso.chicory.wasm.types.FunctionType;
import com.dylibso.chicory.wasm.types.Import;
import com.dylibso.chicory.wasm.types.MemoryLimits;
import com.dylibso.chicory.wasm.types.MutabilityType;
import com.dylibso.chicory.wasm.types.Table;
import com.dylibso.chicory.wasm.types.TableLimits;
import com.dylibso.chicory.wasm.types.ValType;
import com.dylibso.chicory.wasm.types.Value;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * A dynamic linker for WebAssembly shared modules ({@code wasm-ld -shared}, the dylink.0
 * convention) on Chicory: what an operating system's loader does for the server's libraries. All
 * modules share one memory, one function table and one stack pointer; each gets its own data area
 * and table slots.
 *
 * <p>Symbols: a module's own definitions come first (its GOT entries point at itself), then the
 * global modules in load order (the runtime libraries and the engine). Libraries opened later with
 * {@link #open} (the filesystem library, the game code) are private: they see the global modules
 * and themselves, and nobody sees them except through {@link #symbol} (dlsym).
 *
 * <p>Calls from one module to a function of another go through a small host function, resolved on
 * its first call (so libraries may depend on each other in a circle, as libc++ and libc++abi do).
 * Indirect calls through the shared table go straight to the other instance (which needs Chicory's
 * cross-instance {@code call_indirect} fix, see this module's patched InterpreterMachine).
 *
 * <p>Memory: [0, 1 KB) unused (null pointers fault on nothing but read zeros), the stack (grows
 * down from {@link #stackHigh}), the data of the modules loaded at start, then libc's heap. Data of
 * modules opened later comes from libc's allocator. Not thread-safe: one thread drives a linker.
 */
public final class Linker {

    /** A loaded module. */
    public static final class Module {
        public final String name;
        final WasmModule wasm;
        final boolean global;
        Instance instance;
        Machine machine;
        Function<Instance, Machine> machineFactory;
        int memBase, memSize, memAlign, tableBase, tableSize;
        /** Table slots of this module's functions, by function index (made on first use). */
        final Map<Integer, Integer> slots = new HashMap<>();
        /** Exported functions (name to function index) and data (name to offset from memBase). */
        final Map<String, Integer> functions = new HashMap<>();
        final Map<String, Integer> data = new HashMap<>();
        final Map<String, GlobalInstance> gotMem = new HashMap<>(), gotFunc = new HashMap<>();
        private Map<Integer, String> functionNames;

        Module(String name, WasmModule wasm, boolean global) {
            this.name = name;
            this.wasm = wasm;
            this.global = global;
        }

        String functionName(int index) {
            if (functionNames == null) {
                functionNames = new HashMap<>();
                for (Map.Entry<String, Integer> e : functions.entrySet()) {
                    functionNames.putIfAbsent(e.getValue(), e.getKey());
                }
            }
            return functionNames.get(index);
        }

        @Override
        public String toString() {
            return name;
        }
    }

    /**
     * A module to load: its name, bytes, parsed module and Chicory machine (interpreter, or the
     * compiler's JVM bytecode). Parse and compile once, then share between linkers.
     */
    public static final class Library {
        final String name;
        final byte[] bytes;
        final WasmModule wasm;
        final Function<Instance, Machine> machine;
        final int[] dylink;

        public Library(String name, byte[] bytes, WasmModule wasm, Function<Instance, Machine> machine) {
            this.name = name;
            this.bytes = bytes;
            this.wasm = wasm;
            this.machine = machine;
            this.dylink = Linker.dylink(bytes);
        }

        /** Parsed, with the interpreter. */
        public Library(String name, byte[] bytes) {
            this(name, bytes, Parser.parse(bytes), null);
        }
    }

    /**
     * Weak symbols the runtime libraries refer to that nothing here defines (null addresses):
     * libc++abi's hook for thread_local destructors (one thread here).
     */
    static final java.util.Set<String> WEAK = java.util.Set.of("__cxa_thread_atexit_impl");

    public final Memory memory;
    public final TableInstance table;
    public final GlobalInstance stackPointer;
    public final int stackLow, stackHigh;
    private final Map<String, HostFunction> host = new HashMap<>();
    private final List<Module> modules = new ArrayList<>();
    /** What each table slot handed out for a function holds: {Module, function index}. */
    private final Map<Integer, Object[]> slotOwners = new HashMap<>();
    private int memTop;
    private boolean heapReady;

    /**
     * @param stackSize the stack's size in bytes
     * @param hostFunctions the functions the host provides (WASI's, the gateway's), by module and name
     */
    public Linker(int stackSize, List<HostFunction> hostFunctions) {
        stackLow = 1024;
        stackHigh = stackLow + stackSize;
        memTop = stackHigh;
        memory = new ByteArrayMemory(new MemoryLimits(pagesFor(memTop), 32768));   // up to 2 GB
        table = new TableInstance(new Table(ValType.FuncRef, new TableLimits(1, TableLimits.LIMIT_MAX)), Value.REF_NULL_VALUE);
        stackPointer = new GlobalInstance(stackHigh, 0, ValType.I32, MutabilityType.Var);
        for (HostFunction h : hostFunctions) {
            host.put(h.module() + "." + h.name(), h);
        }
    }

    private static int pagesFor(long bytes) {
        return (int) ((bytes + 0xffff) >>> 16);
    }

    private void ensureMemory(long bytes) {
        int pages = pagesFor(bytes);
        if (memory.pages() < pages) {
            memory.grow(pages - memory.pages());
        }
    }

    /**
     * Loads the modules every other one links against (libc first; the runtime libraries; the
     * engine), all global: places their data, instantiates them, fills their GOT entries, then
     * applies their relocations and runs their constructors in order. Sets libc's heap up after
     * their data.
     *
     * @param initialHeap bytes of memory to give libc's heap at once (it grows the memory itself
     *     when it needs more)
     */
    public List<Module> loadGlobal(List<Library> libraries, int initialHeap) {
        if (heapReady) {
            throw new IllegalStateException("the global modules are loaded already");
        }
        List<Module> loaded = new ArrayList<>();
        for (Library lib : libraries) {
            Module m = parse(lib, true);
            m.memBase = align(memTop, Math.max(16, m.memAlign));
            memTop = m.memBase + m.memSize;
            loaded.add(m);
        }
        int heapBase = align(memTop, 16);
        ensureMemory((long) heapBase + initialHeap);
        heapReady = true;
        for (Module m : loaded) {
            instantiate(m);
        }
        for (Module m : loaded) {
            resolveGot(m, heapBase, memory.pages() * 65536);
        }
        for (Module m : loaded) {
            initialize(m);
        }
        return loaded;
    }

    /** Loads a private library (dlopen): data from libc's allocator, symbols visible to it alone. */
    public Module open(Library lib) {
        if (!heapReady) {
            throw new IllegalStateException("load the global modules first");
        }
        Module m = parse(lib, false);
        if (m.memSize > 0) {
            int a = Math.max(16, m.memAlign);
            m.memBase = (int) call("aligned_alloc", a, align(m.memSize, a))[0];
            if (m.memBase == 0) {
                throw new IllegalStateException(lib.name + ": out of memory for its data (" + m.memSize + " bytes)");
            }
            memory.fill((byte) 0, m.memBase, m.memBase + m.memSize);
        }
        instantiate(m);
        resolveGot(m, 0, 0);
        initialize(m);
        return m;
    }

    private static int align(int v, int a) {
        return (v + a - 1) & -a;
    }

    private Module parse(Library lib, boolean global) {
        int[] info = lib.dylink;
        Module m = new Module(lib.name, lib.wasm, global);
        m.machineFactory = lib.machine;
        m.memSize = info[0];
        m.memAlign = 1 << info[1];
        m.tableSize = info[2];
        return m;
    }

    private void instantiate(Module m) {
        m.tableBase = table.size();
        if (m.tableSize > 0) {
            table.grow(m.tableSize, Value.REF_NULL_VALUE, null);
        }
        ImportValues.Builder iv = ImportValues.builder();
        int count = m.wasm.importSection().importCount();
        for (int i = 0; i < count; i++) {
            Import im = m.wasm.importSection().getImport(i);
            String mod = im.module(), name = im.name();
            if (im.importType() == ExternalType.FUNCTION) {
                FunctionType type = m.wasm.typeSection().getType(((FunctionImport) im).typeIndex());
                HostFunction h = host.get(mod + "." + name);
                iv.addFunction(h != null ? h : trampoline(m, mod, name, type));
            } else if (im.importType() == ExternalType.GLOBAL) {
                GlobalInstance g;
                if (mod.equals("env") && name.equals("__memory_base")) {
                    g = new GlobalInstance(m.memBase, 0, ValType.I32, MutabilityType.Const);
                } else if (mod.equals("env") && name.equals("__table_base")) {
                    g = new GlobalInstance(m.tableBase, 0, ValType.I32, MutabilityType.Const);
                } else if (mod.equals("env") && name.equals("__stack_pointer")) {
                    g = stackPointer;
                } else if (mod.equals("GOT.mem")) {
                    g = m.gotMem.computeIfAbsent(name, k -> new GlobalInstance(0, 0, ValType.I32, MutabilityType.Var));
                } else if (mod.equals("GOT.func")) {
                    g = m.gotFunc.computeIfAbsent(name, k -> new GlobalInstance(0, 0, ValType.I32, MutabilityType.Var));
                } else {
                    throw new IllegalStateException(m.name + ": unknown global import " + mod + "." + name);
                }
                iv.addGlobal(new ImportGlobal(mod, name, g));
            } else if (im.importType() == ExternalType.MEMORY) {
                iv.addMemory(new ImportMemory(mod, name, memory));
            } else if (im.importType() == ExternalType.TABLE) {
                iv.addTable(new ImportTable(mod, name, table));
            } else {
                throw new IllegalStateException(m.name + ": unsupported import " + mod + "." + name + " (" + im.importType() + ")");
            }
        }
        Instance.Builder b = Instance.builder(m.wasm).withImportValues(iv.build()).withStart(false);
        if (m.machineFactory != null) {
            b = b.withMachineFactory(m.machineFactory);
        }
        m.instance = b.build();
        m.machine = m.instance.getMachine();
        int exports = m.wasm.exportSection().exportCount();
        for (int i = 0; i < exports; i++) {
            Export e = m.wasm.exportSection().getExport(i);
            if (e.exportType() == ExternalType.FUNCTION) {
                m.functions.put(e.name(), (int) e.index());
            } else if (e.exportType() == ExternalType.GLOBAL) {
                m.data.put(e.name(), (int) m.instance.global((int) e.index()).getValue());
            }
        }
        modules.add(m);
    }

    /**
     * Troubleshooting (-Dcstrike.callStats=true): calls through each module's trampolines, by
     * caller and name, for {@link #callStats}.
     */
    static final boolean CALL_STATS = Boolean.getBoolean("cstrike.callStats");
    static final Map<String, java.util.concurrent.atomic.LongAdder> CALLS = new java.util.concurrent.ConcurrentHashMap<>();

    /** The N most called trampolines (with -Dcstrike.callStats=true), one a line. */
    public static String callStats(int n) {
        StringBuilder sb = new StringBuilder();
        CALLS.entrySet().stream().sorted((x, y) -> Long.compare(y.getValue().sum(), x.getValue().sum())).limit(n)
                .forEach(e -> sb.append(e.getValue().sum()).append(' ').append(e.getKey()).append('\n'));
        return sb.toString();
    }

    /** A function import satisfied by another module's export, found on the first call. */
    private HostFunction trampoline(Module m, String mod, String name, FunctionType type) {
        if (mod.equals("env") && name.equals("__cxa_thread_atexit_impl")) {
            // weak: destructors of thread_local objects at thread exit (one thread, which never ends)
            return new HostFunction(mod, name, type, (inst, args) -> new long[] {0});
        }
        final Object[] target = new Object[2];   // Module, function index
        final java.util.concurrent.atomic.LongAdder count = CALL_STATS ? CALLS.computeIfAbsent(m.name + " -> " + name, k -> new java.util.concurrent.atomic.LongAdder()) : null;
        return new HostFunction(mod, name, type, (inst, args) -> {
            if (count != null) {
                count.increment();
            }
            if (target[0] == null) {
                // ELF's order: the global modules in load order (a global module among them, so
                // its own exports count where it stands: they're interposable), then a private
                // module itself
                for (Module g : modules) {
                    Integer f = g.global || g == m ? g.functions.get(name) : null;
                    if (f != null && (g.global || target[0] == null)) {
                        target[0] = g;
                        target[1] = f;
                        if (g.global) {
                            break;
                        }
                    }
                }
                if (target[0] == null) {
                    throw new IllegalStateException(m.name + ": undefined function " + mod + "." + name);
                }
            }
            return ((Module) target[0]).machine.call((Integer) target[1], args);
        });
    }

    /** Fills a module's GOT: its own definitions first, then the global modules'. */
    private void resolveGot(Module m, int heapBase, int heapEnd) {
        for (Map.Entry<String, GlobalInstance> e : m.gotMem.entrySet()) {
            String name = e.getKey();
            long addr;
            switch (name) {
                case "__heap_base": addr = heapBase; break;
                case "__heap_end": addr = heapEnd; break;
                case "__stack_low": addr = stackLow; break;
                case "__stack_high": addr = stackHigh; break;
                default: addr = dataAddress(m, name);
            }
            if (addr < 0) {
                throw new IllegalStateException(m.name + ": undefined data " + name);
            }
            e.getValue().setValue(addr);
        }
        for (Map.Entry<String, GlobalInstance> e : m.gotFunc.entrySet()) {
            int slot = functionAddress(m, e.getKey());
            if (slot < 0 && WEAK.contains(e.getKey())) {
                slot = 0;   // a weak symbol nobody defines: its address is null, as natively
            }
            if (slot < 0) {
                throw new IllegalStateException(m.name + ": undefined function " + e.getKey() + " (address taken)");
            }
            e.getValue().setValue(slot);
        }
    }

    private void initialize(Module m) {
        if (m.functions.containsKey("__wasm_apply_data_relocs")) {
            m.instance.export("__wasm_apply_data_relocs").apply();
        }
        // Constructors: WASI's reactor entry point (wasi-sdk's shared modules), else wasm-ld's own
        if (m.functions.containsKey("_initialize")) {
            m.instance.export("_initialize").apply();
        } else if (m.functions.containsKey("__wasm_call_ctors")) {
            m.instance.export("__wasm_call_ctors").apply();
        }
    }

    /** A data symbol's address as module m sees it, or -1. */
    private long dataAddress(Module m, String name) {
        Integer off = m.data.get(name);
        if (off != null) {
            return m.memBase + off;
        }
        for (Module g : modules) {
            off = g.global ? g.data.get(name) : null;
            if (off != null) {
                return g.memBase + off;
            }
        }
        return -1;
    }

    /** A function's address (table slot) as module m sees it, or -1. */
    private int functionAddress(Module m, String name) {
        Integer f = m.functions.get(name);
        if (f != null) {
            return slot(m, f);
        }
        for (Module g : modules) {
            f = g.global ? g.functions.get(name) : null;
            if (f != null) {
                return slot(g, f);
            }
        }
        return -1;
    }

    /** The table slot holding a module's function: one per function, made on first use. */
    private int slot(Module m, int function) {
        Integer s = m.slots.get(function);
        if (s != null) {
            return s;
        }
        int slot = table.size();
        table.grow(1, Value.REF_NULL_VALUE, null);
        table.setRef(slot, function, m.instance);
        m.slots.put(function, slot);
        slotOwners.put(slot, new Object[] {m, function});
        return slot;
    }

    /**
     * dlsym: a symbol of module m (a function's table slot, or a data address), or 0. With m null
     * (RTLD_DEFAULT), the global modules'.
     */
    public int symbol(Module m, String name) {
        if (m == null) {
            for (Module g : modules) {
                if (g.global) {
                    int s = symbol(g, name);
                    if (s != 0) {
                        return s;
                    }
                }
            }
            return 0;
        }
        Integer f = m.functions.get(name);
        if (f != null) {
            return slot(m, f);
        }
        Integer off = m.data.get(name);
        return off != null ? m.memBase + off : 0;
    }

    /** dladdr: the module and exported name of the function in a table slot, or null. */
    public String[] functionAt(int slot) {
        Object[] owner = slotOwners.get(slot);
        Module m;
        int function;
        if (owner != null) {
            m = (Module) owner[0];
            function = (Integer) owner[1];
        } else {
            if (slot < 0 || slot >= table.size()) {
                return null;
            }
            Instance inst = table.instance(slot);
            m = null;
            for (Module c : modules) {
                if (c.instance == inst) {
                    m = c;
                }
            }
            if (m == null) {
                return null;
            }
            function = table.ref(slot);
        }
        String name = m.functionName(function);
        return name == null ? null : new String[] {m.name, name};
    }

    /** The loaded modules, in load order. */
    public List<Module> modules() {
        return modules;
    }

    /** Calls an exported function of the global modules (libc's malloc, the engine's Host_Main...). */
    public long[] call(String name, long... args) {
        for (Module g : modules) {
            Integer f = g.global ? g.functions.get(name) : null;
            if (f != null) {
                return g.machine.call(f, args);
            }
        }
        throw new IllegalStateException("undefined function " + name);
    }

    /** Calls an exported function of one module. */
    public long[] call(Module m, String name, long... args) {
        Integer f = m.functions.get(name);
        if (f == null) {
            throw new IllegalStateException(m.name + ": no function " + name);
        }
        return m.machine.call(f, args);
    }

    /** A copy of a string in memory (libc's malloc; NUL-terminated, UTF-8), or 0. */
    public int newString(String s) {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        int p = (int) call("malloc", b.length + 1)[0];
        if (p != 0) {
            memory.write(p, b);
            memory.writeByte(p + b.length, (byte) 0);
        }
        return p;
    }

    /** dylink.0's memory info: {memSize, memAlign (log2), tableSize, tableAlign}. */
    static int[] dylink(byte[] b) {
        int[] p = {8};
        while (p[0] < b.length) {
            int id = b[p[0]++];
            int size = (int) uleb(b, p), end = p[0] + size;
            if (id == 0) {
                int nl = (int) uleb(b, p);
                String name = new String(b, p[0], nl, StandardCharsets.UTF_8);
                p[0] += nl;
                if (name.equals("dylink.0")) {
                    while (p[0] < end) {
                        int type = b[p[0]++];
                        int len = (int) uleb(b, p), next = p[0] + len;
                        if (type == 1) {
                            return new int[] {(int) uleb(b, p), (int) uleb(b, p), (int) uleb(b, p), (int) uleb(b, p)};
                        }
                        p[0] = next;
                    }
                }
            }
            p[0] = end;
        }
        throw new IllegalArgumentException("not a shared module (no dylink.0)");
    }

    private static long uleb(byte[] b, int[] p) {
        long r = 0;
        int shift = 0;
        while (true) {
            int x = b[p[0]++] & 0xff;
            r |= (long) (x & 0x7f) << shift;
            if ((x & 0x80) == 0) {
                return r;
            }
            shift += 7;
        }
    }
}
