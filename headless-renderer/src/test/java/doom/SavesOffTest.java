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

package doom;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** A match has no save folder, so it can't save (its saves would land in the gateway's working directory). */
public class SavesOffTest {

    @Test
    public void matchesWithoutASaveFolderCantSave() {
        assertTrue(DoomMain.savesOff(true, ""));
        assertTrue(DoomMain.savesOff(true, null));
        assertFalse(DoomMain.savesOff(true, "/games/abc/"));   // a netgame given a folder could
        assertFalse(DoomMain.savesOff(false, ""));             // single player: as vanilla
        assertFalse(DoomMain.savesOff(false, "/players/x/DOOM2/"));
    }
}
