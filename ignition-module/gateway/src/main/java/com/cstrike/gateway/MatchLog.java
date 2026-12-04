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

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What the start page shows of a running match, read from its server's log as the engine echoes
 * it to the console (GameServer passes every console line, as "[match ID] line"; the match runs
 * with {@code log on} and {@code mp_logecho 1}): who is on which team, the bots, the score and the
 * round. For the page only: nothing here decides anything, and a line it doesn't know is ignored.
 * A chat line starts with the player's quoted name, so it can't pass for the server's own
 * ("World triggered", "Team ... scored") lines, which are matched from the start.
 */
final class MatchLog {

    private MatchLog() {
    }

    /** Marks a bot's name in a team list. */
    static final String BOT = " BOT";
    /** Players kept per match (a server has 32 slots; names change) */
    private static final int MAX_NAMES = 64;

    private static final Pattern LINE = Pattern.compile("^\\[match ([0-9a-f]{1,32})\\] (?:\\[[0-9:.]+\\] )?(?:L )?\\d\\d/\\d\\d/\\d{4} - \\d\\d:\\d\\d:\\d\\d: (.*)$");
    private static final Pattern PLAYER = Pattern.compile("^\"(.{0,64})<-?\\d+><([^>]{0,64})><([^>]{0,32})>\" (.*)$");
    private static final Pattern JOINED = Pattern.compile("^joined team \"(\\w+)\"");
    private static final Pattern RENAMED = Pattern.compile("^changed name to \"(.{1,64})\"$");
    private static final Pattern TRIGGERED = Pattern.compile("^Team \"\\w+\" triggered \"\\w+\" \\(CT \"(\\d+)\"\\) \\(T \"(\\d+)\"\\)");
    private static final Pattern SCORED = Pattern.compile("^Team \"(CT|TERRORIST)\" scored \"(\\d+)\"");
    private static final Pattern WORLD = Pattern.compile("^World triggered \"(\\w+)\"");

    /** One match's state. */
    static final class State {
        /** name -> "T", "CT", "SPECTATOR" or "" (connected, no team yet) */
        private final Map<String, String> teams = new LinkedHashMap<>();
        private final Map<String, Boolean> bots = new LinkedHashMap<>();
        private int scoreT = -1, scoreCT = -1, rounds;
        /** "", "commencing", "freeze", "live" */
        private String phase = "";
        /** When the phase last changed (a round's start: freeze to live) */
        private long phaseSince = System.currentTimeMillis();

        /** The round's phase and how long it has been on: "phase", seconds. */
        synchronized Object[] phase() {
            return new Object[] {phase, (System.currentTimeMillis() - phaseSince) / 1000};
        }

        synchronized void teams(List<String> t, List<String> ct, List<String> none) {
            for (Map.Entry<String, String> e : teams.entrySet()) {
                String n = e.getKey() + (Boolean.TRUE.equals(bots.get(e.getKey())) ? BOT : "");
                (e.getValue().equals("T") ? t : e.getValue().equals("CT") ? ct : none).add(n);
            }
        }

        synchronized int bots() {
            int n = 0;
            for (Map.Entry<String, Boolean> e : bots.entrySet()) {
                n += e.getValue() && teams.containsKey(e.getKey()) ? 1 : 0;
            }
            return n;
        }

        synchronized int scoreT() {
            return scoreT;
        }

        synchronized int scoreCT() {
            return scoreCT;
        }

        synchronized String teamOf(String name) {
            String t = teams.get(name);
            return t == null || t.equals("SPECTATOR") ? (t == null ? "" : "Spectator") : t;
        }

        /** "Round 9", "Round 9 · buying", "Game commencing", or "" */
        synchronized String round() {
            switch (phase) {
                case "commencing":
                    return "Game commencing";
                case "freeze":
                    return "Round " + (rounds + 1) + " \u00b7 buying";
                case "live":
                    return "Round " + rounds;
                default:
                    return "";
            }
        }

        private void player(String name, String authId, String team, String rest) {
            boolean bot = authId.equals("BOT") || authId.equals("ID_BOT");   // this engine logs bots as ID_BOT
            if (rest.startsWith("disconnected")) {
                teams.remove(name);
                bots.remove(name);
                return;
            }
            Matcher j = JOINED.matcher(rest);
            Matcher r = RENAMED.matcher(rest);
            if (j.find()) {
                put(name, team(j.group(1)), bot);
            } else if (r.find()) {
                String was = teams.remove(name);
                bots.remove(name);
                put(r.group(1), was == null ? team(team) : was, bot);
            } else if (rest.startsWith("entered the game") || rest.startsWith("connected")) {
                put(name, teams.getOrDefault(name, team(team)), bot);
            }
        }

        private void put(String name, String team, boolean bot) {
            if (teams.size() >= MAX_NAMES && !teams.containsKey(name)) {
                return;
            }
            teams.put(name, team);
            bots.put(name, bot);
        }

        private static String team(String t) {
            return t.equals("TERRORIST") ? "T" : t.equals("CT") ? "CT" : t.equals("SPECTATOR") ? "SPECTATOR" : "";
        }

        synchronized void line(String text) {
            String before = phase;
            parse(text);
            if (!phase.equals(before)) {
                phaseSince = System.currentTimeMillis();
            }
        }

        private void parse(String text) {
            Matcher p = PLAYER.matcher(text);
            if (p.matches()) {
                player(p.group(1), p.group(2), p.group(3), p.group(4));
                return;
            }
            Matcher m = TRIGGERED.matcher(text);
            if (m.find()) {
                scoreCT = Integer.parseInt(m.group(1));
                scoreT = Integer.parseInt(m.group(2));
                phase = "freeze";   // the next round's freeze time follows
                return;
            }
            m = SCORED.matcher(text);
            if (m.find()) {
                int s = Integer.parseInt(m.group(2));
                if (m.group(1).equals("CT")) {
                    scoreCT = s;
                } else {
                    scoreT = s;
                }
                return;
            }
            m = WORLD.matcher(text);
            if (m.find()) {
                String w = m.group(1);
                if (w.equals("Game_Commencing") || w.startsWith("Restart_Round")) {
                    scoreT = scoreCT = 0;
                    rounds = 0;
                    phase = w.equals("Game_Commencing") ? "commencing" : "freeze";
                } else if (w.equals("Round_Start")) {
                    rounds++;
                    phase = "live";
                    if (scoreT < 0) {
                        scoreT = scoreCT = 0;
                    }
                } else if (w.equals("Round_End")) {
                    phase = "freeze";
                }
            }
        }
    }

    private static final Map<String, State> MATCHES = new ConcurrentHashMap<>();

    /** A console line from a match (CStrikeModule's game log). */
    static void accept(String line) {
        if (line == null || !line.startsWith("[match ")) {
            return;
        }
        Matcher m = LINE.matcher(line.replaceAll("\u001b\\[[0-9;]*m", "").replaceAll("[\r\n]+$", ""));
        if (!m.matches()) {
            return;
        }
        String id = m.group(1);
        if (MATCHES.size() > 200 && !MATCHES.containsKey(id)) {
            MATCHES.clear();   // matches come and go: their states needn't outlive them
        }
        MATCHES.computeIfAbsent(id, k -> new State()).line(m.group(2));
    }

    /** The match's state, or null when its log hasn't said anything yet. */
    static State of(String id) {
        return MATCHES.get(id);
    }

    /** Forgets the matches not in this list (ended ones). */
    static void keepOnly(List<String> running) {
        MATCHES.keySet().retainAll(new ArrayList<>(running));
    }
}
