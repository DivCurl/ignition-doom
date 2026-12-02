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

import org.junit.Test;

import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** Refused joins keep nothing; a player id stays its browser's. */
public class MatchJoinTest {

    @Test
    public void refusedJoinsLeaveNoPlayerEntries() {
        MatchSession m = new MatchSession("ABCDEF", "DOOM2.WAD", 2, null);
        try {
            assertEquals(0, m.join("p1", "browserA"));
            assertEquals(0, m.join("p1", "browserA"));   // a reload: the same slot
            assertEquals(MatchSession.NOT_YOURS, m.join("p1", "browserB"));
            assertEquals(1, m.join("p2", "browserB"));   // full: its engines start (none here)
            for (int i = 0; i < 1000; i++) {
                assertEquals(-1, m.join(UUID.randomUUID().toString(), "browser" + i));
            }
            assertEquals(2, m.claimedPlayers());
            assertTrue(m.isPlayersBrowser("p1", "browserA"));
            assertFalse(m.isPlayersBrowser("p1", "browserB"));
        } finally {
            m.stop();
        }
    }

    @Test
    public void aLobbyHoldsASlotForEachPlayer() {
        MatchSession m = new MatchSession("LOBBY", "DOOM2.WAD", 4, null);
        assertEquals(4, m.countHeldEngines());
        m.stop();
        assertEquals(0, m.countHeldEngines());
    }
}
