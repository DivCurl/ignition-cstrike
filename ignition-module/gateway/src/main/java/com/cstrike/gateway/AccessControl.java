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

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayDeque;
import java.util.Base64;
import java.util.Deque;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Master password, optional play password, and the settings they protect.
 * <ul>
 *   <li><b>Master password</b>: set on the first visit; unlocks Admin Settings. Stored as a
 *       salted PBKDF2 hash, never in plain text.</li>
 *   <li><b>Setup code</b>: random, new at every module start and printed to the gateway log. It
 *       is needed to set the master password the first time and to reset a forgotten one, so
 *       only someone who can read the gateway log can take charge. Replaced after each use.</li>
 *   <li><b>Play password</b>: optional (off by default), a shared code players enter before
 *       starting a game. Stored in plain text so the admin can see and share it.</li>
 * </ul>
 * Everything is kept in {@code user-lib/cstrike-settings.properties}, so it survives gateway
 * restarts and module upgrades. If that file can't be written, settings still apply until the
 * next restart and {@link #isPersistent()} is false.
 */
final class AccessControl {

    private static final Logger logger = LoggerFactory.getLogger("CStrike.Access");

    /** Generated codes leave out 0/O and 1/I/L, so they are easy to read aloud. */
    private static final char[] CODE_ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789".toCharArray();

    static final int MIN_MASTER_LENGTH = 8;
    static final int MIN_PLAY_LENGTH = 6;
    static final int MAX_PASSWORD_LENGTH = 128;

    private static final int PBKDF2_ITERATIONS = 600_000;   // OWASP guidance for PBKDF2-HMAC-SHA256
    private static final long ADMIN_SESSION_MS = 12L * 60 * 60 * 1000;
    private static final int MAX_ADMIN_SESSIONS = 32;
    private static final long PLAY_PASS_MS = 30L * 24 * 60 * 60 * 1000;
    private static final int MAX_FAILURES = 5;
    private static final long FAILURE_WINDOW_MS = 5L * 60 * 1000;

    /** Settings the admin can change, with their defaults. */
    static final class Settings {
        /** Settings (the game's config files) kept per signed-in player on the gateway, MB. */
        int storeMb = (int) (CStrikeModule.MAX_PLAYER >> 20);
        /** Settings of all players together, MB. */
        int totalMb = 1024;
        /**
         * Matches the gateway runs at once. Each takes up to a third of a CPU core and 140 to 250 MB
         * of the gateway's memory with bots (docs/building.md, Server benchmark), so 16 at most.
         */
        int maxMatches = DEFAULT_MATCHES;
        /**
         * The bots' navigation files made ahead of time, for every map (NavFiles). Off: each map's
         * is made when a bot match first plays it. Off by default, as all 25 stock maps take five
         * or six hours of half a core.
         */
        boolean learnMaps;
    }

    static final int DEFAULT_MATCHES = 4, MAX_MATCHES = 16;

    private final SecureRandom rng = new SecureRandom();
    private final File file;
    private volatile String setupCode;
    private volatile String masterHash, masterSalt;
    private volatile int masterIterations = PBKDF2_ITERATIONS;
    private volatile boolean playRequired;
    private volatile String playPassword;
    /** Changes whenever the play password changes, so earlier play passes stop working. */
    private volatile String playEpoch;
    private volatile Settings settings = new Settings();
    private volatile boolean persistent = true;

    private final Map<String, Long> adminSessions = new ConcurrentHashMap<>();   // token -> expiry
    private volatile String passSecret;   // signs play passes (base64; kept in the settings file)
    /** The key players' ids are derived with (base64; kept in the settings file): see Players. */
    private volatile String playersKey;
    private boolean needsSave;
    /** The settings file is there but couldn't be read, nor kept aside: it is never written over */
    private volatile boolean keepFile;
    /** At most two password hashes at a time: each costs a CPU core about half a second. */
    private final java.util.concurrent.Semaphore hashing = new java.util.concurrent.Semaphore(2);
    private final Map<String, Deque<Long>> failures = new ConcurrentHashMap<>(); // remote address -> times

    AccessControl(File file) {
        this.file = file;
        load();
        if (needsSave) {
            save();
        }
        rotateSetupCode();
    }

    private void rotateSetupCode() {
        setupCode = generateCode(12);
        logger.info("Counter-Strike: setup code for the master password (first visit, or a forgotten password): {}",
                formatCode(setupCode));
    }

    // ── Master password ──────────────────────────────────────────────────────

    boolean isSetUp() {
        return masterHash != null;
    }

    /** Sets the master password with the setup code from the gateway log; null on success, else why not. */
    synchronized String setMasterWithSetupCode(String code, String password) {
        if (!equalsCode(code, setupCode)) {
            return "The setup code is not right. It is in the gateway log (search for \"setup code\").";
        }
        String bad = checkLength(password, MIN_MASTER_LENGTH, "The master password");
        if (bad != null) {
            return bad;
        }
        storeMaster(password);
        rotateSetupCode();
        adminSessions.clear();
        return save();
    }

    synchronized String changeMaster(String current, String password) {
        if (!verifyMaster(current)) {
            return "The current master password is not right.";
        }
        String bad = checkLength(password, MIN_MASTER_LENGTH, "The new master password");
        if (bad != null) {
            return bad;
        }
        storeMaster(password);
        adminSessions.clear();   // other logins end with the old password (the caller gets a new session)
        return save();
    }

    private void storeMaster(String password) {
        byte[] salt = new byte[16];
        rng.nextBytes(salt);
        // Hashed first: a Busy here leaves the old password whole (salt and hash belong together)
        String hash = Base64.getEncoder().encodeToString(pbkdf2(password, salt, PBKDF2_ITERATIONS));
        masterSalt = Base64.getEncoder().encodeToString(salt);
        masterIterations = PBKDF2_ITERATIONS;
        masterHash = hash;
    }

    boolean verifyMaster(String password) {
        if (masterHash == null || password == null) {
            return false;
        }
        byte[] expected = Base64.getDecoder().decode(masterHash);
        byte[] actual = pbkdf2(password, Base64.getDecoder().decode(masterSalt), masterIterations);
        return MessageDigest.isEqual(expected, actual);
    }

    /**
     * A signed-in player's id hash (Players): PBKDF2 of the password with this salt, at the master
     * password's cost, sharing its limit of two at once (Busy).
     */
    byte[] derivePlayer(String password, byte[] salt) {
        return pbkdf2(password, salt, PBKDF2_ITERATIONS);
    }

    /** The key players' ids are derived with: the gateway's own, so they can't be worked out elsewhere. */
    byte[] playersKey() {
        return Base64.getDecoder().decode(playersKey);
    }

    private byte[] pbkdf2(String password, byte[] salt, int iterations) {
        if (!hashing.tryAcquire()) {
            throw new Busy();
        }
        try {
            PBEKeySpec spec = new PBEKeySpec(password.toCharArray(), salt, iterations, 256);
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
        } catch (Exception e) {
            throw new IllegalStateException("PBKDF2 not available", e);
        } finally {
            hashing.release();
        }
    }

    /** Thrown when two password checks are already running: the request is answered "busy". */
    static final class Busy extends RuntimeException {
        Busy() {
            super("Too many password checks at once. Try again in a moment.", null, false, false);
        }
    }

    // ── Admin sessions ───────────────────────────────────────────────────────

    /** Which master password is set (its hash): a login checks one and gets a session only if it's still the one */
    String masterVersion() {
        return masterHash;
    }

    /**
     * A session for a login that checked the master password {@code checked} ({@link #masterVersion()}
     * before the check); null if the password changed meanwhile: a login with the old password,
     * finishing after the change, must not outlive it.
     */
    synchronized String createAdminSession(String checked) {
        return java.util.Objects.equals(checked, masterHash) ? createAdminSession() : null;
    }

    synchronized String createAdminSession() {
        long now = System.currentTimeMillis();
        adminSessions.values().removeIf(exp -> exp < now);
        while (adminSessions.size() >= MAX_ADMIN_SESSIONS) {   // drop the oldest
            adminSessions.entrySet().stream().min(Map.Entry.comparingByValue())
                    .ifPresent(e -> adminSessions.remove(e.getKey()));
        }
        String token = randomHex(32);
        adminSessions.put(token, now + ADMIN_SESSION_MS);
        return token;
    }

    boolean isAdmin(String token) {
        Long exp = token == null ? null : adminSessions.get(token);
        return exp != null && exp > System.currentTimeMillis();
    }

    void endAdminSession(String token) {
        if (token != null) {
            adminSessions.remove(token);
        }
    }

    static long adminSessionSeconds() {
        return ADMIN_SESSION_MS / 1000;
    }

    // ── Play password ────────────────────────────────────────────────────────

    boolean isPlayRequired() {
        return playRequired;
    }

    String getPlayPassword() {
        return playPassword;
    }

    /** Turns the play password on or off; a new password ends earlier play passes. */
    synchronized String updatePlay(boolean required, String password) {
        String pw = blankToNull(password);
        String bad = checkPlay(required, pw);
        if (bad != null) {
            return bad;
        }
        if (pw != null && !pw.equals(playPassword)) {
            playEpoch = randomHex(8);   // earlier play passes stop working
        }
        playRequired = required;
        playPassword = pw;
        return save();
    }

    boolean verifyPlayPassword(String password) {
        return playPassword != null && password != null && equalsCode(password, playPassword);
    }

    /**
     * A pass the browser keeps (cookie) after entering the play password: the password's epoch,
     * an expiry and a signature with this gateway's secret (kept in the settings file), so passes
     * last across restarts and module upgrades until they expire or the password changes.
     */
    String issuePlayPass() {
        return issuePlayPass(playEpoch);
    }

    /**
     * A play pass if {@code password} is the play password; null if not. Checked and issued under
     * the lock {@link #updatePlay} takes: a pass for the old password can't come out under the new
     * password's epoch.
     */
    synchronized String playPassFor(String password) {
        return verifyPlayPassword(password) ? issuePlayPass(playEpoch) : null;
    }

    private String issuePlayPass(String epoch) {
        String body = epoch + "." + Long.toString(System.currentTimeMillis() + PLAY_PASS_MS, 36);
        return body + "." + sign(body);
    }

    private String sign(String body) {
        try {
            javax.crypto.Mac mac = javax.crypto.Mac.getInstance("HmacSHA256");
            mac.init(new javax.crypto.spec.SecretKeySpec(Base64.getDecoder().decode(passSecret), "HmacSHA256"));
            byte[] h = mac.doFinal(body.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(h);
        } catch (Exception e) {
            throw new IllegalStateException("HMAC-SHA256 not available", e);
        }
    }

    static long playPassSeconds() {
        return PLAY_PASS_MS / 1000;
    }

    /** True when no play password is required, or the pass is current. */
    boolean playAllowed(String token) {
        if (!playRequired) {
            return true;
        }
        if (token == null) {
            return false;
        }
        String[] p = token.split("\\.");
        if (p.length != 3 || !p[0].equals(playEpoch)) {
            return false;
        }
        long exp;
        try {
            exp = Long.parseLong(p[1], 36);
        } catch (NumberFormatException e) {
            return false;
        }
        return exp > System.currentTimeMillis()
                && MessageDigest.isEqual(sign(p[0] + "." + p[1]).getBytes(java.nio.charset.StandardCharsets.UTF_8),
                        p[2].getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    String generatePlayPassword() {
        return formatCode(generateCode(12));
    }

    // ── Admin settings ───────────────────────────────────────────────────────

    Settings getSettings() {
        return settings;
    }

    /** Why these settings can't be used, or null. */
    static String check(Settings s) {
        if (s.storeMb < 16 || s.storeMb > 4096) {
            return "The storage per player must be between 16 and 4096 MB.";
        }
        if (s.totalMb < 64 || s.totalMb > 1_048_576) {
            return "The storage for all players must be between 64 MB and 1048576 MB (1 TB).";
        }
        if (s.maxMatches < 1 || s.maxMatches > MAX_MATCHES) {
            return "Matches at once must be between 1 and " + MAX_MATCHES + ".";
        }
        return null;
    }

    /** Why this can't be the new master password, or null (the current one is checked by changeMaster). */
    static String checkNewMaster(String password) {
        return checkLength(password, MIN_MASTER_LENGTH, "The new master password");
    }

    /** Why this play password setting can't be used, or null. */
    static String checkPlay(boolean required, String password) {
        String pw = blankToNull(password);
        if (pw != null && pw.length() > MAX_PASSWORD_LENGTH) {
            return "The play password is too long.";
        }
        if (required && (pw == null || normalize(pw).length() < MIN_PLAY_LENGTH)) {
            return "The play password must have at least " + MIN_PLAY_LENGTH + " letters or digits.";
        }
        return null;
    }

    synchronized String updateSettings(Settings s) {
        String bad = check(s);
        if (bad != null) {
            return bad;
        }
        settings = s;
        return save();
    }

    // ── Failed attempts (per remote address) ─────────────────────────────────

    /**
     * Counts a password attempt from this address before it's checked; false when the address is
     * locked out (5 attempts in 5 minutes). A right password clears the count.
     */
    boolean attempt(String addr) {
        Deque<Long> d = failures.computeIfAbsent(addr, k -> new ArrayDeque<>());
        synchronized (d) {
            prune(d);
            if (d.size() >= MAX_FAILURES) {
                return false;
            }
            d.addLast(System.currentTimeMillis());
            return true;
        }
    }

    boolean isLockedOut(String addr) {
        Deque<Long> d = failures.get(addr);
        if (d == null) {
            return false;
        }
        synchronized (d) {
            prune(d);
            return d.size() >= MAX_FAILURES;
        }
    }

    void recordFailure(String addr) {
        Deque<Long> d = failures.computeIfAbsent(addr, k -> new ArrayDeque<>());
        synchronized (d) {
            prune(d);
            d.addLast(System.currentTimeMillis());
        }
    }

    void clearFailures(String addr) {
        failures.remove(addr);
    }

    /** Drops addresses with no attempts left in the window (the map would grow with every address seen). */
    void pruneAttempts() {
        failures.entrySet().removeIf(e -> {
            Deque<Long> d = e.getValue();
            synchronized (d) {
                prune(d);
                return d.isEmpty();
            }
        });
    }

    /** Takes back this request's attempt (the newest), leaving the address's earlier ones counted. */
    void undoAttempt(String addr) {
        Deque<Long> d = failures.get(addr);
        if (d != null) {
            synchronized (d) {
                d.pollLast();
            }
        }
    }

    private static void prune(Deque<Long> d) {
        long cutoff = System.currentTimeMillis() - FAILURE_WINDOW_MS;
        while (!d.isEmpty() && d.peekFirst() < cutoff) {
            d.removeFirst();
        }
    }

    // ── Storage ──────────────────────────────────────────────────────────────

    boolean isPersistent() {
        return persistent;
    }

    private void load() {
        playEpoch = randomHex(8);
        byte[] secret = new byte[32];
        rng.nextBytes(secret);
        passSecret = Base64.getEncoder().encodeToString(secret);
        byte[] freshKey = new byte[32];
        rng.nextBytes(freshKey);
        playersKey = Base64.getEncoder().encodeToString(freshKey);
        needsSave = true;   // a new key: written at once, or players' sign-ins would change at the next start
        if (!file.isFile()) {
            return;
        }
        Properties p = new Properties();
        try (InputStream in = Files.newInputStream(file.toPath())) {
            p.load(in);
        } catch (IOException | IllegalArgumentException e) {
            // Unreadable: the save below would replace it, and with it the master password and the
            // players' key (every signed-in player's way back). Kept aside first
            logger.error("Counter-Strike: could not read {}: {}. Starting with new settings; the old file is kept as {}",
                    file, e.getMessage(), keepAsideOrHold());
            return;
        }
        masterHash = blankToNull(p.getProperty("master.hash"));
        masterSalt = blankToNull(p.getProperty("master.salt"));
        masterIterations = Math.max(1, parseInt(p.getProperty("master.iterations"), PBKDF2_ITERATIONS));
        if (masterHash == null || masterSalt == null) {
            masterHash = null;
            masterSalt = null;
        }
        playRequired = Boolean.parseBoolean(p.getProperty("play.required", "false"));
        if (blankToNull(p.getProperty("play.epoch")) != null) {
            playEpoch = p.getProperty("play.epoch").trim();
        }
        if (blankToNull(p.getProperty("play.secret")) != null) {
            passSecret = p.getProperty("play.secret").trim();
        }
        String pk = blankToNull(p.getProperty("players.key"));
        if (pk != null) {
            byte[] k = null;
            try {
                k = Base64.getDecoder().decode(pk.trim());
            } catch (IllegalArgumentException e) {
                // damaged: below
            }
            if (k != null && k.length == 32) {
                playersKey = pk.trim();
                needsSave = false;
            } else {
                logger.error("Counter-Strike: the players' key in {} is damaged; signed-in players start over. "
                        + "The old file is kept as {}", file, keepAsideOrHold());
            }
        }
        playPassword = blankToNull(p.getProperty("play.password"));
        if (playRequired && playPassword == null) {
            playRequired = false;
        }
        Settings s = new Settings();
        s.storeMb = Math.max(16, Math.min(4096, parseInt(p.getProperty("store.mb"), s.storeMb)));
        s.totalMb = Math.max(64, Math.min(1_048_576, parseInt(p.getProperty("store.totalMb"), s.totalMb)));
        s.maxMatches = Math.max(1, Math.min(MAX_MATCHES, parseInt(p.getProperty("matches.max"), s.maxMatches)));
        s.learnMaps = "true".equals(p.getProperty("bots.learnMaps"));
        settings = s;
    }

    /** A copy of the settings file beside it (before it is replaced), by name; "(none: why)" if it can't be made. */
    /** keepAside, and when the copy can't be made, the file is never written over (settings last until a restart). */
    private String keepAsideOrHold() {
        String kept = keepAside();
        if (kept.startsWith("(none")) {
            keepFile = true;
            persistent = false;
            logger.error("Counter-Strike: {} is left as it is: fix its permissions or contents and restart the module", file);
        }
        return kept;
    }

    private String keepAside() {
        Path copy = file.toPath().resolveSibling(file.getName() + ".bad-" + System.currentTimeMillis());
        try {
            Files.copy(file.toPath(), copy);
            restrictToOwner(copy);
            return copy.getFileName().toString();
        } catch (IOException e) {
            return "(none: " + e.getMessage() + ")";
        }
    }

    /** Writes the settings file; null on success, else a warning (settings still apply until restart). */
    private String save() {
        if (keepFile) {
            return "Saved for now, but " + file.getName() + " can't be read, so it isn't written over: "
                    + "the change will be lost at the next restart (see the gateway log).";
        }
        Properties p = new Properties();
        if (masterHash != null) {
            p.setProperty("master.hash", masterHash);
            p.setProperty("master.salt", masterSalt);
            p.setProperty("master.iterations", Integer.toString(masterIterations));
        }
        p.setProperty("play.required", Boolean.toString(playRequired));
        if (playPassword != null) {
            p.setProperty("play.password", playPassword);
        }
        Settings s = settings;
        p.setProperty("store.mb", Integer.toString(s.storeMb));
        p.setProperty("store.totalMb", Integer.toString(s.totalMb));
        p.setProperty("matches.max", Integer.toString(s.maxMatches));
        p.setProperty("bots.learnMaps", Boolean.toString(s.learnMaps));
        p.setProperty("players.key", playersKey);
        p.setProperty("play.epoch", playEpoch);
        p.setProperty("play.secret", passSecret);
        try {
            Path target = file.toPath();
            Path tmp = target.resolveSibling(target.getFileName() + ".tmp");
            try (OutputStream out = Files.newOutputStream(tmp)) {
                p.store(out, "Ignition Counter-Strike settings (master password is a salted hash)");
            }
            restrictToOwner(tmp);
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            persistent = true;
            return null;
        } catch (IOException e) {
            persistent = false;
            logger.warn("Counter-Strike: could not save {}: {}", file, e.getMessage());
            return "Saved for now, but could not write " + file.getName() + ": the change will be lost at the next restart.";
        }
    }

    /** A message from a save that only warns (the change applied). */
    static boolean isSaveWarning(String msg) {
        return msg != null && msg.startsWith("Saved for now");
    }

    private static void restrictToOwner(Path f) {
        try {
            Files.setPosixFilePermissions(f, PosixFilePermissions.fromString("rw-------"));
        } catch (UnsupportedOperationException | IOException e) {
            // not a POSIX filesystem (Windows): rely on the folder's permissions
        }
    }

    // ── Helpers ──────────────────────────────────────────────────────────────

    private String generateCode(int length) {
        StringBuilder sb = new StringBuilder(length);
        for (int i = 0; i < length; i++) {
            sb.append(CODE_ALPHABET[rng.nextInt(CODE_ALPHABET.length)]);
        }
        return sb.toString();
    }

    /** "ABCDEFGHJKMN" as "ABCD-EFGH-JKMN". */
    private static String formatCode(String code) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < code.length(); i++) {
            if (i > 0 && i % 4 == 0) {
                sb.append('-');
            }
            sb.append(code.charAt(i));
        }
        return sb.toString();
    }

    /** Codes compare ignoring case, spaces and dashes, in constant time. */
    private static boolean equalsCode(String a, String b) {
        if (a == null || b == null) {
            return false;
        }
        return MessageDigest.isEqual(normalize(a).getBytes(java.nio.charset.StandardCharsets.UTF_8),
                normalize(b).getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    private static String normalize(String s) {
        return s.replaceAll("[\\s-]", "").toUpperCase(java.util.Locale.ROOT);
    }

    private static String checkLength(String pw, int min, String what) {
        if (pw == null || pw.length() < min) {
            return what + " must be at least " + min + " characters.";
        }
        if (pw.length() > MAX_PASSWORD_LENGTH) {
            return what + " is too long.";
        }
        return null;
    }

    private String randomHex(int bytes) {
        byte[] b = new byte[bytes];
        rng.nextBytes(b);
        StringBuilder sb = new StringBuilder(bytes * 2);
        for (byte x : b) {
            sb.append(String.format("%02x", x));
        }
        return sb.toString();
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    private static int parseInt(String s, int dflt) {
        try {
            return s == null ? dflt : Integer.parseInt(s.trim());
        } catch (NumberFormatException e) {
            return dflt;
        }
    }
}
