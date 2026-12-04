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

package com.cstrike.server;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Matches without a gateway, through the gateway's own classes ({@link GameServers},
 * {@link GameServer}): for soak and fault tests. Runs N matches for a while and prints each one's
 * frame times, memory and state every 10 s; events inject console commands into a match at a time.
 *
 * <pre>
 * java -cp ... com.cstrike.server.MatchSoak MODULES GAMEDATA WORKDIR SECONDS MATCHES
 *   CS_MAP (de_dust2), CS_TIMELIMIT (minutes, 1: the map restarts every minute), CS_BOTS (bots
 *   per match, 0), CS_SLOTS (player slots, 12), CS_BOT_DIFFICULTY (0-3, 1),
 *   CS_EVENTS "SECONDS:MATCH:COMMAND;..." (e.g. "20:0:host_error;40:1:sys_error"), CS_DEV=2
 *   (the engine's host_error, sys_error and crash commands)
 * </pre>
 */
public final class MatchSoak {

    public static void main(String[] a) throws Exception {
        Path modules = Path.of(a[0]), gameData = Path.of(a[1]).toAbsolutePath(), work = Path.of(a[2]).toAbsolutePath();
        long seconds = Long.parseLong(a[3]);
        int n = Integer.parseInt(a[4]);
        long t0 = System.currentTimeMillis();
        boolean verbose = System.getenv("CS_VERBOSE") != null;
        GameServers games = new GameServers(() -> {
            Map<String, byte[]> m = new HashMap<>();
            try {
                for (String name : CStrikeServer.MODULES) {
                    m.put(name, Files.readAllBytes(modules.resolve(name)));
                }
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
            return m;
        }, gameData, work, line -> {
            if (verbose || line.contains("started:") || line.contains("ended:") || line.contains("failed") || line.startsWith("game server")) {
                System.out.printf("[%6.1f] %s%n", (System.currentTimeMillis() - t0) / 1000.0, line);
            }
        });
        games.maxMatches(Math.max(4, n));
        games.prepare();
        while (!games.ready()) {
            if (games.status().startsWith("failed")) {
                throw new IllegalStateException(games.status());
            }
            Thread.sleep(200);
        }
        List<GameServer> matches = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            GameServer.Options o = new GameServer.Options();
            o.map = System.getenv().getOrDefault("CS_MAP", "de_dust2");
            o.timeLimit = Integer.parseInt(System.getenv().getOrDefault("CS_TIMELIMIT", "1"));
            o.bots = Integer.parseInt(System.getenv().getOrDefault("CS_BOTS", "0"));
            o.botDifficulty = Integer.parseInt(System.getenv().getOrDefault("CS_BOT_DIFFICULTY", "1"));
            o.maxPlayers = Integer.parseInt(System.getenv().getOrDefault("CS_SLOTS", "12"));
            o.fragLimit = 0;
            o.persistent = true;   // no players: kept running
            if (System.getenv("CS_DEV") != null) {
                o.extraArgs.addAll(List.of("-dev", System.getenv("CS_DEV")));
            }
            matches.add(games.create(o));
        }
        List<long[]> events = new ArrayList<>();   // {seconds, match}, with the command alongside
        List<String> commands = new ArrayList<>();
        for (String e : System.getenv().getOrDefault("CS_EVENTS", "").split(";")) {
            String[] p = e.split(":", 3);
            if (p.length == 3) {
                events.add(new long[] {Long.parseLong(p[0]), Long.parseLong(p[1])});
                commands.add(p[2]);
            }
        }
        long start = System.currentTimeMillis(), nextReport = start + 10_000;
        while (System.currentTimeMillis() - start < seconds * 1000) {
            long now = System.currentTimeMillis();
            for (int i = 0; i < events.size(); i++) {
                long[] e = events.get(i);
                if (e[0] >= 0 && now - start >= e[0] * 1000) {
                    System.out.printf("[%6.1f] -> match %d: %s%n", (now - t0) / 1000.0, e[1], commands.get(i));
                    matches.get((int) e[1]).command(commands.get(i));
                    e[0] = -1;
                }
            }
            if (now >= nextReport) {
                nextReport += 10_000;
                StringBuilder sb = new StringBuilder(String.format("[%6.1f] heap %d MB |", (now - t0) / 1000.0,
                        (Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) >> 20));
                for (GameServer g : matches) {
                    sb.append(String.format(" %s", g.ended() ? "ENDED (" + g.endReason() + ")"
                            : String.format("%.2f/%.1f ms %d MB", frameMs(g), frameMaxMs(g), g.memoryBytes() >> 20))).append(" |");
                }
                System.out.println(sb);
            }
            Thread.sleep(100);
        }
        games.close();
    }

    private static double frameMs(GameServer g) {
        return g.cpuPercent() / 10.0;
    }

    private static double frameMaxMs(GameServer g) {
        String j = g.json();
        int i = j.indexOf("\"frameMaxMs\":");
        return i < 0 ? 0 : Double.parseDouble(j.substring(i + 13, j.indexOf(',', i)));
    }
}
