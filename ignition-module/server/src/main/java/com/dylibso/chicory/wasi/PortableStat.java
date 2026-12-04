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

package com.dylibso.chicory.wasi;

import com.dylibso.chicory.runtime.HostFunction;
import com.dylibso.chicory.runtime.Memory;
import com.dylibso.chicory.wasm.types.ValType;

import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * WASI's file status calls ({@code fd_filestat_get}, {@code path_filestat_get},
 * {@code fd_readdir}) from basic file attributes, which every operating system has. Chicory's own
 * read the "unix" attribute view, which Windows lacks (gateways run on Windows too). In Chicory's
 * package for its descriptor table (package-private); the rest of WASI stays Chicory's.
 */
public final class PortableStat {

    private final Descriptors descriptors;

    private PortableStat(WasiPreview1 wasi) {
        try {
            Field f = WasiPreview1.class.getDeclaredField("descriptors");
            f.setAccessible(true);
            descriptors = (Descriptors) f.get(wasi);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Chicory's WASI changed: no descriptor table", e);
        }
    }

    /** WASI's functions for this instance, with the three file status calls replaced. */
    public static List<HostFunction> functions(WasiPreview1 wasi) {
        PortableStat p = new PortableStat(wasi);
        List<HostFunction> out = new ArrayList<>();
        for (HostFunction h : wasi.toHostFunctions()) {
            switch (h.name()) {
                case "fd_filestat_get":
                    out.add(new HostFunction(h.module(), h.name(), h.paramTypes(), h.returnTypes(),
                            (inst, a) -> new long[] {p.fdFilestatGet(inst.memory(), (int) a[0], (int) a[1])}));
                    break;
                case "path_filestat_get":
                    out.add(new HostFunction(h.module(), h.name(), h.paramTypes(), h.returnTypes(),
                            (inst, a) -> new long[] {p.pathFilestatGet(inst.memory(), (int) a[0], (int) a[1],
                                    inst.memory().readString((int) a[2], (int) a[3]), (int) a[4])}));
                    break;
                case "fd_readdir":
                    out.add(new HostFunction(h.module(), h.name(), h.paramTypes(), h.returnTypes(),
                            (inst, a) -> new long[] {p.fdReaddir(inst.memory(), (int) a[0], (int) a[1], (int) a[2], a[3], (int) a[4])}));
                    break;
                default:
                    out.add(h);
            }
        }
        return out;
    }

    private static int errno(WasiErrno e) {
        return e.value();
    }

    int fdFilestatGet(Memory memory, int fd, int buf) {
        Descriptors.Descriptor d = descriptors.get(fd);
        if (d == null) {
            return errno(WasiErrno.EBADF);
        }
        if (d instanceof Descriptors.InStream || d instanceof Descriptors.OutStream) {
            writeStat(memory, buf, WasiFileType.CHARACTER_DEVICE, 0, 0);
            return errno(WasiErrno.ESUCCESS);
        }
        Path path = d instanceof Descriptors.OpenFile ? ((Descriptors.OpenFile) d).path()
                : d instanceof Descriptors.Directory ? ((Descriptors.Directory) d).path() : null;
        return path == null ? errno(WasiErrno.EBADF) : stat(memory, buf, path, true);
    }

    int pathFilestatGet(Memory memory, int dirFd, int lookupFlags, String rel, int buf) {
        Descriptors.Descriptor d = descriptors.get(dirFd);
        if (d == null) {
            return errno(WasiErrno.EBADF);
        }
        if (!(d instanceof Descriptors.Directory)) {
            return errno(WasiErrno.ENOTDIR);
        }
        Path dir = ((Descriptors.Directory) d).path();
        Path path = resolve(dir, rel);
        if (path == null) {
            return errno(WasiErrno.EACCES);
        }
        return stat(memory, buf, path, (lookupFlags & 1) != 0);   // LOOKUP_SYMLINK_FOLLOW
    }

    /** A path inside a directory; null when it would leave it ("..", absolute paths). */
    static Path resolve(Path dir, String rel) {
        if (rel.startsWith("/")) {
            return null;
        }
        Path p = dir.resolve(rel).normalize();
        return p.startsWith(dir.normalize()) ? p : null;
    }

    private int stat(Memory memory, int buf, Path path, boolean follow) {
        try {
            BasicFileAttributes a = follow ? Files.readAttributes(path, BasicFileAttributes.class)
                    : Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            WasiFileType type = a.isDirectory() ? WasiFileType.DIRECTORY : a.isSymbolicLink() ? WasiFileType.SYMBOLIC_LINK
                    : a.isRegularFile() ? WasiFileType.REGULAR_FILE : WasiFileType.UNKNOWN;
            writeStat(memory, buf, type, a.size(), a.lastModifiedTime().toMillis() * 1_000_000L);
            memory.writeLong(buf + 40, a.lastAccessTime().toMillis() * 1_000_000L);
            memory.writeLong(buf + 56, a.creationTime().toMillis() * 1_000_000L);
            return errno(WasiErrno.ESUCCESS);
        } catch (NoSuchFileException e) {
            return errno(WasiErrno.ENOENT);
        } catch (IOException e) {
            return errno(WasiErrno.EIO);
        }
    }

    /** filestat: dev, ino, filetype (u8), nlink, size, atim, mtim, ctim; 64 bytes. */
    private static void writeStat(Memory memory, int buf, WasiFileType type, long size, long mtime) {
        memory.writeLong(buf, 0);
        memory.writeLong(buf + 8, 0);
        memory.writeLong(buf + 16, 0);
        memory.writeByte(buf + 16, (byte) type.value());
        memory.writeLong(buf + 24, 1);
        memory.writeLong(buf + 32, size);
        memory.writeLong(buf + 40, mtime);
        memory.writeLong(buf + 48, mtime);
        memory.writeLong(buf + 56, mtime);
    }

    /**
     * A directory's entries from a cookie (the index of the next entry): ".", "..", then the
     * names in order. dirent: d_next (u64), d_ino (u64), d_namlen (u32), d_type (u8), 24 bytes,
     * then the name; the last entry may be cut off (the caller reads again from its cookie).
     */
    int fdReaddir(Memory memory, int fd, int buf, int bufLen, long cookie, int bufUsedPtr) {
        Descriptors.Descriptor d = descriptors.get(fd);
        if (d == null) {
            return errno(WasiErrno.EBADF);
        }
        if (!(d instanceof Descriptors.Directory)) {
            return errno(WasiErrno.ENOTDIR);
        }
        Path dir = ((Descriptors.Directory) d).path();
        List<String> names = new ArrayList<>();
        names.add(".");
        names.add("..");
        try (Stream<Path> s = Files.list(dir)) {
            names.addAll(s.map(p -> p.getFileName().toString()).sorted().collect(Collectors.toList()));
        } catch (IOException e) {
            return errno(WasiErrno.EIO);
        }
        int used = 0;
        for (long i = cookie; i < names.size() && used < bufLen; i++) {
            String name = names.get((int) i);
            byte[] n = name.getBytes(StandardCharsets.UTF_8);
            WasiFileType type = WasiFileType.DIRECTORY;
            if (i >= 2) {
                Path p = dir.resolve(name);
                type = Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS) ? WasiFileType.DIRECTORY
                        : Files.isSymbolicLink(p) ? WasiFileType.SYMBOLIC_LINK : WasiFileType.REGULAR_FILE;
            }
            byte[] entry = new byte[24 + n.length];
            putLong(entry, 0, i + 1);
            putLong(entry, 8, 0);
            putInt(entry, 16, n.length);
            entry[20] = (byte) type.value();
            System.arraycopy(n, 0, entry, 24, n.length);
            int take = Math.min(entry.length, bufLen - used);
            memory.write(buf + used, entry, 0, take);
            used += take;
        }
        memory.writeI32(bufUsedPtr, used);
        return errno(WasiErrno.ESUCCESS);
    }

    private static void putLong(byte[] b, int off, long v) {
        for (int i = 0; i < 8; i++) {
            b[off + i] = (byte) (v >>> (8 * i));
        }
    }

    private static void putInt(byte[] b, int off, int v) {
        for (int i = 0; i < 4; i++) {
            b[off + i] = (byte) (v >>> (8 * i));
        }
    }
}
