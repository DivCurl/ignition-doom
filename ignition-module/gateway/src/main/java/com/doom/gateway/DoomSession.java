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

import com.doom.common.GameplayOptions;
import com.doom.common.ISessionRunner;
import com.doom.common.MusicStateDTO;
import com.doom.common.SoundEventDTO;
import com.doom.common.TikcmdBus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.net.URL;
import java.util.Set;

/**
 * Wrapper for a single browser session's engine instance.
 *
 * Constructor stores params only — ClassLoader and SessionRunner are
 * created lazily in start(), called by SessionManager on first connect.
 */
public class DoomSession {

    private static final Logger logger = LoggerFactory.getLogger("DOOM.Session");

    private final String sessionId;
    private final String wadPath;
    private final URL    rendererJarUrl;

    private SessionClassLoader classLoader;
    private ISessionRunner     runner;
    private volatile boolean   started = false;
    private volatile boolean   stopped = false;
    /** Its start failed: neither running nor starting (the cap no longer counts it). */
    private volatile boolean   failed  = false;

    /** Milliseconds since epoch of last client activity — used by the reaper. */
    private volatile long lastActivityMs = System.currentTimeMillis();

    /** Milliseconds since epoch when this session was created. */
    private final long startTimeMs = System.currentTimeMillis();

    /**
     * Skill level set by the console "skill N" command; used as default for the next warp.
     * HMP (skill 2) is the DOOM default.
     */
    private volatile int pendingSkill = 2;

    /** Frame encoding format: "jpeg" (default) or "png". Set before start(). */
    private volatile String frameFormat = "jpeg";

    /** Optional PWAD/mod file path passed to the engine via -file. Null = no PWAD. */
    private volatile String pwadPath = null;

    public void setFrameFormat(String format) { this.frameFormat = format; }

    public void setPwadPath(String path) { this.pwadPath = path; }
    /** The PWAD's file name (no folder), or null without one. */
    public String getPwadFileName() { return pwadPath == null ? null : new File(pwadPath).getName(); }

    /** Mouselook / autoaim for this engine. Set before start(). */
    private volatile GameplayOptions gameplayOptions = GameplayOptions.DEFAULTS;

    /** Crosshair on/off. Display only, so it may change while running. */
    private volatile boolean crosshair = false;

    public void setGameplayOptions(GameplayOptions options) {
        if (options != null) this.gameplayOptions = options;
    }

    public GameplayOptions getGameplayOptions() { return gameplayOptions; }

    public void setCrosshair(boolean on) {
        this.crosshair = on;
        ISessionRunner r = runner;
        if (r != null) {
            try { r.setCrosshair(on); }
            catch (Exception e) { logger.warn("setCrosshair error: {}", e.getMessage()); }
        }
    }

    /**
     * Latest music state drained from the runner but not yet served to the browser.
     * Non-null means the browser has not yet fetched the MIDI for this track change.
     * Cleared by {@link #takeMusicState()}.
     */
    private volatile MusicStateDTO cachedMusic = null;

    /**
     * Last music state received from the runner, never cleared.
     * Used by serveMusicStatus to report playing=true even after cachedMusic is consumed
     * (i.e., after the browser has fetched /music/midi but the track is still playing).
     */
    private volatile MusicStateDTO lastKnownMusic = null;

    /** Stores session params. No class loading, no engine init — that's all deferred to start(). */
    public DoomSession(String sessionId, String wadPath, URL rendererJarUrl) {
        this.sessionId       = sessionId;
        this.wadPath         = wadPath;
        this.rendererJarUrl  = rendererJarUrl;
        logger.info("DoomSession created: sessionId={} wad={}", sessionId, wadPath);
    }

    /** Creates the child CL, loads SessionRunner, starts engine. Blocks until init completes. */
    public synchronized void start(int startEp, int startMap, int skill) throws Exception {
        if (started) {
            logger.warn("DoomSession.start() called on already-started session: {}", sessionId);
            return;
        }
        logger.info("DoomSession.start() — session={}, ep={}, map={}, skill={}",
            sessionId, startEp, startMap, skill);

        try {
            // 1. Create child ClassLoader here (deferred from constructor)
            classLoader = new SessionClassLoader(
                new URL[]{ rendererJarUrl },
                DoomSession.class.getClassLoader()
            );
            logger.info("SessionClassLoader created for session {} — CL={}",
                sessionId, classLoader);

            // 2. Load SessionRunner via reflection (keeps gateway.jar free of engine imports)
            Class<?> runnerClass = classLoader.loadClass("com.doom.headless.SessionRunner");
            logger.info("SessionRunner class loaded — CL={}", runnerClass.getClassLoader());

            runner = (ISessionRunner) runnerClass.getDeclaredConstructor().newInstance();
            logger.info("SessionRunner instantiated for session {}", sessionId);
            runner.setFrameFormat(frameFormat);
            runner.setPwadPath(pwadPath);
            runner.setGameplayOptions(gameplayOptions);
            runner.setCrosshair(crosshair);
            File dir = saveDir;
            if (dir != null) {
                if (!dir.isDirectory() && !dir.mkdirs()) {
                    // Never fail a game over its saves: a private temporary folder instead, so saves
                    // still don't land in the gateway's working directory
                    File fallback = newTempDir("doom-saves-");
                    logger.warn("Can't make the save folder {} (is user-lib/doom writable by the gateway?);"
                        + " this game's saves go in {} and end with it", dir, fallback);
                    dir = fallback;
                    saveDir = fallback;
                    savesEndWithGame = true;
                }
                runner.setSaveDir(dir.getAbsolutePath() + File.separator);
                runner.setSaveListener(this::onSaved);
                if (startSave >= 0) runner.setStartSave(startSave);
            }

            // 3. Start the engine (blocks until init completes or 30s timeout)
            String configDir = makeConfigDir().getAbsolutePath() + File.separator;
            runner.start(wadPath, configDir, 640, 400, startEp, startMap, skill);

            started = true;
            logger.info("DoomSession fully started: session={}", sessionId);

        } catch (Exception e) {
            logger.error("DoomSession.start() FAILED for session {}: {}", sessionId, e.getMessage(), e);
            // Best-effort cleanup so resources aren't leaked
            if (runner != null) {
                try { runner.stop(); } catch (Exception ex) {
                    logger.warn("Error stopping runner during cleanup", ex);
                }
            }
            if (classLoader != null) {
                try { classLoader.close(); } catch (Exception ex) {
                    logger.warn("Error closing classloader during cleanup", ex);
                }
            }
            runner      = null;
            classLoader = null;
            failed      = true;
            throw e;
        }
    }

    /**
     * Stops this session and releases all resources.
     * Safe to call multiple times.
     */
    public void stop() {
        if (stopped) return;
        stopped = true;
        logger.info("DoomSession.stop() — session={}", sessionId);

        if (runner != null) {
            try { runner.stop(); }
            catch (Exception e) { logger.warn("Error stopping SessionRunner for {}", sessionId, e); }
            runner = null;
        }
        if (classLoader != null) {
            try { classLoader.close(); }
            catch (Exception e) { logger.warn("Error closing ClassLoader for {}", sessionId, e); }
            classLoader = null;
        }
        File config = configDir;
        if (config != null) deleteTree(config);
        File dir;
        boolean temporary;
        synchronized (this) {   // as becomePlayers sees them: never a player's folder taken for the game's own
            dir = saveDir;
            temporary = savesEndWithGame;
        }
        if (dir != null && temporary) {
            deleteTree(dir);
        }
        logger.info("DoomSession stopped: session={}", sessionId);
    }

    // ── Saves ─────────────────────────────────────────────────────────────────

    /** Width of a save's picture (the Saves card's thumbnail); DOOM's frames are 640x400. */
    static final int PICTURE_WIDTH = 192;

    private volatile File saveDir;
    private volatile boolean savesEndWithGame;

    /**
     * The folder this game's saves go in, set before {@link #start}. When {@code endWithGame}, the
     * folder is the game's own and is deleted when it stops (an anonymous player isn't coming back).
     */
    void setSaveDir(File dir, boolean endWithGame) {
        this.saveDir = dir;
        this.savesEndWithGame = endWithGame;
    }

    File getSaveDir() { return saveDir; }

    boolean savesEndWithGame() { return savesEndWithGame; }

    private volatile int startSave = -1;

    /** A save slot of the save folder to start from (before {@link #start}); -1: the title screen. */
    void setStartSave(int slot) { this.startSave = slot; }

    // ── Player ────────────────────────────────────────────────────────────────

    private volatile String playerName;               // null: anonymous
    private volatile java.nio.file.Path playerDir;    // the signed-in player's folder
    private volatile String gameKey;                  // the game's save folder name (Players.gameKey)

    void setPlayer(String name, java.nio.file.Path dir) { this.playerName = name; this.playerDir = dir; }
    /** The signed-in player's name, or null for an anonymous game. */
    String getPlayerName() { return playerName; }
    java.nio.file.Path getPlayerDir() { return playerDir; }
    void setGameKey(String key) { this.gameKey = key; }
    String getGameKey() { return gameKey; }

    /** Copies a game's saves from its old folder into the player's; answers how many. */
    interface SaveMover { int move(java.nio.file.Path from) throws java.io.IOException; }

    /**
     * A player signed in while playing this anonymous game and keeps its saves. The game saves in
     * the player's folder from now on; then, once a save the engine had begun in the old folder is
     * written, the old saves are copied over and the game's own folder goes. Answers how many saves
     * were kept.
     */
    int becomePlayers(String name, java.nio.file.Path dir, File newSaveDir, SaveMover keep) throws java.io.IOException {
        File old;
        boolean oldTemporary;
        synchronized (this) {
            old = saveDir;
            oldTemporary = savesEndWithGame;
            newSaveDir.mkdirs();
            saveDir = newSaveDir;
            savesEndWithGame = false;
            setPlayer(name, dir);
            ISessionRunner r = runner;
            if (r != null) r.setSaveDir(newSaveDir.getAbsolutePath() + File.separator);
        }
        if (old == null || old.equals(newSaveDir)) return 0;
        try {
            Thread.sleep(500);   // a save being written finishes (its picture follows the new folder)
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        int kept = keep.move(old.toPath());
        if (oldTemporary) deleteTree(old);
        return kept;
    }

    /** {episode, map, state} as {@link ISessionRunner#currentLevel()}, or null. */
    int[] currentLevel() {
        ISessionRunner r = runner;
        return r == null ? null : r.currentLevel();
    }

    /** True once the game has ended on an error rather than a quit (see {@link ISessionRunner#endedWithError()}). */
    boolean endedWithError() {
        ISessionRunner r = runner;
        return r != null && r.endedWithError();
    }

    /** The game's quick save (see {@link ISessionRunner#quickSave()}); false if not in a level. */
    public boolean quickSave() {
        ISessionRunner r = runner;
        if (r == null || saveDir == null) return false;
        touch();
        return r.quickSave();
    }

    /** The engine's file for a save slot (Mocha DOOM's name: doomsav0.dsg to doomsav5.dsg). */
    static File saveFile(File dir, int slot) { return new File(dir, "doomsav" + slot + ".dsg"); }

    /** The picture kept beside a save slot. */
    static File pictureFile(File dir, int slot) { return new File(dir, "doomsav" + slot + ".jpg"); }

    /**
     * A save was written (the game thread): keep a picture of the game. Taken a moment later, once
     * the save menu has gone from the screen, from the frame the player sees, scaled down as JPEG.
     */
    private void onSaved(int slot) {
        if (saveDir == null) return;
        Thread t = new Thread(() -> {
            try {
                Thread.sleep(300);
                File dir = saveDir;   // after the wait: a sign-in may have moved the game's saves
                if (dir == null || !dir.isDirectory()) return;
                byte[] frame = getCurrentFrameBytes();
                if (frame == null || frame.length == 0) return;
                java.awt.image.BufferedImage src = javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(frame));
                if (src == null) return;
                int h = Math.max(1, Math.round(PICTURE_WIDTH * src.getHeight() / (float) src.getWidth()));
                java.awt.image.BufferedImage out = new java.awt.image.BufferedImage(PICTURE_WIDTH, h,
                    java.awt.image.BufferedImage.TYPE_INT_RGB);
                java.awt.Graphics2D g = out.createGraphics();
                g.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION,
                    java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                g.drawImage(src, 0, 0, PICTURE_WIDTH, h, null);
                g.dispose();
                File tmp = new File(dir, "doomsav" + slot + ".jpg.tmp");
                javax.imageio.ImageIO.write(out, "jpg", tmp);
                java.nio.file.Files.move(tmp.toPath(), pictureFile(dir, slot).toPath(),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (Exception e) {
                logger.warn("Save picture failed for session {} slot {}: {}", sessionId, slot, e.toString());
            }
        }, "DOOM-SavePicture");
        t.setDaemon(true);
        t.start();
    }

    /** The engine's own folder (its config), in the temp folder; deleted when the game stops. */
    private volatile File configDir;

    private File makeConfigDir() throws java.io.IOException {
        File dir = newTempDir("doom-session-");
        configDir = dir;
        return dir;
    }

    /**
     * A new folder of this game's own in the temp folder: a random name the gateway makes (owner-only
     * on POSIX), never one from the browser's game id, which a local user could have made first.
     */
    static File newTempDir(String prefix) throws java.io.IOException {
        return java.nio.file.Files.createTempDirectory(
            java.nio.file.Paths.get(System.getProperty("java.io.tmpdir")), prefix).toFile();
    }

    /**
     * Deletes a folder and what's in it, or a file. A symbolic link (or a Windows junction) is
     * deleted itself, never followed: what it points to is left alone.
     */
    static void deleteTree(File f) {
        java.nio.file.Path root = f.toPath();
        if (!java.nio.file.Files.exists(root, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return;
        try {
            java.nio.file.Files.walkFileTree(root, new java.nio.file.SimpleFileVisitor<java.nio.file.Path>() {
                @Override
                public java.nio.file.FileVisitResult preVisitDirectory(java.nio.file.Path dir,
                        java.nio.file.attribute.BasicFileAttributes attrs) throws java.io.IOException {
                    if (attrs.isOther() || attrs.isSymbolicLink()) {   // a junction: the link only
                        java.nio.file.Files.delete(dir);
                        return java.nio.file.FileVisitResult.SKIP_SUBTREE;
                    }
                    return java.nio.file.FileVisitResult.CONTINUE;
                }

                @Override
                public java.nio.file.FileVisitResult visitFile(java.nio.file.Path file,
                        java.nio.file.attribute.BasicFileAttributes attrs) throws java.io.IOException {
                    java.nio.file.Files.delete(file);   // a file, or a symbolic link itself
                    return java.nio.file.FileVisitResult.CONTINUE;
                }

                @Override
                public java.nio.file.FileVisitResult visitFileFailed(java.nio.file.Path file, java.io.IOException e) {
                    logger.warn("Couldn't delete {}: {}", file, e.toString());
                    return java.nio.file.FileVisitResult.CONTINUE;
                }

                @Override
                public java.nio.file.FileVisitResult postVisitDirectory(java.nio.file.Path dir, java.io.IOException e) {
                    try {
                        java.nio.file.Files.deleteIfExists(dir);
                    } catch (java.io.IOException ex) {
                        logger.warn("Couldn't delete {}: {}", dir, ex.toString());
                    }
                    return java.nio.file.FileVisitResult.CONTINUE;
                }
            });
        } catch (java.io.IOException e) {
            logger.warn("Couldn't delete {}: {}", f, e.toString());
        }
    }

    /** Updates the last-activity timestamp (called on every client request). */
    public void touch() {
        lastActivityMs = System.currentTimeMillis();
    }

    /** Returns true if this session has been idle longer than the given threshold. */
    public boolean isIdle(long thresholdMs) {
        return System.currentTimeMillis() - lastActivityMs > thresholdMs;
    }

    // ── Pending skill (console "skill N" command) ─────────────────────────────

    public int  getPendingSkill()      { return pendingSkill; }
    public void setPendingSkill(int s) { pendingSkill = s; }

    // ── Music state cache (two-step fetch: status poll → MIDI download) ───────

    /**
     * Polls the runner for a new music state snapshot. If a new snapshot arrives it is
     * cached; otherwise the existing cached snapshot is kept. Returns the current cached
     * state (non-null ↔ browser should fetch /music/midi). Thread-safe via volatile.
     */
    public MusicStateDTO peekMusicState() {
        if (runner == null) return cachedMusic;
        try {
            MusicStateDTO latest = runner.pollMusicState();
            if (latest != null) {
                cachedMusic = latest;
                lastKnownMusic = latest;
            }
        } catch (Exception e) {
            logger.warn("peekMusicState error for session {}", sessionId, e);
        }
        return cachedMusic;
    }

    /**
     * Returns the cached music state and clears it (drain semantics).
     * Called when the browser downloads /music/midi. After this call,
     * peekMusicState() returns null until the next track change.
     * lastKnownMusic is NOT cleared — it continues to reflect playing state.
     */
    public MusicStateDTO takeMusicState() {
        MusicStateDTO m = cachedMusic;
        cachedMusic = null;
        return m;
    }

    /** Last music state received, never cleared. Used to report playing=true after MIDI consumed. */
    public MusicStateDTO getLastKnownMusic() { return lastKnownMusic; }

    // ── Delegation to ISessionRunner ─────────────────────────────────────────

    public boolean isRunning() {
        return started && !stopped && runner != null && runner.isRunning();
    }

    /**
     * True from the moment the game is made until its engine is up or its start fails: an engine
     * takes seconds to start, and the cap counts it from the beginning.
     */
    public boolean isStarting() {
        return !started && !stopped && !failed;
    }

    /** Waits for a start under way (start() holds this game's lock), then answers isRunning(). */
    synchronized boolean awaitStart() {
        return isRunning();
    }

    public String getCurrentFrame() {
        if (runner == null) return "";
        try { return runner.getCurrentFrame(); }
        catch (Exception e) { logger.warn("getCurrentFrame error: {}", e.getMessage()); return ""; }
    }

    public byte[] getCurrentFrameBytes() {
        if (runner == null) return null;
        try { return runner.getCurrentFrameBytes(); }
        catch (Exception e) { return null; }
    }

    public String getFrameContentType() {
        if (runner == null) return "image/jpeg";
        try { return runner.getFrameContentType(); }
        catch (Exception e) { return "image/jpeg"; }
    }

    public int getFrameSeq() {
        if (runner == null) return 0;
        try { return runner.getFrameSeq(); }
        catch (Exception e) { return 0; }
    }

    public byte[] waitForNextFrame(int afterSeq, long timeoutMs) throws InterruptedException {
        if (runner == null) return null;
        return runner.waitForNextFrame(afterSeq, timeoutMs);
    }

    private volatile float currentJpegQuality = 0.85f;

    public float getCurrentJpegQuality() { return currentJpegQuality; }

    public void setJpegQuality(float quality) {
        this.currentJpegQuality = quality;
        ISessionRunner r = runner;
        if (r != null) r.setJpegQuality(quality);
    }

    public int getFrameNumber() {
        if (runner == null) return 0;
        try { return runner.getFrameNumber(); }
        catch (Exception e) { return 0; }
    }

    /** The engine's game tic, or -1 if unknown. */
    public int getGameTic() {
        ISessionRunner r = runner;
        if (r == null) return -1;
        try { return r.getGameTic(); }
        catch (Exception e) { return -1; }
    }

    public void updatePressedKeys(Set<Integer> keys) {
        if (runner == null) return;
        try { runner.updatePressedKeys(keys); }
        catch (Exception e) { logger.warn("updatePressedKeys error: {}", e.getMessage()); }
    }

    public void addMouseInput(int dx, int dy, int buttons, int wheel) {
        ISessionRunner r = runner;
        if (r == null) return;
        try { r.addMouseInput(dx, dy, buttons, wheel); }
        catch (Exception e) { logger.warn("addMouseInput error: {}", e.getMessage()); }
    }

    // ── P2P multiplayer delegation (Phase 6.3) ───────────────────────────────

    /**
     * Starts this session as one player slot in a P2P deathmatch match.
     * Each player gets their own independent engine; they share {@code bus}
     * for lockstep tikcmd exchange.
     *
     * @param startEp   Episode (0 = main menu)
     * @param startMap  Map number
     * @param skill     Skill level (0=ITYTD … 4=NM)
     * @param numPlayers Total player count in the match
     * @param bus       Shared TikcmdBus (created by MatchSession)
     * @param playerSlot This engine's slot index (0 = host, 1..N-1 = guests)
     */
    public synchronized void startP2P(int startEp, int startMap, int skill,
                                      int numPlayers, TikcmdBus bus, int playerSlot) throws Exception {
        if (started) {
            logger.warn("startP2P() called on already-started session: {}", sessionId);
            return;
        }
        logger.info("DoomSession.startP2P() — session={}, slot={} of {}, ep={}, map={}, skill={}",
            sessionId, playerSlot, numPlayers, startEp, startMap, skill);

        try {
            classLoader = new SessionClassLoader(
                new URL[]{ rendererJarUrl },
                DoomSession.class.getClassLoader()
            );
            Class<?> runnerClass = classLoader.loadClass("com.doom.headless.SessionRunner");
            runner = (ISessionRunner) runnerClass.getDeclaredConstructor().newInstance();
            logger.info("SessionRunner instantiated for P2P session {}, slot={}", sessionId, playerSlot);
            runner.setFrameFormat(frameFormat);
            runner.setPwadPath(pwadPath);
            runner.setGameplayOptions(gameplayOptions);
            runner.setCrosshair(crosshair);

            String configDir = makeConfigDir().getAbsolutePath() + File.separator;
            runner.startP2P(wadPath, configDir, 640, 400, startEp, startMap, skill,
                            numPlayers, bus, playerSlot);

            started = true;
            logger.info("DoomSession P2P started: session={}, slot={}", sessionId, playerSlot);

        } catch (Exception e) {
            logger.error("DoomSession.startP2P() FAILED for {}, slot={}: {}",
                sessionId, playerSlot, e.getMessage(), e);
            if (runner != null) { try { runner.stop(); } catch (Exception ex) {
                logger.warn("Error stopping runner during P2P cleanup", ex); } }
            if (classLoader != null) { try { classLoader.close(); } catch (Exception ex) {
                logger.warn("Error closing classloader during P2P cleanup", ex); } }
            runner = null; classLoader = null;
            failed = true;
            throw e;
        }
    }

    public void sendCheatKeys(String cheat) {
        if (runner == null) return;
        try { runner.sendCheatKeys(cheat); }
        catch (Exception e) { logger.warn("sendCheatKeys error: {}", e.getMessage()); }
    }

    public void warp(int episode, int map, int skill) {
        if (runner == null) return;
        try { runner.warp(episode, map, skill); }
        catch (Exception e) { logger.warn("warp error: {}", e.getMessage()); }
    }

    public boolean isCommercial() {
        if (runner == null) return false;
        try { return runner.isCommercial(); }
        catch (Exception e) { return false; }
    }

    public SoundEventDTO[] pollSoundEvents() {
        if (runner == null) return new SoundEventDTO[0];
        try { return runner.pollSoundEvents(); }
        catch (Exception e) { return new SoundEventDTO[0]; }
    }

    public MusicStateDTO pollMusicState() {
        if (runner == null) return null;
        try { return runner.pollMusicState(); }
        catch (Exception e) { return null; }
    }

    public String[] discoverSounds() {
        if (runner == null) return new String[0];
        try { return runner.discoverSounds(); }
        catch (Exception e) { logger.warn("discoverSounds error", e); return new String[0]; }
    }

    public byte[] extractSoundAsWav(String soundName) {
        if (runner == null) return null;
        try { return runner.extractSoundAsWav(soundName); }
        catch (Exception e) { logger.warn("extractSoundAsWav error: {}", soundName, e); return null; }
    }

    // ── Getters ───────────────────────────────────────────────────────────────

    public String getSessionId()    { return sessionId; }

    /** The engine, for a build's extension (the demo build's featured player); null while it isn't running. */
    ISessionRunner engine() { return runner; }

    /**
     * A short, public reference to this game for the start page's Games table (and the admin's
     * End button): not its id, which only the browser playing it should know.
     */
    public String getRef() { return refOf(sessionId); }

    static String refOf(String id) {
        try {
            byte[] h = java.security.MessageDigest.getInstance("SHA-256")
                .digest(id.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 5; i++) sb.append(String.format("%02x", h[i]));
            return sb.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The browser that started this game ({@link BrowserId}); only it may watch or steer it. */
    private volatile String ownerBrowser;

    void setOwnerBrowser(String browser) { if (ownerBrowser == null) ownerBrowser = browser; }

    /** Whether this browser owns the game (a game nobody claimed yet belongs to no one). */
    boolean ownedBy(String browser) { return browser != null && browser.equals(ownerBrowser); }

    public String getWadPath()      { return wadPath; }
    public long   getLastActivity() { return lastActivityMs; }
    public long   getStartTimeMs()  { return startTimeMs; }
    public long   getIdleMs()       { return System.currentTimeMillis() - lastActivityMs; }
    public long   getUptimeMs()     { return System.currentTimeMillis() - startTimeMs; }

    /** Returns just the WAD stem (e.g. "DOOM1") extracted from the full wadPath. */
    public String getWadName() {
        if (wadPath == null) return "?";
        String name = new java.io.File(wadPath).getName();
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }
}
