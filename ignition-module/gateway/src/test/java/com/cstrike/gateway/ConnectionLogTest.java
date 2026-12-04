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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.BufferedWriter;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/**
 * The connection log stays bounded whatever the requests: the caps per address and per day,
 * and reading back without loading the files (the test JVM has a 64 MB heap: see the pom).
 */
public class ConnectionLogTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    /** 2026-06-01 10:00 UTC */
    private final AtomicLong clock = new AtomicLong(1_780_308_000_000L);

    private ConnectionLog log(File dir) {
        return new ConnectionLog(dir, new File(dir.getParentFile(), "connections.properties"), ZoneOffset.UTC, clock::get, false);
    }

    private static ConnectionLog.Where at(String addr) {
        return new ConnectionLog.Where(addr, "", "Chrome 142 · Windows");
    }

    private static long starts(File dir) throws IOException {
        long n = 0;
        for (File f : dir.listFiles()) {
            for (String l : Files.readAllLines(f.toPath())) {
                n += l.contains("\"t0\":") ? 1 : 0;
            }
        }
        return n;
    }

    @Test
    public void oneAddressWritesAtMostItsCapADay() throws Exception {
        File dir = tmp.newFolder("connections");
        ConnectionLog log = log(dir);
        for (int i = 0; i < ConnectionLog.PER_ADDRESS_DAY + 300; i++) {
            log.visit(String.format("%032x", i), at("203.0.113.7"), null);   // a new invented browser each time
        }
        log.visit("ff".repeat(16), at("203.0.113.8"), null);   // another address still gets in
        assertEquals(ConnectionLog.PER_ADDRESS_DAY + 1, starts(dir));
        Object[] t = log.totals();
        assertEquals((long) ConnectionLog.PER_ADDRESS_DAY + 1, t[0]);
        assertEquals(300L, t[3]);
        // The next day the address may come back; the day before's skipped count is in its file
        clock.addAndGet(86_400_000L);
        log.sweep();
        log.visit("ee".repeat(16), at("203.0.113.7"), null);
        assertEquals(ConnectionLog.PER_ADDRESS_DAY + 2, starts(dir));
        assertEquals(300L, log.totals()[3]);
        assertTrue(new String(Files.readAllBytes(new File(dir, "2026-06-01.jsonl").toPath()), StandardCharsets.UTF_8).contains("{\"skipped\":300}"));
        log.close();
    }

    @Test
    public void anIpv6SiteIsCappedByItsSlash64() throws Exception {
        File dir = tmp.newFolder("connections");
        ConnectionLog log = log(dir);
        for (int i = 0; i < ConnectionLog.PER_ADDRESS_DAY + 50; i++) {
            log.visit(String.format("%032x", i), at("2001:db8:1:2::" + Integer.toHexString(i + 1)), null);
        }
        assertEquals(ConnectionLog.PER_ADDRESS_DAY, starts(dir));
        log.close();
    }

    @Test
    public void aDayWritesAtMostItsCapAndARestartKeepsCounting() throws Exception {
        File dir = tmp.newFolder("connections");
        ConnectionLog log = log(dir);
        int n = 0;
        // Many addresses, a few connections each; visits end as they go quiet (MAX_OPEN isn't the bound)
        for (int round = 0; round < 6; round++) {
            for (int i = 0; i < 4000; i++, n++) {
                log.visit(String.format("%032x", n), at("10." + (n >> 16 & 255) + "." + (n >> 8 & 255) + "." + (n & 255)), null);
            }
            clock.addAndGet(ConnectionLog.VISIT_MS + 1000);
            log.sweep();
        }
        log.close();
        assertEquals(ConnectionLog.VISITS_PER_DAY, starts(dir));
        ConnectionLog again = log(dir);   // the gateway restarted the same day
        again.visit("ab".repeat(16), at("192.0.2.1"), null);
        assertEquals(ConnectionLog.VISITS_PER_DAY, starts(dir));
        assertEquals((long) n - ConnectionLog.VISITS_PER_DAY + 1, again.totals()[3]);
        again.close();
    }

    @Test
    public void aCookielessLoopIsCappedAndReadingBackStaysSmall() throws Exception {
        // A folder far bigger than the test's heap (about 160 MB of rows, as a log from before the
        // caps could hold): totals and a filtered read must stream it
        File dir = tmp.newFolder("connections");
        int rows = 800_000;
        String[] days = {"2026-05-31", "2026-06-01"};
        for (String day : days) {
            try (BufferedWriter w = Files.newBufferedWriter(new File(dir, day + ".jsonl").toPath(), StandardCharsets.UTF_8)) {
                long t0 = java.time.LocalDate.parse(day).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli();
                for (int i = 0; i < rows / 2; i++) {
                    String id = String.format("%016x", i);
                    w.write("{\"id\":\"" + id + "\",\"t0\":" + (t0 + i) + ",\"name\":\"Anonymous\",\"signed\":false,\"addr\":\"198.51.100."
                            + (i % 250) + "\",\"ua\":\"Other (curl 8.9)\",\"game\":\"start\"}\n");
                    w.write("{\"id\":\"" + id + "\",\"t1\":" + (t0 + i + 1000) + "}\n");
                }
            }
        }
        ConnectionLog log = log(dir);
        Object[] t = log.totals();
        assertEquals((long) rows, t[0]);
        // Read back: only the matching rows are kept
        long[] seen = {0};
        log.scan(clock.get() - 3 * 86_400_000L, clock.get(), "", "198.51.100.249", c -> seen[0]++);
        assertEquals(rows / 250, seen[0]);
        List<ConnectionLog.Conn> named = log.query(clock.get() - 3 * 86_400_000L, clock.get(), "nobody", "");
        assertEquals(0, named.size());
        // Totals again the next day (today's file is past its cap): only what was added since is read
        clock.addAndGet(86_400_000L);
        log.visit("cd".repeat(16), at("192.0.2.9"), null);
        assertEquals((long) rows + 1, log.totals()[0]);
        log.close();
    }

    /** A request with these headers ("Name: value" each) from this address. */
    private static jakarta.servlet.http.HttpServletRequest request(String remote, String... headers) {
        return (jakarta.servlet.http.HttpServletRequest) java.lang.reflect.Proxy.newProxyInstance(
                ConnectionLogTest.class.getClassLoader(), new Class<?>[] {jakarta.servlet.http.HttpServletRequest.class},
                (proxy, method, args) -> {
                    List<String> values = new java.util.ArrayList<>();
                    if (args != null && args.length == 1 && args[0] instanceof String) {
                        for (String h : headers) {
                            int colon = h.indexOf(':');
                            if (h.substring(0, colon).equalsIgnoreCase((String) args[0])) {
                                values.add(h.substring(colon + 1).trim());
                            }
                        }
                    }
                    switch (method.getName()) {
                        case "getRemoteAddr":
                            return remote;
                        case "getHeader":
                            return values.isEmpty() ? null : values.get(0);
                        case "getHeaders":
                            return java.util.Collections.enumeration(values);
                        default:
                            return null;
                    }
                });
    }

    @Test
    public void theSameOriginCheckBelievesOnlyTrustedProxies() throws Exception {
        File dir = tmp.newFolder("connections");
        ConnectionLog log = log(dir);
        log.update(30, "172.31.250.10");
        String proxy = "172.31.250.10", client = "198.51.100.4";
        // Straight to the gateway: the Host header, port and all
        assertTrue(log.sameHost(request(client, "Host: gw.example:8088"), "gw.example:8088"));
        assertEquals(false, log.sameHost(request(client, "Host: gw.example"), "gw.example:8088"));
        assertEquals(false, log.sameHost(request(client, "Host: gw.example:8088"), "evil.example"));
        // nginx's default rewrites Host to its upstream: X-Forwarded-Host, from the trusted proxy only
        assertTrue(log.sameHost(request(proxy, "Host: gateway:8088", "X-Forwarded-Host: gw.example:18146"), "gw.example:18146"));
        assertTrue(log.sameHost(request(proxy, "Host: gateway:8088", "X-Forwarded-Host: gw.example"), "gw.example"));
        assertEquals(false, log.sameHost(request(client, "Host: gateway:8088", "X-Forwarded-Host: gw.example"), "gw.example:18146"));
        // A host without a port is the default port, as a browser's Origin leaves it out: a page
        // on another port of that name (another site) isn't this gateway, whoever sends the header
        assertTrue(log.sameHost(request(proxy, "Host: gw.example"), "gw.example"));
        assertEquals(false, log.sameHost(request(proxy, "Host: gw.example"), "gw.example:18146"));
        assertEquals(false, log.sameHost(request(proxy, "Host: gw.example"), "gw.example:8080"));
        assertEquals(false, log.sameHost(request(proxy, "Host: [2001:db8::5]"), "[2001:db8::5]:18146"));
        assertEquals(false, log.sameHost(request(proxy, "Host: gateway:8088", "X-Forwarded-Host: gw.example"), "gw.example:8080"));
        assertEquals(false, log.sameHost(request(client, "Host: gw.example"), "gw.example:18146"));
        assertEquals(false, log.sameHost(request(proxy, "Host: gw.example"), "evil.example:18146"));
        assertEquals(false, log.sameHost(request(proxy, "Host: gw.example:8088"), "gw.example:18146"));
        log.close();
    }

    private static long rows(File dir, String kind) throws IOException {
        long n = 0;
        for (File f : dir.listFiles()) {
            for (String l : Files.readAllLines(f.toPath())) {
                n += l.contains("\"t0\":") && l.contains("\"game\":\"" + kind + "\"") ? 1 : 0;
            }
        }
        return n;
    }

    /** n start page visits, each a new browser, from addr. */
    private static void visits(ConnectionLog log, String addr, int n, int[] serial) {
        for (int i = 0; i < n; i++) {
            log.visit(String.format("%032x", serial[0]++), at(addr), null);
        }
    }

    @Test
    public void visitsCantCrowdOutGames() throws Exception {
        File dir = tmp.newFolder("connections");
        ConnectionLog log = log(dir);
        int[] serial = {0};
        // Visits held open (5 minutes each) up to their own cap: a game is still recorded
        int addr = 0;
        for (; addr < ConnectionLog.MAX_OPEN / ConnectionLog.PER_ADDRESS_DAY; addr++) {
            visits(log, "198.51.100." + addr, ConnectionLog.PER_ADDRESS_DAY, serial);
        }
        visits(log, "198.51.100.200", 1, serial);
        assertEquals((long) ConnectionLog.MAX_OPEN, rows(dir, "start"));
        log.opened("b1", "Ann", false, "m1", "de_dust2", at("192.0.2.200"));
        assertEquals(1, rows(dir, "match"));
        // The day's visits used up: a game is still recorded
        while (rows(dir, "start") < ConnectionLog.VISITS_PER_DAY) {
            clock.addAndGet(ConnectionLog.VISIT_MS + 1000);
            log.sweep();
            for (int i = 0; i < 10; i++, addr++) {
                visits(log, "10.9." + (addr >> 8 & 255) + "." + (addr & 255), ConnectionLog.PER_ADDRESS_DAY, serial);
            }
        }
        assertEquals((long) ConnectionLog.VISITS_PER_DAY, rows(dir, "start"));
        log.opened("b2", "Ann", false, "m2", "de_dust2", at("192.0.2.200"));
        assertEquals(2, rows(dir, "match"));
        log.close();
        // And after a restart, which counts the day's visits and games from its file
        ConnectionLog again = log(dir);
        visits(again, "192.0.2.77", 1, serial);
        assertEquals((long) ConnectionLog.VISITS_PER_DAY, rows(dir, "start"));
        again.opened("b3", "Ann", false, "m3", "de_dust2", at("192.0.2.200"));
        assertEquals(3, rows(dir, "match"));
        again.close();
    }

    @Test
    public void oneAddressVisitsCantUseUpItsGames() throws Exception {
        // A plant's NAT: start page visits from it don't use up the games' share of that address
        File dir = tmp.newFolder("connections");
        ConnectionLog log = log(dir);
        visits(log, "203.0.113.7", ConnectionLog.PER_ADDRESS_DAY + 10, new int[] {0});
        log.opened("b1", "Ann", false, "m1", "de_dust2", at("203.0.113.7"));
        assertEquals(1, rows(dir, "match"));
        log.close();
    }

    @Test(timeout = 2000)
    public void aLongUserAgentIsCheap() {
        // Anyone can send one, before any login: the Safari pattern once backtracked
        // quadratically over a long run of digits
        String digits = "1".repeat(50_000);
        ConnectionLog.browser("x Version/" + digits + "x");
        ConnectionLog.browser("Mozilla/5.0 Version/" + digits + "x");
        ConnectionLog.browser("Mozilla/5.0 " + "Version/1".repeat(20_000));
    }

    @Test
    public void browsersAreNamed() {
        assertEquals("Safari 17 \u00b7 macOS", ConnectionLog.browser("Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) "
                + "AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.4.1 Safari/605.1.15"));
        assertEquals("Safari 17 \u00b7 iOS", ConnectionLog.browser("Mozilla/5.0 (iPhone; CPU iPhone OS 17_4 like Mac OS X) "
                + "AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.4 Mobile/15E148 Safari/604.1"));
        assertEquals("Chrome 142 \u00b7 Windows", ConnectionLog.browser("Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
                + "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/142.0.0.0 Safari/537.36"));
        assertEquals("Edge 142 \u00b7 Windows", ConnectionLog.browser("Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
                + "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/142.0.0.0 Safari/537.36 Edg/142.0.0.0"));
        assertEquals("Firefox 145 \u00b7 Linux", ConnectionLog.browser("Mozilla/5.0 (X11; Linux x86_64; rv:145.0) Gecko/20100101 Firefox/145.0"));
        assertEquals("Other (curl 8.9)", ConnectionLog.browser("curl/8.9.1"));
        assertEquals("Other", ConnectionLog.browser(null));
        // Past the length looked at, nothing more is read
        assertEquals("Other \u00b7 Windows", ConnectionLog.browser("Mozilla/5.0 (Windows NT 10.0) " + "x".repeat(600) + " Chrome/142.0"));
    }

    @Test
    public void aLongForwardedListKeepsItsRightHandEnd() throws Exception {
        File dir = tmp.newFolder("connections");
        ConnectionLog log = log(dir);
        String proxy = "172.31.250.10", client = "198.51.100.4";
        log.update(30, proxy);
        // A proxy that adds a line of its own after the client's (HAProxy's option forwardfor):
        // however long the client's forged line, the proxy's own entry is read
        String forged = "X-Forwarded-For: " + "203.0.113.9, ".repeat(700) + "203.0.113.77";
        assertEquals(client, log.where(request(proxy, forged, "X-Forwarded-For: " + client)).addr);
        // One long line with the proxy's entry at its end (nginx)
        assertEquals(client, log.where(request(proxy, forged + ", " + client)).addr);
        // A long run of trusted hops is cut between hops, never inside one, wherever the cut falls
        for (int k = 0; k < 15; k++) {
            assertEquals(proxy, log.where(request(proxy, "X-Forwarded-For: " + (proxy + ",").repeat(700) + " ".repeat(k) + proxy)).addr);
        }
        log.close();
    }

    @Test
    public void everyAddressIsNeverATrustedProxy() throws Exception {
        File dir = tmp.newFolder("connections");
        ConnectionLog log = log(dir);
        for (String all : new String[] {"0.0.0.0/0", "::/0", "10.0.0.0/0", "10.20.0.5, 0.0.0.0/0"}) {
            assertTrue(all, log.update(30, all) != null);
        }
        assertEquals(null, log.update(30, "10.20.0.5, 10.30.0.0/16"));
        assertEquals("10.20.0.5, 10.30.0.0/16", log.proxiesText());
        log.close();
    }
}
