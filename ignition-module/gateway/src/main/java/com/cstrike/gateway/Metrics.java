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
import java.io.IOException;
import java.io.OutputStream;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Loading and play, measured, for tuning and for finding lags and stalls:
 * <ul>
 *   <li>the browsers' reports and diagnostics events (play.js, client/web/csdiag.js), appended to
 *       {@code user-lib/cstrike/metrics/metrics.jsonl} as they come (two files of 16 MB at most);</li>
 *   <li>each pack served: requests, bytes, the time spent sending (mostly the network and the
 *       browser's pace), and downloads running at once;</li>
 *   <li>stalls from pages with Diagnostics on, also written to the gateway log (20 a minute at most).</li>
 * </ul>
 * {@link #json()} is the admin's snapshot in /health.
 */
final class Metrics {

    private static final Logger logger = LoggerFactory.getLogger("CStrike.Metrics");
    static final long MAX_LOG = 16L << 20;
    static final int MAX_EVENT = 256 * 1024;

    private final File log, previous;
    private final Object writeLock = new Object();
    private final AtomicLong reports = new AtomicLong(), stalls = new AtomicLong(), marks = new AtomicLong(), dropped = new AtomicLong();
    private final AtomicInteger sending = new AtomicInteger();
    private volatile int sendingMax;
    private final Map<String, long[]> packs = new ConcurrentHashMap<>();   // name -> {requests, bytes, sendMs}
    private final Deque<Long> logged = new ArrayDeque<>();                // stall lines written in the last minute

    Metrics(File dir) {
        this.log = new File(dir, "metrics.jsonl");
        this.previous = new File(dir, "metrics.1.jsonl");
        try {
            Files.createDirectories(dir.toPath());
        } catch (IOException e) {
            logger.warn("Counter-Strike: no metrics folder {}: {}", dir, e.getMessage());
        }
    }

    // ---------------------------------------------------------------- the log

    /** Appends one line ({"t":..., KEY: VALUE..., then the raw JSON object's own fields}). */
    void append(String prefixFields, String json) {
        String line = "{\"t\":\"" + Instant.now() + "\"" + prefixFields + "," + json.substring(1) + "\n";
        byte[] bytes = line.getBytes(StandardCharsets.UTF_8);
        synchronized (writeLock) {
            try {
                if (log.length() + bytes.length > MAX_LOG) {   // keep two files
                    Files.move(log.toPath(), previous.toPath(), StandardCopyOption.REPLACE_EXISTING);
                }
                try (OutputStream out = Files.newOutputStream(log.toPath(), StandardOpenOption.CREATE, StandardOpenOption.APPEND)) {
                    out.write(bytes);
                }
            } catch (IOException e) {
                dropped.incrementAndGet();
            }
        }
    }

    private static final Pattern EVENT = Pattern.compile("\"event\":\"(\\w+)\"");
    // A number of at most 12 digits (a longer one is "?"): not a log line's worth of digits
    private static final Pattern NUM = Pattern.compile("\"%s\":(-?\\d{1,12})(?![\\d.])");
    private static final Pattern STR = Pattern.compile("\"%s\":\"([^\"]{0,64})\"");

    /**
     * A page's report or event (a JSON object). Returns false when it isn't one. The player is
     * the store key; no addresses are kept.
     */
    boolean browser(String player, String body) {
        String b = body.strip();
        if (b.length() < 2 || b.length() > MAX_EVENT || b.charAt(0) != '{' || b.charAt(b.length() - 1) != '}'
                || b.chars().anyMatch(c -> c < 0x20 || c == 0x7f)) {   // JSON.stringify writes none raw
            return false;
        }
        Matcher m = EVENT.matcher(b);
        String event = m.find() ? m.group(1) : "";
        switch (event) {
            case "report":
                reports.incrementAndGet();
                break;
            case "mark":
                marks.incrementAndGet();
                break;
            case "stall":
                stalls.incrementAndGet();
                logStall(player, b);
                break;
            default:
                return false;
        }
        append(",\"player\":" + Json.string(player == null ? "" : player), b);
        return true;
    }

    private void logStall(String player, String b) {
        long now = System.currentTimeMillis();
        synchronized (logged) {
            while (!logged.isEmpty() && now - logged.peekFirst() > 60_000) {
                logged.removeFirst();
            }
            if (logged.size() >= 20) {
                return;
            }
            logged.addLast(now);
        }
        logger.info("Counter-Strike: {} stall: {} ms on {} (engine {} ms, browser {} ms; packs mounted {}, rescans {}, store writes {}, save sync {}, waiting for data {})",
                player, num(b, "ms"), str(b, "map"), num(b, "engineMs"), num(b, "outsideMs"), num(b, "packsMounted"),
                num(b, "rescans"), num(b, "storeWrites"), num(b, "saveSync"), b.contains("\"waitingForData\":true"));
    }

    private static String num(String b, String key) {
        Matcher m = Pattern.compile(String.format(NUM.pattern(), key)).matcher(b);
        return m.find() ? m.group(1) : "?";
    }

    private static String str(String b, String key) {
        Matcher m = Pattern.compile(String.format(STR.pattern(), key)).matcher(b);
        // for the gateway log: no control characters (a line break or terminal escape from a
        // page could forge or hide log lines)
        return m.find() ? m.group(1).replaceAll("[\\p{Cntrl}\\\\]", "?") : "?";
    }

    // ---------------------------------------------------------------- packs served

    /** Called around sending a pack: start returns a token for {@link #packSent}. */
    long packStart() {
        int n = sending.incrementAndGet();
        if (n > sendingMax) {
            sendingMax = n;
        }
        return System.nanoTime();
    }

    void packSent(String name, long bytes, long started) {
        sending.decrementAndGet();
        long ms = (System.nanoTime() - started) / 1_000_000;
        long[] p = packs.computeIfAbsent(name, k -> new long[3]);
        synchronized (p) {
            p[0]++;
            p[1] += bytes;
            p[2] += ms;
        }
    }

    // ---------------------------------------------------------------- snapshot

    /** For the admin: browser events, packs served, the gateway's CPU, heap and garbage collection. */
    String json() {
        long requests = 0, bytes = 0, sendMs = 0;
        Map<String, long[]> top = new TreeMap<>();
        for (Map.Entry<String, long[]> e : packs.entrySet()) {
            long[] p = e.getValue();
            synchronized (p) {
                requests += p[0];
                bytes += p[1];
                sendMs += p[2];
                top.put(e.getKey(), p.clone());
            }
        }
        long gcCount = 0, gcMs = 0;
        for (GarbageCollectorMXBean gc : ManagementFactory.getGarbageCollectorMXBeans()) {
            gcCount += Math.max(0, gc.getCollectionCount());
            gcMs += Math.max(0, gc.getCollectionTime());
        }
        double cpu = -1;
        var os = ManagementFactory.getOperatingSystemMXBean();
        if (os instanceof com.sun.management.OperatingSystemMXBean) {
            cpu = ((com.sun.management.OperatingSystemMXBean) os).getProcessCpuLoad() * 100;
        }
        Runtime rt = Runtime.getRuntime();
        StringBuilder sb = new StringBuilder("{\"reports\":").append(reports.get())
                .append(",\"stalls\":").append(stalls.get()).append(",\"marks\":").append(marks.get())
                .append(",\"logDropped\":").append(dropped.get())
                .append(",\"packsServed\":{\"requests\":").append(requests).append(",\"mb\":").append(bytes >> 20)
                .append(",\"sendSeconds\":").append(sendMs / 1000).append(",\"sendingNow\":").append(sending.get())
                .append(",\"sendingMax\":").append(sendingMax).append('}')
                .append(",\"processCpuPercent\":").append(String.format(java.util.Locale.ROOT, "%.1f", cpu))
                .append(",\"heapMB\":").append((rt.totalMemory() - rt.freeMemory()) >> 20)
                .append(",\"heapMaxMB\":").append(rt.maxMemory() >> 20)
                .append(",\"gcCount\":").append(gcCount).append(",\"gcMs\":").append(gcMs)
                .append(",\"log\":").append(Json.string(log.getPath())).append('}');
        return sb.toString();
    }
}
