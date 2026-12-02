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

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** A game's sockets and streams are a few: past them, the oldest is told to close. */
public class GameConnectionsTest {

    @Test
    public void aThousandForOneGameLeaveTheNewestFew() {
        GameConnections c = new GameConnections(3);
        AtomicInteger closedByLimit = new AtomicInteger();
        List<GameConnections.Handle> all = new ArrayList<>();
        for (int i = 0; i < 1000; i++) all.add(c.open("ws:game", closedByLimit::incrementAndGet));
        assertEquals(3, c.count("ws:game"));
        assertEquals(997, closedByLimit.get());
        for (int i = 0; i < 997; i++) assertTrue(all.get(i).evicted());
        for (int i = 997; i < 1000; i++) assertFalse(all.get(i).evicted());
        // An evicted connection's own close changes nothing; the newest ones' frees the game
        for (GameConnections.Handle h : all) h.close();
        assertEquals(0, c.count("ws:game"));
    }

    @Test
    public void eachGameAndKindCountsOnItsOwn() {
        GameConnections c = new GameConnections(2);
        GameConnections.Handle a = c.open("frames:a", null);
        GameConnections.Handle b = c.open("frames:b", null);
        GameConnections.Handle e = c.open("events:a", null);
        c.open("frames:a", null);
        assertFalse(a.evicted());
        c.open("frames:a", null);
        assertTrue(a.evicted());
        assertFalse(b.evicted());
        assertFalse(e.evicted());
        // A reload: the old page's stream closes, the new one opens; nothing is evicted
        GameConnections.Handle old = c.open("events:b", null);
        old.close();
        GameConnections.Handle fresh = c.open("events:b", null);
        assertFalse(fresh.evicted());
        assertEquals(1, c.count("events:b"));
    }
}
