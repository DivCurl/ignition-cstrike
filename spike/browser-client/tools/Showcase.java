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

import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.SimpleFileServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Screenshots and recordings for the README: drives Chrome (headless, on the machine's GPU) over
 * the DevTools protocol (JDK only) through a script of steps against a gateway, recording the
 * game's canvas and its sound (WebM: VP9 and Opus) and saving screenshots. DevTools port:
 * HL_CDP_PORT (default: a free one Chrome chooses).
 *
 * java Showcase.java <chrome.exe> <script> <out dir> [profile dir]
 *
 * The script: one step a line ("#" comments). Reuse the profile: the game data stays in it.
 *   size W H                      the window (before "page"); the play page's bar takes ~35 px
 *   page URL                      open a page (the gateway's start page first)
 *   js EXPRESSION                 run JavaScript on the page, print its value (promises awaited)
 *   start MAP [SKILL]             a new single-player game on that map (skill 1 to 3, default 2)
 *   host MAP [NAME]               create a deathmatch on that map and join it
 *   join MATCH [NAME]             join a match by its id
 *   waitload                      wait for the level (the loading card gone), then 3 s more
 *   cmd TEXT                      a console command (the play page's hl.cmd)
 *   cheats                        sv_cheats 1 and the engine's entity tools (single-player)
 *   look YAW PITCH                turn the view there (read back with viewpos, corrected)
 *   at X Y Z YAW PITCH            move the player there, X Y Z the eye as viewpos prints it (cheats)
 *   ahead CLASS DIST [SIDE] [UP]  create an entity DIST units ahead (SIDE to the right), facing
 *                                 the player (needs cheats; only monsters the map already has:
 *                                 the others' models aren't loaded)
 *   hold KEY MS | down KEY | up KEY   a key (w a s d e space ctrl left right up down)
 *   turn DEG MS                   turn DEG (left +) over MS, smoothly (cl_yawspeed for the time)
 *   sleep MS
 *   shot FILE [page]              screenshot of the canvas (or the whole page) to out dir
 *   rec start | rec pause | rec resume | rec stop FILE   a recording on this page; paused parts
 *                                 are left out (a new game is a new page: one file a scene)
 *   mark, then count LABEL REGEX  the console lines matching since the mark, with the play page's
 *                                 network counts (hl.netStats) and, in a match, the round trip
 *   cut FILE CLIP=CAPTION; ...    join recordings from out dir into FILE, each faded in and out
 *                                 with its caption, the sound at 75% (the game's peaks over full
 *                                 scale); out dir is served on a local port for it
 */
public class Showcase {
    static final HttpClient HTTP = HttpClient.newHttpClient();
    static WebSocket ws;
    static final AtomicInteger ids = new AtomicInteger();
    static final Map<Integer, CompletableFuture<String>> pending = new ConcurrentHashMap<>();
    static Path out;

    /** Before the page's scripts: every audio node connected to the speakers is also tapped, for the recorder */
    static final String RECORDER = String.join("\n",
            "(() => {",
            "  const taps = new Map(), connect = AudioNode.prototype.connect;",
            "  AudioNode.prototype.connect = function (target, ...rest) {",
            "    const r = connect.call(this, target, ...rest);",
            "    if (target instanceof AudioDestinationNode) {",
            "      let tap = taps.get(target.context);",
            "      if (!tap) { tap = target.context.createMediaStreamDestination(); taps.set(target.context, tap); }",
            "      connect.call(this, tap);",
            "    }",
            "    return r;",
            "  };",
            "  const log = [], cl = console.log;   // the engine's console output (play.js prints it with console.log)",
            "  console.log = function (...a) { log.push(a.join(' ')); if (log.length > 20000) log.shift(); return cl.apply(this, a); };",
            "  window.__show = {",
            "    log,",
            "    start() {",
            "      const canvas = document.getElementById('canvas');",
            "      const tracks = [...canvas.captureStream(30).getVideoTracks()];",
            "      for (const t of taps.values()) tracks.push(...t.stream.getAudioTracks());",
            "      const types = ['video/webm;codecs=vp9,opus', 'video/webm'];",
            "      const type = types.find(t => MediaRecorder.isTypeSupported(t));",
            "      const chunks = [];",
            "      const rec = new MediaRecorder(new MediaStream(tracks), { mimeType: type, videoBitsPerSecond: 8e6, audioBitsPerSecond: 160e3 });",
            "      rec.ondataavailable = e => e.data.size && chunks.push(e.data);",
            "      rec.start(1000);",
            "      const meters = [...taps.keys()].map(ctx => { const a = ctx.createAnalyser(); a.fftSize = 2048;",
            "        ctx.createMediaStreamSource(taps.get(ctx).stream).connect(a); return a; });",
            "      const buf = new Float32Array(2048);",
            "      this.cur = { rec, chunks, type, peak: 0 };",
            "      this.cur.timer = setInterval(() => { for (const a of meters) { a.getFloatTimeDomainData(buf);",
            "        for (const v of buf) this.cur.peak = Math.max(this.cur.peak, Math.abs(v)); } }, 50);",
            "      return type + ', ' + canvas.width + 'x' + canvas.height + ', audio tracks: ' + (tracks.length - 1);",
            "    },",
            "    stop(name) {",
            "      const { rec, chunks, type } = this.cur;",
            "      clearInterval(this.cur.timer);",
            "      return new Promise(res => {",
            "        rec.onstop = () => {",
            "          const a = document.createElement('a');",
            "          a.href = URL.createObjectURL(new Blob(chunks, { type: type.split(';')[0] }));",
            "          a.download = name; document.body.appendChild(a); a.click();",
            "          res('saved ' + name + ', ' + chunks.reduce((n, c) => n + c.size, 0) + ' bytes, loudest ' + this.cur.peak.toFixed(3));",
            "        };",
            "        rec.stop();",
            "      });",
            "    }",
            "  };",
            "})();");

    /**
     * The page "cut" records: each clip played into a canvas, faded in and out, captioned. Its
     * videos are in the page (Chrome decodes only the sound of one outside it) and its canvas is a
     * software one (willReadFrequently; a GPU 2D canvas can record black headless). A recorder's
     * WebM has no duration, so each clip is first seeked to its end to learn it.
     */
    static final String CUT_PAGE = """
            <!doctype html><meta charset="utf-8"><body style="margin:0;background:#000">
            <canvas id="c" width="1280" height="720"></canvas>
            <script>
            async function cut(list, name) {
              const c = document.getElementById('c'), g = c.getContext('2d', { willReadFrequently: true });
              // The joined clip at the recordings' own size (the first one's)
              const probe = document.createElement('video');
              probe.src = list[0][0];
              await new Promise((ok, bad) => { probe.onloadedmetadata = ok; probe.onerror = () => bad(new Error('cannot load ' + list[0][0])); });
              c.width = probe.videoWidth || 1280;
              c.height = probe.videoHeight || 720;
              const W = c.width, H = c.height, k = H / 720;
              const ac = new AudioContext(), dest = ac.createMediaStreamDestination();
              await ac.resume();
              const tracks = [...c.captureStream(30).getVideoTracks(), ...dest.stream.getAudioTracks()];
              const rec = new MediaRecorder(new MediaStream(tracks), { mimeType: 'video/webm;codecs=vp9,opus',
                videoBitsPerSecond: 8e6 * k * k, audioBitsPerSecond: 160e3 });
              const chunks = [];
              rec.ondataavailable = e => e.data.size && chunks.push(e.data);
              rec.start(1000);
              const FADE = 0.6;
              for (const [file, caption] of list) {
                const v = document.createElement('video');
                v.style.cssText = 'position:fixed;right:0;bottom:0;width:4px;height:4px;opacity:0.01';
                v.src = file;
                document.body.appendChild(v);
                await new Promise((ok, bad) => { v.onloadedmetadata = ok; v.onerror = () => bad(new Error('cannot load ' + file)); });
                v.currentTime = 1e9;
                await new Promise(ok => { v.onseeked = ok; });
                const d = v.duration;
                v.currentTime = 0;
                await new Promise(ok => { v.onseeked = ok; });
                const gain = ac.createGain();
                ac.createMediaElementSource(v).connect(gain).connect(dest);
                const t0 = ac.currentTime;
                gain.gain.setValueAtTime(0, t0);
                gain.gain.linearRampToValueAtTime(0.75, t0 + FADE);
                gain.gain.setValueAtTime(0.75, t0 + Math.max(FADE, d - FADE));
                gain.gain.linearRampToValueAtTime(0, t0 + d);
                await v.play();
                await new Promise(done => {
                  const draw = () => {
                    const t = v.currentTime, a = Math.max(0, Math.min(1, t / FADE, (d - t) / FADE));
                    g.globalAlpha = 1; g.fillStyle = '#000'; g.fillRect(0, 0, W, H);
                    g.globalAlpha = a; g.drawImage(v, 0, 0, W, H);
                    if (caption) {
                      g.font = '600 ' + Math.round(30 * k) + 'px Segoe UI, Helvetica, Arial, sans-serif';
                      g.shadowColor = 'rgba(0,0,0,0.9)'; g.shadowBlur = 8; g.fillStyle = '#fff';
                      g.fillText(caption, Math.round(44 * k), Math.round(64 * k)); g.shadowBlur = 0;
                    }
                    if (v.ended || t >= d) done(); else requestAnimationFrame(draw);
                  };
                  draw();
                });
                v.remove();
              }
              g.globalAlpha = 1; g.fillStyle = '#000'; g.fillRect(0, 0, W, H);
              await new Promise(ok => setTimeout(ok, 300));
              return new Promise(res => {
                rec.onstop = () => {
                  const a = document.createElement('a');
                  a.href = URL.createObjectURL(new Blob(chunks, { type: 'video/webm' }));
                  a.download = name; document.body.appendChild(a); a.click();
                  res('saved ' + name + ', ' + chunks.reduce((n, c) => n + c.size, 0) + ' bytes');
                };
                rec.stop();
              });
            }
            </script>
            """;

    public static void main(String[] a) throws Exception {
        if (a.length < 3) {
            System.err.println("usage: java Showcase.java <chrome.exe> <script> <out dir> [profile dir]");
            System.exit(1);
        }
        String chrome = a[0];
        List<String> steps = Files.readAllLines(Path.of(a[1]));
        out = Path.of(a[2]).toAbsolutePath();
        Files.createDirectories(out);
        Path profile = a.length > 3 ? Path.of(a[3]).toAbsolutePath() : Files.createTempDirectory("hlshow-");
        Files.createDirectories(profile);
        String size = "1920,1115";
        for (String s : steps) {
            if (s.startsWith("size ")) {
                size = s.substring(5).trim().replace(' ', ',');
            }
        }
        // A free port of Chrome's choosing (0) unless one is given; Chrome writes the port it took
        // to DevToolsActivePort in the profile (a stale one from the last run is removed first)
        String port = System.getenv().getOrDefault("HL_CDP_PORT", "0");
        Path active = profile.resolve("DevToolsActivePort");
        Files.deleteIfExists(active);
        List<String> cmd = new ArrayList<>(List.of(chrome, "--headless=new", "--remote-debugging-port=" + port,
                "--user-data-dir=" + profile, "--window-size=" + size, "--force-device-scale-factor=1",
                "--mute-audio", "--autoplay-policy=no-user-gesture-required",
                "--use-angle=d3d11", "--enable-gpu", "--ignore-gpu-blocklist",
                // the GPU's video encoder broke the GPU process at the recorder's start (GPU state invalid)
                "--disable-accelerated-video-encode", "about:blank"));
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).redirectOutput(out.resolve("chrome.log").toFile()).start();
        try {
            String target = null;
            for (int i = 0; i < 50 && target == null; i++) {
                Thread.sleep(200);
                try {
                    if (port.equals("0")) {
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
            String[] wh = size.split(",");
            call("Emulation.setDeviceMetricsOverride", "{\"width\":" + wh[0] + ",\"height\":" + wh[1]
                    + ",\"deviceScaleFactor\":1,\"mobile\":false}");
            call("Page.addScriptToEvaluateOnNewDocument", "{\"source\":" + quote(RECORDER) + "}");
            call("Browser.setDownloadBehavior", "{\"behavior\":\"allow\",\"downloadPath\":" + quote(out.toString()) + "}");
            for (String raw : steps) {
                String s = raw.trim();
                if (s.isEmpty() || s.startsWith("#") || s.startsWith("size ")) {
                    continue;
                }
                System.out.println("> " + s);
                step(s);
            }
        } finally {
            try {
                call("Browser.close", "{}");
            } catch (Exception e) {
                // gone already
            }
            p.waitFor(5, TimeUnit.SECONDS);
            p.destroyForcibly();
        }
    }

    static void step(String s) throws Exception {
        String[] w = s.split("\\s+");
        String rest = s.indexOf(' ') > 0 ? s.substring(s.indexOf(' ') + 1) : "";
        switch (w[0]) {
            case "page":
                call("Page.navigate", "{\"url\":" + quote(rest) + "}");
                Thread.sleep(3000);
                break;
            case "js":
                System.out.println("  " + eval(rest, true));
                break;
            case "start": {   // as [Start Game]: a new game id; an anonymous game's saves go with it
                String game = HexFormat.of().formatHex(new SecureRandom().generateSeed(16));
                go("/system/cstrike/play?map=" + w[1] + "&skill=" + (w.length > 2 ? w[2] : "2") + "&game=" + game);
                break;
            }
            case "host": {    // host MAP [NAME]: as Host and Play on the start page
                home();
                String id = "";
                for (int i = 0; i < 40; i++) {   // the server may still be getting ready
                    id = eval("fetch('/system/cstrike/mp/create',{method:'POST',body:new URLSearchParams({map:" + jsq(w[1])
                            + ",timeLimit:'20',name:" + jsq(w.length > 2 ? w[2] : "Player") + "})}).then(r=>r.json())"
                            + ".then(j=>j.id||('error '+JSON.stringify(j)))", true);
                    if (id.contains("already host")) {   // one match per host: end the last run's
                        System.out.println("  " + eval("fetch('/system/cstrike/mp/matches').then(r=>r.json()).then(j=>Promise.all("
                                + "(j.matches||[]).map(m=>fetch('/system/cstrike/mp/end',{method:'POST',body:new URLSearchParams({id:m.id})})"
                                + ".then(r=>m.id+' '+r.status)))).then(a=>'ended earlier matches: '+a.join(', '))", true));
                        Thread.sleep(2000);
                        continue;
                    }
                    if (!id.contains("getting ready")) {
                        break;
                    }
                    Thread.sleep(1000);
                }
                System.out.println("  match " + id);
                if (id.startsWith("error")) {
                    throw new IllegalStateException("host failed: " + id);
                }
                joinMatch(id, w.length > 2 ? w[2] : "Player");
                break;
            }
            case "join":
                home();
                joinMatch(w[1], w.length > 2 ? w[2] : "Player");
                break;
            case "mark":    // start counting console lines from here
                eval("__show.log.length=0");
                break;
            case "count":   // count LABEL REGEX: console lines matching since "mark", and the network counts
                System.out.println("  " + w[1] + ": " + eval("(()=>{const re=new RegExp(" + jsq(s.split("\\s+", 3)[2])
                        + ");const n=__show.log.filter(l=>re.test(l)).length;"
                        + "return n+' lines, net '+JSON.stringify(hl.netStats?hl.netStats():null)"
                        + "+(typeof match==='object'&&match.rtt?', rtt '+Math.round(match.rtt)+' ms':'')})()"));
                break;
            case "waitload": {
                long until = System.currentTimeMillis() + 300_000;
                while (true) {
                    // ...and the engine in the game (patch 11: 2 is active), not still connecting
                    String ok = eval("!!(window.hl&&hl.map&&load.phase==='playing'&&!document.getElementById('overlay').firstChild"
                            + "&&Module._Host_EmscriptenClientState&&Module._Host_EmscriptenClientState()===2)");
                    if (ok.equals("true")) {
                        break;
                    }
                    if (System.currentTimeMillis() > until) {
                        throw new IllegalStateException("the level didn't load: "
                                + eval("document.getElementById('overlay').innerText.replace(/\\s+/g,' ').slice(0,200)"));
                    }
                    Thread.sleep(1000);
                }
                eval("(()=>{const s=document.createElement('style');s.textContent='#mouseHint{display:none!important}';document.head.appendChild(s)})()");
                hlcmd("developer 0; con_notifytime 0");
                Thread.sleep(3000);
                System.out.println("  in " + eval("hl.map") + ", canvas "
                        + eval("(()=>{const c=document.getElementById('canvas');const r=c.getBoundingClientRect();"
                        + "return c.width+'x'+c.height+' shown '+r.width+'x'+r.height+' at '+r.left+','+r.top})()"));
                break;
            }
            case "cmd":
                hlcmd(rest);
                Thread.sleep(300);
                break;
            case "cheats":
                hlcmd("sv_cheats 1; sv_enttools_enable 1");
                Thread.sleep(300);
                break;
            case "look":
                look(Double.parseDouble(w[1]), Double.parseDouble(w[2]));
                break;
            case "at":      // the player is entity 1 in single-player; X Y Z is the eye, as viewpos prints it
                hlcmd(String.format(Locale.ROOT, "ent_fire 1 set origin \"%s %s %.1f\"", w[1], w[2], Double.parseDouble(w[3]) - 28));
                Thread.sleep(800);
                look(Double.parseDouble(w[4]), Double.parseDouble(w[5]));
                break;
            case "ahead": {
                double[] v = viewpos();
                double dist = Double.parseDouble(w[2]), side = w.length > 3 ? Double.parseDouble(w[3]) : 0;
                double up = w.length > 4 ? Double.parseDouble(w[4]) : 0;
                double yaw = Math.toRadians(v[4]);
                double x = v[0] + dist * Math.cos(yaw) + side * Math.sin(yaw);
                double y = v[1] + dist * Math.sin(yaw) - side * Math.cos(yaw);
                double face = (v[4] + 180) % 360;
                // viewpos is the eye: 64 units over a standing player's feet (the view offset 28,
                // the hull's center 36); a monster's origin is at its feet
                hlcmd(String.format(Locale.ROOT, "ent_create %s origin \"%.0f %.0f %.0f\" angles \"0 %.0f 0\"",
                        w[1], x, y, v[2] - 64 + up, face));
                // One at a time: a new monster's models and sounds go to the client in one reliable message
                Thread.sleep(1200);
                break;
            }
            case "hold":
                key("keyDown", w[1]);
                Thread.sleep(Long.parseLong(w[2]));
                key("keyUp", w[1]);
                break;
            case "down":
                key("keyDown", w[1]);
                break;
            case "up":
                key("keyUp", w[1]);
                break;
            case "turn": {
                double deg = Double.parseDouble(w[1]);
                long ms = Long.parseLong(w[2]);
                hlcmd(String.format(Locale.ROOT, "cl_yawspeed %.2f", Math.abs(deg) * 1000.0 / ms));
                hlcmd(deg > 0 ? "+left" : "+right");
                Thread.sleep(ms);
                hlcmd(deg > 0 ? "-left" : "-right");
                hlcmd("cl_yawspeed 210");
                break;
            }
            case "sleep":
                Thread.sleep(Long.parseLong(w[1]));
                break;
            case "shot":
                shot(out.resolve(w[1]), w.length > 2 && w[2].equals("page"));
                break;
            case "rec":
                switch (w[1]) {
                    case "start":
                        System.out.println("  " + eval("__show.start()"));
                        break;
                    case "pause":
                        eval("__show.cur.rec.pause()");
                        break;
                    case "resume":
                        eval("__show.cur.rec.resume()");
                        break;
                    case "stop":
                        System.out.println("  " + eval("__show.stop(" + jsq(w[2]) + ")", true));
                        Thread.sleep(3000);
                        break;
                    default:
                        throw new IllegalArgumentException(s);
                }
                break;
            case "cut": {   // cut FILE CLIP=CAPTION; CLIP=CAPTION; ...
                String[] parts = rest.split("\\s+", 2);
                StringBuilder list = new StringBuilder("[");
                for (String item : parts[1].split(";")) {
                    String[] kv = item.trim().split("=", 2);
                    if (!Files.exists(out.resolve(kv[0]))) {
                        throw new IllegalStateException("no clip " + kv[0] + " in " + out);
                    }
                    list.append(list.length() > 1 ? "," : "").append("[").append(jsq(kv[0])).append(",")
                            .append(jsq(kv.length > 1 ? kv[1].trim() : "")).append("]");
                }
                list.append("]");
                Files.writeString(out.resolve("showcase-cut.html"), CUT_PAGE);
                HttpServer server = SimpleFileServer.createFileServer(new InetSocketAddress("127.0.0.1", 0), out,
                        SimpleFileServer.OutputLevel.NONE);
                server.start();
                try {
                    call("Page.navigate", "{\"url\":\"http://127.0.0.1:" + server.getAddress().getPort() + "/showcase-cut.html\"}");
                    Thread.sleep(1500);
                    System.out.println("  " + eval("cut(" + list + "," + jsq(parts[0]) + ")", true));
                    Thread.sleep(3000);
                } finally {
                    server.stop(0);
                    Files.deleteIfExists(out.resolve("showcase-cut.html"));
                }
                break;
            }
            default:
                throw new IllegalArgumentException("unknown step: " + s);
        }
    }

    /** The gateway's start page, unless the page is on it already (fetches go to its origin) */
    static void home() throws Exception {
        if (!eval("location.pathname").startsWith("/system/cstrike")) {
            throw new IllegalStateException("open the gateway first: page http://HOST:PORT/system/cstrike/");
        }
    }

    static void joinMatch(String id, String name) throws Exception {
        eval("localStorage.setItem('cs.matchName'," + jsq(name) + ")");
        // Without dev=1: with the console enabled, the engine shows it while it connects to a server
        go("/system/cstrike/play?match=" + id + "&named=1", false);
    }

    static void go(String path) throws Exception {
        go(path, true);
    }

    /**
     * Opens a play page, in single-player with dev=1: the engine's console text reaches the page
     * (viewpos) only with its console enabled; waitload then turns developer messages and the
     * notify lines off
     */
    static void go(String path, boolean dev) throws Exception {
        home();
        call("Page.navigate", "{\"url\":" + quote(eval("location.origin") + path + (dev ? "&dev=1" : "")) + "}");
        Thread.sleep(2000);
    }

    /** x y z pitch yaw from viewpos ("org ( x y z )", "ang ( pitch yaw roll )" in the console) */
    static double[] viewpos() throws Exception {
        eval("__show.log.length=0");
        hlcmd("viewpos");
        Thread.sleep(300);
        String o = eval("__show.log.join('\\n')");
        Matcher m = Pattern.compile("org \\( (\\S+) (\\S+) (\\S+) \\)[\\s\\S]*?ang \\( (\\S+) (\\S+) (\\S+) \\)").matcher(o);
        if (!m.find()) {
            throw new IllegalStateException("no viewpos: " + o);
        }
        return new double[] {Double.parseDouble(m.group(1)), Double.parseDouble(m.group(2)), Double.parseDouble(m.group(3)),
                Double.parseDouble(m.group(4)), Double.parseDouble(m.group(5))};
    }

    /** Turns to YAW and PITCH (yaw 0 east, 90 north; pitch down positive), within a degree or two */
    static void look(double yaw, double pitch) throws Exception {
        hlcmd("lookspring 0");   // it levels the view when a look key is let go
        for (int i = 0; i < 5; i++) {
            double[] v = viewpos();
            double dy = ((yaw - v[4]) % 360 + 540) % 360 - 180;
            double dp = pitch - (v[3] > 180 ? v[3] - 360 : v[3]);
            if (Math.abs(dy) < 1.5 && Math.abs(dp) < 1.5) {
                break;
            }
            // Each turn takes 0.5 s, at the speed that covers the angle
            if (Math.abs(dy) >= 1.5) {
                hlcmd(String.format(Locale.ROOT, "cl_yawspeed %.2f", Math.abs(dy) / 0.5));
                hlcmd(dy > 0 ? "+left" : "+right");
                Thread.sleep(500);
                hlcmd(dy > 0 ? "-left" : "-right");
            }
            if (Math.abs(dp) >= 1.5) {
                hlcmd(String.format(Locale.ROOT, "cl_pitchspeed %.2f", Math.abs(dp) / 0.5));
                hlcmd(dp > 0 ? "+lookdown" : "+lookup");
                Thread.sleep(500);
                hlcmd(dp > 0 ? "-lookdown" : "-lookup");
            }
            Thread.sleep(200);
        }
        hlcmd("cl_yawspeed 210; cl_pitchspeed 225");
        double[] v = viewpos();
        System.out.println(String.format(Locale.ROOT, "  at %.0f %.0f %.0f, pitch %.0f yaw %.0f", v[0], v[1], v[2], v[3], v[4]));
    }

    static void hlcmd(String text) throws Exception {
        eval("hl.cmd(" + quote(text) + ")");
    }

    static final Map<String, String[]> KEYS = Map.ofEntries(
            Map.entry("w", new String[] {"w", "KeyW", "87"}), Map.entry("a", new String[] {"a", "KeyA", "65"}),
            Map.entry("s", new String[] {"s", "KeyS", "83"}), Map.entry("d", new String[] {"d", "KeyD", "68"}),
            Map.entry("e", new String[] {"e", "KeyE", "69"}),
            Map.entry("space", new String[] {" ", "Space", "32"}), Map.entry("ctrl", new String[] {"Control", "ControlLeft", "17"}),
            Map.entry("left", new String[] {"ArrowLeft", "ArrowLeft", "37"}), Map.entry("right", new String[] {"ArrowRight", "ArrowRight", "39"}),
            Map.entry("up", new String[] {"ArrowUp", "ArrowUp", "38"}), Map.entry("down", new String[] {"ArrowDown", "ArrowDown", "40"}));

    static void key(String type, String name) throws Exception {
        String[] k = KEYS.get(name);
        if (k == null) {
            throw new IllegalArgumentException("unknown key " + name);
        }
        call("Input.dispatchKeyEvent", "{\"type\":\"" + type + "\",\"key\":" + quote(k[0]) + ",\"code\":\"" + k[1]
                + "\",\"windowsVirtualKeyCode\":" + k[2] + ",\"nativeVirtualKeyCode\":" + k[2] + "}");
    }

    static void shot(Path file, boolean page) throws Exception {
        String clip;
        if (!page) {
            String r = eval("(()=>{const r=document.getElementById('canvas').getBoundingClientRect();return [r.left,r.top,r.width,r.height].join(',')})()");
            String[] c = r.split(",");
            clip = ",\"clip\":{\"x\":" + c[0] + ",\"y\":" + c[1] + ",\"width\":" + c[2] + ",\"height\":" + c[3] + ",\"scale\":1}";
        } else {
            clip = ",\"captureBeyondViewport\":true";
        }
        String r = call("Page.captureScreenshot", "{\"format\":\"png\"" + clip + "}");
        Matcher m = Pattern.compile("\"data\":\"([^\"]+)\"").matcher(r);
        if (m.find()) {
            Files.write(file, Base64.getDecoder().decode(m.group(1)));
            System.out.println("  screenshot " + file.getFileName());
        } else {
            System.out.println("  screenshot failed: " + r);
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
        return v.startsWith("\"") ? v.substring(1, v.length() - 1).replace("\\\"", "\"").replace("\\n", "\n") : v;
    }

    static String jsq(String s) {
        return "'" + s.replace("\\", "\\\\").replace("'", "\\'") + "'";
    }

    static String quote(String s) {
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\"";
    }

    static String call(String method, String params) throws Exception {
        int id = ids.incrementAndGet();
        CompletableFuture<String> f = new CompletableFuture<>();
        pending.put(id, f);
        ws.sendText("{\"id\":" + id + ",\"method\":\"" + method + "\",\"params\":" + params + "}", true).get();
        return f.get(180, TimeUnit.SECONDS);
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
                }
            }
            w.request(1);
            return null;
        }
    }
}
