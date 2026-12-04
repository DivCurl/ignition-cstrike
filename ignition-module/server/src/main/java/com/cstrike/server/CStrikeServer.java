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

import com.dylibso.chicory.compiler.InterpreterFallback;
import com.dylibso.chicory.compiler.MachineFactoryCompiler;
import com.dylibso.chicory.runtime.HostFunction;
import com.dylibso.chicory.runtime.Instance;
import com.dylibso.chicory.runtime.Machine;
import com.dylibso.chicory.wasi.PortableStat;
import com.dylibso.chicory.wasi.WasiExitException;
import com.dylibso.chicory.wasi.WasiOptions;
import com.dylibso.chicory.wasi.WasiPreview1;
import com.dylibso.chicory.wasm.Parser;
import com.dylibso.chicory.wasm.WasmModule;
import com.dylibso.chicory.wasm.types.ValType;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * One Counter-Strike game server: Xash3D FWGS's dedicated server (xash.so) with the game code (cs.so),
 * WebAssembly modules (scripts/build-server.sh) linked by {@link Linker} on Chicory, in their own
 * memory, so servers in the same JVM share no state. It always runs the game folder {@code cstrike}
 * on top of {@code valve}.
 *
 * <p>The engine runs in WASI: the game data is mounted at {@code /ro} (the folder that holds
 * {@code cstrike/} and {@code valve/}; the engine opens it as its read-only folder, but Chicory's
 * WASI has no read-only mount, so it isn't enforced), a work folder writable at {@code /rw} (the engine's base folder: its
 * configs, logs, downloads). The gateway provides the rest ({@code ignition} imports): library
 * loading, the network ({@link ServerNet}), console input, and unwinding a frame the engine
 * aborts.
 *
 * <p>Not thread-safe: create, drive and close a server on one thread. {@link #command} may be
 * called from any thread.
 */
public final class CStrikeServer implements AutoCloseable {

    /** What a server needs. */
    public static final class Config {
        /** The folder with the modules (xash.so, filesystem_stdio.so, cs.so, the runtime libraries). */
        public Path modules;
        /** The game data: the folder that holds cstrike/ and valve/. Read only by the engine's choice (-rodir), not enforced. */
        public Path gameData;
        /** A folder the server may write (configs, logs). */
        public Path workDir;
        /** Engine arguments after the program name ("+maxplayers", "12", "+map", "de_dust2"...). */
        public List<String> args = new ArrayList<>();
        /** Each line the engine prints. */
        public Consumer<String> console = line -> { };
        public ServerNet net = ServerNet.NONE;
        public int stackSize = 8 << 20;
        public int initialHeap = 64 << 20;
    }

    /** The modules every server loads at start, in order: libc first, then what links against it. */
    static final List<String> GLOBAL_MODULES = Arrays.asList("libc.so", "libwasi-emulated-signal.so",
            "libwasi-emulated-mman.so", "libwasi-emulated-process-clocks.so", "libwasi-emulated-getpid.so",
            "libc++abi.so", "libc++.so", "xash.so");

    /** Every module a server uses: the global ones, then those the engine opens (dlopen). */
    public static final List<String> MODULES;

    static {
        List<String> all = new ArrayList<>(GLOBAL_MODULES);
        all.add("filesystem_stdio.so");
        all.add("cs.so");
        MODULES = java.util.Collections.unmodifiableList(all);
    }

    /** Thrown by the engine's longjmp (server/wasi/include/setjmp.h): unwinds to the gateway's call. */
    static final class Unwind extends RuntimeException {
        Unwind() {
            super("longjmp", null, false, false);
        }
    }

    /** Test hooks (the console's "ignition_test_trap"): only with -Dcstrike.testHooks=true. */
    static final boolean TEST_HOOKS = Boolean.getBoolean("cstrike.testHooks");

    private final Config config;
    private final Linker linker;
    private final ConcurrentLinkedQueue<String> commands = new ConcurrentLinkedQueue<>();
    private final List<Linker.Module> opened = new ArrayList<>();
    private final Map<String, Integer> strings = new HashMap<>();
    private final Map<String, Linker.Library> programs;
    private String dlError;
    private int dlErrorBuffer;
    private boolean running;
    private Integer exitCode;
    private long frames, aborts;

    /**
     * @param programs the modules, parsed and compiled ({@link #programs}): shared by all servers
     */
    public CStrikeServer(Config config, Map<String, Linker.Library> programs) {
        this.config = config;
        this.programs = programs;
        LineSink out = new LineSink(config.console);
        WasiOptions wasi = WasiOptions.builder()
                .withStdout(out).withStderr(out)
                .withDirectory("/ro", config.gameData)
                .withDirectory("/rw", config.workDir)
                .withEnvironment("XASH3D_BASEDIR", "/rw")
                .build();
        List<HostFunction> host = new ArrayList<>();
        boolean trace = System.getenv("CS_TRACE_WASI") != null;   // troubleshooting: WASI calls that fail
        // WASI's file status calls from basic attributes (Chicory's need Unix ones, which Windows lacks)
        wasiFiles = WasiPreview1.builder().withOptions(wasi).build();
        for (HostFunction h : PortableStat.functions(wasiFiles)) {
            host.add(!trace ? h : new HostFunction(h.module(), h.name(), h.paramTypes(), h.returnTypes(), (inst, args) -> {
                long[] r = h.handle().apply(inst, args);
                if (r != null && r.length > 0 && r[0] != 0) {
                    config.console.accept("[wasi] " + h.name() + Arrays.toString(args) + " -> errno " + r[0]);
                }
                return r;
            }));
        }
        host.addAll(ignitionImports());
        linker = new Linker(config.stackSize, host);
    }

    /**
     * Reads, parses and (with compile) compiles every module in a folder (*.so), and in its
     * gamecode/ folder (the game code, which scripts/build-server.sh keeps apart), to JVM bytecode:
     * once per JVM, shared by all servers. Functions too large for the JVM stay interpreted.
     */
    public static Map<String, Linker.Library> programs(Path dir, boolean compile, Consumer<String> log) throws IOException {
        Map<String, byte[]> bytes = new HashMap<>();
        for (Path d : new Path[] {dir, dir.resolve("gamecode")}) {
            if (!Files.isDirectory(d)) {
                continue;
            }
            try (var files = Files.list(d)) {
                for (Path p : (Iterable<Path>) files::iterator) {
                    String name = p.getFileName().toString();
                    if (name.endsWith(".so") && Files.isRegularFile(p)) {
                        bytes.put(name, Files.readAllBytes(p));
                    }
                }
            }
        }
        return programs(bytes, compile, log);
    }

    /** The same from the modules' bytes, by file name ({@link #MODULES}). */
    public static Map<String, Linker.Library> programs(Map<String, byte[]> modules, boolean compile, Consumer<String> log) {
        Map<String, Linker.Library> m = new HashMap<>();
        for (Map.Entry<String, byte[]> e : modules.entrySet()) {
            String name = e.getKey();
            byte[] bytes = e.getValue();
            WasmModule wasm = Parser.parse(bytes);
            long t = System.nanoTime();
            Function<Instance, Machine> machine = compile
                    ? MachineFactoryCompiler.builder(wasm).withInterpreterFallback(
                            Boolean.getBoolean("cstrike.fallbackWarn") ? InterpreterFallback.WARN : InterpreterFallback.SILENT).compile()
                    : null;
            if (compile) {
                log.accept(String.format("[gateway] compiled %s (%d KB) in %.0f ms", name, bytes.length >> 10, (System.nanoTime() - t) / 1e6));
            }
            m.put(name, new Linker.Library(name, bytes, wasm, machine));
        }
        return m;
    }

    private Linker.Library library(String name) {
        Linker.Library l = programs.get(name);
        if (l == null) {
            throw new IllegalStateException("module " + name + " is missing");
        }
        return l;
    }

    /** Loads the engine and starts it (Host_Main): returns once it's up, the map loaded if one was asked for. */
    public void start() {
        List<Linker.Library> libs = new ArrayList<>();
        for (String n : GLOBAL_MODULES) {
            libs.add(library(n));
        }
        linker.loadGlobal(libs, config.initialHeap);
        // Counter-Strike (cstrike/) on top of Half-Life (valve/, the base folder Host_Main is given)
        List<String> args = new ArrayList<>(Arrays.asList("xash", "-rodir", "/ro", "-game", "cstrike"));
        args.addAll(config.args);
        int argv = (int) linker.call("malloc", 4L * (args.size() + 1))[0];
        for (int i = 0; i < args.size(); i++) {
            linker.memory.writeI32(argv + 4 * i, linker.newString(args.get(i)));
        }
        linker.memory.writeI32(argv + 4 * args.size(), 0);
        running = true;
        enter(() -> linker.call("Host_Main", args.size(), argv, linker.newString("valve"), 0, 0));
    }

    /** Runs one frame (the engine times it itself). False once the server has stopped. */
    public boolean frame() {
        if (!running) {
            return false;
        }
        frames++;
        enter(() -> {
            long[] r = linker.call("Host_HostedFrame");
            if (r[0] != 0) {
                running = false;
            }
        });
        return running;
    }

    /** Whether the server has a map running (a Host_Error unloads it; the server then idles). */
    public boolean serverActive() {
        if (!running) {
            return false;
        }
        long[] r = linker.call("Host_HostedServerActive");
        return r[0] != 0;
    }

    /** A console command, run at the server's next frame. */
    public void command(String line) {
        commands.add(line);
    }

    public boolean running() {
        return running;
    }

    /** The engine's exit status once it has stopped (quit, or a fatal error), else null. */
    public Integer exitCode() {
        return exitCode;
    }

    public long frames() {
        return frames;
    }

    /** Frames the engine aborted (an error it recovered from). */
    public long aborts() {
        return aborts;
    }

    /** Bytes of memory the server holds. */
    public long memoryBytes() {
        return (long) linker.memory.pages() * 65536;
    }

    private void enter(Runnable call) {
        long sp = linker.stackPointer.getValue();
        try {
            call.run();
        } catch (WasiExitException e) {
            running = false;
            exitCode = e.exitCode();
        } catch (RuntimeException e) {
            if (!isUnwind(e)) {
                running = false;
                exitCode = -1;
                throw e;
            }
            aborts++;   // the engine dropped the rest of this frame (Host_AbortCurrentFrame)
        } finally {
            linker.stackPointer.setValue(sp);
        }
    }

    private static boolean isUnwind(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof Unwind) {
                return true;
            }
            if (t instanceof WasiExitException) {
                return false;
            }
        }
        return false;
    }

    /** The engine's WASI: its open files are closed with the server (not left to the garbage collector) */
    private WasiPreview1 wasiFiles;

    @Override
    public void close() {
        running = false;
        if (wasiFiles != null) {
            wasiFiles.close();   // on the server's own thread, after its last frame
        }
    }

    // ------------------------------------------------------------------ the gateway's imports

    private static HostFunction fn(String name, int params, boolean result, Handler h) {
        List<ValType> p = new ArrayList<>();
        for (int i = 0; i < params; i++) {
            p.add(ValType.I32);
        }
        return new HostFunction("ignition", name, p, result ? List.of(ValType.I32) : List.of(),
                (inst, args) -> {
                    long r = h.call(args);
                    return result ? new long[] {r} : null;
                });
    }

    private interface Handler {
        long call(long[] args);
    }

    private List<HostFunction> ignitionImports() {
        List<HostFunction> l = new ArrayList<>();
        l.add(fn("longjmp", 2, false, a -> {
            throw new Unwind();
        }));
        l.add(fn("dlopen", 2, true, a -> dlopen(cstring(a[0]))));
        l.add(fn("dlsym", 2, true, a -> dlsym((int) a[0], cstring(a[1]))));
        l.add(fn("dlclose", 1, true, a -> 0));
        l.add(fn("dlerror", 0, true, a -> dlerror()));
        l.add(fn("dladdr", 2, true, a -> dladdr((int) a[0], (int) a[1])));
        l.add(fn("net_bind", 1, true, a -> config.net.bind((int) a[0])));
        l.add(fn("net_send", 4, true, a -> {
            byte[] data = linker.memory.readBytes((int) a[2], (int) a[3]);
            config.net.send((int) a[0], (int) a[1], data);
            return a[3];
        }));
        l.add(fn("net_recv", 4, true, a -> {
            ServerNet.Packet p = config.net.receive();
            if (p == null) {
                return -1;
            }
            int n = Math.min(p.data.length, (int) a[1]);
            linker.memory.write((int) a[0], p.data, 0, n);
            linker.memory.writeI32((int) a[2], p.ip);
            linker.memory.writeI32((int) a[3], p.port);
            return n;
        }));
        l.add(fn("console_input", 2, true, a -> {
            String c = commands.poll();
            if (c == null) {
                return 0;
            }
            if (TEST_HOOKS && c.equals("ignition_test_trap")) {
                // tests: a failure inside a frame, as a WebAssembly trap would be
                throw new IllegalStateException("test trap");
            }
            byte[] b = c.getBytes(StandardCharsets.UTF_8);
            int n = Math.min(b.length, (int) a[1]);
            linker.memory.write((int) a[0], b, 0, n);
            return n;
        }));
        return l;
    }

    private String cstring(long addr) {
        return addr == 0 ? null : linker.memory.readCString((int) addr);
    }

    /** A string kept in memory for the engine (dladdr's names), made once. */
    private int keptString(String s) {
        return strings.computeIfAbsent(s, linker::newString);
    }

    /**
     * The engine's library names ("filesystem_stdio", the game's "dlls/cs.so", with or without a
     * platform suffix) to our modules.
     */
    private int dlopen(String path) {
        if (path == null) {
            return 0;   // the program itself: not needed
        }
        String base = path.replace('\\', '/');
        base = base.substring(base.lastIndexOf('/') + 1).toLowerCase(Locale.ROOT);
        base = base.replaceAll("\\.(so|dll|dylib|wasm)$", "");
        String[] candidates = {base, base.replaceAll("_(wasi|wasm32|emscripten).*$", "")};
        for (String c : candidates) {
            String file = c + ".so";
            for (int i = 0; i < opened.size(); i++) {
                if (opened.get(i).name.equals(file)) {
                    return i + 1;
                }
            }
            if (programs.containsKey(file) && !GLOBAL_MODULES.contains(file)) {
                config.console.accept("[gateway] loading " + file + " for " + path);
                opened.add(linker.open(library(file)));
                return opened.size();
            }
        }
        dlError = "no module for " + path;
        config.console.accept("[gateway] dlopen " + path + ": no such module");
        return 0;
    }

    private int dlsym(int handle, String name) {
        Linker.Module m = handle > 0 && handle <= opened.size() ? opened.get(handle - 1) : null;
        int s = linker.symbol(m, name);
        if (s == 0) {
            dlError = "undefined symbol " + name;
        }
        return s;
    }

    private int dlerror() {
        if (dlError == null) {
            return 0;
        }
        if (dlErrorBuffer == 0) {
            dlErrorBuffer = (int) linker.call("malloc", 256)[0];
        }
        byte[] b = dlError.getBytes(StandardCharsets.UTF_8);
        int n = Math.min(b.length, 255);
        linker.memory.write(dlErrorBuffer, b, 0, n);
        linker.memory.writeByte(dlErrorBuffer + n, (byte) 0);
        dlError = null;
        return dlErrorBuffer;
    }

    /** Dl_info (wasm32): dli_fname, dli_fbase, dli_sname, dli_saddr, 4 bytes each. */
    private int dladdr(int addr, int info) {
        String[] f = linker.functionAt(addr);
        if (f == null) {
            return 0;
        }
        linker.memory.writeI32(info, keptString(f[0]));
        linker.memory.writeI32(info + 4, 0);
        linker.memory.writeI32(info + 8, keptString(f[1]));
        linker.memory.writeI32(info + 12, addr);
        return 1;
    }

    /** The engine's stdout and stderr, as lines. */
    private static final class LineSink extends OutputStream {
        private final Consumer<String> out;
        private final StringBuilder line = new StringBuilder();
        private byte[] pending = new byte[0];

        LineSink(Consumer<String> out) {
            this.out = out;
        }

        @Override
        public void write(int b) {
            write(new byte[] {(byte) b}, 0, 1);
        }

        @Override
        public synchronized void write(byte[] b, int off, int len) {
            // UTF-8 sequences may be split between writes: decode whole lines only
            byte[] all = Arrays.copyOf(pending, pending.length + len);
            System.arraycopy(b, off, all, pending.length, len);
            int start = 0;
            for (int i = 0; i < all.length; i++) {
                if (all[i] == '\n') {
                    line.append(new String(all, start, i - start, StandardCharsets.UTF_8));
                    String s = line.toString();
                    line.setLength(0);
                    out.accept(s.endsWith("\r") ? s.substring(0, s.length() - 1) : s);
                    start = i + 1;
                }
            }
            pending = Arrays.copyOfRange(all, start, all.length);
        }
    }
}
