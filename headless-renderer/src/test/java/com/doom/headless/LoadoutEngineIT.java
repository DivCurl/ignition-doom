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

import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;

import static com.doom.headless.MouselookEngineIT.get;
import static com.doom.headless.MouselookEngineIT.newConfigDir;
import static com.doom.headless.MouselookEngineIT.newRunner;
import static com.doom.headless.MouselookEngineIT.player;
import static com.doom.headless.MouselookEngineIT.waitTics;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

/**
 * Integration test: the Single Player option "Start with Full Health, Armor and Weapons" in real
 * engines. Doom's IDFA (the weapons the game has, every ammo at its maximum, 200 blue armor, no
 * keys) plus 100 health, as the new game's first level begins and again each time the player is
 * reborn there; never on a loaded save, a second new game, or with the option off. And the
 * inventory between levels, as vanilla's G_DoLoadLevel: finishing a level keeps weapons, ammo,
 * health and armor (G_PlayerFinishLevel takes keys and powers), dying is a pistol start, and a new
 * game starts fresh.
 *
 * <p>Uses the IWADs in assets/iwads (the shareware DOOM1.WAD is in the repository; DOOM.WAD and
 * DOOM2.WAD are skipped when absent). Run after building:
 * <pre>
 *   cd headless-renderer
 *   mvn test -Dtest=LoadoutEngineIT
 * </pre>
 */
public class LoadoutEngineIT {

    // weapontype_t's order: fist, pistol, shotgun, chaingun, missile, plasma, bfg, chainsaw, supershotgun
    private static final boolean[] SHAREWARE = {true, true, true, true, true, false, false, true, false};
    private static final boolean[] REGISTERED = {true, true, true, true, true, true, true, true, false};
    private static final boolean[] DOOM2 = {true, true, true, true, true, true, true, true, true};
    private static final boolean[] PISTOL_START = {true, true, false, false, false, false, false, false, false};
    private static final int PST_REBORN = 2;

    private static String wad(String name) throws Exception {
        File f = new File("../assets/iwads/" + name);
        assumeTrue(name + " not found at " + f.getAbsolutePath(), f.isFile());
        return f.getCanonicalPath();
    }

    private static ISessionRunner start(String wad, int ep, int map, int skill, boolean loadout, String saveDir) throws Exception {
        ISessionRunner r = newRunner();
        r.setGameplayOptions(new GameplayOptions(true, true, loadout));
        if (saveDir != null) r.setSaveDir(saveDir);
        r.start(wad, newConfigDir("doom-it-loadout"), 640, 400, ep, map, skill);
        waitTics(r, 35);
        return r;
    }

    private static Object me(ISessionRunner r) throws Exception {
        return player(r, 0);
    }

    private static int armor(ISessionRunner r) throws Exception {
        return ((int[]) get(me(r), "armorpoints"))[0];
    }

    private static boolean[] owned(ISessionRunner r) throws Exception {
        return ((boolean[]) get(me(r), "weaponowned")).clone();
    }

    private static int[] level(ISessionRunner r) {
        int[] l = r.currentLevel();
        return new int[] {l[0], l[1]};
    }

    /** The full loadout: IDFA's arsenal for this game, ammo at its maxima, 200 blue armor, 100 health, no keys. */
    private static void assertLoadout(String what, ISessionRunner r, boolean[] weapons) throws Exception {
        Object p = me(r);
        assertEquals(what + ": armor", 200, armor(r));
        assertEquals(what + ": blue armor", 2, (int) (Integer) get(p, "armortype"));
        assertEquals(what + ": health", 100, ((int[]) get(p, "health"))[0]);
        assertEquals(what + ": body health", 100, (int) (Integer) get(get(p, "mo"), "health"));
        assertArrayEquals(what + ": weapons", weapons, owned(r));
        assertArrayEquals(what + ": ammo at its maxima", (int[]) get(p, "maxammo"), (int[]) get(p, "ammo"));
        for (boolean card : (boolean[]) get(p, "cards")) assertFalse(what + ": no keys", card);
        assertFalse(what + ": no cheat message", String.valueOf(get(p, "message")).contains("Added"));
    }

    private static void assertPistolStart(String what, ISessionRunner r) throws Exception {
        assertEquals(what + ": no armor", 0, armor(r));
        assertEquals(what + ": health", 100, ((int[]) get(me(r), "health"))[0]);
        assertArrayEquals(what + ": fist and pistol", PISTOL_START, owned(r));
    }

    /** The player dies on the level: single player starts it over (G_DoReborn's ga_loadlevel). */
    private static void reborn(ISessionRunner r) throws Exception {
        ((int[]) get(me(r), "armorpoints"))[0] = 3;   // so a new loadout shows
        java.lang.reflect.Field f = me(r).getClass().getField("playerstate");
        f.setInt(me(r), PST_REBORN);
        waitTics(r, 35);
    }

    @Test
    public void sharewareNightmareGivesTheLoadoutAgainAfterDyingButNotOnALoad() throws Exception {
        String saves = Files.createTempDirectory("doom-it-loadout-saves").toString() + File.separator;
        ISessionRunner r = start(wad("DOOM1.WAD"), 1, 3, 4, true, saves);   // E1M3 on Nightmare
        try {
            assertArrayEquals(new int[] {1, 3}, level(r));
            assertLoadout("E1M3, Nightmare", r, SHAREWARE);

            // A save with less than the loadout: what a load must bring back
            ((int[]) get(me(r), "armorpoints"))[0] = 7;
            assertTrue("quick save accepted", r.quickSave());
            waitTics(r, 35);
            assertTrue("the save was written", new File(saves + "doomsav0.dsg").isFile());

            reborn(r);
            assertArrayEquals(new int[] {1, 3}, level(r));
            assertLoadout("E1M3 after dying", r, SHAREWARE);

            // Loading the save: what the save holds, not the loadout
            Object dm = get(r, "doomMain");
            dm.getClass().getMethod("LoadGame", String.class).invoke(dm, saves + "doomsav0.dsg");
            waitTics(r, 35);
            assertEquals("the save's armor", 7, armor(r));

            // After a load the level is the game's own: dying there is a pistol start
            reborn(r);
            assertPistolStart("E1M3 after a load and a death", r);
        } finally {
            r.stop();
        }
    }

    /**
     * The player leaves the level by its exit (G_ExitLevel), then clicks through the intermission
     * as a player does (fire), until the next level is up.
     */
    private static void finishLevel(ISessionRunner r, int nextEp, int nextMap) throws Exception {
        Object dm = get(r, "doomMain");
        dm.getClass().getMethod("ExitLevel").invoke(dm);
        waitTics(r, 5);
        long deadline = System.currentTimeMillis() + 30_000;
        while (!java.util.Arrays.equals(new int[] {nextEp, nextMap}, level(r)) || r.currentLevel()[2] != 0) {
            assertTrue("reached E" + nextEp + "M" + nextMap, System.currentTimeMillis() < deadline);
            r.addMouseInput(0, 0, 1, 0);
            waitTics(r, 3);
            r.addMouseInput(0, 0, 0, 0);
            waitTics(r, 3);
        }
        waitTics(r, 10);
    }

    /** Presses and releases a key (the browser's key code), as the play page sends it. */
    private static void key(ISessionRunner r, int code) throws Exception {
        r.updatePressedKeys(new HashSet<>(Collections.singletonList(code)));
        waitTics(r, 3);
        r.updatePressedKeys(new HashSet<>());
        waitTics(r, 6);
    }

    /** Types letters on the keyboard (a cheat), one key at a time. */
    private static void type(ISessionRunner r, String letters) throws Exception {
        for (char c : letters.toUpperCase().toCharArray()) key(r, c);
    }

    /**
     * From the title screen, the game's own menu: Esc, New Game, the first episode (DOOM's
     * episode menu; DOOM II has none) and the skill it offers first, Hurt Me Plenty.
     */
    private static void menuNewGame(ISessionRunner r) throws Exception {
        assertEquals("at the title screen", 3, r.currentLevel()[2]);
        key(r, 27);
        key(r, 13);
        if (!r.isCommercial()) key(r, 13);
        key(r, 13);
        waitTics(r, 35);
        assertEquals("a level is up", 0, r.currentLevel()[2]);
        assertEquals("Hurt Me Plenty", 2, r.currentLevel()[3]);
    }

    /**
     * The player leaves by the level's exit switch (line special 11), as a player does: moved by
     * the engine's own teleport (P_TeleportMove, on the game thread) to just in front of the
     * switch and facing it, then walks up and presses use (Space). G_ExitLevel, the intermission
     * clicked through with Space, G_WorldDone, until the next level is up.
     */
    private static void exitBySwitch(ISessionRunner r, int nextEp, int nextMap) throws Exception {
        Object dm = get(r, "doomMain");
        Object exit = null;
        for (Object l : (Object[]) get(get(dm, "levelLoader"), "lines")) {
            if ((Short) get(l, "special") == 11) { exit = l; break; }
        }
        assertTrue("the level has an exit switch", exit != null);
        double x1 = (Integer) get(exit, "v1x"), y1 = (Integer) get(exit, "v1y");
        double x2 = (Integer) get(exit, "v2x"), y2 = (Integer) get(exit, "v2y");
        double len = Math.hypot(x2 - x1, y2 - y1);
        double nx = (y2 - y1) / len, ny = -(x2 - x1) / len;   // toward its front (right) side
        int px = (int) ((x1 + x2) / 2 + nx * 48 * 65536), py = (int) ((y1 + y2) / 2 + ny * 48 * 65536);
        double facing = Math.atan2(-ny, -nx);
        long angle = (long) (((facing < 0 ? facing + 2 * Math.PI : facing) / (2 * Math.PI)) * 4294967296.0) & 0xFFFFFFFFL;

        Field hookField = dm.getClass().getField("startTicHook");
        Runnable input = (Runnable) hookField.get(dm);
        Object actions = get(dm, "actions");
        Object mo = get(me(r), "mo");
        Method teleport = null;
        for (Method m : actions.getClass().getMethods()) {
            if (m.getName().equals("TeleportMove") && m.getParameterCount() == 3) teleport = m;
        }
        Method move = teleport;
        boolean[] moved = new boolean[1];
        hookField.set(dm, (Runnable) () -> {
            if (!moved[0]) {
                try {
                    moved[0] = (Boolean) move.invoke(actions, mo, px, py);
                    mo.getClass().getField("angle").setLong(mo, angle);
                } catch (ReflectiveOperationException e) {
                    throw new IllegalStateException(e);
                }
            }
            input.run();
        });
        waitTics(r, 5);
        hookField.set(dm, input);
        assertTrue("moved in front of the exit switch", moved[0]);

        r.updatePressedKeys(new HashSet<>(Collections.singletonList(38)));   // walk up
        waitTics(r, 6);
        r.updatePressedKeys(new HashSet<>(Arrays.asList(38, 32)));           // and use
        waitTics(r, 4);
        r.updatePressedKeys(new HashSet<>());
        waitTics(r, 10);
        assertEquals("the switch ended the level: the intermission", 1, r.currentLevel()[2]);

        long deadline = System.currentTimeMillis() + 30_000;
        while (!Arrays.equals(new int[] {nextEp, nextMap}, level(r)) || r.currentLevel()[2] != 0) {
            assertTrue("reached E" + nextEp + "M" + nextMap, System.currentTimeMillis() < deadline);
            key(r, 32);
        }
        waitTics(r, 10);
    }

    /**
     * What the player had on the level they left, minus the keys (and plus anything picked up on
     * the way to the switch: MAP01 has a clip there).
     */
    private static void assertCarried(String what, ISessionRunner r, boolean[] weapons, int[] ammo, int armor, int health) throws Exception {
        Object p = me(r);
        assertArrayEquals(what + ": weapons", weapons, owned(r));
        int[] now = (int[]) get(p, "ammo");
        for (int i = 0; i < ammo.length; i++) {
            assertTrue(what + ": ammo " + i + " kept (" + ammo[i] + ", now " + now[i] + ")", now[i] >= ammo[i]);
        }
        assertEquals(what + ": armor", armor, armor(r));
        assertTrue(what + ": health kept", ((int[]) get(p, "health"))[0] >= health);
        for (boolean card : (boolean[]) get(p, "cards")) assertFalse(what + ": keys taken away", card);
    }

    /**
     * As the owner played: the start page's start without a level (the engine's title screen),
     * New Game in the game's menu, IDKFA typed, the real exit switch, the intermission, and the
     * next level keeps what the player had.
     */
    private static void playersOwnPath(String wadName, int ep, int nextEp, int nextMap, boolean[] weapons) throws Exception {
        ISessionRunner r = start(wad(wadName), 0, 0, 2, false, null);
        try {
            menuNewGame(r);
            assertArrayEquals(new int[] {ep, 1}, level(r));
            assertPistolStart("a new game from the menu", r);
            type(r, "idkfa");
            assertArrayEquals("IDKFA", weapons, owned(r));
            ((int[]) get(me(r), "ammo"))[0] = 188;   // some bullets spent
            int[] ammo = ((int[]) get(me(r), "ammo")).clone();
            int health = ((int[]) get(me(r), "health"))[0];

            exitBySwitch(r, nextEp, nextMap);
            assertCarried(wadName + ", the next level", r, weapons, ammo, 200, health);
        } finally {
            r.stop();
        }
    }

    // The arsenal IDKFA gives: every weapon slot (vanilla's cheat, the super shotgun's too)
    private static final boolean[] IDKFA = {true, true, true, true, true, true, true, true, true};

    @Test
    public void menuNewGameAndTheExitSwitchKeepTheInventorySharewareDoom() throws Exception {
        playersOwnPath("DOOM1.WAD", 1, 1, 2, IDKFA);
    }

    @Test
    public void menuNewGameAndTheExitSwitchKeepTheInventoryUltimateDoom() throws Exception {
        playersOwnPath("DOOM.WAD", 1, 1, 2, IDKFA);
    }

    @Test
    public void menuNewGameAndTheExitSwitchKeepTheInventoryDoom2() throws Exception {
        playersOwnPath("DOOM2.WAD", 1, 1, 2, IDKFA);
    }

    @Test
    public void aChosenLevelAndTheExitSwitchKeepTheInventory() throws Exception {
        ISessionRunner r = start(wad("DOOM2.WAD"), 1, 1, 2, false, null);   // MAP01, from the start page
        try {
            assertPistolStart("MAP01", r);
            type(r, "idkfa");
            int[] ammo = ((int[]) get(me(r), "ammo")).clone();
            exitBySwitch(r, 1, 2);
            assertCarried("MAP02", r, IDKFA, ammo, 200, 100);
        } finally {
            r.stop();
        }
    }

    @Test
    public void theLoadoutFromTheMenusNewGameLastsThroughTheExitSwitch() throws Exception {
        ISessionRunner r = start(wad("DOOM.WAD"), 0, 0, 2, true, null);   // the title screen, option on
        try {
            menuNewGame(r);
            assertLoadout("E1M1 from the menu", r, REGISTERED);
            ((int[]) get(me(r), "armorpoints"))[0] = 150;   // some of it spent on E1M1
            int[] ammo = ((int[]) get(me(r), "ammo")).clone();
            exitBySwitch(r, 1, 2);
            assertCarried("E1M2 (not a new loadout)", r, REGISTERED, ammo, 150, 100);
        } finally {
            r.stop();
        }
    }

    @Test
    public void finishingALevelKeepsTheInventoryAsVanillaDoes() throws Exception {
        ISessionRunner r = start(wad("DOOM1.WAD"), 1, 1, 2, false, null);
        try {
            assertPistolStart("E1M1, a new game", r);
            // What the player picked up on E1M1: weapons, ammo, armor, a hurt, a key and a power
            Object p = me(r);
            boolean[] weapons = (boolean[]) get(p, "weaponowned");
            weapons[2] = weapons[3] = weapons[4] = true;   // shotgun, chaingun, rocket launcher
            int[] ammo = (int[]) get(p, "ammo");
            ammo[1] = 37;   // shells
            ammo[3] = 9;    // rockets
            ((int[]) get(p, "armorpoints"))[0] = 55;
            ((int[]) get(p, "health"))[0] = 77;
            ((boolean[]) get(p, "cards"))[0] = true;
            ((int[]) get(p, "powers"))[3] = 500;   // the radiation suit
            boolean[] kept = weapons.clone();

            finishLevel(r, 1, 2);
            p = me(r);
            assertArrayEquals("E1M2 keeps the weapons", kept, owned(r));
            assertEquals("E1M2 keeps the shells", 37, ((int[]) get(p, "ammo"))[1]);
            assertEquals("E1M2 keeps the rockets", 9, ((int[]) get(p, "ammo"))[3]);
            assertEquals("E1M2 keeps the armor", 55, armor(r));
            assertEquals("E1M2 keeps the health", 77, ((int[]) get(p, "health"))[0]);
            assertEquals("E1M2's body has that health", 77, (int) (Integer) get(get(p, "mo"), "health"));
            for (boolean card : (boolean[]) get(p, "cards")) assertFalse("E1M2: keys taken away", card);
            for (int power : (int[]) get(p, "powers")) assertEquals("E1M2: powers taken away", 0, power);

            reborn(r);   // dying on E1M2: the level again, from a pistol start
            assertArrayEquals(new int[] {1, 2}, level(r));
            assertPistolStart("E1M2 after dying", r);

            ((boolean[]) get(me(r), "weaponowned"))[2] = true;
            r.warp(1, 1, 2);   // a new game starts fresh
            waitTics(r, 70);
            assertArrayEquals(new int[] {1, 1}, level(r));
            assertPistolStart("E1M1, another new game", r);
        } finally {
            r.stop();
        }
    }

    @Test
    public void theLoadoutLastsThroughTheNextLevelsUntilADeath() throws Exception {
        ISessionRunner r = start(wad("DOOM1.WAD"), 1, 1, 2, true, null);
        try {
            assertLoadout("E1M1", r, SHAREWARE);
            ((int[]) get(me(r), "armorpoints"))[0] = 150;   // some of it spent on E1M1
            finishLevel(r, 1, 2);
            assertArrayEquals("E1M2 keeps the arsenal", SHAREWARE, owned(r));
            assertEquals("E1M2 keeps what armor was left (not a new loadout)", 150, armor(r));
            reborn(r);   // dying past the loadout's level is the game's own pistol start
            assertPistolStart("E1M2 after dying", r);
        } finally {
            r.stop();
        }
    }

    @Test
    public void offIsThePistolStart() throws Exception {
        ISessionRunner r = start(wad("DOOM1.WAD"), 1, 2, 2, false, null);
        try {
            assertPistolStart("E1M2, option off", r);
            reborn(r);
            assertEquals("still no armor", 0, armor(r));
            assertArrayEquals(PISTOL_START, owned(r));
        } finally {
            r.stop();
        }
    }

    @Test
    public void titleScreenGivesItToTheFirstNewGameOnly() throws Exception {
        ISessionRunner r = start(wad("DOOM1.WAD"), 0, 0, 2, true, null);   // the title screen
        try {
            r.warp(1, 4, 1);   // the game's New Game (G_DeferedInitNew), as its menu does
            waitTics(r, 70);
            assertArrayEquals(new int[] {1, 4}, level(r));
            assertLoadout("E1M4 from the title screen", r, SHAREWARE);

            r.warp(1, 5, 1);   // a second new game is the game's own
            waitTics(r, 70);
            assertArrayEquals(new int[] {1, 5}, level(r));
            assertPistolStart("E1M5, a second new game", r);
        } finally {
            r.stop();
        }
    }

    @Test
    public void registeredDoomHasThePlasmaGunAndBfgButNoSuperShotgun() throws Exception {
        ISessionRunner r = start(wad("DOOM.WAD"), 2, 1, 3, true, null);
        try {
            assertArrayEquals(new int[] {2, 1}, level(r));
            assertLoadout("E2M1, Ultra-Violence", r, REGISTERED);
        } finally {
            r.stop();
        }
    }

    @Test
    public void doom2HasEveryWeapon() throws Exception {
        ISessionRunner r = start(wad("DOOM2.WAD"), 1, 7, 0, true, null);
        try {
            assertArrayEquals(new int[] {1, 7}, level(r));
            assertLoadout("MAP07, I'm Too Young to Die", r, DOOM2);
            reborn(r);
            assertLoadout("MAP07 after dying", r, DOOM2);
        } finally {
            r.stop();
        }
    }
}
