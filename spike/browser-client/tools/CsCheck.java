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
 * Test driver: drives headless Chrome over the
 * DevTools protocol (JDK only) through a list of steps against the test page (spike/browser-client/web).
 *
 * java CsCheck.java <chrome.exe> <page url> <out dir> step...
 *
 * Steps: wait:SECONDS, shot:NAME (PNG in the out dir), cmd:CONSOLE COMMAND (engine console),
 * fps:SECONDS (engine frames per second over that time), key:KEY:MS (hold a key: a letter or digit, space,
 * enter, escape, ctrl, tab, up, down, left, right, grave), keydown:KEY and keyup:KEY (press and release
 * apart, e.g. a screenshot of the scoreboard while tab is held), type:TEXT (typed text), click (center of
 * the page), clickat:X,Y (a left click there, in CSS pixels), moveto:X,Y (the mouse moved there),
 * cpu:RATE (the page's CPU slowed RATE times, DevTools' throttling; cpu:1 for full speed),
 * stats (the loader's numbers),
 * eval:EXPRESSION, log:N (last N engine console lines), until:REGEX:SECONDS (wait for a console line),
 * save:PAGE PATH:FILE (copy a file out of the page's virtual file system), rec:start and rec:stop:FILE
 * (a WebM recording of the canvas and the game's sound), net:MBIT[,LATENCY_MS] | net:0 (offline) | net:off,
 * go:URL (another page in the same profile), clear:TYPES (the site's stored data, e.g. indexeddb).
 *
 * Environment: HL_CHROME_GPU=1 draws with the machine's GPU (ANGLE on D3D11) instead of SwiftShader;
 * HL_CHROME_ARGS, more switches for Chrome, space-separated (e.g. --use-adapter-luid=0,LOW to draw with
 * another GPU than the default one); HL_WINDOW=W,H (default 1024,768); HL_CDP_PORT (default: a free
 * port Chrome chooses).
 * CS_TESTBED=PROFILE runs Chrome through the test bed (Testbed.java, profiles in testbed/profiles.json:
 * average, low, full, or with a network, average:vpn): the profile's CPU throttle, GPU, 60 Hz display,
 * viewport and network on every page, in place of HL_CHROME_GPU, the GPU switches in HL_CHROME_ARGS and
 * HL_WINDOW. The cpu: step is then ignored, and net: too when the profile emulates a network; the step
 * bed (run at the end as well) reports what the page sees: renderer, display rate, viewport and a
 * fixed job's time. Results name the profile's tag (the first [testbed] line, "average v2").
 * HL_AFFINITY=MASK holds Chrome to those logical CPUs (hex, as cmd's start /affinity: FFFF0000 for
 * CPUs 16-31, the CCD the test bed's profiles were measured on).
 * The engine's whole console goes to console.txt in the out dir.
 */
public class CsCheck {
    static final HttpClient HTTP = HttpClient.newHttpClient();
    static WebSocket ws;
    static final AtomicInteger ids = new AtomicInteger();
    static final Map<Integer, CompletableFuture<String>> pending = new ConcurrentHashMap<>();
    static final List<String> console = new ArrayList<>();
    static long started;
    static String lastNet;   // the last net: setting, set again after go:
    static final String TESTBED = blankToNull(System.getenv("CS_TESTBED"));
    static Path chromeLog;

    static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    /** Milliseconds on a clock that a change to the system's time doesn't move (step times, waits) */
    static long now() {
        return System.nanoTime() / 1_000_000;
    }

    public static void main(String[] a) throws Exception {
        String chrome = a[0], url = a[1];
        Path out = Path.of(a[2]);
        Files.createDirectories(out);
        Path profile = Files.createTempDirectory("hlspike-chrome-");
        System.out.println("profile " + profile.getFileName());   // the browser's processes carry it (burnin-procs.ps1)
        // A free port of Chrome's choosing (0) unless one is given: a fixed default meets other
        // tests' browsers on the same machine, and the steps would then run in their pages. Chrome
        // writes the port it took to DevToolsActivePort in the profile.
        String port = System.getenv().getOrDefault("HL_CDP_PORT", "0");
        List<String> cmd = new ArrayList<>(List.of(chrome, "--headless=new", "--remote-debugging-port=" + port,
                "--user-data-dir=" + profile, "--window-size=" + System.getenv().getOrDefault("HL_WINDOW", "1024,768"),
                "--mute-audio", "--autoplay-policy=no-user-gesture-required"));
        if ("1".equals(System.getenv("HL_CHROME_GPU"))) {
            cmd.addAll(List.of("--use-angle=d3d11", "--enable-gpu", "--ignore-gpu-blocklist"));
        } else {
            cmd.addAll(List.of("--use-angle=swiftshader", "--enable-unsafe-swiftshader"));
        }
        for (String extra : System.getenv().getOrDefault("HL_CHROME_ARGS", "").trim().split(" +")) {
            if (!extra.isEmpty()) {
                cmd.add(extra);
            }
        }
        cmd.add("about:blank");
        if (TESTBED != null) {
            // Chrome through the test bed: it swaps the GPU and window switches for the profile's and
            // sets every page up before its first script runs. Its [testbed] lines go to chrome.log.
            String src = System.getProperty("jdk.launcher.sourcefile");
            Path tools = src != null ? Path.of(src).toAbsolutePath().getParent() : Path.of("spike/browser-client/tools");
            cmd.addAll(0, List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                    tools.resolve("Testbed.java").toString(), "launch", TESTBED));
        }
        String affinity = blankToNull(System.getenv("HL_AFFINITY"));
        if (affinity != null) {
            // Chrome held to these logical CPUs (a hex mask, as cmd's start /affinity), so tests
            // running side by side don't share cores: its processes inherit the mask
            cmd.addAll(0, List.of("cmd.exe", "/c", "start", "\"\"", "/b", "/wait", "/affinity", affinity));
        }
        chromeLog = out.resolve("chrome.log");
        Process p = new ProcessBuilder(cmd)
                .redirectErrorStream(true).redirectOutput(chromeLog.toFile()).start();
        // Killed from outside (Ctrl+C, the shell that started it stopped): the browser goes too. A
        // forced kill of this process runs nothing, so its runner kills the process tree instead
        Thread reaper = new Thread(() -> {
            p.descendants().forEach(ProcessHandle::destroyForcibly);
            p.destroyForcibly();
        });
        Runtime.getRuntime().addShutdownHook(reaper);
        try {
            String target = null;
            // The test bed compiles itself and finds the GPU first: give it longer
            for (int i = 0; i < (TESTBED != null ? 150 : 50) && target == null; i++) {
                Thread.sleep(200);
                try {
                    if (port.equals("0")) {
                        Path active = profile.resolve("DevToolsActivePort");
                        if (!Files.exists(active)) {
                            continue;
                        }
                        List<String> lines = Files.readAllLines(active);
                        if (lines.isEmpty() || lines.get(0).isBlank()) {
                            continue;   // being written
                        }
                        port = lines.get(0).trim();
                    }
                    String json = HTTP.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/json")).build(),
                            HttpResponse.BodyHandlers.ofString()).body();
                    Matcher m = Pattern.compile("\"type\": \"page\"[\\s\\S]*?\"webSocketDebuggerUrl\": \"([^\"]+)\"").matcher(json);
                    if (m.find()) {
                        target = m.group(1);
                    }
                } catch (IOException e) {
                    // not up yet
                }
            }
            if (target == null) {
                throw new IllegalStateException("Chrome's DevTools endpoint didn't come up");
            }
            ws = HTTP.newWebSocketBuilder().buildAsync(URI.create(target), new Listener()).get(10, TimeUnit.SECONDS);
            call("Runtime.enable", "{}");
            call("Page.enable", "{}");
            // Every page gets a recorder (window.__hlRec), installed before the page's own scripts so
            // it can tap the game's audio output: rec:start / rec:stop work on any page
            call("Page.addScriptToEvaluateOnNewDocument", "{\"source\":" + quote(RECORDER) + "}");
            started = now();
            if (TESTBED != null) {
                say("testbed " + testbedLines().stream().findFirst().orElse("(no [testbed] line in chrome.log)"));
            }
            call("Page.navigate", "{\"url\":\"" + url + "\"}");
            say("loading " + url + (TESTBED != null ? " (test bed " + TESTBED + ")"
                    : System.getenv("HL_CHROME_GPU") != null ? " (GPU)" : " (SwiftShader)"));
            try {
                for (int i = 3; i < a.length; i++) {
                    step(a[i], out);
                }
                if (TESTBED != null) {
                    step("bed", out);
                    say("testbed: " + testbedLines().stream().filter(l -> l.startsWith("applied")).count()
                            + " pages set up (chrome.log)");
                }
                say("stats " + eval(STATS));
            } catch (java.util.concurrent.TimeoutException e) {
                say("TIMEOUT: the page stopped answering (main thread busy)");
            } finally {
                List<String> c = snapshot();
                Files.write(out.resolve("console.txt"), c);
                say("console: " + c.size() + " lines in " + out.resolve("console.txt"));
            }
            try {
                call("Browser.close", "{}");
            } catch (Exception e) {
                // a hung page: the process is killed below
            }
        } finally {
            p.waitFor(5, TimeUnit.SECONDS);
            // Under the test bed, p is its Java and Chrome is below it
            p.descendants().forEach(ProcessHandle::destroyForcibly);
            p.destroyForcibly();
            // The temp profile goes with its browser (it holds the game data the page downloaded,
            // 60 MB and more a run); HL_KEEP_PROFILE=1 keeps it
            if (!"1".equals(System.getenv("HL_KEEP_PROFILE"))) {
                deleteProfile(profile);
            }
        }
    }

    /** Removes a temp profile, best effort: Chrome may hold a file for a moment after it exits. */
    static void deleteProfile(Path dir) {
        for (int i = 0; i < 5 && Files.exists(dir); i++) {
            try (var walk = Files.walk(dir)) {
                walk.sorted(java.util.Comparator.reverseOrder()).forEach(f -> f.toFile().delete());
            } catch (IOException | java.io.UncheckedIOException e) {
                // tried again below
            }
            if (Files.exists(dir)) {
                try {
                    Thread.sleep(500);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }
    }

    /** The test bed's lines in chrome.log, without their [testbed] prefix */
    static List<String> testbedLines() {
        try {
            return Files.readAllLines(chromeLog).stream().filter(l -> l.startsWith("[testbed] "))
                    .map(l -> l.substring("[testbed] ".length())).toList();
        } catch (IOException | java.io.UncheckedIOException e) {
            return List.of();
        }
    }

    /** What the page sees of the machine: the renderer, the display's rate over a second, the viewport, a fixed job's time */
    static final String BED = "(async()=>{const c=document.createElement('canvas');const g=c.getContext('webgl2')||c.getContext('webgl');"
            + "let r='no WebGL';if(g){const e=g.getExtension('WEBGL_debug_renderer_info');r=g.getParameter(e?e.UNMASKED_RENDERER_WEBGL:g.RENDERER);"
            + "const l=g.getExtension('WEBGL_lose_context');if(l)l.loseContext()}"
            + "const hz=await new Promise(res=>{let n=0,t0=0;const f=t=>{if(!t0)t0=t;else n++;if(t-t0>=1000)res(Math.round(n*1000/(t-t0)));"
            + "else requestAnimationFrame(f)};requestAnimationFrame(f)});"
            + "const j0=performance.now();let x=0;for(let i=0;i<2e6;i++)x+=Math.sqrt(i)*Math.sin(i);const a=[];"
            + "for(let i=0;i<20000;i++)a.push({i:i,v:String(x+i)});JSON.parse(JSON.stringify(a));a.sort((p,q)=>q.v<p.v?-1:1);"
            + "return JSON.stringify({renderer:r,displayHz:hz,viewport:innerWidth+'x'+innerHeight,screen:screen.width+'x'+screen.height,"
            + "jobMs:Math.round(performance.now()-j0),testbedDisplay:window.__testbedDisplay?window.__testbedDisplay.hz:null})})()";

    /** The injected recorder: canvas plus a tap on every audio node connected to the speakers. */
    static final String RECORDER = "(()=>{const taps=new Map();const c=AudioNode.prototype.connect;"
            + "AudioNode.prototype.connect=function(t,...r){const x=c.call(this,t,...r);if(t instanceof AudioDestinationNode){"
            + "let d=taps.get(t.context);if(!d){d=t.context.createMediaStreamDestination();taps.set(t.context,d)}c.call(this,d)}return x};"
            + "window.__hlRec={start(){const cv=document.querySelector('canvas');const tr=[...cv.captureStream(30).getVideoTracks()];"
            + "for(const d of taps.values())tr.push(...d.stream.getAudioTracks());const ch=[];"
            + "const rec=new MediaRecorder(new MediaStream(tr),{mimeType:'video/webm;codecs=vp9,opus',videoBitsPerSecond:4e6});"
            + "rec.ondataavailable=e=>e.data.size&&ch.push(e.data);rec.start(1000);let peak=0;"
            + "const ms=[...taps.keys()].map(x=>{const a=x.createAnalyser();a.fftSize=2048;x.createMediaStreamSource(taps.get(x).stream).connect(a);return a});"
            + "const b=new Float32Array(2048);const tm=setInterval(()=>{for(const a of ms){a.getFloatTimeDomainData(b);for(const v of b)peak=Math.max(peak,Math.abs(v))}},50);"
            + "this.cur={rec,ch,tm,get peak(){return peak}};return 'recording, audio tracks: '+(tr.length-1)},"
            + "stop(){return new Promise(res=>{const {rec,ch,tm}=this.cur;clearInterval(tm);rec.onstop=async()=>{"
            + "const u=new Uint8Array(await new Blob(ch,{type:'video/webm'}).arrayBuffer());let s='';"
            + "for(let i=0;i<u.length;i+=32768)s+=String.fromCharCode.apply(null,u.subarray(i,i+32768));res(btoa(s))};rec.stop()})},"
            + "peak(){return this.cur?this.cur.peak:0}}})()";

    static final String STATS = "JSON.stringify(Object.assign({},window.hl||{},{log:undefined,libs:undefined,"
            + "now:Math.round(performance.now())}))";

    static void step(String s, Path out) throws Exception {
        String[] f = s.split(":", 2);
        String arg = f.length > 1 ? f[1] : "";
        switch (f[0]) {
            case "wait" -> Thread.sleep((long) (Double.parseDouble(arg) * 1000));
            case "shot" -> shot(out.resolve(arg + ".png"));
            case "cmd" -> say("cmd " + arg + ": " + eval("hl.cmd(" + quote(arg) + ")"));
            case "fps" -> say("fps over " + arg + " s: " + eval("hl.fps(" + arg + ")", true));
            case "stats" -> say("stats " + eval(STATS));
            case "bed" -> say("bed " + (TESTBED != null ? TESTBED + " " : "") + eval(BED, true));
            case "eval" -> say("eval " + arg + " = " + eval(arg, true));
            case "evalsave" -> {
                // evalsave:FILE:EXPRESSION (the expression's string value into a file in the out dir)
                int cut = arg.indexOf(':');
                String v = eval(arg.substring(cut + 1), true).replace("\\\\", "\\");
                Files.writeString(out.resolve(arg.substring(0, cut)), v);
                say("evalsave " + arg.substring(0, cut) + ": " + v.length() + " chars");
            }
            case "go" -> {
                // go:URL (path on the page's site or a full URL): a new page, same browser profile
                String origin = eval("location.origin").replace("\"", "");
                String url = arg.startsWith("/") ? origin + arg : arg;
                call("Page.navigate", "{\"url\":" + quote(url) + "}");
                // the network throttle doesn't carry over to the new document: set it again there
                for (int i = 0; i < 40 && !eval("location.href").contains(url); i++) {
                    Thread.sleep(25);
                }
                if (lastNet != null) {
                    step("net:" + lastNet, out);
                }
                say("go " + url);
            }
            case "clear" -> {
                // clear:TYPES (Storage.clearDataForOrigin, e.g. indexeddb or all) for the page's site
                String origin = eval("location.origin").replace("\"", "");
                String r = call("Storage.clearDataForOrigin", "{\"origin\":" + quote(origin) + ",\"storageTypes\":" + quote(arg) + "}");
                // and the HTTP cache (packs are cached for good; cache hits ignore the throttle)
                call("Network.enable", "{}");
                r += " " + call("Network.clearBrowserCache", "{}");
                say("clear " + arg + " and the HTTP cache for " + origin + ": " + r);
            }
            case "net" -> {
                // net:MBIT[,LATENCY_MS] (throttle downloads; each request's added round trip, default
                // 5 ms), net:0 (offline), net:off (no throttling)
                if (TESTBED != null && TESTBED.contains(":") && !TESTBED.endsWith(":lan") && !TESTBED.endsWith(":none")) {
                    say("net:" + arg + " ignored: the test bed's profile " + TESTBED + " sets the network");
                    return;
                }
                call("Network.enable", "{}");
                if (arg.equals("off")) {
                    call("Network.emulateNetworkConditions", "{\"offline\":false,\"latency\":0,\"downloadThroughput\":-1,\"uploadThroughput\":-1}");
                } else if (arg.equals("0")) {
                    call("Network.emulateNetworkConditions", "{\"offline\":true,\"latency\":0,\"downloadThroughput\":0,\"uploadThroughput\":0}");
                } else {
                    String[] nv = arg.split(",");
                    long bps = (long) (Double.parseDouble(nv[0]) * 1_000_000 / 8);
                    long latency = nv.length > 1 ? Long.parseLong(nv[1].trim()) : 5;
                    call("Network.emulateNetworkConditions", "{\"offline\":false,\"latency\":" + latency + ",\"downloadThroughput\":" + bps
                            + ",\"uploadThroughput\":" + bps + "}");
                }
                lastNet = arg.equals("off") ? null : arg;
                say("net " + arg);
            }
            case "rec" -> {
                // rec:start, rec:stop:FILE (WebM of the canvas and the game's sound)
                if (arg.equals("start")) {
                    say("rec " + eval("window.__hlRec.start()"));
                } else {
                    say("rec peak audio level " + eval("window.__hlRec.peak().toFixed(2)"));
                    String b64 = eval("window.__hlRec.stop()", true);
                    byte[] data = Base64.getDecoder().decode(b64);
                    Files.write(out.resolve(arg.substring("stop:".length())), data);
                    say("rec saved " + arg.substring("stop:".length()) + ": " + data.length + " bytes");
                }
            }
            case "save" -> {
                // save:PATH IN THE PAGE'S FILE SYSTEM:FILE IN THE OUT DIR
                int cut = arg.lastIndexOf(':');
                String b64 = eval("(()=>{try{const d=FS.readFile(" + quote(arg.substring(0, cut)) + ");let s='';"
                        + "for(let i=0;i<d.length;i+=32768)s+=String.fromCharCode.apply(null,d.subarray(i,i+32768));"
                        + "return btoa(s)}catch(e){return 'ERROR '+e}})()");
                if (b64.startsWith("ERROR")) {
                    say("save " + arg + ": " + b64);
                } else {
                    byte[] data = Base64.getDecoder().decode(b64);
                    Files.write(out.resolve(arg.substring(cut + 1)), data);
                    say("save " + arg + ": " + data.length + " bytes");
                }
            }
            case "type" -> {
                // One key event per character, carrying its text: SDL's Emscripten port turns
                // keypress events into text input (Input.insertText fires none)
                for (char ch : arg.toCharArray()) {
                    String t = quote(String.valueOf(ch));
                    call("Input.dispatchKeyEvent", "{\"type\":\"keyDown\",\"key\":" + t + ",\"text\":" + t
                            + ",\"unmodifiedText\":" + t + ",\"windowsVirtualKeyCode\":" + (int) Character.toUpperCase(ch) + "}");
                    call("Input.dispatchKeyEvent", "{\"type\":\"keyUp\",\"key\":" + t
                            + ",\"windowsVirtualKeyCode\":" + (int) Character.toUpperCase(ch) + "}");
                    Thread.sleep(20);
                }
                say("type " + arg);
            }
            case "click" -> {
                mouse("mousePressed", 512, 384);
                mouse("mouseReleased", 512, 384);
                say("click");
            }
            case "clickat" -> {
                String[] xy = arg.split(",");
                int x = Integer.parseInt(xy[0].trim()), y = Integer.parseInt(xy[1].trim());
                mouse("mouseMoved", x, y);
                Thread.sleep(50);
                mouse("mousePressed", x, y);
                Thread.sleep(50);
                mouse("mouseReleased", x, y);
                say("clickat " + arg);
            }
            case "moveto" -> {
                String[] xy = arg.split(",");
                mouse("mouseMoved", Integer.parseInt(xy[0].trim()), Integer.parseInt(xy[1].trim()));
                say("moveto " + arg);
            }
            case "cpu" -> {
                // cpu:RATE slows the page's CPU RATE times (DevTools' throttling; 1 = full speed)
                if (TESTBED != null) {
                    say("cpu:" + arg + " ignored: the test bed's profile " + TESTBED + " sets the CPU");
                    return;
                }
                say("cpu throttling x" + arg + ": " + call("Emulation.setCPUThrottlingRate", "{\"rate\":" + Double.parseDouble(arg) + "}"));
            }
            case "keydown" -> {
                key(arg, true);
                say("keydown " + arg);
            }
            case "keyup" -> {
                key(arg, false);
                say("keyup " + arg);
            }
            case "clickon" -> {
                // clickon:SELECTOR: a real click (a user gesture, as for opening a tab) on an element's middle
                String r = eval("(()=>{const e=document.querySelector(" + quote(arg) + ");if(!e)return '';"
                        + "const b=e.getBoundingClientRect();return Math.round(b.x+b.width/2)+','+Math.round(b.y+b.height/2)})()")
                        .replace("\"", "");
                if (!r.contains(",")) {
                    say("clickon " + arg + ": not found");
                    return;
                }
                int x = Integer.parseInt(r.split(",")[0]), y = Integer.parseInt(r.split(",")[1]);
                mouse("mousePressed", x, y);
                mouse("mouseReleased", x, y);
                say("clickon " + arg + " at " + r);
            }
            case "key" -> {
                String[] k = arg.split(":");
                key(k[0], true);
                Thread.sleep(k.length > 1 ? Long.parseLong(k[1]) : 100);
                key(k[0], false);
                say("key " + arg);
            }
            case "log" -> {
                List<String> c = snapshot();
                int n = Integer.parseInt(arg);
                say("--- console (last " + n + ") ---");
                c.subList(Math.max(0, c.size() - n), c.size()).forEach(System.out::println);
            }
            case "until" -> {
                int cut = arg.lastIndexOf(':');
                Pattern re = Pattern.compile(arg.substring(0, cut));
                long deadline = now() + (long) (Double.parseDouble(arg.substring(cut + 1)) * 1000);
                String hit = null;
                while (hit == null && now() < deadline) {
                    for (String line : snapshot()) {
                        if (re.matcher(line).find()) {
                            hit = line;
                        }
                    }
                    if (hit == null) {
                        Thread.sleep(250);
                    }
                }
                say(hit != null ? "until /" + re + "/: " + hit : "until /" + re + "/: TIMED OUT");
            }
            default -> throw new IllegalArgumentException("unknown step " + s);
        }
    }

    static void say(String s) {
        System.out.printf("[%6.1f s] %s%n", (now() - started) / 1000.0, s);
    }

    static List<String> snapshot() {
        synchronized (console) {
            return new ArrayList<>(console);
        }
    }

    static final Map<String, Object[]> KEYS = Map.ofEntries(
            Map.entry("w", new Object[]{"w", "KeyW", 87}), Map.entry("a", new Object[]{"a", "KeyA", 65}),
            Map.entry("s", new Object[]{"s", "KeyS", 83}), Map.entry("d", new Object[]{"d", "KeyD", 68}),
            Map.entry("e", new Object[]{"e", "KeyE", 69}), Map.entry("grave", new Object[]{"`", "Backquote", 192}),
            Map.entry("space", new Object[]{" ", "Space", 32}), Map.entry("enter", new Object[]{"Enter", "Enter", 13}),
            Map.entry("escape", new Object[]{"Escape", "Escape", 27}), Map.entry("ctrl", new Object[]{"Control", "ControlLeft", 17}),
            Map.entry("up", new Object[]{"ArrowUp", "ArrowUp", 38}), Map.entry("down", new Object[]{"ArrowDown", "ArrowDown", 40}),
            Map.entry("left", new Object[]{"ArrowLeft", "ArrowLeft", 37}), Map.entry("right", new Object[]{"ArrowRight", "ArrowRight", 39}),
            Map.entry("tab", new Object[]{"Tab", "Tab", 9}));

    static void key(String name, boolean down) throws Exception {
        Object[] k = KEYS.get(name);
        if (k == null && name.length() == 1 && Character.isLetterOrDigit(name.charAt(0))) {
            // any letter or digit: its own key, code and virtual key code
            char c = name.charAt(0);
            String code = Character.isDigit(c) ? "Digit" + c : "Key" + Character.toUpperCase(c);
            k = new Object[]{String.valueOf(c), code, (int) Character.toUpperCase(c)};
        }
        if (k == null) {
            throw new IllegalArgumentException("unknown key " + name);
        }
        call("Input.dispatchKeyEvent", "{\"type\":\"" + (down ? "keyDown" : "keyUp") + "\",\"key\":" + quote((String) k[0])
                + ",\"code\":\"" + k[1] + "\",\"windowsVirtualKeyCode\":" + k[2] + ",\"nativeVirtualKeyCode\":" + k[2] + "}");
    }

    static void mouse(String type, int x, int y) throws Exception {
        call("Input.dispatchMouseEvent", "{\"type\":\"" + type + "\",\"x\":" + x + ",\"y\":" + y
                + ",\"button\":\"left\",\"clickCount\":1}");
    }

    static void shot(Path file) throws Exception {
        String r = call("Page.captureScreenshot", "{\"format\":\"png\"}");
        Matcher m = Pattern.compile("\"data\":\"([^\"]+)\"").matcher(r);
        if (m.find()) {
            Files.write(file, Base64.getDecoder().decode(m.group(1)));
            say("screenshot " + file);
        }
    }

    static String eval(String expr) throws Exception {
        return eval(expr, false);
    }

    static String eval(String expr, boolean await) throws Exception {
        String r = call("Runtime.evaluate", "{\"expression\":" + quote(expr) + ",\"returnByValue\":true"
                + (await ? ",\"awaitPromise\":true" : "") + "}");
        Matcher m = Pattern.compile("\"value\":(\"(?:[^\"\\\\]++|\\\\.)*+\"|[^,}]+)").matcher(r);
        if (!m.find()) {
            return r;
        }
        String v = m.group(1);
        return v.startsWith("\"") ? v.substring(1, v.length() - 1).replace("\\\"", "\"") : v;
    }

    static String quote(String s) {
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    static String call(String method, String params) throws Exception {
        int id = ids.incrementAndGet();
        CompletableFuture<String> f = new CompletableFuture<>();
        pending.put(id, f);
        ws.sendText("{\"id\":" + id + ",\"method\":\"" + method + "\",\"params\":" + params + "}", true).get();
        return f.get(Long.parseLong(System.getenv().getOrDefault("HL_CALL_TIMEOUT", "30")), TimeUnit.SECONDS);
    }

    static final class Listener implements WebSocket.Listener {
        private final StringBuilder buf = new StringBuilder();

        @Override
        public CompletionStage<?> onText(WebSocket w, CharSequence data, boolean last) {
            buf.append(data);
            if (last) {
                String msg = buf.toString();
                buf.setLength(0);
                Matcher m = Pattern.compile("^\\{\"id\":(\\d+),").matcher(msg);
                if (m.find()) {
                    CompletableFuture<String> f = pending.remove(Integer.parseInt(m.group(1)));
                    if (f != null) {
                        f.complete(msg);
                    }
                } else if (msg.contains("\"Runtime.consoleAPICalled\"")) {
                    Matcher v = Pattern.compile("\"value\":\"((?:[^\"\\\\]++|\\\\.)*+)\"").matcher(msg);
                    StringBuilder line = new StringBuilder();
                    while (v.find()) {
                        line.append(v.group(1)).append(' ');
                    }
                    synchronized (console) {
                        console.add(line.toString().replace("\\n", " ").replace("\\\"", "\"").trim());
                    }
                } else if (msg.contains("\"Runtime.exceptionThrown\"")) {
                    Matcher v = Pattern.compile("\"description\":\"((?:[^\"\\\\]++|\\\\.)*+)\"").matcher(msg);
                    synchronized (console) {
                        console.add("EXCEPTION " + (v.find() ? v.group(1).replace("\\n", " | ") : msg));
                    }
                }
            }
            w.request(1);
            return null;
        }
    }
}
