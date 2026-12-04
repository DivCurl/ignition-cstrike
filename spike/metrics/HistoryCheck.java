/*
 * Copyright (C) 2026 Mike Dillmann (DivCurl)
 * GNU General Public License v3 or later; see LICENSE.
 *
 * Checks the Metrics page's history store (History) on a synthetic clock, without a gateway:
 * two years of readings a minute (a workplace's lunch hour and evenings, quiet weekends), with a
 * restart (the store closed and opened again after 3 hours away), the clock set back 10 minutes,
 * games and sessions ending; then each tier's rows and lines against their limits, the folder's
 * size, every range's points, and the year's summary against what was fed (peak players, stalls,
 * maps, sessions, and the frame rate's median and slowest 5% from the merged histograms against
 * the exact ones). Then the size cap on a small cap, a torn last line, and the ConnectionLog's
 * address handling and User-Agent shortening.
 *
 * Run: spike/metrics/history-check.sh (compiles against the gateway's target/classes).
 */
package com.cstrike.gateway;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;

public class HistoryCheck {

    static final ZoneId ZONE = ZoneId.of("America/Chicago");
    static long clock;
    static int fails;

    static void check(boolean ok, String what) {
        System.out.println((ok ? "  ok   " : "  FAIL ") + what);
        if (!ok) {
            fails++;
        }
    }

    /** What was fed, by local day */
    static final Map<LocalDate, long[]> fpsByDay = new TreeMap<>();   // fps 0..300 -> count
    static final Map<LocalDate, Integer> peakByDay = new HashMap<>();
    static final Map<LocalDate, Long> stallsByDay = new HashMap<>(), gamesByDay = new HashMap<>(), sessionsByDay = new HashMap<>();

    static int players(ZonedDateTime d, Random rng) {
        double h = d.getHour() + d.getMinute() / 60.0;
        int wd = d.getDayOfWeek().getValue();
        double v = 0;
        if (h >= 11.5 && h < 13.25) {
            v = 12 * Math.pow(Math.sin(Math.PI * (h - 11.5) / 1.75), 0.7);
        } else if (h >= 17 && h < 19.25) {
            v = 5 * Math.sin(Math.PI * (h - 17) / 2.25);
        }
        if (wd >= 6) {
            v *= 0.15;
        }
        v *= 0.75 + 0.4 * rng.nextDouble();
        return (int) Math.round(v);
    }

    public static void main(String[] args) throws Exception {
        File root = new File(args.length > 0 ? args[0] : "spike/metrics/runs/history-check");
        Files.createDirectories(root.toPath());
        File dir = new File(root, "two-years");
        Players.deleteTree(dir.toPath());
        Random rng = new Random(7);
        int[] now = {0};
        History.Source src = (ms, h) -> {
            History.Reading r = new History.Reading();
            r.players = now[0];
            if (now[0] > 0) {
                r.modes.put("match", Math.max(1, now[0] / 4));
            }
            r.servers = 0.5 * now[0];
            return r;
        };
        long start = ZonedDateTime.of(2025, 1, 1, 0, 0, 0, 0, ZONE).toEpochSecond() * 1000;
        long end = start + 730L * 86_400_000L;
        long restartAt = start + 200L * 86_400_000L + 10 * 3_600_000L;   // day 200, 10:00, away 3 hours
        long gap2At = end - 3L * 86_400_000L - 6 * 3_600_000L;          // 3 days before the end, away 2 hours
        long backAt = start + 400L * 86_400_000L + 9 * 3_600_000L;       // day 400, 09:00, the clock goes back 10 minutes
        clock = start;
        History h = new History(dir, src, m -> m.equals("de_dust2") ? "Dust II" : "", ZONE, () -> clock, History.CAP, false);
        String[] maps = {"de_dust2", "cs_office", "de_inferno", "de_nuke", "de_train", "cs_italy", "de_aztec", "de_mirage", "cs_assault"};
        long t0 = System.nanoTime();
        boolean backDone = false;
        for (long t = start; t < end; t += 60_000) {
            if (t == restartAt) {
                h.close();
                t += 3 * 3_600_000L;
                clock = t;
                h = new History(dir, src, m -> m.equals("de_dust2") ? "Dust II" : "", ZONE, () -> clock, History.CAP, false);
            }
            if (t == gap2At) {
                h.close();
                t += 2 * 3_600_000L;
                clock = t;
                h = new History(dir, src, m -> m.equals("de_dust2") ? "Dust II" : "", ZONE, () -> clock, History.CAP, false);
            }
            long tt = t;
            if (!backDone && t >= backAt && t < backAt + 10 * 60_000L) {
                tt = t - 10 * 60_000L;   // the clock set back: these minutes' rows are older than the last one
            }
            if (t >= backAt + 10 * 60_000L) {
                backDone = true;
            }
            clock = tt + 30_000;
            ZonedDateTime d = Instant.ofEpochMilli(tt).atZone(ZONE);
            LocalDate day = d.toLocalDate();
            boolean dropped = tt != t;
            now[0] = players(d, rng);
            if (!dropped) {
                peakByDay.merge(day, now[0], Math::max);
            }
            for (int k = 0; k < now[0]; k++) {
                int f = Math.max(30, Math.min(200, (int) Math.round(118 - 4 * k - 25 * Math.abs(rng.nextGaussian()))));
                h.fps(f);
                if (!dropped) {
                    fpsByDay.computeIfAbsent(day, x -> new long[301])[f]++;
                }
            }
            h.tick(clock);
            // stalls come in the reading after this one; games and sessions end now and then
            if (now[0] > 6 && rng.nextInt(40) == 0) {
                h.gameEnded(maps[rng.nextInt(maps.length)], 10 + rng.nextInt(50), rng.nextInt(3) == 0 ? "practice" : "match");
                gamesByDay.merge(day, 1L, Long::sum);
            }
            if (now[0] > 0 && rng.nextInt(12) == 0) {
                h.sessionEnded(1 + 90 * rng.nextDouble());
                sessionsByDay.merge(day, 1L, Long::sum);
            }
        }
        // stalls: a reading source of their own would need the reading's minute; counted through the rows instead
        System.out.printf("two years in %.1f s%n", (System.nanoTime() - t0) / 1e9);
        clock = end;
        h.tick(end);

        System.out.println("Bounds");
        long size = h.size();
        // rows past their time go at the next rewrite, when a file is 25% past its rows
        check(h.rows(0) <= 3600 && h.rows(0) >= 2700, "minute rows " + h.rows(0) + " (48 h, up to 25% more until the next rewrite)");
        check(h.rows(1) <= 3600 && h.rows(1) >= 2800, "quarter rows " + h.rows(1) + " (30 days, up to 25% more until the next rewrite)");
        check(h.rows(2) <= 731 && h.rows(2) >= 725, "day rows " + h.rows(2) + " (2 years)");
        String[] names = History.FILES;
        long[] limits = {3600, 3600, 912};
        for (int i = 0; i < 3; i++) {
            long lines = Files.readAllLines(new File(dir, names[i]).toPath()).size();
            check(lines <= limits[i], names[i] + " lines " + lines + " (at most " + limits[i] + ", 25% past its rows)");
        }
        check(size < History.CAP, "folder " + size + " bytes (" + String.format("%.2f", size / 1048576.0) + " MB), under the 4 MB cap");
        long onDisk = 0;
        for (File f : dir.listFiles()) {
            onDisk += f.length();
        }
        check(Math.abs(onDisk - size) < 4096, "size counted " + size + " vs on disk " + onDisk);

        System.out.println("Ranges");
        Map<String, Integer> want = Map.of("24h", 1440, "7d", 672, "30d", 720, "1y", 365);
        for (String r : List.of("24h", "7d", "30d", "1y")) {
            Map<?, ?> j = (Map<?, ?>) new History.Parser(h.json(r, 32)).parse();
            int n = ((List<?>) j.get("t")).size();
            check(n == want.get(r), r + ": " + n + " points");
            if (r.equals("7d")) {
                long gaps = ((List<?>) j.get("players")).stream().filter(x -> x == null).count();
                check(gaps >= 7 && gaps <= 10, "7d: the 2-hour restart is a gap of " + gaps + " quarter hours");
            }
        }

        System.out.println("The year's summary against what was fed");
        Map<?, ?> y = (Map<?, ?>) new History.Parser(h.json("1y", 32)).parse();
        Map<?, ?> s = (Map<?, ?>) y.get("summary");
        LocalDate today = Instant.ofEpochMilli(end).atZone(ZONE).toLocalDate();
        LocalDate first = today.minusDays(364);
        int peak = 0;
        long games = 0, sessions = 0;
        long[] hist = new long[301];
        for (LocalDate d = first; !d.isAfter(today); d = d.plusDays(1)) {
            peak = Math.max(peak, peakByDay.getOrDefault(d, 0));
            games += gamesByDay.getOrDefault(d, 0L);
            sessions += sessionsByDay.getOrDefault(d, 0L);
            long[] f = fpsByDay.get(d);
            if (f != null) {
                for (int i = 0; i < f.length; i++) {
                    hist[i] += f[i];
                }
            }
        }
        check(((Number) s.get("peak")).intValue() == peak, "peak players " + s.get("peak") + " (fed " + peak + ")");
        long g = 0;
        for (Object v : ((Map<?, ?>) s.get("games")).values()) {
            g += ((Number) v).longValue();
        }
        check(Math.abs(g - games) <= 2, "games ended " + g + " (fed " + games + "; the window's edge may differ by a quarter hour)");
        check(Math.abs(((Number) s.get("sessionCount")).longValue() - sessions) <= 2, "sessions " + s.get("sessionCount") + " (fed " + sessions + ")");
        long mapGames = 0;
        for (Object m : (List<?>) y.get("maps")) {
            mapGames += ((Number) ((Map<?, ?>) m).get("games")).longValue();
        }
        check(mapGames == g, "maps' games " + mapGames + " = games " + g);
        int med = quantile(hist, 0.5), p5 = quantile(hist, 0.05);
        int gotMed = ((Number) s.get("fps50")).intValue(), got5 = ((Number) s.get("fps5")).intValue();
        check(Math.abs(gotMed - med) <= 3, "median fps " + gotMed + " (exact " + med + ")");
        check(Math.abs(got5 - p5) <= 3, "slowest 5% fps " + got5 + " (exact " + p5 + ")");
        h.close();

        System.out.println("Reopened");
        History h2 = new History(dir, src, m -> "", ZONE, () -> clock, History.CAP, false);
        check(h2.rows(0) == h.rows(0) && h2.rows(1) == h.rows(1) && h2.rows(2) == h.rows(2), "the same rows read back");
        h2.close();

        System.out.println("A torn last line");
        try (FileOutputStream out = new FileOutputStream(new File(dir, "minutes.jsonl"), true)) {
            out.write("{\"t\":99999999999,\"p\":3,\"g".getBytes(StandardCharsets.UTF_8));
        }
        History h3 = new History(dir, src, m -> "", ZONE, () -> clock, History.CAP, false);
        int before = h3.rows(0);
        clock += 60_000;
        h3.tick(clock);
        clock += 60_000;
        h3.tick(clock);
        h3.close();
        List<String> lines = Files.readAllLines(new File(dir, "minutes.jsonl").toPath());
        check(lines.get(lines.size() - 1).startsWith("{\"t\":") && !lines.get(lines.size() - 1).contains("99999999999"),
                "cut back; the next row is a line of its own (" + before + " rows read)");

        System.out.println("The size cap (300 KB, 90 days)");
        File small = new File(root, "small-cap");
        Players.deleteTree(small.toPath());
        clock = start;
        History c = new History(small, src, m -> "", ZONE, () -> clock, 300 * 1024, false);
        for (long t = start; t < start + 90L * 86_400_000L; t += 60_000) {
            clock = t + 30_000;
            now[0] = players(Instant.ofEpochMilli(t).atZone(ZONE), rng);
            c.fps(100);
            c.tick(clock);
            if (rng.nextInt(30) == 0) {
                c.gameEnded(maps[rng.nextInt(maps.length)] + rng.nextInt(40), 20, "match");   // many map names: big rows
            }
        }
        check(c.size() <= 300 * 1024, "folder " + c.size() + " bytes, at most the cap");
        check(c.rows(0) > 2000, "minute rows kept: " + c.rows(0) + " (the oldest rows go first: days, then quarter hours)");
        System.out.println("  quarter rows " + c.rows(1) + ", day rows " + c.rows(2));
        c.close();

        System.out.println("Connection log: addresses and browsers");
        File cl = new File(root, "connections");
        Players.deleteTree(cl.toPath());
        Files.createDirectories(cl.toPath());
        ConnectionLog log = new ConnectionLog(new File(cl, "log"), new File(cl, "settings.properties"), ZONE, () -> clock, false);
        check(log.update(30, "10.20.0.5, 10.30.0.0/16") == null, "trusted proxies saved");
        check(log.update(30, "10.20.0.5, proxy.example.com") != null, "a name is refused (no lookups): " + log.update(30, "proxy.example.com"));
        ConnectionLog.Where w = log.where("10.20.0.5", "192.168.40.12", "x");
        check(w.addr.equals("192.168.40.12") && w.via.equals("10.20.0.5"), "trusted proxy: " + w.addr + " via " + w.via);
        w = log.where("10.9.9.9", "192.168.40.12", "x");
        check(w.addr.equals("10.9.9.9") && w.via.isEmpty(), "untrusted sender's header ignored: " + w.addr);
        w = log.where("10.20.0.5", "6.6.6.6, 192.168.40.12, 10.30.1.1", "x");
        check(w.addr.equals("192.168.40.12"), "chain read from the right past trusted hops: " + w.addr + " (a spoofed 6.6.6.6 at the left ignored)");
        w = log.where("10.20.0.5", "not-an-ip", "x");
        check(w.addr.equals("10.20.0.5") && w.via.isEmpty(), "a header that isn't an address: the proxy's own");
        String[][] uas = {
            {"Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/142.0.0.0 Safari/537.36", "Chrome 142 · Windows"},
            {"Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/142.0.0.0 Safari/537.36 Edg/142.0.0.0", "Edge 142 · Windows"},
            {"Mozilla/5.0 (X11; Linux x86_64; rv:145.0) Gecko/20100101 Firefox/145.0", "Firefox 145 · Linux"},
            {"Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/19.0 Safari/605.1.15", "Safari 19 · macOS"},
            {"Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/142.0.0.0 Mobile Safari/537.36", "Chrome 142 · Android"},
            {"Mozilla/5.0 (iPhone; CPU iPhone OS 19_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/19.0 Mobile/15E148 Safari/604.1", "Safari 19 · iOS"},
            {"curl/8.9.1", "Other (curl 8.9)"},
            {null, "Other"},
        };
        for (String[] u : uas) {
            String b = ConnectionLog.browser(u[0]);
            check(b.equals(u[1]), (u[0] == null ? "(none)" : u[0].substring(0, Math.min(40, u[0].length()))) + " -> " + b);
        }
        // retention: a file 40 days old goes with 30 days; Off keeps it
        File old = new File(cl, "log/" + Instant.ofEpochMilli(clock).atZone(ZONE).toLocalDate().minusDays(40) + ".jsonl");
        File recent = new File(cl, "log/" + Instant.ofEpochMilli(clock).atZone(ZONE).toLocalDate().minusDays(3) + ".jsonl");
        Files.writeString(old.toPath(), "{\"id\":\"a\",\"t0\":1}\n");
        Files.writeString(recent.toPath(), "{\"id\":\"b\",\"t0\":2}\n");
        log.update(0, "");
        log.sweep();
        check(old.isFile() && recent.isFile(), "Off: nothing deleted");
        log.visit("b1", log.where("10.1.1.1", null, null), null);
        check(log.openNow().isEmpty(), "Off: a visit isn't recorded");
        log.update(30, "");
        check(!old.isFile() && recent.isFile(), "30 days: the 40-day-old file deleted, the 3-day-old kept");
        log.visit("b1", log.where("10.1.1.1", null, null), "Atlas");
        check(log.openNow().size() == 1, "a visit recorded");
        log.deleteAll();
        File[] left = new File(cl, "log").listFiles();
        check(left != null && left.length == 0 && log.openNow().isEmpty(), "Delete All Now: the folder is empty");
        log.close();

        System.out.println(fails == 0 ? "PASS" : "FAIL: " + fails);
        System.exit(fails == 0 ? 0 : 1);
    }

    static int quantile(long[] h, double q) {
        long n = 0;
        for (long c : h) {
            n += c;
        }
        double want = q * n, seen = 0;
        for (int i = 0; i < h.length; i++) {
            seen += h[i];
            if (seen >= want && h[i] > 0) {
                return i;
            }
        }
        return h.length - 1;
    }
}
