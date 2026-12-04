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

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.stream.Stream;

/**
 * The bots' navigation files (MAP.nav), made on this gateway from its own maps and kept.
 *
 * <p>ReGameDLL_CS's bots find their way with a navigation mesh per map. Without the map's file, the
 * first bot to spawn builds one (CCSBot::SpawnBot, then the learn and analyze steps of
 * cs_bot_learn.cpp, each server frame working for half a second of real time), which on the
 * gateway's server holds the match up for minutes, and the file it saves (UpdateSaveProcess:
 * {@code cstrike/maps/MAP.nav} under the server's writable folder) went with the match's work
 * folder. Steam's Counter-Strike ships none.
 *
 * <p>So the gateway makes them itself: a server of its own with no network and one bot per map, one
 * map at a time on a low-priority thread. Ahead of time only when the admin asks for it
 * ({@link #background}, off by default: all 25 stock maps take hours), the stock maps first,
 * skipping maps that have a file. Each file is checked (the format's magic number and version) and
 * kept in a folder of the module's own ({@code user-lib/cstrike/navs/}), with the map's BSP size beside it in
 * {@code navs.properties}: a changed map gets a new file. A file the admin put in the game data
 * ({@code cstrike/maps/MAP.nav}) counts too. Matches copy the files they need into their work
 * folders, so a match never writes the kept ones.
 *
 * <p>A match that wants bots on a map without its file asks for it ({@link #want}): that map comes
 * next, at full speed, and the match is told when it's ready ({@link #listen}).
 */
public final class NavFiles implements AutoCloseable {

    /** The format (ReGameDLL_CS game_shared/bot/nav.h): NAV_MAGIC_NUMBER, then NAV_VERSION at most 5 */
    static final int MAGIC = 0xFEEDFACE, MAX_VERSION = 5;
    /**
     * The maps Counter-Strike 1.6 ships, in the order they're made: the default map and the most
     * played first, the ones that take longest last
     */
    static final List<String> STOCK = List.of("de_dust2", "de_inferno", "de_nuke", "de_train", "cs_office", "de_aztec",
            "de_dust", "cs_italy", "de_cbble", "cs_assault", "cs_militia", "de_vertigo", "de_prodigy", "de_chateau",
            "cs_estate", "cs_backalley", "as_oilrig", "cs_747", "cs_havana", "cs_siege", "de_airstrip", "de_storm",
            "de_piranesi", "de_torn", "de_survivor");
    /** A map gets this long before its making is given up (until the module starts again) */
    static final long MAX_MS = 4 * 3_600_000L;
    static final String INDEX = "navs.properties";

    private final Path dir, gameData, workRoot;
    private final Consumer<String> log;
    private final Properties index = new Properties();
    /** Maps a match waits for: made next, at full speed */
    private final Set<String> wanted = ConcurrentHashMap.newKeySet();
    /** Maps whose making failed, and why (tried again when the module starts again) */
    private final Map<String, String> failed = new ConcurrentHashMap<>();
    private final List<Consumer<String>> listeners = new CopyOnWriteArrayList<>();
    private final Object wake = new Object();
    private volatile String current = "";
    private volatile boolean closed;
    /** Maps no match waits for are made too, ahead of time (the admin's setting) */
    private volatile boolean background;
    private Thread thread;

    /**
     * @param dir the folder the files are kept in (made when needed)
     * @param gameData the folder that holds cstrike/ and valve/
     * @param workRoot where the making servers' work folders go (each deleted after)
     */
    public NavFiles(Path dir, Path gameData, Path workRoot, Consumer<String> log) {
        this.dir = dir;
        this.gameData = gameData;
        this.workRoot = workRoot;
        this.log = log;
        Path ix = dir.resolve(INDEX);
        if (Files.isRegularFile(ix)) {
            try (InputStream in = Files.newInputStream(ix)) {
                index.load(in);
            } catch (IOException e) {
                log.accept("game server: couldn't read " + ix + ": " + e);
            }
        }
    }

    /** A map name as a file name: letters, digits, _ . - only */
    static String clean(String map) {
        return map == null ? "" : map.replaceAll("[^A-Za-z0-9_.-]", "");
    }

    private Path bsp(String map) {
        return gameData.resolve("cstrike/maps/" + map + ".bsp");
    }

    private static long size(Path p) {
        try {
            return Files.size(p);
        } catch (IOException e) {
            return -1;
        }
    }

    /**
     * The map's navigation file: the one kept here (when made from the map as it is now), else the
     * game data's cstrike/maps/MAP.nav; null when there's none.
     */
    public Path find(String map) {
        String m = clean(map);
        if (m.isEmpty()) {
            return null;
        }
        Path kept = dir.resolve(m + ".nav");
        if (Files.isRegularFile(kept)) {
            String made = index.getProperty(m + ".bsp");
            if (made == null || made.equals(Long.toString(size(bsp(m))))) {
                return kept;
            }
        }
        Path data = gameData.resolve("cstrike/maps/" + m + ".nav");
        return Files.isRegularFile(data) ? data : null;
    }

    public boolean ready(String map) {
        return find(map) != null;
    }

    /** The map being made now ("" none). */
    public String current() {
        return current;
    }

    /**
     * Whether maps no match waits for are made too, ahead of time. Turned off, the map being made
     * is finished and no other is started; maps a match waits for are made either way.
     */
    public void background(boolean on) {
        background = on;
        synchronized (wake) {
            wake.notifyAll();
        }
    }

    public boolean background() {
        return background;
    }

    /** Maps a match waits for: made first, at full speed. */
    public void want(java.util.Collection<String> maps) {
        boolean any = false;
        for (String m : maps) {
            String c = clean(m);
            if (!c.isEmpty() && !ready(c) && Files.isRegularFile(bsp(c))) {
                any |= wanted.add(c);
            }
        }
        if (any) {
            synchronized (wake) {
                wake.notifyAll();
            }
        }
    }

    /** Told each map whose file has just been kept. */
    public void listen(Consumer<String> l) {
        listeners.add(l);
    }

    public void unlisten(Consumer<String> l) {
        listeners.remove(l);
    }

    /** Checks a file a server made (its header) and keeps it for the map. False if it isn't one. */
    public synchronized boolean keep(String map, Path made, long millis, long cpuMillis) {
        String m = clean(map);
        try {
            if (m.isEmpty() || !Files.isRegularFile(made) || Files.size(made) < 16) {
                return false;
            }
            ByteBuffer h = ByteBuffer.wrap(readHead(made, 8)).order(ByteOrder.LITTLE_ENDIAN);
            int magic = h.getInt(), version = h.getInt();
            if (magic != MAGIC || version < 1 || version > MAX_VERSION) {
                log.accept("game server: " + made.getFileName() + " isn't a navigation file; not kept");
                return false;
            }
            Files.createDirectories(dir);
            Path part = dir.resolve(m + ".nav.part");
            Files.copy(made, part, StandardCopyOption.REPLACE_EXISTING);
            Files.move(part, dir.resolve(m + ".nav"), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            index.setProperty(m + ".bsp", Long.toString(size(bsp(m))));
            if (millis > 0) {
                index.setProperty(m + ".seconds", Long.toString(Math.round(millis / 1000.0)));
                index.setProperty(m + ".cpuSeconds", Long.toString(Math.round(cpuMillis / 1000.0)));
            }
            Path ix = dir.resolve(INDEX + ".part");
            try (OutputStream out = Files.newOutputStream(ix)) {
                index.store(out, "The bots' navigation files made on this gateway: each map's BSP size when made, and how long it took");
            }
            Files.move(ix, dir.resolve(INDEX), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            log.accept("game server: couldn't keep the navigation file for " + m + ": " + e);
            return false;
        }
        wanted.remove(m);
        failed.remove(m);
        for (Consumer<String> l : listeners) {
            try {
                l.accept(m);
            } catch (RuntimeException e) {
                log.accept("game server: " + e);
            }
        }
        return true;
    }

    private static byte[] readHead(Path p, int n) throws IOException {
        try (InputStream in = Files.newInputStream(p)) {
            return in.readNBytes(n);
        }
    }

    /** The maps in the game data, lower case. */
    public List<String> maps() {
        List<String> out = new ArrayList<>();
        String[] names = gameData.resolve("cstrike/maps").toFile().list();
        if (names != null) {
            for (String f : names) {
                String n = f.toLowerCase(Locale.ROOT);
                if (n.endsWith(".bsp") && n.matches("[a-z0-9_.-]{1,60}\\.bsp")) {
                    out.add(f.substring(0, f.length() - 4));
                }
            }
        }
        return out;
    }

    /**
     * The next map to make: one a match waits for, then (in the background) the stock maps, then
     * the others; null when none is left.
     */
    String next(boolean background) {
        List<String> all = maps();
        LinkedHashSet<String> order = new LinkedHashSet<>();
        for (String w : wanted) {
            if (all.contains(w)) {
                order.add(w);
            }
        }
        for (String s : background ? STOCK : List.<String>of()) {
            if (all.contains(s)) {
                order.add(s);
            }
        }
        if (background) {
            all.sort(Comparator.naturalOrder());
            order.addAll(all);
        }
        for (String m : order) {
            if (!failed.containsKey(m) && !ready(m)) {
                return m;
            }
        }
        return null;
    }

    /** Maps without a file yet (none failed), for the log and the pages. */
    public int missing() {
        int n = 0;
        for (String m : maps()) {
            n += ready(m) ? 0 : 1;
        }
        return n;
    }

    /**
     * Starts the thread that makes the files, at the lowest priority: the maps matches wait for,
     * and the other missing ones while {@link #background} is on.
     *
     * @param programs the compiled server modules
     * @param busy true while people play: no new map is started then unless a match waits for it
     */
    public synchronized void start(Map<String, Linker.Library> programs, BooleanSupplier busy) {
        if (thread != null || closed) {
            return;
        }
        thread = new Thread(() -> loop(programs, busy), "cstrike-navs");
        thread.setDaemon(true);
        thread.setPriority(Thread.MIN_PRIORITY);
        thread.start();
    }

    private void loop(Map<String, Linker.Library> programs, BooleanSupplier busy) {
        boolean said = false;
        while (!closed) {
            try {
                boolean ahead = background;
                String map = next(ahead);
                if (map == null) {
                    if (ahead && !said) {
                        log.accept("game server: the bots' navigation files are ready for every map");
                        said = true;
                    }
                    pause(60_000);   // maps copied in later get theirs; woken by a match or the setting
                    continue;
                }
                said = false;
                if (!wanted.contains(map) && busy.getAsBoolean()) {
                    pause(15_000);   // people play: the next map waits
                    continue;
                }
                // A match waiting for another map takes this one's place (made again later)
                make(programs, map, () -> wanted.contains(map), () -> !wanted.isEmpty() && !wanted.contains(map));
            } catch (InterruptedException e) {
                return;
            } catch (Throwable e) {   // never the end of the thread: the next map gets its turn
                log.accept("game server: making navigation files: " + e);
                try {
                    pause(60_000);
                } catch (InterruptedException x) {
                    return;
                }
            }
        }
    }

    private void pause(long ms) throws InterruptedException {
        synchronized (wake) {
            if (!closed) {
                wake.wait(ms);
            }
        }
        if (closed) {
            throw new InterruptedException();
        }
    }

    /** "Navigation file 'cstrike\maps\de_dust2.nav' saved." (cs_bot_learn.cpp, UpdateSaveProcess) */
    static boolean savedLine(String line) {
        return line.contains("Navigation file '") && line.contains("' saved.");
    }

    /**
     * Makes one map's file on this thread: a server of its own with one bot, which builds the
     * file as it spawns. Kept when done. Paced to about half a core unless {@code hurry} says a match
     * waits for it; set aside, unfinished, when {@code yield} says a match waits for another.
     */
    void make(Map<String, Linker.Library> programs, String map, BooleanSupplier hurry, BooleanSupplier yield)
            throws InterruptedException {
        current = map;
        long t0 = System.nanoTime();
        java.lang.management.ThreadMXBean tmx = java.lang.management.ManagementFactory.getThreadMXBean();
        long cpu0 = tmx.getCurrentThreadCpuTime();
        Path work = workRoot.resolve("nav-" + clean(map));
        String[] saved = {null};
        String[] problem = {null};
        CStrikeServer.Config cfg = new CStrikeServer.Config();
        cfg.gameData = gameData;
        cfg.workDir = work;
        cfg.console = line -> {
            String plain = line.replaceAll("\u001b\\[[0-9;]*m", "").trim();
            if (savedLine(plain)) {
                saved[0] = plain;
            } else if (plain.startsWith("ERROR: Start position invalid") || plain.startsWith("Host_Error")) {
                problem[0] = plain;
            }
        };
        cfg.net = ServerNet.NONE;
        cfg.args = List.of("-noip6", "+maxplayers", "2", "+sys_ticrate", "100", "+sv_lan", "1", "+hostname", "navigation",
                "+mp_timelimit", "0", "+map", map);
        CStrikeServer server = null;
        log.accept("game server: making the bots' navigation file for " + map + (hurry.getAsBoolean() ? " (a match waits for it)" : ""));
        try {
            deleteTree(work);
            Files.createDirectories(work.resolve("cstrike/maps"));   // where the bot saves it
            Files.writeString(work.resolve("cstrike/mapcycle.txt"), map + "\n");
            GameServer.Options one = new GameServer.Options();
            one.map = map;
            one.bots = 1;
            GameServer.writeBotFiles(work, gameData, one);
            server = new CStrikeServer(cfg, programs);
            server.start();
            long until = System.nanoTime() + 120_000_000_000L;   // the map's load
            while (!server.serverActive() && server.running() && !closed && System.nanoTime() < until) {
                server.frame();
                Thread.sleep(1);
            }
            if (!server.serverActive()) {
                throw new IllegalStateException(server.running() ? "the map didn't load" : "the server stopped");
            }
            for (String c : List.of("bot_join_after_player 0", "bot_quota_mode normal", "bot_chatter off", "mp_freezetime 0",
                    "bot_difficulty 0", "bot_quota 1")) {
                server.command(c);
            }
            long end = System.nanoTime() + MAX_MS * 1_000_000L;
            while (saved[0] == null && problem[0] == null && server.running() && !closed && System.nanoTime() < end) {
                if (yield.getAsBoolean()) {
                    log.accept("game server: " + map + "'s navigation file set aside for a map a match waits for");
                    return;
                }
                long f = System.nanoTime();
                server.frame();
                long took = System.nanoTime() - f;
                // A frame of the bot's work is half a second (its time slice); the same again at rest
                // keeps it to about half a core, unless a match waits for it
                long rest = hurry.getAsBoolean() ? 1_000_000L : Math.max(10_000_000L, took);
                Thread.sleep(rest / 1_000_000, (int) (rest % 1_000_000));
            }
            if (closed) {
                throw new InterruptedException();
            }
            Path file = work.resolve("cstrike/maps/" + map + ".nav");
            if (saved[0] == null) {
                throw new IllegalStateException(problem[0] != null ? problem[0]
                        : server.running() ? "no file after " + MAX_MS / 3_600_000 + " hours" : "the server stopped");
            }
            server.frame();   // the save's file closed
            long ms = (System.nanoTime() - t0) / 1_000_000, cpu = (tmx.getCurrentThreadCpuTime() - cpu0) / 1_000_000;
            if (!keep(map, file, ms, cpu)) {
                throw new IllegalStateException("the file it made isn't a navigation file");
            }
            log.accept(String.format(Locale.ROOT, "game server: the bots' navigation file for %s is ready (%.0f s, %.0f s of processor time, %d KB)",
                    map, ms / 1000.0, cpu / 1000.0, size(dir.resolve(clean(map) + ".nav")) >> 10));
        } catch (InterruptedException e) {
            throw e;
        } catch (Exception | LinkageError e) {
            if (closed) {
                throw new InterruptedException();
            }
            failed.put(map, String.valueOf(e.getMessage()));
            wanted.remove(map);
            log.accept("game server: couldn't make the navigation file for " + map + ": " + e.getMessage());
        } finally {
            current = "";
            if (server != null) {
                server.close();
            }
            deleteTree(work);
        }
    }

    static void deleteTree(Path d) {
        if (!Files.exists(d)) {
            return;
        }
        try (Stream<Path> s = Files.walk(d)) {
            s.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
        } catch (IOException | java.io.UncheckedIOException e) {
            // left for the next start's clean-up
        }
    }

    @Override
    public void close() {
        closed = true;
        synchronized (wake) {
            wake.notifyAll();
        }
        synchronized (this) {
            if (thread != null) {
                thread.interrupt();
            }
        }
    }

    /**
     * Makes navigation files without a gateway, for measuring it.
     *
     * <pre>
     * java -cp ... com.cstrike.server.NavFiles MODULES GAMEDATA NAVDIR WORKDIR [MAP...]
     * </pre>
     * With no maps given: every missing one, in the gateway's order. -Dcstrike.navHurry=true runs at
     * full speed (as for a match waiting), else paced to about half a core.
     */
    public static void main(String[] a) throws Exception {
        Path modules = Path.of(a[0]);
        Map<String, byte[]> bytes = new HashMap<>();
        for (String name : CStrikeServer.MODULES) {
            bytes.put(name, Files.readAllBytes(modules.resolve(name)));
        }
        long t = System.nanoTime();
        Map<String, Linker.Library> programs = CStrikeServer.programs(bytes, true, line -> { });
        System.out.printf("compiled in %.1f s%n", (System.nanoTime() - t) / 1e9);
        NavFiles navs = new NavFiles(Path.of(a[2]).toAbsolutePath(), Path.of(a[1]).toAbsolutePath(), Path.of(a[3]).toAbsolutePath(),
                System.out::println);
        boolean hurry = Boolean.getBoolean("cstrike.navHurry");
        List<String> maps = new ArrayList<>(List.of(a).subList(4, a.length));
        if (maps.isEmpty()) {
            for (String m; (m = navs.next(true)) != null; ) {
                navs.make(programs, m, () -> hurry, () -> false);
            }
        } else {
            for (String m : maps) {
                navs.make(programs, m, () -> hurry, () -> false);
            }
        }
    }
}
