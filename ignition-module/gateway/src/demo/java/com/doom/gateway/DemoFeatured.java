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

/**
 * Demo build only: the featured player's numbers in [GameDoom]Featured/: the single-player game on
 * the presenter's screen ({@link DemoExtension#featuredSession}). The engine is asked 5 times a
 * second ({@link ISessionRunner#playerState}, a snapshot the game thread takes: health, armor,
 * weapon and ammo, the level's tally, where the player is and looks, and the counts of shots, damage
 * and deaths); each tag is written only when it changed. No names: Label is "Player 1".
 * <p>
 * For the demo plant: {@link Live} at that rate (the moving parts, and whether the weapon in hand can
 * fire: TIC-101's actuator), and {@link Drive} once a second (rates over the last minutes: shots and
 * damage a minute, kills, speed, the hit yield, OEE).
 */
final class DemoFeatured {

    static final String DOC = "The featured player: the game on the presenter's screen.";
    /** Moving, for the plant: faster than this (map units a second; walking is about 280, running 500) */
    static final double MOVING = 40;
    static final String[] WEAPONS = {"Fist", "Pistol", "Shotgun", "Chaingun", "Rocket Launcher", "Plasma Rifle", "BFG 9000",
            "Chainsaw", "Super Shotgun"};
    /** Each weapon's ammo type (ammotype_t: 0 bullets, 1 shells, 2 cells, 3 rockets), -1 none */
    static final int[] WEAPON_AMMO = {-1, 0, 1, 0, 3, 2, 2, -1, 1};
    static final String[] AMMO = {"Bullets", "Shells", "Cells", "Rockets"};
    /** The game's monsters by thing type, as a death's detail says them: never a name */
    static final Map<String, String> KILLERS = Map.ofEntries(
            Map.entry("MT_POSSESSED", "a zombieman"), Map.entry("MT_SHOTGUY", "a shotgun guy"), Map.entry("MT_CHAINGUY", "a heavy weapon dude"),
            Map.entry("MT_TROOP", "an imp"), Map.entry("MT_SERGEANT", "a demon"), Map.entry("MT_SHADOWS", "a spectre"),
            Map.entry("MT_SKULL", "a lost soul"), Map.entry("MT_HEAD", "a cacodemon"), Map.entry("MT_BRUISER", "a baron of hell"),
            Map.entry("MT_KNIGHT", "a hell knight"), Map.entry("MT_BABY", "an arachnotron"), Map.entry("MT_SPIDER", "the spider mastermind"),
            Map.entry("MT_CYBORG", "the cyberdemon"), Map.entry("MT_PAIN", "a pain elemental"), Map.entry("MT_UNDEAD", "a revenant"),
            Map.entry("MT_FATSO", "a mancubus"), Map.entry("MT_VILE", "an arch-vile"), Map.entry("MT_WOLFSS", "an SS guard"),
            Map.entry("MT_BARREL", "a barrel"), Map.entry("self", "own fire"));
    private static final int SAMPLES = 180;

    /** The featured player right now, 5 times a second (a new object each time). */
    static final class Live {
        boolean present, alive, inLevel, paused;
        /** 0 level, 1 intermission, 2 finale, 3 title */
        int state = 3, health, ammo, ammoMax;
        /** The weapon in hand (weapontype_t order, -1 none), and why it can't fire now: being changed, or too little ammo */
        int weapon = -1;
        boolean switching, dry;
        double speed;
        /** Totals that only grow while the same game is featured: the shots' damage (heat), damage taken */
        long heat, taken;
        /** When the last shot and the last hurt were seen (0: none) */
        long lastShot, lastHurt;
        /** Events seen (they only grow): deaths, back alive, a level begun, a level left */
        long deathSeq, spawnSeq, levelStartSeq, levelEndSeq;
        String lastDeath = "";
    }

    /** What the featured player is doing, once a second, for the plant's KPIs. */
    static final class Drive {
        boolean present;
        long shots, kills, deaths, dealt, taken;
        double shotsPerMin, damagePerMin, killsPerMin, moveRate, hitYield = -1, availability, activity, oee;
    }

    private ManagedTagProvider provider;
    private final Map<String, Object> written = new HashMap<>();
    private final ArrayDeque<double[]> samples = new ArrayDeque<>();   // {t, shots, taken, kills, speed, dealt, heat, alive, active}
    private volatile Live live = new Live();
    private volatile Drive drive = new Drive();
    // The game followed, and its running counts
    private String session;
    private long shots, heat, dealt, taken, deaths, kills;
    /** The counts when the game was first featured: the totals count from there */
    private long shots0, dealt0, taken0;
    private int lastKills, lastShotTic = -1, lastMap = -1, lastLevelTime;
    private boolean wasAlive = true;
    private int lastState = 3;
    private long deathSeq, spawnSeq, levelStartSeq, levelEndSeq, lastShotAt, lastHurtAt;
    private String lastDeath = "";
    private double yawSmooth = Double.NaN, lastHeading, speedSum;
    private int speedN;
    private long lastSlow;

    void configure(ManagedTagProvider p) {
        provider = p;
        for (String[] t : new String[][] {
                {"Label", "s"}, {"Slot", "i"}, {"Alive", "b"}, {"GameState", "s"}, {"Paused", "b"}, {"Health", "i"}, {"Armor", "i"},
                {"ArmorType", "s"}, {"Weapon", "s"}, {"Ammo", "i"}, {"AmmoMax", "i"}, {"MonstersKilled", "i"}, {"MonstersTotal", "i"},
                {"Items", "i"}, {"ItemsTotal", "i"}, {"Secrets", "i"}, {"SecretsTotal", "i"}, {"Kills", "i"}, {"Deaths", "i"},
                {"Map", "s"}, {"LevelName", "s"}, {"LevelTime", "i"}, {"Par", "i"}, {"Yaw", "f"}, {"YawSmooth", "f"}, {"Speed", "f"},
                {"PosX", "f"}, {"PosY", "f"}, {"Radar", "d"}, {"ShotsFired", "i"}, {"DamageDealt", "i"}, {"DamageTaken", "i"},
                {"HitYield", "f"}, {"Firing", "b"}, {"LastDeath", "s"}, {"ShotsPerMin", "f"}, {"DamagePerMin", "f"}, {"KillsPerMin", "f"},
                {"MoveRate", "f"}, {"Spawned", "i"}, {"_Info/About", "s"}}) {
            DataType type = t[1].equals("s") ? DataType.String : t[1].equals("i") ? DataType.Int4 : t[1].equals("b") ? DataType.Boolean
                    : t[1].equals("f") ? DataType.Float4 : DataType.DataSet;
            p.configureTag("Featured/" + t[0], new BasicBoundPropertySet(new PropertyValue(WellKnownTagProps.DataType, type),
                    new PropertyValue(WellKnownTagProps.Documentation, DOC)));
        }
        for (String a : AMMO) {
            for (String k : new String[] {a, a + "Max"}) {
                p.configureTag("Featured/Ammo/" + k, new BasicBoundPropertySet(new PropertyValue(WellKnownTagProps.DataType, DataType.Int4),
                        new PropertyValue(WellKnownTagProps.Documentation, DOC)));
            }
        }
        none();
    }

    Live live() {
        return live;
    }

    /** Where the featured player is and looks (map units; the angle in Doom's degrees, 0 east), for its own play page. */
    String where() {
        return where;
    }

    private volatile String where = "null";

    Drive drive() {
        return drive;
    }

    // ---------------------------------------------------------------- 5 times a second

    /** The featured game's state now (its id and engine), or none. */
    synchronized void poll(String id, ISessionRunner engine) {
        if (provider == null) {
            return;
        }
        Map<String, Object> s = null;
        try {
            s = engine == null ? null : engine.playerState();
        } catch (RuntimeException | LinkageError e) {
            s = null;
        }
        if (id == null || s == null) {
            if (session != null) {
                none();
            }
            return;
        }
        long now = System.currentTimeMillis();
        Date when = new Date(now);
        if (!id.equals(session)) {   // another game: its counts start from where it is
            session = id;
            shots = n(s, "shots");
            heat = n(s, "heat");
            dealt = n(s, "dealt");
            taken = n(s, "taken");
            deaths = n(s, "deaths");
            shots0 = shots;
            dealt0 = dealt;
            taken0 = taken;
            kills = 0;
            lastKills = i(s, "kills");
            lastShotTic = i(s, "shotTic");
            lastMap = -1;
            wasAlive = b(s, "alive");
            lastState = i(s, "state");
            samples.clear();
            yawSmooth = Double.NaN;
        }
        int state = i(s, "state");
        boolean alive = b(s, "alive") && state != 3;
        // Events: deaths and back alive, a level begun (another map, or the same one started over), a level left
        long d = n(s, "deaths");
        if (d > deaths) {
            deathSeq += d - deaths;
            String a = String.valueOf(s.getOrDefault("attacker", ""));
            lastDeath = a.isEmpty() ? "the level" : KILLERS.getOrDefault(a, "a monster");
        }
        deaths = d;
        if (alive && !wasAlive && state == 0) {
            spawnSeq++;
        }
        wasAlive = alive;
        int map = i(s, "episode") * 100 + i(s, "map");
        int levelTime = i(s, "levelTime");
        if (state == 0 && (map != lastMap || levelTime < lastLevelTime)) {
            levelStartSeq++;
        }
        if (state == 0) {
            lastMap = map;
            lastLevelTime = levelTime;
        }
        if (lastState == 0 && (state == 1 || state == 2)) {
            levelEndSeq++;
        }
        lastState = state;
        int shotTic = i(s, "shotTic");
        if (shotTic != lastShotTic && shotTic >= 0) {
            lastShotAt = now;
        }
        lastShotTic = shotTic;
        long t = n(s, "taken");
        if (t > taken) {
            lastHurtAt = now;
        }
        taken = t;
        shots = n(s, "shots");
        heat = n(s, "heat");
        dealt = n(s, "dealt");
        int k = i(s, "kills");
        kills += k >= lastKills ? k - lastKills : k;   // a new level counts from 0 again
        lastKills = k;

        int weapon = i(s, "weapon");
        int[] ammo = (int[]) s.getOrDefault("ammo", new int[4]);
        int[] maxAmmo = (int[]) s.getOrDefault("maxAmmo", new int[4]);
        int at = weapon >= 0 && weapon < WEAPON_AMMO.length ? WEAPON_AMMO[weapon] : -1;
        double speed = f(s, "speed");

        Live l = new Live();
        l.present = true;
        l.alive = alive;
        l.state = state;
        l.inLevel = state == 0;
        l.paused = b(s, "paused");
        l.health = i(s, "health");
        l.ammo = at >= 0 ? ammo[at] : -1;
        l.ammoMax = at >= 0 ? maxAmmo[at] : 0;
        l.weapon = weapon;
        l.switching = alive && b(s, "switching");
        l.dry = alive && b(s, "dry");
        l.speed = alive && !l.paused ? speed : 0;
        l.heat = heat;
        l.taken = taken;
        l.lastShot = lastShotAt;
        l.lastHurt = lastHurtAt;
        l.deathSeq = deathSeq;
        l.spawnSeq = spawnSeq;
        l.levelStartSeq = levelStartSeq;
        l.levelEndSeq = levelEndSeq;
        l.lastDeath = lastDeath;
        live = l;
        where = String.format(Locale.ROOT, "{\"x\":%.0f,\"y\":%.0f,\"angle\":%.1f,\"state\":%d,\"alive\":%b,\"health\":%d}",
                f(s, "x"), f(s, "y"), f(s, "angle"), state, alive, l.health);
        speedSum += l.speed;
        speedN++;

        // The fast tags: where the player looks and is, the radar, the vitals
        double angle = f(s, "angle");
        double heading = ((90 - angle) % 360 + 360) % 360;   // a compass: 0 north (+Y), 90 east, clockwise
        if (Double.isNaN(yawSmooth)) {
            yawSmooth = heading;
        } else {
            double step = heading - lastHeading;
            step = ((step + 540) % 360) - 180;   // the short way round
            yawSmooth += step;
        }
        lastHeading = heading;
        put("Yaw", (float) Math.round(heading), when);
        put("YawSmooth", (float) (Math.round(yawSmooth * 10) / 10.0), when);
        put("Speed", (float) Math.round(l.speed), when);
        put("PosX", (float) Math.round(f(s, "x")), when);
        put("PosY", (float) Math.round(f(s, "y")), when);
        radar(s, when);
        put("Alive", alive, when);
        put("Health", Math.max(0, l.health), when);
        put("Armor", i(s, "armor"), when);
        put("Weapon", weapon >= 0 && weapon < WEAPONS.length ? WEAPONS[weapon] : "", when);
        put("Ammo", at >= 0 ? ammo[at] : 0, when);
        put("AmmoMax", at >= 0 ? maxAmmo[at] : 0, when);
        put("Firing", lastShotAt > 0 && now - lastShotAt < 700, when);
        put("Paused", l.paused, when);
        if (now - lastSlow >= 1000) {
            lastSlow = now;
            slow(s, l, ammo, maxAmmo, when, now);
        }
    }

    /** Once a second: the rest of the tags, and the rates for the plant. */
    private void slow(Map<String, Object> s, Live l, int[] ammo, int[] maxAmmo, Date when, long now) {
        int state = l.state;
        put("Label", "Player 1", when);
        put("Slot", 1, when);
        put("GameState", state == 0 ? "level" : state == 1 ? "intermission" : state == 2 ? "finale" : "title", when);
        int type = i(s, "armorType");
        put("ArmorType", i(s, "armor") <= 0 ? "none" : type == 2 ? "blue" : type == 1 ? "green" : "none", when);
        for (int a = 0; a < 4; a++) {
            put("Ammo/" + AMMO[a], ammo[a], when);
            put("Ammo/" + AMMO[a] + "Max", maxAmmo[a], when);
        }
        put("MonstersKilled", i(s, "kills"), when);
        put("MonstersTotal", i(s, "totalKills"), when);
        put("Items", i(s, "items"), when);
        put("ItemsTotal", i(s, "totalItems"), when);
        put("Secrets", i(s, "secrets"), when);
        put("SecretsTotal", i(s, "totalSecrets"), when);
        boolean commercial = b(s, "commercial");
        String map = commercial ? String.format(Locale.ROOT, "MAP%02d", i(s, "map")) : "E" + i(s, "episode") + "M" + i(s, "map");
        put("LevelName", state == 3 ? "" : levelName(String.valueOf(s.getOrDefault("title", ""))), when);   // before Map: a script on Map reads it
        put("Map", state == 3 ? "" : map, when);
        put("LevelTime", i(s, "levelTime"), when);
        put("Par", i(s, "par"), when);
        put("Spawned", i(s, "spawned"), when);
        put("LastDeath", lastDeath, when);

        // The rates: a sample a second, the last 3 minutes kept
        double avgSpeed = speedN == 0 ? 0 : speedSum / speedN;
        speedSum = 0;
        speedN = 0;
        boolean active = l.alive && (avgSpeed > MOVING || lastShotAt > 0 && now - lastShotAt < 1500);
        samples.addLast(new double[] {now, shots, taken, kills, avgSpeed, dealt, heat, l.alive ? 1 : 0, active ? 1 : 0});
        while (samples.size() > SAMPLES) {
            samples.removeFirst();
        }
        Drive d = new Drive();
        d.present = true;
        d.shots = shots - shots0;
        d.kills = kills;
        d.deaths = l.deathSeq;
        d.dealt = dealt - dealt0;
        d.taken = taken - taken0;
        d.shotsPerMin = since(1, 60);
        d.damagePerMin = since(2, 60);
        d.killsPerMin = since(3, 180) / 3.0;
        d.moveRate = average(4, 10);
        double fired = since(6, 180);
        d.hitYield = fired >= 30 ? Math.min(100, 100.0 * since(5, 180) / fired) : -1;
        d.availability = 100.0 * average(7, 180);
        d.activity = aliveShare(60);
        d.oee = d.availability * d.activity * (d.hitYield < 0 ? 100 : d.hitYield) / 10000.0;
        drive = d;
        put("Kills", (int) kills, when);
        put("Deaths", (int) l.deathSeq, when);
        put("ShotsFired", (int) d.shots, when);
        put("DamageDealt", (int) d.dealt, when);
        put("DamageTaken", (int) d.taken, when);
        put("HitYield", (float) (Math.round(d.hitYield * 10) / 10.0), when);
        put("ShotsPerMin", (float) Math.round(d.shotsPerMin), when);
        put("DamagePerMin", (float) Math.round(d.damagePerMin), when);
        put("KillsPerMin", (float) (Math.round(d.killsPerMin * 10) / 10.0), when);
        put("MoveRate", (float) Math.round(d.moveRate), when);
    }

    /** How much a count grew over the last seconds. */
    private double since(int col, int seconds) {
        double[] last = samples.peekLast();
        if (last == null) {
            return 0;
        }
        double from = last[col];
        for (double[] r : samples) {
            if (last[0] - r[0] <= seconds * 1000.0) {
                from = r[col];
                break;
            }
        }
        return Math.max(0, last[col] - from);
    }

    /** A column's average over the last seconds. */
    private double average(int col, int seconds) {
        double[] last = samples.peekLast();
        if (last == null) {
            return 0;
        }
        double sum = 0;
        int n = 0;
        for (double[] r : samples) {
            if (last[0] - r[0] < seconds * 1000.0) {
                sum += r[col];
                n++;
            }
        }
        return n == 0 ? 0 : sum / n;
    }

    /** Percent of the last seconds alive that were active (moving or firing). */
    private double aliveShare(int seconds) {
        double[] last = samples.peekLast();
        if (last == null) {
            return 0;
        }
        int alive = 0, active = 0;
        for (double[] r : samples) {
            if (last[0] - r[0] < seconds * 1000.0 && r[7] > 0) {
                alive++;
                active += r[8] > 0 ? 1 : 0;
            }
        }
        return alive == 0 ? 0 : 100.0 * active / alive;
    }

    /** "E1M1: Hangar" is Hangar, "level 1: entryway" is Entryway. */
    static String levelName(String title) {
        int c = title.indexOf(':');
        String n = (c >= 0 ? title.substring(c + 1) : title).trim();
        return n.isEmpty() ? "" : Character.toUpperCase(n.charAt(0)) + n.substring(1);
    }

    /** Live monsters around the player: offsets in map units (+Y north as on the automap). */
    private void radar(Map<String, Object> s, Date when) {
        Object o = s.get("radar");
        double[][] rows = o instanceof double[][] ? (double[][]) o : new double[0][];
        Object[] dx = new Object[rows.length], dy = new Object[rows.length];
        for (int k = 0; k < rows.length; k++) {
            dx[k] = (double) Math.round(rows[k][0]);
            dy[k] = (double) Math.round(rows[k][1]);
        }
        String key = java.util.Arrays.deepToString(new Object[] {dx, dy});
        if (Objects.equals(written.get("Radar"), key)) {
            return;
        }
        provider.updateValue("Featured/Radar", new BasicDataset(new String[] {"DX", "DY"}, new Class<?>[] {Double.class, Double.class},
                new Object[][] {dx, dy}), QualityCode.Good, when);
        written.put("Radar", key);
    }

    /** No game featured: the tags at rest. */
    synchronized void none() {
        if (provider == null) {
            return;
        }
        session = null;
        Date when = new Date();
        put("Label", "No player", when);
        put("Slot", 0, when);
        put("Alive", false, when);
        put("GameState", "none", when);
        put("Paused", false, when);
        for (String k : new String[] {"Health", "Armor", "Ammo", "AmmoMax", "MonstersKilled", "MonstersTotal", "Items", "ItemsTotal",
                "Secrets", "SecretsTotal", "Kills", "Deaths", "LevelTime", "Par", "ShotsFired", "DamageDealt", "DamageTaken", "Spawned"}) {
            put(k, 0, when);
        }
        for (String a : AMMO) {
            put("Ammo/" + a, 0, when);
            put("Ammo/" + a + "Max", 0, when);
        }
        for (String k : new String[] {"Yaw", "YawSmooth", "Speed", "PosX", "PosY", "ShotsPerMin", "DamagePerMin", "KillsPerMin", "MoveRate"}) {
            put(k, 0f, when);
        }
        put("HitYield", -1f, when);
        put("ArmorType", "none", when);
        put("Weapon", "", when);
        put("Map", "", when);
        put("LevelName", "", when);
        put("LastDeath", "", when);
        put("Firing", false, when);
        put("_Info/About", "The player whose game is on the presenter's screen.", when);
        radar(Map.of(), when);
        live = new Live();
        drive = new Drive();
        where = "null";
        samples.clear();
        yawSmooth = Double.NaN;
    }

    private void put(String path, Object value, Date when) {
        if (written.containsKey(path) && Objects.equals(written.get(path), value)) {
            return;
        }
        provider.updateValue("Featured/" + path, value, QualityCode.Good, when);
        written.put(path, value);
    }

    private static int i(Map<String, Object> s, String k) {
        Object o = s.get(k);
        return o instanceof Number ? ((Number) o).intValue() : 0;
    }

    private static long n(Map<String, Object> s, String k) {
        Object o = s.get(k);
        return o instanceof Number ? ((Number) o).longValue() : 0;
    }

    private static double f(Map<String, Object> s, String k) {
        Object o = s.get(k);
        return o instanceof Number ? ((Number) o).doubleValue() : 0;
    }

    private static boolean b(Map<String, Object> s, String k) {
        return Boolean.TRUE.equals(s.get(k));
    }
}
