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

import com.doom.common.FrameData;
import com.doom.common.GameplayOptions;
import com.doom.common.ISessionRunner;
import com.doom.common.MusicStateDTO;
import com.doom.common.SoundEventDTO;
import com.doom.common.TikcmdBus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * ISessionRunner implementation — the actual headless engine wrapper.
 *
 * Loaded by a child URLClassLoader (one per browser session). Mocha DOOM's statics
 * are isolated per child CL, so multiple tabs don't step on each other.
 */
public class SessionRunner implements ISessionRunner {

    private static final Logger logger = LoggerFactory.getLogger("DOOM.SessionRunner");

    // ── Frame output ─────────────────────────────────────────────────────────
    /** Sentinel only: "" (no frame), "GAME_ENDED". Never holds a data URI. */
    private final AtomicReference<String> currentFrame      = new AtomicReference<>("");
    /** Raw JPEG or PNG bytes of the latest rendered frame. */
    private final AtomicReference<byte[]> currentFrameBytes = new AtomicReference<>(null);
    private volatile String               frameContentType  = "image/jpeg";
    /** Notified each time a new encoded frame is stored, or when the session ends. */
    private final Object                  frameLock         = new Object();
    private volatile int                  encodedFrameSeq   = 0;
    private final AtomicInteger           frameCounter      = new AtomicInteger(0);
    private final FrameEncoder            encoder           = new FrameEncoder(0.85f);
    private volatile boolean              usePng            = false;
    private volatile String               pwadPath          = null;

    @Override
    public void setFrameFormat(String format) {
        this.usePng = "png".equalsIgnoreCase(format);
        this.frameContentType = this.usePng ? "image/png" : "image/jpeg";
    }

    @Override
    public void setPwadPath(String path) {
        this.pwadPath = path;
    }

    @Override
    public void setJpegQuality(float quality) {
        encoder.setJpegQuality(quality);
    }

    // ── Gameplay options (mouselook / autoaim / crosshair) ───────────────────
    private volatile GameplayOptions gameplayOptions = GameplayOptions.DEFAULTS;
    private volatile boolean         crosshairOn     = false;

    @Override
    public void setGameplayOptions(GameplayOptions options) {
        if (options != null) this.gameplayOptions = options;
    }

    @Override
    public void setCrosshair(boolean on) {
        this.crosshairOn = on;
    }

    // ── Multiplayer (P2P) ────────────────────────────────────────────────────
    private volatile int      numPlayers = 1;
    private volatile boolean  p2pMode    = false;
    private TikcmdBus         p2pBus     = null;
    private int               p2pSlot    = 0;

    // ── Input ────────────────────────────────────────────────────────────────
    // The browser sends the keys held after each press or release. Each message's changes go on a
    // queue, in the order they came, and the next tic posts them all: as the engine's own event
    // queue, a key pressed and let go between two tics still counts once, and keys typed fast
    // reach the cheat codes in the order typed (not once a tic, in key-code order).
    private final Object keyLock = new Object();
    /** The keys held by the browser's last message (under keyLock). */
    private Set<Integer> browserKeys = new HashSet<>();
    /** Key changes not yet posted, {key code, 1 down / 0 up}, oldest first (under keyLock). */
    private final java.util.ArrayDeque<int[]> keyChanges = new java.util.ArrayDeque<>();
    /** Changes queued at most, so a flood of messages can't grow it without bound. */
    private static final int MAX_QUEUED_KEY_CHANGES = 512;

    // Mouse movement and wheel steps since the last tic (written by WebSocket threads).
    private final AtomicInteger mouseDx    = new AtomicInteger();
    private final AtomicInteger mouseDy    = new AtomicInteger();
    private final AtomicInteger wheelSteps = new AtomicInteger();
    private volatile int        mouseButtons     = 0;
    private int                 prevMouseButtons = 0;
    /** Wheel steps queued at most this far ahead, so a fast spin doesn't cycle for seconds. */
    private static final int    MAX_QUEUED_WHEEL_STEPS = 3;

    // ── Audio ────────────────────────────────────────────────────────────────
    private final ConcurrentLinkedQueue<SoundEventDTO> soundQueue  = new ConcurrentLinkedQueue<>();
    private final AtomicReference<MusicStateDTO>       latestMusic = new AtomicReference<>(null);

    // ── Async frame encoding (encoder thread decoupled from game thread) ─────
    /**
     * Latest raw FrameData to encode. Written by the game thread (in onFrameRendered),
     * consumed by the encoder thread. AtomicReference acts as a size-1 "latest frame"
     * queue: the encoder always encodes the most recent frame; older ones are dropped.
     */
    private final AtomicReference<FrameData> pendingRawFrame = new AtomicReference<>(null);
    private Thread               encoderThread;
    private volatile boolean     encoderRunning = false;

    // ── Lifecycle ────────────────────────────────────────────────────────────
    private final CountDownLatch initLatch   = new CountDownLatch(1);
    private volatile boolean     initialized = false;
    private volatile boolean     running     = false;
    private Thread               gameThread;
    /** Set once the player's own game is in a level (not the title's demos); used to detect End Game's return to the title. */
    private volatile boolean     wasInGame   = false;

    // ── Engine (erased to Object — no compile-time dep on engine types from gateway) ──
    private Object doomMain; // actual type: doom.DoomMain<byte[], byte[]>

    // ── Key mapping (JS keyCode → ScanCode, inlined to avoid gateway compile dep) ──
    private static final Map<Integer, g.Signals.ScanCode> KEY_MAP = buildKeyMap();

    /** Browser keyCode to engine scan code map (read-only; used by tests). */
    static Map<Integer, g.Signals.ScanCode> keyMap() {
        return KEY_MAP;
    }

    private static Map<Integer, g.Signals.ScanCode> buildKeyMap() {
        Map<Integer, g.Signals.ScanCode> m = new HashMap<>();
        // WASD mapped to arrow scan codes so both WASD and arrow keys control movement
        m.put(87, g.Signals.ScanCode.SC_UP);    // W → forward
        m.put(83, g.Signals.ScanCode.SC_DOWN);  // S → backward
        m.put(65, g.Signals.ScanCode.SC_A);     // A → strafe left
        m.put(68, g.Signals.ScanCode.SC_D);     // D → strafe right
        // Arrow keys
        m.put(37, g.Signals.ScanCode.SC_LEFT);
        m.put(38, g.Signals.ScanCode.SC_UP);
        m.put(39, g.Signals.ScanCode.SC_RIGHT);
        m.put(40, g.Signals.ScanCode.SC_DOWN);
        // Letters (W and S above; keyEvent makes them type their letters too)
        m.put(66, g.Signals.ScanCode.SC_B);  m.put(67, g.Signals.ScanCode.SC_C);
        m.put(69, g.Signals.ScanCode.SC_E);  m.put(70, g.Signals.ScanCode.SC_F);
        m.put(71, g.Signals.ScanCode.SC_G);  m.put(72, g.Signals.ScanCode.SC_H);
        m.put(73, g.Signals.ScanCode.SC_I);  m.put(74, g.Signals.ScanCode.SC_J);
        m.put(75, g.Signals.ScanCode.SC_K);  m.put(76, g.Signals.ScanCode.SC_L);
        m.put(77, g.Signals.ScanCode.SC_M);  m.put(78, g.Signals.ScanCode.SC_N);
        m.put(79, g.Signals.ScanCode.SC_O);  m.put(80, g.Signals.ScanCode.SC_P);
        m.put(81, g.Signals.ScanCode.SC_Q);  m.put(82, g.Signals.ScanCode.SC_R);
        m.put(84, g.Signals.ScanCode.SC_T);  m.put(85, g.Signals.ScanCode.SC_U);
        m.put(86, g.Signals.ScanCode.SC_V);  m.put(88, g.Signals.ScanCode.SC_X);
        m.put(89, g.Signals.ScanCode.SC_Y);  m.put(90, g.Signals.ScanCode.SC_Z);
        // Digits
        m.put(48, g.Signals.ScanCode.SC_0);  m.put(49, g.Signals.ScanCode.SC_1);
        m.put(50, g.Signals.ScanCode.SC_2);  m.put(51, g.Signals.ScanCode.SC_3);
        m.put(52, g.Signals.ScanCode.SC_4);  m.put(53, g.Signals.ScanCode.SC_5);
        m.put(54, g.Signals.ScanCode.SC_6);  m.put(55, g.Signals.ScanCode.SC_7);
        m.put(56, g.Signals.ScanCode.SC_8);  m.put(57, g.Signals.ScanCode.SC_9);
        // Special keys
        m.put(32,  g.Signals.ScanCode.SC_SPACE);
        m.put(17,  g.Signals.ScanCode.SC_LCTRL);
        m.put(16,  g.Signals.ScanCode.SC_LSHIFT);
        m.put(18,  g.Signals.ScanCode.SC_LALT);
        m.put(27,  g.Signals.ScanCode.SC_ESCAPE);
        m.put(13,  g.Signals.ScanCode.SC_ENTER);
        m.put(9,   g.Signals.ScanCode.SC_TAB);
        m.put(8,   g.Signals.ScanCode.SC_BACKSPACE);
        m.put(19,  g.Signals.ScanCode.SC_PAUSE);
        // Keyboard look (Heretic keys): Page Up / Page Down look, End centers the view
        m.put(33,  g.Signals.ScanCode.SC_PGUP);
        m.put(34,  g.Signals.ScanCode.SC_PGDOWN);
        m.put(35,  g.Signals.ScanCode.SC_END);
        // - / = : automap zoom, view size. Firefox uses 173 / 61 for these keys.
        m.put(189, g.Signals.ScanCode.SC_MINUS);
        m.put(173, g.Signals.ScanCode.SC_MINUS);
        m.put(187, g.Signals.ScanCode.SC_EQUALS);
        m.put(61,  g.Signals.ScanCode.SC_EQUALS);
        // F-keys
        m.put(112, g.Signals.ScanCode.SC_F1);   m.put(113, g.Signals.ScanCode.SC_F2);
        m.put(114, g.Signals.ScanCode.SC_F3);   m.put(115, g.Signals.ScanCode.SC_F4);
        m.put(116, g.Signals.ScanCode.SC_F5);   m.put(117, g.Signals.ScanCode.SC_F6);
        m.put(118, g.Signals.ScanCode.SC_F7);   m.put(119, g.Signals.ScanCode.SC_F8);
        m.put(120, g.Signals.ScanCode.SC_F9);   m.put(121, g.Signals.ScanCode.SC_F10);
        m.put(122, g.Signals.ScanCode.SC_F11);  m.put(123, g.Signals.ScanCode.SC_F12);
        return Collections.unmodifiableMap(m);
    }

    // ── ISessionRunner: Lifecycle ────────────────────────────────────────────

    @Override
    public void start(String wadPath, String configDir, int width, int height,
                      int startEp, int startMap, int skill) throws Exception {
        logger.info("SessionRunner.start() — wadPath={}, configDir={}, {}x{}, E{}M{}, skill={}",
            wadPath, configDir, width, height, startEp, startMap, skill);

        startEncoderThread();

        gameThread = new Thread(
            () -> runGameLoop(wadPath, configDir, width, height, startEp, startMap, skill),
            "DOOM-GameThread"
        );
        gameThread.setDaemon(true);
        gameThread.start();

        // Block until engine init completes or times out
        boolean timedOut;
        try {
            timedOut = !initLatch.await(30, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new Exception("Interrupted while waiting for DOOM engine init", e);
        }

        if (timedOut) {
            gameThread.interrupt();
            throw new Exception("DOOM engine initialization timed out (30s) — check gateway log");
        }
        if (!initialized) {
            throw new Exception("DOOM engine initialization failed — check gateway log");
        }

        logger.info("SessionRunner.start() complete — engine running");
    }

    @Override
    public void stop() {
        logger.info("SessionRunner.stop() called");
        running = false;

        encoderRunning = false;
        if (encoderThread != null) {
            encoderThread.interrupt();
            try { encoderThread.join(2000); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        }

        if (gameThread != null && gameThread.isAlive()) {
            gameThread.interrupt();
            try {
                gameThread.join(5000);
                if (gameThread.isAlive()) {
                    logger.warn("DOOM game thread did not stop within 5 seconds");
                } else {
                    logger.info("DOOM game thread stopped cleanly");
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        // Clear headless callback in case thread didn't clean it up
        v.renderers.BufferedRenderer.setHeadlessCallback(null);
        logger.info("SessionRunner.stop() complete");
    }

    @Override
    public boolean isRunning() {
        return running && initialized;
    }

    // ── ISessionRunner: Frame output ─────────────────────────────────────────

    @Override
    public String getCurrentFrame() {
        if ("GAME_ENDED".equals(currentFrame.get())) return "GAME_ENDED";
        return currentFrameBytes.get() != null ? "READY" : "";
    }

    @Override
    public byte[] getCurrentFrameBytes() {
        return currentFrameBytes.get();
    }

    @Override
    public String getFrameContentType() {
        return frameContentType;
    }

    @Override
    public int getFrameSeq() {
        return encodedFrameSeq;
    }

    @Override
    public byte[] waitForNextFrame(int afterSeq, long timeoutMs) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        synchronized (frameLock) {
            while (encodedFrameSeq <= afterSeq && running && !"GAME_ENDED".equals(currentFrame.get())) {
                long remaining = deadline - System.currentTimeMillis();
                if (remaining <= 0) return null;
                frameLock.wait(remaining);
            }
        }
        return currentFrameBytes.get();
    }

    @Override
    public int getFrameNumber() {
        return frameCounter.get();
    }

    @Override
    @SuppressWarnings("unchecked")
    public int getGameTic() {
        Object dm = doomMain;
        return dm == null ? -1 : ((doom.DoomMain<byte[], byte[]>) dm).gametic;
    }

    // ── ISessionRunner: Input ────────────────────────────────────────────────

    @Override
    public void updatePressedKeys(Set<Integer> pressedKeys) {
        synchronized (keyLock) {
            // Releases first, then presses; keys the game has no use for are left out
            for (Integer kc : browserKeys) {
                if (!pressedKeys.contains(kc)) keyChanges.add(new int[] {kc, 0});
            }
            Set<Integer> held = new HashSet<>();
            for (Integer kc : pressedKeys) {
                if (kc == null || !KEY_MAP.containsKey(kc)) continue;
                if (!browserKeys.contains(kc)) {
                    if (keyChanges.size() >= MAX_QUEUED_KEY_CHANGES) continue;   // dropped, release and all
                    keyChanges.add(new int[] {kc, 1});
                }
                held.add(kc);
            }
            browserKeys = held;
        }
    }

    @Override
    public void addMouseInput(int dx, int dy, int buttons, int wheel) {
        if (dx != 0) mouseDx.addAndGet(dx);
        if (dy != 0) mouseDy.addAndGet(dy);
        mouseButtons = buttons & 7;
        if (wheel != 0) {
            wheelSteps.updateAndGet(w -> Math.max(-MAX_QUEUED_WHEEL_STEPS,
                                         Math.min(MAX_QUEUED_WHEEL_STEPS, w + wheel)));
        }
    }

    // ── ISessionRunner: Game control ─────────────────────────────────────────

    @Override
    @SuppressWarnings("unchecked")
    public void sendCheatKeys(String cheat) {
        if (doomMain == null || !initialized) return;
        doom.DoomMain<byte[], byte[]> dm = (doom.DoomMain<byte[], byte[]>) doomMain;
        for (char c : cheat.toUpperCase().toCharArray()) {
            if (c >= 'A' && c <= 'Z') {
                // W (87) and S (83) are remapped to SC_UP/SC_DOWN for WASD movement.
                // Cheat detector checks event.data2 (ASCII char code); SC_DOWN.data2 ≠ 's'.
                // Bypass KEY_MAP for these two letters: use SC_W/SC_S letter scan codes directly.
                if (c == 'W') {
                    dm.PostEvent(g.Signals.ScanCode.SC_W.doomEventDown);
                    dm.PostEvent(g.Signals.ScanCode.SC_W.doomEventUp);
                } else if (c == 'S') {
                    dm.PostEvent(g.Signals.ScanCode.SC_S.doomEventDown);
                    dm.PostEvent(g.Signals.ScanCode.SC_S.doomEventUp);
                } else {
                    injectKeyEvent(dm, (int) c, true);
                    injectKeyEvent(dm, (int) c, false);
                }
            }
        }
    }

    // ── ISessionRunner: Saves ────────────────────────────────────────────────

    private volatile String saveDir;
    private volatile java.util.function.IntConsumer saveListener;
    private volatile int startSave = -1;

    @Override
    public void setStartSave(int slot) { this.startSave = slot; }

    @Override
    @SuppressWarnings("unchecked")
    public void setSaveDir(String dir) {
        this.saveDir = dir;
        // Also while the game runs (a player signing in keeps an anonymous game's saves)
        Object dm = doomMain;
        if (dm != null && dir != null) ((doom.DoomMain<byte[], byte[]>) dm).saveDir = dir;
    }

    @Override
    @SuppressWarnings("unchecked")
    public int[] currentLevel() {
        Object o = doomMain;
        if (o == null || !initialized) return null;
        doom.DoomMain<byte[], byte[]> dm = (doom.DoomMain<byte[], byte[]>) o;
        defines.gamestate_t gs = dm.gamestate;
        // The title screen's demos play levels too: they count as the title
        if (dm.demoplayback || !dm.usergame) return new int[] {dm.gameepisode, dm.gamemap, 3, -1};
        int state = gs == defines.gamestate_t.GS_LEVEL ? 0
            : gs == defines.gamestate_t.GS_INTERMISSION ? 1
            : gs == defines.gamestate_t.GS_FINALE ? 2 : 3;
        return new int[] {dm.gameepisode, dm.gamemap, state, dm.gameskill == null ? -1 : dm.gameskill.ordinal()};
    }

    @Override
    public void setSaveListener(java.util.function.IntConsumer listener) { this.saveListener = listener; }

    /** Set by quickSave(), taken by the game thread at its next frame. */
    private volatile boolean quickSaveRequested;

    @Override
    @SuppressWarnings("unchecked")
    public boolean quickSave() {
        int[] at = currentLevel();
        if (at == null || at[2] != 0) return false;
        // Not over an open menu (or a save's name being typed): Esc first, as with F6's prompt
        Object o = doomMain;
        if (o != null && ((doom.DoomMain<byte[], byte[]>) o).menuactive) return false;
        quickSaveRequested = true;
        return true;
    }

    // ── ISessionRunner: The player's state, and commands ─────────────────────

    /** Commands for the game thread, run as the next tic starts (spawns, messages, pause, restart). */
    private final ConcurrentLinkedQueue<Runnable> gameCommands = new ConcurrentLinkedQueue<>();
    /** The newest state snapshot (game thread), and until when someone wants them (ms). */
    private volatile Map<String, Object> stateSnapshot;
    private volatile long stateWantedUntil;
    private int stateTic = -1;
    /** Monsters spawned by spawnMonsters() in this game */
    private volatile int spawned;
    /** The radar's reach: monsters this far away (map units) are listed */
    private static final int RADAR_RANGE = 1024;
    private static final int MAX_SPAWN = 5;

    @Override
    public Map<String, Object> playerState() {
        stateWantedUntil = System.currentTimeMillis() + 3000;
        return stateSnapshot;
    }

    @Override
    @SuppressWarnings("unchecked")
    public boolean spawnMonsters(String kind, int count) {
        Object o = doomMain;
        if (o == null || !initialized || !"imp".equals(kind) || count < 1) return false;
        doom.DoomMain<byte[], byte[]> dm = (doom.DoomMain<byte[], byte[]>) o;
        if (!inLevel(dm)) return false;
        int n = Math.min(count, MAX_SPAWN);
        gameCommands.add(() -> spawnNow(dm, data.mobjtype_t.MT_TROOP, n));
        return true;
    }

    @Override
    @SuppressWarnings("unchecked")
    public boolean showMessage(String text) {
        Object o = doomMain;
        if (o == null || !initialized || text == null) return false;
        doom.DoomMain<byte[], byte[]> dm = (doom.DoomMain<byte[], byte[]>) o;
        if (!inLevel(dm)) return false;
        String t = text;
        gameCommands.add(() -> dm.players[dm.consoleplayer].message = t);
        return true;
    }

    @Override
    @SuppressWarnings("unchecked")
    public boolean setPaused(boolean on) {
        Object o = doomMain;
        if (o == null || !initialized) return false;
        doom.DoomMain<byte[], byte[]> dm = (doom.DoomMain<byte[], byte[]>) o;
        if (!inLevel(dm)) return false;
        gameCommands.add(() -> {
            if (dm.paused == on) return;
            dm.paused = on;   // as G_Ticker's BTS_PAUSE does
            if (on) dm.doomSound.PauseSound(); else dm.doomSound.ResumeSound();
        });
        return true;
    }

    @Override
    @SuppressWarnings("unchecked")
    public boolean restartLevel() {
        Object o = doomMain;
        if (o == null || !initialized) return false;
        doom.DoomMain<byte[], byte[]> dm = (doom.DoomMain<byte[], byte[]>) o;
        if (!inLevel(dm)) return false;
        gameCommands.add(() -> {
            if (dm.paused) {
                dm.paused = false;
                dm.doomSound.ResumeSound();
            }
            dm.setGameAction(doom.gameaction_t.ga_loadlevel);   // as G_DoReborn in single player
        });
        return true;
    }

    @Override
    @SuppressWarnings("unchecked")
    public void setAlarmPulse(boolean on) {
        Object o = doomMain;
        if (o != null) ((doom.DoomMain<byte[], byte[]>) o).alarmPulse = on;
    }

    /** A single-player game in a level (not the title's demos). */
    private static boolean inLevel(doom.DoomMain<byte[], byte[]> dm) {
        return dm.gamestate == defines.gamestate_t.GS_LEVEL && dm.usergame && !dm.demoplayback;
    }

    /** Game thread: up to n monsters where they fit, in front of the player, facing them. */
    private void spawnNow(doom.DoomMain<byte[], byte[]> dm, data.mobjtype_t type, int n) {
        if (!inLevel(dm)) return;
        doom.player_t pl = dm.players[dm.consoleplayer];
        p.mobj_t pm = pl.mo;
        if (pm == null || pl.playerstate != data.Defines.PST_LIVE) return;
        int made = 0;
        int[] dists = {176, 240, 320, 128};
        int[] turns = {0, -25, 25, -50, 50, -75, 75};
        for (int dist : dists) {
            for (int turn : turns) {
                if (made >= n) break;
                long an = (pm.angle + (long) (turn / 360.0 * 4294967296.0)) & data.Tables.BITS32;
                int fine = data.Tables.toBAMIndex(an);
                int x = pm.x + m.fixed_t.FixedMul(dist * m.fixed_t.FRACUNIT, data.Tables.finecosine[fine]);
                int y = pm.y + m.fixed_t.FixedMul(dist * m.fixed_t.FRACUNIT, data.Tables.finesine[fine]);
                p.mobj_t mo = dm.actions.SpawnMobj(x, y, data.Defines.ONFLOORZ, type);
                if (!dm.actions.CheckPosition(mo, x, y) || !dm.actions.CheckSight(pm, mo)) {
                    dm.actions.RemoveMobj(mo);
                    continue;
                }
                p.mobj_t fog = dm.actions.SpawnMobj(x, y, mo.z, data.mobjtype_t.MT_TFOG);
                dm.actions.StartSound(fog, data.sounds.sfxenum_t.sfx_telept);
                mo.angle = (pm.angle + 0x80000000L) & data.Tables.BITS32;   // facing the player
                mo.target = pm;
                mo.SetMobjState(mo.info.seestate);
                made++;
            }
        }
        spawned += made;
        logger.info("Spawned {} of {} monsters ({}) in front of the player", made, n, type);
    }

    /** Game thread, as each tic starts: the commands, then a snapshot about 9 times a second. */
    private void gameThreadWork(doom.DoomMain<byte[], byte[]> dm) {
        Runnable r;
        while ((r = gameCommands.poll()) != null) {
            try {
                r.run();
            } catch (RuntimeException e) {
                logger.warn("Gateway command failed: {}", e.toString());
            }
        }
        if (System.currentTimeMillis() > stateWantedUntil) return;
        int tic = dm.gametic;
        if (tic == stateTic || (stateTic >= 0 && tic - stateTic < 4 && tic > stateTic)) return;
        stateTic = tic;
        try {
            stateSnapshot = snapshot(dm);
        } catch (RuntimeException e) {
            logger.debug("State snapshot failed: {}", e.toString());
        }
    }

    /**
     * The console player's state: where the game is (state 0 level, 1 intermission, 2 finale, 3
     * title), the level and its title, time and par (s), health, armor, weapon (weapontype_t
     * ordinal), ammo and its maximums by ammotype_t, kills, items and secrets with the level's
     * totals, position (map units), angle (degrees, 0 east, counterclockwise), speed (map units a
     * second), the counts (shots, their nominal damage as heat, damage dealt and taken, deaths, with
     * the tics of the last shot and hurt), what last hurt the player, paused, and the radar: live
     * monsters within RADAR_RANGE as {dx, dy} rows.
     */
    private Map<String, Object> snapshot(doom.DoomMain<byte[], byte[]> dm) {
        Map<String, Object> s = new HashMap<>();
        defines.gamestate_t gs = dm.gamestate;
        boolean title = dm.demoplayback || !dm.usergame;
        int state = title ? 3 : gs == defines.gamestate_t.GS_LEVEL ? 0
            : gs == defines.gamestate_t.GS_INTERMISSION ? 1 : gs == defines.gamestate_t.GS_FINALE ? 2 : 3;
        int i = dm.consoleplayer;
        doom.player_t pl = dm.players[i];
        s.put("state", state);
        s.put("gametic", dm.gametic);
        s.put("episode", dm.gameepisode);
        s.put("map", dm.gamemap);
        s.put("commercial", dm.isCommercial());
        s.put("skill", dm.gameskill == null ? -1 : dm.gameskill.ordinal());
        s.put("title", dm.headsUp == null ? "" : String.valueOf(dm.headsUp.levelTitle));
        s.put("levelTime", dm.leveltime / 35);
        s.put("par", dm.parSeconds());
        s.put("paused", dm.paused);
        s.put("alive", pl.playerstate == data.Defines.PST_LIVE);
        s.put("health", pl.health[0]);
        s.put("armor", pl.armorpoints[0]);
        s.put("armorType", pl.armortype);
        s.put("weapon", pl.readyweapon == null ? 0 : pl.readyweapon.ordinal());
        // The weapon can't fire: it's being changed (a change asked for, or the weapon going down or
        // coming up), or there's too little ammo for a shot (P_CheckAmmo's counts; firing then only
        // starts Doom's own change to another weapon)
        boolean switching = pl.pendingweapon != null && pl.pendingweapon != doom.weapontype_t.wp_nochange;
        if (!switching && pl.readyweapon != null && pl.psprites != null) {
            doom.weaponinfo_t wi = doom.items.weaponinfo[pl.readyweapon.ordinal()];
            data.state_t ws = pl.psprites[doom.player_t.ps_weapon].state;
            switching = ws != null && (ws == data.info.states[wi.upstate.ordinal()] || ws == data.info.states[wi.downstate.ordinal()]);
        }
        boolean dry = false;
        if (pl.readyweapon != null) {
            defines.ammotype_t at = doom.items.weaponinfo[pl.readyweapon.ordinal()].ammo;
            int need = pl.readyweapon == doom.weapontype_t.wp_bfg ? 40 : pl.readyweapon == doom.weapontype_t.wp_supershotgun ? 2 : 1;
            dry = at != defines.ammotype_t.am_noammo && pl.ammo[at.ordinal()] < need;
        }
        s.put("switching", switching);
        s.put("dry", dry);
        s.put("ammo", Arrays.copyOf(pl.ammo, 4));
        s.put("maxAmmo", Arrays.copyOf(pl.maxammo, 4));
        s.put("kills", pl.killcount);
        s.put("items", pl.itemcount);
        s.put("secrets", pl.secretcount);
        s.put("totalKills", dm.totalkills);
        s.put("totalItems", dm.totalitems);
        s.put("totalSecrets", dm.totalsecret);
        s.put("shots", dm.statShots[i]);
        s.put("heat", dm.statHeat[i]);
        s.put("dealt", dm.statDealt[i]);
        s.put("taken", dm.statTaken[i]);
        s.put("deaths", dm.statDeaths[i]);
        s.put("shotTic", dm.statShotTic[i]);
        s.put("hurtTic", dm.statHurtTic[i]);
        s.put("spawned", spawned);
        // What last hurt the player (its thing type, "MT_TROOP"; the player's own: "self"; "": the level)
        p.mobj_t att = pl.attacker;
        s.put("attacker", att == null ? "" : att == pl.mo ? "self" : att.type == null ? "" : att.type.name());
        p.mobj_t mo = pl.mo;
        if (mo != null) {
            double f = m.fixed_t.FRACUNIT;
            s.put("x", mo.x / f);
            s.put("y", mo.y / f);
            s.put("angle", (mo.angle & data.Tables.BITS32) * 360.0 / 4294967296.0);
            s.put("speed", Math.hypot(mo.momx / f, mo.momy / f) * 35);
            java.util.List<double[]> radar = new ArrayList<>();
            if (state == 0) {
                doom.thinker_t cap = dm.actions.getThinkerCap();
                int guard = 0;
                for (doom.thinker_t t = cap.next; t != null && t != cap && guard < 20000; t = t.next, guard++) {
                    if (!(t instanceof p.mobj_t) || t.thinkerFunction != p.ActiveStates.P_MobjThinker) continue;
                    p.mobj_t mon = (p.mobj_t) t;
                    if ((mon.flags & p.mobj_t.MF_COUNTKILL) == 0 || mon.health <= 0) continue;
                    double dx = (mon.x - mo.x) / f, dy = (mon.y - mo.y) / f;
                    if (Math.abs(dx) <= RADAR_RANGE && Math.abs(dy) <= RADAR_RANGE && Math.hypot(dx, dy) <= RADAR_RANGE) {
                        radar.add(new double[] {dx, dy});
                        if (radar.size() >= 32) break;
                    }
                }
            }
            s.put("radar", radar.toArray(new double[0][]));
        }
        return s;
    }

    /** Set when the game thread ended on an error rather than a quit. */
    private volatile boolean endedWithError;

    @Override
    public boolean endedWithError() { return endedWithError; }

    @Override
    @SuppressWarnings("unchecked")
    public void warp(int episode, int map, int skill) {
        if (doomMain == null || !initialized) {
            logger.warn("Cannot warp: engine not initialized");
            return;
        }
        doom.DoomMain<byte[], byte[]> dm = (doom.DoomMain<byte[], byte[]>) doomMain;
        defines.skill_t skillEnum = defines.skill_t.values()[Math.max(0, Math.min(4, skill))];
        dm.DeferedInitNew(skillEnum, episode, map);
        logger.info("Warp queued: E{}M{} skill={}", episode, map, skill);
    }

    @Override
    @SuppressWarnings("unchecked")
    public boolean isCommercial() {
        if (doomMain == null || !initialized) return false;
        try {
            doom.DoomMain<byte[], byte[]> dm = (doom.DoomMain<byte[], byte[]>) doomMain;
            return dm.isCommercial();
        } catch (Exception e) {
            return false;
        }
    }

    // ── ISessionRunner: Audio ────────────────────────────────────────────────

    @Override
    public SoundEventDTO[] pollSoundEvents() {
        if (soundQueue.isEmpty()) return new SoundEventDTO[0];
        SoundEventDTO[] events = soundQueue.toArray(new SoundEventDTO[0]);
        soundQueue.clear();
        return events;
    }

    /** Per-slot drain: in P2P mode each engine has its own queue; delegate to single-player. */
    @Override
    public SoundEventDTO[] pollSoundEvents(int slot) {
        return pollSoundEvents();
    }

    @Override
    public MusicStateDTO pollMusicState() {
        return latestMusic.getAndSet(null);
    }

    // ── ISessionRunner: Sound cache helpers ──────────────────────────────────

    @Override
    @SuppressWarnings("unchecked")
    public String[] discoverSounds() {
        if (doomMain == null || !initialized) return new String[0];
        try {
            doom.DoomMain<byte[], byte[]> dm = (doom.DoomMain<byte[], byte[]>) doomMain;
            return new DoomSoundExtractor(dm.wadLoader).discoverAllSounds();
        } catch (Exception e) {
            logger.warn("Error discovering sounds", e);
            return new String[0];
        }
    }

    @Override
    @SuppressWarnings("unchecked")
    public byte[] extractSoundAsWav(String soundName) {
        if (doomMain == null || !initialized) return null;
        try {
            doom.DoomMain<byte[], byte[]> dm = (doom.DoomMain<byte[], byte[]>) doomMain;
            return new DoomSoundExtractor(dm.wadLoader)
                .extractSoundAsWAV("DS" + soundName.toUpperCase());
        } catch (Exception e) {
            logger.warn("Error extracting sound: {}", soundName, e);
            return null;
        }
    }

    // ── ISessionRunner: Multiplayer ──────────────────────────────────────────

    @Override
    public void startMultiplayer(String wadPath, String configDir, int width, int height,
                                 int startEp, int startMap, int skill,
                                 int numPlayersArg) throws Exception {
        // Shared-simulation multiplayer removed in Phase 6.3; delegate to single-player start.
        start(wadPath, configDir, width, height, startEp, startMap, skill);
    }

    @Override
    public void startP2P(String wadPath, String configDir, int width, int height,
                         int startEp, int startMap, int skill,
                         int numPlayersArg, TikcmdBus bus, int playerSlot) throws Exception {
        this.numPlayers = Math.max(2, Math.min(4, numPlayersArg));
        this.p2pBus     = bus;
        this.p2pSlot    = playerSlot;
        this.p2pMode    = true;

        logger.info("SessionRunner.startP2P() — slot={} of {} players, wadPath={}",
                playerSlot, this.numPlayers, wadPath);

        startEncoderThread();

        gameThread = new Thread(
            () -> runGameLoop(wadPath, configDir, width, height, startEp, startMap, skill),
            "DOOM-P2P-Slot" + playerSlot
        );
        gameThread.setDaemon(true);
        gameThread.start();

        boolean timedOut;
        try {
            timedOut = !initLatch.await(30, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new Exception("Interrupted while waiting for DOOM P2P engine init (slot " + playerSlot + ")", e);
        }
        if (timedOut) {
            gameThread.interrupt();
            throw new Exception("DOOM P2P engine init timed out (30s) — slot " + playerSlot);
        }
        if (!initialized) {
            throw new Exception("DOOM P2P engine init failed — slot " + playerSlot + " — check gateway log");
        }
        logger.info("SessionRunner.startP2P() complete — slot {} running", playerSlot);
    }

    @Override
    public void updatePressedKeys(int slot, Set<Integer> pressedKeys) {
        // In P2P mode each engine owns one slot; route everything through the single-player path.
        updatePressedKeys(pressedKeys);
    }

    @Override
    public String getPlayerFrame(int slot) {
        return getCurrentFrame();
    }

    @Override
    public int getNumPlayers() { return numPlayers; }

    @Override
    public boolean isMultiplayer() { return p2pMode; }

    // ── Private: Encoder thread ───────────────────────────────────────────────

    /**
     * Starts the background JPEG encoder thread.
     * The game thread writes raw FrameData to pendingRawFrame; this thread encodes it
     * and updates currentFrame. Decoupling encoding from the game loop prevents JPEG
     * compression latency (~50-100ms) from blocking TikcmdBus synchronization.
     */
    private void startEncoderThread() {
        encoderRunning = true;
        encoderThread = new Thread(() -> {
            while (encoderRunning) {
                FrameData fd = pendingRawFrame.getAndSet(null);
                if (fd != null) {
                    try {
                        currentFrameBytes.set(usePng ? encoder.toPNG(fd) : encoder.toJPEG(fd));
                        synchronized (frameLock) { encodedFrameSeq++; frameLock.notifyAll(); }
                    } catch (Exception e) {
                        logger.error("Error encoding frame", e);
                    }
                } else {
                    // Until the game thread hands over a frame (it wakes this thread), at most 5 ms
                    java.util.concurrent.locks.LockSupport.parkNanos(5_000_000L);
                    if (Thread.currentThread().isInterrupted()) break;
                }
            }
        }, "doom-encoder");
        encoderThread.setDaemon(true);
        encoderThread.start();
    }

    // ── Private: Game loop (runs on dedicated game thread) ───────────────────

    @SuppressWarnings("unchecked")
    private void runGameLoop(String wadPath, String configDir, int width, int height,
                             int startEp, int startMap, int skill) {
        logger.info("DOOM game thread starting — WAD={}, {}x{}", wadPath, width, height);
        try {
            // Set thread context CL to this child CL so reflective lookups resolve here
            Thread.currentThread().setContextClassLoader(getClass().getClassLoader());

            // Register headless frame callback before engine init
            v.renderers.BufferedRenderer.setHeadlessCallback(this::onFrameRendered);
            logger.info("Headless frame callback registered on thread: {}",
                Thread.currentThread().getName());

            // CRITICAL: AWT headless must be set before Engine init to prevent window creation
            System.setProperty("java.awt.headless", "true");

            // Build CLI args
            ArrayList<String> argList = new ArrayList<>(Arrays.asList(
                "-iwad",   wadPath,
                "-width",  String.valueOf(width),
                "-height", String.valueOf(height),
                "-nogui",
                "-config", configDir + "doom.cfg"
            ));
            if (startEp > 0) {
                // Mocha DOOM's WarpFormat expects a single combined integer:
                //   non-commercial (episode-based): ep*10+map  e.g. E1M5 → 15
                //   commercial (DOOM2-style):        map        e.g. MAP12 → 12
                String wn = wadPath != null ? wadPath.toUpperCase() : "";
                boolean commercialWad = wn.contains("DOOM2") || wn.endsWith("TNT.WAD")
                                        || wn.contains("PLUTONIA");
                String warpVal = commercialWad
                    ? String.valueOf(startMap)
                    : String.valueOf(startEp * 10 + startMap);
                argList.addAll(Arrays.asList(
                    "-warp", warpVal,
                    "-skill", String.valueOf(skill + 1)   // CLI is 1-based
                ));
            }
            if (pwadPath != null && !pwadPath.isEmpty()) {
                argList.addAll(Arrays.asList("-file", pwadPath));
                logger.info("PWAD loaded: {}", pwadPath);
            }
            // The save folder before the engine starts (so -loadgame finds the save), and a save
            // to start from: the engine then skips its title and demos and goes straight in
            if (saveDir != null) doom.DoomMain.initialSaveDir = saveDir;
            if (startSave >= 0 && startSave < 6) {
                argList.addAll(Arrays.asList("-loadgame", String.valueOf(startSave)));
                logger.info("Starting from save slot {}", startSave);
            }
            String[] args = argList.toArray(new String[0]);
            logger.info("DOOM args: {}", Arrays.toString(args));

            // Create session-private config directory
            new File(configDir).mkdirs();
            logger.info("Config dir prepared: {}", configDir);

            // Seed config: screenblocks=10 removes the border frame around the play area.
            // Default is 9 (one tick below full-screen). Writing this before initializeWithArgs()
            // so the engine reads it on first load via the -config argument.
            File cfgFile = new File(configDir + "doom.cfg");
            if (!cfgFile.exists()) {
                try (java.io.PrintWriter cfgWriter = new java.io.PrintWriter(cfgFile)) {
                    cfgWriter.println("screenblocks 10");
                } catch (java.io.IOException ex) {
                    logger.warn("Failed to write doom.cfg defaults: {}", ex.getMessage());
                }
            }

            // Initialize engine singleton (scoped to THIS child ClassLoader)
            logger.info("Calling Engine.initializeWithArgs() — this CL: {}",
                getClass().getClassLoader());
            mochadoom.Engine.initializeWithArgs(args);
            logger.info("Engine.initializeWithArgs() returned — engine init complete");

            // Get DoomMain reference
            doomMain = mochadoom.Engine.getDoomMain();
            logger.info("DoomMain acquired: {}", doomMain.getClass().getName());

            // Remap movement keys to arrow scan codes (WASD + arrows both work)
            doom.DoomMain<byte[], byte[]> dm = (doom.DoomMain<byte[], byte[]>) doomMain;

            // The game's save folder and save listener (set before start)
            if (saveDir != null) dm.saveDir = saveDir;
            dm.saveListener = saveListener;

            // Input goes in as each tic starts, so it makes that tic (see DoomMain.startTicHook)
            dm.startTicHook = this::processInputEvents;
            dm.key_up          = g.Signals.ScanCode.SC_UP.ordinal();
            dm.key_down        = g.Signals.ScanCode.SC_DOWN.ordinal();
            dm.key_left        = g.Signals.ScanCode.SC_LEFT.ordinal();
            dm.key_right       = g.Signals.ScanCode.SC_RIGHT.ordinal();
            dm.key_strafeleft  = g.Signals.ScanCode.SC_A.ordinal();
            dm.key_straferight = g.Signals.ScanCode.SC_D.ordinal();
            logger.info("Key bindings remapped (arrows + WASD)");

            // Mouse buttons, WASD style: left fires, right uses (Chocolate Doom's
            // mouseb_use); no mouse strafe or mouse-forward buttons (-1 = unbound).
            dm.mousebfire    = 0;
            dm.mousebuse     = 1;
            dm.mousebstrafe  = -1;
            dm.mousebforward = -1;
            dm.use_mouse     = true;

            GameplayOptions opts = gameplayOptions;
            dm.mouselook = opts.isMouselook();
            dm.autoaim   = opts.isAutoaim();
            // Single player only: the new game's first level begins with the full loadout, and a
            // game started from a save never does (the engine also skips netgames and loads)
            dm.loadout   = opts.isLoadout() && !p2pMode && startSave < 0;
            dm.crosshair = crosshairOn;
            logger.info("Gameplay options: {}", opts);

            // ── P2P multiplayer setup (after init, before setupLoop) ─────────
            if (p2pMode && numPlayers > 1 && p2pBus != null) {
                doom.P2PNetDriver<byte[], byte[]> drv =
                    new doom.P2PNetDriver<>(dm, numPlayers, p2pSlot, p2pBus);
                dm.systemNetworking = drv;
                drv.setupForGame();
                logger.info("P2PNetDriver installed: slot {} of {} players", p2pSlot, numPlayers);
            }

            // Auto-warp to MAP01/E1M1 when a PWAD is loaded without an explicit warp target.
            // Matches typical source port behavior: -file mymod.wad drops straight into the first map.
            //
            // Cannot use DeferedInitNew() here: setupLoop() checks autostart before entering DoomLoop().
            // When autostart==false it calls StartTitle() which sets gameaction=ga_nothing, wiping any
            // deferred action we queued. Setting autostart=true (with the desired skill/ep/map) makes
            // setupLoop() call InitNew() directly instead, bypassing StartTitle() entirely.
            if (pwadPath != null && !pwadPath.isEmpty() && startEp == 0) {
                dm.startskill   = defines.skill_t.values()[Math.max(0, Math.min(4, skill))];
                dm.startepisode = 1;
                dm.startmap     = 1;
                dm.autostart    = true;
                logger.info("PWAD auto-warp: autostart=true, E1M1/MAP01, skill {}", skill + 1);
            }

            // Signal successful initialization to start()
            running     = true;
            initialized = true;
            initLatch.countDown();
            logger.info("Engine initialized — entering game loop");

            // Blocks until thread is interrupted or DOOM quit is called
            dm.setupLoop();
            logger.info("DOOM game loop exited normally");

        } catch (Throwable e) {
            String msg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
            if (msg.contains("quit requested") || msg.contains("interrupted")) {
                logger.info("DOOM game thread: clean exit ({})", msg);
            } else {
                endedWithError = true;   // the page says so, rather than treat it as a quit
                logger.error("DOOM game thread error: {}", msg, e);
            }
        } finally {
            running = false;
            // Set sentinel so the browser detects a clean engine exit (e.g. End Game menu action).
            // Only set if the engine fully initialized — avoids false positives on startup failure.
            if (initialized) {
                currentFrame.set("GAME_ENDED");
                synchronized (frameLock) { frameLock.notifyAll(); }
            }
            // Release latch so start() doesn't hang if init never completed
            initLatch.countDown();
            v.renderers.BufferedRenderer.setHeadlessCallback(null);
            logger.info("DOOM game thread finished");
        }
    }

    // ── Private: Frame callback (35 Hz, game thread) ─────────────────────────

    @SuppressWarnings("unchecked")
    private void onFrameRendered(FrameData frameData) {
        // Detect End Game: player was in a level and the game has returned to the title screen.
        // M_EndGameResponse calls StartTitle() which transitions gamestate → GS_DEMOSCREEN but
        // never exits DoomLoop(), so the finally block never runs. We detect the transition here
        // and push the GAME_ENDED sentinel so the browser shows the overlay immediately.
        // This also fires on natural game completion (e.g. after the DOOM2 finale).
        if (doomMain != null) {
            doom.DoomMain<byte[], byte[]> dm = (doom.DoomMain<byte[], byte[]>) doomMain;
            defines.gamestate_t gs = dm.gamestate;
            if (gs == defines.gamestate_t.GS_LEVEL && dm.usergame && !dm.demoplayback) {
                // The player's own game: not the title screen's demos, which play levels too and
                // return to the title when they end
                wasInGame = true;
            } else if (wasInGame && gs == defines.gamestate_t.GS_DEMOSCREEN) {
                logger.info("Game returned to title screen after playing — signalling GAME_ENDED");
                wasInGame = false;
                currentFrame.set("GAME_ENDED");
                synchronized (frameLock) { frameLock.notifyAll(); }
                running = false;
                return;
            }
        }

        processInputEvents();
        if (quickSaveRequested && doomMain != null) {
            quickSaveRequested = false;
            doom.DoomMain<byte[], byte[]> dm = (doom.DoomMain<byte[], byte[]>) doomMain;
            if (dm.menu != null) dm.menu.quickSaveNow();
        }
        collectSoundEvents();
        collectMusicState();

        // Copy raw pixels — engine reuses frameData.framebuffer on the next frame.
        // Hand off to encoder thread; do NOT encode here (blocks game loop / TikcmdBus).
        byte[] fbCopy  = Arrays.copyOf(frameData.framebuffer, frameData.framebuffer.length);
        byte[] palCopy = Arrays.copyOf(frameData.palette,     frameData.palette.length);
        pendingRawFrame.set(new FrameData(fbCopy, palCopy, frameData.width, frameData.height));
        Thread enc = encoderThread;
        if (enc != null) java.util.concurrent.locks.LockSupport.unpark(enc);

        int frame = frameCounter.getAndIncrement();
        if (frame % (35 * 5) == 0) {
            logP2PStatus(frame);
        }
    }

    /** Logs P2P gametic heartbeat every 5 seconds in multiplayer mode. */
    @SuppressWarnings("unchecked")
    private void logP2PStatus(int frame) {
        if (!p2pMode || doomMain == null) return;
        try {
            doom.DoomMain<byte[], byte[]> dm = (doom.DoomMain<byte[], byte[]>) doomMain;
            // gametic is public on DoomStatus; maketic/nettics are package-private (logged by P2PNetDriver)
            logger.debug("[P2P slot={}] heartbeat: frame={}, gametic={}", p2pSlot, frame, dm.gametic);
        } catch (Exception e) {
            // ignore — DoomMain fields may be in flux during startup
        }
    }

    @SuppressWarnings("unchecked")
    private void processInputEvents() {
        if (doomMain == null) return;
        doom.DoomMain<byte[], byte[]> dm = (doom.DoomMain<byte[], byte[]>) doomMain;
        dm.crosshair = crosshairOn;
        processMouseInput(dm);
        // The key changes since the last tic, in order; the engine's event ring holds 64
        int[][] changes;
        synchronized (keyLock) {
            int n = Math.min(keyChanges.size(), MAX_KEY_CHANGES_PER_TIC);
            changes = new int[n][];
            for (int i = 0; i < n; i++) changes[i] = keyChanges.poll();
        }
        for (int[] ch : changes) injectKeyEvent(dm, ch[0], ch[1] == 1);
        gameThreadWork(dm);
    }

    /** Key changes posted in one tic at most (the rest wait for the next): half the engine's ring. */
    private static final int MAX_KEY_CHANGES_PER_TIC = 32;

    // W and S move as the arrows do, but type their letters: Chocolate Doom's events carry the
    // bound key and the typed character apart, so a letter bound to movement still spells the
    // cheat codes (IDSPISPOPD, IDBEHOLDS, IDCHOPPERS, IDMYPOS). Only the cheats read the character.
    private static final doom.event_t W_DOWN = new doom.event_t.keyevent_t(doom.evtype_t.ev_keydown, g.Signals.ScanCode.SC_UP, 'w');
    private static final doom.event_t W_UP   = new doom.event_t.keyevent_t(doom.evtype_t.ev_keyup,   g.Signals.ScanCode.SC_UP, 'w');
    private static final doom.event_t S_DOWN = new doom.event_t.keyevent_t(doom.evtype_t.ev_keydown, g.Signals.ScanCode.SC_DOWN, 's');
    private static final doom.event_t S_UP   = new doom.event_t.keyevent_t(doom.evtype_t.ev_keyup,   g.Signals.ScanCode.SC_DOWN, 's');

    /** The engine event for a browser key, or null: W and S as the arrows, typing their letters. */
    static doom.event_t keyEvent(int jsKeyCode, boolean pressed, boolean enteringText) {
        // While a save's name is typed, W and S are just letters
        if (jsKeyCode == 87 && !enteringText) return pressed ? W_DOWN : W_UP;
        if (jsKeyCode == 83 && !enteringText) return pressed ? S_DOWN : S_UP;
        g.Signals.ScanCode sc = jsKeyCode == 87 ? g.Signals.ScanCode.SC_W
            : jsKeyCode == 83 ? g.Signals.ScanCode.SC_S : KEY_MAP.get(jsKeyCode);
        return sc == null ? null : pressed ? sc.doomEventDown : sc.doomEventUp;
    }

    /**
     * Posts at most one mouse event per tic. The engine's responder overwrites
     * mousex/mousey on every event, so movement must be added up here first.
     * Wheel steps are handed out one per tic, like Chocolate Doom's next_weapon.
     */
    private void processMouseInput(doom.DoomMain<byte[], byte[]> dm) {
        int dx = mouseDx.getAndSet(0);
        int dy = mouseDy.getAndSet(0);
        int buttons = mouseButtons;
        if (dx != 0 || dy != 0 || buttons != prevMouseButtons) {
            dm.PostEvent(new doom.event_t.mouseevent_t(doom.evtype_t.ev_mouse, buttons, dx, dy));
            prevMouseButtons = buttons;
        }

        if (dm.nextWeaponRequest == 0) {
            int w = wheelSteps.get();
            if (w != 0) {
                int step = w > 0 ? 1 : -1;
                wheelSteps.addAndGet(-step);
                // Only in a level: on the title screen or in a menu there is no weapon to change.
                if (dm.gamestate == defines.gamestate_t.GS_LEVEL && !dm.menuactive) {
                    dm.nextWeaponRequest = step;
                }
            }
        }
    }

    private void injectKeyEvent(doom.DoomMain<byte[], byte[]> dm, int jsKeyCode, boolean pressed) {
        doom.event_t ev = keyEvent(jsKeyCode, pressed, dm.menu != null && dm.menu.isEnteringText());
        if (ev != null) dm.PostEvent(ev);
    }

    @SuppressWarnings("unchecked")
    private void collectSoundEvents() {
        if (doomMain == null) return;
        try {
            doom.DoomMain<byte[], byte[]> dm = (doom.DoomMain<byte[], byte[]>) doomMain;
            if (dm.soundDriver instanceof s.HeadlessSoundDriver) {
                s.HeadlessSoundDriver drv = (s.HeadlessSoundDriver) dm.soundDriver;
                for (s.HeadlessSoundDriver.SoundEvent ev : drv.pollSoundEvents()) {
                    // In P2P mode AdjustSoundParams already ran relative to this engine's
                    // consoleplayer, so vol/sep are correct without any recalculation.
                    soundQueue.offer(new SoundEventDTO(ev.sfxName, ev.volume, ev.separation, ev.pitch));
                }
            }
        } catch (Exception e) {
            logger.warn("Error collecting sound events", e);
        }
    }

    @SuppressWarnings("unchecked")
    private void collectMusicState() {
        if (doomMain == null) return;
        try {
            doom.DoomMain<byte[], byte[]> dm = (doom.DoomMain<byte[], byte[]>) doomMain;
            if (dm.music instanceof s.HeadlessMusicDriver) {
                s.HeadlessMusicDriver drv = (s.HeadlessMusicDriver) dm.music;
                if (drv.hasChanged()) {
                    // Pre-convert MUS → standard MIDI here (in the child CL where s.MusReader is available).
                    // The gateway cannot reference s.MusReader, so we pass ready-made MIDI bytes in the DTO.
                    byte[] midiData = null;
                    byte[] musData  = drv.getCurrentMusData();
                    if (musData != null) {
                        try {
                            java.io.ByteArrayInputStream  bis  = new java.io.ByteArrayInputStream(musData);
                            javax.sound.midi.Sequence     seq  = s.MusReader.getSequence(bis);
                            java.io.ByteArrayOutputStream baos = new java.io.ByteArrayOutputStream();
                            javax.sound.midi.MidiSystem.write(seq, 1, baos);
                            midiData = baos.toByteArray();
                            logger.debug("MUS→MIDI conversion: {} MUS bytes → {} MIDI bytes",
                                musData.length, midiData.length);
                        } catch (Exception e) {
                            logger.warn("MUS→MIDI conversion failed", e);
                        }
                    }
                    latestMusic.set(new MusicStateDTO(midiData, drv.isPlaying(), drv.isLooping(), drv.getVolume()));
                    drv.clearChanged();
                }
            }
        } catch (Exception e) {
            logger.warn("Error collecting music state", e);
        }
    }
}
