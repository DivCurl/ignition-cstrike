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

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/**
 * The module uses installed game code only when it's this build's own, or the same source built
 * elsewhere (its own list, with the build's source hash, and files that match it).
 */
public class GameCodeTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private static final byte[] CLIENT = "client built here".getBytes(StandardCharsets.UTF_8);
    private static final byte[] SERVER = "server built here".getBytes(StandardCharsets.UTF_8);
    private static final byte[] CLIENT2 = "client built on another machine".getBytes(StandardCharsets.UTF_8);
    private static final byte[] SERVER2 = "server built on another machine".getBytes(StandardCharsets.UTF_8);

    private static Properties list(String source, byte[] client, byte[] server) {
        Properties p = new Properties();
        p.setProperty("client.wasm", client.length + " " + GameCode.sha256(client));
        p.setProperty("cs.so", server.length + " " + GameCode.sha256(server));
        if (source != null) {
            p.setProperty("source", source);
        }
        return p;
    }

    private Path install(byte[] client, byte[] server, Properties own) throws IOException {
        Path data = tmp.newFolder().toPath();
        Path dir = Files.createDirectories(data.resolve(GameCode.FOLDER));
        if (client != null) {
            Files.write(dir.resolve("client.wasm"), client);
        }
        if (server != null) {
            Files.write(dir.resolve("cs.so"), server);
        }
        if (own != null) {
            try (java.io.OutputStream out = Files.newOutputStream(dir.resolve(GameCode.LIST))) {
                own.store(out, null);
            }
        }
        return data;
    }

    @Test
    public void thisBuildsOwnFilesAreUsed() throws IOException {
        GameCode g = new GameCode(install(CLIENT, SERVER, null), list("abc", CLIENT, SERVER));
        assertNull(g.check());
        assertArrayEquals(CLIENT, g.file("client.wasm"));
        assertTrue(g.has("cs.so"));
        assertEquals(2, g.names().size());   // the source hash isn't a file
    }

    @Test
    public void theSameSourceBuiltElsewhereIsUsed() throws IOException {
        GameCode g = new GameCode(install(CLIENT2, SERVER2, list("abc", CLIENT2, SERVER2)), list("abc", CLIENT, SERVER));
        assertNull(g.check());
        assertArrayEquals(SERVER2, g.file("cs.so"));
    }

    @Test
    public void anotherSourceIsRefused() throws IOException {
        GameCode g = new GameCode(install(CLIENT2, SERVER2, list("def", CLIENT2, SERVER2)), list("abc", CLIENT, SERVER));
        assertTrue(g.check(), g.check().contains("another version"));
        assertNull(g.file("cs.so"));
    }

    @Test
    public void filesWithoutTheirOwnListAreRefused() throws IOException {
        GameCode g = new GameCode(install(CLIENT2, SERVER2, null), list("abc", CLIENT, SERVER));
        assertTrue(g.check().contains("another version"));
    }

    @Test
    public void aFileChangedAfterItsListWasWrittenIsRefused() throws IOException {
        GameCode g = new GameCode(install(CLIENT2, SERVER, list("abc", CLIENT2, SERVER2)), list("abc", CLIENT, SERVER));
        assertTrue(g.check().contains("its own list"));
        assertNull(g.file("client.wasm"));
    }

    @Test
    public void missingAndPartialGameCodeIsReported() throws IOException {
        assertTrue(new GameCode(install(null, null, null), list("abc", CLIENT, SERVER)).check().startsWith("No game code"));
        assertTrue(new GameCode(install(CLIENT, null, null), list("abc", CLIENT, SERVER)).check().contains("incomplete"));
    }

    @Test
    public void aBuildWithoutAListUsesNothing() throws IOException {
        GameCode g = new GameCode(install(CLIENT, SERVER, null), null);
        assertTrue(g.check().contains("without its game code list"));
        assertNull(g.file("client.wasm"));
    }

    @Test
    public void matchingGameCodeIsKeptUntilRestart() throws IOException {
        Path data = install(CLIENT, SERVER, null);
        GameCode g = new GameCode(data, list("abc", CLIENT, SERVER));
        assertNull(g.check());
        Files.delete(data.resolve(GameCode.FOLDER).resolve("cs.so"));
        assertNull(g.check());
        assertArrayEquals(SERVER, g.file("cs.so"));
    }
}
