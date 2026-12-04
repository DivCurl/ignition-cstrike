/*
 * Copyright (C) 2026 Mike Dillmann (DivCurl)
 * GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's
 * game libraries; see LICENSE and LICENSE-EXCEPTION.
 */

import com.cstrike.server.CStrikeServer;
import com.cstrike.server.GameServer;
import com.cstrike.server.GameServers;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.lang.management.ThreadMXBean;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * A stand-in gateway's match: one match server (the module's own GameServers and GameServer, on
 * Chicory) and a WebSocket for browsers to join it, as the gateway's /system/cstrike-ws would, but
 * without tickets: the test page (web/match.html) connects straight to ws://127.0.0.1:PORT/?name=N.
 * Each binary message is one packet, as on the gateway; "ping:T" text gets "pong:T".
 *
 * <pre>
 * java -cp "ignition-module/server/target/classes;CHICORY..." spike/browser-client/tools/MatchBridge.java \
 *   MODULES GAMEDATA WORKDIR PORT
 *   CS_MAP (de_dust2), CS_SLOTS (12), CS_BOTS (0), CS_BOT_DIFFICULTY (1), CS_TIMELIMIT (20)
 *   CS_NAVS (a folder of the bots' MAP.nav files), CS_REPORT (seconds between reports, 10), CS_BIND (the address to listen on; loopback)
 * </pre>
 *
 * Every report: the match's frame time (mean and longest over the last 5 s, from GameServer), the
 * CPU its thread used in the period (ThreadMXBean: the game code, the engine and the bots), the
 * process's CPU, heap, garbage collection, players and stalls. Lines typed on stdin go to the
 * match's console ("bot_quota 9"). GET /status answers the match's JSON.
 */
public final class MatchBridge {

    static GameServer match;
    static final long T0 = System.currentTimeMillis();

    static void log(String s) {
        System.out.printf(Locale.ROOT, "[%7.1f] %s%n", (System.currentTimeMillis() - T0) / 1000.0, s);
    }

    public static void main(String[] a) throws Exception {
        Path modules = Path.of(a[0]), gameData = Path.of(a[1]).toAbsolutePath(), work = Path.of(a[2]).toAbsolutePath();
        int port = Integer.parseInt(a[3]);
        Map<String, String> env = System.getenv();
        boolean verbose = env.containsKey("CS_VERBOSE");
        GameServers games = new GameServers(() -> {
            Map<String, byte[]> m = new HashMap<>();
            try {
                for (String name : CStrikeServer.MODULES) {
                    m.put(name, Files.readAllBytes(modules.resolve(name)));
                }
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
            return m;
        }, gameData, work, line -> {
            if (verbose || !line.startsWith("[match ") || line.contains(" killed ") || line.contains("Round_End") || line.contains("entered the game")
                    || line.contains("disconnected") || line.contains("stall") || line.contains("rror") || line.contains("ended:") || line.contains("started:")
                    || line.contains("Planted_The_Bomb") || line.contains("Defused_The_Bomb") || line.contains("Target_Bombed")) {
                log(line);
            }
        });
        games.prepare();
        while (!games.ready()) {
            if (games.status().startsWith("failed")) {
                throw new IllegalStateException(games.status());
            }
            Thread.sleep(100);
        }
        GameServer.Options o = new GameServer.Options();
        o.map = env.getOrDefault("CS_MAP", "de_dust2");
        o.maxPlayers = Integer.parseInt(env.getOrDefault("CS_SLOTS", "12"));
        o.bots = Integer.parseInt(env.getOrDefault("CS_BOTS", "0"));
        o.botDifficulty = Integer.parseInt(env.getOrDefault("CS_BOT_DIFFICULTY", "1"));
        o.timeLimit = Integer.parseInt(env.getOrDefault("CS_TIMELIMIT", "20"));
        if (env.containsKey("CS_NAVS")) {
            o.navs = new com.cstrike.server.NavFiles(Path.of(env.get("CS_NAVS")).toAbsolutePath(), gameData, work, System.out::println);
        }
        o.persistent = true;
        o.hostName = "bridge";
        o.extraArgs.addAll(java.util.List.of("+log", "on", "+mp_logecho", "1"));
        match = games.create(o);

        Thread stdin = new Thread(() -> {
            try (BufferedReader r = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
                String l;
                while ((l = r.readLine()) != null) {
                    if (!l.isBlank()) {
                        match.command(l.trim());
                    }
                }
            } catch (IOException e) {
                // no console
            }
        }, "bridge-stdin");
        stdin.setDaemon(true);
        stdin.start();

        Thread reports = new Thread(MatchBridge::report, "bridge-report");
        reports.setDaemon(true);
        reports.start();

        // CS_BIND=0.0.0.0 in a container (its port published on the host's loopback); else loopback only
        String bind = env.get("CS_BIND");
        try (ServerSocket ss = new ServerSocket(port, 64, bind == null ? InetAddress.getLoopbackAddress() : InetAddress.getByName(bind))) {
            log("match " + match.id() + " on " + o.map + ", " + o.bots + " bots; WebSocket on ws://127.0.0.1:" + port + "/?name=NAME");
            while (true) {
                Socket s = ss.accept();
                Thread t = new Thread(() -> serve(s), "bridge-conn");
                t.setDaemon(true);
                t.start();
            }
        }
    }

    // ------------------------------------------------------------------ reports

    static void report() {
        ThreadMXBean tm = ManagementFactory.getThreadMXBean();
        com.sun.management.OperatingSystemMXBean os = (com.sun.management.OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean();
        long period = Long.parseLong(System.getenv().getOrDefault("CS_REPORT", "10")) * 1000;
        long lastCpu = -1, lastProc = os.getProcessCpuTime(), lastT = System.nanoTime(), lastGc = gcMillis(), lastGcCount = gcCount();
        while (true) {
            try {
                Thread.sleep(period);
            } catch (InterruptedException e) {
                return;
            }
            long matchCpu = -1;
            for (ThreadInfo ti : tm.dumpAllThreads(false, false)) {
                if (ti.getThreadName().equals("cstrike-match-" + match.id())) {
                    matchCpu = tm.getThreadCpuTime(ti.getThreadId());
                }
            }
            long now = System.nanoTime(), proc = os.getProcessCpuTime(), gc = gcMillis(), gcn = gcCount();
            double secs = (now - lastT) / 1e9;
            String j = match.json();
            log(String.format(Locale.ROOT, "REPORT players %d | frame %.2f ms mean, %.1f max | match thread %.1f%% of a core | process %.1f%% | heap %d MB | gc %d in %d ms | memory %d MB | stalls %d | alloc %s MB/s",
                    match.players(), num(j, "frameMs"), num(j, "frameMaxMs"),
                    matchCpu >= 0 && lastCpu >= 0 ? (matchCpu - lastCpu) / 1e9 / secs * 100 : -1.0,
                    (proc - lastProc) / 1e9 / secs * 100,
                    (Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) >> 20,
                    gcn - lastGcCount, gc - lastGc, match.memoryBytes() >> 20, match.stalls(), str(j, "allocMBps")));
            lastCpu = matchCpu;
            lastProc = proc;
            lastT = now;
            lastGc = gc;
            lastGcCount = gcn;
            if (match.ended()) {
                log("match ended: " + match.endReason());
                System.exit(1);
            }
        }
    }

    static long gcMillis() {
        long t = 0;
        for (var b : ManagementFactory.getGarbageCollectorMXBeans()) {
            t += Math.max(0, b.getCollectionTime());
        }
        return t;
    }

    static long gcCount() {
        long t = 0;
        for (var b : ManagementFactory.getGarbageCollectorMXBeans()) {
            t += Math.max(0, b.getCollectionCount());
        }
        return t;
    }

    static String str(String json, String key) {
        int i = json.lastIndexOf("\"" + key + "\":");   // the match's own, after its stalls' (which have a frameMs too)
        if (i < 0) {
            return "?";
        }
        i += key.length() + 3;
        int e = i;
        while (e < json.length() && ",}".indexOf(json.charAt(e)) < 0) {
            e++;
        }
        return json.substring(i, e);
    }

    static double num(String json, String key) {
        try {
            return Double.parseDouble(str(json, key));
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    // ------------------------------------------------------------------ HTTP and WebSocket

    static void serve(Socket s) {
        try (s) {
            s.setTcpNoDelay(true);
            DataInputStream in = new DataInputStream(s.getInputStream());
            OutputStream out = s.getOutputStream();
            String requestLine = line(in);
            Map<String, String> headers = new HashMap<>();
            for (String h; !(h = line(in)).isEmpty(); ) {
                int c = h.indexOf(':');
                if (c > 0) {
                    headers.put(h.substring(0, c).trim().toLowerCase(Locale.ROOT), h.substring(c + 1).trim());
                }
            }
            String target = requestLine.split(" ").length > 1 ? requestLine.split(" ")[1] : "/";
            String key = headers.get("sec-websocket-key");
            if (key == null) {
                byte[] body = (target.startsWith("/status") ? match.json() : "MatchBridge: a WebSocket here").getBytes(StandardCharsets.UTF_8);
                out.write(("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nAccess-Control-Allow-Origin: *\r\nContent-Length: " + body.length
                        + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1));
                out.write(body);
                return;
            }
            Map<String, String> query = new HashMap<>();
            int qi = target.indexOf('?');
            if (qi >= 0) {
                for (String kv : target.substring(qi + 1).split("&")) {
                    int e = kv.indexOf('=');
                    if (e > 0) {
                        query.put(kv.substring(0, e), URLDecoder.decode(kv.substring(e + 1), StandardCharsets.UTF_8));
                    }
                }
            }
            String accept = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1")
                    .digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").getBytes(StandardCharsets.ISO_8859_1)));
            out.write(("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: " + accept + "\r\n\r\n")
                    .getBytes(StandardCharsets.ISO_8859_1));
            out.flush();

            // The match's packets go out from a writer thread: a slow page never holds up the match
            LinkedBlockingQueue<byte[]> outbox = new LinkedBlockingQueue<>(4096);
            Thread writer = new Thread(() -> {
                try {
                    while (true) {
                        byte[] f = outbox.poll(30, TimeUnit.SECONDS);
                        if (f == null) {
                            continue;
                        }
                        if (f.length == 0) {
                            return;
                        }
                        out.write(f);
                        while ((f = outbox.poll()) != null && f.length > 0) {
                            out.write(f);
                        }
                        out.flush();
                        if (f != null) {
                            return;
                        }
                    }
                } catch (IOException | InterruptedException e) {
                    // the page went away
                }
            }, "bridge-writer");
            writer.setDaemon(true);
            writer.start();
            String name = query.getOrDefault("name", "Player");
            GameServer.Link link = match.attach(new GameServer.Sink() {
                @Override
                public void send(byte[] packet) {
                    outbox.offer(frame(2, packet));
                }

                @Override
                public void close(String reason) {
                    outbox.offer(frame(8, closePayload(4000, reason)));
                    outbox.offer(new byte[0]);
                }
            }, query.getOrDefault("key", name), name);
            if (link == null) {
                return;
            }
            log("joined: " + name + " at " + link.address());
            try {
                while (true) {
                    int b0 = in.readUnsignedByte(), b1 = in.readUnsignedByte();
                    int op = b0 & 15;
                    long len = b1 & 127;
                    if (len == 126) {
                        len = in.readUnsignedShort();
                    } else if (len == 127) {
                        len = in.readLong();
                    }
                    if (len > 1 << 20) {
                        break;
                    }
                    byte[] mask = new byte[4];
                    if ((b1 & 128) != 0) {
                        in.readFully(mask);
                    }
                    byte[] p = new byte[(int) len];
                    in.readFully(p);
                    for (int i = 0; i < p.length; i++) {
                        p[i] ^= mask[i & 3];
                    }
                    if (op == 2) {
                        link.fromClient(p);
                    } else if (op == 1) {
                        String t = new String(p, StandardCharsets.UTF_8);
                        if (t.startsWith("ping:")) {
                            outbox.offer(frame(1, ("pong:" + t.substring(5)).getBytes(StandardCharsets.UTF_8)));
                        }
                    } else if (op == 9) {
                        outbox.offer(frame(10, p));
                    } else if (op == 8) {
                        break;
                    }
                }
            } catch (IOException e) {
                // closed
            } finally {
                link.close();
                outbox.offer(new byte[0]);
                log("left: " + name);
            }
        } catch (Exception e) {
            log("connection failed: " + e);
        }
    }

    static byte[] closePayload(int code, String reason) {
        byte[] r = reason.getBytes(StandardCharsets.UTF_8);
        byte[] p = new byte[2 + Math.min(r.length, 120)];
        p[0] = (byte) (code >> 8);
        p[1] = (byte) code;
        System.arraycopy(r, 0, p, 2, p.length - 2);
        return p;
    }

    static byte[] frame(int op, byte[] p) {
        ByteArrayOutputStream b = new ByteArrayOutputStream(p.length + 10);
        b.write(0x80 | op);
        if (p.length < 126) {
            b.write(p.length);
        } else if (p.length < 65536) {
            b.write(126);
            b.write(p.length >> 8);
            b.write(p.length);
        } else {
            b.write(127);
            for (int i = 7; i >= 0; i--) {
                b.write((int) ((long) p.length >> (8 * i)));
            }
        }
        b.write(p, 0, p.length);
        return b.toByteArray();
    }

    static String line(DataInputStream in) throws IOException {
        StringBuilder sb = new StringBuilder();
        int c;
        while ((c = in.read()) >= 0 && c != '\n') {
            if (c != '\r') {
                sb.append((char) c);
            }
            if (sb.length() > 8192) {
                throw new IOException("header too long");
            }
        }
        return sb.toString();
    }
}
