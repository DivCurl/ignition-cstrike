// Copyright (C) 2026 Mike Dillmann (DivCurl)
// GNU General Public License v3 or later; see LICENSE.
//
// Offline check of MatchEvents and Stats: a match's log lines in the formats ReGameDLL and the
// engine print (with patches 24 and 25), two signed-in players, an anonymous one and bots, then
// each player's stats file compared with what the lines should count. Covers what a scripted
// match can't arrange: a signed-in player killing another, a team kill, a line from a userid that
// never connected. Run by check-match-events.sh (compiled into the gateway's package).
package com.cstrike.gateway;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

public class MatchEventsCheck {
    static int failures;

    public static void main(String[] a) throws Exception {
        Path root = Files.createTempDirectory("cs-stats-check");
        String alice = "a".repeat(32), bob = "b".repeat(32);
        for (String f : new String[] {alice, bob}) {
            Files.createDirectories(root.resolve(f));
            Files.writeString(root.resolve(f).resolve(Players.INFO), "name=" + (f.equals(alice) ? "Alice" : "Bob") + "\n");
        }
        Stats stats = new Stats(root, () -> { });
        MatchEvents ev = new MatchEvents(stats, List::of);   // no running matches: the first tick ends this one
        String id = "abc123";
        ev.linked(id, "10.0.1.2:27005", alice, "Alice");
        ev.linked(id, "10.0.1.3:27005", bob, "Bob");
        ev.linked(id, "10.0.1.4:27005", null, "");
        String[] lines = {
            "\"Alice<2><1><>\" connected, address \"10.0.1.2:27005\"",
            "\"Bob<3><2><>\" connected, address \"10.0.1.3:27005\"",
            "\"Anon<4><3><>\" connected, address \"10.0.1.4:27005\"",
            "\"Alice<2><ID_LAN><>\" entered the game",
            "\"Bob<3><ID_LAN><>\" entered the game",
            "\"Anon<4><ID_LAN><>\" entered the game",
            "\"Gus<5><ID_BOT><>\" entered the game",
            "\"Ken<6><BOT><>\" entered the game",
            "\"Alice<2><ID_LAN><>\" joined team \"CT\"",
            "\"Bob<3><ID_LAN><>\" joined team \"TERRORIST\"",
            "\"Anon<4><ID_LAN><>\" joined team \"TERRORIST\"",
            "\"Gus<5><ID_BOT><>\" joined team \"TERRORIST\"",
            "\"Ken<6><BOT><>\" joined team \"CT\"",
            "World triggered \"Round_Start\"",
            "\"Alice<2><ID_LAN><CT>\" killed \"Bob<3><ID_LAN><TERRORIST>\" with \"ak47\" (headshot)",
            "\"Alice<2><ID_LAN><CT>\" killed \"Anon<4><ID_LAN><TERRORIST>\" with \"ak47\"",
            "\"Bob<3><ID_LAN><TERRORIST>\" killed \"Alice<2><ID_LAN><CT>\" with \"glock18\"",
            "\"Gus<5><ID_BOT><TERRORIST>\" killed \"Alice<2><ID_LAN><CT>\" with \"m4a1\" (headshot)",
            "\"Alice<2><ID_LAN><CT>\" killed \"Gus<5><ID_BOT><TERRORIST>\" with \"deagle\" (headshot)",
            "\"Alice<2><ID_LAN><CT>\" killed \"Ken<6><BOT><CT>\" with \"deagle\"",
            "\"Bob<3><ID_LAN><TERRORIST>\" committed suicide with \"grenade\"",
            // a userid that never connected from a linked address counts for nobody
            "\"Mallory<9><ID_LAN><CT>\" killed \"Anon<4><ID_LAN><TERRORIST>\" with \"ak47\"",
            "\"Bob<3><ID_LAN><TERRORIST>\" triggered \"Planted_The_Bomb\"",
            "\"Alice<2><ID_LAN><CT>\" triggered \"Defused_The_Bomb\"",
            "Team \"CT\" triggered \"Bomb_Defused\" (CT \"1\") (T \"0\")",
            // chat that tries to look like a kill (a real one can't: names lose their quotes, patch 24)
            "\"Bob<3><ID_LAN><TERRORIST>\" say \"x\" killed \"Alice<2><ID_LAN><CT>\" with \"knife\"",
            "\"Bob<3><ID_LAN><TERRORIST>\" disconnected",
        };
        for (String l : lines) {
            MatchEvents.accept("[match " + id + "] 12/02/2026 - 10:00:00: " + l);
        }
        // a line without the log's timestamp is ignored
        MatchEvents.accept("[match " + id + "] \"Alice<2><ID_LAN><CT>\" killed \"Bob<3><ID_LAN><TERRORIST>\" with \"ak47\"");
        Thread.sleep(2500);   // the tick ends the match: everyone's counts written
        ev.close();
        stats.close();

        expect("Alice", stats.read(alice).totals, Map.of("kills", 2L, "headshots", 1L, "deaths", 1L, "botDeaths", 1L, "botKills", 1L,
                "teamKills", 1L, "roundsWon", 1L, "roundsLost", 0L, "bombsDefused", 1L, "matches", 1L));
        expect("Bob", stats.read(bob).totals, Map.of("kills", 1L, "deaths", 1L, "headshots", 0L, "suicides", 1L, "roundsLost", 1L,
                "bombsPlanted", 1L, "matches", 1L, "botKills", 0L));
        System.out.println(Files.readString(root.resolve(alice).resolve(Stats.FILE)));
        System.out.println(failures == 0 ? "ALL OK" : failures + " FAILED");
        System.exit(failures == 0 ? 0 : 1);
    }

    static void expect(String who, Stats.Counts c, Map<String, Long> want) {
        for (Map.Entry<String, Long> e : want.entrySet()) {
            long got = c.get(Stats.Counts.index(e.getKey()));
            boolean ok = got == e.getValue();
            failures += ok ? 0 : 1;
            System.out.println((ok ? "ok   " : "FAIL ") + who + " " + e.getKey() + " = " + got + (ok ? "" : " (want " + e.getValue() + ")"));
        }
    }
}
