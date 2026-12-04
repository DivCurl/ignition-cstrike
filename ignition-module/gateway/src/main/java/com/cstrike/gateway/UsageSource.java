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

import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The metrics history's readings from what the module knows (every 10 seconds, on the history's
 * thread): players are play pages in a match that reported in the last 15 seconds, or browsers
 * linked to a match's server, whichever is more; games are matches with at least one player in
 * them. A match with bots and never more than one player in it is bot practice. A game ends when
 * its server goes (its map and the minutes someone was in it are counted then); a session is one
 * play page in one match, from its first report to its last.
 */
final class UsageSource implements History.Source {

    private final CStrikeModule m;

    /** A match as seen so far */
    private static final class Game {
        final String map;
        final int bots;
        int maxPlayers;
        long playedMs, lastSeen, stalls;

        Game(String map, int bots) {
            this.map = map;
            this.bots = bots;
        }

        String mode() {
            return bots > 0 && maxPlayers <= 1 ? "practice" : "match";
        }
    }

    /** A play page in a match */
    private static final class Session {
        final String match;
        final long start;
        long last;

        Session(String match, long start) {
            this.match = match;
            this.start = start;
            this.last = start;
        }
    }

    private final Map<String, Game> games = new ConcurrentHashMap<>();
    private final Map<String, Session> sessions = new HashMap<>();
    /** Ended matches' modes, the last 500: a play page's connection ends a minute after its match */
    private final Map<String, String> endedModes = java.util.Collections.synchronizedMap(new java.util.LinkedHashMap<String, String>() {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, String> e) {
            return size() > 500;
        }
    });

    UsageSource(CStrikeModule m) {
        this.m = m;
    }

    /** "practice" or "match", for the connection log; "match" for one not seen. */
    String modeOf(String match) {
        Game g = match == null ? null : games.get(match);
        return g != null ? g.mode() : match == null ? "match" : endedModes.getOrDefault(match, "match");
    }

    @Override
    public History.Reading read(long now, History h) {
        History.Reading r = new History.Reading();
        int cores = Runtime.getRuntime().availableProcessors();
        int linked = 0;
        double servers = 0;
        Set<String> running = new HashSet<>();
        for (GameServer g : m.games().list()) {
            String id = g.id();
            running.add(id);
            Game x = games.computeIfAbsent(id, k -> new Game(g.options().map, g.options().bots));
            int people = g.players();
            linked += people;
            x.maxPlayers = Math.max(x.maxPlayers, people);
            if (people > 0 && x.lastSeen > 0) {
                x.playedMs += now - x.lastSeen;
            }
            x.lastSeen = now;
            long st = g.stalls();
            r.stalls += Math.max(0, st - x.stalls);
            x.stalls = st;
            servers += g.cpuPercent();
            if (people > 0) {
                r.modes.merge(x.bots > 0 && people <= 1 ? "practice" : "match", 1, Integer::sum);
            }
        }
        // matches gone since the last reading: ended (those nobody ever played in aren't games)
        for (Iterator<Map.Entry<String, Game>> it = games.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<String, Game> e = it.next();
            if (!running.contains(e.getKey())) {
                Game x = e.getValue();
                endedModes.put(e.getKey(), x.mode());
                if (x.maxPlayers > 0) {
                    h.gameEnded(x.map, Math.round(x.playedMs / 60000.0), x.mode());
                }
                it.remove();
            }
        }
        // play pages in a match
        int pages = 0;
        Set<String> seen = new HashSet<>();
        for (CStrikeModule.Player p : m.players.values()) {
            if (!p.playing(now) || p.match.isEmpty()) {
                continue;
            }
            pages++;
            seen.add(p.id);
            Session s = sessions.get(p.id);
            if (s != null && !s.match.equals(p.match)) {
                h.sessionEnded((s.last - s.start) / 60000.0);
                s = null;
            }
            if (s == null) {
                sessions.put(p.id, new Session(p.match, Math.min(now, Math.max(p.since, now - 15_000))));
            } else {
                s.last = now;
            }
        }
        for (Iterator<Map.Entry<String, Session>> it = sessions.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<String, Session> e = it.next();
            if (!seen.contains(e.getKey())) {
                Session s = e.getValue();
                h.sessionEnded((s.last - s.start) / 60000.0);
                it.remove();
            }
        }
        r.players = Math.max(pages, linked);
        r.servers = servers / cores;
        return r;
    }
}
