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

import com.doom.common.GameplayOptions;
import com.doom.common.ISessionRunner;
import org.junit.Test;

import java.util.HashSet;
import java.util.Set;

import static com.doom.headless.MouselookEngineIT.get;
import static com.doom.headless.MouselookEngineIT.newConfigDir;
import static com.doom.headless.MouselookEngineIT.newRunner;
import static com.doom.headless.MouselookEngineIT.player;
import static com.doom.headless.MouselookEngineIT.waitTics;
import static com.doom.headless.MouselookEngineIT.wadPath;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

/**
 * Integration test: cheat codes typed on the keyboard, as the play page sends the keys (the keys
 * held after each press and release), in a real engine (the shareware DOOM1.WAD, E1M1). W and S
 * move as the arrows yet spell the cheats with S in them, and keys typed fast, overlapping and
 * all between two tics, still count in the order typed.
 *
 * <pre>
 *   cd headless-renderer
 *   mvn test -Dtest=CheatsEngineIT
 * </pre>
 */
public class CheatsEngineIT {

    private static final int CF_NOCLIP = 1, CF_GODMODE = 2;
    private static final int PW_STRENGTH = 1, WP_CHAINSAW = 7;

    /** Typed at a steady pace: each key held two tics, then let go for two. */
    private static void typeSteadily(ISessionRunner r, String text) throws Exception {
        for (char c : text.toUpperCase().toCharArray()) {
            r.updatePressedKeys(java.util.Collections.singleton((int) c));
            waitTics(r, 2);
            r.updatePressedKeys(new HashSet<>());
            waitTics(r, 2);
        }
        waitTics(r, 3);
    }

    /**
     * Typed fast: every message sent at once (well inside one tic), each key going down while the
     * last is still held (a doubled letter let go first, as a finger must).
     */
    private static void typeFast(ISessionRunner r, String text) throws Exception {
        Set<Integer> held = new HashSet<>();
        Integer last = null;
        for (char ch : text.toUpperCase().toCharArray()) {
            int c = ch;
            if (held.remove(c)) r.updatePressedKeys(new HashSet<>(held));
            held.add(c);
            r.updatePressedKeys(new HashSet<>(held));
            if (last != null && last != c && held.remove(last)) r.updatePressedKeys(new HashSet<>(held));
            last = c;
        }
        r.updatePressedKeys(new HashSet<>());
        waitTics(r, 5);
    }

    private static int cheats(ISessionRunner r) throws Exception {
        return (Integer) get(player(r, 0), "cheats");
    }

    private static String message(ISessionRunner r) throws Exception {
        return String.valueOf(get(player(r, 0), "message"));
    }

    private static int[] position(ISessionRunner r) throws Exception {
        Object mo = get(player(r, 0), "mo");
        return new int[] {(Integer) get(mo, "x"), (Integer) get(mo, "y")};
    }

    private static ISessionRunner start() throws Exception {
        String wad = wadPath();
        ISessionRunner r = newRunner();
        r.setGameplayOptions(new GameplayOptions(true, true));
        r.start(wad, newConfigDir("doom-it-cheats"), 640, 400, 1, 1, 2);
        waitTics(r, 35);
        return r;
    }

    @Test
    public void cheatsWithWOrSInThemWorkWhileWAndSMove() throws Exception {
        ISessionRunner r = start();
        try {
            typeSteadily(r, "idspispopd");
            assertTrue("IDSPISPOPD: no clipping", (cheats(r) & CF_NOCLIP) != 0);
            typeSteadily(r, "idspispopd");
            assertEquals("IDSPISPOPD again: clipping back", 0, cheats(r) & CF_NOCLIP);

            typeSteadily(r, "idbeholds");
            assertNotEquals("IDBEHOLDS: berserk", 0, ((int[]) get(player(r, 0), "powers"))[PW_STRENGTH]);

            typeSteadily(r, "idchoppers");
            assertTrue("IDCHOPPERS: the chainsaw", ((boolean[]) get(player(r, 0), "weaponowned"))[WP_CHAINSAW]);

            // W and S still move: forward and back again
            int[] p0 = position(r);
            r.updatePressedKeys(java.util.Collections.singleton(87));
            waitTics(r, 15);
            r.updatePressedKeys(new HashSet<>());
            waitTics(r, 15);
            int[] p1 = position(r);
            assertTrue("W moves", p0[0] != p1[0] || p0[1] != p1[1]);
            r.updatePressedKeys(java.util.Collections.singleton(83));
            waitTics(r, 15);
            r.updatePressedKeys(new HashSet<>());
            waitTics(r, 15);
            int[] p2 = position(r);
            assertTrue("S moves", p1[0] != p2[0] || p1[1] != p2[1]);
            double dot = (double) (p1[0] - p0[0]) * (p2[0] - p1[0]) + (double) (p1[1] - p0[1]) * (p2[1] - p1[1]);
            assertTrue("S moves the other way from W (" + java.util.Arrays.toString(p0) + " -> "
                    + java.util.Arrays.toString(p1) + " -> " + java.util.Arrays.toString(p2) + ")", dot < 0);
        } finally {
            r.stop();
        }
    }

    @Test
    public void cheatsTypedFastAllCount() throws Exception {
        ISessionRunner r = start();
        try {
            typeFast(r, "iddqd");
            assertTrue("IDDQD typed fast: god mode (" + message(r) + ")", (cheats(r) & CF_GODMODE) != 0);

            typeFast(r, "idkfa");
            boolean[] cards = (boolean[]) get(player(r, 0), "cards");
            for (int i = 0; i < cards.length; i++) assertTrue("IDKFA typed fast: key " + i, cards[i]);
            assertEquals("IDKFA typed fast: armor", 200, ((int[]) get(player(r, 0), "armorpoints"))[0]);

            typeFast(r, "idspispopd");
            assertTrue("IDSPISPOPD typed fast: no clipping", (cheats(r) & CF_NOCLIP) != 0);

            typeFast(r, "idclev13");
            waitTics(r, 35);
            int[] l = r.currentLevel();
            assertArrayEquals("IDCLEV13 typed fast: E1M3", new int[] {1, 3}, new int[] {l[0], l[1]});
        } finally {
            r.stop();
        }
    }
}
