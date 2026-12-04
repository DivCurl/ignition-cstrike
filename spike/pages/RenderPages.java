// Copyright (C) 2026 Mike Dillmann (DivCurl)
// GNU General Public License v3 or later; see LICENSE.
//
// Renders the module's built pages (Pages.java) from sample data, to compare with the mockups
// (media/mockups/pages/) without a gateway: the start page anonymous and signed in, Controls Help
// and the licenses. The names and numbers are the mockups' sample data.
//
// Usage (see render.sh): java -cp ignition-module/gateway/target/classes;spike/pages/build \
//   com.cstrike.gateway.RenderPages OUT_DIR
package com.cstrike.gateway;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

public final class RenderPages {

    private RenderPages() {
    }

    private static Pages.Match match(String id, String host, String map, int max, int timeLimit, long seconds, double cpu, long mem,
                                     long stalls, boolean mine, List<String> t, List<String> ct, int scoreT, int scoreCT, String round) {
        Pages.Match x = new Pages.Match();
        x.id = id;
        x.host = host;
        x.map = map;
        x.maxPlayers = max;
        x.timeLimit = timeLimit;
        x.seconds = seconds;
        x.cpu = cpu;
        x.memoryMB = mem;
        x.stalls = stalls;
        x.mine = mine;
        x.canEnd = mine;
        x.t = new ArrayList<>(t);
        x.ct = new ArrayList<>(ct);
        x.bots = (int) (t.stream().filter(n -> n.endsWith(MatchLog.BOT)).count() + ct.stream().filter(n -> n.endsWith(MatchLog.BOT)).count());
        x.people = t.size() + ct.size() - x.bots;
        x.scoreT = scoreT;
        x.scoreCT = scoreCT;
        x.round = round;
        return x;
    }

    private static Pages.PlayerRow player(String name, String match, String team, String status, String playing, String ping,
                                          String fps, String data, int stalls, boolean you) {
        Pages.PlayerRow r = new Pages.PlayerRow();
        r.name = name;
        r.anonymous = name.isEmpty();
        r.match = match;
        r.team = team;
        r.status = status;
        r.playingFor = playing;
        r.ping = ping;
        r.fps = fps;
        r.data = data;
        r.stalls = stalls;
        r.you = you;
        return r;
    }

    static Pages.StartData sample(String signed) {
        Pages.StartData d = new Pages.StartData();
        d.running = true;
        d.ready = true;
        d.admin = false;
        d.signedName = signed;
        d.dataStatus = "<span class=\"ok\">Ready</span> (25 maps)";
        d.playing = 12;
        d.maxMatches = 4;
        d.uptimeSeconds = 3 * 3600 + 41 * 60;
        d.ignition = "8.3.1";
        d.module = "0.2.0";
        for (String[][] g : Pages.MAPS) {
            for (int i = 1; i < g.length; i++) {
                d.maps.add(g[i][0]);
            }
        }
        String bot = MatchLog.BOT;
        d.matches.add(match("a41c08e2f7d1", "Kestrel", "de_dust2", 12, 20, 6 * 60, 31, 214, 0, true,
                List.of("Rook", "Juno", "Ash" + bot, "Bear" + bot, "Cole" + bot),
                List.of("Kestrel", "Nomad", "Vex", "Dane" + bot, "Fox" + bot), 5, 3, "Round 9 · buying"));
        d.matches.get(0).you = "Kestrel";
        d.matches.add(match("7be0c4419a2b", "Atlas", "cs_office", 16, 20, 3 * 60, 14, 198, 1, false,
                List.of("Atlas", "Moth", "Sable"), List.of("Ghost", "Lark", "Pike"), 1, 1, "Round 3"));
        d.matches.add(match("c3d97e10b5a4", "Wren", "de_inferno", 12, 20, 0, 4, 176, 0, false,
                List.of("Wren"), List.of(), -1, -1, "Game commencing"));
        Pages.shortIds(d.matches);
        String you = signed != null ? signed : "Kestrel";
        d.players.add(player(you, "a41c", "CT", "Playing", "38m 0s", "4 ms", "120 fps", "88 / 412 MB", 0, true));
        d.players.add(player("Rook", "a41c", "T", "Playing", "36m 0s", "21 ms", "118 fps", "64 / 412 MB", 0, false));
        d.players.add(player("Juno", "a41c", "T", "Playing", "35m 0s", "33 ms", "59 fps", "64 / 412 MB", 2, false));
        d.players.add(player("Nomad", "a41c", "CT", "Playing", "30m 0s", "9 ms", "120 fps", "71 / 412 MB", 0, false));
        d.players.add(player("Atlas", "7be0", "T", "Playing", "12m 0s", "6 ms", "120 fps", "41 / 412 MB", 0, false));
        d.players.add(player("Lark", "7be0", "CT", "Loading 61%", "1m 0s", "", "", "12 / 412 MB", 0, false));
        d.players.add(player("", "", "", "Start page", "3m 0s", "", "", "0 / 412 MB", 0, false));
        d.morePlayers = 6;
        d.gateway = "32 Cores &middot; Load 1.8 &middot; Memory 1.4 / 3.2 GB &middot; Match servers 49% of one core &middot; Game data 412 MB";
        return d;
    }

    public static void main(String[] a) throws Exception {
        Path out = Path.of(a.length > 0 ? a[0] : "spike/pages/out");
        Files.createDirectories(out);
        Files.writeString(out.resolve("start.html"), Pages.start(sample(null)));
        Files.writeString(out.resolve("start-signed-in.html"), Pages.start(sample("Kestrel")));
        Pages.StartData empty = new Pages.StartData();
        empty.running = true;
        empty.ready = true;
        empty.dataStatus = "<span class=\"ok\">Ready</span> (25 maps)";
        empty.maxMatches = 4;
        empty.ignition = "8.3.1";
        empty.module = "0.2.0";
        empty.maps = sample(null).maps;
        empty.server = "ready";
        Files.writeString(out.resolve("start-empty.html"), Pages.start(empty));
        Files.writeString(out.resolve("controls.html"), Pages.controls());
        Files.writeString(out.resolve("licenses.html"), Pages.licenses());
        System.out.println("wrote 5 pages to " + out);
    }
}
