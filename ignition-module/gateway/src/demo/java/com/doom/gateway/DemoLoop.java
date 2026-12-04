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

import java.util.ArrayDeque;
import java.util.Date;
import java.util.Locale;
import java.util.Random;
import java.util.function.Consumer;

/**
 * Demo build only: TIC-101, the Lead Smelter's temperature loop, with the featured player as its
 * final control element. The loop runs in manual ("MAN: PLAYER"): the player's fire is the output,
 * and the player holds the temperature (TT-101) in a band around the setpoint. A PI controller runs
 * beside them on a twin of the furnace, for what AUTO would do and a score to beat. With no player
 * featured the loop runs in AUTO: the twin is the loop, so the furnace waits at its setpoint.
 * <p>
 * <b>The process</b>, sized for DOOM's weapons (spike/demo/loop-tune.py): each attack's heat, 1.2
 * %.s a point of its weapon's nominal damage (so 100 % OUT is 500 pistol rounds a minute), arrives
 * 0.5 s late at a heater (a first-order lag of 2 s), which heats the zone (8 s), and PV is 60 + 0.6 x
 * the zone's heat in percent: about 100 pistol rounds a minute (20 %) holds 72 °C. The pistol held
 * down reaches 78 °C and the fist 74; a shotgun blast lifts PV 4 °C and a rocket 8 to 11 (the High
 * alarm), so the strongest weapons are the bluntest valves.
 * <p>
 * <b>The actuator saturates</b> while the weapon can't fire: Doom has no reload, so the stand-in is a
 * weapon being changed (asked for, going down or coming up, Doom's own change after running dry
 * included) or a weapon with too little ammo for a shot. OUT is pinned at 0 then, and WINDUP is lit
 * while the player is alive in a level.
 * <p>
 * <b>The PI</b>: the half rule's fit (K 0.6 °C/%, tau 9 s, theta 1.6 s with the plant's tick), and
 * SIMC with tau_c = theta: Kc 4.6 %/°C, Ti 9 s, Td 0. The twin fires the player's weapon (the pistol
 * with nobody featured) at most at that weapon's cadence, can fire only while the player can, and
 * holds its integral while it can't or its output is at a limit. The PID's suggestion is Kc x the
 * player's error plus the twin's integral.
 * <p>
 * The setpoint goes 64 to 74 °C from the dashboard (DemoLink); when nobody has written it for 2
 * minutes it steps on its own every 45 s between 70 and 74. IAE and time in tolerance count over a
 * rolling 2 minutes while a player is featured. Called under DemoPlant's lock.
 */
final class DemoLoop {

    static final String MAN = "MAN: PLAYER", AUTO = "AUTO";
    static final double AMBIENT = 60, GAIN = 0.6, TAU1 = 2.0, TAU2 = 8.0, DEAD_S = 0.5;
    /** Heat (%.s) a point of an attack's nominal damage: a pistol round is 12, so 100 % is 500 rounds a minute */
    static final double HEAT_PER_DAMAGE = 1.2;
    /** Each weapon's damage an attack (DoomMain.WEAPON_DAMAGE) and tics an attack held down, weapontype_t order */
    static final int[] DAMAGE = {10, 10, 70, 20, 200, 22, 800, 10, 200};
    static final int[] TICS = {17, 14, 37, 8, 20, 3, 40, 8, 57};
    static final int PISTOL = 1;
    static final double KC = 4.6, TI = 9.0;
    static final double BAND = 2, HI = 76, SP_MIN = 64, SP_MAX = 74, SP_START = 72;
    static final double[] AUTO_STEPS = {70, 71, 72, 73, 74};
    static final long AUTO_AFTER_MS = 120_000, AUTO_EVERY_MS = 45_000, WINDOW_MS = 120_000;
    /** OUT is the rate of fire smoothed over about 2 s, as a valve's position would follow it */
    static final double OUT_TAU = 2.0;
    static final int HISTORY_ROWS = 120;
    private static final double SUB = 0.05;

    private final Random random = new Random();
    private final Consumer<String> log;
    private double x1, x2, tx1, tx2;   // the heater's and the zone's heat, %: the player's furnace, the twin's
    private final ArrayDeque<double[]> queue = new ArrayDeque<>(), tqueue = new ArrayDeque<>();   // {due s, heat %.s}
    private double clock;
    private double out, integ, tAcc, tWait, noise;
    private int weapon = PISTOL;
    private double sp = SP_START;
    private long lastWrite, nextAuto;
    private boolean present, windup;
    private long lastHistory;
    /** {ms, |e| dt, |e twin| dt, in band dt, twin in band dt, dt} per tick, while a player is featured */
    private final ArrayDeque<double[]> window = new ArrayDeque<>();
    /** {time, PV, SP, the band's bottom, its width, OUT} once a second: the trend's last 2 minutes (the band a stacked area) */
    private final ArrayDeque<Object[]> history = new ArrayDeque<>();

    DemoLoop(Consumer<String> log) {
        this.log = log;
        x1 = x2 = tx1 = tx2 = integ = (SP_START - AMBIENT) / GAIN;
        out = integ;
        long now = System.currentTimeMillis();
        for (int i = HISTORY_ROWS - 1; i >= 0; i--) {
            history.addLast(new Object[] {new Date(now - i * 1000L), SP_START, SP_START, SP_START - BAND, 2 * BAND, out});
        }
        lastHistory = now;
        nextAuto = now + AUTO_EVERY_MS;
    }

    /**
     * A step of dt seconds: damage is the featured player's fire since the last step (each attack's
     * nominal damage; 0 with nobody featured), active whether the player is alive in a running level,
     * gun the weapon in hand (weapontype_t order) and canFire whether it can fire now. True when a
     * second's history row was added.
     */
    boolean step(long now, double dt, double damage, boolean player, boolean active, int gun, boolean canFire) {
        present = player;
        int n = Math.max(1, (int) Math.round(dt / SUB));
        double h = SUB * n;
        weapon = player && gun >= 0 && gun < DAMAGE.length ? gun : PISTOL;
        // The player's heat, on its way; OUT their rate of fire (pinned at 0 while the weapon can't fire)
        double heat = player ? damage * HEAT_PER_DAMAGE : 0;
        if (heat > 0) {
            queue.addLast(new double[] {clock + DEAD_S, heat});
        }
        windup = player && active && !canFire;
        boolean can = !player || active && canFire;
        double quantum = DAMAGE[weapon] * HEAT_PER_DAMAGE, gap = TICS[weapon] / 35.0;
        int twinShots = 0;
        double twinHeat = 0;
        for (int i = 0; i < n; i++) {
            clock += SUB;
            // The twin in AUTO: the PI fires the same weapon, at most at its cadence
            double e = sp - zone(tx2);
            double u = KC * e + integ;
            double uc = Math.max(0, Math.min(100, u));
            tWait = Math.max(0, tWait - SUB);
            if (can) {
                if (u > 0 && u < 100) {   // no windup in the twin: the integral holds at the limits
                    integ += KC * e * SUB / TI;
                }
                tAcc = Math.min(1.5, tAcc + uc / quantum * SUB);
                if (tAcc >= 1 && tWait <= 1e-9) {
                    tAcc -= 1;
                    tWait = gap;
                    tqueue.addLast(new double[] {clock + DEAD_S, quantum});
                    twinShots++;
                    twinHeat += quantum;
                }
            } else {
                tAcc = 0;
            }
            tx1 += -tx1 * SUB / TAU1 + due(tqueue) / TAU1;
            tx2 += (tx1 - tx2) * SUB / TAU2;
            // The player's furnace: their heat; with nobody featured, the loop in AUTO is the twin
            if (player) {
                x1 += -x1 * SUB / TAU1 + due(queue) / TAU1;
                x2 += (x1 - x2) * SUB / TAU2;
            } else {
                x1 = tx1;
                x2 = tx2;
            }
        }
        if (!player) {
            queue.clear();
            out += (twinHeat / h - out) * (1 - Math.exp(-h / OUT_TAU));
        } else {
            out += (heat / h - out) * (1 - Math.exp(-h / OUT_TAU));
            if (!active || !canFire) {
                out = 0;
            }
        }
        noise += (random.nextGaussian() * 0.03 - noise) * 0.5;
        // The setpoint's automatic steps, while a player is featured and nobody wrote it for a while
        if (!player) {
            nextAuto = Math.max(nextAuto, now + AUTO_EVERY_MS);
        } else if (now - lastWrite >= AUTO_AFTER_MS && now >= nextAuto) {
            double next;
            do {
                next = AUTO_STEPS[random.nextInt(AUTO_STEPS.length)];
            } while (Math.abs(next - sp) < 2);
            log.accept(String.format(Locale.ROOT, "TIC-101 SP %.1f → %.1f (auto step)", sp, next));
            sp = next;
            nextAuto = now + AUTO_EVERY_MS;
        }
        // The scores, over the last 2 minutes
        if (player) {
            double pv = pv(), pvt = zone(tx2);
            window.addLast(new double[] {now, Math.abs(sp - pv) * h, Math.abs(sp - pvt) * h, Math.abs(sp - pv) <= BAND ? h : 0,
                    Math.abs(sp - pvt) <= BAND ? h : 0, h});
        }
        while (!window.isEmpty() && window.peekFirst()[0] < now - WINDOW_MS) {
            window.removeFirst();
        }
        if (now - lastHistory >= 1000) {
            lastHistory = now;
            history.addLast(new Object[] {new Date(now), round(pv(), 2), sp, sp - BAND, 2 * BAND, round(Math.min(100, out), 1)});
            while (history.size() > HISTORY_ROWS) {
                history.removeFirst();
            }
            return true;
        }
        return false;
    }

    /** The heat that arrives now (%.s): taken off the queue, which is in time order */
    private double due(ArrayDeque<double[]> q) {
        double sum = 0;
        while (!q.isEmpty() && q.peekFirst()[0] <= clock + 1e-9) {
            sum += q.removeFirst()[1];
        }
        return sum;
    }

    private static double zone(double x) {
        return AMBIENT + GAIN * x;
    }

    private static double round(double v, int places) {
        double f = Math.pow(10, places);
        return Math.round(v * f) / f;
    }

    // ---------------------------------------------------------------- the setpoint from the dashboard

    /** A write of the setpoint (DemoLink): the result for the command's log. */
    String writeSp(double v, long now) {
        if (Double.isNaN(v) || v < SP_MIN || v > SP_MAX) {
            return String.format(Locale.ROOT, "Refused: TIC-101 SP is %.0f to %.0f °C", SP_MIN, SP_MAX);
        }
        double next = Math.round(v * 2) / 2.0;
        lastWrite = now;
        nextAuto = Math.max(nextAuto, now + AUTO_AFTER_MS);
        if (next == sp) {
            return String.format(Locale.ROOT, "OK: TIC-101 SP %.1f °C already", sp);
        }
        log.accept(String.format(Locale.ROOT, "TIC-101 SP %.1f → %.1f (operator)", sp, next));
        sp = next;
        return String.format(Locale.ROOT, "OK: TIC-101 SP %.1f °C", sp);
    }

    // ---------------------------------------------------------------- what the tags show

    double pv() {
        return zone(x2) + noise;
    }

    double sp() {
        return sp;
    }

    /** OUT, %: a valve opens no further than 100 (a rocket's heat a moment is far more) */
    double out() {
        return Math.min(100, out);
    }

    String mode() {
        return present ? MAN : AUTO;
    }

    /** What AUTO would output now: Kc x the player's error plus the twin's integral, % */
    double pid() {
        return Math.max(0, Math.min(100, KC * (sp - zone(x2)) + integ));
    }

    /** The PID's figure as attacks a minute of the weapon in hand */
    double pidRate() {
        return pid() * 60 / (DAMAGE[weapon] * HEAT_PER_DAMAGE);
    }

    boolean windup() {
        return windup;
    }

    /** Seconds to the next automatic step */
    long nextStepIn(long now) {
        return Math.max(0, (Math.max(nextAuto, lastWrite + AUTO_AFTER_MS) - now + 999) / 1000);
    }

    /** {IAE, the twin's IAE, % in tolerance, the twin's %, seconds counted}; all -1 with under 5 s counted */
    double[] scores() {
        double ie = 0, iet = 0, in = 0, int_ = 0, t = 0;
        for (double[] w : window) {
            ie += w[1];
            iet += w[2];
            in += w[3];
            int_ += w[4];
            t += w[5];
        }
        return t < 5 ? new double[] {-1, -1, -1, -1, t} : new double[] {ie, iet, 100 * in / t, 100 * int_ / t, t};
    }

    ArrayDeque<Object[]> history() {
        return history;
    }
}
