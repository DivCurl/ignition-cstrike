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

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Comparator;
import java.util.Locale;
import java.util.Properties;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Signed-in players, whose name in matches and game settings (keys, mouse, video: the game's
 * config files) the gateway keeps. An anonymous player's settings stay in their browser.
 * <p>
 * A name and a password, kept on the gateway as nothing but a folder. The
 * player's id is derived from both (a slow salted hash: PBKDF2 with a key of the gateway's own),
 * so the same name and password find the same player from any browser and the password is never
 * stored; the id is the browser's sign-in (cookie), and the folder, players/FOLDER/, is named by a
 * hash of the id, so a folder's name (in a listing, a backup or the log) signs nobody in. Two
 * players may share a name: with different passwords they are different players. Each folder holds
 * the player's settings and {@value #INFO}: the name as first typed, and when the player was
 * created and last played.
 */
final class Players {

    private static final Logger logger = LoggerFactory.getLogger("CStrike.Players");

    /** The browser's sign-in: the player's id. */
    static final String COOKIE = "cssignin";
    static final Pattern ID = Pattern.compile("[a-f0-9]{32}");
    static final Pattern NAME = Pattern.compile("[A-Za-z0-9 _.-]{1,15}");
    static final int MIN_PASSWORD = 6;
    static final String INFO = "player.properties";

    /** A signed-in player's folder and what {@value #INFO} says. */
    static final class Info {
        /** The sign-in id; null for a folder read without it (the sweep) */
        final String id;
        final String folder;
        final Path dir;
        String name;
        long created, lastPlayed;

        Info(String id, String folder, Path dir) {
            this.id = id;
            this.folder = folder;
            this.dir = dir;
        }
    }

    private final Path root;
    private final AccessControl access;

    Players(Path root, AccessControl access) throws IOException {
        this.root = root;
        this.access = access;
        Files.createDirectories(root);
    }

    /** Null if the name will do, else why not. */
    static String checkName(String name) {
        return name == null || name.trim().isEmpty() || !NAME.matcher(name.trim()).matches()
                ? "A name is 1 to 15 letters, digits, spaces, dots, dashes or underscores." : null;
    }

    /** Null if the password will do, else why not. */
    static String checkPassword(String pw) {
        if (pw == null || pw.length() < MIN_PASSWORD) {
            return "The password must be at least " + MIN_PASSWORD + " characters.";
        }
        return pw.length() > AccessControl.MAX_PASSWORD_LENGTH ? "The password is too long." : null;
    }

    /**
     * The player's id: PBKDF2 of the password, salted with the gateway's key and the name (case
     * and repeated spaces ignored), 32 hex digits. Slow on purpose (about half a second); may throw
     * AccessControl.Busy.
     */
    String id(String name, String password) {
        String n = name.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
        byte[] key = access.playersKey();
        byte[] nb = n.getBytes(StandardCharsets.UTF_8);
        byte[] salt = new byte[key.length + 1 + nb.length];
        System.arraycopy(key, 0, salt, 0, key.length);
        System.arraycopy(nb, 0, salt, key.length + 1, nb.length);
        return hex(access.derivePlayer(password, salt), 16);
    }

    /** The folder of the player with this id: a hash of the id (32 hex digits). */
    static String folderOf(String id) {
        try {
            return hex(java.security.MessageDigest.getInstance("SHA-256").digest(id.getBytes(StandardCharsets.US_ASCII)), 16);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }

    private static String hex(byte[] b, int n) {
        StringBuilder sb = new StringBuilder(2 * n);
        for (int i = 0; i < n; i++) {
            sb.append(String.format("%02x", b[i]));
        }
        return sb.toString();
    }

    /** The player with this id (a sign-in cookie's), or null. */
    synchronized Info find(String id) {
        if (id == null || !ID.matcher(id).matches()) {
            return null;
        }
        return read(id, folderOf(id));
    }

    private Info read(String id, String folder) {
        if (!ID.matcher(folder).matches()) {
            return null;
        }
        Path dir = root.resolve(folder);
        Path f = dir.resolve(INFO);
        if (!Files.isRegularFile(f)) {
            return null;
        }
        Properties p = new Properties();
        try (InputStream in = Files.newInputStream(f)) {
            p.load(in);
        } catch (IOException | IllegalArgumentException e) {
            return null;
        }
        Info i = new Info(id, folder, dir);
        i.name = p.getProperty("name", "Player");
        i.created = parseLong(p.getProperty("created"));
        i.lastPlayed = parseLong(p.getProperty("lastPlayed"));
        if (i.lastPlayed <= 0) {
            // missing or damaged: when the file was last written
            try {
                i.lastPlayed = Files.getLastModifiedTime(f).toMillis();
            } catch (IOException e) {
                i.lastPlayed = System.currentTimeMillis();
            }
        }
        return i;
    }

    /** A new player's folder (the caller has checked there is none). */
    synchronized Info create(String id, String name) throws IOException {
        String folder = folderOf(id);
        Info i = new Info(id, folder, root.resolve(folder));
        Files.createDirectories(i.dir);
        i.name = name.trim().replaceAll("\\s+", " ");
        i.created = System.currentTimeMillis();
        i.lastPlayed = i.created;
        write(i);
        logger.info("Counter-Strike: new player {} (folder {})", i.name, folder);
        return i;
    }

    /** The player is playing now (at most once a minute). */
    synchronized void touch(Info i) {
        Info now = read(i.id, i.folder);
        if (now != null && System.currentTimeMillis() - now.lastPlayed > 60_000) {
            now.lastPlayed = System.currentTimeMillis();
            try {
                write(now);
            } catch (IOException e) {
                logger.warn("Counter-Strike: could not update player folder {}: {}", i.folder, e.getMessage());
            }
        }
    }

    // ---------------------------------------------------------------- files

    private void write(Info i) throws IOException {
        Properties p = new Properties();
        p.setProperty("name", i.name);
        p.setProperty("created", Long.toString(i.created));
        p.setProperty("lastPlayed", Long.toString(i.lastPlayed));
        Path f = i.dir.resolve(INFO);
        Path tmp = i.dir.resolve(INFO + ".tmp");
        try (OutputStream out = Files.newOutputStream(tmp)) {
            p.store(out, "Ignition Counter-Strike player (the folder is named by a hash of the player's id)");
        }
        Files.move(tmp, f, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    static void deleteTree(Path p) throws IOException {
        if (!Files.exists(p)) {
            return;
        }
        try (Stream<Path> s = Files.walk(p)) {
            for (Path x : (Iterable<Path>) s.sorted(Comparator.reverseOrder())::iterator) {
                Files.deleteIfExists(x);
            }
        }
    }

    private static long parseLong(String s) {
        try {
            return s == null ? 0 : Long.parseLong(s.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
