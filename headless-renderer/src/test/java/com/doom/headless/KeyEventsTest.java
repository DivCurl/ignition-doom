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

package com.doom.headless;

import doom.event_t;
import doom.evtype_t;
import g.Signals.ScanCode;
import org.junit.Test;

import java.lang.reflect.Field;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * The browser's keys as engine events: W and S move as the arrows but still type their letters
 * (the cheat codes read the character, as Chocolate Doom's data2), and every press and release
 * reaches the engine in the order typed, however fast. CheatsEngineIT types the cheats in a real
 * engine.
 */
public class KeyEventsTest {

    private static int typed(event_t ev) {
        int[] c = {-1};
        ev.withKeyAsciiChar(ch -> c[0] = ch);
        return c[0];
    }

    @Test
    public void wAndSMoveAsTheArrowsAndTypeTheirLetters() {
        event_t w = SessionRunner.keyEvent(87, true, false);
        assertTrue("W down acts as the up arrow", w.isKey(ScanCode.SC_UP, evtype_t.ev_keydown));
        assertEquals("W types w", 'w', typed(w));
        event_t s = SessionRunner.keyEvent(83, false, false);
        assertTrue("S up acts as the down arrow", s.isKey(ScanCode.SC_DOWN, evtype_t.ev_keyup));
        assertEquals("S types s", 's', typed(s));
        // While a save's name is typed they are plain letters
        assertTrue(SessionRunner.keyEvent(87, true, true).isKey(ScanCode.SC_W, evtype_t.ev_keydown));
        assertTrue(SessionRunner.keyEvent(83, true, true).isKey(ScanCode.SC_S, evtype_t.ev_keydown));
        // Other keys as before: A strafes and types a, the arrows type nothing a cheat reads
        assertEquals('a', typed(SessionRunner.keyEvent(65, true, false)));
        assertEquals('k', typed(SessionRunner.keyEvent(75, true, false)));
        assertTrue(SessionRunner.keyEvent(38, true, false).isKey(ScanCode.SC_UP, evtype_t.ev_keydown));
    }

    @SuppressWarnings("unchecked")
    private static List<String> queued(SessionRunner r) throws Exception {
        Field f = SessionRunner.class.getDeclaredField("keyChanges");
        f.setAccessible(true);
        List<String> out = new ArrayList<>();
        for (int[] c : (ArrayDeque<int[]>) f.get(r)) out.add((char) c[0] + (c[1] == 1 ? "+" : "-"));
        return out;
    }

    private static void send(SessionRunner r, Integer... keys) {
        r.updatePressedKeys(new HashSet<>(Arrays.asList(keys)));
    }

    @Test
    public void fastTypingKeepsEveryPressInOrder() throws Exception {
        SessionRunner r = new SessionRunner();
        // "IDDQD" typed fast, keys overlapping, all between two tics: each message is the keys held
        send(r, 73);          // I
        send(r, 73, 68);      // D, I still held
        send(r, 68);          // I up
        send(r);              // D up
        send(r, 68);          // D again
        send(r, 68, 81);      // Q
        send(r, 81);
        send(r, 81, 68);      // D
        send(r, 68);
        send(r);
        assertEquals(Arrays.asList("I+", "D+", "I-", "D-", "D+", "Q+", "D-", "D+", "Q-", "D-"), queued(r));
    }

    @Test
    public void keysTheGameDoesNotUseAreLeftOut() throws Exception {
        SessionRunner r = new SessionRunner();
        send(r, 73, 999, 91);   // I, an unknown code, the Windows key
        send(r);
        assertEquals(Arrays.asList("I+", "I-"), queued(r));
    }
}
