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

import com.cstrike.server.GameServer;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Everything under /system/cstrike: the start page, the play page and the browser client, the
 * game data packs, the matches (mp/), each signed-in player's stored settings, the players'
 * heartbeats, Controls Help, the licenses and the module's health.
 *
 * Browsers are told apart by a random id in an HttpOnly, SameSite=Lax cookie. A player is anonymous
 * or signed in (player/signin with a name and password: the cssignin cookie; player/signout). The
 * store (store/) holds a signed-in player's settings (the game's config files); a play page's
 * (with its game=) is bound at its first request to the player signed in then. An anonymous
 * player's settings stay in their browser. Writes are accepted from the gateway's own pages only
 * (Origin).
 *
 * Access: admin/state, admin/ACTION (setup with the setup code from the gateway
 * log, login, logout, password, settings, generate) and auth (the play password, for a play pass
 * cookie). With the play password on, the play page, the packs, the store and the heartbeat need a
 * play pass or the logged-in admin; the client files hold no game data and stay open.
 */
public class CStrikeServlet extends HttpServlet {

    private static final Logger logger = LoggerFactory.getLogger("CStrike.Servlet");

    static final String BASE = "/system/cstrike";
    private static final String COOKIE = "csplayer";
    /** A sign-in lasts a year in its browser (or until Sign Out). */
    private static final long SIGN_IN_SECONDS = 365L * 24 * 60 * 60;
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Pattern CLIENT_FILE = Pattern.compile("^[a-z0-9_]+\\.(?:html|js|wasm|json)$");
    private static final Pattern STATIC_NAME = Pattern.compile("^[a-z0-9-]+\\.(?:png|js)$");
    private static final Pattern LICENSE_NAME = Pattern.compile("^[A-Za-z0-9._-]+$");
    private static final Pattern PACK = Pattern.compile("^packs/([0-9a-f]{16})/([a-z0-9_]+\\.(?:cstrike|valve|cstrike_hd)\\.pk3|index\\.json)$");
    private static final Pattern NUM = Pattern.compile("\"%s\":(-?[0-9.]+)");

    @Override
    protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        String path = route(req);
        CStrikeModule m = GatewayHook.getModule();
        if (m != null && path.equals("admin/state")) {
            // The start page's first request of its own, with the browser id it was given: a visit
            // opens (or goes on). Not the page's own load, which a cookie-less request makes too
            String id = existingPlayer(req);
            if (id != null) {
                Players.Info who = signedIn(m, req);
                m.connections.visit(id, m.connections.where(req), who == null ? null : who.name);
            }
        } else if (m != null && (path.equals("mp/matches") || path.startsWith("stats/"))) {
            m.connections.seen(existingPlayer(req));   // the start page's own requests: its visit goes on
        }
        if (path.startsWith("client/")) {
            client(path.substring("client/".length()), req, resp);
            return;
        }
        if (path.startsWith("static/")) {
            serveStatic(path.substring("static/".length()), resp);
            return;
        }
        if (path.startsWith("licenses/gamecode/")) {
            serveGameCodeLicense(path.substring("licenses/gamecode/".length()), resp);
            return;
        }
        if (path.startsWith("licenses/")) {
            serveLicense(path.substring("licenses/".length()), resp);
            return;
        }
        if (path.equals("admin/state")) {
            adminState(m, req, resp);
            return;
        }
        // The game data and the player's files need the play password when it's on
        if ((path.startsWith("packs/") || path.equals("store") || path.startsWith("store/"))
                && m != null && !playAllowed(m, req)) {
            needPassword(resp);
            return;
        }
        if (path.startsWith("packs/")) {
            pack(m, path, req, resp);
            return;
        }
        if (path.equals("store") || path.startsWith("store/")) {
            storeGet(m, path.equals("store") ? "" : path.substring("store/".length()), req, resp);
            return;
        }
        if (StatsRoutes.handles(path)) {   // stats, and Admin Settings' game event tags
            StatsRoutes.get(m, path, req, resp);
            return;
        }
        if (MetricsRoutes.handlesGet(path)) {   // the admin's Metrics and Connections pages
            MetricsRoutes.get(m, path, req, resp);
            return;
        }
        switch (path) {
            case "": {
                boolean known = existingPlayer(req) != null;
                String id = playerId(req, resp);
                if (m != null && known) {   // a visit in the connection log (while it records); a new browser's opens at its admin/state
                    Players.Info who = signedIn(m, req);
                    m.connections.visit(id, m.connections.where(req), who == null ? null : who.name);
                }
                html(resp, Pages.start(Pages.startData(m, id, m == null ? null : signedIn(m, req), m != null && isAdmin(m, req))));
                return;
            }
            case "play":
                playerId(req, resp);
                if (m != null && !playAllowed(m, req)) {   // the start page asks for the play password
                    resp.sendRedirect(BASE + "/?play=1");
                    return;
                }
                client("play.html", req, resp);
                return;
            case "join": {   // a match's shared link: the start page, which asks the name and joins
                String match = query(req, "match");
                resp.sendRedirect(BASE + "/" + (match != null && match.matches("[0-9a-f]{1,32}") ? "?match=" + match : ""));
                return;
            }
            case "controls":
                html(resp, Pages.controls());
                return;
            case "data":   // the Game Data page: what this browser keeps of the game data (static/data.js)
                html(resp, Pages.data(m));
                return;
            case "binds.cfg": {   // the play page's default keys on top of default.cfg: the game's own (Pages.kbDefaults)
                StringBuilder cfg = new StringBuilder("// Ignition Counter-Strike: the game's default keys (cstrike/gfx/shell/kb_def.lst)\n");
                Map<String, String> binds = Pages.kbDefaults(m);
                for (Map.Entry<String, String> b : binds.entrySet()) {
                    if (b.getKey().matches("[\\w'/\\\\\\[\\],.;=`-]+") && !b.getValue().contains("\"")) {
                        cfg.append("bind \"").append(b.getKey()).append("\" \"").append(b.getValue()).append("\"\n");
                    }
                }
                resp.setContentType("text/plain; charset=ISO-8859-1");
                resp.setHeader("Cache-Control", "no-cache");
                try (OutputStream out = resp.getOutputStream()) {
                    out.write(cfg.toString().getBytes(StandardCharsets.ISO_8859_1));
                }
                return;
            }
            case "licenses":
                html(resp, Pages.licenses());
                return;
            case "health":
                json(resp, 200, m == null ? "{\"status\":\"not running\"}" : health(m, isAdmin(m, req)));
                return;
            case "mp/matches":   // multiplayer: the game server's state and the running matches
                if (m == null) {
                    resp.sendError(503);
                    return;
                }
                matches(m, req, resp);
                return;
            default:
                resp.sendError(404);
        }
    }

    // ---------------------------------------------------------------- multiplayer

    private static final Pattern MAP_NAME = Pattern.compile("[a-z0-9_]{1,32}");

    private static void matches(CStrikeModule m, HttpServletRequest req, HttpServletResponse resp) throws IOException {
        String me = existingPlayer(req);
        // The gateway JVM's garbage collections so far (every collector: count, total time), for
        // load tests to see what the matches' garbage costs
        long gcCount = 0, gcMs = 0;
        for (java.lang.management.GarbageCollectorMXBean gc : java.lang.management.ManagementFactory.getGarbageCollectorMXBeans()) {
            gcCount += Math.max(0, gc.getCollectionCount());
            gcMs += Math.max(0, gc.getCollectionTime());
        }
        StringBuilder sb = new StringBuilder("{\"server\":").append(Json.string(m.games().status()))
                .append(",\"gcCount\":").append(gcCount).append(",\"gcMs\":").append(gcMs)
                .append(",\"maxMatches\":").append(m.games().maxMatches());
        com.cstrike.server.NavFiles navs = m.games().navs();
        if (navs != null) {   // the bots' navigation files: maps still without one, and the one being made
            sb.append(",\"navs\":{\"missing\":").append(navs.missing()).append(",\"making\":").append(Json.string(navs.current())).append('}');
        }
        sb.append(",\"matches\":[");
        boolean first = true;
        for (GameServer g : m.games().list()) {
            String j = g.json();
            // "mine": this browser started it (it may end it); its round's phase and for how long
            // (seconds), so its play pages download the next map in a round's quiet part
            MatchLog.State log = MatchLog.of(g.id());
            Object[] phase = log == null ? new Object[] {"", 0L} : log.phase();
            sb.append(first ? "" : ",").append(j, 0, j.length() - 1)
                    .append(",\"mine\":").append(me != null && me.equals(g.options().host))
                    .append(",\"phase\":").append(Json.string((String) phase[0])).append(",\"phaseAge\":").append(phase[1]).append('}');
            first = false;
        }
        json(resp, 200, sb.append("]}").toString());
    }

    /** POST mp/create, mp/end, mp/ticket (form fields). True if it was one of them. */
    private static boolean matchPost(CStrikeModule m, String path, HttpServletRequest req, HttpServletResponse resp) throws IOException {
        if (!path.startsWith("mp/")) {
            return false;
        }
        String browser = existingPlayer(req);
        if (browser == null) {
            error(resp, 400, "Open the start page first.");
            return true;
        }
        // Hosting and joining come from this gateway's pages, and a browser's POST always says
        // where from: one without an Origin is a script's (isSameOrigin let it through)
        if ((path.equals("mp/create") || path.equals("mp/ticket")) && !hasOrigin(req)) {
            error(resp, 403, "Host and join from the start page.");
            return true;
        }
        switch (path) {
            case "mp/create": {
                GameServer.Options o = new GameServer.Options();
                String map = req.getParameter("map");
                // A map in the gateway's game data (the card offers those)
                if (map == null || !MAP_NAME.matcher(map).matches() || !Pages.maps(m).contains(map)) {
                    error(resp, 400, "No such map on the gateway.");
                    return true;
                }
                // One running match per browser (its host) and a share per address (GameServers.create),
                // so nobody holds every slot; the admin may run more
                boolean admin = isAdmin(m, req);
                o.map = map;
                // The maps after it in the match's rotation (comma-separated), each on the gateway
                String rotation = req.getParameter("rotation");
                if (rotation != null) {
                    for (String r : rotation.split(",")) {
                        String x = r.trim();
                        if (MAP_NAME.matcher(x).matches() && Pages.maps(m).contains(x) && o.rotation.size() < 32) {
                            o.rotation.add(x);
                        }
                    }
                }
                o.maxPlayers = intParam(req, "maxPlayers", 12, 4, 32);   // the engine's own floor is 4
                o.fragLimit = 0;   // rounds decide a Counter-Strike match: its win limit
                o.timeLimit = intParam(req, "timeLimit", 20, 0, 999);
                o.extraArgs.addAll(matchSettings(req));
                // Bots: the game's own, filling the empty places up to a count (bot_quota_mode fill), at
                // most MAX_BOTS: each costs the match's server about 0.1 ms a frame, more at round starts
                o.bots = intParam(req, "bots", 0, 0, Math.min(Pages.MAX_BOTS, o.maxPlayers));
                o.botDifficulty = intParam(req, "botDifficulty", 1, 0, 3);
                if (o.bots > 0) {
                    o.extraArgs.addAll(java.util.List.of("+bot_quota_mode", "fill"));
                }
                o.host = browser;
                o.hostAddress = admin ? null : ConnectionLog.addressKey(m.connections.where(req).addr);
                o.hostName = matchName(req);
                o.persistent = "1".equals(req.getParameter("persistent")) && admin;   // the admin's choice
                try {
                    GameServer g = m.games().create(o);
                    json(resp, 200, "{\"id\":" + Json.string(g.id()) + "}");
                } catch (IllegalStateException e) {
                    error(resp, 409, e.getMessage());
                }
                return true;
            }
            case "mp/end": {
                GameServer g = m.games().find(req.getParameter("id"));
                if (g == null) {
                    error(resp, 404, "No such match.");
                } else if (!browser.equals(g.options().host) && !isAdmin(m, req)) {
                    error(resp, 403, "Only the browser that started the match, or the admin, may end it.");
                } else {
                    g.end("ended by " + (browser.equals(g.options().host) ? "its host" : "the admin"));
                    ok(resp, null);
                }
                return true;
            }
            case "mp/ticket": {
                GameServer g = m.games().find(req.getParameter("id"));
                if (g == null || g.ended()) {
                    error(resp, 404, "This match has ended.");
                    return true;
                }
                String name = matchName(req);
                if (name.isEmpty()) {
                    error(resp, 400, "Choose a name for the match first.");
                    return true;
                }
                try {
                    json(resp, 200, "{\"ticket\":" + Json.string(m.newTicket(g.id(), browser, name, signedIn(m, req),
                            ConnectionLog.addressKey(m.connections.where(req).addr)))
                            + ",\"name\":" + Json.string(name) + ",\"map\":" + Json.string(g.options().map) + "}");
                } catch (IllegalStateException e) {
                    error(resp, 429, "Too many joins at once; try again.");
                }
                return true;
            }
            default:
                resp.sendError(404);
                return true;
        }
    }

    /**
     * The host's server settings as engine arguments (cvars set on the command line, before the
     * map), each kept to the game's own range; the defaults are the game's. The match's log is on
     * and echoed to the console, unwritten, for the start page's teams and score (MatchLog).
     */
    static java.util.List<String> matchSettings(HttpServletRequest req) {
        java.util.List<String> a = new java.util.ArrayList<>();
        java.util.function.BiConsumer<String, String> set = (cvar, value) -> {
            a.add("+" + cvar);
            a.add(value);
        };
        set.accept("mp_friendlyfire", Integer.toString(intParam(req, "friendlyFire", 0, 0, 1)));
        set.accept("mp_roundtime", decimal(req, "roundTime", 5, 1, 9));
        set.accept("mp_winlimit", Integer.toString(intParam(req, "winLimit", 0, 0, 999)));
        set.accept("mp_freezetime", Integer.toString(intParam(req, "freezeTime", 6, 0, 60)));
        set.accept("mp_buytime", decimal(req, "buyTime", 1.5, 0.25, 9));
        set.accept("mp_startmoney", Integer.toString(intParam(req, "startMoney", 800, 800, 16000)));
        set.accept("mp_footsteps", Integer.toString(intParam(req, "footsteps", 1, 0, 1)));
        set.accept("mp_forcecamera", Integer.toString(intParam(req, "deathCamera", 0, 0, 2)));
        set.accept("mp_logfile", "0");
        set.accept("mp_logecho", "1");
        set.accept("log", "on");
        return a;
    }

    /** A decimal form field, kept to a range, as the engine reads it ("1.5"). */
    private static String decimal(HttpServletRequest req, String name, double def, double min, double max) {
        double v = def;
        try {
            String s = req.getParameter(name);
            if (s != null) {
                v = Double.parseDouble(s.trim());
            }
        } catch (NumberFormatException e) {
            v = def;
        }
        if (Double.isNaN(v)) {
            v = def;
        }
        v = Math.max(min, Math.min(max, v));
        return new java.math.BigDecimal(v).setScale(2, java.math.RoundingMode.HALF_UP).stripTrailingZeros().toPlainString();
    }

    private static int intParam(HttpServletRequest req, String name, int def, int min, int max) {
        try {
            String v = req.getParameter(name);
            return v == null ? def : Math.max(min, Math.min(max, Integer.parseInt(v.trim())));
        } catch (NumberFormatException e) {
            return def;
        }
    }

    @Override
    protected void doPost(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        String path = route(req);
        CStrikeModule m = GatewayHook.getModule();
        if (m == null) {
            resp.sendError(503);
            return;
        }
        if (!isSameOrigin(req)) {
            resp.sendError(403);
            return;
        }
        if (StatsRoutes.handles(path)) {
            StatsRoutes.post(m, path, req, resp);
            return;
        }
        if (!path.equals("heartbeat") && !path.equals("metrics")) {
            m.connections.seen(existingPlayer(req));   // the start page's actions: its visit goes on (not the play page's reports)
        }
        if (MetricsRoutes.handlesPost(path)) {   // Admin Settings' connection log
            MetricsRoutes.post(m, path, req, resp);
            return;
        }
        if (path.equals("player/signout")) {
            // A game bound to the player stops keeping its settings there (its page is told at its next request)
            setCookie(req, resp, Players.COOKIE, "", 0, "Lax");
            ok(resp, null);
            return;
        }
        try {
            if (path.equals("auth")) {
                auth(m, req, resp);
                return;
            }
            if (path.startsWith("admin/")) {
                adminPost(m, path.substring("admin/".length()), req, resp);
                return;
            }
            if (path.equals("player/signin")) {
                signIn(m, req, resp);
                return;
            }
        } catch (AccessControl.Busy e) {
            error(resp, 429, e.getMessage());
            return;
        }
        if (!playAllowed(m, req)) {
            needPassword(resp);
            return;
        }
        if (matchPost(m, path, req, resp)) {
            return;
        }
        if (path.equals("metrics")) {   // a page's report or diagnostics event (Metrics)
            String id = existingPlayer(req);
            byte[] data = req.getInputStream().readNBytes(Metrics.MAX_EVENT + 1);
            if (id == null || data.length > Metrics.MAX_EVENT
                    || !m.metrics.browser(id, new String(data, StandardCharsets.UTF_8))) {
                resp.sendError(400);
                return;
            }
            resp.setStatus(204);
            return;
        }
        if (path.equals("heartbeat")) {
            String id = existingPlayer(req);
            if (id == null) {
                resp.sendError(400);
                return;
            }
            // Every page reports, anonymous or signed in: its name is the signed-in player's, else the
            // one it plays under in its match. Its last report ("left":1, a beacon as it leaves the
            // match or closes) takes it off the match at once rather than when its reports stop
            Players.Info me = signedIn(m, req);
            if (me != null) {
                m.accounts.touch(me);
            }
            String body = new String(req.getInputStream().readNBytes(4096), StandardCharsets.UTF_8);
            String name = me != null ? me.name : field(body, "name", 15);
            String match = field(body, "match", 32);
            boolean shared = m.heartbeat(id, me != null ? CStrikeModule.keyOf(me) : "", Players.NAME.matcher(name).matches() ? name : "",
                    field(body, "map", 32), field(body, "status", 32), number(body, "fps"), (long) number(body, "data"),
                    (int) number(body, "stalls"), match.matches("[0-9a-f]{1,32}") ? match : "", number(body, "ping"),
                    number(body, "left") == 1);
            json(resp, 200, "{\"shared\":" + shared + "}");
            return;
        }
        resp.sendError(404);
    }

    /** A store request that may not go on: why, for the play page (it stops keeping settings and says so). */
    private static void storeRefused(HttpServletResponse resp, String why) throws IOException {
        if (CStrikeModule.SIGNED_OUT.equals(why)) {
            json(resp, 409, "{\"error\":\"Signed out.\",\"signedOut\":true}");
        } else {
            error(resp, 403, "Not your settings.");
        }
    }

    @Override
    protected void doPut(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        String path = route(req);
        CStrikeModule m = GatewayHook.getModule();
        if (m == null || !path.startsWith("store/")) {
            resp.sendError(m == null ? 503 : 404);
            return;
        }
        if (!isSameOrigin(req)) {
            resp.sendError(403);
            return;
        }
        if (!playAllowed(m, req)) {
            needPassword(resp);
            return;
        }
        String file = path.substring("store/".length());
        if (!CStrikeModule.STORE_PATH.matcher(file).matches()) {
            resp.sendError(400);
            return;
        }
        String id = store(m, req, resp);
        if (id == null) {
            return;
        }
        long max = CStrikeModule.maxSize(file);
        if (req.getContentLengthLong() > max) {
            error(resp, 413, "The file is too big for the store.");
            return;
        }
        byte[] data = req.getInputStream().readNBytes((int) max + 1);
        if (data.length > max) {
            error(resp, 413, "The file is too big for the store.");
            return;
        }
        String full = m.storePut(id, file, data);
        if (full != null) {
            error(resp, 507, full.equals("player") ? "Your storage on the gateway is full."
                    : "The gateway's storage for players' settings is full: ask the gateway admin.");
            return;
        }
        resp.setStatus(204);
    }

    @Override
    protected void doDelete(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        String path = route(req);
        CStrikeModule m = GatewayHook.getModule();
        if (m == null || !path.startsWith("store/")) {
            resp.sendError(m == null ? 503 : 404);
            return;
        }
        String file = path.substring("store/".length());
        if (!isSameOrigin(req)) {
            resp.sendError(403);
            return;
        }
        if (!CStrikeModule.STORE_PATH.matcher(file).matches()) {
            resp.sendError(400);
            return;
        }
        if (!playAllowed(m, req)) {
            needPassword(resp);
            return;
        }
        String id = store(m, req, resp);
        if (id == null) {
            return;
        }
        m.storeDelete(id, file);
        resp.setStatus(204);
    }

    // ---------------------------------------------------------------- packs and store

    /** packs/FINGERPRINT/index.json or NAME.GAME.pk3 (a pack's archive for one game folder); packs/index.json redirects to the current set. */
    private static void pack(CStrikeModule m, String path, HttpServletRequest req, HttpServletResponse resp) throws IOException {
        File dir = m == null ? null : m.currentPacks();
        if (path.equals("packs/index.json")) {
            if (dir == null) {
                json(resp, 503, "{\"status\":" + Json.string(m == null ? "not running" : m.status) + "}");
                return;
            }
            resp.setHeader("Cache-Control", "no-store");
            resp.sendRedirect(BASE + "/packs/" + dir.getName() + "/index.json");
            return;
        }
        Matcher mt = PACK.matcher(path);
        File prev = m == null ? null : m.previousPacks();
        if (mt.matches() && prev != null && prev.getName().equals(mt.group(1))) {
            dir = prev;   // a game that started before the data changed
        }
        if (!mt.matches() || dir == null || !dir.getName().equals(mt.group(1))) {
            resp.sendError(dir == null ? 503 : 404);
            return;
        }
        File f = new File(dir, mt.group(2));
        if (!f.isFile()) {
            resp.sendError(404);
            return;
        }
        // A pack's URL holds the data's fingerprint, so it never changes: cache for good
        resp.setHeader("Cache-Control", "private, max-age=31536000, immutable");   // private: behind the play password
        resp.setContentType(f.getName().endsWith(".json") ? "application/json" : "application/octet-stream");
        if (!f.getName().endsWith(".json")) {
            // Ranges, so a download stopped part way goes on from there: of the archive itself (not
            // its gzipped copy), validated by its content hash (the index's), so a changed archive
            // comes back whole
            String etag = packTag(m, mt.group(2));
            resp.setHeader("Accept-Ranges", "bytes");
            if (etag != null) {
                resp.setHeader("ETag", etag);
            }
            long[] range = range(req.getHeader("Range"), f.length());
            String ifRange = req.getHeader("If-Range");
            if (range != null && (ifRange == null || ifRange.equals(etag))) {
                if (range.length == 0) {
                    resp.setHeader("Content-Range", "bytes */" + f.length());
                    resp.sendError(416);
                    return;
                }
                resp.setStatus(206);
                resp.setHeader("Content-Range", "bytes " + range[0] + "-" + range[1] + "/" + f.length());
                long length = range[1] - range[0] + 1;
                resp.setContentLengthLong(length);
                long started = m.metrics.packStart();
                try (OutputStream out = resp.getOutputStream();
                        java.nio.channels.FileChannel ch = java.nio.channels.FileChannel.open(f.toPath())) {
                    ch.transferTo(range[0], length, java.nio.channels.Channels.newChannel(out));
                } catch (IOException e) {
                    logger.debug("Counter-Strike: sending {} ended early: {}", f.getName(), e.getMessage());
                } finally {
                    m.metrics.packSent(mt.group(2), length, started);
                }
                return;
            }
        }
        // A pack with stored (uncompressed) entries has a gzipped copy for the transfer
        File gz = new File(dir, mt.group(2) + ".gz");
        String accept = req.getHeader("Accept-Encoding");
        resp.setHeader("Vary", "Accept-Encoding");
        if (gz.isFile() && accept != null && accept.contains("gzip")) {
            resp.setHeader("Content-Encoding", "gzip");
            String etag = packTag(m, mt.group(2));
            if (etag != null) {   // another representation of the same archive: its own validator
                resp.setHeader("ETag", etag.substring(0, etag.length() - 1) + "-gz\"");
            }
            f = gz;
        }
        resp.setContentLengthLong(f.length());
        long started = m.metrics.packStart();
        try (OutputStream out = resp.getOutputStream()) {
            Files.copy(f.toPath(), out);
        } catch (IOException e) {
            logger.debug("Counter-Strike: sending {} ended early: {}", f.getName(), e.getMessage());
        } finally {
            m.metrics.packSent(mt.group(2), f.length(), started);
        }
    }

    /** An archive's validator: "SHA" from the current index (null for an archive it doesn't list). */
    private static String packTag(CStrikeModule m, String file) {
        String[] p = file.split("\\.");   // NAME.GAME.pk3
        List<PackBuilder.Pack> all = new ArrayList<>(m.packs);
        if (m.hdPack != null) {
            all.add(m.hdPack);   // the optional HD models
        }
        for (PackBuilder.Pack pk : all) {
            if (pk.name.equals(p[0]) && pk.shas.containsKey(p[1])) {
                return "\"" + pk.shas.get(p[1]) + "\"";
            }
        }
        return null;
    }

    /**
     * A single byte range ("bytes=A-", "bytes=A-B", "bytes=-N") as {first, last}; {} when it can't
     * be satisfied; null when there's none (or it isn't one this understands: the whole file).
     */
    static long[] range(String header, long size) {
        if (header == null) {
            return null;
        }
        Matcher r = Pattern.compile("^bytes=(\\d*)-(\\d*)$").matcher(header.trim());
        if (!r.matches() || (r.group(1).isEmpty() && r.group(2).isEmpty())) {
            return null;
        }
        try {
            long first, last;
            if (r.group(1).isEmpty()) {   // the last N bytes
                long n = Long.parseLong(r.group(2));
                if (n <= 0) {
                    return new long[0];
                }
                first = Math.max(0, size - n);
                last = size - 1;
            } else {
                first = Long.parseLong(r.group(1));
                last = r.group(2).isEmpty() ? size - 1 : Math.min(size - 1, Long.parseLong(r.group(2)));
            }
            return first >= size || last < first ? new long[0] : new long[] {first, last};
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** store/: the player's file list (JSON: path -> size and hash); store/PATH: one file. */
    private static void storeGet(CStrikeModule m, String file, HttpServletRequest req, HttpServletResponse resp) throws IOException {
        if (m == null) {
            resp.sendError(503);
            return;
        }
        String id = store(m, req, resp);
        if (id == null) {
            return;
        }
        resp.setHeader("X-Content-Type-Options", "nosniff");
        if (file.isEmpty()) {
            // Each file's size, hash and time
            StringBuilder sb = new StringBuilder("{");
            boolean first = true;
            for (Map.Entry<String, File> e : m.storeList(id).entrySet()) {
                File f = e.getValue();
                String hash;
                try {
                    hash = m.storeHash(f);
                } catch (IOException x) {
                    continue;   // deleted meanwhile
                }
                sb.append(first ? "" : ",").append(Json.string(e.getKey())).append(":{\"size\":").append(f.length())
                        .append(",\"hash\":\"").append(hash).append("\",\"time\":").append(f.lastModified()).append('}');
                first = false;
            }
            json(resp, 200, sb.append('}').toString());
            return;
        }
        if (!CStrikeModule.STORE_PATH.matcher(file).matches()) {
            resp.sendError(400);
            return;
        }
        File f = new File(m.playerFolder(id), file);
        if (!f.isFile()) {
            resp.sendError(404);
            return;
        }
        resp.setHeader("Cache-Control", "no-store");
        resp.setContentType("application/octet-stream");
        resp.setContentLengthLong(f.length());
        try (OutputStream out = resp.getOutputStream()) {
            Files.copy(f.toPath(), out);
        }
    }

    /** The page's change detection (play.js) uses the same 32-bit FNV-1a. */
    static String fnv(byte[] d) {
        int h = 0x811c9dc5;
        for (byte b : d) {
            h = (h ^ (b & 0xff)) * 0x01000193;
        }
        return String.format("%08x", h);
    }

    /** Status as JSON; the detail (error messages, the data folder's path) for the admin only. */
    private static String health(CStrikeModule m, boolean admin) {
        PackBuilder b = m.builder;
        return "{\"status\":" + Json.string(m.status) + ",\"detail\":" + Json.string(admin ? m.detail : "")
                + ",\"fingerprint\":" + Json.string(m.fingerprint) + ",\"packs\":" + m.packs.size()
                + ",\"packBytes\":" + m.packBytes() + ",\"hdModels\":" + (m.hdPack != null) + ",\"maps\":" + m.maps
                + (b != null ? ",\"building\":\"" + b.built.get() + "/" + b.total + "\"" : "")
                + ",\"players\":" + m.players.size() + ",\"module\":" + Json.string(GatewayHook.getModuleVersion())
                + (admin ? ",\"metrics\":" + m.metrics.json() : "") + "}";
    }


    // ── Access control ─────────────────────────────────

    /** The admin's session (SameSite=Strict) and the play pass, on /system/cstrike as the browser id */
    static final String ADMIN_COOKIE = "csadmin";
    static final String PLAY_COOKIE = "cspass";
    private static final String TOO_MANY = "Too many attempts. Wait a few minutes and try again.";

    static String cookie(HttpServletRequest req, String name) {
        jakarta.servlet.http.Cookie[] cookies = req.getCookies();
        if (cookies != null) {
            for (jakarta.servlet.http.Cookie c : cookies) {
                if (name.equals(c.getName())) {
                    return c.getValue();
                }
            }
        }
        return null;
    }

    static boolean isAdmin(CStrikeModule m, HttpServletRequest req) {
        return m.access.isAdmin(cookie(req, ADMIN_COOKIE));
    }

    /** No play password, a current play pass, or the logged-in admin. */
    static boolean playAllowed(CStrikeModule m, HttpServletRequest req) {
        AccessControl ac = m.access;
        return ac.playAllowed(cookie(req, PLAY_COOKIE)) || ac.isAdmin(cookie(req, ADMIN_COOKIE));
    }

    private static void setCookie(HttpServletRequest req, HttpServletResponse resp, String name, String value,
                                  long maxAge, String sameSite) {
        resp.addHeader("Set-Cookie", name + "=" + value + "; Path=" + BASE + "; Max-Age=" + maxAge
                + "; HttpOnly; SameSite=" + sameSite + (req.isSecure() ? "; Secure" : ""));
    }

    /** The play password, for a play pass kept 30 days or until the password changes. */
    private static void auth(CStrikeModule m, HttpServletRequest req, HttpServletResponse resp) throws IOException {
        AccessControl ac = m.access;
        if (!ac.isPlayRequired()) {
            ok(resp, null);
            return;
        }
        String addr = "play:" + attemptKey(m, req);   // counted apart from the admin's attempts
        if (!ac.attempt(addr)) {   // counted before the check
            error(resp, 429, TOO_MANY);
            return;
        }
        String pass = ac.playPassFor(req.getParameter("password"));
        if (pass == null) {
            error(resp, 401, "That is not the play password.");
            return;
        }
        ac.undoAttempt(addr);   // only this one: earlier misses from the address stay counted
        setCookie(req, resp, PLAY_COOKIE, pass, AccessControl.playPassSeconds(), "Lax");
        ok(resp, null);
    }

    private static void adminState(CStrikeModule m, HttpServletRequest req, HttpServletResponse resp) throws IOException {
        if (m == null) {
            error(resp, 503, "The Counter-Strike module is not running.");
            return;
        }
        AccessControl ac = m.access;
        boolean admin = isAdmin(m, req);
        StringBuilder j = new StringBuilder("{");
        j.append("\"setupRequired\":").append(!ac.isSetUp())
         .append(",\"admin\":").append(admin)
         .append(",\"playRequired\":").append(ac.isPlayRequired())
         .append(",\"playAllowed\":").append(playAllowed(m, req))
         .append(",\"persistent\":").append(ac.isPersistent());
        if (admin) {
            AccessControl.Settings st = ac.getSettings();
            j.append(",\"playPassword\":").append(ac.getPlayPassword() == null ? "null" : Json.string(ac.getPlayPassword()))
             .append(",\"storeMb\":").append(st.storeMb).append(",\"totalMb\":").append(st.totalMb)
             .append(",\"maxMatches\":").append(st.maxMatches).append(",\"matchesLimit\":").append(AccessControl.MAX_MATCHES)
             .append(",\"learnMaps\":").append(st.learnMaps);
            com.cstrike.server.NavFiles navs = m.games().navs();
            if (navs != null) {   // the maps learned for bots so far, and the one being learned
                j.append(",\"navMaps\":").append(navs.maps().size()).append(",\"navMissing\":").append(navs.missing())
                 .append(",\"navMaking\":").append(Json.string(navs.current()));
            }
            long[] use = m.storeUse();
            j.append(",\"players\":").append(use[0]).append(",\"playersMB\":").append(use[1]);
        }
        resp.setHeader("Cache-Control", "no-store");
        json(resp, 200, j.append('}').toString());
    }

    private static void adminPost(CStrikeModule m, String action, HttpServletRequest req, HttpServletResponse resp)
            throws IOException {
        AccessControl ac = m.access;
        String addr = "admin:" + attemptKey(m, req);
        switch (action) {
            case "setup": {
                if (!ac.attempt(addr)) {   // counted before the check
                    error(resp, 429, TOO_MANY);
                    return;
                }
                String err;
                try {
                    err = ac.setMasterWithSetupCode(req.getParameter("code"), req.getParameter("password"));
                } catch (AccessControl.Busy e) {
                    ac.undoAttempt(addr);   // the code was right; the password couldn't be hashed yet
                    throw e;
                }
                if (err != null && err.startsWith("The setup code")) {
                    error(resp, 401, err);
                    return;
                }
                if (err != null && !AccessControl.isSaveWarning(err)) {
                    error(resp, 400, err);
                    return;
                }
                ac.undoAttempt(addr);
                logger.info("Counter-Strike: master password set with the setup code");
                setCookie(req, resp, ADMIN_COOKIE, ac.createAdminSession(), AccessControl.adminSessionSeconds(), "Strict");
                ok(resp, err);
                return;
            }
            case "login":
                if (!ac.isSetUp()) {
                    error(resp, 409, "No master password has been set yet.");
                    return;
                }
                if (!ac.attempt(addr)) {   // counted before the check
                    error(resp, 429, TOO_MANY);
                    return;
                }
                boolean right;
                String checked = ac.masterVersion();   // the password this login is checked against
                try {
                    right = ac.verifyMaster(req.getParameter("password"));
                } catch (AccessControl.Busy e) {
                    ac.undoAttempt(addr);   // not checked: not a guess
                    throw e;
                }
                if (!right) {
                    error(resp, 401, "That is not the master password.");
                    return;
                }
                ac.undoAttempt(addr);   // only this one: earlier misses from the address stay counted
                String session = ac.createAdminSession(checked);
                if (session == null) {
                    error(resp, 401, "The master password was changed meanwhile: log in with the new one.");
                    return;
                }
                setCookie(req, resp, ADMIN_COOKIE, session, AccessControl.adminSessionSeconds(), "Strict");
                ok(resp, null);
                return;
            case "logout":
                ac.endAdminSession(cookie(req, ADMIN_COOKIE));
                setCookie(req, resp, ADMIN_COOKIE, "", 0, "Strict");
                ok(resp, null);
                return;
            default:
                break;
        }

        // Everything below needs the logged-in admin
        if (!isAdmin(m, req)) {
            error(resp, 401, "Log in to Admin Settings first.");
            return;
        }
        switch (action) {
            case "password": {
                if (!ac.attempt(addr)) {   // counted before the check
                    error(resp, 429, TOO_MANY);
                    return;
                }
                String err;
                try {
                    err = ac.changeMaster(req.getParameter("current"), req.getParameter("password"));
                } catch (AccessControl.Busy e) {
                    ac.undoAttempt(addr);   // not checked: not a guess
                    throw e;
                }
                if (err != null && err.startsWith("The current")) {
                    error(resp, 401, err);
                    return;
                }
                if (err != null && !AccessControl.isSaveWarning(err)) {
                    error(resp, 400, err);
                    return;
                }
                ac.undoAttempt(addr);
                logger.info("Counter-Strike: master password changed (other admin logins ended)");
                // Every admin session ended with the old password: this browser gets a new one
                setCookie(req, resp, ADMIN_COOKIE, ac.createAdminSession(), AccessControl.adminSessionSeconds(), "Strict");
                ok(resp, err);
                return;
            }
            case "settings": {
                // Admin Settings' one Save Changes: the play password and storage (always), matches at
                // once (maxMatches) and learning maps for bots (learnMaps), as they are when not sent, the
                // connection log's keepDays and proxies, the tags' tagsEnabled and tagNames, and a new
                // master password (masterCurrent, masterNew), each when sent. Everything is checked
                // before anything is saved; a refusal names its field, for the page to show it there.
                AccessControl.Settings st = new AccessControl.Settings();
                try {
                    st.storeMb = Integer.parseInt(String.valueOf(req.getParameter("storeMb")).trim());
                } catch (NumberFormatException e) {
                    fieldError(resp, 400, "storeMb", "The storage per player must be a whole number of MB.");
                    return;
                }
                try {
                    st.totalMb = Integer.parseInt(String.valueOf(req.getParameter("totalMb")).trim());
                } catch (NumberFormatException e) {
                    fieldError(resp, 400, "totalMb", "The storage for all players must be a whole number of MB.");
                    return;
                }
                String max = req.getParameter("maxMatches");   // when not sent, as it is
                st.maxMatches = ac.getSettings().maxMatches;
                if (max != null) {
                    try {
                        st.maxMatches = Integer.parseInt(max.trim());
                    } catch (NumberFormatException e) {
                        fieldError(resp, 400, "maxMatches", "Matches at once must be a whole number.");
                        return;
                    }
                }
                String learn = req.getParameter("learnMaps");
                st.learnMaps = learn == null ? ac.getSettings().learnMaps : "true".equals(learn);
                boolean required = "true".equals(req.getParameter("playRequired"));
                String playPw = req.getParameter("playPassword");
                String bad = AccessControl.check(st);
                if (bad != null) {
                    fieldError(resp, 400, bad.startsWith("The storage per player") ? "storeMb"
                            : bad.startsWith("Matches") ? "maxMatches" : "totalMb", bad);
                    return;
                }
                bad = AccessControl.checkPlay(required, playPw);
                if (bad != null) {
                    fieldError(resp, 400, "playPassword", bad);
                    return;
                }
                String keep = req.getParameter("keepDays");
                String proxies = req.getParameter("proxies");
                int days = 0;
                if (keep != null) {
                    try {
                        days = Integer.parseInt(keep.trim());
                    } catch (NumberFormatException e) {
                        days = -1;
                    }
                    bad = ConnectionLog.checkKeepDays(days);
                    if (bad != null) {
                        fieldError(resp, 400, "keepDays", bad);
                        return;
                    }
                    bad = ConnectionLog.checkProxies(proxies, new ArrayList<>(), new ArrayList<>());
                    if (bad != null) {
                        fieldError(resp, 400, "proxies", bad);
                        return;
                    }
                }
                String tagsOn = req.getParameter("tagsEnabled");
                GameTags tags = m.events.tags();
                if (tagsOn != null && tags == null) {
                    fieldError(resp, 503, "tagsEnabled", "Tags aren't available on this gateway (see the gateway log).");
                    return;
                }
                String masterNew = req.getParameter("masterNew");
                boolean master = masterNew != null && !masterNew.isEmpty();
                if (master) {
                    bad = AccessControl.checkNewMaster(masterNew);
                    if (bad != null) {
                        fieldError(resp, 400, "masterNew", bad);
                        return;
                    }
                    // Last of the checks, as it counts as a guess at the master password
                    if (!ac.attempt(addr)) {
                        fieldError(resp, 429, "masterCurrent", TOO_MANY);
                        return;
                    }
                    String err;
                    try {
                        err = ac.changeMaster(req.getParameter("masterCurrent"), masterNew);
                    } catch (AccessControl.Busy e) {
                        ac.undoAttempt(addr);   // not checked: not a guess
                        throw e;
                    }
                    if (err != null && err.startsWith("The current")) {
                        fieldError(resp, 401, "masterCurrent", err);
                        return;
                    }
                    if (err != null && !AccessControl.isSaveWarning(err)) {
                        fieldError(resp, 400, "masterNew", err);
                        return;
                    }
                    ac.undoAttempt(addr);
                    logger.info("Counter-Strike: master password changed (other admin logins ended)");
                    // Every admin session ended with the old password: this browser gets a new one
                    setCookie(req, resp, ADMIN_COOKIE, ac.createAdminSession(), AccessControl.adminSessionSeconds(), "Strict");
                }
                // Saved: a failure here is only a file that couldn't be written (the change applies)
                List<String> warnings = new ArrayList<>();
                String err = ac.updateSettings(st);
                if (err != null) {
                    warnings.add(err);
                }
                m.games().maxMatches(st.maxMatches);   // running matches play on; new ones wait below the cap
                m.games().learnMaps(st.learnMaps);     // off: the map being learned is finished, no other started
                err = ac.updatePlay(required, playPw);
                if (err != null) {
                    warnings.add(err);
                }
                if (keep != null) {
                    err = m.connections.update(days, proxies);
                    if (err != null) {
                        warnings.add(err);
                    }
                }
                if (tagsOn != null) {
                    err = tags.update("true".equals(tagsOn), "true".equals(req.getParameter("tagNames")));
                    if (err != null) {
                        warnings.add(err);
                    }
                }
                logger.info("Counter-Strike: admin settings saved (storage per player {} MB, for all {} MB, {} matches at once, "
                        + "learn maps for bots {}, play password {})",
                        st.storeMb, st.totalMb, st.maxMatches, st.learnMaps ? "on" : "off", ac.isPlayRequired() ? "on" : "off");
                ok(resp, warnings.isEmpty() ? null : warnings.get(0));
                return;
            }
            case "generate":
                json(resp, 200, "{\"password\":" + Json.string(ac.generatePlayPassword()) + "}");
                return;
            default:
                resp.sendError(404);
        }
    }

    private static void error(HttpServletResponse resp, int status, String msg) throws IOException {
        json(resp, status, "{\"error\":" + Json.string(msg) + "}");
    }

    /** A refusal of one setting: field is its parameter's name, for the page to show the message beside it. */
    private static void fieldError(HttpServletResponse resp, int status, String field, String msg) throws IOException {
        json(resp, status, "{\"error\":" + Json.string(msg) + ",\"field\":" + Json.string(field) + "}");
    }

    private static void needPassword(HttpServletResponse resp) throws IOException {
        json(resp, 401, "{\"error\":\"The play password is needed.\",\"needPassword\":true}");
    }

    private static void ok(HttpServletResponse resp, String warning) throws IOException {
        json(resp, 200, warning == null ? "{\"ok\":true}" : "{\"ok\":true,\"warning\":" + Json.string(warning) + "}");
    }

    // ---------------------------------------------------------------- player id

    /** The browser's player id, made (and set as a cookie) on its first page. */
    private static String playerId(HttpServletRequest req, HttpServletResponse resp) {
        String id = existingPlayer(req);
        if (id != null) {
            return id;
        }
        byte[] b = new byte[16];
        RANDOM.nextBytes(b);
        id = PackBuilder.hex(b);
        resp.addHeader("Set-Cookie", COOKIE + "=" + id + "; Path=" + BASE + "; Max-Age=315360000; HttpOnly; SameSite=Lax"
                + (req.isSecure() ? "; Secure" : ""));
        return id;
    }

    /**
     * Whose store a request uses (CStrikeModule.storeFor: the play page's game=, else the
     * signed-in player's); null, with the answer sent, when there is none for it.
     */
    private static String store(CStrikeModule m, HttpServletRequest req, HttpServletResponse resp) throws IOException {
        String key = existingPlayer(req) == null ? null : m.storeFor(query(req, "game"), signedIn(m, req));
        if (key == null || key.startsWith("!")) {
            storeRefused(resp, key);
            return null;
        }
        return key;
    }

    /**
     * A parameter from the URL's query only (getParameter would read a form-encoded body too, and
     * a PUT's body is the file).
     */
    static String query(HttpServletRequest req, String name) {
        String q = req.getQueryString();
        if (q == null) {
            return null;
        }
        for (String part : q.split("&")) {
            int eq = part.indexOf('=');
            String k = eq < 0 ? part : part.substring(0, eq);
            if (k.equals(name)) {
                try {
                    return java.net.URLDecoder.decode(eq < 0 ? "" : part.substring(eq + 1), StandardCharsets.UTF_8);
                } catch (IllegalArgumentException e) {
                    return null;
                }
            }
        }
        return null;
    }

    /** The signed-in player (the cssignin cookie's), or null. */
    static Players.Info signedIn(CStrikeModule m, HttpServletRequest req) {
        return m.accounts.find(cookie(req, Players.COOKIE));
    }

    /**
     * The player's name in a match: the signed-in player's, else the one asked (name=, from the
     * start page's Name in Matches or the play page's Join), else empty.
     */
    private static String matchName(HttpServletRequest req) {
        CStrikeModule m = GatewayHook.getModule();
        Players.Info me = m == null ? null : signedIn(m, req);
        if (me != null) {
            return me.name;
        }
        String asked = req.getParameter("name");
        asked = asked == null ? "" : asked.trim().replaceAll("\\s+", " ");
        return Players.NAME.matcher(asked).matches() ? asked : "";
    }

    /**
     * Sign-in: a name and a password find the player (Players), from any browser. A pair not seen
     * before answers {"new": true} (a mistyped password shows here, before anything is made), and
     * create=1 makes the player. Counted against the address as the passwords are: a guess finds a
     * player or not.
     */
    private static void signIn(CStrikeModule m, HttpServletRequest req, HttpServletResponse resp) throws IOException {
        if (!playAllowed(m, req)) {
            needPassword(resp);
            return;
        }
        String name = req.getParameter("name"), pw = req.getParameter("password");
        String bad = Players.checkName(name);
        if (bad == null) {
            bad = Players.checkPassword(pw);
        }
        if (bad != null) {
            error(resp, 400, bad);
            return;
        }
        AccessControl ac = m.access;
        String addr = "player:" + attemptKey(m, req);   // counted apart from the play and admin passwords
        // New players: five every 5 minutes from an address, so a script can't fill the folder.
        // Refusals that don't depend on the password come before it's checked: answered after,
        // they would tell a right guess from a wrong one without counting it
        String newAddr = "newplayer:" + attemptKey(m, req);
        boolean create = "1".equals(req.getParameter("create"));
        if (create && m.storeFull()) {
            error(resp, 507, "The gateway's storage for players is full: ask the admin to make room.");
            return;
        }
        if (create && ac.isLockedOut(newAddr)) {
            error(resp, 429, "Too many new players from here. Wait a few minutes and try again.");
            return;
        }
        if (!ac.attempt(addr)) {
            error(resp, 429, TOO_MANY);
            return;
        }
        String id;
        try {
            id = m.accounts.id(name, pw);
        } catch (AccessControl.Busy e) {
            ac.undoAttempt(addr);
            throw e;
        }
        Players.Info i = m.accounts.find(id);
        boolean isNew = i == null;
        if (isNew) {
            // A name and password that find nobody stay counted, as a wrong password would: asking
            // ("new") and creating alike, so neither is a free guess at someone else's password
            if (!create) {
                json(resp, 200, "{\"new\":true,\"name\":" + Json.string(name.trim().replaceAll("\\s+", " ")) + "}");
                return;
            }
            if (!ac.attempt(newAddr)) {   // checked above; another request took the last one meanwhile
                error(resp, 429, "Too many new players from here. Wait a few minutes and try again.");
                return;
            }
            try {
                i = m.accounts.create(id, name);
            } catch (IOException e) {
                ac.undoAttempt(newAddr);
                logger.warn("Counter-Strike: could not create a player: {}", e.getMessage());
                error(resp, 500, "Could not create the player on the gateway.");
                return;
            }
        } else {
            // A player found: this attempt is taken back, not the address's earlier misses (signing
            // in as a player of one's own mustn't reset the count of guesses at someone else's)
            ac.undoAttempt(addr);
            m.accounts.touch(i);
        }
        setCookie(req, resp, Players.COOKIE, id, SIGN_IN_SECONDS, "Lax");
        json(resp, 200, "{\"ok\":true,\"created\":" + isNew + ",\"name\":" + Json.string(i.name)
                + ",\"lastPlayed\":" + i.lastPlayed + ",\"now\":" + System.currentTimeMillis() + "}");
    }

    private static String existingPlayer(HttpServletRequest req) {
        Cookie[] cookies = req.getCookies();
        if (cookies != null) {
            for (Cookie c : cookies) {
                if (COOKIE.equals(c.getName()) && CStrikeModule.PLAYER_ID.matcher(c.getValue()).matches()) {
                    return c.getValue();
                }
            }
        }
        return null;
    }

    /**
     * A request from this gateway's own pages: its Origin (when sent) is this host, as the browser
     * addressed it (the Host header, or a trusted proxy's X-Forwarded-Host: ConnectionLog.sameHost).
     */
    static boolean isSameOrigin(HttpServletRequest req) {
        String origin = req.getHeader("Origin");
        if (origin == null || origin.isEmpty()) {
            return true;
        }
        return originIsHere(req, origin);
    }

    /** The Origin is this gateway's (false if it's missing). */
    static boolean originIsHere(HttpServletRequest req, String origin) {
        if (origin == null || origin.isEmpty()) {
            return false;
        }
        try {
            String authority = java.net.URI.create(origin).getRawAuthority();
            CStrikeModule m = GatewayHook.getModule();
            if (m != null) {
                return m.connections.sameHost(req, authority);
            }
            String host = req.getHeader("Host");
            return host != null && host.equalsIgnoreCase(authority);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /** A browser's POST says where it came from: an Origin, and this gateway's. */
    private static boolean hasOrigin(HttpServletRequest req) {
        return originIsHere(req, req.getHeader("Origin"));
    }

    /**
     * The key attempts are counted by (lockouts, new players): the address the connection log
     * records, which believes X-Forwarded-For only from the trusted proxies, so behind a proxy one
     * player's wrong guesses don't lock out everyone; an IPv6 address by its /64.
     */
    private static String attemptKey(CStrikeModule m, HttpServletRequest req) {
        return ConnectionLog.addressKey(m.connections.where(req).addr);
    }

    // ---------------------------------------------------------------- heartbeat body

    /** A string field of the heartbeat's small JSON object, limited to safe characters. */
    private static String field(String json, String name, int max) {
        Matcher mt = Pattern.compile("\"" + name + "\":\"([^\"\\\\]{0," + max + "})\"").matcher(json);
        return mt.find() ? mt.group(1).replaceAll("[^A-Za-z0-9 _.()'-]", "") : "";
    }

    private static double number(String json, String name) {
        Matcher mt = Pattern.compile(String.format(NUM.pattern(), name)).matcher(json);
        try {
            return mt.find() ? Double.parseDouble(mt.group(1)) : 0;
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    // ---------------------------------------------------------------- files from the jar

    private static void serveLicense(String name, HttpServletResponse resp) throws IOException {
        if (!LICENSE_NAME.matcher(name).matches()) {
            resp.sendError(404);
            return;
        }
        try (InputStream in = CStrikeServlet.class.getResourceAsStream("/licenses/" + name)) {
            if (in == null) {
                resp.sendError(404);
                return;
            }
            resp.setContentType("text/plain; charset=UTF-8");
            resp.setHeader("Cache-Control", "public, max-age=86400");
            try (OutputStream out = resp.getOutputStream()) {
                in.transferTo(out);
            }
        }
    }

    /** A license text of the installed game code (user-lib/cstrike/gamecode/licenses/), which the jar doesn't carry. */
    private static void serveGameCodeLicense(String name, HttpServletResponse resp) throws IOException {
        CStrikeModule m = GatewayHook.getModule();
        // Plain text files of simple names, as the licenses page lists them, and of license size
        java.nio.file.Path p = m == null || !name.matches("[a-z0-9][a-z0-9._-]*\\.txt") ? null : m.gameCode.licenses().resolve(name);
        if (p == null || !Files.isRegularFile(p) || Files.size(p) > 1 << 20) {
            resp.sendError(404);
            return;
        }
        resp.setContentType("text/plain; charset=UTF-8");
        resp.setHeader("Cache-Control", "no-cache");
        try (OutputStream out = resp.getOutputStream()) {
            Files.copy(p, out);
        }
    }

    private static void serveStatic(String name, HttpServletResponse resp) throws IOException {
        if (!STATIC_NAME.matcher(name).matches()) {
            resp.sendError(404);
            return;
        }
        try (InputStream in = CStrikeServlet.class.getResourceAsStream("/static/" + name)) {
            if (in == null) {
                resp.sendError(404);
                return;
            }
            resp.setContentType(name.endsWith(".png") ? "image/png" : "text/javascript; charset=UTF-8");
            resp.setHeader("Cache-Control", name.endsWith(".png") ? "public, max-age=86400" : "no-cache");
            try (OutputStream out = resp.getOutputStream()) {
                in.transferTo(out);
            }
        }
    }

    /** The client's engine and scripts, gzipped once (7.1 MB of WebAssembly becomes about 2.7 MB). */
    private static final Map<String, byte[]> GZIPPED = new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * The browser client's files: the engine's from the jar (scripts/build-client.sh puts them
     * there), the game code's from its own folder once it matches this build (GameCode).
     */
    private static void client(String name, HttpServletRequest req, HttpServletResponse resp) throws IOException {
        if (!CLIENT_FILE.matcher(name).matches()) {
            resp.sendError(404);
            return;
        }
        String accept = req.getHeader("Accept-Encoding");
        boolean gzip = (name.endsWith(".wasm") || name.endsWith(".js")) && accept != null && accept.contains("gzip");
        CStrikeModule m = GatewayHook.getModule();
        byte[] code = null;
        if (m != null && m.gameCode.has(name)) {
            code = m.gameCode.file(name);
            if (code == null) {
                resp.sendError(404);
                return;
            }
        }
        // The gzipped copy is made once and kept (a game code file's for the files read at the
        // time); the plain file is read for each request
        String key = code == null ? name : name + "@" + System.identityHashCode(code);
        byte[] data = gzip ? GZIPPED.get(key) : null;
        if (data == null) {
            byte[] plain = code != null ? code : resource("/client/" + name);
            if (plain == null) {
                resp.sendError(404);
                return;
            }
            data = gzip ? GZIPPED.computeIfAbsent(key, k -> gzip(plain)) : plain;
        }
        resp.setHeader("Cache-Control", "no-cache");
        resp.setContentType(name.endsWith(".html") ? "text/html; charset=UTF-8"
                : name.endsWith(".wasm") ? "application/wasm"
                : name.endsWith(".js") ? "text/javascript; charset=UTF-8" : "application/json");
        if (gzip) {
            resp.setHeader("Content-Encoding", "gzip");
        }
        resp.setHeader("Vary", "Accept-Encoding");
        resp.setContentLength(data.length);
        try (OutputStream out = resp.getOutputStream()) {
            out.write(data);
        }
    }

    // ---------------------------------------------------------------- helpers

    private static byte[] resource(String path) throws IOException {
        try (InputStream in = CStrikeServlet.class.getResourceAsStream(path)) {
            return in == null ? null : in.readAllBytes();
        }
    }

    private static byte[] gzip(byte[] plain) {
        java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream(plain.length / 2);
        try (java.util.zip.GZIPOutputStream gz = new java.util.zip.GZIPOutputStream(bo)) {
            gz.write(plain);
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        return bo.toByteArray();
    }

    /** Path after "/cstrike/", without a trailing slash. */
    private static String route(HttpServletRequest req) {
        String p = req.getPathInfo();
        if (p == null) {
            return "";
        }
        if (p.startsWith("/cstrike")) {
            p = p.substring("/cstrike".length());
        }
        while (p.startsWith("/")) {
            p = p.substring(1);
        }
        while (p.endsWith("/")) {
            p = p.substring(0, p.length() - 1);
        }
        return p;
    }

    private static void html(HttpServletResponse resp, String body) throws IOException {
        resp.setContentType("text/html; charset=UTF-8");
        resp.setHeader("Cache-Control", "no-store");
        resp.getWriter().write(body);
    }

    private static void json(HttpServletResponse resp, int status, String body) throws IOException {
        resp.setStatus(status);
        resp.setContentType("application/json; charset=UTF-8");
        resp.setHeader("Cache-Control", "no-store");
        resp.getWriter().write(body);
    }
}
