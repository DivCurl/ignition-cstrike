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
import jakarta.servlet.http.HttpServletResponse;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The servlet's routes for the Metrics and Connections pages (CStrikeServlet hands these paths
 * over), all for the logged-in admin only (403 otherwise; the pages offer the admin login):
 * <ul>
 *   <li>GET metrics: the page; GET metrics/history?range=24h|7d|30d|1y: its data (History)</li>
 *   <li>GET connections: the page; GET connections/list (from, to in ms; name, address; offset,
 *       limit), connections/csv (the same filters; tz, the browser's time zone), connections/state
 *       (Admin Settings)</li>
 *   <li>POST connections/settings (keepDays, proxies), connections/delete (Delete All Now)</li>
 * </ul>
 */
final class MetricsRoutes {

    private MetricsRoutes() {
    }

    static boolean handlesGet(String path) {
        return path.equals("metrics") || path.startsWith("metrics/") || path.equals("connections") || path.startsWith("connections/");
    }

    /** POST "metrics" stays the pages' reports (Metrics): only the connection log's actions here. */
    static boolean handlesPost(String path) {
        return path.startsWith("connections/");
    }

    static void get(CStrikeModule m, String path, HttpServletRequest req, HttpServletResponse resp) throws IOException {
        if (m == null) {
            json(resp, 503, "{\"error\":\"The Counter-Strike module is not running.\"}");
            return;
        }
        boolean admin = CStrikeServlet.isAdmin(m, req);
        if (path.equals("metrics") || path.equals("connections")) {
            boolean metrics = path.equals("metrics");
            if (!admin) {
                resp.setStatus(403);
                html(resp, adminOnly(metrics));
                return;
            }
            html(resp, metrics ? metricsPage() : connectionsPage(m));
            return;
        }
        if (!admin) {
            json(resp, 403, "{\"error\":\"Log in to Admin Settings first.\"}");
            return;
        }
        switch (path) {
            case "metrics/history": {
                String range = CStrikeServlet.query(req, "range");
                json(resp, 200, m.history.json(range == null ? "24h" : range, Runtime.getRuntime().availableProcessors()));
                return;
            }
            case "connections/state": {
                ConnectionLog log = m.connections;
                Object[] tot = log.totals();
                ConnectionLog.Where w = log.where(req);
                json(resp, 200, "{\"keepDays\":" + log.keepDays() + ",\"proxies\":" + Json.string(log.proxiesText())
                        + ",\"count\":" + tot[0] + ",\"bytes\":" + tot[1] + ",\"oldest\":" + Json.string((String) tot[2])
                        + ",\"skipped\":" + tot[3]
                        + ",\"you\":" + Json.string(w.addr) + ",\"via\":" + Json.string(w.via) + "}");
                return;
            }
            case "connections/list":
                list(m, req, resp);
                return;
            case "connections/csv":
                csv(m, req, resp);
                return;
            default:
                resp.sendError(404);
        }
    }

    /** POST (the servlet has checked the request's origin). */
    static void post(CStrikeModule m, String path, HttpServletRequest req, HttpServletResponse resp) throws IOException {
        if (!CStrikeServlet.isAdmin(m, req)) {
            json(resp, 403, "{\"error\":\"Log in to Admin Settings first.\"}");
            return;
        }
        switch (path) {
            case "connections/settings": {
                int days;
                try {
                    days = Integer.parseInt(String.valueOf(req.getParameter("keepDays")).trim());
                } catch (NumberFormatException e) {
                    json(resp, 400, "{\"error\":\"Keep connections 7, 30, 90 or 365 days, or Off.\"}");
                    return;
                }
                String err = m.connections.update(days, req.getParameter("proxies"));
                if (err != null && !err.startsWith("Saved until")) {
                    json(resp, 400, "{\"error\":" + Json.string(err) + "}");
                    return;
                }
                json(resp, 200, err == null ? "{\"ok\":true}" : "{\"ok\":true,\"warning\":" + Json.string(err) + "}");
                return;
            }
            case "connections/delete":
                m.connections.deleteAll();
                json(resp, 200, "{\"ok\":true}");
                return;
            default:
                resp.sendError(404);
        }
    }

    // ---------------------------------------------------------------- the connection log's data

    private static long param(HttpServletRequest req, String name, long def) {
        try {
            String v = CStrikeServlet.query(req, name);
            return v == null || v.isEmpty() ? def : Long.parseLong(v.trim());
        } catch (NumberFormatException e) {
            return def;
        }
    }

    /** The list's and the CSV's connections, newest first, a day's file at a time (ConnectionLog.scan). */
    private static void rows(CStrikeModule m, HttpServletRequest req, java.util.function.Consumer<ConnectionLog.Conn> sink) {
        long now = System.currentTimeMillis();
        long to = param(req, "to", now + 60_000);
        long from = param(req, "from", to - 7 * 86_400_000L);
        String name = CStrikeServlet.query(req, "name"), address = CStrikeServlet.query(req, "address");
        m.connections.scan(from, to, name == null ? "" : name, address == null ? "" : address, sink);
    }

    /** Distinct addresses counted up to this many ("10000+" past it) */
    private static final int MAX_ADDRESSES = 10_000;

    private static void list(CStrikeModule m, HttpServletRequest req, HttpServletResponse resp) throws IOException {
        Map<String, ConnectionLog.Conn> open = m.connections.openNow();
        long offset = Math.max(0, param(req, "offset", 0));
        int limit = (int) Math.max(1, Math.min(500, param(req, "limit", 50)));
        Set<String> addrs = new HashSet<>();
        List<ConnectionLog.Conn> page = new java.util.ArrayList<>();
        long[] total = {0};
        // Streamed: the page's rows and the counts are kept, not every connection in the range
        rows(m, req, c -> {
            if (total[0] >= offset && total[0] < offset + limit) {
                page.add(c);
            }
            total[0]++;
            if (addrs.size() < MAX_ADDRESSES) {
                addrs.add(c.addr);
            }
        });
        Object[] tot = m.connections.totals();
        StringBuilder sb = new StringBuilder("{\"now\":").append(System.currentTimeMillis()).append(",\"total\":").append(total[0])
                .append(",\"addresses\":").append(addrs.size()).append(",\"addressesCapped\":").append(addrs.size() >= MAX_ADDRESSES)
                .append(",\"connectedNow\":").append(open.size())
                .append(",\"keepDays\":").append(m.connections.keepDays()).append(",\"count\":").append(tot[0])
                .append(",\"bytes\":").append(tot[1]).append(",\"oldest\":").append(Json.string((String) tot[2]))
                .append(",\"skipped\":").append(tot[3]).append(",\"rows\":[");
        for (int i = 0; i < page.size(); i++) {
            ConnectionLog.Conn c = page.get(i);
            boolean isOpen = open.containsKey(c.id);
            sb.append(i > 0 ? "," : "").append("{\"t0\":").append(c.t0).append(",\"t1\":").append(c.t1 > 0 ? Long.toString(c.t1) : "null")
                    .append(",\"open\":").append(isOpen).append(",\"name\":").append(Json.string(c.name))
                    .append(",\"signed\":").append(c.signed).append(",\"addr\":").append(Json.string(c.addr))
                    .append(",\"via\":").append(Json.string(c.via)).append(",\"ua\":").append(Json.string(c.ua))
                    .append(",\"game\":").append(Json.string(c.game)).append(",\"match\":").append(Json.string(c.match))
                    .append(",\"map\":").append(Json.string(c.map)).append(",\"mode\":").append(Json.string(c.mode)).append('}');
        }
        json(resp, 200, sb.append("]}").toString());
    }

    private static void csv(CStrikeModule m, HttpServletRequest req, HttpServletResponse resp) throws IOException {
        ZoneId zone = ZoneId.systemDefault();
        try {
            String tz = CStrikeServlet.query(req, "tz");
            if (tz != null && tz.matches("[A-Za-z0-9_+\\-/]{1,64}")) {
                zone = ZoneId.of(tz);
            }
        } catch (RuntimeException e) {
            // the gateway's own
        }
        ZoneId z = zone;
        DateTimeFormatter f = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
        Map<String, ConnectionLog.Conn> open = m.connections.openNow();
        resp.setContentType("text/csv; charset=UTF-8");
        resp.setHeader("Cache-Control", "no-store");
        resp.setHeader("Content-Disposition", "attachment; filename=\"cstrike-connections-" + LocalDate.now(zone) + ".csv\"");
        // Streamed to the browser a row at a time: nothing but a day's file is held
        try (java.io.Writer out = new java.io.BufferedWriter(new java.io.OutputStreamWriter(resp.getOutputStream(), StandardCharsets.UTF_8), 65536)) {
            out.write("\uFEFFStart,End,Seconds,Name,Signed In,Address,Via Proxy,Browser,Game,Match,Map,Time Zone\r\n");
            java.io.IOException[] failed = {null};
            rows(m, req, c -> {
                if (failed[0] != null) {
                    return;
                }
                boolean isOpen = open.containsKey(c.id);
                String end = isOpen ? "connected" : c.t1 > 0 ? f.format(ZonedDateTime.ofInstant(Instant.ofEpochMilli(c.t1), z)) : "";
                String secs = c.t1 > 0 ? Long.toString((c.t1 - c.t0) / 1000) : isOpen ? Long.toString((System.currentTimeMillis() - c.t0) / 1000) : "";
                String game = "start".equals(c.game) ? "Start page" : "practice".equals(c.mode) ? "Bot practice" : "Match";
                try {
                    out.write(cell(f.format(ZonedDateTime.ofInstant(Instant.ofEpochMilli(c.t0), z))) + ',' + cell(end) + ','
                            + secs + ',' + cell(c.name) + ',' + (c.signed ? "yes" : "no") + ','
                            + cell(c.addr) + ',' + cell(c.via) + ',' + cell(c.ua.replace('\u00b7', '-'))
                            + ',' + cell(game) + ',' + cell(c.match) + ',' + cell(c.map) + ','
                            + cell(z.getId()) + "\r\n");
                } catch (java.io.IOException e) {
                    failed[0] = e;   // the browser went away: the rest is skipped
                }
            });
        }
    }

    /** A CSV cell: quoted when it needs to be, and never read as a formula by a spreadsheet. */
    static String cell(String s) {
        if (s == null) {
            return "";
        }
        if (!s.isEmpty() && "=+-@\t\r".indexOf(s.charAt(0)) >= 0) {
            s = "'" + s;
        }
        return s.matches("[^\",\r\n]*") ? s : "\"" + s.replace("\"", "\"\"") + "\"";
    }

    // ---------------------------------------------------------------- the pages

    static final String CSS = ""
            + ":root{--second:#b8923a}"
            + ".card-title.row{display:flex;align-items:baseline;gap:18px;margin-bottom:14px}"
            + ".range-row{display:flex;align-items:center;flex-wrap:wrap;gap:10px 18px;margin-bottom:18px}"
            + ".seg{display:flex;border:1px solid #383838}"
            + ".seg button{background:none;border:0;border-right:1px solid #383838;font-family:inherit;padding:6px 14px;font-size:12px;letter-spacing:1px;text-transform:uppercase;color:#9a9a9a;cursor:pointer}"
            + ".seg button:last-child{border-right:0}.seg button:hover{color:#ddd}"
            + ".seg button[aria-pressed=true]{background:var(--accent-btn);color:#e6e6e6;box-shadow:inset 0 -2px 0 var(--accent)}"
            + ".range-row .muted{margin-left:auto}"
            + ".linkish{background:none;border:0;font-family:inherit;color:#e8a33d;font-size:12px;letter-spacing:1px;cursor:pointer;padding:0}"
            + ".linkish:hover{color:#ffc266}"
            + ".figures{display:grid;grid-template-columns:repeat(4,minmax(0,1fr))}"
            + "@media (max-width:900px){.figures{grid-template-columns:repeat(2,minmax(0,1fr));gap:14px 0}}"
            + ".figure{padding:2px 18px;border-left:1px solid #222}.figure:first-child{padding-left:0;border-left:0}"
            + ".figure .label{color:#9a9a9a;font-size:11px;text-transform:uppercase;letter-spacing:2px}"
            + ".figure .value{color:#e6e6e6;font-size:30px;margin:8px 0 4px}.figure .value small{font-size:14px;color:#9a9a9a;margin-left:4px}"
            + ".figure .sub{color:#8a8a8a;font-size:12px}"
            + ".two{display:grid;grid-template-columns:minmax(0,1fr) minmax(0,1fr);gap:18px;margin-bottom:18px}"
            + "@media (max-width:1000px){.two{grid-template-columns:minmax(0,1fr)}}"
            + ".two .card{margin-bottom:0}"
            + ".legend{margin-left:auto;display:flex;flex-wrap:wrap;gap:6px 18px;color:#b4b4b4;font-size:11px;font-weight:normal;letter-spacing:1px;text-transform:none}"
            + ".legend i{display:inline-block;width:16px;height:2px;vertical-align:middle;margin-right:6px}"
            + ".legend i.band{height:8px;opacity:.35}.legend i.tick{width:2px;height:9px;background:#e0735f}"
            + "svg{display:block}svg text{font-family:'Courier New',monospace}"
            + ".chart{position:relative;min-height:40px}"
            + ".chart-note{margin-top:10px}.chart-note b{color:#c8c8c8;font-weight:normal}"
            + ".maps{width:100%;border-collapse:collapse;font-size:12px}"
            + ".maps th,.maps td{text-align:left;padding:5px 8px;border-bottom:1px solid #1e1e1e;white-space:nowrap}"
            + ".maps td.num,.maps th.num{text-align:right}.maps td.barcell{width:50%}"
            + ".maps .bar{height:8px;background:var(--accent);border-radius:0 4px 4px 0}.maps .title{color:#8a8a8a}"
            + ".hist{display:flex;align-items:flex-end;gap:14px;height:150px;padding:0 4px;border-bottom:1px solid #333}"
            + ".hist .col{flex:1;display:flex;flex-direction:column;align-items:center;justify-content:flex-end;height:100%}"
            + ".hist .col .n{color:#b4b4b4;font-size:12px;margin-bottom:4px}"
            + ".hist .col .b{width:100%;background:var(--accent);border-radius:4px 4px 0 0}"
            + ".hist-labels{display:flex;gap:14px;padding:6px 4px 0}.hist-labels span{flex:1;text-align:center;color:#8a8a8a;font-size:11px}"
            + ".empty{border:1px dashed #333;padding:26px;text-align:center;color:#8a8a8a;font-size:12px;line-height:1.6}"
            + ".privacy{color:#7a7a7a;font-size:11px;line-height:1.6;margin:4px 0 10px}"
            + ".table-view{max-height:480px;overflow:auto}.table-view table td,.table-view table th{white-space:nowrap}"
            + ".table-view td.num,.table-view th.num{text-align:right}"
            + ".sr{position:absolute;width:1px;height:1px;overflow:hidden;clip:rect(0 0 0 0);white-space:nowrap}"
            // the Connections page
            + ".card-title .summary{margin-left:auto;color:#b4b4b4;font-size:12px;font-weight:normal;letter-spacing:0;text-transform:none}"
            + ".card-title .summary b{color:#e6e6e6;font-weight:normal}"
            + ".filters{display:flex;align-items:flex-end;flex-wrap:wrap;gap:12px 14px;margin-bottom:18px}"
            + ".filters .field{width:200px}.filters .field.date{width:170px}.filters .d-small-btn{margin-bottom:1px;padding:8px 12px}"
            + ".filters .right{margin-left:auto}"
            + "input[type=date]{background:#0d0d0d;border:1px solid #383838;color:#c8c8c8;font-family:inherit;font-size:13px;padding:0 10px;height:31px;width:100%;outline:none;color-scheme:dark}"
            + ".filters input[type=text]{height:31px;padding:0 10px}input::placeholder{color:#666}"
            + ".log-wrap{overflow-x:auto}"
            + ".log{width:100%;border-collapse:collapse;font-size:12px}"
            + ".log th,.log td{text-align:left;padding:6px 8px;border-bottom:1px solid #1e1e1e;white-space:nowrap}"
            + ".log th{color:#888;text-transform:uppercase;letter-spacing:1px;font-weight:normal;border-bottom-color:#2a2a2a}"
            + ".log td.num,.log th.num{text-align:right}"
            + ".log tr.day td{color:#9a9a9a;font-size:11px;letter-spacing:2px;text-transform:uppercase;padding-top:14px;border-bottom-color:#2a2a2a}"
            + ".log .signed{color:var(--accent-soft);font-weight:bold}.log .anon{color:#8a8a8a}"
            + ".log .via{color:#8a8a8a;margin-left:8px}.log .dim{color:#8a8a8a}.log tr.now td{background:#10161c}"
            + ".log-more{display:flex;align-items:center;gap:18px;margin-top:14px}"
            + ".footer-notice{color:#6e6e6e;font-size:11px;margin-top:6px}";

    private static String page(String title, String body) {
        return Pages.head(title).replace("</style></head>", CSS + "</style></head>") + Pages.header() + body + Pages.footer();
    }

    private static String bar(String id, String links) {
        return "<div class=\"stats-bar\" id=\"" + id + "\"><span>Loading...</span><span class=\"stat-links\">" + links + "</span></div>";
    }

    private static String link(String path, String label) {
        return "<a class=\"stat-link\" href=\"" + CStrikeServlet.BASE + "/" + path + "\">[" + label + "]</a>";
    }

    static String metricsPage() {
        String body = bar("mxBar", link("connections", "Connections") + link("", "Back"))
                + "<div class=\"range-row\"><div class=\"seg\" role=\"group\" aria-label=\"Range\">"
                + "<button type=\"button\" data-range=\"24h\" aria-pressed=\"false\">24 Hours</button>"
                + "<button type=\"button\" data-range=\"7d\" aria-pressed=\"false\">7 Days</button>"
                + "<button type=\"button\" data-range=\"30d\" aria-pressed=\"false\">30 Days</button>"
                + "<button type=\"button\" data-range=\"1y\" aria-pressed=\"false\">1 Year</button></div>"
                + "<div class=\"muted\"><span id=\"mxNote\"></span> &middot; <button type=\"button\" class=\"linkish\" id=\"mxTable\" aria-expanded=\"false\">Table View</button></div></div>"
                + "<div id=\"mxError\" class=\"error\" role=\"alert\"></div>"
                + "<div class=\"card\"><div class=\"card-title\" id=\"mxSummaryTitle\">Summary</div><div class=\"figures\" id=\"mxFigures\"></div></div>"
                + "<div class=\"card\" id=\"mxTableCard\" hidden><div class=\"card-title\">Table View</div><div class=\"table-view\" id=\"mxTableBody\"></div></div>"
                + "<div class=\"card\"><div class=\"card-title row\"><span>Players and Games</span><div class=\"legend\">"
                + "<span><i style=\"background:var(--accent)\"></i>Players at once (peak in each step)</span>"
                + "<span><i style=\"background:var(--second)\"></i>Games at once</span></div></div><div class=\"chart\" id=\"mxPlayers\"></div></div>"
                + "<div class=\"two\"><div class=\"card\"><div class=\"card-title row\"><span>Frame Rate</span><div class=\"legend\">"
                + "<span><i style=\"background:var(--accent)\"></i>Median</span><span><i class=\"band\" style=\"background:var(--accent)\"></i>Slowest 5%</span>"
                + "<span><i class=\"tick\"></i>Stall</span></div></div><div class=\"chart\" id=\"mxFps\"></div><div class=\"chart\" id=\"mxStalls\"></div>"
                + "<div class=\"muted chart-note\" id=\"mxFpsNote\"></div></div>"
                + "<div class=\"card\"><div class=\"card-title row\"><span>Gateway</span><div class=\"legend\">"
                + "<span><i style=\"background:var(--accent)\"></i>Gateway process</span><span><i style=\"background:var(--second)\"></i>Match servers</span>"
                + "</div></div><div class=\"chart\" id=\"mxCpu\"></div><div class=\"muted chart-note\" id=\"mxCpuNote\"></div></div></div>"
                + "<div class=\"two\"><div class=\"card\"><div class=\"card-title\">Maps Played</div><div id=\"mxMaps\"></div></div>"
                + "<div class=\"card\"><div class=\"card-title\">Session Length</div><div id=\"mxSessions\"></div></div></div>"
                + "<div class=\"privacy\">Counts only: no player names, no addresses. Kept 48 hours by the minute, 30 days by the quarter hour, "
                + "2 years by the day. Admin only.</div>"
                + "<script src=\"" + CStrikeServlet.BASE + "/static/metrics.js\"></script>";
        return page("Ignition Counter-Strike - Metrics", body);
    }

    static String connectionsPage(CStrikeModule m) {
        int keep = m.connections.keepDays();
        String body = bar("cxBar", link("metrics", "Metrics") + link("", "Back"))
                + "<div class=\"filters\">"
                + "<div class=\"field\"><label for=\"cxName\">Name</label><input type=\"text\" id=\"cxName\" placeholder=\"Any name\" autocomplete=\"off\" spellcheck=\"false\"></div>"
                + "<div class=\"field\"><label for=\"cxAddr\">Address</label><input type=\"text\" id=\"cxAddr\" placeholder=\"Any address\" autocomplete=\"off\" spellcheck=\"false\"></div>"
                + "<div class=\"field date\"><label for=\"cxFrom\">From</label><input type=\"date\" id=\"cxFrom\"></div>"
                + "<div class=\"field date\"><label for=\"cxTo\">To</label><input type=\"date\" id=\"cxTo\"></div>"
                + "<button type=\"button\" class=\"d-small-btn\" id=\"cxClear\">Clear</button>"
                + "<button type=\"button\" class=\"d-small-btn right\" id=\"cxCsv\">Download CSV</button></div>"
                + "<div id=\"cxError\" class=\"error\" role=\"alert\"></div>"
                + "<div class=\"card\"><div class=\"card-title row\"><span>Newest First</span><span class=\"summary\" id=\"cxSummary\" aria-live=\"polite\"></span></div>"
                + "<div class=\"log-wrap\"><table class=\"log\"><thead><tr><th scope=\"col\">Time</th><th scope=\"col\" class=\"num\">Duration</th>"
                + "<th scope=\"col\">Name</th><th scope=\"col\">Address</th><th scope=\"col\">Browser</th><th scope=\"col\">Game</th><th scope=\"col\">Map</th></tr></thead>"
                + "<tbody id=\"cxRows\"></tbody></table></div>"
                + "<div class=\"log-more\"><button type=\"button\" class=\"d-small-btn\" id=\"cxMore\" hidden>Show 50 More</button>"
                + "<span class=\"muted\" id=\"cxShowing\"></span></div></div>"
                + "<div class=\"privacy\" id=\"cxPrivacy\">" + (keep > 0 ? "Kept " + keep + " days, then deleted (Admin Settings)."
                        : "Off: nothing new is recorded (Admin Settings); what's here stays until it's deleted there.")
                + " Admin only: nothing here goes into the metrics, the tags or the gateway's logs.</div>"
                + "<script src=\"" + CStrikeServlet.BASE + "/static/connections.js\"></script>";
        return page("Ignition Counter-Strike - Connections", body);
    }

    /** Without the admin's login: what the page is, and the admin login (static/admin.js). */
    static String adminOnly(boolean metrics) {
        String what = metrics ? "Metrics" : "Connections";
        String body = "<div class=\"stats-bar\"><span>" + what + "</span><span class=\"stat-links\">" + link("", "Back") + "</span></div>"
                + "<div class=\"card\"><div class=\"card-title\">Admin Only</div><div class=\"muted\">"
                + (metrics ? "The Metrics page shows how the gateway's games are used over time" : "The connection log lists who connected, from where and when")
                + ", for the gateway's admin. Log in with the master password to see it.</div>"
                + "<div class=\"d-actions\" style=\"margin-top:14px\"><button type=\"button\" class=\"d-small-btn\" id=\"mxLogin\">Log In</button></div></div>"
                + "<div class=\"dialog\" id=\"adminDialog\"><div class=\"dialog-box\" id=\"adminBox\"></div></div>"
                + "<script>window.csAdminReturn=true;</script>"
                + "<script src=\"" + CStrikeServlet.BASE + "/static/admin.js\"></script>"
                + "<script>document.getElementById('mxLogin').addEventListener('click',function(){window.openAdminSettings();});"
                + "window.openAdminSettings();</script>";
        return page("Ignition Counter-Strike - " + what, body);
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
