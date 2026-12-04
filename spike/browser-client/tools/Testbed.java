/*
 * Copyright (C) 2026 Mike Dillmann (DivCurl)
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;

/**
 * The test bed: headless Chrome as an ordinary player's machine would run the game (a profile in
 * testbed/profiles.json: a slower CPU, the integrated GPU, a 60 Hz display, the screen's size, a
 * network), JDK only. Profiles are "NAME" or "NAME:NETWORK" (average, low, full, average:vpn).
 * CsCheck runs Chrome through it when CS_TESTBED is set; docs/building.md, "Testing on an average
 * machine", has the profiles and how to run them.
 *
 *   java Testbed.java show [PROFILE]
 *       What a profile sets.
 *   java Testbed.java args PROFILE
 *       The Chrome switches for its GPU and window, one line (CPU, network and display need launch
 *       or attach).
 *   java Testbed.java launch PROFILE CHROME [CHROME ARGS...]
 *       Starts Chrome as a driver asked (its DevTools port and profile folder kept), with the
 *       profile's GPU and window switches in place of the driver's, and applies the CPU throttle,
 *       network, viewport and display to every page before its first script runs, new tabs too,
 *       until Chrome closes. Lines starting [testbed] go to stderr, which CsCheck keeps in
 *       chrome.log; the first names the profile and its version.
 *   java Testbed.java attach PROFILE PORT|USER_DATA_DIR
 *       The same for a Chrome already running (its DevTools port, or the profile folder holding
 *       DevToolsActivePort): pages open now are throttled from that moment, new ones before they
 *       run (the display script only reaches pages loaded after it).
 *
 * Environment:
 *   CS_TESTBED_ADAPTER    a regular expression for the integrated GPU's name, for the profiles'
 *                         "integrated" GPU (default: an AMD Radeon(TM) Graphics, a Ryzen's own)
 *   CS_TESTBED_AFFINITY   the CPUs Chrome may run on, as a hex mask, or "none". Default: on a
 *                         Ryzen with two core complexes of which one has the extra cache (7950X3D,
 *                         7900X3D, 9950X3D, 9900X3D), the other one, its faster cores; elsewhere,
 *                         none. Left to Windows, Chrome lands on either and its speed varies by up
 *                         to 1.6x, which the profiles' throttle rates don't allow for
 *   CS_TESTBED_VERBOSE=1  every DevTools message
 */
public class Testbed {
    static final HttpClient HTTP = HttpClient.newHttpClient();
    static final Path HOME = home();
    static final boolean VERBOSE = "1".equals(System.getenv("CS_TESTBED_VERBOSE"));
    static final boolean WINDOWS = System.getProperty("os.name", "").startsWith("Windows");

    public static void main(String[] a) throws Exception {
        if (a.length == 0) {
            usage();
        }
        switch (a[0]) {
            case "show" -> show(a.length > 1 ? a[1] : null);
            case "args" -> System.out.println(String.join(" ", profile(need(a, 1)).switches()));
            case "launch" -> System.exit(launch(profile(need(a, 1)), need(a, 2), List.of(a).subList(3, a.length)));
            case "attach" -> attach(profile(need(a, 1)), need(a, 2));
            default -> usage();
        }
    }

    static void usage() {
        System.err.println("usage: java Testbed.java show [PROFILE] | args PROFILE | launch PROFILE CHROME [ARGS...]"
                + " | attach PROFILE PORT|USER_DATA_DIR");
        System.exit(2);
    }

    static String need(String[] a, int i) {
        if (a.length <= i) {
            usage();
        }
        return a[i];
    }

    /** The folder with profiles.json, display.js and adapter-luid.ps1: testbed/ beside this file */
    static Path home() {
        String src = System.getProperty("jdk.launcher.sourcefile");
        Path dir = src != null ? Path.of(src).toAbsolutePath().getParent() : Path.of(".").toAbsolutePath();
        return dir.resolve("testbed");
    }

    static void log(String s) {
        System.err.println("[testbed] " + s);
        System.err.flush();
    }

    // ---- Profiles ----

    /** A profile resolved with its network. Zero means "leave alone" for cpu, hz and window. */
    record Profile(String name, String label, double cpu, String gpu, int hz, int width, int height,
            String net, String ownNet, double latencyMs, double downMbps, double upMbps, String version) {

        /** How results name it: "average v2", with the network when it isn't the profile's own */
        String tag() {
            return label + (net.equals(ownNet) ? "" : " on " + net);
        }

        /** Chrome switches for the GPU and window */
        List<String> switches() {
            List<String> s = new ArrayList<>();
            switch (gpu) {
                case "integrated" -> s.addAll(List.of("--use-angle=d3d11", "--enable-gpu", "--ignore-gpu-blocklist", adapterSwitch()));
                case "default" -> s.addAll(List.of("--use-angle=d3d11", "--enable-gpu", "--ignore-gpu-blocklist"));
                case "swiftshader" -> s.addAll(List.of("--use-angle=swiftshader", "--enable-unsafe-swiftshader"));
                default -> { }
            }
            if (width > 0) {
                s.add("--window-size=" + width + "," + height);
            }
            return s;
        }
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> profilesJson() throws IOException {
        return (Map<String, Object>) Json.parse(Files.readString(HOME.resolve("profiles.json")));
    }

    @SuppressWarnings("unchecked")
    static Profile profile(String spec) throws IOException {
        Map<String, Object> all = profilesJson();
        String[] parts = spec.split(":", 2);
        Map<String, Object> profiles = (Map<String, Object>) all.get("profiles");
        Map<String, Object> p = (Map<String, Object>) profiles.get(parts[0]);
        if (p == null) {
            throw new IllegalArgumentException("no profile '" + parts[0] + "' (have " + profiles.keySet() + ")");
        }
        Map<String, Object> player = (Map<String, Object>) p.get("player");
        String ownNet = (String) p.get("network");
        String net = parts.length > 1 ? parts[1] : ownNet;
        Map<String, Object> n = (Map<String, Object>) ((Map<String, Object>) all.get("networks")).get(net);
        if (n == null) {
            throw new IllegalArgumentException("no network '" + net + "'");
        }
        List<Object> win = (List<Object>) player.get("window");
        return new Profile(parts[0], (String) p.get("label"), num(player.get("cpuThrottle")), (String) player.get("gpu"),
                (int) num(player.get("displayHz")), (int) num(win.get(0)), (int) num(win.get(1)),
                net, ownNet, num(n.get("latencyMs")), num(n.get("downMbps")), num(n.get("upMbps")),
                String.valueOf((int) num(all.get("version"))));
    }

    static double num(Object o) {
        return o == null ? 0 : ((Number) o).doubleValue();
    }

    @SuppressWarnings("unchecked")
    static void show(String spec) throws IOException {
        Map<String, Object> all = profilesJson();
        System.out.println("profiles.json version " + (int) num(all.get("version")));
        Map<String, Object> profiles = (Map<String, Object>) all.get("profiles");
        for (String name : profiles.keySet()) {
            if (spec != null && !spec.split(":")[0].equals(name)) {
                continue;
            }
            Profile p = profile(spec != null ? spec : name);
            Map<String, Object> raw = (Map<String, Object>) profiles.get(name);
            Map<String, Object> gw = (Map<String, Object>) raw.get("gateway");
            System.out.println();
            System.out.println(p.tag() + " (" + name + ")");
            System.out.println("  player:  " + ((Map<String, Object>) raw.get("player")).get("machine"));
            System.out.println("           CPU " + (p.cpu() > 1 ? p.cpu() + "x slower" : "unthrottled") + ", GPU " + p.gpu()
                    + ", display " + (p.hz() > 0 ? p.hz() + " Hz" : "headless Chrome's own") + ", window " + p.width() + "x" + p.height());
            System.out.println("  network: " + p.net() + (p.downMbps() == 0 ? " (no emulation)" : ": " + p.downMbps() + " Mbit/s down, "
                    + p.upMbps() + " up, " + p.latencyMs() + " ms"));
            System.out.println("  gateway: " + gw.get("machine"));
            System.out.println("           CPUs " + num(gw.get("cpus")) + ", memory " + gw.get("memory") + ", heap "
                    + (int) num(gw.get("heapMB")) + " MB (scripts/setup-ignition-container --profile " + name + ")");
        }
    }

    /** The integrated GPU's switch, from adapter-luid.ps1 (the adapter's LUID changes at every boot) */
    static String adapter;

    static synchronized String adapterSwitch() {
        if (adapter == null) {
            try {
                List<String> cmd = new ArrayList<>(List.of("powershell.exe", "-NoProfile", "-ExecutionPolicy", "Bypass", "-File",
                        HOME.resolve("adapter-luid.ps1").toString()));
                String match = System.getenv("CS_TESTBED_ADAPTER");
                if (match != null && !match.isBlank()) {
                    cmd.addAll(List.of("-Match", match));
                }
                Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
                String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
                p.waitFor();
                if (p.exitValue() != 0 || !out.startsWith("--use-adapter-luid=")) {
                    throw new IllegalStateException("adapter-luid.ps1 found no integrated GPU: " + out);
                }
                adapter = out;
            } catch (IOException | InterruptedException e) {
                throw new IllegalStateException(e);
            }
        }
        return adapter;
    }

    /** The CPUs Chrome runs on, as a hex mask for start /affinity, or null for Windows' choice */
    static String affinity() {
        String env = System.getenv("CS_TESTBED_AFFINITY");
        if (env != null && !env.isBlank()) {
            return env.equalsIgnoreCase("none") ? null : env.trim();
        }
        if (!WINDOWS) {
            return null;
        }
        try {
            Process p = new ProcessBuilder("reg", "query", "HKLM\\HARDWARE\\DESCRIPTION\\System\\CentralProcessor\\0",
                    "/v", "ProcessorNameString").redirectErrorStream(true).start();
            String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            p.waitFor();
            // Two core complexes, the first with the extra cache: the second half of the logical CPUs is the faster one
            if (out.matches("(?s).*\\b(79[05]0|99[05]0)X3D\\b.*")) {
                int n = Runtime.getRuntime().availableProcessors();
                if (n >= 2 && n <= 64) {
                    long all = n == 64 ? -1L : (1L << n) - 1;
                    return Long.toHexString(all & ~((1L << (n / 2)) - 1)).toUpperCase();
                }
            }
        } catch (IOException | InterruptedException e) {
            // no registry: Windows' choice
        }
        return null;
    }

    // ---- Applying a profile to pages ----

    /**
     * Holds a browser-level DevTools connection and applies the profile to every page target:
     * pages that exist (attach), and new ones before their first script runs (auto-attach paused).
     */
    static class Applier {
        final Profile p;
        final Cdp cdp;
        final String display;
        final Map<String, String> sessions = new ConcurrentHashMap<>();   // sessionId -> targetId

        Applier(Profile p, Cdp cdp) throws IOException {
            this.p = p;
            this.cdp = cdp;
            this.display = p.hz() > 0
                    ? "window.__testbedHz=" + p.hz() + ";\n" + Files.readString(HOME.resolve("display.js"))
                    : null;
        }

        @SuppressWarnings("unchecked")
        void start(boolean existing) throws Exception {
            cdp.on("Target.attachedToTarget", (params, sid) -> {
                Map<String, Object> info = (Map<String, Object>) params.get("targetInfo");
                String session = (String) params.get("sessionId");
                boolean waiting = Boolean.TRUE.equals(params.get("waitingForDebugger"));
                CompletableFuture.runAsync(() -> setUp(session, info, waiting));
            });
            cdp.on("Target.detachedFromTarget", (params, sid) -> sessions.remove((String) params.get("sessionId")));
            cdp.call("Target.setAutoAttach", "{\"autoAttach\":true,\"waitForDebuggerOnStart\":true,\"flatten\":true}", null);
            if (existing) {
                Map<String, Object> r = cdp.call("Target.getTargets", "{}", null);
                for (Object o : (List<Object>) r.get("targetInfos")) {
                    Map<String, Object> t = (Map<String, Object>) o;
                    // A page may have other clients (the driver): a session of our own is added beside theirs
                    if ("page".equals(t.get("type")) && !sessions.containsValue((String) t.get("targetId"))) {
                        cdp.call("Target.attachToTarget", "{\"targetId\":\"" + t.get("targetId") + "\",\"flatten\":true}", null);
                    }
                }
            }
        }

        void setUp(String session, Map<String, Object> info, boolean waiting) {
            String type = String.valueOf(info.get("type"));
            String target = String.valueOf(info.get("targetId"));
            try {
                if (!"page".equals(type)) {
                    return;   // workers and the like: CPU throttling and network emulation are the page's
                }
                if (sessions.put(session, target) != null) {
                    return;
                }
                apply(session);
                // A tab opened straight onto a page (not about:blank) may have its document already:
                // the display goes in now as well (it won't install twice)
                String url = String.valueOf(info.get("url"));
                if (display != null && !url.isEmpty() && !url.equals("about:blank")) {
                    cdp.call("Runtime.evaluate", "{\"expression\":" + Json.quote(display) + "}", session);
                }
                log("applied " + p.tag() + " to " + type + " " + url);
            } catch (Exception e) {
                log("couldn't apply to " + type + " " + target + ": " + e);
            } finally {
                if (waiting) {
                    try {
                        cdp.call("Runtime.runIfWaitingForDebugger", "{}", session);
                    } catch (Exception e) {
                        // gone
                    }
                }
            }
        }

        void apply(String session) throws Exception {
            if (p.cpu() > 1) {
                cdp.call("Emulation.setCPUThrottlingRate", "{\"rate\":" + p.cpu() + "}", session);
            }
            if (p.downMbps() > 0) {
                cdp.call("Network.enable", "{}", session);
                cdp.call("Network.emulateNetworkConditions", "{\"offline\":false,\"latency\":" + p.latencyMs()
                        + ",\"downloadThroughput\":" + (long) (p.downMbps() * 1e6 / 8)
                        + ",\"uploadThroughput\":" + (long) (p.upMbps() * 1e6 / 8) + "}", session);
            }
            if (p.width() > 0) {
                // Headless Chrome's --window-size is the outer window (the viewport came out 22 x 98
                // px smaller), and its screen is 800x600: both set as the profile's display instead
                cdp.call("Emulation.setDeviceMetricsOverride", "{\"width\":" + p.width() + ",\"height\":" + p.height()
                        + ",\"deviceScaleFactor\":1,\"mobile\":false,\"screenWidth\":" + p.width()
                        + ",\"screenHeight\":" + p.height() + "}", session);
            }
            if (display != null) {
                cdp.call("Page.enable", "{}", session);
                cdp.call("Page.addScriptToEvaluateOnNewDocument", "{\"source\":" + Json.quote(display) + "}", session);
            }
        }
    }

    // ---- launch ----

    static int launch(Profile p, String chrome, List<String> driverArgs) throws Exception {
        List<String> args = new ArrayList<>();
        String port = null;
        Path dataDir = null;
        List<String> urls = new ArrayList<>();
        boolean gpuOwn = p.gpu().equals("keep");
        for (String s : driverArgs) {
            if (s.startsWith("--remote-debugging-port=")) {
                port = s.substring(s.indexOf('=') + 1);
            } else if (s.startsWith("--user-data-dir=")) {
                dataDir = Path.of(s.substring(s.indexOf('=') + 1));
            }
            boolean gpuSwitch = s.startsWith("--use-angle=") || s.equals("--enable-unsafe-swiftshader") || s.equals("--enable-gpu")
                    || s.equals("--ignore-gpu-blocklist") || s.startsWith("--use-adapter-luid=");
            if (!gpuOwn && gpuSwitch || p.width() > 0 && s.startsWith("--window-size=")) {
                continue;
            }
            if (!s.startsWith("-")) {
                urls.add(s);   // opened once the profile is in place
                continue;
            }
            args.add(s);
        }
        if (port == null) {
            port = "0";
            args.add("--remote-debugging-port=0");
        }
        if (dataDir == null) {
            dataDir = Files.createTempDirectory("testbed-chrome-");
            args.add("--user-data-dir=" + dataDir);
        }
        args.addAll(p.switches());
        // No page until the profile is in place: the driver waits for one to appear
        args.add("--no-startup-window");
        List<String> cmd = new ArrayList<>();
        String mask = affinity();
        if (mask != null && WINDOWS) {
            // Chrome and every process it starts on those CPUs (they inherit the browser's affinity)
            cmd.addAll(List.of("cmd.exe", "/c", "start", "", "/b", "/wait", "/affinity", mask));
        }
        cmd.add(chrome);
        cmd.addAll(args);
        log(p.tag() + " (profiles v" + p.version() + "), CPU " + (p.cpu() > 1 ? "x" + p.cpu() : "unthrottled")
                + ", GPU " + p.gpu() + ", display " + (p.hz() > 0 ? p.hz() + " Hz" : "Chrome's own") + ", viewport "
                + p.width() + "x" + p.height() + ", network " + p.net() + ", Chrome's CPUs " + (mask != null ? "mask " + mask : "any"));
        log("starting " + String.join(" ", cmd));
        Files.deleteIfExists(dataDir.resolve("DevToolsActivePort"));
        Process chromeProc = new ProcessBuilder(cmd).inheritIO().start();
        // If the driver that started us is killed, take Chrome down too
        ProcessHandle.current().parent().ifPresent(parent -> parent.onExit().thenRun(() -> {
            chromeProc.descendants().forEach(ProcessHandle::destroyForcibly);
            chromeProc.destroyForcibly();
        }));
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            if (chromeProc.isAlive()) {
                chromeProc.descendants().forEach(ProcessHandle::destroyForcibly);
                chromeProc.destroyForcibly();
            }
        }));
        Cdp cdp = Cdp.connect(browserEndpoint(port, dataDir, 30_000));
        Applier ap = new Applier(p, cdp);
        ap.start(false);
        // The startup page, created now that every new page is set up before it runs
        for (String u : urls.isEmpty() ? List.of("about:blank") : urls) {
            cdp.call("Target.createTarget", "{\"url\":" + Json.quote(u) + "}", null);
        }
        int code = chromeProc.waitFor();
        log("Chrome exited (" + code + ")");
        return code;
    }

    // ---- attach ----

    static void attach(Profile p, String where) throws Exception {
        String port = where.matches("\\d+") ? where : "0";
        Path dir = where.matches("\\d+") ? null : Path.of(where);
        Cdp cdp = Cdp.connect(browserEndpoint(port, dir, 15_000));
        Applier ap = new Applier(p, cdp);
        ap.start(true);
        log("attached " + p.tag() + "; open pages are throttled from now (the display only after a reload). Ctrl+C to stop.");
        cdp.closed.get();
        log("Chrome closed");
    }

    /** The browser's DevTools WebSocket: from DevToolsActivePort in the profile folder, or the port's /json/version */
    static String browserEndpoint(String port, Path dataDir, long timeoutMs) throws Exception {
        long end = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < end) {
            try {
                if (dataDir != null && Files.exists(dataDir.resolve("DevToolsActivePort"))) {
                    List<String> lines = Files.readAllLines(dataDir.resolve("DevToolsActivePort"));
                    if (lines.size() >= 2 && !lines.get(1).isBlank()) {
                        return "ws://127.0.0.1:" + lines.get(0).trim() + lines.get(1).trim();
                    }
                } else if (!port.equals("0")) {
                    String json = HTTP.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/json/version")).build(),
                            HttpResponse.BodyHandlers.ofString()).body();
                    Object ws = ((Map<?, ?>) Json.parse(json)).get("webSocketDebuggerUrl");
                    if (ws != null) {
                        return (String) ws;
                    }
                }
            } catch (IOException e) {
                // not up yet
            }
            Thread.sleep(100);
        }
        throw new IllegalStateException("Chrome's DevTools endpoint didn't come up (port " + port + ", profile " + dataDir + ")");
    }

    // ---- DevTools client (flattened sessions) ----

    static class Cdp implements WebSocket.Listener {
        WebSocket ws;
        final AtomicInteger ids = new AtomicInteger();
        final Map<Integer, CompletableFuture<Map<String, Object>>> pending = new ConcurrentHashMap<>();
        final Map<String, List<BiConsumer<Map<String, Object>, String>>> handlers = new ConcurrentHashMap<>();
        final CompletableFuture<Void> closed = new CompletableFuture<>();
        final StringBuilder buf = new StringBuilder();

        static Cdp connect(String url) throws Exception {
            Cdp c = new Cdp();
            c.ws = HTTP.newWebSocketBuilder().buildAsync(URI.create(url), c).get(10, TimeUnit.SECONDS);
            return c;
        }

        void on(String event, BiConsumer<Map<String, Object>, String> h) {
            handlers.computeIfAbsent(event, k -> new CopyOnWriteArrayList<>()).add(h);
        }

        Map<String, Object> call(String method, String params, String session) throws Exception {
            int id = ids.incrementAndGet();
            CompletableFuture<Map<String, Object>> f = new CompletableFuture<>();
            pending.put(id, f);
            String msg = "{\"id\":" + id + ",\"method\":\"" + method + "\",\"params\":" + params
                    + (session != null ? ",\"sessionId\":\"" + session + "\"" : "") + "}";
            if (VERBOSE) {
                log("> " + (msg.length() > 300 ? msg.substring(0, 300) + "..." : msg));
            }
            synchronized (this) {
                ws.sendText(msg, true).get(10, TimeUnit.SECONDS);
            }
            return f.get(60, TimeUnit.SECONDS);
        }

        @SuppressWarnings("unchecked")
        @Override
        public CompletionStage<?> onText(WebSocket w, CharSequence data, boolean last) {
            buf.append(data);
            if (last) {
                String text = buf.toString();
                buf.setLength(0);
                if (VERBOSE) {
                    log("< " + (text.length() > 300 ? text.substring(0, 300) + "..." : text));
                }
                Map<String, Object> m = (Map<String, Object>) Json.parse(text);
                if (m.containsKey("id")) {
                    CompletableFuture<Map<String, Object>> f = pending.remove(((Number) m.get("id")).intValue());
                    if (f != null) {
                        if (m.containsKey("error")) {
                            f.completeExceptionally(new IllegalStateException(String.valueOf(m.get("error"))));
                        } else {
                            f.complete((Map<String, Object>) m.get("result"));
                        }
                    }
                } else {
                    List<BiConsumer<Map<String, Object>, String>> hs = handlers.get((String) m.get("method"));
                    if (hs != null) {
                        for (BiConsumer<Map<String, Object>, String> h : hs) {
                            h.accept((Map<String, Object>) m.get("params"), (String) m.get("sessionId"));
                        }
                    }
                }
            }
            w.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onClose(WebSocket w, int code, String reason) {
            closed.complete(null);
            pending.values().forEach(f -> f.completeExceptionally(new IllegalStateException("closed")));
            return null;
        }

        @Override
        public void onError(WebSocket w, Throwable e) {
            closed.complete(null);
            pending.values().forEach(f -> f.completeExceptionally(e));
        }
    }

    // ---- JSON (enough for profiles and DevTools messages) ----

    static class Json {
        final String s;
        int i;

        Json(String s) {
            this.s = s;
        }

        static Object parse(String s) {
            Json j = new Json(s);
            j.ws();
            return j.value();
        }

        static String quote(String v) {
            StringBuilder b = new StringBuilder("\"");
            for (char c : v.toCharArray()) {
                switch (c) {
                    case '"' -> b.append("\\\"");
                    case '\\' -> b.append("\\\\");
                    case '\n' -> b.append("\\n");
                    case '\r' -> b.append("\\r");
                    case '\t' -> b.append("\\t");
                    default -> {
                        if (c < 0x20) {
                            b.append(String.format("\\u%04x", (int) c));
                        } else {
                            b.append(c);
                        }
                    }
                }
            }
            return b.append('"').toString();
        }

        void ws() {
            while (i < s.length() && Character.isWhitespace(s.charAt(i))) {
                i++;
            }
        }

        Object value() {
            ws();
            char c = s.charAt(i);
            if (c == '{') {
                Map<String, Object> m = new LinkedHashMap<>();
                i++;
                ws();
                if (s.charAt(i) == '}') {
                    i++;
                    return m;
                }
                while (true) {
                    ws();
                    String k = string();
                    ws();
                    i++;   // :
                    m.put(k, value());
                    ws();
                    if (s.charAt(i++) == '}') {
                        return m;
                    }
                }
            } else if (c == '[') {
                List<Object> l = new ArrayList<>();
                i++;
                ws();
                if (s.charAt(i) == ']') {
                    i++;
                    return l;
                }
                while (true) {
                    l.add(value());
                    ws();
                    if (s.charAt(i++) == ']') {
                        return l;
                    }
                }
            } else if (c == '"') {
                return string();
            } else if (s.startsWith("true", i)) {
                i += 4;
                return Boolean.TRUE;
            } else if (s.startsWith("false", i)) {
                i += 5;
                return Boolean.FALSE;
            } else if (s.startsWith("null", i)) {
                i += 4;
                return null;
            }
            int st = i;
            while (i < s.length() && "+-0123456789.eE".indexOf(s.charAt(i)) >= 0) {
                i++;
            }
            return Double.parseDouble(s.substring(st, i));
        }

        String string() {
            StringBuilder b = new StringBuilder();
            i++;   // "
            while (true) {
                char c = s.charAt(i++);
                if (c == '"') {
                    return b.toString();
                }
                if (c == '\\') {
                    char e = s.charAt(i++);
                    switch (e) {
                        case 'n' -> b.append('\n');
                        case 't' -> b.append('\t');
                        case 'r' -> b.append('\r');
                        case 'b' -> b.append('\b');
                        case 'f' -> b.append('\f');
                        case 'u' -> {
                            b.append((char) Integer.parseInt(s.substring(i, i + 4), 16));
                            i += 4;
                        }
                        default -> b.append(e);
                    }
                } else {
                    b.append(c);
                }
            }
        }
    }
}
