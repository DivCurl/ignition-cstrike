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
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.Stream;

/**
 * The gateway's matches. The server's modules are compiled once, on a thread of their own, the
 * first time a match is wanted ({@link #prepare}): a gateway nobody plays multiplayer on never
 * spends the time or memory. Then the same thread warms them up ({@link WarmUp}), while the first
 * match may already start. Matches are capped ({@link #maxMatches}); ended and idle ones are
 * removed every 30 s.
 */
public final class GameServers implements AutoCloseable {

    private final Supplier<Map<String, byte[]>> moduleBytes;
    private final Path gameData, matchesDir;
    private final Consumer<String> log;
    private final Map<String, GameServer> matches = new ConcurrentHashMap<>();
    private final ScheduledExecutorService reaper;
    private final SecureRandom random = new SecureRandom();
    private volatile Map<String, Linker.Library> programs;
    private volatile String status = "not started";
    private Thread preparing;
    private volatile int maxMatches = 4;
    private volatile boolean closed;
    /** The bots' navigation files, made on this gateway; null: the game data's only */
    private final NavFiles navs;

    /**
     * @param moduleBytes the server's modules by file name (read when first needed)
     * @param gameData the folder that holds cstrike/ and valve/
     * @param matchesDir the matches' work folders; anything left in it from before is deleted
     */
    public GameServers(Supplier<Map<String, byte[]>> moduleBytes, Path gameData, Path matchesDir, Consumer<String> log) throws IOException {
        this(moduleBytes, gameData, matchesDir, null, log);
    }

    /**
     * @param navDir the folder the bots' navigation files made on this gateway are kept in
     *     ({@link NavFiles}); null: none made, the game data's only
     */
    public GameServers(Supplier<Map<String, byte[]>> moduleBytes, Path gameData, Path matchesDir, Path navDir, Consumer<String> log)
            throws IOException {
        this.moduleBytes = moduleBytes;
        this.gameData = gameData;
        this.matchesDir = matchesDir;
        this.log = log;
        this.navs = navDir == null ? null : new NavFiles(navDir, gameData, matchesDir, log);
        if (Files.isDirectory(matchesDir)) {
            // A module that stopped a moment ago may still be deleting its own (a warm-up's
            // folder): what can't be walked now is left for the next start, never a failed start
            try (Stream<Path> s = Files.walk(matchesDir)) {
                s.sorted(Comparator.reverseOrder()).filter(p -> !p.equals(matchesDir)).forEach(p -> p.toFile().delete());
            } catch (IOException | java.io.UncheckedIOException e) {
                log.accept("game server: left part of the last matches' folders for later: " + e);
            }
        }
        Files.createDirectories(matchesDir);
        reaper = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "cstrike-matches");
            t.setDaemon(true);
            return t;
        });
        reaper.scheduleWithFixedDelay(this::reap, 30, 30, TimeUnit.SECONDS);
    }

    /** Starts compiling the server's modules, if not done or under way. */
    public synchronized void prepare() {
        if (closed || programs != null || preparing != null) {   // not after the gateway stopped it
            return;
        }
        status = "compiling the game server";
        preparing = new Thread(() -> {
            long t = System.nanoTime();
            try {
                Map<String, Linker.Library> p = CStrikeServer.programs(moduleBytes.get(), true, log);
                programs = p;
                status = "ready";
                log.accept(String.format("game server ready (compiled in %.1f s)", (System.nanoTime() - t) / 1e9));
                // Its code warm before players arrive: the gateway's other work first meanwhile
                if (WarmUp.seconds() > 0 && !closed) {
                    Thread.currentThread().setPriority(Thread.MIN_PRIORITY);
                    Thread.currentThread().setName("cstrike-server-warmup");
                    try {
                        WarmUp.run(p, gameData, matchesDir.resolve("warmup"), new GameServer.Options().map, navs, this::warmUpOver, log);
                    } catch (Throwable w) {   // the matches don't need it: they run, only colder
                        log.accept("game server warm-up failed: " + w);
                    }
                }
                // Then the bots' navigation files: the maps a bot match waits for, and (the admin's
                // setting) the others the maps still lack, one at a time, in the background
                if (navs != null && !closed) {
                    sayMissing(navs.background());
                    navs.start(p, this::peoplePlay);
                }
            } catch (Throwable e) {
                status = "failed: " + e;
                log.accept("game server failed to compile: " + e);
                synchronized (GameServers.this) {
                    preparing = null;   // a later request tries again
                }
            }
        }, "cstrike-server-compile");
        preparing.setDaemon(true);
        preparing.start();
    }

    /**
     * The warm-up ends when the gateway stops, and once a match has players: it is for the time
     * before they come (their browsers loading the map), not to compete with their game.
     */
    private boolean warmUpOver() {
        if (closed) {
            return true;
        }
        for (GameServer g : matches.values()) {
            if (g.players() > 0) {
                return true;
            }
        }
        return false;
    }

    /** People are in a match now (the navigation files wait, unless a match needs one). */
    private boolean peoplePlay() {
        for (GameServer g : matches.values()) {
            if (!g.ended() && g.players() > 0) {
                return true;
            }
        }
        return false;
    }

    /**
     * Admin Settings' "Learn maps for bots in the background" (off by default): whether the
     * navigation files no match waits for are made ahead of time. Turned off, the map being made
     * is finished and no other started.
     */
    public void learnMaps(boolean on) {
        if (navs == null || navs.background() == on) {
            return;
        }
        navs.background(on);
        if (programs != null) {   // before that, the compile's thread says it
            sayMissing(on);
        }
    }

    private void sayMissing(boolean on) {
        int missing = navs.missing();
        if (missing > 0) {
            log.accept("game server: " + missing + " maps without the bots' navigation files; "
                    + (on ? "making them in the background" : "each made when a bot match needs it"
                            + (navs.current().isEmpty() ? "" : " (" + navs.current() + " is finished first)")));
        }
    }

    /** The bots' navigation files (null: none made on this gateway). */
    public NavFiles navs() {
        return navs;
    }

    /** "ready", "compiling the game server", "not started" or "failed: ...". */
    public String status() {
        return status;
    }

    public boolean ready() {
        return programs != null;
    }

    public void maxMatches(int n) {
        maxMatches = Math.max(1, n);
    }

    /** Matches one address may host at once: half the cap (at least one), so one address can't fill it */
    public int perAddress() {
        return Math.max(1, maxMatches / 2);
    }

    public int maxMatches() {
        return maxMatches;
    }

    /** Starts a match. */
    public GameServer create(GameServer.Options options) throws IOException {
        if (closed) {
            throw new IllegalStateException("The gateway is stopping the game server.");
        }
        Map<String, Linker.Library> p = programs;
        if (p == null) {
            prepare();
            throw new IllegalStateException("The game server is getting ready (" + status + "); try again in a few seconds.");
        }
        synchronized (this) {
            if (closed) {
                throw new IllegalStateException("The gateway is stopping the game server.");
            }
            // An ended match counts until its thread has stopped: starting and ending matches in
            // a loop can't have more than maxMatches servers running at once
            matches.values().removeIf(g -> g.ended() && !g.threadAlive());
            if (matches.size() >= maxMatches) {
                throw new IllegalStateException("The gateway runs " + maxMatches + (maxMatches == 1 ? " match" : " matches")
                        + " at most; one has to end first.");
            }
            // One running match per browser, and a share of the cap per address, so neither one
            // browser nor one address (a script making up browsers) can hold every match
            if (options.hostAddress != null) {
                for (GameServer g : matches.values()) {
                    if (!g.ended() && options.host != null && options.host.equals(g.options().host)) {
                        throw new IllegalStateException("You already host a match: end it (under Matches) to start another.");
                    }
                }
                long fromAddress = matches.values().stream().filter(g -> !g.ended() && options.hostAddress.equals(g.options().hostAddress)).count();
                if (fromAddress >= perAddress()) {
                    throw new IllegalStateException("Your network already hosts " + fromAddress + " matches, as many as the gateway lets one address run;"
                            + " end one (under Matches) to start another.");
                }
            }
            byte[] b = new byte[6];
            random.nextBytes(b);
            StringBuilder id = new StringBuilder();
            for (byte x : b) {
                id.append(String.format("%02x", x & 255));
            }
            if (options.navs == null) {
                options.navs = navs;
            }
            GameServer g = new GameServer(id.toString(), p, gameData, matchesDir, options, log);
            matches.put(g.id(), g);
            log.accept("[match " + g.id() + "] started: " + options.map + ", " + options.maxPlayers + " slots, host " + options.hostName);
            return g;
        }
    }

    public GameServer find(String id) {
        return id == null ? null : matches.get(id);
    }

    /** The running matches, oldest first. */
    public List<GameServer> list() {
        List<GameServer> l = new ArrayList<>(matches.values());
        l.removeIf(GameServer::ended);
        return l;
    }

    private void reap() {
        long now = System.currentTimeMillis();
        matches.values().removeIf(g -> g.endIfIdle(now) && !g.threadAlive());
    }

    @Override
    public void close() {
        closed = true;
        if (navs != null) {
            navs.close();
        }
        synchronized (this) {
            if (preparing != null) {
                preparing.interrupt();   // a warm-up ends at once
            }
        }
        reaper.shutdownNow();
        synchronized (this) {
            for (GameServer g : matches.values()) {
                g.close();
            }
            matches.clear();
        }
        GameServer.Canary.stop();
    }
}
