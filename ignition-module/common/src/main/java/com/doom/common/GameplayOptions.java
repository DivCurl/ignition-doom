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

package com.doom.common;

import java.util.function.Function;

/**
 * Per-game options chosen on the landing page and fixed for the life of a
 * session or match.
 *
 * <p>Mouselook and autoaim change the game simulation (where shots go), so in a
 * deathmatch the host's choice is a rule for every player, like ZDoom's
 * "allow freelook" / "allow autoaim" server settings. Purely visual or
 * per-player preferences (crosshair, invert Y, sensitivity) are not here.
 *
 * <p>The loadout (start with full health, armor and weapons) is single player
 * only: a match never takes it ({@link #withoutLoadout()}), nor does a game
 * started from a save.
 *
 * <p>Plain Java on purpose: lives in common.jar (parent class loader) so the
 * gateway and the engine side can both use it.
 */
public final class GameplayOptions {

    /** Query parameter names. */
    public static final String PARAM_MOUSELOOK = "mlook";
    public static final String PARAM_AUTOAIM   = "autoaim";
    public static final String PARAM_LOADOUT   = "loadout";

    /** Defaults: GZDoom-style mouselook on, vanilla autoaim on, the usual pistol start. */
    public static final GameplayOptions DEFAULTS = new GameplayOptions(true, true, false);

    private final boolean mouselook;
    private final boolean autoaim;
    private final boolean loadout;

    public GameplayOptions(boolean mouselook, boolean autoaim) {
        this(mouselook, autoaim, false);
    }

    public GameplayOptions(boolean mouselook, boolean autoaim, boolean loadout) {
        this.mouselook = mouselook;
        this.autoaim   = autoaim;
        this.loadout   = loadout;
    }

    /** Vertical mouse movement controls the view pitch (freelook). */
    public boolean isMouselook() { return mouselook; }

    /** Vanilla vertical autoaim for player attacks. */
    public boolean isAutoaim() { return autoaim; }

    /**
     * Single player: the new game's first level begins with every weapon the game has, full
     * ammo, 200 blue armor (Doom's IDFA) and 100 health, and again each time the player dies
     * there. Not on a loaded save.
     */
    public boolean isLoadout() { return loadout; }

    /** The same options without the loadout (a match, or a game started from a save). */
    public GameplayOptions withoutLoadout() {
        return loadout ? new GameplayOptions(mouselook, autoaim, false) : this;
    }

    /**
     * Reads options from query parameters; a missing or unrecognised value
     * keeps the default. Accepts 1/0, true/false, on/off.
     */
    public static GameplayOptions fromParams(Function<String, String> param) {
        return new GameplayOptions(
            parseFlag(param.apply(PARAM_MOUSELOOK), DEFAULTS.mouselook),
            parseFlag(param.apply(PARAM_AUTOAIM),   DEFAULTS.autoaim),
            parseFlag(param.apply(PARAM_LOADOUT),   DEFAULTS.loadout));
    }

    /** Query-string fragment, starting with '&', that round-trips through {@link #fromParams}. */
    public String toQuery() {
        return "&" + PARAM_MOUSELOOK + "=" + (mouselook ? 1 : 0)
             + "&" + PARAM_AUTOAIM   + "=" + (autoaim   ? 1 : 0)
             + (loadout ? "&" + PARAM_LOADOUT + "=1" : "");
    }

    static boolean parseFlag(String v, boolean dflt) {
        if (v == null) return dflt;
        switch (v.trim().toLowerCase()) {
            case "1": case "true": case "on": case "yes":  return true;
            case "0": case "false": case "off": case "no": return false;
            default: return dflt;
        }
    }

    @Override
    public String toString() {
        return "mouselook=" + (mouselook ? "on" : "off") + ", autoaim=" + (autoaim ? "on" : "off")
             + (loadout ? ", loadout=on" : "");
    }
}
