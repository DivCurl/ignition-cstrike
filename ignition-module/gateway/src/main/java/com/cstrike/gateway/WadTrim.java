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

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Texture WADs cut down to what the maps use. A map takes the textures it doesn't carry itself
 * from the WADs its worldspawn names, and Half-Life's halflife.wad (38 MB, 3116 textures) is most
 * of a map's download while Counter-Strike's maps use 750 of its textures. The browser gets a copy
 * of each such WAD with only the textures one of the gateway's maps takes from it, so it works for
 * every map there; the match servers keep reading the full files (a dedicated server loads no
 * textures). A texture is kept in every WAD of the map's list that holds it, so the engine's search
 * order doesn't matter.
 *
 * <p>The engine's own WADs (decals, fonts, the menu's images) are never cut, nor WADs no map names.
 */
final class WadTrim {

    /** WADs the engine and the game open for themselves, not for a map's textures. */
    private static final Set<String> ENGINE = Set.of("cached.wad", "decals.wad", "fonts.wad", "gfx.wad",
            "spraypaint.wad", "tempdecal.wad");

    private WadTrim() {
    }

    /**
     * Which textures to keep in which WAD ("valve/halflife.wad" -> lower-case texture names), from
     * every map in cstrike/maps/ among these files (the pack builder's index). WADs absent from the
     * result are sent whole.
     */
    static Map<String, Set<String>> plan(Map<String, File> files) throws IOException {
        Map<String, Map<String, Lump>> dirs = new HashMap<>();
        Map<String, Set<String>> keep = new TreeMap<>();
        for (Map.Entry<String, File> e : files.entrySet()) {
            String f = e.getKey();
            if (!f.startsWith("cstrike/maps/") || !f.endsWith(".bsp") || f.indexOf('/', 13) >= 0) {
                continue;
            }
            Bsp bsp = Bsp.read(e.getValue());
            if (bsp == null) {
                continue;   // not a map this engine loads: its WADs stay whole if no other map names them
            }
            for (String wad : bsp.wads) {
                if (ENGINE.contains(wad)) {
                    continue;
                }
                for (String game : PackBuilder.GAMES) {
                    String rel = game + "/" + wad;
                    File w = files.get(rel);
                    if (w == null) {
                        continue;
                    }
                    Map<String, Lump> dir = dirs.computeIfAbsent(rel, k -> directory(w));
                    if (dir == null) {
                        continue;
                    }
                    Set<String> mine = keep.computeIfAbsent(rel, k -> new TreeSet<>());
                    for (String t : bsp.external) {
                        if (dir.containsKey(t)) {
                            mine.add(t);
                        }
                        // An animated or tiled texture's other frames (+0name, +aname, -0name...)
                        if (t.length() > 2 && (t.charAt(0) == '+' || t.charAt(0) == '-')) {
                            for (String n : dir.keySet()) {
                                if (n.length() == t.length() && n.charAt(0) == t.charAt(0) && n.substring(2).equals(t.substring(2))) {
                                    mine.add(n);
                                }
                            }
                        }
                    }
                }
            }
        }
        // A WAD that a map names but takes nothing from keeps its smallest texture: the engine
        // refuses a WAD without any, and complains
        for (Map.Entry<String, Set<String>> e : keep.entrySet()) {
            if (e.getValue().isEmpty()) {
                dirs.get(e.getKey()).values().stream().min((a, b) -> Integer.compare(a.size, b.size))
                        .ifPresent(l -> e.getValue().add(l.key));
            }
        }
        keep.keySet().removeIf(rel -> keep.get(rel).size() >= dirs.get(rel).size());   // uses it all: sent as it is
        return keep;
    }

    /** One lump of a WAD's directory. */
    private static final class Lump {
        final String key;
        final int offset, size;
        final byte[] entry;   // the 32-byte directory entry as it is

        Lump(String key, int offset, int size, byte[] entry) {
            this.key = key;
            this.offset = offset;
            this.size = size;
            this.entry = entry;
        }
    }

    /** A WAD's directory by lower-case lump name (the first of a name), or null if it isn't a WAD. */
    private static Map<String, Lump> directory(File wad) {
        try (RandomAccessFile f = new RandomAccessFile(wad, "r")) {
            byte[] head = new byte[12];
            f.readFully(head);
            ByteBuffer h = ByteBuffer.wrap(head).order(ByteOrder.LITTLE_ENDIAN);
            String magic = new String(head, 0, 4, StandardCharsets.ISO_8859_1);
            int count = h.getInt(4), ofs = h.getInt(8);
            if (!magic.equals("WAD3") && !magic.equals("WAD2") || count < 0 || count > 65535 || ofs < 12
                    || (long) ofs + 32L * count > f.length()) {
                return null;
            }
            byte[] info = new byte[32 * count];
            f.seek(ofs);
            f.readFully(info);
            ByteBuffer b = ByteBuffer.wrap(info).order(ByteOrder.LITTLE_ENDIAN);
            Map<String, Lump> dir = new LinkedHashMap<>();
            for (int k = 0; k < count; k++) {
                int filepos = b.getInt(32 * k), disksize = b.getInt(32 * k + 4);
                if (filepos < 0 || disksize < 0 || (long) filepos + disksize > f.length()) {
                    return null;
                }
                byte[] entry = new byte[32];
                System.arraycopy(info, 32 * k, entry, 0, 32);
                String key = cString(info, 32 * k + 16, 16).toLowerCase(Locale.ROOT);
                if (!dir.containsKey(key)) {   // a name twice: the engine finds one of them, the first here
                    dir.put(key, new Lump(key, filepos, disksize, entry));
                }
            }
            return dir;
        } catch (IOException e) {
            return null;
        }
    }

    /** The WAD with only these lumps (lower-case names), in their original order. */
    static byte[] write(File wad, Set<String> keep) throws IOException {
        Map<String, Lump> dir = directory(wad);
        if (dir == null) {
            return Files.readAllBytes(wad.toPath());
        }
        List<Lump> lumps = new ArrayList<>();
        long data = 0;
        for (Lump l : dir.values()) {
            if (keep.contains(l.key)) {
                lumps.add(l);
                data += l.size;
            }
        }
        ByteBuffer out = ByteBuffer.allocate(Math.toIntExact(12 + data + 32L * lumps.size())).order(ByteOrder.LITTLE_ENDIAN);
        try (RandomAccessFile f = new RandomAccessFile(wad, "r")) {
            byte[] magic = new byte[4];
            f.readFully(magic);
            out.put(magic).putInt(lumps.size()).putInt(Math.toIntExact(12 + data));
            int[] at = new int[lumps.size()];
            for (int k = 0; k < lumps.size(); k++) {
                Lump l = lumps.get(k);
                byte[] buf = new byte[l.size];
                f.seek(l.offset);
                f.readFully(buf);
                at[k] = out.position();
                out.put(buf);
            }
            for (int k = 0; k < lumps.size(); k++) {
                ByteBuffer entry = ByteBuffer.wrap(lumps.get(k).entry.clone()).order(ByteOrder.LITTLE_ENDIAN);
                entry.putInt(0, at[k]);
                out.put(entry.array());
            }
        }
        return out.array();
    }

    /** What a map's BSP (version 30) asks of WADs: the names in its worldspawn's "wad", the textures it doesn't carry. */
    private static final class Bsp {
        final List<String> wads = new ArrayList<>();
        final Set<String> external = new TreeSet<>();

        static Bsp read(File file) throws IOException {
            byte[] b = Files.readAllBytes(file.toPath());
            if (b.length < 124) {
                return null;
            }
            ByteBuffer bb = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN);
            if (bb.getInt(0) != 30) {
                return null;
            }
            int entOfs = bb.getInt(4), entLen = bb.getInt(8), texOfs = bb.getInt(4 + 8 * 2), texLen = bb.getInt(8 + 8 * 2);
            if (entOfs < 0 || entLen < 0 || (long) entOfs + entLen > b.length || texOfs < 0 || texLen < 4
                    || (long) texOfs + texLen > b.length) {
                return null;
            }
            Bsp bsp = new Bsp();
            // worldspawn is the first entity: "wad" "\path\halflife.wad;\path\cs_dust.wad"
            String ents = new String(b, entOfs, entLen, StandardCharsets.ISO_8859_1);
            int end = ents.indexOf('}');
            String world = end < 0 ? ents : ents.substring(0, end);
            var m = java.util.regex.Pattern.compile("\"wad\"\\s*\"([^\"]*)\"").matcher(world);
            if (m.find()) {
                for (String w : m.group(1).split(";")) {
                    String n = w.strip().replace('\\', '/');
                    n = n.substring(n.lastIndexOf('/') + 1).toLowerCase(Locale.ROOT);
                    if (!n.isEmpty() && !bsp.wads.contains(n)) {
                        bsp.wads.add(n);
                    }
                }
            }
            int count = bb.getInt(texOfs);
            if (count < 0 || 4L + 4L * count > texLen) {
                return null;
            }
            for (int k = 0; k < count; k++) {
                int o = bb.getInt(texOfs + 4 + 4 * k);
                if (o < 0 || (long) o + 40 > texLen) {
                    continue;
                }
                int at = texOfs + o;
                if (bb.getInt(at + 24) == 0) {   // no pixel data: the texture comes from a WAD
                    bsp.external.add(cString(b, at, 16).toLowerCase(Locale.ROOT));
                }
            }
            return bsp;
        }
    }

    private static String cString(byte[] b, int at, int max) {
        int n = 0;
        while (n < max && b[at + n] != 0) {
            n++;
        }
        return new String(b, at, n, StandardCharsets.ISO_8859_1);
    }
}
