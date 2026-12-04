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
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.stream.Stream;

/**
 * The game server's warm-up. The JVM runs the compiled modules' code in its bytecode interpreter
 * until the code has run often enough to be compiled to machine code, so the first players on a
 * freshly started gateway play on slow, still compiling code: their match's first minute hitches
 * (frames of 15-30 ms, and a stall of 170-230 ms as players join, against 2-3 ms and about 110 ms
 * once warm). The modules' classes are shared by every match, so this is once per gateway.
 *
 * <p>Right after the modules are compiled, a throwaway server runs on a thread of its own with
 * players of its own (the engine's {@code ignition_warmup}, sv_warmup.c): they join, play and
 * leave through the same code as a browser's players, while the server runs a frame every
 * millisecond (sys_ticrate 1000: ten times a match's frames, so the code runs often enough to be
 * compiled in the time) for {@link #seconds()}. Its network goes nowhere. It takes about one core
 * meanwhile and a server's memory (about 120 MB), given back at the end. It ends early when the
 * gateway stops, and once a match has a player ({@link GameServers}): run alongside real players
 * it made their next minute's frames worse. Measured in spike/route-c/warmup-notes.md: finished
 * before players come, a match starts as on a warm gateway; cut short by the first match's
 * players (who come within seconds), it still takes about a third off the first join's stall.
 */
public final class WarmUp {

    static final int PLAYERS = 8;

    /** How long a warm-up plays: -Dcstrike.warmupSeconds (default 20; 0: no warm-up, at most 120). */
    public static int seconds() {
        return Math.max(0, Math.min(120, Integer.getInteger("cstrike.warmupSeconds", 20)));
    }
    /**
     * Bots in the warm-up too (-Dcstrike.warmupBots, default 8; 0: none), when the map has its
     * navigation file: the fake players stay spectators, so without bots the bots' own code (their
     * thinking, their paths, buying, a round's start) would still be cold in the first bot match,
     * whose first minutes stalled for that. Never without the file: the bots would make one, which
     * takes minutes.
     */
    static int bots() {
        return Math.max(0, Math.min(16, Integer.getInteger("cstrike.warmupBots", 8)));
    }
    /** -Dcstrike.warmupTrace=true: each second's frame time and the engine's lines about its players, to the log. */
    static final boolean TRACE = Boolean.getBoolean("cstrike.warmupTrace");

    /** What a warm-up did, for the log. */
    public static final class Result {
        public long millis, frames;
        public double firstSecondMs, lastSecondMs;
        public int bots;
        public String summary = "", error;
        /** It stopped before its time (the gateway stopping, or players arriving) */
        public boolean cut;

        @Override
        public String toString() {
            if (error != null) {
                return "game server warm-up failed after " + millis / 1000 + " s: " + error;
            }
            if (cut && frames == 0) {
                return String.format(Locale.ROOT, "game server warm-up cut short after %.1f s, before its map was in", millis / 1000.0);
            }
            return String.format(Locale.ROOT, "game server warm-up " + (cut ? "cut short" : "done") + " after %.1f s: %d frames with %d players"
                    + (bots > 0 ? " and " + bots + " bots" : "") + ", "
                    + "%.2f ms a frame at first, %.2f ms at the end%s", millis / 1000.0, frames, PLAYERS, firstSecondMs, lastSecondMs,
                    summary.isEmpty() ? "" : " (" + summary + ")");
        }
    }

    /** Players came, or the gateway stops, before the warm-up's map was in: a cut, not a failure */
    private static final class CutBeforeMap extends Exception {
        CutBeforeMap() {
            super(null, null, false, false);
        }
    }

    private WarmUp() {
    }

    /**
     * Runs a warm-up on this thread.
     *
     * @param programs the compiled modules (shared with the matches: what gets warm)
     * @param gameData the folder that holds cstrike/ and valve/
     * @param workDir a folder of its own (deleted after)
     * @param map the map to play
     * @param navs the bots' navigation files made on this gateway (null: the game data's only)
     * @param stop true when the warm-up should end now (the gateway stops)
     * @param log the warm-up's own lines (the engine's are left out)
     */
    public static Result run(Map<String, Linker.Library> programs, Path gameData, Path workDir, String map, NavFiles navs,
                             BooleanSupplier stop, Consumer<String> log) {
        Result r = new Result();
        long t0 = System.nanoTime();
        List<String> lines = new ArrayList<>();
        CStrikeServer.Config cfg = new CStrikeServer.Config();
        cfg.gameData = gameData;
        cfg.workDir = workDir;
        cfg.console = line -> {
            String plain = line.replaceAll("\u001b\\[[0-9;]*m", "").trim();
            if (plain.contains("ignition_warmup")) {
                synchronized (lines) {
                    lines.add(plain);
                }
            }
            if (TRACE && (plain.contains("ignition_warmup") || plain.contains("Warmup") || plain.contains("rror") || plain.contains("WARN"))) {
                log.accept("  [engine] " + plain);
            }
        };
        cfg.net = ServerNet.NONE;
        cfg.args = List.of("-noip6", "+maxplayers", "16", "+sys_ticrate", "1000", "+sv_lan", "1", "+hostname", "warm-up",
                "+mp_fraglimit", "0", "+mp_timelimit", "0", "+map", map);
        CStrikeServer server = null;
        try {
            Files.createDirectories(workDir.resolve("cstrike"));
            Files.writeString(workDir.resolve("cstrike/mapcycle.txt"), map + "\n");
            GameServer.Options bots = new GameServer.Options();
            bots.map = map;
            bots.navs = navs;
            boolean nav = navs != null ? navs.ready(map) : Files.isRegularFile(gameData.resolve("cstrike/maps/" + map + ".nav"));
            bots.bots = nav ? bots() : 0;
            GameServer.writeBotFiles(workDir, gameData, bots);
            r.bots = bots.bots;
            server = new CStrikeServer(cfg, programs);
            server.start();
            long until = System.nanoTime() + 20_000_000_000L;   // the map's load
            while (!server.serverActive() && server.running() && !stop.getAsBoolean() && System.nanoTime() < until) {
                server.frame();
                Thread.sleep(1);
            }
            if (!server.serverActive()) {
                if (stop.getAsBoolean()) {
                    throw new CutBeforeMap();
                }
                throw new IllegalStateException(server.running() ? "the map didn't load" : "the server stopped");
            }
            server.command("ignition_warmup " + PLAYERS);
            if (r.bots > 0) {   // on both teams at once, so the game starts its rounds; no buying time to wait out
                server.command("mp_freezetime 0");
                server.command("bot_join_after_player 0");
                server.command("bot_chatter off");
                server.command("bot_quota_mode normal");
                server.command("bot_quota " + r.bots);
            }
            long start = System.nanoTime(), second = start, secondWork = 0, secondFrames = 0, secondMax = 0, next = start;
            long end = start + seconds() * 1_000_000_000L;
            while (server.running() && !stop.getAsBoolean() && System.nanoTime() < end) {
                long f = System.nanoTime();
                server.frame();
                long now = System.nanoTime();
                secondWork += now - f;
                secondMax = Math.max(secondMax, now - f);
                secondFrames++;
                r.frames++;
                if (now - second >= 1_000_000_000L) {
                    double ms = secondWork / 1e6 / secondFrames;
                    if (TRACE) {
                        log.accept(String.format(Locale.ROOT, "  %2d s: %.2f ms a frame, longest %.1f, %d frames", (now - start) / 1_000_000_000L,
                                ms, secondMax / 1e6, secondFrames));
                    }
                    if (r.firstSecondMs == 0) {
                        r.firstSecondMs = ms;
                    }
                    r.lastSecondMs = ms;
                    second = now;
                    secondWork = secondFrames = secondMax = 0;
                }
                // A frame a millisecond (behind: no catching up), the time between for the gateway
                next += 1_000_000L;
                long wait = next - System.nanoTime();
                if (wait > 0) {
                    java.util.concurrent.locks.LockSupport.parkNanos(wait);
                } else {
                    next = System.nanoTime();
                }
                if (Thread.interrupted()) {
                    throw new InterruptedException();
                }
            }
            r.cut = System.nanoTime() < end;
            if (secondFrames > 0 && r.firstSecondMs == 0) {   // cut within its first second
                r.firstSecondMs = r.lastSecondMs = secondWork / 1e6 / secondFrames;
            }
            server.command("ignition_warmup 0");
            server.frame();
            server.frame();   // its count printed
            synchronized (lines) {
                for (String l : lines) {
                    if (l.contains("ended:")) {
                        r.summary = l.substring(l.indexOf("ended:") + 6).trim();
                    }
                }
            }
        } catch (CutBeforeMap e) {
            r.cut = true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            if (stop.getAsBoolean()) {   // the gateway stopping it: a cut
                r.cut = true;
            } else {
                r.error = "interrupted";
            }
        } catch (Exception | LinkageError e) {
            if (stop.getAsBoolean()) {   // stopped (Chicory's code saw the interrupt): a cut
                r.cut = true;
            } else {
                r.error = String.valueOf(e);
            }
        } finally {
            if (server != null) {
                server.close();
            }
            deleteTree(workDir);
            r.millis = (System.nanoTime() - t0) / 1_000_000;
        }
        log.accept(r.toString());
        return r;
    }

    private static void deleteTree(Path dir) {
        if (!Files.exists(dir)) {
            return;
        }
        try (Stream<Path> s = Files.walk(dir)) {
            s.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
        } catch (IOException e) {
            // left for the next start's clean-up
        }
    }

    /**
     * A warm-up without a gateway, for measuring it.
     *
     * <pre>
     * java -cp ... com.cstrike.server.WarmUp MODULES GAMEDATA WORKDIR [MAP]
     * </pre>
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
        // CS_RUNS=2: again in the same JVM (warm: what's left is the work itself)
        for (int i = Integer.parseInt(System.getenv().getOrDefault("CS_RUNS", "1")); i > 0; i--) {
            run(programs, Path.of(a[1]).toAbsolutePath(), Path.of(a[2]).toAbsolutePath(), a.length > 3 ? a[3] : "de_dust2",
                    null, () -> false, System.out::println);
        }
    }
}
