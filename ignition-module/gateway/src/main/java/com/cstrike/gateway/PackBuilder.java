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

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.CRC32;
import java.util.zip.Deflater;
import java.util.zip.GZIPOutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Builds the browsers' game data packs from the gateway's Counter-Strike data (the cstrike and
 * valve folders): .pk3 files (zip archives the engine reads natively) following the pack manifest
 * shipped with the module (pack-manifest.txt: a core pack, a pack of files several maps share, one
 * pack per map, the texture WADs several maps use, the rest, and Half-Life's music and menu
 * backgrounds, which Counter-Strike never uses). Each pack is written as
 * one archive per game folder (NAME.cstrike.pk3, NAME.valve.pk3), which the browser mounts in that
 * folder, so Counter-Strike's files come before Half-Life's as they do on disk. Files the manifest
 * doesn't list go into the rest pack, so other versions of the data and extra content still work.
 * Texture WADs the maps name are cut down to the textures the gateway's maps use ({@link WadTrim}).
 * The HD models (cstrike_hd/, when the gateway has it) go into an optional pack of their own, "hd",
 * which only browsers set to HD models fetch: only the HD versions of Counter-Strike's own files
 * (a file of the same name in cstrike/), so nothing of another game's comes along.
 * Packs are rebuilt only when a fingerprint of the original files changes. Each archive's index
 * entry carries a hash of its bytes, which browsers key their copies by: archives are written the
 * same way every time (the manifest's order, the files' own times), so a change to the data costs a
 * browser only the archives that changed.
 */
final class PackBuilder {

    private static final Logger logger = LoggerFactory.getLogger("CStrike.Packs");

    /** Bump when the pack format or contents rule changes, so existing packs are rebuilt. */
    static final int FORMAT = 11;

    /** The game folders packed, Counter-Strike's first (the engine's search order). */
    static final List<String> GAMES = List.of("cstrike", "valve");

    /** The optional pack of the HD models (cstrike_hd/): fetched only by browsers set to HD. */
    static final String HD = "hd";
    /** The HD content folder: the browser mounts it over cstrike/ (engine patch 27). */
    static final String HD_DIR = "cstrike_hd";
    /**
     * HD files never packed, though cstrike/ has files of the same name: the player models and
     * pictures of two teams Counter-Strike 1.6 doesn't have (another game's, shipped in the same
     * folder).
     */
    private static final List<String> HD_SKIP = List.of("models/player/militia/", "models/player/spetsnaz/",
            "gfx/vgui/militia.tga", "gfx/vgui/spetsnaz.tga");
    /** Every folder an archive can be for: the game folders, then the HD folder. */
    private static final List<String> FOLDERS = List.of("cstrike", "valve", HD_DIR);

    /** The game's own programs and libraries: never served (the browser runs its own builds). */
    private static final Set<String> SKIP_EXT = Set.of(".dll", ".so", ".dylib", ".exe", ".icns", ".pdb");
    /**
     * The install owner's own settings and server files (Steam and the game write them there; the
     * server ones can hold rcon and server passwords), in either game folder: never sent to players.
     */
    private static final Set<String> PERSONAL_NAMES = Set.of("config.cfg", "config.cfg.bak", "userconfig.cfg",
            "server.cfg", "listenserver.cfg", "gameserverconfig.vdf", "banned.cfg", "listip.cfg", "tempdecal.wad",
            "custom.hpk");
    /**
     * Folders a played install fills (saves, logs, downloads from servers) and the game code (the
     * browser and the match servers run their own builds): not game data, in either game folder.
     */
    private static final List<String> PERSONAL_DIRS = List.of("save/", "logs/", "downloads/", "dlls/", "cl_dlls/");
    /**
     * Half-Life's own maps and their overviews: Counter-Strike never opens them (the import leaves
     * them out; skipped here too in case a whole valve folder was copied in).
     */
    private static final List<String> SKIP_DIRS = List.of("valve/maps/", "valve/overviews/");

    /**
     * The manifest: packs in download order with their files, the pack of each map, and the packs
     * each map needs before it starts; "start" packs come first, "late" ones in the background
     * during play, "idle" ones never (Half-Life's music and menu backgrounds, which Counter-Strike
     * doesn't use), "demand" ones a file at a time as the game asks (the rest: files no map opened).
     */
    static final class Manifest {
        final String source;
        final List<String> start = new ArrayList<>(), late = new ArrayList<>(), idle = new ArrayList<>(), demand = new ArrayList<>();
        final LinkedHashMap<String, List<String>> packs = new LinkedHashMap<>();
        final TreeMap<String, String> maps = new TreeMap<>();
        final TreeMap<String, List<String>> needs = new TreeMap<>();
        final String hash;

        Manifest(String text) throws Exception {
            String src = "", current = null;
            for (String line : text.split("\n")) {
                line = line.strip();
                if (line.isEmpty() || line.startsWith("#")) {
                    continue;
                }
                if (line.startsWith("source ")) {
                    src = line.substring(7);
                } else if (line.startsWith("start ")) {
                    start.addAll(List.of(line.substring(6).trim().split("\\s+")));
                } else if (line.startsWith("late ")) {
                    late.addAll(List.of(line.substring(5).trim().split("\\s+")));
                } else if (line.startsWith("idle ")) {
                    idle.addAll(List.of(line.substring(5).trim().split("\\s+")));
                } else if (line.startsWith("demand ")) {
                    demand.addAll(List.of(line.substring(7).trim().split("\\s+")));
                } else if (line.startsWith("pack ")) {
                    current = line.substring(5).trim();
                    packs.put(current, new ArrayList<>());
                } else if (line.startsWith("map ")) {
                    String[] p = line.split("\\s+");
                    maps.put(p[1], p[2]);
                } else if (line.startsWith("needs ")) {
                    String[] p = line.split("\\s+");
                    needs.put(p[1], List.of(p).subList(2, p.length));
                } else if (current != null) {
                    packs.get(current).add(line.toLowerCase(Locale.ROOT));
                }
            }
            source = src;
            hash = hex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8))).substring(0, 16);
        }

        static Manifest load() throws Exception {
            try (InputStream in = PackBuilder.class.getResourceAsStream("/pack-manifest.txt")) {
                if (in == null) {
                    throw new IOException("pack-manifest.txt missing from the module");
                }
                return new Manifest(new String(in.readAllBytes(), StandardCharsets.UTF_8));
            }
        }
    }

    /**
     * One built pack: its archives' sizes and content hashes (the first 16 hex digits of the
     * archive's SHA-256) by game folder (a pack with no files has none).
     */
    static final class Pack {
        final String name;
        final int files;
        final long raw, size;
        final Map<String, Long> parts;
        final Map<String, String> shas;

        Pack(String name, int files, long raw, Map<String, Long> parts, Map<String, String> shas) {
            this.name = name;
            this.files = files;
            this.raw = raw;
            this.parts = parts;
            this.shas = shas;
            this.size = parts.values().stream().mapToLong(Long::longValue).sum();
        }
    }

    private final File dataDir, packDir;
    private final Manifest manifest;
    /** The texture WADs sent cut down, with the textures kept (set by build). */
    private volatile Map<String, Set<String>> trims = Map.of();
    final AtomicInteger built = new AtomicInteger();
    volatile int total;

    PackBuilder(File dataDir, File packDir, Manifest manifest) {
        this.dataDir = dataDir;
        this.packDir = packDir;
        this.manifest = manifest;
    }

    /**
     * The game folders (cstrike/, valve/) indexed by lower-case path relative to the data folder
     * ("cstrike/maps/de_dust2.bsp"). The bots' navigation files are in cstrike/maps/ with the maps.
     * Then cstrike_hd/ when it's there: only the files that replace one of cstrike/'s (the same
     * path), less {@link #HD_SKIP}.
     */
    Map<String, File> index() throws IOException {
        Map<String, File> files = new TreeMap<>();
        for (String game : FOLDERS) {
            File folder = findChild(dataDir, game);
            if (folder == null) {
                continue;
            }
            Path base = folder.toPath();
            try (var walk = Files.walk(base)) {
                walk.filter(Files::isRegularFile).forEach(p -> {
                    String inGame = base.relativize(p).toString().replace('\\', '/').toLowerCase(Locale.ROOT);
                    String low = game + "/" + inGame;
                    int dot = low.lastIndexOf('.');
                    if (SKIP_DIRS.stream().anyMatch(low::startsWith) || PERSONAL_NAMES.contains(inGame)
                            || PERSONAL_DIRS.stream().anyMatch(inGame::startsWith)
                            || low.endsWith(".hpk") || (dot > 0 && SKIP_EXT.contains(low.substring(dot)))) {
                        return;
                    }
                    if (game.equals(HD_DIR) && (!files.containsKey("cstrike/" + inGame) || HD_SKIP.stream().anyMatch(inGame::startsWith))) {
                        return;   // not one of Counter-Strike's own files
                    }
                    files.putIfAbsent(low, p.toFile());   // two names differing in case only: the first
                });
            }
        }
        return files;
    }

    /** A fingerprint of the original files (names, sizes, times), the manifest and the format. */
    String fingerprint(Map<String, File> files) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        md.update(("format " + FORMAT + " manifest " + manifest.hash + "\n").getBytes(StandardCharsets.UTF_8));
        for (Map.Entry<String, File> e : files.entrySet()) {
            File f = e.getValue();
            md.update((e.getKey() + " " + f.length() + " " + f.lastModified() + "\n").getBytes(StandardCharsets.UTF_8));
        }
        return hex(md.digest()).substring(0, 16);
    }

    /**
     * Builds the packs for these files into packDir/FINGERPRINT/ (written as *.tmp, then renamed),
     * plus index.json there. Returns the packs in download order, then the optional hd pack when
     * the data has cstrike_hd/.
     */
    List<Pack> build(Map<String, File> files, String fingerprint, int threads) throws Exception {
        File out = new File(packDir, fingerprint);
        Files.createDirectories(out.toPath());
        // The manifest's packs with the files this gateway has; everything unlisted goes to "rest"
        LinkedHashMap<String, List<String>> plan = new LinkedHashMap<>();
        Set<String> listed = new LinkedHashSet<>();
        // cstrike_hd/: a pack of its own, outside the download order and every map's needs
        List<String> hdFiles = new ArrayList<>();
        for (String f : files.keySet()) {
            if (f.startsWith(HD_DIR + "/")) {
                hdFiles.add(f);
                listed.add(f);
            }
        }
        int missing = 0;
        for (Map.Entry<String, List<String>> e : manifest.packs.entrySet()) {
            List<String> have = new ArrayList<>();
            for (String f : e.getValue()) {
                if (files.containsKey(f)) {
                    have.add(f);
                    listed.add(f);
                } else {
                    missing++;
                }
            }
            plan.put(e.getKey(), have);
        }
        List<String> extra = new ArrayList<>();
        for (String f : files.keySet()) {
            if (!listed.contains(f)) {
                extra.add(f);
            }
        }
        plan.computeIfAbsent("rest", k -> new ArrayList<>()).addAll(extra);
        trims = WadTrim.plan(files);
        logger.info("Counter-Strike: {} texture WADs go to browsers with only the textures the maps take from them ({} textures)",
                trims.size(), trims.values().stream().mapToInt(Set::size).sum());
        logger.info("Counter-Strike: packing {} files into {} packs ({} listed files not in this data, {} unlisted files in the rest pack{})",
                files.size(), plan.size(), missing, extra.size(),
                hdFiles.isEmpty() ? "; no cstrike_hd, so no HD models" : "; " + hdFiles.size() + " HD files in the hd pack");

        LinkedHashMap<String, List<String>> all = new LinkedHashMap<>(plan);
        if (!hdFiles.isEmpty()) {
            all.put(HD, hdFiles);
        }
        total = all.size();
        built.set(0);
        ExecutorService pool = Executors.newFixedThreadPool(Math.max(1, threads));
        try {
            List<Future<Pack>> jobs = new ArrayList<>();
            for (Map.Entry<String, List<String>> e : all.entrySet()) {
                jobs.add(pool.submit(() -> {
                    Pack p = writePack(out, e.getKey(), e.getValue(), files);
                    built.incrementAndGet();
                    return p;
                }));
            }
            List<Pack> packs = new ArrayList<>();
            for (Future<Pack> j : jobs) {
                packs.add(j.get());
            }
            Pack hd = hdFiles.isEmpty() ? null : packs.remove(packs.size() - 1);
            writeIndex(out, fingerprint, packs, hd, extra);
            if (hd != null) {
                packs.add(hd);
            }
            return packs;
        } finally {
            pool.shutdownNow();
        }
    }

    /**
     * One pack: an archive for each game folder it has files in (NAME.GAME.pk3), with paths relative
     * to that folder, as the engine wants them. Texture WADs are stored uncompressed: the engine
     * opens them as archives and seeks back and forth in them, and seeking backwards in a deflated
     * entry decompresses it again from the start (a late map took 20 s to load). An archive holding
     * stored entries gets a gzipped copy (NAME.GAME.pk3.gz) for the transfer.
     */
    private Pack writePack(File out, String name, List<String> list, Map<String, File> files) throws IOException {
        long raw = 0;
        Map<String, Long> parts = new LinkedHashMap<>();
        Map<String, String> shas = new LinkedHashMap<>();
        for (String game : FOLDERS) {
            List<String> mine = new ArrayList<>();
            for (String f : list) {
                if (f.startsWith(game + "/")) {
                    mine.add(f);
                }
            }
            if (mine.isEmpty()) {
                continue;
            }
            long[] rawOut = new long[1];
            String[] shaOut = new String[1];
            parts.put(game, writeArchive(out, name + "." + game + ".pk3", game, mine, files, rawOut, shaOut));
            shas.put(game, shaOut[0]);
            raw += rawOut[0];
        }
        return new Pack(name, list.size(), raw, parts, shas);
    }

    /**
     * One archive of a pack; returns its size (rawOut[0]: the bytes of the files in it; shaOut[0]: its
     * content hash, which is also the validator of the gateway's ranges of it).
     */
    private long writeArchive(File out, String file, String game, List<String> list, Map<String, File> files, long[] rawOut,
            String[] shaOut) throws IOException {
        File target = new File(out, file);
        File tmp = new File(out, file + ".tmp");
        long raw = 0;
        boolean stored = false;
        MessageDigest sha;
        try {
            sha = MessageDigest.getInstance("SHA-256");
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
        try (OutputStream os = new java.security.DigestOutputStream(Files.newOutputStream(tmp.toPath()), sha);
                ZipOutputStream zip = new ZipOutputStream(os)) {
            zip.setLevel(Deflater.BEST_COMPRESSION);   // built once per data version: core 6% smaller than level 6
            byte[] buf = new byte[1 << 16];
            for (String f : list) {
                File src = files.get(f);
                ZipEntry ze = new ZipEntry(f.substring(game.length() + 1));
                ze.setTime(src.lastModified());
                Set<String> keep = trims.get(f);
                byte[] cut = keep == null ? null : WadTrim.write(src, keep);
                if (f.endsWith(".wad")) {
                    CRC32 crc = new CRC32();
                    if (cut != null) {
                        crc.update(cut);
                    } else {
                        try (InputStream in = Files.newInputStream(src.toPath())) {
                            int n;
                            while ((n = in.read(buf)) > 0) {
                                crc.update(buf, 0, n);
                            }
                        }
                    }
                    long size = cut != null ? cut.length : src.length();
                    ze.setMethod(ZipEntry.STORED);
                    ze.setSize(size);
                    ze.setCompressedSize(size);
                    ze.setCrc(crc.getValue());
                    stored = true;
                }
                zip.putNextEntry(ze);
                if (cut != null) {
                    zip.write(cut);
                    raw += cut.length;
                    zip.closeEntry();
                    continue;
                }
                try (InputStream in = Files.newInputStream(src.toPath())) {
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        zip.write(buf, 0, n);
                        raw += n;
                    }
                }
                zip.closeEntry();
            }
        }
        if (stored) {
            File gz = new File(out, file + ".gz"), gzTmp = new File(out, file + ".gz.tmp");
            try (InputStream in = Files.newInputStream(tmp.toPath());
                    OutputStream gout = new GZIPOutputStream(Files.newOutputStream(gzTmp.toPath()), 1 << 16)) {
                in.transferTo(gout);
            }
            Files.move(gzTmp.toPath(), gz.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        }
        Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        rawOut[0] = raw;
        shaOut[0] = hex(sha.digest()).substring(0, 16);
        return target.length();
    }

    /**
     * index.json: the packs in download order with their archives' sizes and content hashes by game
     * folder, the pack of each map (maps the manifest doesn't know are in the rest pack), the packs
     * each map needs before it starts, and the start, late, idle and demand lists. The play page
     * waits for a map's packs; for a map without a list, for every pack but the idle and demand ones.
     * The hd pack, when there is one, is listed apart ("optional"): only a page set to HD fetches it.
     */
    private void writeIndex(File out, String fingerprint, List<Pack> packs, Pack hd, List<String> unlisted) throws IOException {
        TreeMap<String, String> maps = new TreeMap<>(manifest.maps);
        String mapDir = "cstrike/maps/";
        for (String f : unlisted) {
            if (f.startsWith(mapDir) && f.endsWith(".bsp") && f.indexOf('/', mapDir.length()) < 0) {
                maps.putIfAbsent(f.substring(mapDir.length(), f.length() - 4), "rest");
            }
        }
        StringBuilder sb = new StringBuilder("{\"fingerprint\":").append(Json.string(fingerprint))
                .append(",\"source\":").append(Json.string(manifest.source))
                .append(",\"start\":").append(list(manifest.start))
                .append(",\"late\":").append(list(manifest.late))
                .append(",\"idle\":").append(list(manifest.idle))
                .append(",\"demand\":").append(list(manifest.demand))
                .append(",\"maps\":{");
        boolean first = true;
        for (Map.Entry<String, String> m : maps.entrySet()) {
            sb.append(first ? "" : ",").append(Json.string(m.getKey())).append(':').append(Json.string(m.getValue()));
            first = false;
        }
        sb.append("},\"needs\":").append(listMap(manifest.needs))
                .append(",\"packs\":[");
        first = true;
        for (Pack p : packs) {
            packJson(sb.append(first ? "" : ","), p);
            first = false;
        }
        sb.append("],\"optional\":[");
        if (hd != null) {
            packJson(sb, hd);
        }
        sb.append("]}");
        Path tmp = new File(out, "index.json.tmp").toPath();
        Files.writeString(tmp, sb, StandardCharsets.UTF_8);
        Files.move(tmp, new File(out, "index.json").toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    /** A pack in index.json (readIndex reads these back). */
    private static void packJson(StringBuilder sb, Pack p) {
        sb.append("{\"name\":").append(Json.string(p.name))
                .append(",\"files\":").append(p.files).append(",\"raw\":").append(p.raw)
                .append(",\"size\":").append(p.size).append(",\"parts\":{");
        boolean firstPart = true;
        for (Map.Entry<String, Long> part : p.parts.entrySet()) {
            sb.append(firstPart ? "" : ",").append(Json.string(part.getKey())).append(':').append(part.getValue());
            firstPart = false;
        }
        sb.append("},\"sha\":{");
        firstPart = true;
        for (Map.Entry<String, String> h : p.shas.entrySet()) {
            sb.append(firstPart ? "" : ",").append(Json.string(h.getKey())).append(':').append(Json.string(h.getValue()));
            firstPart = false;
        }
        sb.append("}}");
    }

    private static final java.util.regex.Pattern INDEX_PACK = java.util.regex.Pattern.compile(
            "\\{\"name\":\"([^\"]+)\",\"files\":(\\d+),\"raw\":(\\d+),\"size\":\\d+,\"parts\":\\{([^}]*)\\}(?:,\"sha\":\\{([^}]*)\\})?\\}");
    private static final java.util.regex.Pattern INDEX_SHA = java.util.regex.Pattern.compile("\"([a-z_]+)\":\"([0-9a-f]+)\"");
    private static final java.util.regex.Pattern INDEX_PART = java.util.regex.Pattern.compile("\"([a-z_]+)\":(\\d+)");

    /** The packs an index.json (see writeIndex) lists, in its order (the optional hd pack last). */
    static List<Pack> readIndex(String json) {
        List<Pack> list = new ArrayList<>();
        var m = INDEX_PACK.matcher(json);
        while (m.find()) {
            Map<String, Long> parts = new LinkedHashMap<>();
            var pm = INDEX_PART.matcher(m.group(4));
            while (pm.find()) {
                parts.put(pm.group(1), Long.parseLong(pm.group(2)));
            }
            Map<String, String> shas = new LinkedHashMap<>();
            if (m.group(5) != null) {
                var hm = INDEX_SHA.matcher(m.group(5));
                while (hm.find()) {
                    shas.put(hm.group(1), hm.group(2));
                }
            }
            list.add(new Pack(m.group(1), Integer.parseInt(m.group(2)), Long.parseLong(m.group(3)), parts, shas));
        }
        return list;
    }

    private static String listMap(Map<String, List<String>> m) {
        StringBuilder sb = new StringBuilder("{");
        boolean first = true;
        for (Map.Entry<String, List<String>> e : m.entrySet()) {
            sb.append(first ? "" : ",").append(Json.string(e.getKey())).append(':').append(list(e.getValue()));
            first = false;
        }
        return sb.append('}').toString();
    }

    private static String list(List<String> items) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < items.size(); i++) {
            sb.append(i > 0 ? "," : "").append(Json.string(items.get(i)));
        }
        return sb.append(']').toString();
    }

    /** A child folder in any case, or null. */
    static File findChild(File dir, String name) {
        File[] kids = dir.listFiles();
        if (kids != null) {
            for (File k : kids) {
                if (k.isDirectory() && k.getName().equalsIgnoreCase(name)) {
                    return k;
                }
            }
        }
        return null;
    }

    static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (byte x : b) {
            sb.append(Character.forDigit((x >> 4) & 15, 16)).append(Character.forDigit(x & 15, 16));
        }
        return sb.toString();
    }
}
