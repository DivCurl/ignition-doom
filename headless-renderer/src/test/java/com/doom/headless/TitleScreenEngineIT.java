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

import java.util.Collections;
import java.util.HashSet;

import static com.doom.headless.MouselookEngineIT.get;
import static com.doom.headless.MouselookEngineIT.newConfigDir;
import static com.doom.headless.MouselookEngineIT.newRunner;
import static com.doom.headless.MouselookEngineIT.waitTics;
import static com.doom.headless.MouselookEngineIT.wadPath;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

/**
 * Integration test: a game started on the title screen (the start page's default level) in a real
 * engine (the shareware DOOM1.WAD). The title screen's attract demo plays a level and returns to
 * the title when it ends; that isn't the player's game, so the session must not end with it. A
 * game started from the menu (New Game) and then ended (Options, End Game, Y) still ends it, so
 * the play page shows "Game closed".
 *
 * <pre>
 *   cd headless-renderer
 *   mvn test -Dtest=TitleScreenEngineIT
 * </pre>
 * Takes about three minutes: the first demo plays through (about two and a half).
 */
public class TitleScreenEngineIT {

    private static final int ESC = 27, ENTER = 13, DOWN = 40, Y = 89;

    private static Object dm(ISessionRunner r) throws Exception {
        return get(r, "doomMain");
    }

    private static String gamestate(ISessionRunner r) throws Exception {
        return String.valueOf(get(dm(r), "gamestate"));
    }

    private static boolean flag(ISessionRunner r, String name) throws Exception {
        return (Boolean) get(dm(r), name);
    }

    /** A key pressed and let go, as the play page sends it, with a few tics for the menu. */
    private static void press(ISessionRunner r, int key) throws Exception {
        r.updatePressedKeys(Collections.singleton(key));
        waitTics(r, 3);
        r.updatePressedKeys(new HashSet<>());
        waitTics(r, 6);
    }

    private static void assertStillPlaying(ISessionRunner r, String when) {
        assertNotEquals(when + ": the session ended", "GAME_ENDED", r.getCurrentFrame());
        assertTrue(when + ": the engine stopped", r.isRunning());
    }

    @Test
    public void theTitleScreensDemoNeverEndsTheSessionButEndGameDoes() throws Exception {
        String wad = wadPath();
        ISessionRunner r = newRunner();
        r.setGameplayOptions(new GameplayOptions(true, true));
        r.start(wad, newConfigDir("doom-it-title"), 640, 400, 0, 0, 2);
        try {
            // The attract demo: a level played back, then the title again
            boolean demoLevel = false, titleAfterDemo = false;
            long deadline = System.currentTimeMillis() + 240_000;
            while (!titleAfterDemo && System.currentTimeMillis() < deadline) {
                String gs = gamestate(r);
                if ("GS_LEVEL".equals(gs) && flag(r, "demoplayback")) demoLevel = true;
                else if (demoLevel && "GS_DEMOSCREEN".equals(gs)) titleAfterDemo = true;
                assertStillPlaying(r, "on the title screen (" + gs + ")");
                Thread.sleep(50);
            }
            assertTrue("the attract demo played a level", demoLevel);
            assertTrue("the title came back after the demo", titleAfterDemo);
            waitTics(r, 70);
            assertStillPlaying(r, "after the attract demo ended");

            // New Game from the menu: episode 1, Hurt Me Plenty
            press(r, ESC);
            press(r, ENTER);
            press(r, ENTER);
            press(r, ENTER);
            deadline = System.currentTimeMillis() + 10_000;
            while (!("GS_LEVEL".equals(gamestate(r)) && flag(r, "usergame") && !flag(r, "demoplayback"))
                    && System.currentTimeMillis() < deadline) {
                Thread.sleep(20);
            }
            assertEquals("New Game starts a level", "GS_LEVEL", gamestate(r));
            assertTrue("the player's own game", flag(r, "usergame") && !flag(r, "demoplayback"));
            waitTics(r, 35);
            assertStillPlaying(r, "in the player's game");

            // End Game: Options, End Game, Y
            press(r, ESC);
            press(r, DOWN);
            press(r, ENTER);
            press(r, ENTER);
            press(r, Y);
            deadline = System.currentTimeMillis() + 5_000;
            while (!"GAME_ENDED".equals(r.getCurrentFrame()) && System.currentTimeMillis() < deadline) {
                Thread.sleep(20);
            }
            assertEquals("End Game ends the session", "GAME_ENDED", r.getCurrentFrame());
        } finally {
            r.stop();
        }
    }
}
