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

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Signed-in players' stats across matches, kept in each player's folder as {@value #FILE}: kills,
 * deaths and headshots against people, kills of and deaths to bots apart (bots would otherwise make
 * a K/D of anything), suicides, team kills, rounds won and lost, bombs planted and defused,
 * hostages rescued, matches and time played, and the last {@value #RECENT} matches. Anonymous
 * players keep nothing. {@link MatchEvents} counts a match's events per player and hands the
 * counts over at each round's end, when the player leaves and when the match ends: files are
 * written on a thread of their own, never the match's.
 * <p>
 * A player may show up on the leaderboard (off until the player turns it on, on the start page).
 */
final class Stats {

    private static final Logger logger = LoggerFactory.getLogger("CStrike.Stats");

    static final String FILE = "stats.properties";
    /** Matches kept in a player's file */
    static final int RECENT = 20;
    /** Rows on the leaderboard */
    static final int TOP = 10;
    private static final long BOARD_MS = 30_000;

    /** What's counted. */
    static final class Counts {
        static final String[] KEYS = {"kills", "deaths", "headshots", "botKills", "botDeaths", "suicides", "teamKills",
                "roundsWon", "roundsLost", "bombsPlanted", "bombsDefused", "hostagesRescued", "matches", "seconds"};
        final long[] v = new long[KEYS.length];

        static int index(String key) {
            for (int i = 0; i < KEYS.length; i++) {
                if (KEYS[i].equals(key)) {
                    return i;
                }
            }
            throw new IllegalArgumentException(key);
        }

        static final int KILLS = 0, DEATHS = 1, HEADSHOTS = 2, BOT_KILLS = 3, BOT_DEATHS = 4, SUICIDES = 5, TEAM_KILLS = 6,
                ROUNDS_WON = 7, ROUNDS_LOST = 8, PLANTED = 9, DEFUSED = 10, RESCUED = 11, MATCHES = 12, SECONDS = 13;

        long get(int i) {
            return v[i];
        }

        void add(int i, long n) {
            v[i] += n;
        }

        Counts copy() {
            Counts c = new Counts();
            System.arraycopy(v, 0, c.v, 0, v.length);
            return c;
        }

        Counts minus(Counts o) {
            Counts c = new Counts();
            for (int i = 0; i < v.length; i++) {
                c.v[i] = v[i] - o.v[i];
            }
            return c;
        }

        boolean isZero() {
            for (long x : v) {
                if (x != 0) {
                    return false;
                }
            }
            return true;
        }

        void read(Properties p, String prefix) {
            for (int i = 0; i < KEYS.length; i++) {
                v[i] = Math.max(0, parse(p.getProperty(prefix + KEYS[i])));
            }
        }

        void write(Properties p, String prefix) {
            for (int i = 0; i < KEYS.length; i++) {
                p.setProperty(prefix + KEYS[i], Long.toString(v[i]));
            }
        }

        /** The counts as JSON fields (no braces). */
        String json() {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < KEYS.length; i++) {
                sb.append(i > 0 ? "," : "").append('"').append(KEYS[i]).append("\":").append(v[i]);
            }
            return sb.toString();
        }
    }

    /**
     * One signed-in player's part in one match, counted by MatchEvents on the match's thread. What
     * was already written is kept, so each save adds only what came since.
     */
    static final class Session {
        final String folder, match;
        volatile String map;
        final long started = System.currentTimeMillis();
        final Counts total = new Counts();
        private Counts saved = new Counts();

        Session(String folder, String match, String map) {
            this.folder = folder;
            this.match = match;
            this.map = map == null ? "" : map;
        }
    }

    /** A player's file, read. */
    static final class Record {
        final Counts totals = new Counts();
        boolean leaderboard;
        long updated;
        /** Newest first: match id, map, started (ms), and that match's counts */
        final List<Recent> recent = new ArrayList<>();
    }

    static final class Recent {
        String match = "", map = "";
        long started;
        final Counts counts = new Counts();
    }

    private final Path root;
    private final Runnable changed;
    private final ExecutorService writer = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "CStrike-stats");
        t.setDaemon(true);
        return t;
    });
    private volatile List<String[]> board;
    private volatile long boardAt;

    /** root: the players' folders; changed: told after a write (the storage total counts again). */
    Stats(Path root, Runnable changed) {
        this.root = root;
        this.changed = changed;
    }

    void close() {
        writer.shutdown();
        try {
            writer.awaitTermination(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** Writes what the session counted since its last save (from the match's thread: returns at once). */
    void save(Session s) {
        Counts delta;
        synchronized (s) {
            delta = s.total.minus(s.saved);
            if (delta.isZero()) {
                return;
            }
            s.saved = s.total.copy();
        }
        Counts match = s.total.copy();
        String map = s.map;
        try {
            writer.execute(() -> merge(s.folder, s.match, map, s.started, delta, match));
        } catch (java.util.concurrent.RejectedExecutionException e) {
            merge(s.folder, s.match, map, s.started, delta, match);   // shutting down: written now
        }
    }

    private void merge(String folder, String matchId, String map, long started, Counts delta, Counts match) {
        try {
            Path dir = folder(folder);
            if (dir == null || !Files.isRegularFile(dir.resolve(Players.INFO))) {
                return;   // the player's folder went (deleted by the admin): nothing to keep
            }
            Record r = read(dir);
            for (int i = 0; i < Counts.KEYS.length; i++) {
                r.totals.add(i, delta.get(i));
            }
            Recent e = null;
            for (Recent x : r.recent) {
                if (x.match.equals(matchId)) {
                    e = x;
                }
            }
            if (e == null) {
                e = new Recent();
                e.match = matchId;
                r.recent.add(0, e);
            }
            e.map = map;
            e.started = started;
            System.arraycopy(match.v, 0, e.counts.v, 0, match.v.length);
            r.recent.sort(Comparator.comparingLong((Recent x) -> x.started).reversed());
            while (r.recent.size() > RECENT) {
                r.recent.remove(r.recent.size() - 1);
            }
            r.updated = System.currentTimeMillis();
            write(dir, r);
        } catch (IOException | RuntimeException e) {
            logger.warn("Counter-Strike: could not save stats for player folder {}: {}", folder, e.toString());
        }
    }

    /** The player's file (empty counts when there's none). */
    Record read(String folder) {
        Path dir = folder(folder);
        return dir == null ? new Record() : read(dir);
    }

    /** Shows the player on the leaderboard, or not. */
    void setLeaderboard(String folder, boolean on) throws Exception {
        writer.submit(() -> {
            Path dir = folder(folder);
            if (dir == null || !Files.isRegularFile(dir.resolve(Players.INFO))) {
                return null;
            }
            Record r = read(dir);
            r.leaderboard = on;
            write(dir, r);
            return null;
        }).get(10, TimeUnit.SECONDS);
        board = null;
    }

    /**
     * The leaderboard: players who chose to be on it, by kills (of people), then K/D. Each row:
     * folder, name, kills, deaths, headshots, bot kills, matches. Read again at most every 30 s.
     */
    List<String[]> leaderboard() {
        List<String[]> b = board;
        if (b != null && System.currentTimeMillis() - boardAt < BOARD_MS) {
            return b;
        }
        List<Object[]> rows = new ArrayList<>();
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(root)) {
            for (Path dir : ds) {
                if (!Files.isRegularFile(dir.resolve(FILE))) {
                    continue;
                }
                Record r = read(dir);
                if (!r.leaderboard || r.totals.get(Counts.MATCHES) == 0) {
                    continue;
                }
                rows.add(new Object[] {dir.getFileName().toString(), name(dir), r.totals});
            }
        } catch (IOException e) {
            logger.warn("Counter-Strike: could not read the players for the leaderboard: {}", e.getMessage());
        }
        rows.sort((x, y) -> {
            Counts a = (Counts) x[2], c = (Counts) y[2];
            int k = Long.compare(c.get(Counts.KILLS), a.get(Counts.KILLS));
            return k != 0 ? k : Double.compare(kd(c), kd(a));
        });
        List<String[]> out = new ArrayList<>();
        for (Object[] row : rows.subList(0, Math.min(TOP, rows.size()))) {
            Counts c = (Counts) row[2];
            out.add(new String[] {(String) row[0], (String) row[1], Long.toString(c.get(Counts.KILLS)),
                    Long.toString(c.get(Counts.DEATHS)), Long.toString(c.get(Counts.HEADSHOTS)),
                    Long.toString(c.get(Counts.BOT_KILLS)), Long.toString(c.get(Counts.MATCHES))});
        }
        board = out;
        boardAt = System.currentTimeMillis();
        return out;
    }

    static double kd(Counts c) {
        long d = c.get(Counts.DEATHS);
        return d == 0 ? c.get(Counts.KILLS) : (double) c.get(Counts.KILLS) / d;
    }

    // ---------------------------------------------------------------- files

    private Path folder(String folder) {
        return folder != null && Players.ID.matcher(folder).matches() ? root.resolve(folder) : null;
    }

    private static String name(Path dir) {
        Properties p = new Properties();
        try (InputStream in = Files.newInputStream(dir.resolve(Players.INFO))) {
            p.load(in);
        } catch (IOException | IllegalArgumentException e) {
            return "Player";
        }
        return p.getProperty("name", "Player");
    }

    private static Record read(Path dir) {
        Record r = new Record();
        Path f = dir.resolve(FILE);
        if (!Files.isRegularFile(f)) {
            return r;
        }
        Properties p = new Properties();
        try (InputStream in = Files.newInputStream(f)) {
            p.load(in);
        } catch (IOException | IllegalArgumentException e) {
            logger.warn("Counter-Strike: could not read {}: {}", f, e.getMessage());
            return r;
        }
        r.totals.read(p, "");
        r.leaderboard = Boolean.parseBoolean(p.getProperty("leaderboard", "false"));
        r.updated = parse(p.getProperty("updated"));
        for (int i = 0; i < RECENT; i++) {
            String id = p.getProperty("recent." + i + ".match");
            if (id == null) {
                break;
            }
            Recent e = new Recent();
            e.match = id;
            e.map = p.getProperty("recent." + i + ".map", "");
            e.started = parse(p.getProperty("recent." + i + ".started"));
            e.counts.read(p, "recent." + i + ".");
            r.recent.add(e);
        }
        return r;
    }

    private void write(Path dir, Record r) throws IOException {
        Properties p = new Properties();
        r.totals.write(p, "");
        p.setProperty("leaderboard", Boolean.toString(r.leaderboard));
        p.setProperty("updated", Long.toString(r.updated));
        for (int i = 0; i < r.recent.size(); i++) {
            Recent e = r.recent.get(i);
            p.setProperty("recent." + i + ".match", e.match);
            p.setProperty("recent." + i + ".map", e.map);
            p.setProperty("recent." + i + ".started", Long.toString(e.started));
            e.counts.write(p, "recent." + i + ".");
        }
        Path f = dir.resolve(FILE);
        Path tmp = dir.resolve(FILE + ".tmp");
        try (OutputStream out = Files.newOutputStream(tmp)) {
            p.store(out, "Ignition Counter-Strike: this player's stats (kills, deaths and headshots are against people; bots counted apart)");
        }
        Files.move(tmp, f, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        changed.run();
    }

    private static long parse(String s) {
        try {
            return s == null ? 0 : Long.parseLong(s.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
