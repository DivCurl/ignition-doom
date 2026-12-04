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

import com.inductiveautomation.ignition.common.BasicDataset;
import com.inductiveautomation.ignition.common.config.BasicBoundPropertySet;
import com.inductiveautomation.ignition.common.config.PropertyValue;
import com.inductiveautomation.ignition.common.model.values.QualityCode;
import com.inductiveautomation.ignition.common.sqltags.model.types.DataType;
import com.inductiveautomation.ignition.common.tags.config.properties.WellKnownTagProps;
import com.inductiveautomation.ignition.gateway.tags.managed.ManagedTagProvider;

import java.util.ArrayDeque;
import java.util.Date;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Random;

/**
 * Demo build only: Frag Line A, a plant in [GameDoom]DemoPlant/, run by the featured player ({@link
 * DemoFeatured}) four times a second. Each device is named for what it follows:
 * <ul>
 * <li>Stride Pump: runs while the player moves; the two Cardio Fans start with it and run down over
 * 3 s after the player stops. Footwork Flow is the player's speed (map units a second).
 * <li>Ammo Vat: the ammo for the weapon in hand, in percent of what the player can carry.
 * <li>Blood Bank: health, in percent; Blood Bank Low below 25.
 * <li>Lead Smelter: heated by the player's fire, each attack by its weapon's damage (the super
 * shotgun, rocket launcher, plasma rifle and BFG heat it fastest): TIC-101's process ({@link
 * DemoLoop}), with the player as its final control element. Its Trigger Valve (TV-101) is open while
 * the player fires; Lead Smelter Overheat (High) above 76 °C.
 * <li>Windup Furnace (four zones): heated by the damage the player takes, integrated (the heat ebbs
 * with a 30 s time constant), so a beating takes Zone 3 past its high limit (Integral Windup, High).
 * Its Pain Valve is open while the player is hurt.
 * <li>The line: a death trips it (Man Down, Medium, until the player is back); a level's start (or a
 * start over) runs the start-up sequence (pump, then fans, then heat); a level's exit idles it, as
 * the game's pause does.
 * <li>The KPIs: the game's rates under plant names (monsters killed as Units Produced, and so on),
 * and TIC-101's scores.
 * </ul>
 * With no player featured the line waits: everything stopped, levels steady, TIC-101 in AUTO. The
 * last two minutes of TIC-101 and ten of Combat OEE are kept as datasets for the dashboard's trend and
 * sparkline, so the demo needs no historian. The manual trip ({@link #trip}) ramps the Windup Furnace's Zone 3 past its limit
 * whatever the player does. The alarms are real Ignition alarms (DemoExtension applies them).
 * Nothing here reads or writes anything but the module's own provider.
 */
final class DemoPlant {

    static final String DOC = "Frag Line A, run by the featured player's game.";
    static final double SP = 72.0, HI = 76.0, DRILL_PEAK = 78.6;
    static final long RAMP_MS = 20_000, HOLD_MS = 120_000, FALL_MS = 30_000;
    static final int HISTORY_ROWS = 120;
    static final long HISTORY_STEP_MS = 5_000;
    static final long TICK_MS = 250;
    /** The Windup Furnace's Zone 3 rise per point of damage taken, and how fast the heat goes (time constant) */
    static final double WINDUP_PER_DAMAGE = 0.07, WINDUP_TAU_S = 30;
    static final long FAN_RUNDOWN_MS = 3000, STARTUP_MS = 6000;
    /** The Windup Furnace's zones, and how much of Zone 3's heat reaches each */
    private static final double[] ZONES = {65.1, 70.2, SP, 67.0};
    private static final double[] SPREAD = {0.25, 0.6, 1.0, 0.45};
    static final String SMELTER = "Lead Smelter", WINDUP = "Windup Furnace";

    static final String WAITING = "waiting", STARTING = "starting", RUNNING = "running", IDLE = "idle", TRIPPED = "tripped";

    private final Random random = new Random();
    private final Map<String, ArrayDeque<Object[]>> history = new HashMap<>();
    private final Map<String, Object> written = new HashMap<>();
    private final ArrayDeque<Object[]> events = new ArrayDeque<>();
    private final DemoLoop loop = new DemoLoop(this::event);
    private ManagedTagProvider provider;
    private long nextHistory, nextSecond, lastTick;
    private boolean historyWritten, loopWritten;

    // The plant's state
    private final double[] temps = new double[4];
    private double windupHeat, smelterValve, painValve;
    private double ammo = 65, blood = 100, flow;
    private boolean pump, bloodLow, smelterHi, windupHi, wasDry;
    private String fanState = "stopped";
    private long fanStopAt;
    private String line = WAITING, lineText = "Waiting for a player", downDetail = "";
    private boolean idle, tripped;
    private String idleText = "";
    private long startupAt;
    private long lastHeat, lastTaken;

    /** The manual trip: when it started (0: none) and when it was cleared (the fall starts then) */
    private volatile long drillStart, drillFall;
    private double drillFrom;
    private volatile String mirrorJson = "{}";

    DemoPlant() {
        System.arraycopy(ZONES, 0, temps, 0, 4);
    }

    /** The tags, made in the provider (every start: the provider keeps no tags of its own). */
    void configure(ManagedTagProvider p) {
        provider = p;
        // The Lead Smelter and its loop
        tag("LeadSmelter/TriggerValve", DataType.Float4);
        fanTags("LeadSmelter");
        tag("TIC101/PV", DataType.Float4);
        tag("TIC101/SP", DataType.Float4);
        tag("TIC101/HiLimit", DataType.Float4);
        tag("TIC101/Band", DataType.Float4);
        tag("TIC101/Out", DataType.Float4);
        tag("TIC101/PidOut", DataType.Float4);
        tag("TIC101/PidRate", DataType.Float4);
        tag("TIC101/Mode", DataType.String);
        tag("TIC101/Windup", DataType.Boolean);
        tag("TIC101/NextStepIn", DataType.Int4);
        tag("TIC101/Iae", DataType.Float4);
        tag("TIC101/IaePid", DataType.Float4);
        tag("TIC101/InTol", DataType.Float4);
        tag("TIC101/InTolPid", DataType.Float4);
        tag("TIC101/History", DataType.DataSet);
        // The Windup Furnace
        for (int z = 1; z <= 4; z++) {
            tag("WindupFurnace/Zone" + z + "/Temp", DataType.Float4);
        }
        tag("WindupFurnace/Zone3/SP", DataType.Float4);
        tag("WindupFurnace/Zone3/HiLimit", DataType.Float4);
        tag("WindupFurnace/Heat", DataType.Float4);
        tag("WindupFurnace/PainValve", DataType.Float4);
        fanTags("WindupFurnace");
        tag("BloodBank/Level", DataType.Float4);
        tag("BloodBank/Low", DataType.Boolean);
        tag("FootworkFlow/Rate", DataType.Float4);
        tag("AmmoVat/Level", DataType.Float4);
        tag("StridePump/Running", DataType.Boolean);
        tag("Line/State", DataType.String);
        tag("Line/StateText", DataType.String);
        tag("Line/ManDown", DataType.Boolean);
        tag("Line/DownDetail", DataType.String);
        tag("Line/Events", DataType.DataSet);
        for (String k : new String[] {"CombatOee", "Availability", "Performance", "Quality", "HitYield", "UnitsPerMin"}) {
            tag("Kpi/" + k, DataType.Float4);
        }
        tag("Kpi/UnitsProduced", DataType.Int4);
        tag("Kpi/ManDowns", DataType.Int4);
        tag("Kpi/CombatOeeHistory", DataType.DataSet);
        tag("Trip/Active", DataType.Boolean);
        tag("Trip/Ends", DataType.DateTime);
        tag("_Info/About", DataType.String);
        prefill();
        event("Plant started: waiting for a player");
    }

    private void fanTags(String furnace) {
        tag(furnace + "/CardioFan/Running", DataType.Boolean);
        tag(furnace + "/CardioFan/State", DataType.String);
        tag(furnace + "/CardioFan/Speed", DataType.Float4);
    }

    private void tag(String path, DataType type) {
        provider.configureTag("DemoPlant/" + path, new BasicBoundPropertySet(new PropertyValue(WellKnownTagProps.DataType, type),
                new PropertyValue(WellKnownTagProps.Documentation, DOC)));
    }

    /** Ten minutes of Combat OEE at 0, so the sparkline isn't empty when the demo begins. */
    private void prefill() {
        long now = System.currentTimeMillis();
        long t = now - (HISTORY_ROWS - 1) * HISTORY_STEP_MS;
        for (int i = 0; i < HISTORY_ROWS; i++, t += HISTORY_STEP_MS) {
            hist("Kpi/CombatOeeHistory", t, 0);
        }
        nextHistory = now + HISTORY_STEP_MS;
    }

    private void hist(String name, long t, double v) {
        ArrayDeque<Object[]> h = history.computeIfAbsent(name, k -> new ArrayDeque<>());
        h.addLast(new Object[] {new Date(t), round(v, 2)});
        while (h.size() > HISTORY_ROWS) {
            h.removeFirst();
        }
    }

    // ---------------------------------------------------------------- the manual trip

    /** Starts the manual trip of the Windup Furnace (one at a time). False when one is running already. */
    synchronized boolean trip() {
        if (drillStart != 0) {
            return false;
        }
        drillFrom = temps[2];
        drillStart = System.currentTimeMillis();
        drillFall = drillStart + RAMP_MS + HOLD_MS;
        return true;
    }

    /** Ends the manual trip early: the value falls back from now. False when none is running. */
    synchronized boolean clear() {
        long now = System.currentTimeMillis();
        if (drillStart == 0 || now >= drillFall) {
            return false;
        }
        drillFall = now;
        return true;
    }

    /** The manual trip's end (the value back at its setpoint), 0 when none runs. */
    long drillEnds() {
        return drillStart == 0 ? 0 : drillFall + FALL_MS;
    }

    /** TIC-101's setpoint from the dashboard (DemoLink): the result for the command's log. */
    synchronized String writeSetpoint(double v) {
        String r = loop.writeSp(v, System.currentTimeMillis());
        loopWritten = false;
        return r;
    }

    // ---------------------------------------------------------------- the game's inputs

    private volatile DemoFeatured.Drive input = new DemoFeatured.Drive();
    private volatile DemoFeatured.Live live = new DemoFeatured.Live();
    /** The input's event counts as last acted on, so each death, spawn and level change is seen once */
    private long seenDeath, seenSpawn, seenStart, seenEnd;
    private boolean primed, wasPresent;

    /** The game's side, before each {@link #tick}: what the featured player is doing. */
    void drive(DemoFeatured.Drive d, DemoFeatured.Live l) {
        if (d != null) {
            input = d;
        }
        if (l != null) {
            live = l;
        }
    }

    /** The events since the last call, as counts: {deaths, back alive, levels begun, levels left}. */
    private long[] newEvents(DemoFeatured.Live l) {
        long[] e = {Math.max(0, l.deathSeq - seenDeath), Math.max(0, l.spawnSeq - seenSpawn), Math.max(0, l.levelStartSeq - seenStart),
                Math.max(0, l.levelEndSeq - seenEnd)};
        if (!primed || l.present && !wasPresent) {   // the first look, or a new game: where things are, not news
            e = new long[] {0, 0, l.present && l.inLevel ? 1 : 0, 0};
            primed = true;
        }
        if (l.present) {
            seenDeath = l.deathSeq;
            seenSpawn = l.spawnSeq;
            seenStart = l.levelStartSeq;
            seenEnd = l.levelEndSeq;
        } else {
            seenDeath = seenSpawn = seenStart = seenEnd = 0;
        }
        wasPresent = l.present;
        return e;
    }

    // ---------------------------------------------------------------- four times a second

    /** Every 250 ms: the plant follows the player a step, and the tags that changed are written. */
    synchronized void tick() {
        ManagedTagProvider p = provider;
        if (p == null) {
            return;
        }
        long now = System.currentTimeMillis();
        Date when = new Date(now);
        double dt = lastTick == 0 ? TICK_MS / 1000.0 : Math.max(0.05, Math.min(1.0, (now - lastTick) / 1000.0));
        lastTick = now;
        DemoFeatured.Drive d = input;
        DemoFeatured.Live l = live;
        lineState(l, newEvents(l), now);
        boolean on = l.present && l.alive && l.inLevel && !l.paused;

        // Moving parts: the pump with movement, the fans with it and their run-down, the flow with speed
        boolean moving = on && l.speed > DemoFeatured.MOVING;
        long sinceStart = now - startupAt;
        pump = line.equals(RUNNING) && moving || line.equals(STARTING);
        boolean fansOn = line.equals(RUNNING) && moving || line.equals(STARTING) && sinceStart >= 2000;
        if (fansOn) {
            fanState = "running";
            fanStopAt = 0;
        } else if (fanState.equals("running")) {
            fanState = "rundown";
            fanStopAt = now;
        } else if (fanState.equals("rundown") && now - fanStopAt >= FAN_RUNDOWN_MS) {
            fanState = "stopped";
        }
        boolean fans = fanState.equals("running");
        double fanSpeed = fans ? 100 : fanState.equals("rundown") ? Math.max(0, 100.0 * (1 - (now - fanStopAt) / (double) FAN_RUNDOWN_MS)) : 0;
        double flowTarget = pump && on ? l.speed : 0;
        flow += (flowTarget - flow) * 0.35;

        // The Ammo Vat: the weapon in hand's ammo (held while the player has a fist or a chainsaw out)
        if (on && l.ammo >= 0 && l.ammoMax > 0) {
            ammo += (100.0 * Math.min(1, l.ammo / (double) l.ammoMax) - ammo) * 0.5;
        }

        // The Blood Bank: health, drained on a death, full with no player
        double bTarget = !l.present ? 100 : l.alive ? Math.max(0, Math.min(100, l.health)) : 0;
        blood += (bTarget - blood) * (l.alive || !l.present ? 0.5 : 0.12);
        boolean low = l.present && l.alive && l.health < 25;
        if (low && !bloodLow) {
            event(String.format(Locale.ROOT, "Blood Bank low: %d %%", l.health));
        }
        bloodLow = low;

        // The Lead Smelter: the player's fire (each attack's damage) into TIC-101's process; the
        // actuator saturates while the weapon can't fire (being changed, or too little ammo)
        long dHeat = l.present ? l.heat - lastHeat : 0;
        if (dHeat < 0) {
            dHeat = 0;
        }
        lastHeat = l.present ? l.heat : 0;
        boolean canFire = !l.switching && !l.dry;
        if (loop.step(now, dt, dHeat, l.present, on, l.weapon, canFire)) {
            loopWritten = false;
        }
        if (l.present && on && l.dry && !wasDry) {
            event("Ammo Vat empty: the weapon in hand is dry");
        }
        wasDry = l.present && on && l.dry;
        double pv = loop.pv();
        boolean sHi = smelterHi ? pv > HI - 0.5 : pv > HI;   // the alarm's own deadband
        if (sHi && !smelterHi) {
            event(SMELTER + " overheat (overshoot)");
        }
        smelterHi = sHi;

        // The Windup Furnace: the damage the player takes, integrated; the heat ebbs away
        long dTaken = l.present ? l.taken - lastTaken : 0;
        if (dTaken < 0) {
            dTaken = 0;
        }
        lastTaken = l.present ? l.taken : 0;
        windupHeat = windupHeat * Math.exp(-dt / WINDUP_TAU_S) + dTaken * WINDUP_PER_DAMAGE;
        for (int z = 0; z < 4; z++) {
            double target = ZONES[z] + SPREAD[z] * windupHeat;
            temps[z] += (target - temps[z]) * 0.4 + random.nextGaussian() * 0.012;
        }
        // The manual trip drives its Zone 3: up over 20 s, held, then down over 30 s to the heat's value again
        if (drillStart != 0) {
            double target;
            double own = temps[2];
            if (now < drillStart + RAMP_MS && now < drillFall) {
                target = drillFrom + (DRILL_PEAK - drillFrom) * ((now - drillStart) / (double) RAMP_MS);
            } else if (now < drillFall) {
                target = DRILL_PEAK + random.nextGaussian() * 0.04;
            } else if (now < drillFall + FALL_MS) {
                double f = (now - drillFall) / (double) FALL_MS;
                target = DRILL_PEAK + (own - DRILL_PEAK) * f;
            } else {
                target = own;
                drillStart = 0;
                drillFall = 0;
            }
            temps[2] = Math.max(own, target);
        }
        boolean wHi = windupHi ? temps[2] > HI - 0.5 : temps[2] > HI;
        if (wHi && !windupHi) {
            event("Integral windup: " + WINDUP + " overheat" + (drillStart != 0 ? " (manual trip)" : " (damage taken)"));
        }
        windupHi = wHi;

        // The valves: TV-101 open while the player fires, the Pain Valve while they're hurt
        boolean firing = on && l.lastShot > 0 && now - l.lastShot < 700;
        boolean hurt = l.present && l.lastHurt > 0 && now - l.lastHurt < 700;
        smelterValve += ((firing ? 100 : 0) - smelterValve) * 0.6;
        painValve += ((hurt ? 100 : 0) - painValve) * 0.6;

        // Out: the moving parts and the loop every tick, the rest (and the KPIs and histories) once a second
        for (String k : new String[] {"LeadSmelter", "WindupFurnace"}) {
            put(k + "/CardioFan/Running", fans, when);
            put(k + "/CardioFan/State", fanState, when);
            put(k + "/CardioFan/Speed", (float) Math.round(fanSpeed), when);
        }
        put("LeadSmelter/TriggerValve", (float) Math.round(smelterValve), when);
        for (int z = 0; z < 4; z++) {
            put("WindupFurnace/Zone" + (z + 1) + "/Temp", (float) round(temps[z], 1), when);
        }
        put("WindupFurnace/Heat", (float) round(windupHeat, 1), when);
        put("WindupFurnace/PainValve", (float) Math.round(painValve), when);
        put("WindupFurnace/Zone3/SP", (float) SP, when);
        put("WindupFurnace/Zone3/HiLimit", (float) HI, when);
        put("TIC101/PV", (float) round(pv, 1), when);
        put("TIC101/SP", (float) loop.sp(), when);
        put("TIC101/HiLimit", (float) DemoLoop.HI, when);
        put("TIC101/Band", (float) DemoLoop.BAND, when);
        put("TIC101/Out", (float) Math.round(loop.out()), when);
        put("TIC101/PidOut", (float) Math.round(loop.pid()), when);
        put("TIC101/PidRate", (float) Math.round(loop.pidRate()), when);
        put("TIC101/Mode", loop.mode(), when);
        put("TIC101/Windup", loop.windup(), when);
        put("TIC101/NextStepIn", (int) loop.nextStepIn(now), when);
        put("StridePump/Running", pump, when);
        put("FootworkFlow/Rate", (float) Math.round(flow), when);
        put("AmmoVat/Level", (float) round(ammo, 1), when);
        put("BloodBank/Level", (float) round(blood, 1), when);
        put("BloodBank/Low", bloodLow, when);
        put("Line/State", line, when);
        put("Line/StateText", lineText, when);
        put("Line/ManDown", tripped, when);
        put("Line/DownDetail", downDetail, when);
        put("Trip/Active", drillStart != 0, when);
        put("Trip/Ends", drillStart == 0 ? null : new Date(drillEnds()), when);
        mirrorJson = mirror(now);
        if (!loopWritten) {
            p.updateValue("DemoPlant/TIC101/History", loopHistory(), QualityCode.Good, when);
            loopWritten = true;
        }
        if (now < nextSecond) {
            return;
        }
        nextSecond = now + 1000;
        put("_Info/About", "Frag Line A: a plant run by the featured player's game.", when);
        kpis(d, l, when);
        double[] sc = loop.scores();
        put("TIC101/Iae", (float) Math.round(sc[0]), when);
        put("TIC101/IaePid", (float) Math.round(sc[1]), when);
        put("TIC101/InTol", (float) Math.round(sc[2]), when);
        put("TIC101/InTolPid", (float) Math.round(sc[3]), when);
        if (now >= nextHistory) {
            nextHistory += HISTORY_STEP_MS;
            if (nextHistory < now) {
                nextHistory = now + HISTORY_STEP_MS;
            }
            hist("Kpi/CombatOeeHistory", now, l.present ? d.oee : 0);
            historyWritten = false;
        }
        if (!historyWritten) {
            for (Map.Entry<String, ArrayDeque<Object[]>> e : history.entrySet()) {
                p.updateValue("DemoPlant/" + e.getKey(), dataset(e.getValue()), QualityCode.Good, when);
            }
            historyWritten = true;
        }
    }

    /** The line's state from the player's life and the level; events go to the plant's log. */
    private void lineState(DemoFeatured.Live l, long[] ev, long now) {
        if (!l.present || l.state == 3) {
            tripped = false;
            idle = false;
            set(WAITING, "Waiting for a player");
            return;
        }
        if (ev[0] > 0 && !l.alive) {
            tripped = true;
            downDetail = l.lastDeath.isEmpty() ? "" : "by " + l.lastDeath;
        }
        if (ev[3] > 0) {
            idle = true;
            idleText = "Idle: level complete";
        }
        if ((ev[1] > 0 || ev[2] > 0) && l.alive && l.inLevel) {
            idle = false;
            tripped = false;
            if (now - startupAt > 10_000) {
                startupAt = now;
            }
        }
        if (l.alive && tripped) {   // back without a respawn seen (a missed sample): reset all the same
            tripped = false;
        }
        if (tripped) {
            set(TRIPPED, "Line tripped: man down" + (downDetail.isEmpty() ? "" : " (" + downDetail + ")"));
        } else if (!l.inLevel || idle) {
            set(IDLE, l.state == 2 ? "Idle: episode complete" : idle ? idleText : "Idle");
        } else if (l.paused) {
            set(IDLE, "Idle: game paused");
        } else if (now - startupAt < STARTUP_MS) {
            long t = now - startupAt;
            set(STARTING, t < 2000 ? "Starting up: Stride Pump" : t < 4000 ? "Starting up: Cardio Fans" : "Starting up: furnaces firing");
        } else {
            set(RUNNING, "Running");
        }
    }

    /** The line's state and its line in the log when it changes (the start-up's steps logged once). */
    private void set(String state, String text) {
        if (!state.equals(line) || !text.equals(lineText) && (state.equals(STARTING) || state.equals(IDLE))) {
            event(state.equals(RUNNING) ? "Line running" : text);
        }
        line = state;
        lineText = text;
    }

    private void kpis(DemoFeatured.Drive d, DemoFeatured.Live l, Date when) {
        boolean on = l.present && d.present;
        put("Kpi/UnitsProduced", on ? (int) d.kills : 0, when);
        put("Kpi/UnitsPerMin", (float) (on ? round(d.killsPerMin, 1) : 0), when);
        put("Kpi/ManDowns", on ? (int) d.deaths : 0, when);
        put("Kpi/HitYield", (float) (on ? Math.round(d.hitYield) : -1), when);
        put("Kpi/CombatOee", (float) (on ? Math.round(d.oee) : 0), when);
        put("Kpi/Availability", (float) (on ? Math.round(d.availability) : 0), when);
        put("Kpi/Performance", (float) (on ? Math.round(d.activity) : 0), when);
        put("Kpi/Quality", (float) (on ? (d.hitYield < 0 ? 100 : Math.round(d.hitYield)) : 0), when);
    }

    // ---------------------------------------------------------------- the plant's log

    private void event(String text) {
        synchronized (events) {
            events.addFirst(new Object[] {new Date(), text});
            while (events.size() > 40) {
                events.removeLast();
            }
        }
        if (provider != null) {
            Object[] t, x;
            synchronized (events) {
                int n = events.size();
                t = new Object[n];
                x = new Object[n];
                int i = 0;
                for (Object[] r : events) {
                    t[i] = r[0];
                    x[i] = r[1];
                    i++;
                }
            }
            provider.updateValue("DemoPlant/Line/Events", new BasicDataset(new String[] {"Time", "Text"},
                    new Class<?>[] {Date.class, String.class}, new Object[][] {t, x}), QualityCode.Good, new Date());
        }
    }

    /** TIC-101's last two minutes, a row a second: PV, SP, the band's bottom and width, OUT (to 100). */
    private BasicDataset loopHistory() {
        ArrayDeque<Object[]> rows = loop.history();
        int n = rows.size();
        Object[][] cols = new Object[6][n];
        int i = 0;
        for (Object[] r : rows) {
            for (int c = 0; c < 6; c++) {
                cols[c][i] = r[c];
            }
            i++;
        }
        return new BasicDataset(new String[] {"t_stamp", "PV", "SP", "BandLo", "BandW", "OUT"},
                new Class<?>[] {Date.class, Double.class, Double.class, Double.class, Double.class, Double.class}, cols);
    }

    private void put(String path, Object value, Date when) {
        if (written.containsKey(path) && Objects.equals(written.get(path), value)) {
            return;
        }
        provider.updateValue("DemoPlant/" + path, value, QualityCode.Good, when);
        written.put(path, value);
    }

    private static BasicDataset dataset(ArrayDeque<Object[]> rows) {
        int n = rows.size();
        Object[] t = new Object[n], v = new Object[n];
        int i = 0;
        for (Object[] r : rows) {
            t[i] = r[0];
            v[i] = r[1];
            i++;
        }
        return new BasicDataset(new String[] {"t_stamp", "value"}, new Class<?>[] {Date.class, Double.class}, new Object[][] {t, v});
    }

    private static double round(double v, int places) {
        double f = Math.pow(10, places);
        return Math.round(v * f) / f;
    }

    /** For the play page's mirror (made each tick, read once a second). */
    String mirrorJson() {
        return mirrorJson;
    }

    /**
     * The mirror: TIC-101 as its faceplate shows it (PV, SP, the band and the High limit, OUT, the
     * PID's figure, WINDUP, the scores), the Windup Furnace's Zone 3 and its heat from damage taken,
     * the manual trip, and the line's state (a trip says how, never by whom by name).
     */
    private String mirror(long now) {
        double[] sc = loop.scores();
        long ends = drillEnds();
        return String.format(Locale.ROOT, "{\"loop\":\"TIC-101\",\"name\":%s,\"mode\":%s,"
                        + "\"pv\":%.1f,\"sp\":%.1f,\"hi\":%.1f,\"band\":%.1f,\"out\":%.0f,\"pid\":%.0f,\"pidRate\":%.0f,\"windup\":%b,"
                        + "\"iae\":%.0f,\"iaePid\":%.0f,\"inTol\":%.0f,\"inTolPid\":%.0f,\"nextStepIn\":%d,"
                        + "\"windupZ3\":%.1f,\"windupHeat\":%.1f,\"drill\":%b,\"drillEndsInS\":%d,\"line\":%s,\"lineText\":%s,"
                        + "\"downDetail\":%s,\"pump\":%b,\"fans\":%s}",
                DemoExtension.json(SMELTER), DemoExtension.json(loop.mode()), loop.pv(), loop.sp(), DemoLoop.HI, DemoLoop.BAND, loop.out(),
                loop.pid(), loop.pidRate(), loop.windup(), sc[0], sc[1], sc[2], sc[3], loop.nextStepIn(now), temps[2], windupHeat,
                drillStart != 0, ends == 0 ? 0 : Math.max(0, (ends - now) / 1000), DemoExtension.json(line), DemoExtension.json(lineText),
                DemoExtension.json(downDetail), pump, DemoExtension.json(fanState));
    }
}
