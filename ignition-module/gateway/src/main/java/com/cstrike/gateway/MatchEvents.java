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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A match's events, read from its server's log (the standard lines every Counter-Strike stats tool
 * reads, echoed to the console GameServer passes on), for signed-in players' {@link Stats} and the
 * {@link GameTags}.
 * <p>
 * <b>Who is who.</b> Never the in-game name, which players change and the engine makes unique. Each
 * browser has its own address in the match (GameServer gives it), and the WebSocket's ticket says
 * which signed-in player (if any) opened it: {@link #linked}. The engine's "connected, address"
 * line ties that address to the player's userid, and every later line names the player by userid.
 * A userid not seen connecting from a linked address is nobody's; bots (authid BOT) are never
 * anyone. The engine replaces quotes, angle brackets and control characters in names (patch 24),
 * and a client's command ends at its first line break, so a name or a chat message can't make a
 * line of its own; lines are acted on only when they carry the log's timestamp, and player blocks
 * are matched without quotes or brackets inside them.
 */
final class MatchEvents {

    private static final Logger logger = LoggerFactory.getLogger("CStrike.MatchEvents");

    private static final Pattern LINE = Pattern.compile("^\\[match ([0-9a-f]{1,32})\\] (?:\\[[0-9:.]+\\] )?(?:L )?\\d\\d/\\d\\d/\\d{4} - \\d\\d:\\d\\d:\\d\\d: (.*)$");
    /** A player block: "NAME<userid><authid><team>" */
    private static final String P = "\"([^\"<>]{0,64})<(-?\\d{1,6})><([^\"<>]{0,64})><([^\"<>]{0,32})>\"";
    private static final Pattern KILL = Pattern.compile("^" + P + " killed " + P + " with \"([^\"]{0,32})\"( \\(headshot\\))?$");
    private static final Pattern SUICIDE = Pattern.compile("^" + P + " committed suicide with \"([^\"]{0,32})\"");
    private static final Pattern PLAYER = Pattern.compile("^" + P + " (.*)$");
    private static final Pattern CONNECTED = Pattern.compile("^connected, address \"(\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}:\\d{1,5})\"$");
    private static final Pattern TRIGGERED = Pattern.compile("^triggered \"(\\w{1,40})\"");
    private static final Pattern JOINED = Pattern.compile("^joined team \"(\\w{1,20})\"");
    private static final Pattern TEAM_WON = Pattern.compile("^Team \"(CT|TERRORIST)\" triggered \"(\\w{1,40})\" \\(CT \"(\\d+)\"\\) \\(T \"(\\d+)\"\\)");
    private static final Pattern WORLD = Pattern.compile("^World triggered \"(\\w{1,40})\"");
    private static final Pattern MAP = Pattern.compile("^Started map \"([A-Za-z0-9_.-]{1,64})\"");

    /** A connected player (a browser or a bot). */
    private static final class Slot {
        final Match match;
        final int userid;
        final boolean bot;
        /** The signed-in player's folder, or null (anonymous, or a bot) */
        final String folder;
        /** The sign-in name, for event texts when the admin allows names */
        final String signName;
        String team = "";
        Stats.Session session;
        long since;

        Slot(Match match, int userid, boolean bot, String folder, String signName) {
            this.match = match;
            this.userid = userid;
            this.bot = bot;
            this.folder = folder;
            this.signName = signName;
        }
    }

    /** A signed-in (or anonymous: folder null) browser's address in a match. */
    private static final class Linked {
        final String folder, name;

        Linked(String folder, String name) {
            this.folder = folder;
            this.name = name;
        }
    }

    /** One match's state (its own lock: lines come on its thread, links on the web server's). */
    private static final class Match {
        final String id;
        String map = "";
        final Map<String, Linked> links = new HashMap<>();
        final Map<Integer, Slot> slots = new HashMap<>();
        /** Sessions by player folder: a player who comes back to the match goes on with theirs */
        final Map<String, Stats.Session> sessions = new HashMap<>();

        Match(String id) {
            this.id = id;
        }
    }

    private final Map<String, Match> matches = new ConcurrentHashMap<>();
    private final Stats stats;
    private final Supplier<List<GameServer>> running;
    private volatile GameTags tags;
    private final ScheduledExecutorService tick = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "CStrike-events");
        t.setDaemon(true);
        return t;
    });

    /** The module's, for the static log hook. */
    private static volatile MatchEvents current;

    MatchEvents(Stats stats, Supplier<List<GameServer>> running) {
        this.stats = stats;
        this.running = running;
        tick.scheduleWithFixedDelay(this::tick, 1, 1, TimeUnit.SECONDS);
        current = this;
    }

    void tags(GameTags t) {
        tags = t;
    }

    GameTags tags() {
        return tags;
    }

    void close() {
        tick.shutdownNow();
        for (Match m : matches.values()) {
            synchronized (m) {
                end(m);
            }
        }
        matches.clear();
        if (current == this) {
            current = null;
        }
    }

    /** A console line from a match (CStrikeModule's game log). */
    static void accept(String line) {
        MatchEvents me = current;
        if (me != null && line != null && line.startsWith("[match ")) {
            try {
                me.line(line);
            } catch (RuntimeException e) {
                logger.debug("Counter-Strike: a log line not understood: {}", e.toString());
            }
        }
    }

    /**
     * A browser joined a match at this address (the WebSocket's ticket): folder, the signed-in
     * player's, or null for an anonymous one; name, the sign-in name.
     */
    void linked(String matchId, String address, String folder, String name) {
        Match m = matches.computeIfAbsent(matchId, Match::new);
        synchronized (m) {
            m.links.put(address, new Linked(folder, name));
        }
    }

    // ---------------------------------------------------------------- lines

    private void line(String raw) {
        Matcher lm = LINE.matcher(raw.replaceAll("\u001b\\[[0-9;]*m", "").replaceAll("[\r\n]+$", ""));
        if (!lm.matches()) {
            return;
        }
        String id = lm.group(1);
        String text = lm.group(2);
        Match m = matches.get(id);
        if (m == null) {
            if (matches.size() > 200) {
                return;   // the tick forgets ended matches; a flood of ids isn't kept
            }
            m = matches.computeIfAbsent(id, Match::new);
        }
        synchronized (m) {
            line(m, text);
        }
    }

    private void line(Match m, String text) {
        Matcher x = KILL.matcher(text);
        if (x.matches()) {
            kill(m, slot(m, x.group(2)), slot(m, x.group(6)), isBot(x.group(3)), isBot(x.group(7)),
                    x.group(4), x.group(8), x.group(9), x.group(10) != null);
            return;
        }
        x = SUICIDE.matcher(text);
        if (x.find()) {
            Slot s = slot(m, x.group(2));
            bump(s, Stats.Counts.SUICIDES);
            post(new GameTags.Event(m.id, "suicide", who(s, isBot(x.group(3))) + team(x.group(4)) + " died (" + x.group(5) + ")"));
            return;
        }
        x = TEAM_WON.matcher(text);
        if (x.find()) {
            roundWon(m, x.group(1).equals("CT") ? "CT" : "T", x.group(2), Integer.parseInt(x.group(3)), Integer.parseInt(x.group(4)));
            return;
        }
        x = WORLD.matcher(text);
        if (x.find()) {
            String w = x.group(1);
            if (w.equals("Round_Start")) {
                post(new GameTags.Event(m.id, "round_start", "Round started"));
            } else if (w.equals("Game_Commencing")) {
                post(new GameTags.Event(m.id, "game_commencing", "Game commencing"));
            } else if (w.equals("Round_Draw")) {
                GameTags.Event e = new GameTags.Event(m.id, "round_end", "Round draw");
                e.reason = "Round_Draw";
                post(e);
            }
            return;
        }
        x = MAP.matcher(text);
        if (x.find()) {
            m.map = x.group(1);
            for (Stats.Session s : m.sessions.values()) {
                s.map = m.map;
            }
            return;
        }
        x = PLAYER.matcher(text);
        if (x.matches()) {
            player(m, x.group(1), x.group(2), x.group(3), x.group(4), x.group(5));
        }
    }

    private void player(Match m, String name, String uid, String auth, String team, String rest) {
        Matcher c = CONNECTED.matcher(rest);
        if (c.matches()) {
            // "NAME<userid><slot><>" connected, address "IP:PORT": the third field is the slot, not an authid
            int userid = Integer.parseInt(uid);
            Linked l = m.links.get(c.group(1));
            Slot s = new Slot(m, userid, false, l == null ? null : l.folder, l == null ? "" : l.name);
            m.slots.put(userid, s);
            return;
        }
        boolean bot = isBot(auth);
        Slot s = slot(m, uid);
        if (s == null && bot) {   // bots don't connect from an address: known from their first line
            s = new Slot(m, Integer.parseInt(uid), true, null, "");
            m.slots.put(s.userid, s);
        }
        if (s == null) {
            return;
        }
        if (rest.startsWith("entered the game")) {
            if (s.since == 0) {   // again at each map: the time goes on
                s.since = System.currentTimeMillis();
            }
            return;
        }
        if (rest.startsWith("disconnected")) {
            leave(m, s);
            m.slots.remove(s.userid);
            return;
        }
        Matcher j = JOINED.matcher(rest);
        if (j.find()) {
            s.team = j.group(1).equals("TERRORIST") ? "T" : j.group(1).equals("CT") ? "CT" : "";
            if (!s.bot && s.folder != null && (s.team.equals("CT") || s.team.equals("T"))) {
                Stats.Session st = session(m, s);
                synchronized (st) {
                    if (st.total.get(Stats.Counts.MATCHES) == 0) {
                        st.total.add(Stats.Counts.MATCHES, 1);
                    }
                }
            }
            return;
        }
        Matcher t = TRIGGERED.matcher(rest);
        if (t.find()) {
            switch (t.group(1)) {
                case "Planted_The_Bomb":
                    bump(s, Stats.Counts.PLANTED);
                    post(new GameTags.Event(m.id, "bomb_planted", "Bomb planted by " + who(s, bot) + " on " + mapOf(m)));
                    break;
                case "Defused_The_Bomb":
                    bump(s, Stats.Counts.DEFUSED);
                    post(new GameTags.Event(m.id, "bomb_defused", "Bomb defused by " + who(s, bot) + " on " + mapOf(m)));
                    break;
                case "Rescued_A_Hostage":
                    bump(s, Stats.Counts.RESCUED);
                    post(new GameTags.Event(m.id, "hostage_rescued", "Hostage rescued by " + who(s, bot) + " on " + mapOf(m)));
                    break;
                default:
                    break;
            }
        }
    }

    private void kill(Match m, Slot k, Slot v, boolean kBot, boolean vBot, String kTeam, String vTeam, String weapon, boolean headshot) {
        boolean teamKill = !kTeam.isEmpty() && kTeam.equals(vTeam);
        // What counts for whom: kills and deaths against people; bots apart; a team kill is no kill
        if (k != null && !k.bot) {
            if (teamKill) {
                bump(k, Stats.Counts.TEAM_KILLS);
            } else if (vBot) {
                bump(k, Stats.Counts.BOT_KILLS);
            } else {
                bump(k, Stats.Counts.KILLS);
                if (headshot) {
                    bump(k, Stats.Counts.HEADSHOTS);
                }
            }
        }
        if (v != null && !v.bot && !teamKill) {
            bump(v, kBot ? Stats.Counts.BOT_DEATHS : Stats.Counts.DEATHS);
        }
        GameTags.Event e = new GameTags.Event(m.id, teamKill ? "teamkill" : "kill",
                who(k, kBot) + team(kTeam) + " killed " + who(v, vBot) + team(vTeam) + " with " + weapon + (headshot ? " (headshot)" : ""));
        e.headshot = headshot;
        post(e);
    }

    private void roundWon(Match m, String winner, String reason, int ct, int t) {
        for (Slot s : m.slots.values()) {
            if (s.bot || s.folder == null || !(s.team.equals("CT") || s.team.equals("T"))) {
                continue;
            }
            bump(s, s.team.equals(winner) ? Stats.Counts.ROUNDS_WON : Stats.Counts.ROUNDS_LOST);
            save(s);   // at each round's end: a match that fails loses a round at most
        }
        GameTags.Event e = new GameTags.Event(m.id, "round_end", "Round won by " + winner + " (" + reason + "), CT " + ct + " : T " + t);
        e.team = winner;
        e.reason = reason;
        e.ct = ct;
        e.t = t;
        post(e);
        if (reason.equals("Target_Bombed")) {
            post(new GameTags.Event(m.id, "bomb_exploded", "Bomb exploded on " + mapOf(m)));
        }
    }

    // ---------------------------------------------------------------- players

    /** A bot's authid: "BOT" from the game code, "ID_BOT" from this engine's lines (sv_lan) */
    private static boolean isBot(String auth) {
        return auth.equals("BOT") || auth.equals("ID_BOT");
    }

    private static Slot slot(Match m, String uid) {
        try {
            return m.slots.get(Integer.parseInt(uid));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private Stats.Session session(Match m, Slot s) {
        if (s.session == null) {
            s.session = m.sessions.computeIfAbsent(s.folder, f -> new Stats.Session(f, m.id, m.map));
        }
        return s.session;
    }

    /** One more of something for a signed-in player (anyone else counts for nothing here). */
    private void bump(Slot s, int what) {
        if (s == null || s.bot || s.folder == null) {
            return;
        }
        Stats.Session st = session(s.match, s);
        synchronized (st) {
            st.total.add(what, 1);
        }
    }

    /** Time played so far into the session, and its counts written. */
    private void save(Slot s) {
        Stats.Session st = s.session;
        if (st == null) {
            return;
        }
        long now = System.currentTimeMillis();
        synchronized (st) {
            if (s.since > 0) {
                st.total.add(Stats.Counts.SECONDS, (now - s.since) / 1000);
                s.since = now - (now - s.since) % 1000;
            }
        }
        stats.save(st);
    }

    private void leave(Match m, Slot s) {
        save(s);
        s.since = 0;
    }

    /** The match is over: everyone's counts written. */
    private void end(Match m) {
        for (Slot s : m.slots.values()) {
            leave(m, s);
        }
        m.slots.clear();
    }

    // ---------------------------------------------------------------- tags

    private void post(GameTags.Event e) {
        GameTags t = tags;
        if (t != null) {
            t.post(e);
        }
    }

    /** A player in an event's text: a signed-in player's name only when the admin allows it. */
    private String who(Slot s, boolean bot) {
        if (bot || (s != null && s.bot)) {
            return "a bot";
        }
        GameTags t = tags;
        if (s != null && s.folder != null && t != null && t.names() && !s.signName.isEmpty()) {
            return s.signName;
        }
        return "a player";
    }

    private static String team(String t) {
        return t.equals("TERRORIST") || t.equals("T") ? " (T)" : t.equals("CT") ? " (CT)" : "";
    }

    private static String mapOf(Match m) {
        return m.map.isEmpty() ? "the map" : m.map;
    }

    /** Once a second: ended matches' counts written and forgotten; the tags' flush. */
    private void tick() {
        try {
            List<GameServer> list = running.get();
            Map<String, GameServer> live = new HashMap<>();
            for (GameServer g : list) {
                live.put(g.id(), g);
            }
            for (Match m : new ArrayList<>(matches.values())) {
                if (!live.containsKey(m.id)) {
                    synchronized (m) {
                        end(m);
                    }
                    matches.remove(m.id);
                }
            }
            GameTags t = tags;
            if (t != null) {
                List<GameTags.Running> r = new ArrayList<>();
                for (GameServer g : list) {
                    Match m = matches.get(g.id());
                    int people = 0, bots = 0;
                    String map = g.options().map;
                    if (m != null) {
                        synchronized (m) {
                            for (Slot s : m.slots.values()) {
                                if (s.bot) {
                                    bots++;
                                } else {
                                    people++;
                                }
                            }
                            if (!m.map.isEmpty()) {
                                map = m.map;
                            }
                        }
                    }
                    r.add(new GameTags.Running(g.id(), map, Math.max(people, g.players()), bots));
                }
                t.flush(r);
            }
        } catch (Throwable e) {   // a scheduled task that throws stops for good
            logger.warn("Counter-Strike: match events tick failed: {}", e.toString(), e);
        }
    }
}
