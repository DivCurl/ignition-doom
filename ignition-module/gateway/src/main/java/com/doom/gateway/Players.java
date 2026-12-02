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

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Signed-in players: a name and a password, kept on the gateway as nothing but a folder. The
 * player's id is derived from both (a slow salted hash: PBKDF2 with a key of the gateway's own),
 * so the same name and password find the same player from any browser and the password is never
 * stored; the id is the browser's sign-in (cookie), and the folder, user-lib/doom/players/FOLDER/,
 * is named by a hash of the id, so a folder's name (in a listing, a backup or the log) doesn't
 * sign anyone in. Two players may share a name: with different passwords they are different
 * players. Each folder holds {@value #INFO} (the name as first typed, when the player was created
 * and last played) and a folder of saves per game ({@code DOOM2/}, {@code DOOM2+wow/} for a game
 * with a PWAD), each with DOOM's six slots and a picture of each.
 * <p>
 * A player who hasn't played for the admin's number of days loses their saves (the folder and the
 * sign-in stay): {@link #sweep}, every hour. Anonymous players have no folder here: their games
 * save in a folder of the game's own, deleted when it ends (SessionManager).
 */
final class Players {

    private static final Logger logger = LoggerFactory.getLogger("DOOM.Players");

    /** The browser's sign-in: the player's id */
    static final String COOKIE = "doomplayer";
    static final Pattern ID = Pattern.compile("[a-f0-9]{32}");
    static final Pattern NAME = Pattern.compile("[A-Za-z0-9 _.-]{1,15}");
    static final int MIN_PASSWORD = 6;
    static final String INFO = "player.properties";
    /** A game's save folder in a player's: the IWAD's name, and "+" and the PWAD's with one */
    static final Pattern GAME = Pattern.compile("[A-Za-z0-9_-]{1,32}(\\+[A-Za-z0-9_-]{1,32})?");
    static final int SLOTS = 6;
    private static final int ITERATIONS = 600_000;   // as the master password's
    private static final long DAY_MS = 24L * 60 * 60 * 1000;

    /** A player's folder and what {@value #INFO} says. */
    static final class Info {
        /** The sign-in id; null for a folder read without it (the sweep) */
        final String id;
        final String folder;
        final Path dir;
        String name;
        long created, lastPlayed;
        /** When the saves were last deleted for want of play, and after how many days; 0: never */
        long savesDeleted;
        int savesDeletedDays;

        Info(String id, String folder, Path dir) {
            this.id = id;
            this.folder = folder;
            this.dir = dir;
        }
    }

    private final Path root;
    private final byte[] key;

    /** @param key the gateway's own (AccessControl), so ids can't be worked out elsewhere */
    Players(Path root, byte[] key) {
        this.root = root;
        this.key = key.clone();
    }

    Path root() { return root; }

    /** Null if the name will do, else why not. */
    static String checkName(String name) {
        return name == null || name.trim().isEmpty() || !NAME.matcher(name.trim()).matches()
            ? "A name is 1 to 15 letters, digits, spaces, dots, dashes or underscores." : null;
    }

    /** Null if the password will do, else why not. */
    static String checkPassword(String pw) {
        if (pw == null || pw.length() < MIN_PASSWORD) {
            return "The password must be at least " + MIN_PASSWORD + " characters.";
        }
        return pw.length() > AccessControl.MAX_PASSWORD_LENGTH ? "The password is too long." : null;
    }

    /**
     * The player's id: PBKDF2 of the password, salted with the gateway's key and the name (case
     * and repeated spaces ignored), 32 hex digits. Slow on purpose: the caller holds one of
     * AccessControl's hashing permits.
     */
    String id(String name, String password) {
        String n = name.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
        byte[] nb = n.getBytes(StandardCharsets.UTF_8);
        byte[] salt = new byte[key.length + 1 + nb.length];
        System.arraycopy(key, 0, salt, 0, key.length);
        System.arraycopy(nb, 0, salt, key.length + 1, nb.length);
        byte[] h = AccessControl.pbkdf2(password, salt, ITERATIONS);
        StringBuilder sb = new StringBuilder(32);
        for (int i = 0; i < 16; i++) sb.append(String.format("%02x", h[i]));
        return sb.toString();
    }

    /** The folder of the player with this id: a hash of the id (32 hex digits). */
    static String folderOf(String id) {
        try {
            byte[] h = java.security.MessageDigest.getInstance("SHA-256").digest(id.getBytes(StandardCharsets.US_ASCII));
            StringBuilder sb = new StringBuilder(32);
            for (int i = 0; i < 16; i++) sb.append(String.format("%02x", h[i]));
            return sb.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }

    /** The player with this id (a sign-in cookie's), or null. */
    synchronized Info find(String id) {
        if (id == null || !ID.matcher(id).matches()) return null;
        return read(id, folderOf(id));
    }

    /** A player's folder and its {@value #INFO}, or null if it isn't a player's. */
    private Info read(String id, String folder) {
        if (!ID.matcher(folder).matches()) return null;
        Path dir = root.resolve(folder);
        Path f = dir.resolve(INFO);
        if (!Files.isRegularFile(f)) return null;
        Properties p = new Properties();
        try (InputStream in = Files.newInputStream(f)) {
            p.load(in);
        } catch (IOException | IllegalArgumentException e) {
            return null;
        }
        Info i = new Info(id, folder, dir);
        i.name = p.getProperty("name", "Player");
        i.created = parseLong(p.getProperty("created"));
        i.lastPlayed = parseLong(p.getProperty("lastPlayed"));
        if (i.lastPlayed <= 0) {
            // Missing or damaged: when the file was last written, not "never" (which would
            // delete the saves at the next sweep)
            try {
                i.lastPlayed = Files.getLastModifiedTime(f).toMillis();
            } catch (IOException e) {
                i.lastPlayed = System.currentTimeMillis();
            }
        }
        i.savesDeleted = parseLong(p.getProperty("savesDeleted"));
        i.savesDeletedDays = (int) parseLong(p.getProperty("savesDeletedDays"));
        return i;
    }

    /** A new player's folder (the caller has checked there is none). */
    synchronized Info create(String id, String name) throws IOException {
        String folder = folderOf(id);
        Info i = new Info(id, folder, root.resolve(folder));
        Files.createDirectories(i.dir);
        i.name = name.trim().replaceAll("\\s+", " ");
        i.created = System.currentTimeMillis();
        i.lastPlayed = i.created;
        write(i);
        logger.info("DOOM: new player {} (folder {})", i.name, folder);
        return i;
    }

    /** The player is playing now: their saves' days start again. */
    synchronized void touch(Info i) {
        Info now = read(i.id, i.folder);
        if (now != null) {
            now.lastPlayed = System.currentTimeMillis();
            try {
                write(now);
            } catch (IOException e) {
                logger.warn("DOOM: could not update player folder {}: {}", i.folder, e.getMessage());
            }
        }
    }

    // ── Saves ──────────────────────────────────────────────────────────────────

    /** The save folder name for a game: the IWAD's name, and "+" and the PWAD's with one. */
    static String gameKey(String iwadName, String pwadName) {
        String k = stem(iwadName).toUpperCase(Locale.ROOT);
        if (pwadName != null && !pwadName.isBlank()) k += "+" + stem(pwadName);
        return k;
    }

    /** A file's name without its extension, as a folder name part: at most 32 characters (GAME). */
    static String stem(String file) {
        String n = new java.io.File(file).getName();
        int dot = n.lastIndexOf('.');
        String s = (dot > 0 ? n.substring(0, dot) : n).replaceAll("[^A-Za-z0-9_-]", "_");
        if (s.isEmpty()) s = "_";
        if (s.length() <= 32) return s;
        // A long name: its start and a short hash of the whole, so two long names don't collide
        try {
            byte[] h = java.security.MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
            return s.substring(0, 23) + "-" + String.format("%02x%02x%02x%02x", h[0], h[1], h[2], h[3]);
        } catch (java.security.NoSuchAlgorithmException e) {
            return s.substring(0, 32);
        }
    }

    /** A game's save folder in the player's. */
    static Path gameDir(Info i, String game) {
        if (game == null || !GAME.matcher(game).matches()) return null;
        return i.dir.resolve(game);
    }

    /** One save: its game, slot (0-5), what DOOM's header says, and when it was made. */
    static final class Save {
        final String game;
        final int slot;
        final SaveHeader header;
        final long time;
        final boolean picture;

        Save(String game, int slot, SaveHeader header, long time, boolean picture) {
            this.game = game;
            this.slot = slot;
            this.header = header;
            this.time = time;
            this.picture = picture;
        }
    }

    /** A player's saves, newest first. */
    static List<Save> saves(Info i) {
        List<Save> out = new ArrayList<>();
        try (Stream<Path> games = Files.list(i.dir)) {
            for (Path g : (Iterable<Path>) games::iterator) {
                String game = g.getFileName().toString();
                if (!Files.isDirectory(g) || !GAME.matcher(game).matches()) continue;
                out.addAll(savesIn(g, game));
            }
        } catch (IOException | java.io.UncheckedIOException e) {
            // those listed (a folder removed meanwhile)
        }
        out.sort(Comparator.comparingLong((Save s) -> s.time).reversed());
        return out;
    }

    /** The saves in one save folder (a player's game, or an anonymous game's own). */
    static List<Save> savesIn(Path dir, String game) {
        List<Save> out = new ArrayList<>();
        for (int slot = 0; slot < SLOTS; slot++) {
            Path f = dir.resolve("doomsav" + slot + ".dsg");
            if (!Files.isRegularFile(f)) continue;
            try {
                out.add(new Save(game, slot, SaveHeader.read(f), Files.getLastModifiedTime(f).toMillis(),
                    Files.isRegularFile(dir.resolve("doomsav" + slot + ".jpg"))));
            } catch (IOException e) {
                // gone meanwhile
            }
        }
        return out;
    }

    /** A save's file, if the player has that save. */
    static Path saveFile(Info i, String game, int slot) {
        Path g = gameDir(i, game);
        if (g == null || slot < 0 || slot >= SLOTS) return null;
        Path f = g.resolve("doomsav" + slot + ".dsg");
        return Files.isRegularFile(f) ? f : null;
    }

    /** A save's picture, if it has one. */
    static Path pictureFile(Info i, String game, int slot) {
        Path f = saveFile(i, game, slot);
        if (f == null) return null;
        Path p = f.resolveSibling("doomsav" + slot + ".jpg");
        return Files.isRegularFile(p) ? p : null;
    }

    /** Deletes one of the player's saves and its picture; false if there is no such save. */
    synchronized boolean deleteSave(Info i, String game, int slot) throws IOException {
        Path f = saveFile(i, game, slot);
        if (f == null) return false;
        Files.deleteIfExists(f.resolveSibling("doomsav" + slot + ".jpg"));
        Files.delete(f);
        return true;
    }

    /**
     * Copies an anonymous game's saves into the player's folder for that game (signing in with
     * "keep my saves"): into the slots the player has free, the newest first. Returns how many.
     */
    synchronized int keep(Info i, Path from, String game) throws IOException {
        Path to = gameDir(i, game);
        if (to == null) return 0;
        Files.createDirectories(to);
        List<Save> saves = savesIn(from, game);
        saves.sort(Comparator.comparingLong((Save s) -> s.time).reversed());
        int kept = 0;
        for (Save s : saves) {
            int slot = s.slot;
            if (Files.exists(to.resolve("doomsav" + slot + ".dsg"))) {
                slot = -1;
                for (int k = 0; k < SLOTS && slot < 0; k++) {
                    if (!Files.exists(to.resolve("doomsav" + k + ".dsg"))) slot = k;
                }
                if (slot < 0) break;   // all six taken: the player's own stay
            }
            Files.copy(from.resolve("doomsav" + s.slot + ".dsg"), to.resolve("doomsav" + slot + ".dsg"));
            Path pic = from.resolve("doomsav" + s.slot + ".jpg");
            if (Files.isRegularFile(pic)) {
                Files.copy(pic, to.resolve("doomsav" + slot + ".jpg"), StandardCopyOption.REPLACE_EXISTING);
            }
            kept++;
        }
        return kept;
    }

    /** How many saves a player's folder holds. */
    static int saveCount(Info i) { return saves(i).size(); }

    /**
     * Deletes the saves of players who haven't played for {@code days} (0: kept forever), keeping
     * their folders. A player with a game running (its save folder in {@code playing}) is
     * playing: their days start again.
     */
    void sweep(int days, Collection<Path> playing) {
        long now = System.currentTimeMillis();
        if (!Files.isDirectory(root)) return;
        try (Stream<Path> dirs = Files.list(root)) {
            for (Path dir : (Iterable<Path>) dirs::iterator) {
                String folder = dir.getFileName().toString();
                Info i;
                synchronized (this) {
                    i = read(null, folder);
                }
                if (i == null) continue;   // not a signed-in player's folder
                boolean isPlaying = false;
                for (Path p : playing) if (p.startsWith(dir)) isPlaying = true;
                if (isPlaying) {
                    touch(i);
                } else if (days > 0 && now - i.lastPlayed > days * DAY_MS) {
                    deleteSaves(folder, days);
                }
            }
        } catch (IOException | java.io.UncheckedIOException e) {
            // a folder removed meanwhile: the next sweep
        }
    }

    /** Deletes a player's saves, unless they have played since (checked under the lock). */
    private synchronized void deleteSaves(String folder, int days) {
        Info i = read(null, folder);
        if (i == null || System.currentTimeMillis() - i.lastPlayed <= days * DAY_MS || saveCount(i) == 0) return;
        try (Stream<Path> games = Files.list(i.dir)) {
            for (Path g : (Iterable<Path>) games::iterator) {
                if (Files.isDirectory(g)) deleteTree(g);
            }
            i.savesDeleted = System.currentTimeMillis();
            i.savesDeletedDays = days;
            write(i);
            logger.info("DOOM: deleted the saves of player {} (folder {}): {} days without play", i.name, folder, days);
        } catch (IOException e) {
            logger.warn("DOOM: could not delete the saves in player folder {}: {}", folder, e.getMessage());
        }
    }

    private void write(Info i) throws IOException {
        Properties p = new Properties();
        p.setProperty("name", i.name);
        p.setProperty("created", Long.toString(i.created));
        p.setProperty("lastPlayed", Long.toString(i.lastPlayed));
        if (i.savesDeleted > 0) {
            p.setProperty("savesDeleted", Long.toString(i.savesDeleted));
            p.setProperty("savesDeletedDays", Integer.toString(i.savesDeletedDays));
        }
        Path f = i.dir.resolve(INFO);
        Path tmp = i.dir.resolve(INFO + ".tmp");
        try (OutputStream out = Files.newOutputStream(tmp)) {
            p.store(out, "Ignition DOOM player (the folder is named by a hash of the player's id)");
        }
        Files.move(tmp, f, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    private static void deleteTree(Path p) throws IOException {
        if (!Files.exists(p)) return;
        try (Stream<Path> s = Files.walk(p)) {
            for (Path x : (Iterable<Path>) s.sorted(Comparator.reverseOrder())::iterator) {
                Files.deleteIfExists(x);
            }
        }
    }

    private static long parseLong(String s) {
        try {
            return s == null ? 0 : Long.parseLong(s.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    // ── DOOM's save header ─────────────────────────────────────────────────────

    /**
     * The start of a DOOM save (vanilla's layout, as Mocha DOOM writes it): the name typed in the
     * game (24 bytes), a version string (16), then skill, episode and map, one byte each.
     */
    static final class SaveHeader {
        final String name;
        final int skill, episode, map;

        SaveHeader(String name, int skill, int episode, int map) {
            this.name = name;
            this.skill = skill;
            this.episode = episode;
            this.map = map;
        }

        static SaveHeader read(Path f) throws IOException {
            byte[] b = new byte[43];
            int n;
            try (InputStream in = Files.newInputStream(f)) {
                n = in.readNBytes(b, 0, b.length);
            }
            if (n < 43) return new SaveHeader("", 0, 0, 0);
            int end = 0;
            while (end < 24 && b[end] != 0) end++;
            String name = new String(b, 0, end, StandardCharsets.ISO_8859_1).replaceAll("[^\\x20-\\x7e]", "").trim();
            return new SaveHeader(name, b[40] & 0xff, b[41] & 0xff, b[42] & 0xff);
        }

        /** The level as DOOM names it: E1M3, or MAP07 in DOOM II and Final DOOM (episode 1, many maps). */
        String level(boolean commercial) {
            return commercial ? String.format("MAP%02d", map) : "E" + episode + "M" + map;
        }
    }
}
