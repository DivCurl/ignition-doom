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
import com.doom.common.TikcmdBus;
import org.junit.Test;

import java.util.Collections;

import static com.doom.headless.MouselookEngineIT.get;
import static com.doom.headless.MouselookEngineIT.newConfigDir;
import static com.doom.headless.MouselookEngineIT.newRunner;
import static com.doom.headless.MouselookEngineIT.player;
import static com.doom.headless.MouselookEngineIT.waitTics;
import static com.doom.headless.MouselookEngineIT.wadPath;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * A spike, not part of the suite: a two-player match on the shared clock where the players hunt
 * each other (turning by mouse input toward them, walking and firing) until frags are scored, then
 * player 2 leaves. Both engines must agree on the frags and positions throughout. Copy it into
 * headless-renderer/src/test/java/com/doom/headless/ to run:
 *   mvn -o test -Dtest=FragSpikeIT
 */
public class FragSpikeIT {

    @Test
    public void fragsAndLeaveStayInSync() throws Exception {
        // The deathmatch starts are random: a match whose players can't find each other in time
        // (walls between them) is started again
        for (int attempt = 1; attempt <= 2; attempt++) {
            System.out.println("FRAG match " + attempt);
            if (match()) return;
        }
        throw new AssertionError("no frag in 2 matches");
    }

    private boolean match() throws Exception {
        String w = System.getProperty("fragwad");   // another IWAD (DOOM2.WAD, map fragmap), or DOOM1.WAD's E1M1
        String wad = w != null ? new java.io.File(w).getCanonicalPath() : wadPath();
        TikcmdBus bus = new TikcmdBus(2);
        ISessionRunner[] rs = new ISessionRunner[2];
        Exception[] errors = new Exception[2];
        Thread[] starters = new Thread[2];
        for (int s = 0; s < 2; s++) {
            final int slot = s;
            rs[s] = newRunner();
            rs[s].setGameplayOptions(GameplayOptions.DEFAULTS);
            starters[s] = new Thread(() -> {
                try {
                    rs[slot].startP2P(wad, newConfigDir("doom-frag" + slot), 640, 400, 1, Integer.getInteger("fragmap", 1), 0, 2, bus, slot);
                } catch (Exception e) {
                    errors[slot] = e;
                }
            });
            starters[s].start();
        }
        for (Thread t : starters) t.join();
        for (Exception e : errors) if (e != null) throw e;
        try {
            waitTics(rs[0], 70);
            int frags = 0, loops = 0;
            int[] lastX = new int[2], lastY = new int[2], detourUntil = new int[2];
            double[] detourTurn = new double[2];
            int[] lastHurt = new int[2], hurtAt = new int[2];
            java.util.Random rng = new java.util.Random(1);
            long until = System.currentTimeMillis() + 90_000;
            while (frags < 2 && System.currentTimeMillis() < until) {
                loops++;
                // Each player hunts the other in their own engine: turn toward them, walk at them
                // (strafing now and then to get round corners), fire when aimed; respawn when dead
                for (int s = 0; s < 2; s++) {
                    if (s == 1 && Boolean.getBoolean("fragpassive")) {
                        // Player 2 stands still (respawning when dead): player 1 hunts
                        boolean dead2 = (Integer) get(player(rs[1], 1), "playerstate") == 1;
                        rs[1].updatePressedKeys(dead2 && (loops & 4) != 0 ? Collections.singleton(32) : Collections.emptySet());
                        continue;
                    }
                    Object me = get(player(rs[s], s), "mo"), them = get(player(rs[s], 1 - s), "mo");
                    double dx = (Integer) get(them, "x") - (double) (Integer) get(me, "x");
                    double dy = (Integer) get(them, "y") - (double) (Integer) get(me, "y");
                    // Stuck (against a wall between them, say): go off at an angle for a while
                    int mx = (Integer) get(me, "x"), my = (Integer) get(me, "y");
                    int theirHealth = ((int[]) get(player(rs[s], 1 - s), "health"))[0];
                    if (theirHealth != lastHurt[s]) { lastHurt[s] = theirHealth; hurtAt[s] = loops; }
                    if (loops % 35 == 0) {
                        boolean stuck = Math.hypot(mx - lastX[s], my - lastY[s]) / 65536 < 24
                                || loops - hurtAt[s] > 105;   // or no harm done in 3 s
                        if (stuck && loops > detourUntil[s]) {
                            hurtAt[s] = loops + 105;
                            detourUntil[s] = loops + 35 + rng.nextInt(70);
                            detourTurn[s] = (rng.nextBoolean() ? 1 : -1) * (Math.PI / 3 + rng.nextDouble() * Math.PI / 2);
                        }
                        lastX[s] = mx; lastY[s] = my;
                    }
                    double heading = Math.atan2(dy, dx) + (loops < detourUntil[s] ? detourTurn[s] : 0);
                    long want = (long) (heading / (2 * Math.PI) * 4294967296.0) & 0xFFFFFFFFL;
                    long have = (Long) get(me, "angle");
                    int delta = (int) (want - have);                 // signed: left is positive
                    int px = -delta / (8 << 16);                     // +x turns right (8 angle units a pixel)
                    boolean aimed = loops >= detourUntil[s] && Math.abs(delta) < (1 << 26);   // within ~5.6 degrees
                    rs[s].addMouseInput(Math.max(-400, Math.min(400, px)), 0, aimed ? 1 : 0, 0);
                    boolean dead = (Integer) get(player(rs[s], s), "playerstate") == 1;
                    int phase = loops < detourUntil[s] ? 0 : (loops / 60) % 3;
                    java.util.Set<Integer> keys = new java.util.HashSet<>();
                    if (dead) keys.add(32);
                    else {
                        keys.add(87);                                  // W
                        if (phase == 1) keys.add(s == 0 ? 65 : 68);    // A or D
                        if (phase == 2) keys.add(s == 0 ? 68 : 65);
                    }
                    rs[s].updatePressedKeys(dead && (loops & 4) != 0 ? Collections.emptySet() : keys);
                    if (loops % 350 == 0) {
                        System.out.println("FRAG hunt p" + s + ": dist " + (int) (Math.hypot(dx, dy) / 65536)
                                + " health " + ((int[]) get(player(rs[s], s), "health"))[0] + " dead " + dead
                                + " off " + Math.round(delta / 4294967296.0 * 360) + " deg, ammo " + ((int[]) get(player(rs[s], s), "ammo"))[0]
                                + " weapon " + get(player(rs[s], s), "readyweapon") + " attackdown " + get(player(rs[s], s), "attackdown"));
                    }
                }
                waitTics(rs[0], 1);
                int[] f0 = (int[]) get(player(rs[0], 0), "frags"), f1 = (int[]) get(player(rs[0], 1), "frags");
                frags = f0[1] + f1[0];
            }
            rs[0].addMouseInput(0, 0, 0, 0);
            rs[1].addMouseInput(0, 0, 0, 0);
            rs[0].updatePressedKeys(Collections.emptySet());
            rs[1].updatePressedKeys(Collections.emptySet());
            waitTics(rs[0], 35);
            waitTics(rs[1], 35);
            System.out.println("FRAGS engine 1: " + java.util.Arrays.toString((int[]) get(player(rs[0], 0), "frags"))
                    + java.util.Arrays.toString((int[]) get(player(rs[0], 1), "frags")) + ", engine 2: "
                    + java.util.Arrays.toString((int[]) get(player(rs[1], 0), "frags"))
                    + java.util.Arrays.toString((int[]) get(player(rs[1], 1), "frags")));
            if (frags < 1) return false;
            for (int p = 0; p < 2; p++) {
                Object a = player(rs[0], p), b = player(rs[1], p);
                assertEquals("player " + p + " frags", java.util.Arrays.toString((int[]) get(a, "frags")),
                        java.util.Arrays.toString((int[]) get(b, "frags")));
                assertEquals("player " + p + " x", get(get(a, "mo"), "x"), get(get(b, "mo"), "x"));
                assertEquals("player " + p + " y", get(get(a, "mo"), "y"), get(get(b, "mo"), "y"));
            }
            // Player 2 leaves; player 1 plays on
            rs[1].stop();
            bus.playerDisconnected(1);
            waitTics(rs[0], 70);
            assertTrue("player 1's engine runs on", rs[0].isRunning());
            assertTrue("player 2 out of player 1's game", !((boolean[]) get(get(rs[0], "doomMain"), "playeringame"))[1]);
            System.out.println("FRAG check passed: frags agree, player 2 left, player 1 plays on");
            return true;
        } finally {
            rs[0].stop();
            rs[1].stop();
        }
    }
}
