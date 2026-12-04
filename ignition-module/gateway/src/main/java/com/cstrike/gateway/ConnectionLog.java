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

import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The connection log, for the admin: each game on a play page (its WebSocket into a match, from
 * opening to closing) and each start page visit without a game (from its first request until 5
 * minutes pass without one), with the address, the name (the sign-in name, or the one typed to
 * join a match; "Anonymous" otherwise), the browser and OS shortened from the User-Agent, and the
 * game and map. Bots are never logged.
 * <p>
 * JSON lines under {@code user-lib/cstrike/connections/}, one file a day ({@code YYYY-MM-DD.jsonl},
 * the gateway's days): a line when a connection opens, another with its end. Days older than the
 * setting (7, 30 by default, 90 or 365) are deleted; Off records nothing more and keeps what's
 * there; Delete All Now empties the folder. Nothing here goes into the metrics, the tags or the
 * gateway's log. {@code X-Forwarded-For} is believed only from the trusted proxies the admin lists.
 * <p>
 * Bounded whatever the requests: at most {@link #PER_ADDRESS_DAY} new start page visits and as
 * many games a day from one address (an IPv6 address by its /64), {@link #VISITS_PER_DAY} visits
 * and {@link #GAMES_PER_DAY} games a day in all, and {@link #MAX_BYTES} in the folder (the oldest
 * days go first). Visits and games have caps of their own, so a flood of visits (the start page
 * needs no password) can't crowd out the games. Connections past a cap are counted, not written: one
 * {@code {"skipped":N}} line in the day's file. Reading back streams the files a day at a time, and
 * the totals are kept as the files grow, so neither loads the folder into memory.
 */
final class ConnectionLog implements AutoCloseable {

    private static final Logger logger = LoggerFactory.getLogger("CStrike.Connections");

    static final int[] KEEP_CHOICES = {0, 7, 30, 90, 365};
    static final int KEEP_DEFAULT = 30;
    /** A start page visit stays open this long after its last request */
    static final long VISIT_MS = 5 * 60_000L;
    /** A game's WebSocket closed and opened again this soon (a page reconnecting) is the same connection */
    static final long REJOIN_MS = 60_000L;
    /** Open start page visits at most, and open games at most (each kind its own) */
    static final int MAX_OPEN = 5000;
    /** New visits, and new games, written a day from one address (a plant's NAT is many players) */
    static final int PER_ADDRESS_DAY = 500;
    /** New visits, and new games, written a day in all: about 4 MB each */
    static final int VISITS_PER_DAY = 20_000, GAMES_PER_DAY = 20_000;
    /** The folder's size: past it, the oldest days are deleted (today's never) */
    static final long MAX_BYTES = 256L << 20;
    private static final Pattern DAY_FILE = Pattern.compile("(\\d{4}-\\d{2}-\\d{2})\\.jsonl");
    private static final SecureRandom RANDOM = new SecureRandom();

    /** Where a request came from */
    static final class Where {
        final String addr, via, ua;

        Where(String addr, String via, String ua) {
            this.addr = addr;
            this.via = via;
            this.ua = ua;
        }
    }

    /** A connection: open (in memory, its first line written) or read back from a day's file */
    static final class Conn {
        String id, name = "", addr = "", via = "", ua = "", game = "", match = "", map = "", mode = "";
        boolean signed;
        long t0, t1;   // t1 0: open (or the gateway stopped before its end was written)
        String day;
        /** In memory: the browser and kind it's kept by; when it was last seen (visits), closed (games) */
        transient String key;
        transient long seen, closedAt;

        String json(boolean first) {
            if (!first) {
                return "{\"id\":\"" + id + "\",\"t1\":" + t1 + (mode.isEmpty() ? "" : ",\"mode\":" + Json.string(mode)) + "}";
            }
            return "{\"id\":\"" + id + "\",\"t0\":" + t0 + ",\"name\":" + Json.string(name) + ",\"signed\":" + signed
                    + ",\"addr\":" + Json.string(addr) + (via.isEmpty() ? "" : ",\"via\":" + Json.string(via))
                    + ",\"ua\":" + Json.string(ua) + ",\"game\":" + Json.string(game)
                    + (match.isEmpty() ? "" : ",\"match\":" + Json.string(match)) + (map.isEmpty() ? "" : ",\"map\":" + Json.string(map)) + "}";
        }
    }

    private final File dir, settingsFile;
    private final ZoneId zone;
    private final LongSupplier clock;
    private final ScheduledExecutorService timer;
    /** For a game's mode at its end ("practice", "match") */
    private volatile Function<String, String> modes = x -> "match";
    private volatile int keepDays = KEEP_DEFAULT;
    private volatile List<String> proxies = List.of();
    private volatile List<byte[][]> proxyNets = List.of();
    /** Open connections by key (visit:BROWSER, or game:BROWSER:MATCH) */
    private final Map<String, Conn> open = new ConcurrentHashMap<>();
    private final Object fileLock = new Object();
    private boolean closed;
    /**
     * The day the caps count (under fileLock): visits and games written from each address
     * ({visits, games}), in all, and skipped
     */
    private String capDay = "";
    private final Map<String, int[]> capByAddress = new HashMap<>();
    private int capVisits, capGames;
    private long capSkipped;
    /** Each day file's counted part: {bytes read to (whole lines), connections, skipped} */
    private final Map<String, long[]> counted = new ConcurrentHashMap<>();

    ConnectionLog(File dir, File settingsFile) {
        this(dir, settingsFile, ZoneId.systemDefault(), System::currentTimeMillis, true);
    }

    ConnectionLog(File dir, File settingsFile, ZoneId zone, LongSupplier clock, boolean timed) {
        this.dir = dir;
        this.settingsFile = settingsFile;
        this.zone = zone;
        this.clock = clock;
        load();
        try {
            Files.createDirectories(dir.toPath());
        } catch (IOException e) {
            logger.warn("Counter-Strike: no connection log folder {}: {}", dir, e.getMessage());
        }
        sweep();
        if (timed) {
            timer = Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "CStrike-connections");
                t.setDaemon(true);
                return t;
            });
            timer.scheduleWithFixedDelay(() -> {
                try {   // an exception out of a scheduled task would stop it for good
                    sweep();
                } catch (Throwable e) {
                    logger.warn("Counter-Strike: connection log chores failed: {}", e.toString());
                }
            }, 15, 15, TimeUnit.SECONDS);
        } else {
            timer = null;
        }
    }

    void modes(Function<String, String> modes) {
        this.modes = modes;
    }

    /** Recording (not Off): the start page shows its notice. */
    boolean recording() {
        return keepDays > 0;
    }

    int keepDays() {
        return keepDays;
    }

    String proxiesText() {
        return String.join(", ", proxies);
    }

    // ---------------------------------------------------------------- where from

    /**
     * The request's address: its remote address, or, from a trusted proxy, the first address in
     * X-Forwarded-For (read from the right) that isn't one of the trusted proxies; via is then
     * the proxy the gateway saw. Only address literals are believed.
     */
    Where where(String remote, String forwardedFor, String userAgent) {
        String addr = remote == null ? "" : remote, via = "";
        if (forwardedFor != null && !forwardedFor.isBlank() && trusted(addr)) {
            String[] hops = forwardedFor.split(",");
            String client = null;
            for (int i = hops.length - 1; i >= 0; i--) {
                String h = hops[i].trim();
                if (literal(h) == null) {
                    break;   // not an address: the chain can't be read further
                }
                client = h;
                if (!trusted(h)) {
                    break;
                }
            }
            if (client != null) {
                via = addr;
                addr = client;
            }
        }
        return new Where(clean(addr, 64), clean(via, 64), browser(userAgent));
    }

    Where where(HttpServletRequest req) {
        return where(req.getRemoteAddr(), joined(req, "X-Forwarded-For"), req.getHeader("User-Agent"));
    }

    /**
     * Every line of a header, joined with commas, as one list: a proxy that adds a line of its own
     * rather than appending to the one it got leaves the client's (perhaps forged) line first,
     * and the list is read from the right. Every line is read (the server bounds a request's
     * headers); a long list keeps its right-hand end, where the nearest proxies' entries are, so a
     * client's long line can never push a proxy's own out.
     */
    static String joined(HttpServletRequest req, String header) {
        java.util.Enumeration<String> e = req.getHeaders(header);
        if (e == null) {
            return rightEnd(req.getHeader(header));
        }
        StringBuilder sb = new StringBuilder();
        while (e.hasMoreElements()) {
            String v = e.nextElement();
            if (v != null && !v.isBlank()) {
                sb.append(sb.length() > 0 ? "," : "").append(v);
            }
        }
        return sb.length() == 0 ? null : rightEnd(sb.toString());
    }

    /** A forwarded header's characters read at most, from its right-hand end */
    static final int FORWARDED_MAX = 4096;

    /** A list's last {@link #FORWARDED_MAX} characters at most, cut between two entries. */
    private static String rightEnd(String list) {
        if (list == null || list.length() <= FORWARDED_MAX) {
            return list;
        }
        int start = list.length() - FORWARDED_MAX;
        if (list.charAt(start - 1) != ',') {   // inside an entry: from the next one
            int comma = list.indexOf(',', start);
            start = comma < 0 ? list.length() : comma + 1;
        }
        return start >= list.length() ? null : list.substring(start);
    }

    /**
     * Where the browser addressed this gateway, for the same-origin check: the Host header, and
     * from a trusted proxy (which may rewrite Host) also the X-Forwarded-Host it set (the last
     * one, the nearest proxy's). True if the page's origin (its host and port) is one of them.
     * A host without a port is the scheme's default port, as in the Origin a browser sends (which
     * leaves the default port out): a proxy that drops the port (nginx's {@code $host}) works only
     * on the default port, since a page on another port of the same host name is another site.
     */
    boolean sameHost(HttpServletRequest req, String authority) {
        if (authority == null || authority.isEmpty()) {
            return false;
        }
        String host = req.getHeader("Host");
        if (host != null && host.equalsIgnoreCase(authority)) {
            return true;
        }
        if (!trusted(req.getRemoteAddr())) {
            return false;
        }
        String fwd = joined(req, "X-Forwarded-Host");
        if (fwd != null) {
            String[] hops = fwd.split(",");
            String h = hops[hops.length - 1].trim();
            return h.equalsIgnoreCase(authority);
        }
        return false;
    }

    private boolean trusted(String addr) {
        byte[] a = literal(addr);
        if (a == null) {
            return false;
        }
        for (byte[][] net : proxyNets) {
            if (inNet(a, net)) {
                return true;
            }
        }
        return false;
    }

    private static boolean inNet(byte[] a, byte[][] net) {
        byte[] base = net[0];
        int bits = net[1][0] & 0xff | (net[1][1] & 0xff) << 8;
        if (base.length != a.length) {
            return false;
        }
        for (int i = 0; i < a.length && bits > 0; i++, bits -= 8) {
            int mask = bits >= 8 ? 0xff : (0xff << (8 - bits)) & 0xff;
            if ((a[i] & mask) != (base[i] & mask)) {
                return false;
            }
        }
        return true;
    }

    private static final Pattern V4 = Pattern.compile("\\d{1,3}(\\.\\d{1,3}){3}");
    private static final Pattern V6 = Pattern.compile("\\[?[0-9A-Fa-f:.]{2,45}]?");

    /** An IP address literal's bytes, or null (never a name lookup). */
    static byte[] literal(String s) {
        if (s == null) {
            return null;
        }
        s = s.trim();
        boolean v4 = V4.matcher(s).matches();
        if (!v4 && !(V6.matcher(s).matches() && s.indexOf(':') >= 0)) {
            return null;
        }
        if (v4) {
            for (String part : s.split("\\.")) {
                if (Integer.parseInt(part) > 255) {
                    return null;
                }
            }
        }
        try {
            return InetAddress.getByName(s.startsWith("[") ? s.substring(1, s.length() - 1) : s).getAddress();
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /** Trusted proxies as typed (addresses or ranges, by commas or spaces): null if they'll do, else why not. */
    static String checkProxies(String text, List<String> out, List<byte[][]> nets) {
        for (String p : (text == null ? "" : text).split("[,\\s]+")) {
            if (p.isEmpty()) {
                continue;
            }
            String addr = p;
            int bits = -1;
            int slash = p.indexOf('/');
            if (slash >= 0) {
                addr = p.substring(0, slash);
                try {
                    bits = Integer.parseInt(p.substring(slash + 1));
                } catch (NumberFormatException e) {
                    return "Not an address or range: " + p;
                }
            }
            byte[] a = literal(addr);
            if (a == null || bits > a.length * 8 || slash >= 0 && bits < 0) {
                return "Not an address or range: " + p;
            }
            if (bits < 0) {
                bits = a.length * 8;
            }
            if (bits == 0) {   // every client could then choose its own address
                return "Not a proxy: " + p + " is every address. List the proxies' own addresses.";
            }
            if (out.size() >= 64) {
                return "At most 64 trusted proxies.";
            }
            out.add(p);
            nets.add(new byte[][] {a, {(byte) bits, (byte) (bits >> 8)}});
        }
        return null;
    }

    // Browsers by their own tokens, in this order (Edge and Opera say Chrome too, Chrome says Safari).
    // Possessive runs: a User-Agent is anyone's, before any login, and a pattern that backtracks
    // would cost the gateway
    private static final String[][] BROWSERS = {
        {"Edg(?:e|A|iOS)?/(\\d+)", "Edge"}, {"OPR/(\\d+)", "Opera"}, {"SamsungBrowser/(\\d+)", "Samsung Internet"},
        {"Firefox/(\\d+)", "Firefox"}, {"FxiOS/(\\d+)", "Firefox"}, {"CriOS/(\\d+)", "Chrome"}, {"Chrome/(\\d+)", "Chrome"},
        {"Version/(\\d++)(?:\\.\\d++)*+ (?:Mobile/\\S++ )?Safari/", "Safari"},
    };
    private static final String[][] SYSTEMS = {
        {"Windows", "Windows"}, {"Android", "Android"}, {"iPhone|iPad|iPod", "iOS"}, {"CrOS", "ChromeOS"},
        {"Mac OS X|Macintosh", "macOS"}, {"Linux|X11", "Linux"},
    };
    private static final Pattern[] BROWSER_RES = compile(BROWSERS), SYSTEM_RES = compile(SYSTEMS);
    /** User-Agent characters looked at, at most (a real one is a few hundred) */
    static final int UA_MAX = 512;
    private static final Pattern TOOL = Pattern.compile("^([A-Za-z][A-Za-z0-9_.-]{0,20})/(\\d+(?:\\.\\d+)?)");

    /** The User-Agent shortened: "Chrome 142 · Windows", "Other (curl 8.9)", "Other". Nothing else of it is kept. */
    static String browser(String ua) {
        if (ua == null || ua.isBlank()) {
            return "Other";
        }
        if (ua.length() > UA_MAX) {   // before any pattern: anyone can send one, as long as they like
            ua = ua.substring(0, UA_MAX);
        }
        String os = "";
        for (int i = 0; i < SYSTEMS.length; i++) {
            if (SYSTEM_RES[i].matcher(ua).find()) {
                os = SYSTEMS[i][1];
                break;
            }
        }
        if (ua.startsWith("Mozilla/")) {
            for (int i = 0; i < BROWSERS.length; i++) {
                Matcher mt = BROWSER_RES[i].matcher(ua);
                if (mt.find()) {
                    return BROWSERS[i][1] + " " + mt.group(1) + (os.isEmpty() ? "" : " · " + os);
                }
            }
        } else {
            Matcher t = TOOL.matcher(ua);
            if (t.find()) {
                return "Other (" + t.group(1) + " " + t.group(2) + ")";
            }
        }
        return "Other" + (os.isEmpty() ? "" : " · " + os);
    }

    private static Pattern[] compile(String[][] table) {
        Pattern[] p = new Pattern[table.length];
        for (int i = 0; i < table.length; i++) {
            p[i] = Pattern.compile(table[i][0]);
        }
        return p;
    }

    private static String clean(String s, int max) {
        s = s == null ? "" : s.replaceAll("[^0-9A-Za-z:.\\[\\]%_-]", "");
        return s.length() > max ? s.substring(0, max) : s;
    }

    // ---------------------------------------------------------------- recording

    /** A start page load: a visit opens (or goes on) for the browser. */
    void visit(String browser, Where w, String signedName) {
        if (browser == null || !recording()) {
            return;
        }
        long now = clock.getAsLong();
        String key = "visit:" + browser;
        Conn c = open.get(key);
        if (c != null && now - c.seen <= VISIT_MS) {
            c.seen = now;
            return;
        }
        if (c != null) {
            end(c, c.seen);
        }
        c = new Conn();
        c.key = key;
        c.name = signedName != null ? signedName : "Anonymous";
        c.signed = signedName != null;
        c.game = "start";
        start(c, w, now);
    }

    /** Another request of the start page's (an action, a list): its visit goes on. */
    void seen(String browser) {
        if (browser == null) {
            return;
        }
        Conn c = open.get("visit:" + browser);
        long now = clock.getAsLong();
        if (c != null && now - c.seen <= VISIT_MS) {
            c.seen = now;
        }
    }

    /** A play page's WebSocket into a match opened; returns the connection's key for {@link #closed}. */
    String opened(String browser, String name, boolean signed, String match, String map, Where w) {
        if (browser == null || !recording()) {
            return null;
        }
        long now = clock.getAsLong();
        String key = "game:" + browser + ":" + match;
        Conn c = open.get(key);
        if (c != null) {   // the page reconnected: the same connection
            c.closedAt = 0;
            return key;
        }
        c = new Conn();
        c.key = key;
        c.name = name == null || name.isEmpty() ? "Anonymous" : name;
        c.signed = signed;
        c.game = "match";
        c.match = match == null ? "" : match;
        c.map = map == null ? "" : map;
        start(c, w, now);
        return key;
    }

    /** That WebSocket closed: the connection ends unless the page opens another within a minute. */
    void closed(String key) {
        Conn c = key == null ? null : open.get(key);
        if (c != null && c.closedAt == 0) {
            c.closedAt = clock.getAsLong();
        }
    }

    private void start(Conn c, Where w, long now) {
        String day = LocalDate.ofInstant(Instant.ofEpochMilli(now), zone).toString();
        boolean visit = "start".equals(c.game);
        int kind = visit ? 0 : 1;
        synchronized (fileLock) {
            if (closed || !recording()) {
                return;
            }
            rollCaps(day);
            // Each kind against its own caps: visits (no password needed) never crowd out games
            int[] n = capByAddress.get(addressKey(w.addr));
            if (openOf(visit) >= MAX_OPEN || (visit ? capVisits >= VISITS_PER_DAY : capGames >= GAMES_PER_DAY)
                    || n != null && n[kind] >= PER_ADDRESS_DAY) {
                capSkipped++;   // pages that invent browsers: counted, not written
                return;
            }
            capByAddress.computeIfAbsent(addressKey(w.addr), k -> new int[2])[kind]++;
            if (visit) {
                capVisits++;
            } else {
                capGames++;
            }
        }
        byte[] b = new byte[8];
        RANDOM.nextBytes(b);
        c.id = PackBuilder.hex(b);
        c.t0 = now;
        c.seen = now;
        c.addr = w.addr;
        c.via = w.via;
        c.ua = w.ua;
        c.day = day;
        open.put(c.key, c);
        write(c.day, c.json(true));
    }

    /** A new day for the caps: the last one's skipped count goes into its file (under fileLock). */
    private void rollCaps(String day) {
        if (day.equals(capDay)) {
            return;
        }
        flushSkipped();
        capDay = day;
        capByAddress.clear();
        // A restart mid-day: the day's visits and games so far count toward their caps
        int[] t = new int[2];
        File f = new File(dir, day + ".jsonl");
        if (f.isFile()) {
            lines(f, 0, l -> {
                if (l.contains("\"t0\":")) {
                    t[l.contains("\"game\":\"start\"") ? 0 : 1]++;
                }
            });
        }
        capVisits = Math.min(VISITS_PER_DAY, t[0]);
        capGames = Math.min(GAMES_PER_DAY, t[1]);
    }

    /** Open connections of one kind: start page visits, or games (under fileLock). */
    private int openOf(boolean visits) {
        if (open.size() < MAX_OPEN) {
            return open.size();
        }
        int n = 0;
        for (String k : open.keySet()) {
            if (k.startsWith("visit:") == visits) {
                n++;
            }
        }
        return n;
    }

    /** The cap day's skipped connections, as one line in its file (under fileLock). */
    private void flushSkipped() {
        if (capSkipped > 0 && !capDay.isEmpty()) {
            append(capDay, "{\"skipped\":" + capSkipped + "}");
        }
        capSkipped = 0;
    }

    /** The key an address is capped by: an IPv4 address itself, an IPv6 address by its /64 (one site's). */
    static String addressKey(String addr) {
        byte[] a = literal(addr);
        if (a == null || a.length != 16) {
            return addr;
        }
        StringBuilder sb = new StringBuilder("v6:");
        for (int i = 0; i < 8; i++) {
            sb.append(String.format("%02x", a[i] & 0xff));
        }
        return sb.toString();
    }

    private void end(Conn c, long t1) {
        if (open.remove(c.key, c)) {
            c.t1 = Math.max(c.t0, t1);
            if ("match".equals(c.game)) {
                c.mode = modes.apply(c.match);
            }
            write(c.day, c.json(false));
        }
    }

    private void write(String day, String line) {
        synchronized (fileLock) {
            if (closed || !recording()) {
                return;
            }
            append(day, line);
        }
    }

    /** Under fileLock. */
    private void append(String day, String line) {
        try (OutputStream out = new FileOutputStream(new File(dir, day + ".jsonl"), true)) {
            out.write((line + "\n").getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            logger.warn("Counter-Strike: could not write the connection log: {}", e.getMessage());
        }
    }

    /** Every 15 s: visits gone quiet and games not reopened end; days past the setting are deleted. */
    void sweep() {
        long now = clock.getAsLong();
        for (Conn c : new ArrayList<>(open.values())) {
            if ("start".equals(c.game) && now - c.seen > VISIT_MS) {
                end(c, c.seen);
            } else if (c.closedAt > 0 && now - c.closedAt > REJOIN_MS) {
                end(c, c.closedAt);
            }
        }
        int keep = keepDays;
        if (keep <= 0) {
            return;
        }
        LocalDate today = LocalDate.ofInstant(Instant.ofEpochMilli(now), zone);
        synchronized (fileLock) {
            if (!closed && !capDay.isEmpty()) {
                rollCaps(today.toString());   // the day turned: yesterday's skipped count is written
            }
        }
        LocalDate oldest = today.minusDays(keep - 1);
        List<File> files = dayFiles();
        long bytes = 0;
        for (File f : files) {
            bytes += f.length();
        }
        for (File f : files) {
            Matcher mt = DAY_FILE.matcher(f.getName());
            if (!mt.matches()) {
                continue;
            }
            LocalDate d = LocalDate.parse(mt.group(1));
            // Past the setting, or the folder past its size (oldest first, never today's)
            if (d.isBefore(oldest) || bytes > MAX_BYTES && d.isBefore(today)) {
                long len = f.length();
                synchronized (fileLock) {
                    if (!f.delete()) {
                        logger.warn("Counter-Strike: could not delete {}", f);
                        continue;
                    }
                }
                counted.remove(f.getName());
                bytes -= len;
            }
        }
    }

    private List<File> dayFiles() {
        File[] fs = dir.listFiles(f -> f.isFile() && DAY_FILE.matcher(f.getName()).matches());
        List<File> l = new ArrayList<>();
        if (fs != null) {
            l.addAll(java.util.Arrays.asList(fs));
        }
        l.sort((a, b) -> a.getName().compareTo(b.getName()));
        return l;
    }

    /** Delete All Now: every day's file, and the open connections (recorded again from their next request if on). */
    void deleteAll() {
        synchronized (fileLock) {
            open.clear();
            counted.clear();
            for (File f : dayFiles()) {
                if (!f.delete()) {
                    logger.warn("Counter-Strike: could not delete {}", f);
                }
            }
        }
    }

    // ---------------------------------------------------------------- settings

    /** Why the keep-days setting can't be used, or null. */
    static String checkKeepDays(int days) {
        for (int k : KEEP_CHOICES) {
            if (k == days) {
                return null;
            }
        }
        return "Keep connections 7, 30, 90 or 365 days, or Off.";
    }

    /** Null if saved, else why not (nothing is saved then). */
    String update(int days, String proxyText) {
        String bad = checkKeepDays(days);
        if (bad != null) {
            return bad;
        }
        List<String> ps = new ArrayList<>();
        List<byte[][]> nets = new ArrayList<>();
        bad = checkProxies(proxyText, ps, nets);
        if (bad != null) {
            return bad;
        }
        if (days == 0 && keepDays > 0) {
            // Off: what's open now ends here, so its rows are whole; nothing more is written
            long now = clock.getAsLong();
            for (Conn c : new ArrayList<>(open.values())) {
                end(c, "start".equals(c.game) ? c.seen : c.closedAt > 0 ? c.closedAt : now);
            }
        }
        keepDays = days;
        proxies = List.copyOf(ps);
        proxyNets = List.copyOf(nets);
        Properties p = new Properties();
        p.setProperty("keepDays", Integer.toString(days));
        p.setProperty("trustedProxies", String.join(",", ps));
        File tmp = new File(settingsFile.getPath() + ".tmp");
        try (OutputStream out = Files.newOutputStream(tmp.toPath())) {
            p.store(out, "Ignition Counter-Strike connection log (keepDays 0 is Off)");
        } catch (IOException e) {
            return "Saved until the gateway restarts: could not write " + settingsFile.getName() + ".";
        }
        try {
            Files.move(tmp.toPath(), settingsFile.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            return "Saved until the gateway restarts: could not write " + settingsFile.getName() + ".";
        }
        logger.info("Counter-Strike: connection log {} ({} trusted proxies)", days == 0 ? "off" : "kept " + days + " days", ps.size());
        sweep();
        return null;
    }

    private void load() {
        if (!settingsFile.isFile()) {
            return;
        }
        Properties p = new Properties();
        try (InputStream in = Files.newInputStream(settingsFile.toPath())) {
            p.load(in);
        } catch (IOException | IllegalArgumentException e) {
            logger.warn("Counter-Strike: could not read {}: {}", settingsFile, e.getMessage());
            return;
        }
        try {
            int d = Integer.parseInt(p.getProperty("keepDays", Integer.toString(KEEP_DEFAULT)).trim());
            for (int k : KEEP_CHOICES) {
                if (k == d) {
                    keepDays = d;
                }
            }
        } catch (NumberFormatException e) {
            // the default
        }
        List<String> ps = new ArrayList<>();
        List<byte[][]> nets = new ArrayList<>();
        String bad = checkProxies(p.getProperty("trustedProxies", ""), ps, nets);
        if (bad == null) {
            proxies = List.copyOf(ps);
            proxyNets = List.copyOf(nets);
        } else {
            logger.warn("Counter-Strike: trusted proxies ignored, none trusted until set again: {}", bad);
        }
    }

    // ---------------------------------------------------------------- reading back

    /**
     * Connections that started between from and to (ms), matching the filters (case ignored), to
     * the sink newest first. A day's file at a time, streamed: only that day's matching rows are in
     * memory at once.
     */
    void scan(long from, long to, String name, String address, Consumer<Conn> sink) {
        String n = name == null ? "" : name.trim().toLowerCase(java.util.Locale.ROOT);
        String a = address == null ? "" : address.trim().toLowerCase(java.util.Locale.ROOT);
        LocalDate d0 = LocalDate.ofInstant(Instant.ofEpochMilli(from), zone).minusDays(1);
        LocalDate d1 = LocalDate.ofInstant(Instant.ofEpochMilli(to), zone).plusDays(1);
        List<File> files = dayFiles();
        for (int i = files.size() - 1; i >= 0; i--) {
            File f = files.get(i);
            Matcher mt = DAY_FILE.matcher(f.getName());
            LocalDate d;
            try {
                d = LocalDate.parse(mt.matches() ? mt.group(1) : "");
            } catch (DateTimeParseException e) {
                continue;
            }
            if (d.isBefore(d0) || d.isAfter(d1)) {
                continue;
            }
            List<Conn> day = read(f, c -> c.t0 >= from && c.t0 < to
                    && (n.isEmpty() || c.name.toLowerCase(java.util.Locale.ROOT).contains(n))
                    && (a.isEmpty() || c.addr.toLowerCase(java.util.Locale.ROOT).contains(a) || c.via.toLowerCase(java.util.Locale.ROOT).contains(a)));
            day.sort((x, y) -> Long.compare(y.t0, x.t0));
            day.forEach(sink);
        }
    }

    /** All of {@link #scan}'s connections in a list (tests). */
    List<Conn> query(long from, long to, String name, String address) {
        List<Conn> out = new ArrayList<>();
        scan(from, to, name, address, out::add);
        return out;
    }

    /** A day's connections that pass the filter: first lines, with their ends merged in; an open one's t1 stays 0. */
    private List<Conn> read(File f, java.util.function.Predicate<Conn> keep) {
        Map<String, Conn> byId = new LinkedHashMap<>();
        lines(f, 0, l -> {
            try {
                Object o = new History.Parser(l).parse();
                if (!(o instanceof Map)) {
                    return;
                }
                Map<?, ?> m = (Map<?, ?>) o;
                String id = str(m.get("id"));
                if (id.isEmpty()) {
                    return;
                }
                if (m.containsKey("t0")) {
                    Conn c = new Conn();
                    c.id = id;
                    c.t0 = lng(m.get("t0"));
                    c.name = str(m.get("name"));
                    c.signed = Boolean.TRUE.equals(m.get("signed"));
                    c.addr = str(m.get("addr"));
                    c.via = str(m.get("via"));
                    c.ua = str(m.get("ua"));
                    c.game = str(m.get("game"));
                    c.match = str(m.get("match"));
                    c.map = str(m.get("map"));
                    if (keep.test(c)) {
                        byId.put(id, c);
                    }
                } else {
                    Conn c = byId.get(id);   // an end: only a kept connection's
                    if (c != null) {
                        c.t1 = lng(m.get("t1"));
                        c.mode = str(m.get("mode"));
                    }
                }
            } catch (RuntimeException e) {
                // a torn line: skipped
            }
        });
        return new ArrayList<>(byId.values());
    }

    /** The longest line read back; a longer one (not ours) is skipped. */
    private static final int MAX_LINE = 4096;

    /**
     * Each whole line of the file from byte offset {@code start}, streamed (a line being written,
     * without its newline yet, is left for next time). Returns the offset after the last whole line.
     */
    private static long lines(File f, long start, Consumer<String> each) {
        long pos = start, done = start;
        try (InputStream in = Files.newInputStream(f.toPath())) {
            if (in.skip(start) != start) {
                return start;
            }
            byte[] buf = new byte[65536], line = new byte[MAX_LINE];
            int len = 0, got;
            boolean tooLong = false;
            while ((got = in.read(buf)) > 0) {
                for (int i = 0; i < got; i++) {
                    byte b = buf[i];
                    pos++;
                    if (b == '\n') {
                        if (!tooLong) {
                            each.accept(new String(line, 0, len, StandardCharsets.UTF_8));
                        }
                        len = 0;
                        tooLong = false;
                        done = pos;
                    } else if (len < MAX_LINE) {
                        line[len++] = b;
                    } else {
                        tooLong = true;
                    }
                }
            }
        } catch (IOException e) {
            // read what there was
        }
        return done;
    }

    /**
     * A day file's {bytes counted, connections, skipped}, kept as it grows: only what was added
     * since the last count is read.
     */
    private long[] count(File f) {
        long len = f.length();
        long[] c = counted.get(f.getName());
        if (c == null || len < c[0]) {   // new, or the file was deleted and started again
            c = new long[3];
        }
        if (len > c[0]) {
            long[] t = {c[0], c[1], c[2]};
            t[0] = lines(f, c[0], l -> {
                if (l.contains("\"t0\":")) {
                    t[1]++;
                } else if (l.startsWith("{\"skipped\":")) {
                    Matcher mt = SKIPPED.matcher(l);
                    if (mt.find()) {
                        t[2] += Long.parseLong(mt.group(1));
                    }
                }
            });
            c = t;
        }
        if (f.isFile()) {
            counted.put(f.getName(), c);
        }
        return c;
    }

    private static final Pattern SKIPPED = Pattern.compile("^\\{\"skipped\":(\\d{1,15})\\}$");

    /** Open now (by id), for "now" in the list. */
    Map<String, Conn> openNow() {
        Map<String, Conn> m = new HashMap<>();
        for (Conn c : open.values()) {
            if (c.closedAt == 0) {
                m.put(c.id, c);
            }
        }
        return m;
    }

    /** {connections, bytes, oldest day or "", skipped (written, and today's so far)} in the folder. */
    Object[] totals() {
        long n = 0, b = 0, skipped = 0;
        String oldest = "";
        for (File f : dayFiles()) {
            b += f.length();
            if (oldest.isEmpty()) {
                oldest = f.getName().substring(0, 10);
            }
            long[] c = count(f);
            n += c[1];
            skipped += c[2];
        }
        synchronized (fileLock) {
            skipped += capSkipped;
        }
        return new Object[] {n, b, oldest, skipped};
    }

    private static String str(Object o) {
        return o instanceof String ? (String) o : "";
    }

    private static long lng(Object o) {
        return o instanceof Number ? ((Number) o).longValue() : 0;
    }

    /** The gateway stops: what's open ends now. */
    @Override
    public void close() {
        if (timer != null) {
            timer.shutdownNow();
        }
        long now = clock.getAsLong();
        for (Conn c : new ArrayList<>(open.values())) {
            end(c, "start".equals(c.game) ? c.seen : c.closedAt > 0 ? c.closedAt : now);
        }
        synchronized (fileLock) {
            flushSkipped();
            closed = true;
        }
    }
}
