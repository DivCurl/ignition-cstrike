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

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

/**
 * The game code: Counter-Strike's game libraries (cs16-client's client and menu, ReGameDLL_CS's
 * server), which the module doesn't carry. They're built from code under Valve's Half Life 1 SDK
 * License, which doesn't mix with the GPL engine in one package, so the admin builds them from
 * this project's source and puts them in user-lib/cstrike/gamecode/ beside the game data.
 *
 * <p>The module knows the files its engine was built with (gamecode.properties in the jar: each
 * file's size and SHA-256, and the hash of the source they came from, written by
 * scripts/lib/game-code.py). It uses installed game code that matches those files, or that carries
 * its own list (gamecode.properties in the folder) with the same source hash and matches that list:
 * the same source built on another machine, whose bytes differ. Another version's game code may
 * not link against this engine.
 */
final class GameCode {

    /** The folder under the module's data folder. */
    static final String FOLDER = "gamecode";
    /** The list's name, in the jar and in the folder. */
    static final String LIST = "gamecode.properties";
    /** The list's entry for the source hash. */
    private static final String SOURCE = "source";

    private static final class Want {
        final long size;
        final String sha256;

        Want(long size, String sha256) {
            this.size = size;
            this.sha256 = sha256;
        }
    }

    private final Path dir;
    /** The files this build needs, in order; empty when the jar has no list (a broken build). */
    private final Map<String, Want> want;
    /** The hash of the source this build's game code came from; null in a list without one. */
    private final String source;
    /** The installed files, read and checked; null until they match, then kept. */
    private volatile Map<String, byte[]> files;
    /** The sizes and times the last check saw: a check reads the files again only when they change. */
    private String seen;
    private String problem = "not checked";

    GameCode(Path dataDir) {
        this(dataDir, jarList());
    }

    /** With the build's list given (tests). */
    GameCode(Path dataDir, Properties list) {
        this.dir = dataDir.resolve(FOLDER);
        this.want = files(list);
        this.source = list == null ? null : list.getProperty(SOURCE);
    }

    private static Properties jarList() {
        try (InputStream in = GameCode.class.getResourceAsStream("/" + LIST)) {
            if (in == null) {
                return null;
            }
            Properties p = new Properties();
            p.load(in);
            return p;
        } catch (IOException | IllegalArgumentException e) {
            return null;
        }
    }

    /** A list's files, in name order; empty when there's no list or it can't be read. */
    private static Map<String, Want> files(Properties p) {
        Map<String, Want> m = new LinkedHashMap<>();
        if (p == null) {
            return m;
        }
        try {
            p.stringPropertyNames().stream().filter(name -> !SOURCE.equals(name)).sorted().forEach(name -> {
                String[] v = p.getProperty(name).trim().split("\\s+");
                m.put(name, new Want(Long.parseLong(v[0]), v[1]));
            });
        } catch (RuntimeException e) {
            m.clear();
        }
        return m;
    }

    /** The installed game code's own list (gamecode.properties in the folder), or null. */
    private Properties installedList() {
        try (InputStream in = Files.newInputStream(dir.resolve(LIST))) {
            Properties p = new Properties();
            p.load(in);
            return p;
        } catch (IOException | IllegalArgumentException e) {
            return null;
        }
    }

    /** The installed game code's license texts (licenses/ in its folder). */
    Path licenses() {
        return dir.resolve("licenses");
    }

    /** The game code's file names. */
    Set<String> names() {
        return want.keySet();
    }

    /** Whether a file of the browser client or the match server is game code (served from the folder). */
    boolean has(String name) {
        return want.containsKey(name);
    }

    /** A game code file, once the installed files match; null otherwise. */
    byte[] file(String name) {
        Map<String, byte[]> f = files;
        return f == null ? null : f.get(name);
    }

    /**
     * Checks the installed files, reading them again only when their sizes or times changed. Once
     * they match, the module keeps those bytes until it restarts: the browsers' client and the match
     * server's game code always come from one version, even if the files are replaced meanwhile
     * (an upgrade restarts the module anyway).
     *
     * @return null when they match this build, or what's wrong, for the admin
     */
    synchronized String check() {
        if (files != null) {
            return null;
        }
        if (want.isEmpty()) {
            return problem = "This module was built without its game code list: rebuild it";
        }
        StringBuilder stamp = new StringBuilder();
        java.util.List<String> names = new java.util.ArrayList<>(want.keySet());
        names.add(LIST);
        for (String name : names) {
            Path p = dir.resolve(name);
            try {
                stamp.append(name).append(' ').append(Files.size(p)).append(' ').append(Files.getLastModifiedTime(p).toMillis()).append('\n');
            } catch (IOException e) {
                stamp.append(name).append(" missing\n");
            }
        }
        String s = stamp.toString();
        if (s.equals(seen)) {
            return problem;
        }
        seen = s;
        Map<String, byte[]> read = new HashMap<>();
        for (String name : want.keySet()) {
            Path p = dir.resolve(name);
            try {
                if (Files.isRegularFile(p)) {
                    read.put(name, Files.readAllBytes(p));
                }
            } catch (IOException x) {
                // counted as missing
            }
        }
        files = null;
        String build = "build it from this module's version (scripts/build-client.sh and scripts/build-server.sh) and copy build/gamecode/ ";
        if (read.isEmpty()) {
            return problem = "No game code: " + build + "to user-lib/cstrike/gamecode/ on the gateway";
        }
        if (read.size() < want.size()) {
            return problem = "The game code in user-lib/cstrike/gamecode/ is incomplete: " + build + "over it";
        }
        if (!matches(read, want)) {
            // Not this build's own files: the same source built elsewhere, if its list says so
            Properties own = installedList();
            if (source == null || own == null || !source.equals(own.getProperty(SOURCE))) {
                return problem = "The game code in user-lib/cstrike/gamecode/ is from another version: " + build + "over it";
            }
            Map<String, Want> listed = files(own);
            if (!listed.keySet().equals(want.keySet()) || !matches(read, listed)) {
                return problem = "The game code in user-lib/cstrike/gamecode/ doesn't match its own list (a file changed, or was"
                        + " copied only in part): " + build + "over it";
            }
        }
        files = Map.copyOf(read);
        return problem = null;
    }

    private static boolean matches(Map<String, byte[]> read, Map<String, Want> list) {
        for (Map.Entry<String, Want> e : list.entrySet()) {
            byte[] b = read.get(e.getKey());
            if (b == null || b.length != e.getValue().size || !sha256(b).equals(e.getValue().sha256)) {
                return false;
            }
        }
        return true;
    }

    /** The last check's result: null when the game code is ready. */
    synchronized String problem() {
        return problem;
    }

    static String sha256(byte[] b) {
        try {
            StringBuilder sb = new StringBuilder(64);
            for (byte x : MessageDigest.getInstance("SHA-256").digest(b)) {
                sb.append(Character.forDigit((x >> 4) & 15, 16)).append(Character.forDigit(x & 15, 16));
            }
            return sb.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
