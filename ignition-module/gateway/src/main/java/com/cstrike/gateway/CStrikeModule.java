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

package com.cstrike.gateway;

import com.cstrike.server.GameServers;
import com.cstrike.server.CStrikeServer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * The module's state on the gateway. Each player's browser runs the game; the matches' servers run
 * on the gateway. The gateway prepares and serves the game data packs, runs the matches, keeps each
 * signed-in player's settings (keys, mouse, video: the game's config files) and lists who is playing
 * (from the pages' heartbeats).
 *
 * Folder layout (user-lib/cstrike/): cstrike/ and valve/ the game data (copied in by the admin),
 * packs/ the built packs (one folder per data fingerprint), players/ each signed-in player's
 * settings (see Players), matches/ the running matches' work folders, navs/ the bots' navigation
 * files made from the maps on this gateway (see NavFiles).
 */
public final class CStrikeModule {

    private static final Logger logger = LoggerFactory.getLogger("CStrike.Module");

    /** Browser ids: the random id in the browser's cookie. */
    static final Pattern PLAYER_ID = Pattern.compile("^[a-f0-9]{32}$");
    /** Store keys: a signed-in player's folder, under user-lib/cstrike/. */
    static final Pattern STORE_KEY = Pattern.compile("^players/[a-f0-9]{32}$");
    /** What a play page's store request gets instead of a key: its player signed out (or in as someone else). */
    static final String SIGNED_OUT = "!signedout";
    /** A play page's id (game=): 32 hex digits, made by the page */
    static final Pattern GAME_ID = Pattern.compile("^[a-f0-9]{32}$");
    /** Files in one store: bytes are capped too, but empty files would cost nothing */
    static final int MAX_FILES = 100;
    /** Store paths: the game folder's config files the page syncs (keys, settings). */
    static final Pattern STORE_PATH = Pattern.compile("^[A-Za-z0-9_.-]{1,64}\\.cfg$");
    static final long MAX_PLAYER = 16L << 20;   // the default quota
    /** A player counts as playing for this long after a heartbeat; away after; dropped after an hour. */
    static final long PLAYING_MS = 15_000, DROP_MS = 3_600_000;
    static final int MAX_PLAYERS = 500;

    final File dir, dataDir, packDir, playerDir;
    final long started = System.currentTimeMillis();
    private final PackBuilder.Manifest manifest;
    private final Thread preparer;
    private final java.util.concurrent.ScheduledExecutorService chores;
    private volatile boolean running = true;

    /** "starting", "no data", "no game code", "waiting for data", "building packs", "ready", "error" */
    volatile String status = "starting";
    volatile String detail = "";
    volatile String fingerprint;
    volatile List<PackBuilder.Pack> packs = List.of();
    /** The optional pack of the HD models (cstrike_hd/), or null when the game data has none. */
    volatile PackBuilder.Pack hdPack;
    volatile PackBuilder builder;
    volatile int maps;

    /** What each player's page last reported (by browser id; key: whose settings it uses; name: "" anonymous). */
    static final class Player {
        final String id;
        /** match: the match it plays in ("" none) */
        volatile String name = "", map = "", status = "", key = "", match = "";
        /** fps: the browser's frame rate; ping: its round trip to the gateway, ms */
        volatile double fps, ping;
        volatile int stalls;   // freezes of 250 ms or more this page has seen
        volatile long dataBytes, last, since;
        /** Its page said it left (Leave, the game's Quit, the tab closed): no longer playing, at once */
        volatile boolean left;

        Player(String id) {
            this.id = id;
            this.since = System.currentTimeMillis();
        }

        /** Its page is open and playing: it reported lately and hasn't said it left. */
        boolean playing(long now) {
            return !left && now - last < PLAYING_MS;
        }
    }

    final Map<String, Player> players = new ConcurrentHashMap<>();
    /** Master and play passwords and the admin's settings (user-lib/cstrike-settings.properties). */
    final AccessControl access;
    /** Browsers' reports and diagnostics, packs served (user-lib/cstrike/metrics/). */
    final Metrics metrics;
    /** Multiplayer: the matches (user-lib/cstrike/matches/, their work folders). */
    private final GameServers games;
    /** WebSocket tickets (mp/ticket): one use each, for a minute. */
    private final Map<String, Ticket> tickets = new ConcurrentHashMap<>();
    private static final long TICKET_MS = 60_000L;
    private static final java.security.SecureRandom TICKET_RANDOM = new java.security.SecureRandom();

    /**
     * What a play page's WebSocket may join: a match, as a browser (its id: its address in the
     * match) with its player name. The WebSocket's path has none of the browser's cookies.
     */
    private static final java.util.regex.Pattern MATCH_EVENT =
            java.util.regex.Pattern.compile("\\[match [0-9a-f]+\\] (started|ended|failed|stall): ");

    static final class Ticket {
        final String match, browser, name;
        /** The address it was asked from (an IPv6 address by its /64), for the per-address cap */
        String address = "";
        /** The signed-in player's folder and sign-in name (their stats), or null and "" for an anonymous one */
        final String player, playerName;
        final long expires;

        Ticket(String match, String browser, String name, Players.Info me) {
            this.match = match;
            this.browser = browser;
            this.name = name;
            this.player = me == null ? null : me.folder;
            this.playerName = me == null ? "" : me.name;
            this.expires = System.currentTimeMillis() + TICKET_MS;
        }
    }
    /** Signed-in players (players/). */
    final Players accounts;
    /** Signed-in players' stats (players/FOLDER/stats.properties). */
    final Stats stats;
    /** The matches' events from their logs: stats, and the game event tags (GatewayHook adds those). */
    final MatchEvents events;
    /** Usage over time for the Metrics page, counts only (metrics/history/). */
    final History history;
    /** The admin's connection log (connections/, its settings in connection-log.properties). */
    final ConnectionLog connections;
    /** The game libraries, installed apart from the module (gamecode/). */
    final GameCode gameCode;

    CStrikeModule(File dir) throws Exception {
        this.dir = dir;
        this.dataDir = dir;
        this.packDir = new File(dir, "packs");
        this.playerDir = new File(dir, "players");
        Files.createDirectories(dir.toPath());
        Files.createDirectories(packDir.toPath());
        Files.createDirectories(playerDir.toPath());
        manifest = PackBuilder.Manifest.load();
        gameCode = new GameCode(dataDir.toPath());
        metrics = new Metrics(new File(dir, "metrics"));
        access = new AccessControl(new File(dir.getAbsoluteFile().getParentFile(), "cstrike-settings.properties"));
        games = new GameServers(() -> serverModules(gameCode), dataDir.toPath(), new File(dir, "matches").toPath(),
                new File(dir, "navs").toPath(), CStrikeModule::gameLog);
        games.maxMatches(access.getSettings().maxMatches);   // the admin's Matches at Once
        games.learnMaps(access.getSettings().learnMaps);     // and learning maps for bots (off by default)
        accounts = new Players(playerDir.toPath(), access);
        stats = new Stats(playerDir.toPath(), this::storeChanged);
        events = new MatchEvents(stats, games::list);
        UsageSource usage = new UsageSource(this);
        history = new History(new File(dir, "metrics/history"), usage, Pages::friendly);
        connections = new ConnectionLog(new File(dir, "connections"), new File(dir, "connection-log.properties"));
        connections.modes(usage::modeOf);
        removeStaleParts();
        preparer = new Thread(this::prepareLoop, "CStrike-packs");
        preparer.setDaemon(true);
        preparer.start();
        chores = java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "CStrike-players");
            t.setDaemon(true);
            return t;
        });
        chores.scheduleWithFixedDelay(this::minutely, 1, 1, java.util.concurrent.TimeUnit.MINUTES);
    }

    void shutdown() {
        running = false;
        preparer.interrupt();
        boolean matches = !games.list().isEmpty();
        games.close();   // each player is told why (the WebSocket closes with a reason)
        history.close();
        connections.close();   // what's open ends now
        events.close();   // the players' stats so far written
        stats.close();
        GameTags tags = events.tags();
        if (tags != null) {
            tags.close();
        }
        if (matches) {
            try {
                Thread.sleep(300);   // those close frames go out before the servlet is removed
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        chores.shutdownNow();
    }

    /**
     * The matches' log: their events (the server compiled, a match started, ended or failed) at
     * info, the engines' own consoles at debug.
     */
    private static void gameLog(String line) {
        MatchLog.accept(line);   // teams, bots and the score, for the start page
        MatchEvents.accept(line);   // stats and the game event tags
        // The gateway's own events only, at the start of the line: a player's chat reaches the
        // console too, and could otherwise read as one
        if (line.startsWith("game server") || MATCH_EVENT.matcher(line).lookingAt()) {
            logger.info("Counter-Strike: {}", line);
        } else {
            logger.debug("Counter-Strike: {}", line);
        }
    }

    GameServers games() {
        return games;
    }

    /** The game server's WebAssembly modules: the engine's from the jar (server/), the game code's from its folder. */
    static Map<String, byte[]> serverModules(GameCode gameCode) {
        Map<String, byte[]> m = new java.util.HashMap<>();
        for (String name : CStrikeServer.MODULES) {
            if (gameCode.has(name)) {
                byte[] b = gameCode.file(name);
                if (b == null) {
                    throw new IllegalStateException(String.valueOf(gameCode.problem()));
                }
                m.put(name, b);
                continue;
            }
            try (java.io.InputStream in = CStrikeModule.class.getResourceAsStream("/server/" + name)) {
                if (in == null) {
                    throw new IllegalStateException("the module's jar has no server/" + name);
                }
                m.put(name, in.readAllBytes());
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        }
        return m;
    }

    /** Tickets waiting at once: for one browser, from one address (a plant's NAT is many players), in all */
    static final int TICKETS_PER_BROWSER = 10, TICKETS_PER_ADDRESS = 50, MAX_TICKETS = 1000;

    /**
     * A ticket for a play page's WebSocket into a match (me: the signed-in player, or null; address:
     * where the request came from, ConnectionLog.addressKey). One page asking in a loop, or a
     * script making up browsers from one address, can't keep everyone else out.
     */
    synchronized String newTicket(String match, String browser, String name, Players.Info me, String address) {
        long now = System.currentTimeMillis();
        tickets.values().removeIf(t -> t.expires < now);
        int mine = 0, fromAddress = 0;
        for (Ticket t : tickets.values()) {
            mine += t.browser.equals(browser) ? 1 : 0;
            fromAddress += t.address.equals(address) ? 1 : 0;
        }
        if (tickets.size() >= MAX_TICKETS || mine >= TICKETS_PER_BROWSER || fromAddress >= TICKETS_PER_ADDRESS) {
            throw new IllegalStateException("too many tickets");
        }
        byte[] b = new byte[16];
        TICKET_RANDOM.nextBytes(b);
        String id = PackBuilder.hex(b);
        Ticket t = new Ticket(match, browser, name, me);
        t.address = address == null ? "" : address;
        tickets.put(id, t);
        return id;
    }

    /**
     * The browser may say it plays in the match: it holds a ticket into it (it's joining) or an
     * address in it (it joined). A page can't put itself in a match it has no place in.
     */
    boolean inMatch(String browser, String match) {
        if (match == null || match.isEmpty()) {
            return false;
        }
        com.cstrike.server.GameServer g = games.find(match);
        if (g == null || g.ended()) {
            return false;
        }
        if (g.hasBrowser(browser)) {
            return true;
        }
        long now = System.currentTimeMillis();
        for (Ticket t : tickets.values()) {
            if (t.browser.equals(browser) && t.match.equals(match) && t.expires >= now) {
                return true;
            }
        }
        return false;
    }

    /** The ticket, once (null if unknown or expired). */
    Ticket useTicket(String id) {
        Ticket t = id == null ? null : tickets.remove(id);
        return t == null || t.expires < System.currentTimeMillis() ? null : t;
    }

    /** Old bindings and players' reports go. */
    private void minutely() {
        // Throwable: an exception out of a scheduled task would stop it for good
        try {
            long now = System.currentTimeMillis();
            bindings.values().removeIf(b -> now - b.last > DROP_MS);
            players.values().removeIf(x -> x.last != 0 && now - x.last > DROP_MS);
            access.pruneAttempts();
        } catch (Throwable e) {
            logger.warn("Counter-Strike: player chores failed: {}", e.toString());
        }
    }

    /** Files went outside storePut and storeDelete: counted again. */
    void storeChanged() {
        storeDirty = true;   // no lock: it may be called anywhere; the next total counts again
    }

    /**
     * Folder of the packs being served, or null while none are ready. Packs of earlier data stay
     * served while new ones are built, and for {@link #PREVIOUS_MS} after (games already open).
     */
    File currentPacks() {
        String fp = fingerprint;
        return fp == null ? null : new File(packDir, fp);
    }

    /** The previous data's packs, still served to games that started on them, or null. */
    File previousPacks() {
        String fp = previous;
        return fp == null || System.currentTimeMillis() - switched > PREVIOUS_MS ? null : new File(packDir, fp);
    }

    static final long PREVIOUS_MS = 30 * 60_000;
    private volatile String previous;
    private volatile long switched;

    // ---------------------------------------------------------------- game data packs

    /**
     * Builds the packs when the data is there and has stopped changing, then keeps checking: data
     * copied in later, or changed, gets new packs without a restart.
     */
    private void prepareLoop() {
        String lastSeen = null;
        int failures = 0;   // builds failed in a row: each waits twice as long, to 8 minutes
        while (running) {
            try {
                PackBuilder b = new PackBuilder(dataDir, packDir, manifest);
                Map<String, File> files = b.index();
                if (!files.containsKey("cstrike/liblist.gam") || !files.containsKey("valve/liblist.gam")) {
                    if (!"no data".equals(status)) {
                        logger.info("Counter-Strike: no game data in {} (copy the cstrike and valve folders of a Counter-Strike install there)",
                                dataDir);
                    }
                    status = "no data";
                    detail = "Copy the cstrike and valve folders of your Counter-Strike install to user-lib/cstrike/ on the gateway";
                } else {
                    String fp = b.fingerprint(files);
                    boolean built = fp.equals(fingerprint) && ("ready".equals(status) || "no game code".equals(status));
                    if (!built) {
                        // Wait until a copy in progress has finished: the same fingerprint twice
                        if (!fp.equals(lastSeen)) {
                            status = "waiting for data";
                            detail = files.size() + " files so far";
                            lastSeen = fp;
                            sleep(5_000);
                            continue;
                        }
                        prepare(b, files, fp);
                    } else {
                        if (previous != null && previousPacks() == null) {
                            removeOldPacks();
                            previous = null;
                        }
                        gameCodeCheck();   // installed, replaced or removed since
                    }
                }
            } catch (InterruptedException e) {
                return;
            } catch (Exception | Error e) {   // an Error too (out of memory): the loop goes on
                status = "error";
                detail = String.valueOf(e.getMessage());
                logger.error("Counter-Strike: preparing the game data failed: {}", e.getMessage(), e);
            }
            failures = "error".equals(status) ? failures + 1 : 0;
            try {
                // A file that can't be read fails every build: not a full rebuild every minute
                sleep("ready".equals(status) ? 30_000 : "error".equals(status) ? 60_000L << Math.min(3, failures - 1) : 10_000);
            } catch (InterruptedException e) {
                return;
            }
        }
    }

    private void prepare(PackBuilder b, Map<String, File> files, String fp) throws Exception {
        File out = new File(packDir, fp);
        File index = new File(out, "index.json");
        maps = (int) files.keySet().stream()
                .filter(f -> f.startsWith("cstrike/maps/") && f.endsWith(".bsp") && f.indexOf('/', 13) < 0).count();
        long t0 = System.currentTimeMillis();
        List<PackBuilder.Pack> built;
        if (index.isFile()) {
            built = readPacks(out);
            logger.info("Counter-Strike: game data unchanged ({} files, {} maps); using the packs in {}", files.size(), maps, out);
        } else {
            status = "building packs";
            detail = files.size() + " files";
            builder = b;
            try {
                built = b.build(files, fp, Math.max(1, Runtime.getRuntime().availableProcessors() / 2));
            } finally {
                builder = null;
            }
            long size = built.stream().mapToLong(p -> p.size).sum();
            logger.info("Counter-Strike: built {} packs ({} MB) from {} files, {} maps in {} s", built.size(), size >> 20,
                    files.size(), maps, (System.currentTimeMillis() - t0) / 1000);
        }
        if (fingerprint != null && !fp.equals(fingerprint)) {
            previous = fingerprint;
            switched = System.currentTimeMillis();
        }
        PackBuilder.Pack hd = built.stream().filter(p -> p.name.equals(PackBuilder.HD)).findFirst().orElse(null);
        List<PackBuilder.Pack> main = new ArrayList<>(built);
        main.remove(hd);
        hdPack = hd;
        packs = List.copyOf(main);
        fingerprint = fp;
        status = "no game code";   // until the check below finds it
        removeOldPacks();
        gameCodeCheck();
    }

    /**
     * Ready once the packs are built and the game code (installed apart from the module) matches
     * this build; "no game code" with what's wrong otherwise.
     */
    private void gameCodeCheck() {
        String problem = gameCode.check();
        if (problem != null) {
            if (!"no game code".equals(status) || !problem.equals(detail)) {
                logger.info("Counter-Strike: {}", problem);
            }
            status = "no game code";
            detail = problem;
        } else if (!"ready".equals(status)) {
            status = "ready";
            detail = "";
            // The match server compiled and warmed up now, while nobody waits, rather than when the
            // first player hosts: that player's browser joins within seconds when its packs are
            // cached, which cut the warm-up short, so the first match (its bots most of all) ran on
            // cold code
            games.prepare();
        }
    }

    private List<PackBuilder.Pack> readPacks(File out) throws IOException {
        return PackBuilder.readIndex(Files.readString(new File(out, "index.json").toPath()));
    }

    /** Packs of earlier data: removed once the new ones are ready and the previous set's time is up. */
    private void removeOldPacks() {
        File prev = previousPacks();
        File[] old = packDir.listFiles(f -> f.isDirectory() && !f.getName().equals(fingerprint)
                && (prev == null || !f.getName().equals(prev.getName())));
        if (old == null) {
            return;
        }
        for (File d : old) {
            try (Stream<Path> walk = Files.walk(d.toPath())) {
                walk.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
                logger.info("Counter-Strike: removed old packs {}", d.getName());
            } catch (IOException e) {
                logger.warn("Counter-Strike: couldn't remove old packs {}: {}", d, e.getMessage());
            }
        }
    }

    long packBytes() {
        return packs.stream().mapToLong(p -> p.size).sum();
    }

    /** The packs a play page fetches (all but the idle ones, which nothing fetches, and the rest, read a file at a time). */
    long packBytesFetched() {
        return packs.stream().filter(p -> !manifest.idle.contains(p.name) && !manifest.demand.contains(p.name)).mapToLong(p -> p.size).sum();
    }

    private static void sleep(long ms) throws InterruptedException {
        Thread.sleep(ms);
    }

    // ---------------------------------------------------------------- settings

    /** A store's folder (created on first write): a store key, players/FOLDER. */
    File playerFolder(String key) {
        if (key == null || !STORE_KEY.matcher(key).matches()) {
            throw new IllegalArgumentException("not a store key");
        }
        return new File(dir, key);
    }

    static String keyOf(Players.Info me) {
        return "players/" + me.folder;
    }

    /** A play page's game and the store it was bound to at its first request. */
    private static final class Binding {
        final String key;
        volatile long last = System.currentTimeMillis();

        Binding(String key) {
            this.key = key;
        }
    }

    /** By game id (the play page's game=): kept while the page is used, an hour after. */
    private final Map<String, Binding> bindings = new ConcurrentHashMap<>();
    private static final int MAX_BINDINGS = 5000;

    /**
     * Whose store a request uses: the signed-in player's (an anonymous player's settings stay in
     * their browser). Without a game (the start page): the signed-in player's, else none (null). A
     * play page's game is bound at its first request to the player signed in then, and stays theirs:
     * once that browser is signed out, or in as someone else, the page gets {@link #SIGNED_OUT}, so
     * a running game never writes one player's settings over another's. Null when the request may
     * not use a store.
     */
    String storeFor(String game, Players.Info me) {
        if (game == null || game.isEmpty()) {
            return me != null ? keyOf(me) : null;
        }
        if (!GAME_ID.matcher(game).matches()) {
            return null;
        }
        Binding b = bindings.get(game);
        if (b != null) {
            b.last = System.currentTimeMillis();
            return me != null && b.key.equals(keyOf(me)) ? b.key : SIGNED_OUT;
        }
        if (me == null) {
            return SIGNED_OUT;
        }
        if (bindings.size() >= MAX_BINDINGS) {   // pages that invent games: the oldest go
            bindings.entrySet().stream().min(Comparator.comparingLong(e -> e.getValue().last))
                    .ifPresent(e -> bindings.remove(e.getKey()));
        }
        Binding was = bindings.putIfAbsent(game, new Binding(keyOf(me)));
        return was == null ? keyOf(me) : storeFor(game, me);   // bound meanwhile: as that
    }

    /** All the players' storage is used up. */
    boolean storeFull() throws IOException {
        synchronized (storeLock) {
            return storeTotal() >= ((long) access.getSettings().totalMb << 20);
        }
    }

    /** The player's stored files: path relative to the game folder -> file. */
    Map<String, File> storeList(String id) throws IOException {
        Map<String, File> out = new java.util.TreeMap<>();
        File root = playerFolder(id);
        if (!root.isDirectory()) {
            return out;
        }
        try (Stream<Path> walk = Files.walk(root.toPath())) {
            walk.filter(Files::isRegularFile).forEach(p -> {
                String rel = root.toPath().relativize(p).toString().replace('\\', '/');
                if (STORE_PATH.matcher(rel).matches()) {
                    out.put(rel, p.toFile());
                }
            });
        } catch (java.io.UncheckedIOException e) {
            // a game ending meanwhile: what was listed
        }
        return out;
    }

    long storeBytes(String id) throws IOException {
        return storeList(id).values().stream().mapToLong(File::length).sum();
    }

    /** The largest file the store takes (a config). */
    static long maxSize(String path) {
        return 1L << 20;
    }

    // Writes and deletes are serialized: the quotas are checked against what's on disk
    private final Object storeLock = new Object();
    // Bytes under players/: kept current by writes and deletes; counted again after storeChanged()
    private long storeTotal = -1;
    private volatile boolean storeDirty;

    private long storeTotal() throws IOException {
        if (storeDirty) {
            storeDirty = false;
            storeTotal = -1;
        }
        if (storeTotal < 0) {
            storeTotal = folderBytes(playerDir);
        }
        return storeTotal;
    }

    /** The bytes of the files in a folder: a file or folder deleted meanwhile counts as nothing, not the whole folder */
    private static long folderBytes(File d) throws IOException {
        if (!d.isDirectory()) {
            return 0;
        }
        long[] n = {0};
        Files.walkFileTree(d.toPath(), new java.nio.file.SimpleFileVisitor<Path>() {
            @Override
            public java.nio.file.FileVisitResult visitFile(Path f, java.nio.file.attribute.BasicFileAttributes a) {
                if (a.isRegularFile()) {
                    n[0] += a.size();
                }
                return java.nio.file.FileVisitResult.CONTINUE;
            }

            @Override
            public java.nio.file.FileVisitResult visitFileFailed(Path f, IOException e) {
                return java.nio.file.FileVisitResult.CONTINUE;
            }

            @Override
            public java.nio.file.FileVisitResult postVisitDirectory(Path dir, IOException e) {
                return java.nio.file.FileVisitResult.CONTINUE;
            }
        });
        return n[0];
    }

    /** For Admin Settings: signed-in players, and the MB their settings use. */
    long[] storeUse() throws IOException {
        long n = 0;
        File[] ds = playerDir.listFiles(f -> new File(f, Players.INFO).isFile());
        n = ds == null ? 0 : ds.length;
        synchronized (storeLock) {
            return new long[] {n, storeTotal() >> 20};
        }
    }

    /**
     * Writes a stored file (atomically). Returns null, or why not: "player" (over the player's
     * quota) or "gateway" (over the storage for all players).
     */
    String storePut(String id, String path, byte[] data) throws IOException {
        synchronized (storeLock) {
            File target = new File(playerFolder(id), path);
            boolean exists = target.isFile();
            long old = exists ? target.length() : 0;
            AccessControl.Settings st = access.getSettings();
            Map<String, File> mine = storeList(id);
            if (!exists && mine.size() >= MAX_FILES) {
                return "player";
            }
            if (mine.values().stream().mapToLong(File::length).sum() - old + data.length > ((long) st.storeMb << 20)) {
                return "player";
            }
            if (storeTotal() - old + data.length > ((long) st.totalMb << 20)) {
                return "gateway";
            }
            Files.createDirectories(target.getParentFile().toPath());
            Path tmp = Files.createTempFile(target.getParentFile().toPath(), target.getName() + ".", ".part");
            try {
                Files.write(tmp, data);
                Files.move(tmp, target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } finally {
                Files.deleteIfExists(tmp);
            }
            storeTotal += data.length - old;
            return null;
        }
    }

    void storeDelete(String id, String path) throws IOException {
        synchronized (storeLock) {
            File f = new File(playerFolder(id), path);
            long old = f.isFile() ? f.length() : 0;
            if (Files.deleteIfExists(f.toPath()) && storeTotal >= 0) {
                storeTotal -= old;
            }
        }
    }

    /** Removes temporary files a failed write left behind (at start). */
    private void removeStaleParts() {
        try (Stream<Path> walk = Files.walk(playerDir.toPath())) {
            walk.filter(f -> f.getFileName().toString().endsWith(".part") || f.getFileName().toString().endsWith(".tmp"))
                    .forEach(f -> f.toFile().delete());
        } catch (IOException | java.io.UncheckedIOException e) {
            logger.warn("Counter-Strike: couldn't clean up {}: {}", playerDir, e.getMessage());
        }
    }

    // A stored file's hash (the page compares them), cached by path, size and time
    private final Map<String, String> hashes = new ConcurrentHashMap<>();

    String storeHash(File f) throws IOException {
        String key = f.getPath() + "|" + f.length() + "|" + f.lastModified();
        String h = hashes.get(key);
        if (h == null) {
            if (hashes.size() > 20_000) {
                hashes.clear();
            }
            h = CStrikeServlet.fnv(Files.readAllBytes(f.toPath()));
            hashes.put(key, h);
        }
        return h;
    }

    // ---------------------------------------------------------------- players

    /**
     * A page's heartbeat (key: its store, "" anonymous; name: the player's name in the match; match:
     * the match it plays in; left: the page's last report, sent as it leaves the match or closes).
     * Returns true when another browser is playing as the same signed-in player right now: their
     * settings may overwrite each other.
     */
    boolean heartbeat(String id, String key, String name, String map, String state, double fps, long dataBytes, int stalls,
                      String match, double ping, boolean left) {
        if (players.size() >= MAX_PLAYERS && !players.containsKey(id)) {
            // Pages that invent ids: the oldest go, those in no match first (a page in a match has
            // a ticket or a place in it, which made-up ids don't)
            players.values().stream().min(Comparator.<Player>comparingInt(x -> x.match.isEmpty() ? 0 : 1).thenComparingLong(x -> x.last))
                    .ifPresent(x -> players.remove(x.id));
        }
        // A match the browser has no ticket or place in is not its own: the report stays, without
        // the match, and isn't counted as playing (the Players table, players at once, frame rates)
        if (!match.isEmpty() && !inMatch(id, match)) {
            match = "";
            if ("Playing".equals(state)) {
                state = "Joining";
            }
        }
        Player p = players.computeIfAbsent(id, Player::new);
        p.key = key;
        p.name = name;
        p.map = map;
        p.status = left ? "Left" : state;
        p.fps = left ? 0 : fps;
        p.dataBytes = dataBytes;
        p.stalls = stalls;
        p.match = left ? "" : match;
        p.ping = left ? 0 : ping;
        p.left = left;
        p.last = System.currentTimeMillis();
        if (!left && "Playing".equals(state) && !match.isEmpty()) {
            history.fps(fps);   // the Metrics page's frame rates: pages in the game only, not loading
        }
        long now = p.last;
        players.values().removeIf(x -> now - x.last > DROP_MS);
        return !left && !key.isEmpty() && players.values().stream().anyMatch(o -> o != p && key.equals(o.key) && o.playing(now));
    }
}
