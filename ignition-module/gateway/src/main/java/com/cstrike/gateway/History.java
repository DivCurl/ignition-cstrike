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

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.LongSupplier;

/**
 * Usage over time, for the Metrics page: counts only (no names, no addresses, no per-player rows).
 * <p>
 * A reading every 10 seconds from the module's own state ({@link Source}) is folded into the
 * minute; a row a minute goes to {@code minutes.jsonl} (kept 48 hours). At each quarter hour the
 * minute rows roll up into a row in {@code quarters.jsonl} (kept 30 days), at local midnight the
 * day's quarter rows into a row in {@code days.jsonl} (kept 2 years). Peaks stay peaks, CPU is
 * averaged, stalls, garbage collection and player minutes are summed, and the frame rate
 * histograms are merged, so a year's median frame rate is a real median. Games and sessions that
 * ended are counted in the quarter they ended in ({@code ended}: each map's games and minutes,
 * games by mode, session lengths in 13 buckets); those of quarters not rolled up yet are kept in
 * {@code today.json}, rewritten every 5 minutes. A file is rewritten (to a temporary file, then
 * moved over) when it's 25% past its rows; the folder is capped at {@link #CAP} bytes, the oldest
 * rows going first. Rows are stamped in UTC seconds; a row older than the last (the clock went
 * back) is dropped; days follow the gateway's time zone.
 */
final class History implements AutoCloseable {

    private static final Logger logger = LoggerFactory.getLogger("CStrike.History");

    static final long CAP = 4L << 20;
    static final int READ_SECONDS = 10;
    static final long MINUTE = 60, QUARTER = 900, HOUR = 3600, DAY = 86400;
    static final String[] FILES = {"minutes.jsonl", "quarters.jsonl", "days.jsonl"};
    static final long[] KEEP = {48 * HOUR, 30 * DAY, 730 * DAY};
    static final int[] KEEP_ROWS = {2880, 2880, 730};
    static final String PENDING = "today.json";
    /** Frame rates in 5 fps bins, the last from 300 up */
    static final int FPS_BIN = 5, FPS_TOP = 300;
    /** Session lengths' fine buckets: upper edges in minutes (13 buckets, the last open) */
    static final int[] SESSION_EDGES = {2, 5, 10, 15, 20, 30, 45, 60, 90, 120, 180, 240};

    /** What the module knows now: read every 10 seconds. */
    interface Source {
        /** A reading; the source may report games and sessions that ended (gameEnded, sessionEnded) meanwhile. */
        Reading read(long nowMs, History h);
    }

    static final class Reading {
        /** Players at once */
        int players;
        /** Games at once by mode ("match", "practice") */
        Map<String, Integer> modes = new TreeMap<>();
        /** The game servers' CPU, percent of all the gateway's cores */
        double servers;
        /** Stalls on the game servers since the last reading */
        long stalls;

        int games() {
            return modes.values().stream().mapToInt(Integer::intValue).sum();
        }
    }

    // ---------------------------------------------------------------- rows

    /** A row of any tier (a minute, a quarter hour, a day); quarter and day rows also count what ended in them. */
    static final class Row {
        long t;
        /** Minutes read into it (the weight of its averages) */
        int n;
        int p, g, heap, heapMax;
        Map<String, Integer> m = new TreeMap<>();
        double pm, cpu, srv;
        long gcMs, st;
        TreeMap<Integer, Long> fps = new TreeMap<>();
        // what ended in it
        Map<String, long[]> maps = new TreeMap<>();   // map -> {games, minutes}
        Map<String, Integer> ends = new TreeMap<>();   // games by mode
        long[] sess = new long[SESSION_EDGES.length + 1];
        long sessMin, sessMax;

        Row(long t) {
            this.t = t;
        }

        boolean hasEnded() {
            if (!maps.isEmpty() || !ends.isEmpty()) {
                return true;
            }
            for (long s : sess) {
                if (s > 0) {
                    return true;
                }
            }
            return false;
        }

        long sessions() {
            long n = 0;
            for (long s : sess) {
                n += s;
            }
            return n;
        }

        /** Adds another row's readings: peaks stay peaks, CPU averaged by minutes, the rest summed or merged. */
        void merge(Row o) {
            p = Math.max(p, o.p);
            g = Math.max(g, o.g);
            for (Map.Entry<String, Integer> e : o.m.entrySet()) {
                m.merge(e.getKey(), e.getValue(), Math::max);
            }
            int nn = n + o.n;
            if (nn > 0) {
                cpu = (cpu * n + o.cpu * o.n) / nn;
                srv = (srv * n + o.srv * o.n) / nn;
            }
            n = nn;
            pm += o.pm;
            heap = Math.max(heap, o.heap);
            heapMax = Math.max(heapMax, o.heapMax);
            gcMs += o.gcMs;
            st += o.st;
            for (Map.Entry<Integer, Long> e : o.fps.entrySet()) {
                fps.merge(e.getKey(), e.getValue(), Long::sum);
            }
            mergeEnded(o);
        }

        void mergeEnded(Row o) {
            for (Map.Entry<String, long[]> e : o.maps.entrySet()) {
                long[] a = maps.computeIfAbsent(e.getKey(), k -> new long[2]);
                a[0] += e.getValue()[0];
                a[1] += e.getValue()[1];
            }
            for (Map.Entry<String, Integer> e : o.ends.entrySet()) {
                ends.merge(e.getKey(), e.getValue(), Integer::sum);
            }
            for (int i = 0; i < sess.length; i++) {
                sess[i] += o.sess[i];
            }
            sessMin += o.sessMin;
            sessMax = Math.max(sessMax, o.sessMax);
        }

        String json() {
            StringBuilder b = new StringBuilder(200).append("{\"t\":").append(t);
            if (n != 1) {
                b.append(",\"n\":").append(n);
            }
            b.append(",\"p\":").append(p).append(",\"g\":").append(g);
            if (!m.isEmpty()) {
                b.append(",\"m\":").append(ints(m));
            }
            b.append(",\"pm\":").append(num(pm)).append(",\"cpu\":").append(num(cpu)).append(",\"srv\":").append(num(srv))
                    .append(",\"heap\":").append(heap).append(",\"heapMax\":").append(heapMax)
                    .append(",\"gcMs\":").append(gcMs).append(",\"st\":").append(st);
            if (!fps.isEmpty()) {
                b.append(",\"fps\":{");
                boolean first = true;
                for (Map.Entry<Integer, Long> e : fps.entrySet()) {
                    b.append(first ? "" : ",").append('"').append(e.getKey()).append("\":").append(e.getValue());
                    first = false;
                }
                b.append('}');
            }
            if (hasEnded()) {
                b.append(",\"ended\":").append(endedJson());
            }
            return b.append('}').toString();
        }

        String endedJson() {
            StringBuilder b = new StringBuilder("{\"maps\":{");
            boolean first = true;
            for (Map.Entry<String, long[]> e : maps.entrySet()) {
                b.append(first ? "" : ",").append(Json.string(e.getKey())).append(":[").append(e.getValue()[0]).append(',')
                        .append(e.getValue()[1]).append(']');
                first = false;
            }
            b.append("},\"modes\":").append(ints(ends)).append(",\"sess\":[");
            for (int i = 0; i < sess.length; i++) {
                b.append(i > 0 ? "," : "").append(sess[i]);
            }
            return b.append("],\"sessMin\":").append(sessMin).append(",\"sessMax\":").append(sessMax).append('}').toString();
        }

        @SuppressWarnings("unchecked")
        static Row parse(Map<String, Object> o) {
            Row r = new Row(lng(o.get("t")));
            r.n = o.containsKey("n") ? (int) lng(o.get("n")) : 1;
            r.p = (int) lng(o.get("p"));
            r.g = (int) lng(o.get("g"));
            if (o.get("m") instanceof Map) {
                for (Map.Entry<String, Object> e : ((Map<String, Object>) o.get("m")).entrySet()) {
                    r.m.put(e.getKey(), (int) lng(e.getValue()));
                }
            }
            r.pm = dbl(o.get("pm"));
            r.cpu = dbl(o.get("cpu"));
            r.srv = dbl(o.get("srv"));
            r.heap = (int) lng(o.get("heap"));
            r.heapMax = (int) lng(o.get("heapMax"));
            r.gcMs = lng(o.get("gcMs"));
            r.st = lng(o.get("st"));
            if (o.get("fps") instanceof Map) {
                for (Map.Entry<String, Object> e : ((Map<String, Object>) o.get("fps")).entrySet()) {
                    try {
                        r.fps.put(Integer.parseInt(e.getKey()), lng(e.getValue()));
                    } catch (NumberFormatException x) {
                        // not a bin
                    }
                }
            }
            if (o.get("ended") instanceof Map) {
                r.parseEnded((Map<String, Object>) o.get("ended"));
            }
            return r;
        }

        @SuppressWarnings("unchecked")
        void parseEnded(Map<String, Object> e) {
            if (e.get("maps") instanceof Map) {
                for (Map.Entry<String, Object> x : ((Map<String, Object>) e.get("maps")).entrySet()) {
                    if (x.getValue() instanceof List && ((List<Object>) x.getValue()).size() == 2) {
                        List<Object> l = (List<Object>) x.getValue();
                        maps.put(x.getKey(), new long[] {lng(l.get(0)), lng(l.get(1))});
                    }
                }
            }
            if (e.get("modes") instanceof Map) {
                for (Map.Entry<String, Object> x : ((Map<String, Object>) e.get("modes")).entrySet()) {
                    ends.put(x.getKey(), (int) lng(x.getValue()));
                }
            }
            if (e.get("sess") instanceof List) {
                List<Object> l = (List<Object>) e.get("sess");
                for (int i = 0; i < Math.min(l.size(), sess.length); i++) {
                    sess[i] = lng(l.get(i));
                }
            }
            sessMin = lng(e.get("sessMin"));
            sessMax = lng(e.get("sessMax"));
        }
    }

    // ---------------------------------------------------------------- state

    private final File dir;
    private final Source source;
    private final ZoneId zone;
    private final LongSupplier clock;
    private final long cap;
    private final ScheduledExecutorService timer;
    /** Map titles for the page ("de_dust2" -> "Dust II"), "" when none */
    private final Function<String, String> titles;

    @SuppressWarnings("unchecked")
    private final List<Row>[] tiers = new List[] {new ArrayList<Row>(), new ArrayList<Row>(), new ArrayList<Row>()};
    private final int[] lines = new int[3];
    private final long[] bytes = new long[4];
    private final OutputStream[] out = new OutputStream[3];
    /** What ended in quarters not rolled up yet, by quarter */
    private final TreeMap<Long, Row> pending = new TreeMap<>();
    private TreeMap<Integer, Long> fpsNow = new TreeMap<>();

    /** The minute being read */
    private long minuteT = -1;
    private int reads, pMax, gMax, heapPeak;
    private double pSum, srvSum;
    private long stalls;
    private Map<String, Integer> modesMax = new TreeMap<>();
    private long cpuNanos = -1, wallNanos, gcTotal = -1;
    private volatile Reading last = new Reading();
    private boolean closed;

    /** On the gateway: the real clock, the gateway's time zone, read every 10 seconds. */
    History(File dir, Source source, Function<String, String> titles) {
        this(dir, source, titles, ZoneId.systemDefault(), System::currentTimeMillis, CAP, true);
    }

    /** For tests: a clock and a cap of their own, and no timer (they call {@link #tick}). */
    History(File dir, Source source, Function<String, String> titles, ZoneId zone, LongSupplier clock, long cap, boolean timed) {
        this.dir = dir;
        this.source = source;
        this.titles = titles;
        this.zone = zone;
        this.clock = clock;
        this.cap = cap;
        try {
            Files.createDirectories(dir.toPath());
        } catch (IOException e) {
            logger.warn("Counter-Strike: no metrics history folder {}: {}", dir, e.getMessage());
        }
        processCpu();   // the baselines: the first minute counts from here
        gcDelta();
        synchronized (this) {
            load();
            long now = clock.getAsLong() / 1000;
            rollUp(now);
            for (int i = 0; i < 3; i++) {
                compact(i, now, false);
            }
            enforceCap();
        }
        if (timed) {
            timer = Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "CStrike-history");
                t.setDaemon(true);
                return t;
            });
            timer.scheduleAtFixedRate(() -> {
                try {   // an exception out of a scheduled task would stop it for good
                    tick(this.clock.getAsLong());
                } catch (Throwable e) {
                    logger.warn("Counter-Strike: metrics history reading failed: {}", e.toString());
                }
            }, READ_SECONDS, READ_SECONDS, TimeUnit.SECONDS);
        } else {
            timer = null;
        }
    }

    // ---------------------------------------------------------------- readings

    /** A play page's frame rate (from its heartbeat, every 5 s while it plays). */
    void fps(double fps) {
        if (!(fps > 0) || Double.isInfinite(fps)) {
            return;
        }
        int bin = Math.min(FPS_TOP, (int) (fps / FPS_BIN) * FPS_BIN);
        synchronized (this) {
            fpsNow.merge(bin, 1L, Long::sum);
        }
    }

    /** A game ended: its map (from the gateway's own list), the minutes someone played in it, its mode. */
    synchronized void gameEnded(String map, long minutes, String mode) {
        Row r = pendingFor(clock.getAsLong() / 1000);
        long[] a = r.maps.computeIfAbsent(map, k -> new long[2]);
        a[0]++;
        a[1] += Math.max(0, minutes);
        r.ends.merge(mode, 1, Integer::sum);
    }

    /** A player's session ended (a play page, start to finish), minutes long. */
    synchronized void sessionEnded(double minutes) {
        Row r = pendingFor(clock.getAsLong() / 1000);
        double mins = Math.max(0, minutes);
        int b = 0;
        while (b < SESSION_EDGES.length && mins >= SESSION_EDGES[b]) {
            b++;
        }
        r.sess[b]++;
        r.sessMin += Math.round(mins);
        r.sessMax = Math.max(r.sessMax, Math.round(mins));
    }

    private Row pendingFor(long now) {
        long q = floor(now, QUARTER);
        List<Row> qs = tiers[1];
        if (!qs.isEmpty() && q <= qs.get(qs.size() - 1).t) {
            q = qs.get(qs.size() - 1).t + QUARTER;   // that quarter is written: the next one
        }
        return pending.computeIfAbsent(q, Row::new);
    }

    /** A reading (every 10 seconds); a minute's row is written at the first reading of the next. */
    synchronized void tick(long nowMs) {
        if (closed) {
            return;
        }
        long now = nowMs / 1000;
        long minute = floor(now, MINUTE);
        if (minuteT >= 0 && minute != minuteT) {
            finishMinute(now);
        }
        if (minuteT < 0) {
            minuteT = minute;
        }
        Reading r = source.read(nowMs, this);
        last = r;
        reads++;
        pMax = Math.max(pMax, r.players);
        gMax = Math.max(gMax, r.games());
        pSum += r.players;
        srvSum += r.servers;
        stalls += r.stalls;
        for (Map.Entry<String, Integer> e : r.modes.entrySet()) {
            modesMax.merge(e.getKey(), e.getValue(), Math::max);
        }
        Runtime rt = Runtime.getRuntime();
        heapPeak = Math.max(heapPeak, (int) ((rt.totalMemory() - rt.freeMemory()) >> 20));
    }

    /** The last reading (games running now, by mode). */
    Reading last() {
        return last;
    }

    private void finishMinute(long now) {
        Row r = new Row(minuteT);
        r.n = 1;
        r.p = pMax;
        r.g = gMax;
        r.m = modesMax;
        r.pm = reads == 0 ? 0 : pSum / reads;
        r.srv = reads == 0 ? 0 : srvSum / reads;
        r.cpu = processCpu();
        r.heap = heapPeak;
        r.heapMax = (int) (Runtime.getRuntime().maxMemory() >> 20);
        r.gcMs = gcDelta();
        r.st = stalls;
        r.fps = fpsNow;
        fpsNow = new TreeMap<>();
        minuteT = -1;
        reads = pMax = gMax = heapPeak = 0;
        pSum = srvSum = 0;
        stalls = 0;
        modesMax = new TreeMap<>();
        List<Row> mins = tiers[0];
        if (!mins.isEmpty() && r.t <= mins.get(mins.size() - 1).t) {
            return;   // the clock went back: dropped
        }
        append(0, r);
        rollUp(now);
        compact(0, now, false);
        if (r.t / MINUTE % 5 == 4) {
            savePending();
        }
        enforceCap();
    }

    /** The gateway process's CPU since the last minute, percent of all cores. */
    private double processCpu() {
        var os = ManagementFactory.getOperatingSystemMXBean();
        if (!(os instanceof com.sun.management.OperatingSystemMXBean)) {
            return 0;
        }
        long cpu = ((com.sun.management.OperatingSystemMXBean) os).getProcessCpuTime();
        long wall = System.nanoTime();
        double pct = 0;
        if (cpuNanos >= 0 && cpu >= cpuNanos && wall > wallNanos) {
            pct = 100.0 * (cpu - cpuNanos) / ((double) (wall - wallNanos) * Runtime.getRuntime().availableProcessors());
        }
        cpuNanos = cpu;
        wallNanos = wall;
        return Math.min(100, pct);
    }

    private long gcDelta() {
        long total = 0;
        for (GarbageCollectorMXBean gc : ManagementFactory.getGarbageCollectorMXBeans()) {
            total += Math.max(0, gc.getCollectionTime());
        }
        long d = gcTotal < 0 ? 0 : Math.max(0, total - gcTotal);
        gcTotal = total;
        return d;
    }

    // ---------------------------------------------------------------- rollups

    /** Every complete quarter hour not rolled up yet, then every complete day. */
    private void rollUp(long now) {
        long curQ = floor(now, QUARTER);
        List<Row> mins = tiers[0], qs = tiers[1], days = tiers[2];
        long from = qs.isEmpty() ? Long.MIN_VALUE : qs.get(qs.size() - 1).t + QUARTER;
        int i = mins.size();
        while (i > 0 && mins.get(i - 1).t >= from) {
            i--;
        }
        Row acc = null;
        for (; i < mins.size(); i++) {
            Row r = mins.get(i);
            long q = floor(r.t, QUARTER);
            if (q >= curQ) {
                break;
            }
            if (acc != null && q != acc.t) {
                writeQuarter(acc);
                acc = null;
            }
            if (acc == null) {
                acc = new Row(q);
                acc.n = 0;
            }
            acc.merge(r);
        }
        if (acc != null) {
            writeQuarter(acc);
        }
        // What ended in quarters that had no minute rows (the gateway stopped right after): the next written quarter takes it
        // Days: every complete local day after the last day row
        LocalDate today = LocalDate.ofInstant(Instant.ofEpochSecond(now), zone);
        long dayFrom = days.isEmpty() ? Long.MIN_VALUE : nextDay(days.get(days.size() - 1).t);
        int j = qs.size();
        while (j > 0 && qs.get(j - 1).t >= dayFrom) {
            j--;
        }
        Row day = null;
        LocalDate dayDate = null;
        for (; j < qs.size(); j++) {
            Row q = qs.get(j);
            LocalDate d = LocalDate.ofInstant(Instant.ofEpochSecond(q.t), zone);
            if (!d.isBefore(today)) {
                break;
            }
            if (day != null && !d.equals(dayDate)) {
                append(2, day);
                day = null;
            }
            if (day == null) {
                dayDate = d;
                day = new Row(d.atStartOfDay(zone).toEpochSecond());
                day.n = 0;
            }
            day.merge(q);
        }
        if (day != null) {
            append(2, day);
        }
        compact(1, now, false);
        compact(2, now, false);
    }

    private void writeQuarter(Row q) {
        // what ended in it, and in earlier quarters never written
        while (!pending.isEmpty() && pending.firstKey() <= q.t) {
            q.mergeEnded(pending.pollFirstEntry().getValue());
        }
        append(1, q);
    }

    private long nextDay(long dayStart) {
        return LocalDate.ofInstant(Instant.ofEpochSecond(dayStart), zone).plusDays(1).atStartOfDay(zone).toEpochSecond();
    }

    // ---------------------------------------------------------------- files

    private File file(int tier) {
        return new File(dir, FILES[tier]);
    }

    private void append(int tier, Row r) {
        List<Row> rows = tiers[tier];
        if (!rows.isEmpty() && r.t <= rows.get(rows.size() - 1).t) {
            return;
        }
        rows.add(r);
        byte[] b = (r.json() + "\n").getBytes(StandardCharsets.UTF_8);
        try {
            if (out[tier] == null) {
                out[tier] = new FileOutputStream(file(tier), true);
            }
            out[tier].write(b);
            lines[tier]++;
            bytes[tier] += b.length;
        } catch (IOException e) {
            logger.warn("Counter-Strike: could not write the metrics history ({}): {}", FILES[tier], e.getMessage());
            closeOut(tier);
        }
    }

    private void closeOut(int tier) {
        if (out[tier] != null) {
            try {
                out[tier].close();
            } catch (IOException e) {
                // nothing more to do
            }
            out[tier] = null;
        }
    }

    /** Rewrites a tier without its rows past their time, when it's 25% past its rows or its oldest row is well past its time. */
    private void compact(int tier, long now, boolean force) {
        List<Row> rows = tiers[tier];
        long keepFrom = now - KEEP[tier];
        boolean old = !rows.isEmpty() && rows.get(0).t < now - KEEP[tier] - KEEP[tier] / 4;
        if (!force && !old && lines[tier] <= KEEP_ROWS[tier] * 5 / 4) {
            return;
        }
        int drop = 0;
        while (drop < rows.size() && rows.get(drop).t < keepFrom) {
            drop++;
        }
        rows.subList(0, drop).clear();
        rewrite(tier);
    }

    private void rewrite(int tier) {
        closeOut(tier);
        List<Row> rows = tiers[tier];
        File f = file(tier), tmp = new File(dir, FILES[tier] + ".tmp");
        StringBuilder sb = new StringBuilder(rows.size() * 200);
        for (Row r : rows) {
            sb.append(r.json()).append('\n');
        }
        byte[] b = sb.toString().getBytes(StandardCharsets.UTF_8);
        try {
            Files.write(tmp.toPath(), b);
            Files.move(tmp.toPath(), f.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            lines[tier] = rows.size();
            bytes[tier] = b.length;
        } catch (IOException e) {
            logger.warn("Counter-Strike: could not rewrite the metrics history ({}): {}", FILES[tier], e.getMessage());
        }
    }

    /** Past the cap, the oldest rows go first: days, then quarter hours, then minutes. */
    private void enforceCap() {
        for (int guard = 0; guard < 200 && size() > cap; guard++) {
            int tier = !tiers[2].isEmpty() ? 2 : !tiers[1].isEmpty() ? 1 : 0;
            List<Row> rows = tiers[tier];
            if (rows.isEmpty()) {
                return;
            }
            rows.subList(0, Math.max(1, rows.size() / 10)).clear();
            rewrite(tier);
        }
    }

    /** The folder's bytes. */
    synchronized long size() {
        return bytes[0] + bytes[1] + bytes[2] + bytes[3];
    }

    private void load() {
        for (int tier = 0; tier < 3; tier++) {
            File f = file(tier);
            if (!f.isFile()) {
                continue;
            }
            try {
                cutTornLine(f);
                List<String> ls = Files.readAllLines(f.toPath(), StandardCharsets.UTF_8);
                List<Row> rows = tiers[tier];
                for (String l : ls) {
                    try {
                        Object o = new Parser(l).parse();
                        if (o instanceof Map) {
                            @SuppressWarnings("unchecked")
                            Row r = Row.parse((Map<String, Object>) o);
                            if (r.t > 0 && (rows.isEmpty() || r.t > rows.get(rows.size() - 1).t)) {
                                rows.add(r);
                            }
                        }
                    } catch (RuntimeException e) {
                        // a damaged line: skipped
                    }
                }
                lines[tier] = ls.size();
                bytes[tier] = f.length();
            } catch (IOException e) {
                logger.warn("Counter-Strike: could not read the metrics history ({}): {}", FILES[tier], e.getMessage());
            }
        }
        File p = new File(dir, PENDING);
        if (p.isFile()) {
            try {
                Object o = new Parser(Files.readString(p.toPath())).parse();
                if (o instanceof Map && ((Map<?, ?>) o).get("pending") instanceof Map) {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> m = (Map<String, Object>) ((Map<?, ?>) o).get("pending");
                    for (Map.Entry<String, Object> e : m.entrySet()) {
                        if (e.getValue() instanceof Map) {
                            Row r = new Row(Long.parseLong(e.getKey()));
                            @SuppressWarnings("unchecked")
                            Map<String, Object> v = (Map<String, Object>) e.getValue();
                            r.parseEnded(v);
                            pending.merge(r.t, r, (a, b) -> {
                                a.mergeEnded(b);
                                return a;
                            });
                        }
                    }
                }
                bytes[3] = p.length();
            } catch (IOException | RuntimeException e) {
                logger.warn("Counter-Strike: could not read {}: {}", p, e.toString());
            }
        }
    }

    /** A crash may leave half a line at the end: cut back to the last whole one, so the next row starts a line of its own. */
    private static void cutTornLine(File f) throws IOException {
        try (RandomAccessFile raf = new RandomAccessFile(f, "rw")) {
            long len = raf.length();
            long end = len;
            while (end > 0) {
                raf.seek(end - 1);
                if (raf.read() == '\n') {
                    break;
                }
                end--;
            }
            if (end < len) {
                raf.setLength(end);
            }
        }
    }

    private void savePending() {
        StringBuilder sb = new StringBuilder("{\"pending\":{");
        boolean first = true;
        for (Map.Entry<Long, Row> e : pending.entrySet()) {
            sb.append(first ? "" : ",").append('"').append(e.getKey()).append("\":").append(e.getValue().endedJson());
            first = false;
        }
        byte[] b = sb.append("}}\n").toString().getBytes(StandardCharsets.UTF_8);
        File f = new File(dir, PENDING), tmp = new File(dir, PENDING + ".tmp");
        try {
            Files.write(tmp.toPath(), b);
            Files.move(tmp.toPath(), f.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            bytes[3] = b.length;
        } catch (IOException e) {
            logger.warn("Counter-Strike: could not write {}: {}", f, e.getMessage());
        }
    }

    @Override
    public void close() {
        if (timer != null) {
            timer.shutdownNow();
            try {   // a last reading: games the gateway's stop ended count
                tick(clock.getAsLong());
            } catch (RuntimeException e) {
                logger.debug("Counter-Strike: last metrics reading failed: {}", e.toString());
            }
        }
        synchronized (this) {
            if (closed) {
                return;
            }
            closed = true;
            savePending();
            for (int i = 0; i < 3; i++) {
                closeOut(i);
            }
        }
    }

    // ---------------------------------------------------------------- the page's data

    /** Rows a tier holds (for tests). */
    synchronized int rows(int tier) {
        return tiers[tier].size();
    }

    /** The JSON the Metrics page draws: range 24h, 7d, 30d or 1y. */
    synchronized String json(String range, int cores) {
        long now = clock.getAsLong() / 1000;
        long curMinute = floor(now, MINUTE), curQ = floor(now, QUARTER);
        List<Row> mins = tiers[0], qs = tiers[1], days = tiers[2];
        // the current quarter so far (from its minute rows) and what ended in it
        Row partQ = new Row(curQ);
        partQ.n = 0;
        for (int i = mins.size() - 1; i >= 0 && mins.get(i).t >= curQ; i--) {
            partQ.merge(mins.get(i));
        }
        for (Row p : pending.values()) {
            partQ.mergeEnded(p);
        }
        List<Row> series = new ArrayList<>();
        Row ended = new Row(0);
        long step, start;
        boolean byDay = false;
        switch (range) {
            case "7d":
            case "30d":
                step = "7d".equals(range) ? QUARTER : HOUR;
                start = floor(now, step) - ("7d".equals(range) ? 7 : 30) * DAY + step;
                for (Row q : qs) {
                    if (q.t >= start) {
                        series.add(q);
                        ended.mergeEnded(q);
                    }
                }
                if (partQ.n > 0) {
                    series.add(partQ);
                }
                ended.mergeEnded(partQ);
                break;
            case "1y": {
                step = DAY;
                byDay = true;
                LocalDate today = LocalDate.ofInstant(Instant.ofEpochSecond(now), zone);
                start = today.minusDays(364).atStartOfDay(zone).toEpochSecond();
                long todayStart = today.atStartOfDay(zone).toEpochSecond();
                for (Row d : days) {
                    if (d.t >= start && d.t < todayStart) {
                        series.add(d);
                        ended.mergeEnded(d);
                    }
                }
                Row partDay = new Row(todayStart);
                partDay.n = 0;
                for (Row q : qs) {
                    if (q.t >= todayStart) {
                        partDay.merge(q);
                    }
                }
                partDay.merge(partQ);
                if (partDay.n > 0) {
                    series.add(partDay);
                }
                ended.mergeEnded(partDay);
                break;
            }
            default:
                range = "24h";
                step = MINUTE;
                start = curMinute - 1440 * MINUTE;
                for (Row m : mins) {
                    if (m.t >= start) {
                        series.add(m);
                    }
                }
                for (Row q : qs) {
                    if (q.t >= floor(start, QUARTER)) {
                        ended.mergeEnded(q);
                    }
                }
                ended.mergeEnded(partQ);
                break;
        }
        // buckets: each step from the start to now; a step without rows is a gap (null)
        List<Long> ts = new ArrayList<>();
        if (byDay) {
            LocalDate d = LocalDate.ofInstant(Instant.ofEpochSecond(start), zone);
            long end = now;
            for (long t = d.atStartOfDay(zone).toEpochSecond(); t <= end; d = d.plusDays(1), t = d.atStartOfDay(zone).toEpochSecond()) {
                ts.add(t);
            }
        } else {
            long last = "24h".equals(range) ? curMinute - MINUTE : floor(now, step);
            for (long t = start; t <= last; t += step) {
                ts.add(t);
            }
        }
        Map<Long, Row> buckets = new HashMap<>();
        Row all = new Row(0);
        all.n = 0;
        Row peak = null;
        for (Row r : series) {
            long b = byDay ? LocalDate.ofInstant(Instant.ofEpochSecond(r.t), zone).atStartOfDay(zone).toEpochSecond() : floor(r.t, step);
            Row x = buckets.computeIfAbsent(b, k -> {
                Row y = new Row(k);
                y.n = 0;
                return y;
            });
            x.merge(r);
            all.merge(r);
            if (peak == null || r.p > peak.p) {
                peak = r;
            }
        }
        StringBuilder t = new StringBuilder(), p = new StringBuilder(), g = new StringBuilder(), f50 = new StringBuilder(),
                f5 = new StringBuilder(), st = new StringBuilder(), cpu = new StringBuilder(), srv = new StringBuilder();
        for (int i = 0; i < ts.size(); i++) {
            String sep = i > 0 ? "," : "";
            Row r = buckets.get(ts.get(i));
            t.append(sep).append(ts.get(i));
            if (r == null || r.n == 0) {
                p.append(sep).append("null");
                g.append(sep).append("null");
                f50.append(sep).append("null");
                f5.append(sep).append("null");
                st.append(sep).append(0);
                cpu.append(sep).append("null");
                srv.append(sep).append("null");
                continue;
            }
            p.append(sep).append(r.p);
            g.append(sep).append(r.g);
            f50.append(sep).append(pct(r.fps, 0.5));
            f5.append(sep).append(pct(r.fps, 0.05));
            st.append(sep).append(r.st);
            cpu.append(sep).append(num(r.cpu));
            srv.append(sep).append(num(r.srv));
        }
        Runtime rt = Runtime.getRuntime();
        long since = Long.MAX_VALUE;
        for (List<Row> tier : tiers) {
            if (!tier.isEmpty()) {
                since = Math.min(since, tier.get(0).t);
            }
        }
        Reading now0 = last;
        StringBuilder sb = new StringBuilder(8192 + ts.size() * 60);
        sb.append("{\"range\":\"").append(range).append("\",\"step\":").append(step).append(",\"now\":").append(now)
                .append(",\"start\":").append(start).append(",\"since\":").append(since == Long.MAX_VALUE ? "null" : Long.toString(since))
                .append(",\"zone\":").append(Json.string(zone.getId())).append(",\"cores\":").append(cores)
                .append(",\"t\":[").append(t).append("],\"players\":[").append(p).append("],\"games\":[").append(g)
                .append("],\"fps50\":[").append(f50).append("],\"fps5\":[").append(f5).append("],\"stalls\":[").append(st)
                .append("],\"cpu\":[").append(cpu).append("],\"servers\":[").append(srv).append("]");
        // the summary
        long sessions = ended.sessions();
        sb.append(",\"summary\":{\"peak\":").append(peak == null ? 0 : peak.p)
                .append(",\"peakAt\":").append(peak == null || peak.p == 0 ? "null" : Long.toString(peak.t))
                .append(",\"peakGames\":").append(peak == null ? 0 : peak.g)
                .append(",\"games\":").append(ints(ended.ends)).append(",\"running\":").append(ints(now0.modes))
                .append(",\"playMinutes\":").append(Math.round(all.pm))
                .append(",\"sessions\":[").append(coarse(ended.sess)).append("],\"sessionCount\":").append(sessions)
                .append(",\"sessionMedian\":").append(sessions == 0 ? "null" : Long.toString(sessionMedian(ended.sess)))
                .append(",\"sessionLongest\":").append(ended.sessMax)
                .append(",\"fps50\":").append(pct(all.fps, 0.5)).append(",\"fps5\":").append(pct(all.fps, 0.05))
                .append(",\"stalls\":").append(all.st)
                .append(",\"heapMB\":").append((rt.totalMemory() - rt.freeMemory()) >> 20).append(",\"heapPeakMB\":").append(all.heap)
                .append(",\"heapMaxMB\":").append(rt.maxMemory() >> 20)
                .append(",\"gcPercent\":").append(all.n == 0 ? "0" : num(100.0 * all.gcMs / (all.n * 60000.0))).append('}');
        // maps by play time
        List<Map.Entry<String, long[]>> maps = new ArrayList<>(ended.maps.entrySet());
        maps.sort((a, b) -> a.getValue()[1] != b.getValue()[1] ? Long.compare(b.getValue()[1], a.getValue()[1])
                : Long.compare(b.getValue()[0], a.getValue()[0]));
        sb.append(",\"maps\":[");
        for (int i = 0; i < maps.size(); i++) {
            Map.Entry<String, long[]> e = maps.get(i);
            String title = titles == null ? "" : titles.apply(e.getKey());
            sb.append(i > 0 ? "," : "").append("{\"map\":").append(Json.string(e.getKey())).append(",\"title\":")
                    .append(Json.string(title == null ? "" : title)).append(",\"games\":").append(e.getValue()[0])
                    .append(",\"minutes\":").append(e.getValue()[1]).append('}');
        }
        sb.append("],\"store\":{\"bytes\":").append(size()).append(",\"rows\":[").append(mins.size()).append(',')
                .append(qs.size()).append(',').append(days.size()).append("]}}");
        return sb.toString();
    }

    /** The five buckets the page shows: under 5 min, 5-15, 15-30, 30-60, over 1 h. */
    private static String coarse(long[] s) {
        long a = s[0] + s[1], b = s[2] + s[3], c = s[4] + s[5], d = s[6] + s[7], e = 0;
        for (int i = 8; i < s.length; i++) {
            e += s[i];
        }
        return a + "," + b + "," + c + "," + d + "," + e;
    }

    /** The median session from the fine buckets: the middle bucket, interpolated within it. */
    static long sessionMedian(long[] s) {
        long n = 0;
        for (long x : s) {
            n += x;
        }
        double half = n / 2.0, seen = 0;
        for (int i = 0; i < s.length; i++) {
            if (s[i] > 0 && seen + s[i] >= half) {
                double lo = i == 0 ? 0 : SESSION_EDGES[i - 1];
                double hi = i < SESSION_EDGES.length ? SESSION_EDGES[i] : lo * 1.5;
                return Math.round(lo + (hi - lo) * (half - seen) / s[i]);
            }
            seen += s[i];
        }
        return 0;
    }

    /** A percentile of a frame rate histogram (q = 0.5 the median), interpolated within its 5 fps bin; "null" when empty. */
    static String pct(TreeMap<Integer, Long> h, double q) {
        long n = 0;
        for (long c : h.values()) {
            n += c;
        }
        if (n == 0) {
            return "null";
        }
        double want = q * n, seen = 0;
        for (Map.Entry<Integer, Long> e : h.entrySet()) {
            if (seen + e.getValue() >= want) {
                double v = e.getKey() + FPS_BIN * (want - seen) / e.getValue();
                return Long.toString(Math.round(v));
            }
            seen += e.getValue();
        }
        return Long.toString(h.lastKey());
    }

    // ---------------------------------------------------------------- helpers

    static long floor(long t, long step) {
        return Math.floorDiv(t, step) * step;
    }

    static String num(double v) {
        return String.format(Locale.ROOT, "%.2f", v).replaceAll("\\.?0+$", "");
    }

    private static String ints(Map<String, Integer> m) {
        StringBuilder b = new StringBuilder("{");
        boolean first = true;
        for (Map.Entry<String, Integer> e : m.entrySet()) {
            b.append(first ? "" : ",").append(Json.string(e.getKey())).append(':').append(e.getValue());
            first = false;
        }
        return b.append('}').toString();
    }

    private static long lng(Object o) {
        return o instanceof Number ? ((Number) o).longValue() : 0;
    }

    private static double dbl(Object o) {
        return o instanceof Number ? ((Number) o).doubleValue() : 0;
    }

    /** A small JSON reader for the module's own lines: objects, arrays, strings, numbers, true, false, null. */
    static final class Parser {
        private final String s;
        private int i;

        Parser(String s) {
            this.s = s;
        }

        Object parse() {
            Object v = value();
            space();
            if (i != s.length()) {
                throw new IllegalArgumentException("trailing text");
            }
            return v;
        }

        private void space() {
            while (i < s.length() && Character.isWhitespace(s.charAt(i))) {
                i++;
            }
        }

        private Object value() {
            space();
            if (i >= s.length()) {
                throw new IllegalArgumentException("end of text");
            }
            char c = s.charAt(i);
            switch (c) {
                case '{': {
                    Map<String, Object> m = new LinkedHashMap<>();
                    i++;
                    space();
                    if (peek('}')) {
                        return m;
                    }
                    do {
                        space();
                        String k = string();
                        space();
                        expect(':');
                        m.put(k, value());
                        space();
                    } while (peek(','));
                    expect('}');
                    return m;
                }
                case '[': {
                    List<Object> l = new ArrayList<>();
                    i++;
                    space();
                    if (peek(']')) {
                        return l;
                    }
                    do {
                        l.add(value());
                        space();
                    } while (peek(','));
                    expect(']');
                    return l;
                }
                case '"':
                    return string();
                case 't':
                    word("true");
                    return Boolean.TRUE;
                case 'f':
                    word("false");
                    return Boolean.FALSE;
                case 'n':
                    word("null");
                    return null;
                default: {
                    int j = i;
                    while (i < s.length() && "+-0123456789.eE".indexOf(s.charAt(i)) >= 0) {
                        i++;
                    }
                    String num = s.substring(j, i);
                    if (num.isEmpty()) {
                        throw new IllegalArgumentException("unexpected " + c);
                    }
                    return num.matches("-?\\d{1,18}") ? (Object) Long.parseLong(num) : (Object) Double.parseDouble(num);
                }
            }
        }

        private boolean peek(char c) {
            if (i < s.length() && s.charAt(i) == c) {
                i++;
                return true;
            }
            return false;
        }

        private void expect(char c) {
            if (!peek(c)) {
                throw new IllegalArgumentException("expected " + c);
            }
        }

        private void word(String w) {
            if (!s.startsWith(w, i)) {
                throw new IllegalArgumentException("expected " + w);
            }
            i += w.length();
        }

        private String string() {
            expect('"');
            StringBuilder b = new StringBuilder();
            while (i < s.length()) {
                char c = s.charAt(i++);
                if (c == '"') {
                    return b.toString();
                }
                if (c == '\\') {
                    char e = s.charAt(i++);
                    switch (e) {
                        case 'n': b.append('\n'); break;
                        case 't': b.append('\t'); break;
                        case 'r': b.append('\r'); break;
                        case 'b': b.append('\b'); break;
                        case 'f': b.append('\f'); break;
                        case 'u': b.append((char) Integer.parseInt(s.substring(i, i + 4), 16)); i += 4; break;
                        default: b.append(e);
                    }
                } else {
                    b.append(c);
                }
            }
            throw new IllegalArgumentException("unterminated string");
        }
    }
}
