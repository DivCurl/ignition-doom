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

import com.doom.common.ISessionRunner;
import com.inductiveautomation.ignition.common.config.BasicBoundPropertySet;
import com.inductiveautomation.ignition.common.config.PropertyValue;
import com.inductiveautomation.ignition.common.model.values.QualityCode;
import com.inductiveautomation.ignition.common.sqltags.model.types.DataType;
import com.inductiveautomation.ignition.common.tags.config.properties.WellKnownTagProps;
import com.inductiveautomation.ignition.common.tags.model.TagPath;
import com.inductiveautomation.ignition.gateway.tags.managed.ManagedTagProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Date;
import java.util.Locale;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * Demo build only: the command tags in [GameDoom]DemoLink/, the only tags in the provider anyone may
 * write. Each has a write handler with one fixed meaning (trip or clear the Windup Furnace, TIC-101's
 * setpoint, spawn imps, a HUD message, pause, restart the level), acts only on the featured game, refuses everything
 * while demo mode is off, takes one command per 2 seconds at most, and leaves its result in
 * LastCommand, LastResult and LastTime. The message is kept to the characters Doom's HUD font has.
 */
final class DemoLink {

    private static final Logger logger = LoggerFactory.getLogger("DOOM.Demo");
    static final String DOC = "Commands from Perspective to the game and the demo plant.";
    static final long MIN_GAP_MS = 2000;
    static final int MESSAGE_MAX = 60;
    static final int MAX_IMPS = 5;
    /** Who a message from Perspective is from, on the game's message line */
    static final String SPEAKER = "PLANT-GW-01";

    private final DemoPlant plant;
    private final Supplier<ISessionRunner> game;
    private final BooleanSupplier on;
    private ManagedTagProvider provider;
    private long last;
    private long refused;

    DemoLink(DemoPlant plant, Supplier<ISessionRunner> game, BooleanSupplier on) {
        this.plant = plant;
        this.game = game;
        this.on = on;
    }

    void configure(ManagedTagProvider p) {
        provider = p;
        command("TripFurnace", DataType.Boolean);
        command("ClearTrip", DataType.Boolean);
        command("TIC101SP", DataType.Float4);
        command("SpawnImps", DataType.Int4);
        command("Message", DataType.String);
        command("Pause", DataType.Boolean);
        command("RestartLevel", DataType.Boolean);
        status("LastCommand", DataType.String);
        status("LastResult", DataType.String);
        status("LastTime", DataType.DateTime);
        status("Refused", DataType.Int8);
        Date now = new Date();
        for (String n : new String[] {"TripFurnace", "ClearTrip", "Pause", "RestartLevel"}) {
            p.updateValue("DemoLink/" + n, false, QualityCode.Good, now);
        }
        p.updateValue("DemoLink/SpawnImps", 0, QualityCode.Good, now);
        p.updateValue("DemoLink/TIC101SP", (float) DemoLoop.SP_START, QualityCode.Good, now);
        p.updateValue("DemoLink/Message", "", QualityCode.Good, now);
        p.updateValue("DemoLink/LastCommand", "", QualityCode.Good, now);
        p.updateValue("DemoLink/LastResult", "No command yet", QualityCode.Good, now);
        p.updateValue("DemoLink/LastTime", now, QualityCode.Good, now);
        p.updateValue("DemoLink/Refused", 0L, QualityCode.Good, now);
    }

    private void command(String name, DataType type) {
        status(name, type);
        provider.registerWriteHandler("DemoLink/" + name, (TagPath target, Object value) -> write(name, value));
    }

    private void status(String name, DataType type) {
        provider.configureTag("DemoLink/" + name, new BasicBoundPropertySet(new PropertyValue(WellKnownTagProps.DataType, type),
                new PropertyValue(WellKnownTagProps.Documentation, DOC)));
    }

    /** A write to one of the command tags (the tag system's thread). */
    private synchronized QualityCode write(String name, Object value) {
        long now = System.currentTimeMillis();
        if (!on.getAsBoolean()) {
            return refuse(name, "Refused: demo mode is off");
        }
        boolean flag = value instanceof Boolean ? (Boolean) value : value != null && "true".equalsIgnoreCase(value.toString().trim());
        String text = value == null ? "" : value.toString();
        // A momentary button writes true, then the module sets it back: false is no command
        if (isMomentary(name) && !flag) {
            provider.updateValue("DemoLink/" + name, false, QualityCode.Good, new Date(now));
            return QualityCode.Good;
        }
        if (now - last < MIN_GAP_MS) {
            return refuse(name, "Refused: one command per 2 seconds");
        }
        ISessionRunner g = game.get();
        String result;
        Object kept = value;
        switch (name) {
            case "TripFurnace":
                result = plant.trip() ? "OK: Windup Furnace overheating" : "Refused: tripped already";
                break;
            case "ClearTrip":
                result = plant.clear() ? "OK: trip cleared, the Windup Furnace cools down" : "Refused: nothing to clear";
                break;
            case "TIC101SP": {
                double v;
                try {
                    v = value instanceof Number ? ((Number) value).doubleValue() : Double.parseDouble(text.trim());
                } catch (NumberFormatException e) {
                    v = Double.NaN;
                }
                result = plant.writeSetpoint(v);
                kept = Double.isNaN(v) ? (Object) text.trim() : (Object) (float) (Math.round(v * 2) / 2.0);
                break;
            }
            case "SpawnImps": {
                int n;
                try {
                    n = value instanceof Number ? ((Number) value).intValue() : Integer.parseInt(text.trim());
                } catch (NumberFormatException e) {
                    n = 0;
                }
                if (n < 1 || n > MAX_IMPS) {
                    result = "Refused: SpawnImps takes 1 to " + MAX_IMPS;
                } else if (g == null) {
                    result = "Refused: no game on screen";
                } else if (!g.spawnMonsters("imp", n)) {
                    result = "Refused: the player isn't in a level";
                } else {
                    result = "OK: " + n + (n == 1 ? " imp" : " imps") + " in front of the player";
                }
                kept = Math.max(0, Math.min(MAX_IMPS, n));
                break;
            }
            case "Message": {
                String clean = messageText(text);
                if (clean.isEmpty()) {
                    result = "Refused: nothing to send";
                } else if (g == null) {
                    result = "Refused: no game on screen";
                } else if (!g.showMessage(SPEAKER + ": " + clean)) {
                    result = "Refused: the player isn't in a level";
                } else {
                    result = "OK: on the player's screen";
                }
                kept = clean;
                break;
            }
            case "Pause":
                if (g == null) {
                    result = "Refused: no game on screen";
                } else if (!g.setPaused(flag)) {
                    result = "Refused: the player isn't in a level";
                } else {
                    result = flag ? "OK: game paused" : "OK: game resumed";
                }
                kept = flag;
                break;
            case "RestartLevel":
                if (g == null) {
                    result = "Refused: no game on screen";
                } else if (!g.restartLevel()) {
                    result = "Refused: the player isn't in a level";
                } else {
                    result = "OK: the level starts over";
                }
                break;
            default:
                return QualityCode.Bad_AccessDenied;
        }
        Date when = new Date(now);
        boolean ok = result.startsWith("OK");
        if (ok) {
            last = now;
        }
        if (isMomentary(name)) {
            provider.updateValue("DemoLink/" + name, false, QualityCode.Good, when);
        } else if (ok) {
            provider.updateValue("DemoLink/" + name, kept, QualityCode.Good, when);
        }
        String shown = name + (isMomentary(name) ? " = true" : " = " + (kept instanceof String ? "\"" + kept + "\"" : String.valueOf(kept)));
        provider.updateValue("DemoLink/LastCommand", shown, QualityCode.Good, when);
        provider.updateValue("DemoLink/LastResult", result, QualityCode.Good, when);
        provider.updateValue("DemoLink/LastTime", when, QualityCode.Good, when);
        if (!ok) {
            refused++;
            provider.updateValue("DemoLink/Refused", refused, QualityCode.Good, when);
        }
        logger.info("DOOM demo: DemoLink/{}: {}", name, result);
        return ok ? QualityCode.Good : QualityCode.Bad_AccessDenied;
    }

    private QualityCode refuse(String name, String why) {
        refused++;
        Date when = new Date();
        provider.updateValue("DemoLink/LastCommand", name, QualityCode.Good, when);
        provider.updateValue("DemoLink/LastResult", why, QualityCode.Good, when);
        provider.updateValue("DemoLink/LastTime", when, QualityCode.Good, when);
        provider.updateValue("DemoLink/Refused", refused, QualityCode.Good, when);
        if (isMomentary(name)) {
            provider.updateValue("DemoLink/" + name, false, QualityCode.Good, when);
        }
        return QualityCode.Bad_AccessDenied;
    }

    /** The buttons whose tag goes back to false once acted on (Pause holds its state). */
    private static boolean isMomentary(String name) {
        return name.equals("TripFurnace") || name.equals("ClearTrip") || name.equals("RestartLevel");
    }

    /**
     * A message Doom's HUD font can draw: upper case, a space and the font's printable characters
     * ('!' to '_'), at most 60 of them, runs of spaces made one.
     */
    static String messageText(String s) {
        StringBuilder sb = new StringBuilder();
        String u = s.toUpperCase(Locale.ROOT);
        for (int i = 0; i < u.length() && sb.length() < MESSAGE_MAX; i++) {
            char c = u.charAt(i);
            if (c == ' ' || c >= '!' && c <= '_') {
                sb.append(c);
            }
        }
        return sb.toString().replaceAll(" {2,}", " ").trim();
    }
}
