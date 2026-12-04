/*
 * Copyright (C) 2026 Mike Dillmann (DivCurl)
 *
 * This program is free software: you can redistribute it and/or modify it under the terms of the
 * GNU General Public License as published by the Free Software Foundation, either version 3 of the
 * License, or (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY; without
 * even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the GNU
 * General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License along with this program. If
 * not, see <https://www.gnu.org/licenses/>.
 */

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Firefox counterpart of CsCheck: drives headless Firefox over WebDriver BiDi (JDK only) through
 * steps against a page.
 *
 * java FfCheck.java <firefox.exe> <page url> <out dir> step...
 *
 * Steps: wait:SECONDS, go:URL (path on the page's site or a full URL), eval:EXPRESSION (its value;
 * use JSON.stringify for objects), cmd:CONSOLE COMMAND (the play page's hl.cmd), key:KEY:MS (hold a
 * key: a single character, or enter, escape, space, up, down, left, right), shot:NAME (PNG),
 * until:REGEX:SECONDS (wait for a console line), log:N (last N console lines).
 * No network throttling: WebDriver BiDi has none yet.
 *
 * Environment: HL_FF_PORT (default 9333), HL_WINDOW=W,H (default 1024,768).
 * The page's console goes to console.txt in the out dir.
 */
public class FfCheck {
    static final HttpClient HTTP = HttpClient.newHttpClient();
    static WebSocket ws;
    static final AtomicInteger ids = new AtomicInteger();
    static final Map<Integer, CompletableFuture<String>> pending = new ConcurrentHashMap<>();
    static final List<String> console = new ArrayList<>();
    static String context;
    static long started;

    public static void main(String[] a) throws Exception {
        String firefox = a[0], url = a[1];
        Path out = Path.of(a[2]);
        Files.createDirectories(out);
        Path profile = Files.createTempDirectory("hlspike-firefox-");
        // WebGL and sound in a headless, fresh profile; no first-run pages
        Files.writeString(profile.resolve("user.js"), String.join("\n",
                "user_pref(\"webgl.force-enabled\", true);",
                "user_pref(\"media.autoplay.default\", 0);",
                "user_pref(\"media.autoplay.block-webaudio\", false);",
                "user_pref(\"browser.shell.checkDefaultBrowser\", false);",
                "user_pref(\"datareporting.policy.dataSubmissionEnabled\", false);",
                "user_pref(\"toolkit.telemetry.reportingpolicy.firstRun\", false);",
                "user_pref(\"browser.aboutwelcome.enabled\", false);", ""));
        String port = System.getenv().getOrDefault("HL_FF_PORT", "9333");
        String[] size = System.getenv().getOrDefault("HL_WINDOW", "1024,768").split(",");
        Process p = new ProcessBuilder(firefox, "--headless", "--remote-debugging-port", port, "--profile", profile.toString(),
                "-no-remote", "--width", size[0], "--height", size[1], "about:blank")
                .redirectErrorStream(true).redirectOutput(out.resolve("firefox.log").toFile()).start();
        try {
            for (int i = 0; i < 100 && ws == null; i++) {
                Thread.sleep(200);
                try {
                    ws = HTTP.newWebSocketBuilder().buildAsync(URI.create("ws://127.0.0.1:" + port + "/session"), new Listener())
                            .get(5, TimeUnit.SECONDS);
                } catch (Exception e) {
                    // not up yet
                }
            }
            if (ws == null) {
                throw new IllegalStateException("Firefox's WebDriver BiDi endpoint didn't come up");
            }
            call("session.new", "{\"capabilities\":{}}");
            call("session.subscribe", "{\"events\":[\"log.entryAdded\"]}");
            Matcher m = Pattern.compile("\"context\":\"([^\"]+)\"").matcher(call("browsingContext.getTree", "{}"));
            if (!m.find()) {
                throw new IllegalStateException("no browsing context");
            }
            context = m.group(1);
            started = System.currentTimeMillis();
            navigate(url);
            say("loading " + url + " (Firefox, headless)");
            try {
                for (int i = 3; i < a.length; i++) {
                    step(a[i], out);
                }
            } finally {
                List<String> c;
                synchronized (console) {
                    c = new ArrayList<>(console);
                }
                Files.write(out.resolve("console.txt"), c);
                say("console: " + c.size() + " lines in " + out.resolve("console.txt"));
                try {
                    call("session.end", "{}");
                } catch (Exception e) {
                    // closing anyway
                }
            }
        } finally {
            p.destroy();
            p.waitFor(5, TimeUnit.SECONDS);
            p.destroyForcibly();
        }
    }

    static void step(String s, Path out) throws Exception {
        int c = s.indexOf(':');
        String kind = c < 0 ? s : s.substring(0, c), arg = c < 0 ? "" : s.substring(c + 1);
        switch (kind) {
            case "wait" -> Thread.sleep((long) (Double.parseDouble(arg) * 1000));
            case "go" -> {
                String origin = eval("location.origin");
                String url = arg.startsWith("/") ? origin + arg : arg;
                navigate(url);
                say("go " + url);
            }
            case "eval" -> say("eval " + arg + " = " + eval(arg));
            case "cmd" -> say("cmd " + arg + ": " + eval("hl.cmd(" + quote(arg) + "), 'sent'"));
            case "key" -> {
                int cut = arg.lastIndexOf(':');
                String key = keyValue(arg.substring(0, cut));
                long ms = Long.parseLong(arg.substring(cut + 1));
                call("input.performActions", "{\"context\":\"" + context + "\",\"actions\":[{\"type\":\"key\",\"id\":\"kb\",\"actions\":["
                        + "{\"type\":\"keyDown\",\"value\":" + quote(key) + "},{\"type\":\"pause\",\"duration\":" + ms + "},"
                        + "{\"type\":\"keyUp\",\"value\":" + quote(key) + "}]}]}");
                say("key " + arg);
            }
            case "shot" -> {
                String r = call("browsingContext.captureScreenshot", "{\"context\":\"" + context + "\"}");
                Matcher m = Pattern.compile("\"data\":\"([^\"]+)\"").matcher(r);
                if (m.find()) {
                    Path f = out.resolve(arg + ".png");
                    Files.write(f, Base64.getDecoder().decode(m.group(1)));
                    say("screenshot " + f);
                } else {
                    say("screenshot failed: " + r);
                }
            }
            case "until" -> {
                int cut = arg.lastIndexOf(':');
                Pattern re = Pattern.compile(arg.substring(0, cut));
                long deadline = System.currentTimeMillis() + (long) (Double.parseDouble(arg.substring(cut + 1)) * 1000);
                String hit = null;
                while (hit == null && System.currentTimeMillis() < deadline) {
                    synchronized (console) {
                        for (String line : console) {
                            if (re.matcher(line).find()) {
                                hit = line;
                            }
                        }
                    }
                    if (hit == null) {
                        Thread.sleep(250);
                    }
                }
                say(hit != null ? "until /" + re + "/: " + hit : "until /" + re + "/: TIMED OUT");
            }
            case "log" -> {
                int n = Integer.parseInt(arg);
                synchronized (console) {
                    console.subList(Math.max(0, console.size() - n), console.size()).forEach(System.out::println);
                }
            }
            default -> throw new IllegalArgumentException("unknown step " + s);
        }
    }

    /** WebDriver key values: a character, or the specification's code points for special keys. */
    static String keyValue(String k) {
        return switch (k) {
            case "enter" -> "";
            case "escape" -> "";
            case "space" -> " ";
            case "up" -> "";
            case "down" -> "";
            case "left" -> "";
            case "right" -> "";
            default -> k;
        };
    }

    static void navigate(String url) throws Exception {
        call("browsingContext.navigate", "{\"context\":\"" + context + "\",\"url\":" + quote(url) + ",\"wait\":\"none\"}");
    }

    /** An expression's value as text (strings without quotes); errors as "ERROR ...". */
    static String eval(String expr) throws Exception {
        String r = call("script.evaluate", "{\"expression\":" + quote(expr) + ",\"target\":{\"context\":\"" + context
                + "\"},\"awaitPromise\":true,\"resultOwnership\":\"none\"}");
        if (r.contains("\"type\":\"exception\"")) {
            Matcher m = Pattern.compile("\"text\":\"((?:[^\"\\\\]|\\\\.)*)\"").matcher(r);
            return "ERROR " + (m.find() ? m.group(1) : r);
        }
        Matcher m = Pattern.compile("\"result\":\\{\"type\":\"(\\w+)\"(?:,\"value\":(\"(?:[^\"\\\\]|\\\\.)*\"|[^,}]+))?").matcher(r);
        if (!m.find()) {
            return r;
        }
        String v = m.group(2);
        if (v == null) {
            return m.group(1);
        }
        return v.startsWith("\"") ? unquote(v) : v;
    }

    static String call(String method, String params) throws Exception {
        int id = ids.incrementAndGet();
        CompletableFuture<String> f = new CompletableFuture<>();
        pending.put(id, f);
        ws.sendText("{\"id\":" + id + ",\"method\":\"" + method + "\",\"params\":" + params + "}", true).get();
        String r = f.get(60, TimeUnit.SECONDS);
        if (r.contains("\"type\":\"error\"")) {
            throw new IOException(method + ": " + r);
        }
        return r;
    }

    static final class Listener implements WebSocket.Listener {
        private final StringBuilder buf = new StringBuilder();

        @Override
        public CompletionStage<?> onText(WebSocket w, CharSequence data, boolean last) {
            buf.append(data);
            if (last) {
                String msg = buf.toString();
                buf.setLength(0);
                if (msg.contains("\"type\":\"event\"")) {
                    Matcher t = Pattern.compile("\"text\":\"((?:[^\"\\\\]|\\\\.)*)\"").matcher(msg);
                    if (msg.contains("\"method\":\"log.entryAdded\"") && t.find()) {
                        synchronized (console) {
                            console.add(unquote("\"" + t.group(1) + "\""));
                        }
                    }
                } else {
                    // a command's answer: its id is the first one in the message
                    Matcher m = Pattern.compile("\"id\":(\\d+)").matcher(msg);
                    CompletableFuture<String> f = m.find() ? pending.remove(Integer.parseInt(m.group(1))) : null;
                    if (f != null) {
                        f.complete(msg);
                    }
                }
            }
            w.request(1);
            return null;
        }
    }

    static void say(String s) {
        System.out.printf("[%6.1f s] %s%n", (System.currentTimeMillis() - started) / 1000.0, s);
    }

    static String quote(String s) {
        StringBuilder sb = new StringBuilder("\"");
        for (char ch : s.toCharArray()) {
            switch (ch) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (ch < 0x20) {
                        sb.append(String.format("\\u%04x", (int) ch));
                    } else {
                        sb.append(ch);
                    }
                }
            }
        }
        return sb.append('"').toString();
    }

    static String unquote(String q) {
        String s = q.substring(1, q.length() - 1);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch == '\\' && i + 1 < s.length()) {
                char n = s.charAt(++i);
                switch (n) {
                    case 'n' -> sb.append('\n');
                    case 't' -> sb.append('\t');
                    case 'r' -> sb.append('\r');
                    case 'u' -> {
                        sb.append((char) Integer.parseInt(s.substring(i + 1, i + 5), 16));
                        i += 4;
                    }
                    default -> sb.append(n);
                }
            } else {
                sb.append(ch);
            }
        }
        return sb.toString();
    }
}
