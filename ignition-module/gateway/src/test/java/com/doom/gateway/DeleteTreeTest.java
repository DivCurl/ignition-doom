/*
 * Copyright (C) 2026 Mike Dillmann (DivCurl)
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */
package com.doom.gateway;

import org.junit.Assume;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

/** Cleaning up a game's folders never follows a link out of them. */
public class DeleteTreeTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private static void link(Path link, Path target) throws IOException {
        try {
            Files.createSymbolicLink(link, target);
        } catch (IOException | UnsupportedOperationException e) {
            Assume.assumeNoException("symbolic links need a privilege here", e);
        }
    }

    @Test
    public void aLinkedFolderIsDeletedNotFollowed() throws Exception {
        Path outside = tmp.newFolder("gateway-owned").toPath();
        Path keep = Files.write(outside.resolve("keep.txt"), new byte[] {1});
        Path game = tmp.newFolder("doom-session-x").toPath();
        Files.write(game.resolve("config.cfg"), new byte[] {2});
        link(game.resolve("sub"), outside);

        DoomSession.deleteTree(game.toFile());
        assertFalse(Files.exists(game));
        assertTrue(Files.exists(keep));
    }

    @Test
    public void aFolderThatIsALinkLosesOnlyTheLink() throws Exception {
        Path outside = tmp.newFolder("gateway-owned").toPath();
        Path keep = Files.write(outside.resolve("keep.txt"), new byte[] {1});
        Path planted = tmp.getRoot().toPath().resolve("doom-session-planted");
        link(planted, outside);

        DoomSession.deleteTree(planted.toFile());
        assertFalse(Files.exists(planted, java.nio.file.LinkOption.NOFOLLOW_LINKS));
        assertTrue(Files.exists(keep));
    }

    @Test
    public void tempFoldersHaveNamesTheGatewayChooses() throws Exception {
        String old = System.getProperty("java.io.tmpdir");
        System.setProperty("java.io.tmpdir", tmp.newFolder("t").getAbsolutePath());
        try {
            File a = DoomSession.newTempDir("doom-session-");
            File b = DoomSession.newTempDir("doom-session-");
            assertTrue(a.isDirectory() && a.getName().startsWith("doom-session-"));
            assertNotEquals(a, b);
        } finally {
            System.setProperty("java.io.tmpdir", old);
        }
    }
}
