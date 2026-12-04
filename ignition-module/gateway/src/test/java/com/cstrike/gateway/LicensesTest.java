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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.io.InputStream;
import java.net.URL;
import java.util.Arrays;
import java.util.Set;
import java.util.TreeSet;
import org.junit.Test;

/**
 * The license texts the module serves: every one the licenses page lists is in the build, and the
 * build has none the page doesn't list (a text for something the module no longer carries). The
 * build fails here rather than ship a licenses page with a text missing.
 */
public class LicensesTest {

    @Test
    public void everyListedTextIsInTheBuild() throws Exception {
        for (String[] l : Pages.LICENSES) {
            try (InputStream in = Pages.class.getResourceAsStream("/licenses/" + l[0])) {
                assertNotNull("licenses/" + l[0] + " is listed on the licenses page but missing from the build", in);
                assertTrue("licenses/" + l[0] + " is empty", in.readAllBytes().length > 100);
            }
        }
    }

    @Test
    public void everyTextInTheBuildIsListed() throws Exception {
        URL dir = Pages.class.getResource("/licenses/");
        assertNotNull("no licenses/ folder in the build", dir);
        Set<String> inBuild = new TreeSet<>(Arrays.asList(new File(dir.toURI()).list()));
        Set<String> listed = new TreeSet<>();
        for (String[] l : Pages.LICENSES) {
            listed.add(l[0]);
        }
        assertEquals("the license texts in the build and the ones the licenses page lists", listed, inBuild);
    }

    @Test
    public void theNoticesAreThere() throws Exception {
        assertContains("third-party.txt", "Mbed TLS");
        assertContains("xash3d-fwgs.txt", "StudioModelRenderer.cpp");
    }

    /** The game code isn't in the module: its texts go into its own download (gamecode/licenses/). */
    @Test
    public void theGameCodesTextsAreInItsDownloadNotTheModule() throws Exception {
        for (String name : new String[] {"cs16-client.txt", "regamedll.txt", "mainui.txt"}) {
            assertNull("licenses/" + name + " is in the module, which doesn't carry the game code",
                    Pages.class.getResource("/licenses/" + name));
        }
        java.nio.file.Path dir = java.nio.file.Path.of("..", "..", "gamecode", "licenses");
        assertGameText(dir, "regamedll.txt", "ReGameDLL_CS Contributors");
        assertGameText(dir, "cs16-client.txt", "Flying With Gauss");
        assertGameText(dir, "cs16-client.txt", "Half Life 1 SDK LICENSE");
        assertGameText(dir, "gpl-2.0.txt", "GNU GENERAL PUBLIC LICENSE");
        assertGameText(dir, "third-party.txt", "MiniUTL");
        assertGameText(dir, "third-party.txt", "stb_truetype");
        assertGameText(dir, "mainui.txt", "interface.cpp");
    }

    private static void assertGameText(java.nio.file.Path dir, String name, String text) throws Exception {
        java.nio.file.Path p = dir.resolve(name);
        assertTrue("gamecode/licenses/" + name + " is missing (scripts/lib/collect-licenses.py)", java.nio.file.Files.isRegularFile(p));
        assertTrue("gamecode/licenses/" + name + " lacks \"" + text + "\"", java.nio.file.Files.readString(p).contains(text));
    }

    private static void assertContains(String name, String text) throws Exception {
        try (InputStream in = Pages.class.getResourceAsStream("/licenses/" + name)) {
            assertNotNull(name, in);
            assertTrue(name + " lacks \"" + text + "\"", new String(in.readAllBytes(), "UTF-8").contains(text));
        }
    }
}
