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
import java.util.List;

/**
 * The servlet's routes for stats and game event tags (CStrikeServlet hands these paths over):
 * <ul>
 *   <li>GET stats/me: the signed-in player's stats ({"signedIn":false} for an anonymous one)</li>
 *   <li>GET stats/leaderboard: the players who chose to be on it</li>
 *   <li>POST stats/leaderboard (on=true|false): the signed-in player on the leaderboard, or off it</li>
 *   <li>GET gametags/state, POST gametags/save (enabled, names): Admin Settings, the admin only</li>
 * </ul>
 */
final class StatsRoutes {

    private StatsRoutes() {
    }

    static boolean handles(String path) {
        return path.startsWith("stats/") || path.startsWith("gametags/");
    }

    static void get(CStrikeModule m, String path, HttpServletRequest req, HttpServletResponse resp) throws IOException {
        if (m == null) {
            json(resp, 503, "{\"error\":\"The Counter-Strike module is not running.\"}");
            return;
        }
        switch (path) {
            case "stats/me": {
                Players.Info me = CStrikeServlet.signedIn(m, req);
                if (me == null) {
                    json(resp, 200, "{\"signedIn\":false}");
                    return;
                }
                Stats.Record r = m.stats.read(me.folder);
                json(resp, 200, "{\"signedIn\":true,\"name\":" + Json.string(me.name) + ",\"leaderboard\":" + r.leaderboard
                        + "," + r.totals.json() + "}");
                return;
            }
            case "stats/leaderboard": {
                Players.Info me = CStrikeServlet.signedIn(m, req);
                List<String[]> rows = m.stats.leaderboard();
                StringBuilder sb = new StringBuilder("{\"rows\":[");
                for (int i = 0; i < rows.size(); i++) {
                    String[] r = rows.get(i);
                    sb.append(i > 0 ? "," : "").append("{\"name\":").append(Json.string(r[1]))
                            .append(",\"kills\":").append(r[2]).append(",\"deaths\":").append(r[3])
                            .append(",\"headshots\":").append(r[4]).append(",\"botKills\":").append(r[5])
                            .append(",\"matches\":").append(r[6])
                            .append(",\"you\":").append(me != null && me.folder.equals(r[0])).append('}');
                }
                json(resp, 200, sb.append("]}").toString());
                return;
            }
            case "gametags/state": {
                if (!CStrikeServlet.isAdmin(m, req)) {
                    json(resp, 403, "{\"error\":\"Log in to Admin Settings first.\"}");
                    return;
                }
                GameTags t = m.events.tags();
                json(resp, 200, "{\"available\":" + (t != null) + ",\"provider\":" + Json.string(GameTags.PROVIDER)
                        + ",\"enabled\":" + (t != null && t.enabled()) + ",\"names\":" + (t != null && t.names())
                        + ",\"exists\":" + (t != null && t.providerExists())
                        + ",\"eventsLastSecond\":" + (t == null ? 0 : t.eventsLastSecond())
                        + ",\"dropped\":" + (t == null ? 0 : t.droppedEvents()) + "}");
                return;
            }
            default:
                resp.sendError(404);
        }
    }

    /** POST (the servlet has checked the request's origin). */
    static void post(CStrikeModule m, String path, HttpServletRequest req, HttpServletResponse resp) throws IOException {
        switch (path) {
            case "stats/leaderboard": {
                Players.Info me = CStrikeServlet.signedIn(m, req);
                if (me == null) {
                    json(resp, 403, "{\"error\":\"Sign in to keep stats.\"}");
                    return;
                }
                boolean on = "true".equals(req.getParameter("on"));
                try {
                    m.stats.setLeaderboard(me.folder, on);
                } catch (Exception e) {
                    json(resp, 500, "{\"error\":\"Couldn't save that on the gateway; try again.\"}");
                    return;
                }
                json(resp, 200, "{\"ok\":true,\"leaderboard\":" + on + "}");
                return;
            }
            case "gametags/save": {
                if (!CStrikeServlet.isAdmin(m, req)) {
                    json(resp, 403, "{\"error\":\"Log in to Admin Settings first.\"}");
                    return;
                }
                GameTags t = m.events.tags();
                if (t == null) {
                    json(resp, 503, "{\"error\":\"Tags aren't available on this gateway (see the gateway log).\"}");
                    return;
                }
                String err = t.update("true".equals(req.getParameter("enabled")), "true".equals(req.getParameter("names")));
                json(resp, 200, err == null ? "{\"ok\":true}" : "{\"ok\":true,\"warning\":" + Json.string(err) + "}");
                return;
            }
            default:
                resp.sendError(404);
        }
    }

    private static void json(HttpServletResponse resp, int status, String body) throws IOException {
        resp.setStatus(status);
        resp.setContentType("application/json; charset=UTF-8");
        resp.setHeader("Cache-Control", "no-store");
        resp.getWriter().write(body);
    }
}
