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

import java.io.File;
import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The module's HTML pages: the start page, Controls Help and the licenses. The start page is
 * rendered from a {@link StartData} the servlet gathers from the module ({@link #startData}), so
 * it can also be rendered from sample data for a look at the layout.
 */
final class Pages {

    private Pages() {
    }

    static final String ACCENT = "#5b8fc7";

    // ---------------------------------------------------------------- maps

    /**
     * The maps Counter-Strike 1.6 ships, by scenario, with the names players use for them (the maps'
     * own titles are mostly empty).
     */
    static final String[][][] MAPS = {
        {{"Bomb Defusal"}, {"de_airstrip", "Airstrip"}, {"de_aztec", "Aztec"}, {"de_cbble", "Cobblestone"},
            {"de_chateau", "Chateau"}, {"de_dust", "Dust"}, {"de_dust2", "Dust II"}, {"de_inferno", "Inferno"},
            {"de_nuke", "Nuke"}, {"de_piranesi", "Piranesi"}, {"de_prodigy", "Prodigy"}, {"de_storm", "Storm"},
            {"de_survivor", "Survivor"}, {"de_torn", "Torn"}, {"de_train", "Train"}, {"de_vertigo", "Vertigo"}},
        {{"Hostage Rescue"}, {"cs_747", "747"}, {"cs_assault", "Assault"}, {"cs_backalley", "Back Alley"},
            {"cs_estate", "Estate"}, {"cs_havana", "Havana"}, {"cs_italy", "Italy"}, {"cs_militia", "Militia"},
            {"cs_office", "Office"}, {"cs_siege", "Siege"}},
        {{"VIP Assassination"}, {"as_oilrig", "Oilrig"}},
    };

    static final String DEFAULT_MAP = "de_dust2";

    /** A map's name as players know it ("Dust II"), or "" for one the game doesn't ship. */
    static String friendly(String map) {
        for (String[][] g : MAPS) {
            for (int i = 1; i < g.length; i++) {
                if (g[i][0].equals(map)) {
                    return g[i][1];
                }
            }
        }
        return "";
    }

    /** A map's scenario, from its prefix. */
    static String scenario(String map) {
        return map.startsWith("de_") ? "Bomb Defusal" : map.startsWith("cs_") ? "Hostage Rescue"
                : map.startsWith("as_") ? "VIP Assassination" : map.startsWith("es_") ? "Escape" : "Other";
    }

    /** "de_dust2 (Dust II)", or the map name alone. */
    static String mapLabel(String map) {
        String f = friendly(map);
        return f.isEmpty() ? map : map + " (" + f + ")";
    }

    /** The maps in the gateway's game data (cstrike/maps/*.bsp), sorted. */
    static List<String> maps(CStrikeModule m) {
        List<String> out = new ArrayList<>();
        File dir = m == null ? null : new File(new File(m.dataDir, "cstrike"), "maps");
        String[] names = dir == null ? null : dir.list();
        if (names != null) {
            for (String f : names) {
                String n = f.toLowerCase(Locale.ROOT);
                if (n.endsWith(".bsp") && n.matches("[a-z0-9_]{1,32}\\.bsp")) {
                    out.add(n.substring(0, n.length() - 4));
                }
            }
        }
        java.util.Collections.sort(out);
        return out;
    }

    // ---------------------------------------------------------------- the look

    /** Players shown in the Games card (the most recent). */
    static final int MAX_ROWS = 30;
    /** The Players table lists pages that left or went away this long ago at most; older ones are only counted */
    static final long RECENT_MS = 10 * 60_000L;
    /** A match's bots waiting for the gateway to make the map's navigation file (NavFiles) */
    static final String BOTS_WAITING = "Bots join once the gateway has learned this map (the first time only, a few minutes).";
    /** Bots a match may have: each costs its server about 0.1 ms a frame, more at round starts */
    static final int MAX_BOTS = 16;

    static final String STYLE = ""
            + ":root{--accent:" + ACCENT + ";--accent-btn:#142334;--accent-btn-text:#d8e6f4;--accent-soft:#9cc2e6;--accent-dim:#26425f;--t:#e0735f;--ct:#8fbde6}"
            + "*{box-sizing:border-box;margin:0;padding:0}"
            + "body{background:#0d0d0d;color:#c8c8c8;font-family:'Courier New',monospace}"
            + ".page{padding:24px}"
            + ".cards{display:grid;grid-template-columns:minmax(0,3fr) minmax(0,2fr);gap:18px;align-items:stretch;margin-bottom:18px}"
            + ".cards .card{margin-bottom:0}"
            + "@media (max-width:1000px){.cards{grid-template-columns:minmax(0,1fr)}}"
            + ".player-bar{display:flex;flex-wrap:wrap;align-items:flex-end;gap:14px 18px}"
            + ".player-bar .field{width:200px}"
            + ".player-bar .field.wide{width:260px}"
            + ".acct{display:flex;align-items:center;justify-content:space-between;gap:10px;background:#0d0d0d;border:1px solid #383838;padding:0 3px 0 10px;font-size:13px;height:31px}"
            + ".acct .who{color:#c8c8c8;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}"
            + ".acct .who.signed{color:var(--accent-soft);font-weight:bold}"
            + ".acct .d-small-btn{padding:3px 10px}"
            + ".bar-note{flex-basis:100%;margin-top:-4px}"
            + ".bar-note b{color:#c8c8c8;font-weight:normal}"
            + ".bar-stats{flex-basis:100%;display:flex;flex-wrap:wrap;align-items:center;gap:6px 18px;font-size:12px;color:#8a8a8a;margin-top:-4px}"
            + ".bar-stats .st-title{color:var(--accent);text-transform:uppercase;letter-spacing:2px}"
            + ".bar-stats b{color:#c8c8c8;font-weight:normal}.bar-stats .d-small-btn{padding:3px 10px}"
            + ".bar-title{color:var(--accent);font-size:13px;font-weight:bold;text-transform:uppercase;letter-spacing:3px;align-self:center;margin-right:6px}"
            + ".footer{border-top:1px solid #1a1a1a;padding-top:14px;margin-top:8px}"
            + ".footer-note{color:#808080;font-size:11px;letter-spacing:1px}"
            + ".footer-note a{color:#9a9a9a}"
            + ".footer-notice{color:#6e6e6e;font-size:11px;margin-top:6px}"
            + ".btn-row{display:flex;gap:12px}.btn-row .btn{flex:1}"
            + ".header{border-bottom:1px solid #333;padding-bottom:14px;margin-bottom:8px}"
            + ".header-row{display:flex;align-items:center;gap:18px}"
            // The emblem: a crosshair drawn for this project, square, 110 px (a 220 px image, sharp on high-DPI screens)
            + ".header-logo{display:block;width:110px;height:110px;flex:none}"
            + ".emblem{width:110px;height:110px;border:1px dashed #4a4a4a;background:#151515;color:#666;font-size:10px;letter-spacing:2px;text-transform:uppercase;display:flex;align-items:center;justify-content:center;text-align:center;line-height:1.5;flex:none}"
            + ".header-text{display:flex;flex-direction:column;gap:6px}"
            + ".header-title{color:var(--accent);font-size:28px;font-weight:bold;text-transform:uppercase;letter-spacing:6px}"
            + ".header-desc{color:#b4b4b4;font-size:13px;letter-spacing:3px;text-transform:uppercase}"
            + ".header-credit{color:#8c8c8c;font-size:12px;letter-spacing:1px}"
            + ".header-credit a{color:#e8a33d;font-weight:bold;text-decoration:none}"
            + ".stats-bar{display:flex;align-items:center;flex-wrap:wrap;color:#999;font-size:12px;margin:10px 0 22px 0;gap:4px 0}"
            + ".stats-bar .sep{margin:0 10px;color:#444}"
            + ".stat-links{margin-left:auto;display:flex;gap:14px}"
            + ".stat-link{color:#e8a33d;font-size:12px;text-decoration:none;letter-spacing:1px;text-transform:uppercase}"
            + ".stat-link:hover,a:hover{color:#ffc266}"
            + ".card{background:#111;border:1px solid #2a2a2a;padding:20px 22px;margin-bottom:18px}"
            + ".card-title{color:var(--accent);font-size:13px;font-weight:bold;text-transform:uppercase;letter-spacing:3px;margin-bottom:16px;padding-bottom:10px;border-bottom:1px solid #2a2a2a}"
            + ".sub-title{color:#9a9a9a;font-size:12px;text-transform:uppercase;letter-spacing:2px;margin:18px 0 8px}"
            + ".sub-title.first{margin-top:0}"
            + ".fields{display:grid;grid-template-columns:repeat(auto-fit,minmax(180px,1fr));gap:14px}"
            + ".host-fields{grid-template-columns:repeat(3,minmax(0,1fr));align-items:end}"
            + "@media (max-width:1300px){.host-fields{grid-template-columns:repeat(2,minmax(0,1fr))}}"
            + ".field label{display:block;color:#aaa;font-size:12px;text-transform:uppercase;letter-spacing:2px;margin-bottom:6px}"
            + ".field .hint{color:#7a7a7a;font-size:11px;margin-top:5px;line-height:1.4}"
            + "select,input[type=text],input[type=number],input[type=password]{background:#0d0d0d;border:1px solid #383838;color:#c8c8c8;font-family:inherit;font-size:13px;padding:7px 10px;width:100%;outline:none}"
            + "input:focus,select:focus{border-color:var(--accent)}"
            + "input:disabled{opacity:.75}"
            + ".btn{display:block;width:100%;background:var(--accent-btn);color:var(--accent-btn-text);border:1px solid var(--accent);font-family:inherit;font-size:12px;font-weight:bold;text-transform:uppercase;letter-spacing:3px;padding:10px 0;cursor:pointer;margin-top:18px}"
            + ".btn:disabled{opacity:.5;cursor:default}"
            + "table{width:100%;border-collapse:collapse;font-size:12px}"
            + "th,td{text-align:left;padding:6px 8px;border-bottom:1px solid #222;vertical-align:top}"
            + "th{color:#888;text-transform:uppercase;letter-spacing:1px;font-weight:normal}"
            + "td.nowrap{white-space:nowrap}"
            + "a{color:#e8a33d;text-decoration:none}"
            + ".muted{color:#8a8a8a;font-size:12px;line-height:1.5}"
            + ".ok{color:#9fbf5a}.warn{color:#ffb347}"
            + ".t{color:var(--t)}.ct{color:var(--ct)}.bot{color:#777}.you{color:#8a8a8a}"
            + ".d-small-btn{background:#1a1a1a;color:#ddd;border:1px solid #444;font-family:inherit;font-size:11px;letter-spacing:1px;text-transform:uppercase;padding:6px 12px;cursor:pointer;white-space:nowrap}"
            + ".d-small-btn:hover{border-color:var(--accent);color:#fff}"
            + ".d-small-btn:disabled{opacity:.5;cursor:default}"
            + ".d-small-btn.join{background:var(--accent-btn);color:var(--accent-btn-text);border-color:var(--accent)}"
            + ".d-small-btn.end{border-color:#7a4318;color:#ffd0a8;background:#2a1405}"
            + ".d-small-btn.end.confirm{border-color:#ff8844;color:#ff8844}"
            + ".future-tag{display:inline-block;margin-left:10px;padding:2px 8px;border:1px dashed #6a5a3a;color:#e8a33d;font-size:10px;letter-spacing:2px;vertical-align:middle;text-transform:uppercase;font-weight:normal}"
            + ".group{margin-top:16px;border:1px solid #2a2a2a;padding:12px 14px 14px}"
            + ".group-head{color:#aaa;font-size:12px;text-transform:uppercase;letter-spacing:2px;margin-bottom:10px}"
            + ".more{margin-top:12px}"
            + ".more-fields{margin-top:12px;display:none}.more-fields.open{display:grid}"
            + ".error{color:#ff8866;font-size:12px;margin-top:10px}.error:empty{display:none}"
            + "tr.picked td{background:#0f1b28}"
            + "kbd{display:inline-block;background:#1a1a1a;border:1px solid #444;border-bottom-width:2px;border-radius:3px;padding:1px 6px;margin:1px 2px;font-family:inherit;font-size:12px;color:#ddd}"
            + ".controls{display:grid;grid-template-columns:repeat(3,minmax(0,1fr));gap:18px;align-items:start}"
            + "@media (max-width:1000px){.controls{grid-template-columns:minmax(0,1fr)}}"
            + ".controls .col{display:flex;flex-direction:column;gap:18px}"
            + ".controls .card{margin-bottom:0}"
            + ".controls td:last-child,.controls th:last-child{text-align:right;white-space:nowrap}"
            + ".controls-note{margin:18px 0}"
            // Dialogs: the play password, a name for a match, Sign In, Admin Settings (static/admin.js)
            + ".dialog{display:none;position:fixed;inset:0;background:rgba(0,0,0,.92);z-index:100;align-items:center;justify-content:center;overflow-y:auto;padding:24px 0}"
            + ".dialog.visible{display:flex}"
            + ".dialog-box{background:#111;border:1px solid var(--accent-dim);padding:30px 34px;width:100%;max-width:480px;margin:auto}"
            + ".dialog-box.small{max-width:380px;text-align:center}"
            + ".d-title{color:var(--accent);font-size:14px;font-weight:bold;text-transform:uppercase;letter-spacing:4px;text-align:center;margin-bottom:14px}"
            + ".d-text{color:#b4b4b4;font-size:12px;line-height:1.5;margin-bottom:16px}"
            + ".d-match{color:#c8c8c8;font-size:12px;margin-bottom:14px;padding:8px;border:1px solid #2a2a2a;background:#0d0d0d}"
            + ".d-match:empty{display:none}"
            + ".d-section{color:var(--accent);font-size:12px;font-weight:bold;text-transform:uppercase;letter-spacing:3px;margin:22px 0 10px;padding-bottom:6px;border-bottom:1px solid #2a2a2a}"
            + ".d-field{margin-bottom:12px}"
            + ".d-field label{display:block;color:#aaa;font-size:12px;text-transform:uppercase;letter-spacing:2px;margin-bottom:6px}"
            + ".d-hint{color:#8c8c8c;font-size:11px;line-height:1.5;margin-top:5px}"
            + ".d-msg{color:#ff6b6b;font-size:12px;min-height:16px;margin:10px 0 4px;line-height:1.4}"
            + ".d-msg.ok{color:#9fbf5a}.d-msg.pending{color:#ff8844}"
            // Admin Settings: a setting's refusal beside it, and the one Save Changes kept in view (at the
            // foot of the dialog overlay, past its 24 px padding)
            + ".d-err{color:#ff6b6b;font-size:11px;line-height:1.4;margin-top:4px}.d-err:empty{display:none}.d-err.ok{color:#9fbf5a}"
            + "input.bad,select.bad{border-color:#ff6b6b}"
            + ".d-savebar{position:sticky;bottom:-24px;z-index:1;display:flex;align-items:center;gap:16px;background:#111;"
            + "margin:22px -34px 0;padding:12px 34px;border-top:1px solid #2a2a2a}"
            + ".d-savebar .btn{width:auto;padding:10px 22px;margin:0;flex:none}"
            + ".d-savebar .d-msg{margin:0;min-height:0}"
            + ".d-row{display:flex;gap:8px}.d-row input{flex:1;letter-spacing:1px}"
            + ".d-actions{display:flex;align-items:center;gap:18px}"
            + ".d-actions .btn{width:auto;padding:10px 22px;margin-top:6px}"
            + ".d-link{background:none;border:none;color:#9a9a9a;font-family:inherit;font-size:12px;letter-spacing:1px;text-transform:uppercase;cursor:pointer;padding:6px 0}"
            + ".d-link:hover{color:#ddd;text-decoration:underline}"
            + ".d-link.block{display:block;margin:14px auto 0}"
            + ".d-who{color:var(--accent-soft)}"
            + ".d-footer{display:flex;justify-content:space-between;margin-top:24px;padding-top:10px;border-top:1px solid #2a2a2a}"
            + ".check{display:flex;align-items:center;gap:8px;font-size:13px}";

    /** The emblem (a crosshair drawn for this project), when the module carries one: static/cstrike-emblem.png. */
    static boolean hasEmblem() {
        return Pages.class.getResource("/static/cstrike-emblem.png") != null;
    }

    /** The tab's icon: static/cstrike-emblem-44.png when the module has one, else a plain square in the accent. */
    static String icon() {
        return Pages.class.getResource("/static/cstrike-emblem-44.png") != null ? CStrikeServlet.BASE + "/static/cstrike-emblem-44.png"
                : "data:image/svg+xml,%3Csvg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 16 16'%3E%3Crect width='16' height='16' fill='%235b8fc7'/%3E%3C/svg%3E";
    }

    static String head(String title) {
        return "<!DOCTYPE html><html lang=\"en\"><head><meta charset=\"UTF-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">"
                + "<link rel=\"icon\" href=\"" + icon() + "\">"
                + "<title>" + esc(title) + "</title><style>" + STYLE + "</style></head><body><div class=\"page\">";
    }

    static String header() {
        return "<div class=\"header\"><div class=\"header-row\">"
                + (hasEmblem() ? "<img class=\"header-logo\" src=\"" + CStrikeServlet.BASE + "/static/cstrike-emblem.png\" alt=\"Counter-Strike\">"
                        : "<div class=\"emblem\" aria-hidden=\"true\">Counter-<br>Strike</div>")
                + "<div class=\"header-text\"><div class=\"header-title\">Ignition Counter-Strike</div>"
                + "<div class=\"header-desc\">Perspective Gateway Module</div>"
                + "<div class=\"header-credit\">by <a href=\"https://github.com/DivCurl\">DivCurl</a></div></div></div></div>";
    }

    /** The footer's and the licenses page's line on who this isn't. */
    static final String NOT_AFFILIATED = "Not affiliated with or endorsed by Valve or Inductive Automation. "
            + "Counter-Strike and Half-Life are trademarks of Valve Corporation; Ignition is a trademark of Inductive Automation, Inc.";

    static String footer() {
        CStrikeModule m = GatewayHook.getModule();
        return "<div class=\"footer\"><div class=\"footer-note\">IGNITION COUNTER-STRIKE &nbsp;&middot;&nbsp; GNU GPL v3 &nbsp;&middot;&nbsp; "
                + "<a href=\"https://github.com/DivCurl/ignition-cstrike\">github.com/DivCurl/ignition-cstrike</a>"
                + " &nbsp;&middot;&nbsp; <a href=\"" + CStrikeServlet.BASE + "/licenses\">Licenses</a></div>"
                + "<div class=\"footer-notice\">" + NOT_AFFILIATED + "</div>"
                // the connection log's notice, while it records (Admin Settings)
                + (m != null && m.connections.recording() ? "<div class=\"footer-notice\">This gateway records connections "
                        + "(address, time, name) for its admin.</div>" : "")
                + "</div></div></body></html>";
    }

    // ---------------------------------------------------------------- start page: its data

    /** Everything the start page shows. */
    static final class StartData {
        boolean running, ready, admin;
        /** The Game Data status, as HTML */
        String dataStatus = "";
        int playing, maxMatches;
        long uptimeSeconds;
        String ignition = "", module = "";
        /** The signed-in player's name; null: anonymous */
        String signedName;
        List<String> maps = new ArrayList<>();
        /** Maps whose bots' navigation file the gateway hasn't made yet */
        List<String> navPending = new ArrayList<>();
        /** The game server's state ("ready", "compiling ..."), shown when it isn't ready */
        String server = "";
        List<Match> matches = new ArrayList<>();
        List<PlayerRow> players = new ArrayList<>();
        int morePlayers;
        String gateway = "";
        /** The optional hd pack's size (the HD models); 0 when the gateway's game data has none */
        long hdBytes;
    }

    /** A running match, for the Matches card and the Games card's servers. */
    static final class Match {
        String id = "", shortId = "", host = "", map = "";
        int maxPlayers, timeLimit, people, bots;
        long seconds, memoryMB, stalls;
        double cpu;
        boolean mine, canEnd;
        /** Its bots wait for the map's navigation file */
        boolean botsWaiting;
        /** The match's players by team (name; " BOT" marks a bot), from its server's log */
        List<String> t = new ArrayList<>(), ct = new ArrayList<>(), unassigned = new ArrayList<>();
        /** Rounds won; -1: not known yet */
        int scoreT = -1, scoreCT = -1;
        String round = "";
        /** This browser's own player in it (marked "(you)") */
        String you = "";
    }

    /** A page that reported to the gateway (its heartbeat). */
    static final class PlayerRow {
        String name = "", match = "", team = "", status = "", playingFor = "", ping = "", fps = "", data = "";
        boolean you, anonymous;
        int stalls;
    }

    /** The start page's data from the module, for this browser (player) and its signed-in player (me). */
    static StartData startData(CStrikeModule m, String player, Players.Info me, boolean admin) {
        StartData d = new StartData();
        long now = System.currentTimeMillis();
        d.running = m != null;
        d.admin = admin;
        d.signedName = me == null ? null : me.name;
        d.ignition = GatewayHook.getIgnitionVersion();
        d.module = GatewayHook.getModuleVersion();
        d.maps = maps(m);
        com.cstrike.server.NavFiles navs = m.games().navs();
        if (navs != null) {
            for (String map : d.maps) {
                if (!navs.ready(map)) {
                    d.navPending.add(map);
                }
            }
        }
        d.ready = m != null && "ready".equals(m.status) && !d.maps.isEmpty();
        d.dataStatus = dataStatus(m, d.maps.size());
        if (m == null) {
            return d;
        }
        d.uptimeSeconds = (now - m.started) / 1000;
        PackBuilder.Pack hd = d.ready ? m.hdPack : null;
        d.hdBytes = hd == null ? 0 : hd.size;
        d.maxMatches = m.games().maxMatches();
        d.server = m.games().status();
        for (CStrikeModule.Player p : m.players.values()) {
            if (p.playing(now) && !p.match.isEmpty()) {
                d.playing++;
            }
        }
        String myName = me != null ? me.name : "";
        CStrikeModule.Player mine = player == null ? null : m.players.get(player);
        for (com.cstrike.server.GameServer g : m.games().list()) {
            com.cstrike.server.GameServer.Options o = g.options();
            Match x = new Match();
            x.id = g.id();
            x.host = o.hostName;
            x.map = o.map;
            x.maxPlayers = o.maxPlayers;
            x.timeLimit = o.timeLimit;
            x.seconds = secondsOf(g);
            x.cpu = g.cpuPercent();
            x.memoryMB = g.memoryBytes() >> 20;
            x.stalls = g.stalls();
            x.mine = player != null && player.equals(o.host);
            x.canEnd = x.mine || admin;
            x.people = g.players();
            x.botsWaiting = g.botsWaiting();
            MatchLog.State s = MatchLog.of(g.id());
            if (mine != null && g.id().equals(mine.match) && mine.playing(now)) {
                x.you = mine.name.isEmpty() ? myName : mine.name;
            }
            if (s != null) {
                s.teams(x.t, x.ct, x.unassigned);
                x.bots = s.bots();
                x.scoreT = s.scoreT();
                x.scoreCT = s.scoreCT();
                x.round = s.round();
            }
            // People the log hasn't seen join a team yet (or the log isn't on): by their link's name
            if (s == null || x.t.size() + x.ct.size() + x.unassigned.size() - x.bots < x.people) {
                x.unassigned.clear();
                for (String n : g.playerNames()) {
                    if (!x.t.contains(n) && !x.ct.contains(n)) {
                        x.unassigned.add(n);
                    }
                }
            }
            d.matches.add(x);
        }
        shortIds(d.matches);
        MatchLog.keepOnly(d.matches.stream().map(x -> x.id).collect(java.util.stream.Collectors.toList()));
        List<CStrikeModule.Player> all = new ArrayList<>(m.players.values());
        all.sort((a, b) -> Long.compare(b.last, a.last));
        // Pages playing now, and those gone in the last minutes: a busy hour's old pages are only
        // counted below the table, so they don't read as sessions still open
        List<CStrikeModule.Player> list = all.stream().filter(p -> p.playing(now) || now - p.last < RECENT_MS)
                .limit(MAX_ROWS).collect(java.util.stream.Collectors.toList());
        long total = m.packBytesFetched();
        for (CStrikeModule.Player p : list) {
            boolean on = p.playing(now);
            PlayerRow r = new PlayerRow();
            r.name = p.name;
            r.anonymous = p.name.isEmpty();
            r.you = p.id.equals(player);
            Match in = null;
            for (Match x : d.matches) {
                if (x.id.equals(p.match)) {
                    in = x;
                }
            }
            if (!on) {
                in = null;   // a page gone from the match isn't in it, though the match goes on
            }
            r.match = in == null ? "" : in.shortId;
            MatchLog.State s = in == null ? null : MatchLog.of(in.id);
            r.team = s == null || p.name.isEmpty() ? "" : s.teamOf(p.name);
            r.status = on ? (p.status.isEmpty() ? "Playing" : p.status) : p.left ? "Left" : "Away (no page)";
            r.playingFor = uptime((p.last - p.since) / 1000);
            r.ping = on && p.ping > 0 ? Math.round(p.ping) + " ms" : "";
            r.fps = on && p.fps > 0 ? Math.round(p.fps) + " fps" : "";
            r.data = mbShort(p.dataBytes) + " / " + mbShort(total) + " MB";
            r.stalls = p.stalls;
            d.players.add(r);
        }
        d.morePlayers = all.size() - list.size();
        var os = ManagementFactory.getOperatingSystemMXBean();
        Runtime rt = Runtime.getRuntime();
        double serverCpu = d.matches.stream().mapToDouble(x -> x.cpu).sum();
        d.gateway = rt.availableProcessors() + " Cores &middot; Load " + String.format(Locale.ROOT, "%.1f", Math.max(0, os.getSystemLoadAverage()))
                + " &middot; Memory " + String.format(Locale.ROOT, "%.1f / %.1f GB", (rt.totalMemory() - rt.freeMemory()) / 1e9, rt.maxMemory() / 1e9)
                + (d.matches.isEmpty() ? "" : " &middot; Match servers " + Math.round(serverCpu) + "% of one core")
                + (d.ready ? " &middot; Game data " + mb(total) : "");
        return d;
    }

    /** How long a match has run, from its JSON (the server's own count). */
    private static long secondsOf(com.cstrike.server.GameServer g) {
        java.util.regex.Matcher mt = java.util.regex.Pattern.compile("\"seconds\":(\\d+)").matcher(g.json());
        return mt.find() ? Long.parseLong(mt.group(1)) : 0;
    }

    /** Each match's shortest id of at least 4 characters that no other running match starts with. */
    static void shortIds(List<Match> list) {
        for (Match x : list) {
            int n = Math.min(4, x.id.length());
            while (n < x.id.length()) {
                final String p = x.id.substring(0, n);
                if (list.stream().noneMatch(o -> o != x && o.id.startsWith(p))) {
                    break;
                }
                n++;
            }
            x.shortId = x.id.substring(0, n);
        }
    }

    private static String dataStatus(CStrikeModule m, int maps) {
        if (m == null) {
            return "<span class=\"warn\">Module not running</span>";
        }
        switch (m.status) {
            case "ready":
                return maps == 0 ? "<span class=\"warn\">No maps</span> (copy your cstrike folder to the gateway)"
                        : "<span class=\"ok\">Ready</span> (" + plural(maps, "map") + (m.hdPack != null ? ", HD models" : "") + ")";
            case "building packs": {
                PackBuilder b = m.builder;
                return "<span class=\"warn\">Preparing</span>" + (b != null ? " (" + b.built.get() + " of " + b.total + " packs)" : "");
            }
            case "no data":
                return "<span class=\"warn\">None</span> (" + esc(m.detail) + ")";
            case "no game code":
                return "<span class=\"warn\">No game code</span> (" + esc(m.detail) + ")";
            case "waiting for data":
                return "<span class=\"warn\">Copying in</span> (" + esc(m.detail) + ")";
            default:   // an error: its message is in the gateway log (and /health for the admin)
                return "<span class=\"warn\">" + esc(m.status) + "</span> (see the gateway log)";
        }
    }

    // ---------------------------------------------------------------- start page

    static String plural(long n, String what) {
        return n + " " + what + (n == 1 ? "" : "s");
    }

    static String start(StartData d) {
        StringBuilder sb = new StringBuilder(head("Ignition Counter-Strike")).append(header());
        sb.append("<div class=\"stats-bar\"><span>Matches: ").append(d.matches.size()).append(d.maxMatches > 0 ? " / " + d.maxMatches : "")
                .append("</span><span class=\"sep\">|</span><span>Players: ").append(d.playing).append(" playing</span><span class=\"sep\">|</span>")
                .append("<span>Uptime: ").append(d.running ? uptime(d.uptimeSeconds) : "-").append("</span><span class=\"sep\">|</span>")
                .append("<span>Ignition Build ").append(esc(d.ignition)).append("</span><span class=\"sep\">|</span>")
                .append("<span>Counter-Strike Module Build ").append(esc(d.module)).append("</span><span class=\"sep\">|</span>")
                .append("<span>Game Data: <span id=\"gwData\">").append(d.dataStatus).append("</span></span>")
                .append("<span class=\"stat-links\"><a class=\"stat-link\" href=\"").append(CStrikeServlet.BASE).append("/controls\">[Controls Help]</a>")
                .append(d.admin ? "<a class=\"stat-link\" href=\"" + CStrikeServlet.BASE + "/metrics\">[Metrics]</a>" : "")
                .append("<a class=\"stat-link\" href=\"#\" id=\"adminLink\">[Admin Settings]</a>")
                .append("<a class=\"stat-link\" href=\"").append(CStrikeServlet.BASE).append("/\">[Refresh]</a></span></div>");

        // The Player bar: anonymous or signed in, the name in matches, and this browser's settings
        boolean signed = d.signedName != null;
        sb.append("<div class=\"card player-bar\"><div class=\"bar-title\">Player</div>")
                .append("<div class=\"field wide\"><div class=\"acct\" id=\"acct\"").append(signed ? " data-player=\"" + esc(d.signedName) + "\"" : "").append(">")
                .append(signed ? "<span class=\"who signed\">" + esc(d.signedName) + "</span><button class=\"d-small-btn\" id=\"signOut\">Sign Out</button>"
                        : "<span class=\"who\">Anonymous</span><button class=\"d-small-btn\" id=\"signIn\">Sign In</button>")
                .append("</div></div>")
                .append("<div class=\"field\"><label for=\"mpName\">Name in Matches</label>")
                .append(signed ? "<input type=\"text\" id=\"mpName\" value=\"" + esc(d.signedName) + "\" disabled title=\"Your sign-in name\">"
                        : "<input type=\"text\" id=\"mpName\" maxlength=\"15\" autocomplete=\"nickname\" spellcheck=\"false\" placeholder=\"Shown to other players\">")
                .append("</div>")
                .append("<div class=\"field\"><label for=\"csRenderer\">Renderer</label><select id=\"csRenderer\"><option value=\"gl\">OpenGL (WebGL)</option></select></div>")
                .append("<div class=\"field\"><label for=\"csRes\">Resolution</label><select id=\"csRes\">")
                .append("<option value=\"native\">Native</option><option value=\"half\">Half (faster)</option></select></div>")
                // the browser's frame rate cap (client/web/cspace.js): less GPU and CPU on fast displays
                .append("<div class=\"field\"><label for=\"csFps\">Frame Rate</label><select id=\"csFps\"")
                .append(" title=\"A display faster than this draws the game on every second (or third...) refresh: less work for the graphics and processor\">")
                .append("<option value=\"120\">Up to 120</option><option value=\"60\">Up to 60</option><option value=\"display\">Display rate</option></select></div>")
                // Models: the HD pack (cstrike_hd/, an optional pack) or the original models, for the
                // next game (the play page mounts it before the engine starts, never during one). HD
                // is the default where the gateway has it; this browser's own choice (start.js)
                // overrides it, and without cstrike_hd the HD option is disabled, so Original shows
                .append("<div class=\"field\"><label for=\"csModels\">Models</label><select id=\"csModels\" title=\"")
                .append(d.hdBytes > 0 ? "The HD pack of Counter-Strike's own install: sharper player models and buy menu pictures. About "
                        + Math.max(1, Math.round(d.hdBytes / 1e6)) + " MB more to download. Applies to the next game"
                        : d.ready ? "HD: not in this gateway's game data (cstrike_hd)" : "HD: once the game data is ready")
                .append("\"").append(d.hdBytes > 0 ? " data-hd-bytes=\"" + d.hdBytes + "\"" : "").append(">")
                .append("<option value=\"original\">Original</option><option value=\"hd\"").append(d.hdBytes > 0 ? " selected" : " disabled")
                .append(">HD</option></select></div>")
                .append("<div class=\"field\"><label for=\"csDiag\">Diagnostics</label><select id=\"csDiag\"")
                .append(" title=\"For play testing: freezes are recorded in detail and sent to the gateway's metrics log; F8 in the game marks a moment\">")
                .append("<option value=\"off\">Off</option><option value=\"on\">On (F8: mark)</option></select></div>")
                // the signed-in player's stats (static/stats.js fills it)
                .append(signed ? "<div class=\"bar-stats\" id=\"csStats\" style=\"display:none\"></div>" : "")
                .append("<div class=\"muted bar-note\">")
                .append(signed ? "Signed in as <b>" + esc(d.signedName) + "</b>: the other players see that name, and your keys and game settings "
                        + "(mouse, crosshair, video) and match stats are kept on the gateway for any browser you sign in from."
                        : "Playing anonymously: your name and game settings (keys, mouse, crosshair) stay in this browser. "
                        + "<b>Sign In</b> with a name and password to play under that name and keep your settings and stats on the gateway, "
                        + "for any browser you sign in from.")
                .append("</div></div>");
        browserLine(sb);

        hostCard(sb, d);
        joinCard(sb);
        matchesCard(sb, d);
        gamesCard(sb, d);
        dialogs(sb);
        sb.append("<script src=\"").append(CStrikeServlet.BASE).append("/static/start.js\"></script>")
                .append("<script src=\"").append(CStrikeServlet.BASE).append("/static/admin.js\"></script>")
                .append("<script src=\"").append(CStrikeServlet.BASE).append("/static/stats.js\"></script>");
        // this browser's game data: the line under the Player bar (client/packs.js, static/browser-data.js)
        sb.append("<script src=\"").append(CStrikeServlet.BASE).append("/client/packs.js\"></script>")
                .append("<script src=\"").append(CStrikeServlet.BASE).append("/static/browser-data.js\"></script>");
        if (!d.ready) {   // the controls are drawn disabled: reload once the gateway's game data is ready
            sb.append("<script src=\"").append(CStrikeServlet.BASE).append("/static/ready-wait.js\"></script>");
        }
        return sb.append(footer()).toString();
    }

    // ---------------------------------------------------------------- game data in the browser

    /**
     * The start page's This Browser line and the Game Data page: the play page's loading card's look
     * (the beat, the track and fill, the steps), the line's one row, the page's cards and map tables.
     */
    static final String DATA_STYLE = ""
            + ".beat{display:inline-block;width:9px;height:9px;border-radius:50%;background:#555;flex-shrink:0}"
            + ".beat.live{background:#9fbf5a;box-shadow:0 0 6px #9fbf5a}.beat.idle{background:#4c5a34}"
            + ".beat.stalled{background:#ffb347;box-shadow:0 0 6px #ffb347}.beat.off{background:#555}"
            + ".link-btn{color:#e8a33d;font-size:12px;letter-spacing:1px;text-transform:uppercase;background:none;border:none;font-family:inherit;cursor:pointer;padding:0;white-space:nowrap}"
            + ".link-btn:hover{color:#ffc266}.link-btn:disabled{opacity:.4;cursor:default}"
            + ".strip{display:flex;align-items:center;gap:12px;background:#111;border:1px solid #2a2a2a;padding:9px 22px;margin:-6px 0 18px;font-size:12px;color:#aaa;white-space:nowrap;overflow:hidden}"
            + ".strip .bar-title{font-size:12px;margin-right:4px}"
            + ".strip .track{width:220px;height:8px;flex:none;background:#0d0d0d;border:1px solid #383838}"
            + ".strip .fill{height:100%;background:var(--accent)}.strip .fill.paused{background:#5a5a5a}"
            + ".strip .grow{min-width:0;overflow:hidden;text-overflow:ellipsis}.strip .num{color:#ddd}"
            + ".strip .links{margin-left:auto;display:flex;gap:16px;padding-left:12px}"
            + "@media (max-width:1400px){.strip .minor{display:none}}"
            + ".top{display:grid;grid-template-columns:minmax(0,3fr) minmax(0,2fr);gap:18px;align-items:stretch;margin-bottom:18px}"
            + ".top .card{margin-bottom:0}"
            + ".held-line{font-size:14px;color:#ddd;margin-bottom:8px;display:flex;justify-content:space-between;gap:12px;align-items:baseline}"
            + ".pct-row{display:flex;align-items:baseline;justify-content:space-between;gap:12px;margin-bottom:8px}"
            + ".pct{color:#eee;font-size:30px;font-weight:bold}.amount{color:#aaa;font-size:13px;text-align:right}"
            + ".track{height:12px;background:#0d0d0d;border:1px solid #383838}.fill{height:100%;background:var(--accent)}.fill.paused{background:#5a5a5a}"
            + ".steps{margin-top:14px;font-size:13px;line-height:1.9}.steps .done{color:#9fbf5a}.steps .now{color:#eee}.steps .next{color:#777}.steps .fail{color:#ff8844}"
            + ".heart{margin-top:12px;padding-top:12px;border-top:1px solid #2a2a2a;font-size:13px;color:#aaa;display:flex;align-items:center;gap:10px}"
            + ".heart .links{margin-left:auto;display:flex;gap:18px}"
            + ".acts{display:flex;gap:12px;margin-top:16px}.acts .btn{width:auto;flex:1;margin-top:0;letter-spacing:2px}"
            + ".acts .btn.second{background:#1a1a1a;color:#ddd;border-color:#444}"
            + ".kv{width:100%;font-size:12px}.kv td{border:none;padding:4px 0;vertical-align:top}"
            + ".kv td:first-child{color:#888;width:36%;text-transform:uppercase;letter-spacing:1px;font-size:11px;padding-top:5px}"
            + ".meter{height:6px;background:#0d0d0d;border:1px solid #383838;margin:6px 0 2px}.meter div{height:100%;background:var(--accent)}"
            + ".kiosk{display:flex;gap:9px;align-items:flex-start;font-size:12px;color:#c8c8c8;margin-top:14px;padding-top:12px;border-top:1px solid #2a2a2a}"
            + ".kiosk input{margin-top:2px;accent-color:var(--accent)}.kiosk .muted{display:block;margin-top:3px}"
            + ".warnbox{background:#1a0a00;border:1px solid #663300;color:#ff8844;font-size:12px;line-height:1.55;padding:10px 12px;margin-top:12px}"
            + ".warnbox b{color:#ffb070;font-weight:bold}"
            + ".cols2{display:grid;grid-template-columns:minmax(0,1fr) minmax(0,1fr);gap:18px;align-items:start}"
            + "@media (max-width:1100px){.cols2,.top{grid-template-columns:minmax(0,1fr)}}"
            + ".cols2>div{min-width:0;overflow-x:auto}.dt td,.dt th{padding:4px 8px}.dt td{white-space:nowrap}.dt td.muted{white-space:normal}.dt td.r,.dt th.r{text-align:right}"
            + ".dt tr.grp td{color:#9a9a9a;text-transform:uppercase;letter-spacing:2px;font-size:11px;padding-top:12px;border-bottom:1px solid #2a2a2a}"
            + ".st{display:inline-flex;align-items:center;gap:8px}"
            + ".mini{display:inline-block;width:70px;height:5px;background:#181818;border:1px solid #2c2c2c;vertical-align:middle}"
            + ".mini span{display:block;height:100%;background:var(--accent)}.mini span.here{background:#9fbf5a}"
            + ".mini span.stale{background:#b07a20}.mini span.err{background:#ff8844}"
            + ".w-here{color:#9fbf5a}.w-now{color:#eee}.w-stale{color:#ffb347}.w-err{color:#ff8844}.w-none{color:#777}.w-tag{color:var(--accent-soft)}";

    /** The start page's This Browser line, under the Player bar (static/browser-data.js fills it in). */
    private static void browserLine(StringBuilder sb) {
        sb.append("<style>").append(DATA_STYLE).append("</style>")
                .append("<div class=\"strip\" id=\"csData\"><span class=\"bar-title\">This Browser</span><span class=\"beat off\"></span>")
                .append("<span class=\"grow\">Looking at this browser's game data...</span>")
                .append("<span class=\"links\"><a class=\"stat-link\" href=\"").append(CStrikeServlet.BASE).append("/data\">[Manage]</a></span></div>");
    }

    /**
     * The Game Data page (/system/cstrike/data): what this browser keeps of the gateway's game data,
     * Download All, each map's status, the browser's storage. static/data.js draws it from the pack
     * index and the browser's store (client/packs.js).
     */
    static String data(CStrikeModule m) {
        List<String> maps = maps(m);
        boolean ready = m != null && "ready".equals(m.status) && !maps.isEmpty();
        StringBuilder sb = new StringBuilder(head("Ignition Counter-Strike - Game Data")).append(header())
                .append("<style>").append(DATA_STYLE).append("</style>");
        sb.append("<div class=\"stats-bar\"><span>Game Data on the gateway: <span id=\"gwData\">")
                .append(ready ? "<span class=\"ok\">Ready</span> (" + plural(maps.size(), "map") + ", " + mb(m.packBytesFetched()) + " of packs"
                        + (m.hdPack != null ? ", HD models " + mb(m.hdPack.size) : "") + ")"
                        : dataStatus(m, maps.size()))
                .append("</span></span><span class=\"stat-links\"><a class=\"stat-link\" href=\"").append(CStrikeServlet.BASE).append("/\">[Back]</a></span></div>")
                .append("<div class=\"muted\" style=\"margin:-8px 0 18px\">What this browser keeps of the gateway's game data. Matches start with the core ")
                .append("here; each map downloads as its match starts, or ahead of time from this page.</div>")
                .append("<div class=\"top\"><div class=\"card\" id=\"dpHeld\"><div class=\"card-title\">In This Browser</div>")
                .append("<div class=\"muted\">Looking at this browser's game data...</div></div>")
                .append("<div class=\"card\" id=\"dpStorage\"><div class=\"card-title\">Storage</div><div class=\"muted\">&nbsp;</div></div></div>")
                .append("<div class=\"card\"><div class=\"card-title\">Maps</div><div class=\"cols2\" id=\"dpMaps\"></div>")
                .append("<div class=\"muted\" style=\"margin-top:12px\">A map's size counts the textures it shares with others once, with the first map ")
                .append("that needs them. Any map not here downloads as its match starts. Extras (files no map opened) are never downloaded whole: ")
                .append("a game reads the few it asks for from the gateway, one at a time.</div></div>");
        // The maps by scenario with the names players know them by (maps the admin added: Other Maps)
        StringBuilder groups = new StringBuilder("[");
        for (String[][] g : MAPS) {
            groups.append(groups.length() > 1 ? "," : "").append("{\"title\":").append(Json.string(g[0][0])).append(",\"maps\":[");
            for (int i = 1; i < g.length; i++) {
                groups.append(i > 1 ? "," : "").append('[').append(Json.string(g[i][0])).append(',').append(Json.string(g[i][1])).append(']');
            }
            groups.append("]}");
        }
        groups.append(']');
        sb.append("<script>window.CS_MAP_GROUPS=").append(groups).append(";</script>")
                .append("<script src=\"").append(CStrikeServlet.BASE).append("/client/packs.js\"></script>")
                .append("<script src=\"").append(CStrikeServlet.BASE).append("/static/data.js\"></script>");
        if (!ready) {   // reloads once the gateway's game data is ready
            sb.append("<script src=\"").append(CStrikeServlet.BASE).append("/static/ready-wait.js\"></script>");
        }
        return sb.append(footer()).toString();
    }

    /** Host a Match: the map, the game's own server settings, and the bots. */
    private static void hostCard(StringBuilder sb, StartData d) {
        String off = d.ready ? "" : " disabled";
        sb.append("<div class=\"cards\"><div class=\"card\"><div class=\"card-title\">Host a Match</div><div class=\"fields host-fields\">")
                .append("<div class=\"field\"><label for=\"mpMap\">Map</label><select id=\"mpMap\" data-nav-pending=\"")
                .append(esc(String.join(",", d.navPending))).append('"').append(off).append('>');
        List<String> left = new ArrayList<>(d.maps);
        for (String[][] g : MAPS) {
            StringBuilder opts = new StringBuilder();
            for (int i = 1; i < g.length; i++) {
                if (left.remove(g[i][0])) {
                    opts.append(option(g[i][0], g[i][0] + " (" + g[i][1] + ")", g[i][0].equals(DEFAULT_MAP)));
                }
            }
            if (opts.length() > 0) {
                sb.append("<optgroup label=\"").append(esc(g[0][0])).append("\">").append(opts).append("</optgroup>");
            }
        }
        if (!left.isEmpty()) {   // maps the admin added
            sb.append("<optgroup label=\"Other Maps\">");
            for (String map : left) {
                sb.append(option(map, map, false));
            }
            sb.append("</optgroup>");
        }
        if (d.maps.isEmpty()) {
            sb.append("<option>No maps on the gateway</option>");
        }
        sb.append("</select></div>")
                .append("<div class=\"field\"><label for=\"mpMax\">Max Players</label><select id=\"mpMax\">");
        // From 4: the engine's dedicated server raises any smaller limit to 4
        for (int n : new int[] {4, 6, 8, 10, 12, 16, 20, 24, 32}) {
            sb.append(option(String.valueOf(n), String.valueOf(n), n == 12));
        }
        sb.append("</select></div>")
                .append("<div class=\"field\"><label for=\"mpFF\">Friendly Fire</label><select id=\"mpFF\">")
                .append(option("0", "Off", true)).append(option("1", "On", false)).append("</select></div>")
                .append(number("mpTime", "Time per Map (Minutes)", "20", "0", "999", "1"))
                .append(number("mpRound", "Time per Round (Minutes)", "5", "1", "9", "0.25"))
                .append(number("mpWin", "Win Limit (Rounds)", "0", "0", "999", "1"))
                .append("</div>")
                // The game's other round settings, as its Create Server offers them; its own defaults
                .append("<div class=\"more\"><a class=\"stat-link\" href=\"#\" id=\"mpMore\">[More Settings]</a> ")
                .append("<span class=\"muted\">Freeze Time, Buy Time, Starting Money, Footsteps, Death Camera</span></div>")
                .append("<div class=\"fields host-fields more-fields\" id=\"mpMoreFields\">")
                .append(number("mpFreeze", "Freeze Time (Seconds)", "6", "0", "60", "1"))
                .append(number("mpBuy", "Buy Time (Minutes)", "1.5", "0.25", "9", "0.25"))
                .append(number("mpMoney", "Starting Money", "800", "800", "16000", "100"))
                .append("<div class=\"field\"><label for=\"mpSteps\">Footsteps</label><select id=\"mpSteps\">")
                .append(option("1", "On", true)).append(option("0", "Off", false)).append("</select></div>")
                .append("<div class=\"field\"><label for=\"mpCam\">Death Camera</label><select id=\"mpCam\" title=\"Who a dead player may watch\">")
                .append(option("0", "Anyone", true)).append(option("1", "Own team", false)).append(option("2", "Own team, first person", false))
                .append("</select></div></div>")
                // Bots: the game's own, "No bots" by default, at most MAX_BOTS
                .append("<div class=\"group\" id=\"mpBots\"><div class=\"group-head\">Bots</div><div class=\"fields\">")
                .append("<div class=\"field\"><label for=\"mpBotFill\">Fill With Bots To</label><select id=\"mpBotFill\">")
                .append(option("0", "No bots", true));
        for (int n : new int[] {4, 6, 8, 10, 12, MAX_BOTS}) {
            sb.append(option(String.valueOf(n), n + " players", false));
        }
        sb.append("</select><div class=\"hint\" id=\"mpBotHint\">Bots take the empty places, and leave as people join. At most " + MAX_BOTS
                + " bots: each one costs the gateway's processor.</div></div>")
                .append("<div class=\"field\"><label for=\"mpBotSkill\">Bot Difficulty</label><select id=\"mpBotSkill\">")
                .append(option("0", "Easy", false)).append(option("1", "Normal", true)).append(option("2", "Hard", false)).append(option("3", "Expert", false))
                .append("</select><div class=\"hint\">The game's own bots, run by the match's server.</div></div></div></div>");
        if (d.admin) {
            sb.append("<label class=\"check\" style=\"margin:14px 0 0 0\" title=\"Admin only: the match keeps running with nobody in it until you end it\">")
                    .append("<input type=\"checkbox\" id=\"mpPersist\"> Keep Running When Empty (Admin)</label>");
        }
        sb.append("<div class=\"btn-row\"><button class=\"btn\" id=\"mpHost\"").append(off).append(">Host and Play</button>")
                .append("<button class=\"btn\" id=\"mpServer\"").append(off).append(">Start Server Only</button></div>")
                .append("<div class=\"error\" id=\"mpErr\"></div>")
                .append("<div class=\"muted\" style=\"margin-top:12px\">Host and Play starts the match and joins it; Start Server Only starts it for others ")
                .append("(share it with Link under Matches). The match's server runs on the gateway, each player's game in their browser. Limits of 0 mean none.</div></div>");
    }

    private static void joinCard(StringBuilder sb) {
        sb.append("<div class=\"card\"><div class=\"card-title\">Join a Match</div><div class=\"fields\">")
                .append("<div class=\"field\"><label for=\"joinId\">Match Link or ID</label><input type=\"text\" id=\"joinId\" autocomplete=\"off\" ")
                .append("spellcheck=\"false\" placeholder=\"Paste a link, or an ID such as a41c\"></div></div>")
                .append("<div class=\"btn-row\"><button class=\"btn\" id=\"joinGo\">Join</button></div>")
                .append("<div class=\"error\" id=\"joinErr\"></div>")
                .append("<div class=\"muted\" style=\"margin-top:12px\">A link someone shared opens this page and joins as soon as you've chosen your name. ")
                .append("Or join one of the matches below with one click.</div>")
                .append("<div class=\"muted\" style=\"margin-top:12px\">You pick your team and your class in the game, as always. ")
                .append("A first visit to a map downloads its data before you join; later visits start at once.</div></div></div>");
    }

    private static void matchesCard(StringBuilder sb, StartData d) {
        sb.append("<div class=\"card\"><div class=\"card-title\">Matches</div>");
        if (d.matches.isEmpty()) {
            sb.append("<div class=\"muted\">No matches running. Host one above.")
                    .append(d.running && !d.server.isEmpty() && !"ready".equals(d.server) ? " The game server: " + esc(d.server) + "." : "")
                    .append("</div>");
        } else {
            sb.append("<table><tr><th>Match</th><th>Map</th><th>Players</th><th>Score</th><th>Map Time</th><th></th></tr>");
            for (Match x : d.matches) {
                int count = Math.max(x.people + x.bots, x.t.size() + x.ct.size() + x.unassigned.size());
                String label = mapLabel(x.map) + " · " + count + " / " + x.maxPlayers + " players" + (x.host.isEmpty() ? "" : " · by " + x.host);
                sb.append("<tr data-match=\"").append(esc(x.id)).append("\" data-label=\"").append(esc(label)).append("\"><td>").append(esc(x.shortId))
                        .append(x.host.isEmpty() ? "" : "<br><span class=\"muted\">by " + esc(x.host) + "</span>").append("</td>")
                        .append("<td>").append(esc(x.map)).append("<br><span class=\"muted\">")
                        .append(friendly(x.map).isEmpty() ? "" : esc(friendly(x.map)) + " &middot; ").append(esc(scenario(x.map))).append("</span></td>")
                        .append("<td>").append(count).append(" / ").append(x.maxPlayers);
                if (!x.t.isEmpty() || !x.ct.isEmpty()) {
                    sb.append("<br>").append(team("T", "t", x.t, x.you)).append("<br>").append(team("CT", "ct", x.ct, x.you));
                }
                if (!x.unassigned.isEmpty()) {
                    sb.append("<br><span class=\"muted\">").append(names(x.unassigned, x.you)).append("</span>");
                }
                if (x.botsWaiting) {
                    sb.append("<br><span class=\"muted\">").append(BOTS_WAITING).append("</span>");
                }
                sb.append("</td><td>")
                        .append(x.scoreT >= 0 ? "<span class=\"t\">T " + x.scoreT + "</span> : <span class=\"ct\">" + x.scoreCT + " CT</span>" : "<span class=\"muted\">&ndash;</span>")
                        .append(x.round.isEmpty() ? "" : "<br><span class=\"muted\">" + esc(x.round) + "</span>")
                        .append("</td><td>").append(x.timeLimit > 0 ? Math.max(0, x.timeLimit - x.seconds / 60) + " min left" : "No limit")
                        .append("</td><td class=\"nowrap\"><button class=\"d-small-btn join mp-join\" data-match=\"").append(esc(x.id)).append("\"")
                        .append(x.people >= x.maxPlayers ? " disabled title=\"Full\"" : "").append(">Join</button> ")
                        .append("<button class=\"d-small-btn mp-link\" data-match=\"").append(esc(x.id)).append("\" title=\"Copy a link to this match\">Link</button>");
                if (x.canEnd) {
                    sb.append(" <button class=\"d-small-btn end mp-end\" data-match=\"").append(esc(x.id)).append("\">End</button>");
                }
                sb.append("</td></tr>");
            }
            sb.append("</table>");
        }
        sb.append("<div class=\"error\" id=\"mpListErr\"></div>")
                .append("<div class=\"muted\" style=\"margin-top:12px\">Join asks for your name first if you haven't given one. ")
                .append("Link copies the match's address to share. The match's host, or an admin, can end it.</div></div>");
    }

    /** "T 5: Rook, Juno, 3 bots" */
    private static String team(String label, String cls, List<String> members, String you) {
        List<String> people = new ArrayList<>();
        int bots = 0;
        for (String n : members) {
            if (n.endsWith(MatchLog.BOT)) {
                bots++;
            } else {
                people.add(n);
            }
        }
        String list = names(people, you) + (bots > 0 ? (people.isEmpty() ? "" : ", ") + "<span class=\"bot\">" + plural(bots, "bot") + "</span>" : "");
        return "<span class=\"" + cls + "\">" + label + " " + members.size() + "</span>" + (list.isEmpty() ? "" : "<span class=\"muted\">: " + list + "</span>");
    }

    private static String names(List<String> names, String you) {
        StringBuilder sb = new StringBuilder();
        for (String n : names) {
            sb.append(sb.length() == 0 ? "" : ", ").append(esc(n)).append(!you.isEmpty() && n.equals(you) ? " <span class=\"you\">(you)</span>" : "");
        }
        return sb.toString();
    }

    private static void gamesCard(StringBuilder sb, StartData d) {
        sb.append("<div class=\"card\"><div class=\"card-title\">Games</div><div class=\"sub-title first\">Match Servers</div>");
        if (d.matches.isEmpty()) {
            sb.append("<div class=\"muted\">None running.</div>");
        } else {
            sb.append("<table><tr><th>Match</th><th>Map</th><th>People</th><th>Bots</th><th title=\"The match's server, percent of one core\">CPU</th>")
                    .append("<th>Memory</th><th title=\"Hitches: more than 100 ms between two of the server's frames\">Stalls</th><th>Running For</th></tr>");
            for (Match x : d.matches) {
                sb.append("<tr><td>").append(esc(x.shortId)).append("</td><td>").append(esc(x.map)).append("</td><td>").append(x.people)
                        .append("</td><td>").append(x.bots).append("</td><td>").append(String.format(Locale.ROOT, "%.0f%%", x.cpu))
                        .append("</td><td>").append(x.memoryMB == 0 ? "" : x.memoryMB + " MB").append("</td><td>").append(x.stalls)
                        .append("</td><td>").append(minutes(x.seconds)).append("</td></tr>");
            }
            sb.append("</table>");
        }
        sb.append("<div class=\"sub-title\">Players</div>");
        if (d.players.isEmpty()) {
            sb.append("<div class=\"muted\">").append(d.morePlayers > 0
                    ? "Nobody has played in the last 10 minutes (" + d.morePlayers + " earlier in the last hour)."
                    : "Nobody has played since the gateway started.").append("</div>");
        } else {
            sb.append("<table><tr><th>Player</th><th>Match</th><th>Team</th><th>Status</th><th>Playing For</th><th title=\"The round trip to the gateway\">Ping</th>")
                    .append("<th title=\"Reported by the browser\">Frame Rate</th><th title=\"Game data this browser has\">Data</th>")
                    .append("<th title=\"Freezes of 250 ms or more in this page\">Stalls</th></tr>");
            for (PlayerRow r : d.players) {
                String team = r.team.equals("T") ? "<span class=\"t\">T</span>" : r.team.equals("CT") ? "<span class=\"ct\">CT</span>"
                        : r.team.isEmpty() ? "&ndash;" : esc(r.team);
                String status = r.status.startsWith("Loading") ? "<span class=\"warn\">" + esc(r.status) + "</span>" : esc(r.status);
                sb.append("<tr><td>").append(r.anonymous ? "<span class=\"muted\">Anonymous</span>" : esc(r.name))
                        .append(r.you ? " <span class=\"you\">(you)</span>" : "").append("</td><td>").append(dash(r.match))
                        .append("</td><td>").append(team).append("</td><td>").append(status).append("</td><td>").append(esc(r.playingFor))
                        .append("</td><td>").append(dash(r.ping)).append("</td><td>").append(dash(r.fps)).append("</td><td>").append(esc(r.data))
                        .append("</td><td>").append(r.stalls).append("</td></tr>");
            }
            sb.append("</table>");
            if (d.morePlayers > 0) {
                sb.append("<div class=\"muted\" style=\"margin-top:8px\">And ").append(d.morePlayers).append(" more earlier in the last hour.</div>");
            }
        }
        if (!d.gateway.isEmpty()) {
            sb.append("<div class=\"muted\" style=\"margin-top:12px\">Gateway: ").append(d.gateway).append("</div>");
        }
        sb.append("</div>");
    }

    private static String dash(String s) {
        return s.isEmpty() ? "&ndash;" : esc(s);
    }

    private static void dialogs(StringBuilder sb) {
        // The play password prompt (shown when a game starts and the password is needed)
        sb.append("<div class=\"dialog\" id=\"playDialog\"><div class=\"dialog-box small\">")
                .append("<div class=\"d-title\">Password Required</div>")
                .append("<div class=\"d-text\">Enter the play password to play.</div>")
                .append("<input type=\"password\" id=\"playPw\" autocomplete=\"off\" placeholder=\"Play password\">")
                .append("<div class=\"d-actions\" style=\"justify-content:center\"><button class=\"btn\" id=\"playOk\">Enter</button></div>")
                .append("<div class=\"d-msg\" id=\"playMsg\"></div>")
                .append("<button class=\"d-link block\" id=\"playCancel\">Cancel</button>")
                .append("<button class=\"d-link block\" id=\"playAdmin\">Gateway admin? Open Admin Settings</button>")
                .append("</div></div>")
                // A name for a match (static/start.js): asked of an anonymous player joining from a
                // shared link, or joining or hosting with Name in Matches empty
                .append("<div class=\"dialog\" id=\"nameDialog\"><div class=\"dialog-box small\">")
                .append("<div class=\"d-title\" id=\"nameTitle\">Join Match</div>")
                .append("<div class=\"d-match\" id=\"nameMatch\"></div>")
                .append("<div class=\"d-text\">Choose the name the other players will see.</div>")
                .append("<input type=\"text\" id=\"nameAsk\" maxlength=\"15\" autocomplete=\"off\" spellcheck=\"false\" placeholder=\"Your name\">")
                .append("<div class=\"d-msg\" id=\"nameMsg\"></div>")
                .append("<div class=\"d-actions\" style=\"justify-content:center\"><button class=\"btn\" id=\"nameOk\">Join</button></div>")
                .append("<button class=\"d-link block\" id=\"nameSignIn\">Sign in instead</button>")
                .append("<button class=\"d-link block\" id=\"nameCancel\">Cancel</button>")
                .append("</div></div>")
                // Sign In: a name and password; a pair not seen before asks before making a new player
                .append("<div class=\"dialog\" id=\"signDialog\"><div class=\"dialog-box\">")
                .append("<div id=\"signForm\"><div class=\"d-title\">Sign In</div>")
                .append("<div class=\"d-text\">Sign in to play under your name and keep your keys and game settings on the gateway, ")
                .append("for any browser you sign in from. A name and password you haven't used before make a new player.</div>")
                .append("<div class=\"d-field\"><label for=\"signName\">Name</label><input type=\"text\" id=\"signName\" maxlength=\"15\" ")
                .append("autocomplete=\"username\" spellcheck=\"false\" placeholder=\"Shown in matches\"></div>")
                .append("<div class=\"d-field\"><label for=\"signPw\">Password</label><input type=\"password\" id=\"signPw\" maxlength=\"128\" ")
                .append("autocomplete=\"current-password\">")
                .append("<div class=\"d-hint\">At least 6 characters. Use one just for this gateway: it can't be recovered ")
                .append("(a forgotten password means a new player, with the game's default settings).</div></div>")
                .append("<div class=\"d-msg\" id=\"signMsg\"></div>")
                .append("<div class=\"d-actions\"><button class=\"btn\" id=\"signOk\">Sign In</button>")
                .append("<button class=\"d-link\" id=\"signCancel\">Cancel</button></div></div>")
                .append("<div id=\"signNew\" style=\"display:none\"><div class=\"d-title\">New Player</div>")
                .append("<div class=\"d-text\">No player named <span class=\"d-who\" id=\"signNewName\"></span> has that password on this gateway yet.</div>")
                .append("<div class=\"d-text\">If you've played as <span id=\"signNewName2\"></span> before, go back and check the password: ")
                .append("a different password makes a different player, with the game's default settings.</div>")
                .append("<div class=\"d-msg\" id=\"signNewMsg\"></div>")
                .append("<div class=\"d-actions\"><button class=\"btn\" id=\"signCreate\">Create Player</button>")
                .append("<button class=\"d-link\" id=\"signBack\">Back</button></div></div>")
                .append("</div></div>")
                .append("<div class=\"dialog\" id=\"adminDialog\"><div class=\"dialog-box\" id=\"adminBox\"></div></div>");
    }

    private static String option(String value, String label, boolean selected) {
        return "<option value=\"" + esc(value) + "\"" + (selected ? " selected" : "") + ">" + esc(label) + "</option>";
    }

    private static String number(String id, String label, String value, String min, String max, String step) {
        return "<div class=\"field\"><label for=\"" + id + "\">" + esc(label) + "</label><input type=\"number\" id=\"" + id + "\" value=\"" + value
                + "\" min=\"" + min + "\" max=\"" + max + "\" step=\"" + step + "\"></div>";
    }

    // ---------------------------------------------------------------- Controls Help

    /**
     * Counter-Strike 1.6's default keys (cstrike/gfx/shell/kb_def.lst), named after the game's own
     * Keyboard options (kb_act.lst and resource/cstrike_english.txt), by group.
     */
    static final String[][][] CONTROLS = {
        {{"Movement"}, {"Move forward", "W", "Up"}, {"Move back", "S", "Down"}, {"Strafe left", "A"}, {"Strafe right", "D"},
            {"Turn left", "Left"}, {"Turn right", "Right"}, {"Jump", "Space"}, {"Duck", "Ctrl"}, {"Walk (hold)", "Shift"},
            {"Swim up", "'"}, {"Swim down", "/"}, {"Look up", "PgUp"}, {"Look down", "PgDn"}, {"Reset view", "End"},
            {"Strafe (hold)", "Alt"}, {"Keyboard look", "Ins"}, {"Mouse look", ";"}},
        {{"Combat"}, {"Fire", "Left mouse", "Enter"}, {"Weapon special function", "Right mouse", "\\"}, {"Reload", "R"},
            {"Primary weapon", "1"}, {"Pistol", "2"}, {"Knife", "3"}, {"Grenades", "4"}, {"C4 (bomb)", "5"},
            {"Next weapon", "Wheel down", "]"}, {"Previous weapon", "Wheel up", "["}, {"Last weapon used", "Q"},
            {"Drop current weapon", "G"}, {"Nightvision on/off", "N"}},
        {{"Buying and Menus"}, {"Buy menu", "B"}, {"Buy primary ammo", ","}, {"Buy secondary ammo", "."}, {"Buy equipment menu", "O"},
            {"Automatically buy equipment", "F1"}, {"Re-buy previous equipment", "F2"}, {"Select team", "M"},
            {"Menu items 1 to 9, 0", "1", "...", "9", "0"}, {"Scoreboard (hold)", "Tab"}, {"Recap mission briefing", "I"},
            {"Command menu", "H"}, {"Game menu", "Esc"}},
        {{"Communication"}, {"Standard radio messages", "Z"}, {"Group radio messages", "X"}, {"Report radio messages", "C"},
            {"Chat message", "Y"}, {"Team message", "U"}, {"Voice (hold)", "K"}},
        {{"Miscellaneous"}, {"Use (defuse, hostages, doors)", "E"}, {"Flashlight", "F"}, {"Spray logo", "T"}, {"Screenshot", "F5"},
            {"Console", "~", "`"}, {"Quit", "F10"}},
    };

    private static String controlsCard(String[][] group) {
        StringBuilder sb = new StringBuilder("<div class=\"card\"><div class=\"card-title\">").append(esc(group[0][0]))
                .append("</div><table><tr><th>Action</th><th>Keys</th></tr>");
        for (int i = 1; i < group.length; i++) {
            sb.append("<tr><td>").append(esc(group[i][0])).append("</td><td>");
            for (int k = 1; k < group[i].length; k++) {
                sb.append(group[i][k].equals("...") ? "&hellip;" : "<kbd>" + esc(group[i][k]) + "</kbd>");
            }
            sb.append("</td></tr>");
        }
        return sb.append("</table></div>").toString();
    }

    static String controls() {
        StringBuilder sb = new StringBuilder(head("Ignition Counter-Strike - Controls")).append(header());
        sb.append("<div class=\"stats-bar\"><span class=\"stat-links\"><a class=\"stat-link\" href=\"").append(CStrikeServlet.BASE)
                .append("/\">[Back]</a></span></div>");
        String browser = "<div class=\"card\"><div class=\"card-title\">In the Browser</div><div class=\"muted\">"
                + "Click the game to capture the mouse; <kbd>Esc</kbd> releases it and opens the game's menu.<br><br>"
                + "<kbd>Ctrl</kbd> is Duck, so crouching while you move can hit the browser's own shortcuts "
                + "(<kbd>Ctrl</kbd>+<kbd>W</kbd> closes the tab). [Fullscreen] in the bar keeps those keys in the game, where the browser allows it.<br><br>"
                + "[Leave] in the bar leaves the match, frees your place in it and goes back to the start page.<br><br>"
                + "Voice (<kbd>K</kbd>) is untested in the browser.</div></div>";
        // Three columns: Movement and In the Browser | Combat and Communication | Buying and Menus and Miscellaneous
        sb.append("<div class=\"controls\"><div class=\"col\">").append(controlsCard(CONTROLS[0])).append(browser).append("</div>")
                .append("<div class=\"col\">").append(controlsCard(CONTROLS[1])).append(controlsCard(CONTROLS[3])).append("</div>")
                .append("<div class=\"col\">").append(controlsCard(CONTROLS[2])).append(controlsCard(CONTROLS[4])).append("</div></div>")
                .append("<div class=\"muted controls-note\">Counter-Strike 1.6's own default keys. Change them in the game's Options menu (Controls)")
                .append("; signed in, the gateway keeps them for you.</div>");
        return sb.append(footer()).toString();
    }

    static File findFile(File dir, String name) {
        File[] kids = dir.listFiles();
        if (kids != null) {
            for (File k : kids) {
                if (k.isFile() && k.getName().equalsIgnoreCase(name)) {
                    return k;
                }
            }
        }
        return null;
    }

    /** cstrike/gfx/shell/kb_def.lst's keys ("KEY" "command" lines), key in lower case: the game's defaults. */
    static java.util.Map<String, String> kbDefaults(CStrikeModule m) throws java.io.IOException {
        java.util.Map<String, String> binds = new java.util.LinkedHashMap<>();
        File shell = m == null ? null : new File(new File(new File(m.dataDir, "cstrike"), "gfx"), "shell");
        File lst = shell == null ? null : findFile(shell, "kb_def.lst");
        if (lst != null) {
            java.util.regex.Pattern pair = java.util.regex.Pattern.compile("^\\s*\"([^\"]+)\"\\s+\"([^\"]*)\"");
            for (String line : java.nio.file.Files.readAllLines(lst.toPath(), java.nio.charset.StandardCharsets.ISO_8859_1)) {
                java.util.regex.Matcher mt = pair.matcher(line);
                if (mt.find()) {
                    binds.put(mt.group(1).toLowerCase(Locale.ROOT), mt.group(2));
                }
            }
        }
        return binds;
    }

    // ---------------------------------------------------------------- licenses

    /** The license texts served from the jar (licenses/), with what each covers. */
    static final String[][] LICENSES = {
        {"LICENSE", "Ignition Counter-Strike (GNU GPL v3 or later)"},
        {"LICENSE-EXCEPTION", "Ignition Counter-Strike: the additional permission for the Half-Life SDK's game libraries"},
        {"CREDITS.md", "Credits: every component and its license"},
        {"xash3d-fwgs.txt", "Xash3D FWGS engine (GNU GPL v3 or later; with headers and code from Valve's Half-Life SDK, under Valve's notice)"},
        {"emscripten.txt", "Emscripten runtime (MIT / University of Illinois)"},
        {"sdl2.txt", "SDL 2 (zlib)"},
        {"musl.txt", "musl C library (MIT)"},
        {"llvm-runtime.txt", "LLVM libc++, libc++abi, compiler-rt (Apache 2.0 with LLVM Exceptions)"},
        {"wasi-libc.txt", "wasi-libc, the match server's C library (MIT; parts BSD and CC0)"},
        {"chicory.txt", "Chicory WebAssembly runtime, for the match server (Apache 2.0)"},
        {"asm.txt", "ASM bytecode library, in Chicory's compiler (BSD 3-Clause)"},
        {"third-party.txt", "Libraries inside the engine: Opus, Ogg, Vorbis, opusfile, bzip2, mpg123, Mbed TLS, MultiEmulator, miniz, library_suffix, ipv6text, whereami"},
    };

    /** What each of the game code's license texts covers (its licenses/ folder). */
    private static final String[][] GAME_CODE_LICENSES = {
        {"cs16-client.txt", "Counter-Strike's client game code, cs16-client (GNU GPL v2 or later with an exception; its Half-Life SDK parts under Valve's Half Life 1 SDK License)"},
        {"regamedll.txt", "Counter-Strike's server game code and bots, ReGameDLL_CS (its LICENSE says MIT; most files GPL v2 or later with an exception for Valve's engine and games; some under Valve's notice)"},
        {"mainui.txt", "mainui_cpp menu (GNU GPL v3 or later; parts GPL v2 or later; built with the Half-Life SDK's interface.cpp)"},
        {"gpl-2.0.txt", "The GNU GPL, version 2"},
        {"third-party.txt", "Libraries built into the game code: MiniUTL, stb_truetype, LLVM's libc++ and compiler-rt"},
    };

    /** The installed game code's license texts, by name; empty when there are none. */
    static List<String> gameCodeLicenses(CStrikeModule m) {
        List<String> names = new ArrayList<>();
        if (m != null) {
            try (java.util.stream.Stream<java.nio.file.Path> s = java.nio.file.Files.list(m.gameCode.licenses())) {
                s.filter(java.nio.file.Files::isRegularFile).map(p -> p.getFileName().toString())
                        .filter(n -> n.matches("[a-z0-9][a-z0-9._-]*\\.txt")).sorted().forEach(names::add);
            } catch (java.io.IOException e) {
                // none installed
            }
        }
        return names;
    }

    static String licenses() {
        StringBuilder sb = new StringBuilder(head("Ignition Counter-Strike - Licenses")).append(header());
        sb.append("<div class=\"stats-bar\"><span class=\"stat-links\"><a class=\"stat-link\" href=\"").append(CStrikeServlet.BASE)
                .append("/\">[Back]</a></span></div><div class=\"card\"><div class=\"card-title\">Licenses</div><table>");
        // A text missing from the jar is a broken build (the gateway's LicensesTest fails it): shown
        // as missing, never left out
        for (String[] l : LICENSES) {
            boolean missing = Pages.class.getResource("/licenses/" + l[0]) == null;
            sb.append("<tr><td><a href=\"").append(CStrikeServlet.BASE).append("/licenses/").append(l[0]).append("\">")
                    .append(esc(l[0])).append("</a></td><td>").append(esc(l[1]))
                    .append(missing ? " <span class=\"warn\">(missing from this build of the module)</span>" : "")
                    .append("</td></tr>");
        }
        sb.append("</table>");
        List<String> gameCode = gameCodeLicenses(GatewayHook.getModule());
        if (!gameCode.isEmpty()) {
            sb.append("<div class=\"card-title\" style=\"margin-top:16px\">Game Code</div><table>");
            for (String name : gameCode) {
                String what = "The game code's license text";
                for (String[] l : GAME_CODE_LICENSES) {
                    if (l[0].equals(name)) {
                        what = l[1];
                    }
                }
                sb.append("<tr><td><a href=\"").append(CStrikeServlet.BASE).append("/licenses/gamecode/").append(name).append("\">")
                        .append(esc(name)).append("</a></td><td>").append(esc(what)).append("</td></tr>");
            }
            sb.append("</table>");
        }
        sb.append("<div class=\"muted\" style=\"margin-top:12px\">Counter-Strike's game code (cs16-client, ReGameDLL_CS and the menu) is not "
                + "part of the module: the gateway's admin builds it from this project's source and installs it in user-lib/cstrike/gamecode/, "
                + "with its license texts in its licenses/ folder"
                + (gameCode.isEmpty() ? ", listed here once it's installed" : ", listed above") + ". "
                + "Parts of the engine come from Valve's Half-Life SDK and carry Valve's notice, which allows only non-commercial use "
                + "(see xash3d-fwgs.txt); this project is for personal, non-commercial use only. "
                + "Counter-Strike's game data is not included either: each gateway uses its owner's copy."
                + " The pages' emblem is a crosshair drawn for this project, under its license; no Valve artwork is used on the pages.")
                .append(" ").append(NOT_AFFILIATED).append("</div></div>");
        return sb.append(footer()).toString();
    }

    // ---------------------------------------------------------------- helpers

    static String uptime(long s) {
        if (s < 60) {
            return s + "s";
        }
        if (s < 3600) {
            return (s / 60) + "m " + (s % 60) + "s";
        }
        return (s / 3600) + "h " + (s % 3600 / 60) + "m";
    }

    /** "38 min", "2 h 5 min" */
    static String minutes(long s) {
        long min = s / 60;
        return min < 60 ? min + " min" : (min / 60) + " h " + (min % 60) + " min";
    }

    static String mb(long bytes) {
        return bytes >= 10_000_000 ? Math.round(bytes / 1e6) + " MB" : String.format(Locale.ROOT, "%.1f MB", bytes / 1e6);
    }

    static String mbShort(long bytes) {
        return String.valueOf(Math.round(bytes / 1e6));
    }

    static String esc(String s) {
        if (s == null) {
            return "";
        }
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;");
    }
}
