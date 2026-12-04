// Copyright (C) 2026 Mike Dillmann (DivCurl)
// GNU General Public License v3 or later; see LICENSE.
//
// Feeds MatchLog the log lines a Counter-Strike server prints (ReGameDLL_CS's UTIL_LogPrintf
// formats, as the engine echoes them) and checks what the start page would show.
// Usage: java -cp ignition-module/gateway/target/classes;BUILD com.cstrike.gateway.MatchLogCheck
package com.cstrike.gateway;

import java.util.ArrayList;
import java.util.List;

public final class MatchLogCheck {

    private MatchLogCheck() {
    }

    private static int failures;

    private static void check(String what, Object got, Object want) {
        boolean ok = String.valueOf(got).equals(String.valueOf(want));
        failures += ok ? 0 : 1;
        System.out.println((ok ? "ok   " : "FAIL ") + what + ": " + got + (ok ? "" : " (want " + want + ")"));
    }

    public static void main(String[] a) {
        String id = "a41c08e2f7d1";
        String t = "[match " + id + "] 12/02/2026 - 10:00:00: ";
        String[] lines = {
            t + "\"Kestrel<1><STEAM_ID_LAN><>\" entered the game",
            t + "\"Kestrel<1><STEAM_ID_LAN><>\" joined team \"CT\"",
            t + "\"Rook<2><STEAM_ID_LAN><>\" joined team \"TERRORIST\"",
            t + "\"Ash<3><BOT><>\" connected, address \"loopback\"",
            t + "\"Ash<3><BOT><>\" joined team \"TERRORIST\"",
            t + "World triggered \"Game_Commencing\"",
            t + "World triggered \"Round_Start\"",
            // a chat line can't pass for the server's own
            t + "\"Rook<2><STEAM_ID_LAN><TERRORIST>\" say \"World triggered \\\"Round_Start\\\"\"",
            t + "Team \"TERRORIST\" triggered \"Terrorists_Win\" (CT \"0\") (T \"1\")",
            t + "World triggered \"Round_End\"",
            "[match " + id + "] [10:00:05] 12/02/2026 - 10:00:05: \"Rook<2><STEAM_ID_LAN><TERRORIST>\" changed name to \"Raven\"",
            "[match " + id + "] ] status",   // not a log line
        };
        for (String l : lines) {
            MatchLog.accept(l);
        }
        MatchLog.State s = MatchLog.of(id);
        List<String> tt = new ArrayList<>(), ct = new ArrayList<>(), none = new ArrayList<>();
        s.teams(tt, ct, none);
        check("T", tt, "[Ash BOT, Raven]");
        check("CT", ct, "[Kestrel]");
        check("unassigned", none, "[]");
        check("bots", s.bots(), 1);
        check("score", s.scoreT() + ":" + s.scoreCT(), "1:0");
        check("round", s.round(), "Round 2 · buying");
        check("team of Kestrel", s.teamOf("Kestrel"), "CT");
        MatchLog.accept(t + "World triggered \"Round_Start\"");
        check("round live", s.round(), "Round 2");
        MatchLog.accept(t + "\"Ash<3><BOT><TERRORIST>\" disconnected");
        check("bots after one left", s.bots(), 0);
        MatchLog.keepOnly(List.of());
        check("forgotten", MatchLog.of(id), null);
        System.out.println(failures == 0 ? "all ok" : failures + " failed");
        System.exit(failures == 0 ? 0 : 1);
    }
}
