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

import java.util.Set;

/**
 * Interface between gateway.jar (parent CL) and headless-renderer.jar (child CL).
 *
 * All method signatures must use only java.lang/java.util types or com.doom.common types.
 * Both sides of the boundary load com.doom.common from the parent CL, so the reflected
 * cast to ISessionRunner works without a ClassCastException.
 *
 * Don't add methods that reference engine types (doom/mochadoom/g/s/v/w/i packages) —
 * the child CL would load them and the cast at the boundary would fail.
 */
public interface ISessionRunner {

    // ── Lifecycle ────────────────────────────────────────────────────────────

    /** Starts the DOOM engine. Blocks up to 30s for init; throws on timeout or failure. */
    void start(String wadPath, String configDir, int width, int height,
               int startEp, int startMap, int skill) throws Exception;

    /** Stops the engine and releases all resources. */
    void stop();

    /** True if the engine is up and running. */
    boolean isRunning();

    // ── Frame output ─────────────────────────────────────────────────────────

    /** "jpeg" (default) or "png" — set before start(). */
    default void setFrameFormat(String format) {}

    /** Adjusts JPEG encoding quality (0.0–1.0). Safe to call at runtime; takes effect on next frame. */
    default void setJpegQuality(float quality) {}

    /** Optional PWAD/mod file path to load via -file. Null means no PWAD. Set before start(). */
    default void setPwadPath(String path) {}

    /**
     * Mouselook / autoaim for this game. Call before start()/startP2P();
     * every engine in a match must get the same options.
     */
    default void setGameplayOptions(GameplayOptions options) {}

    /**
     * Sentinel value only: "" (no frame yet), "READY" (frame bytes available),
     * or "GAME_ENDED" (engine exited). Does NOT return a data URI.
     */
    String getCurrentFrame();

    /** Raw JPEG or PNG bytes of the current frame. Null if no frame yet. */
    default byte[] getCurrentFrameBytes() { return null; }

    /** MIME type for getCurrentFrameBytes(): "image/jpeg" or "image/png". */
    default String getFrameContentType() { return "image/jpeg"; }

    /**
     * Monotonically increasing counter incremented each time a new encoded frame is stored.
     * Use as the `afterSeq` argument to waitForNextFrame().
     */
    default int getFrameSeq() { return 0; }

    /**
     * Blocks until an encoded frame with sequence > afterSeq is available, then returns its bytes.
     * Returns null on timeout or if the session ends with no new frame.
     */
    default byte[] waitForNextFrame(int afterSeq, long timeoutMs) throws InterruptedException { return null; }

    /** Total frames rendered so far. */
    int getFrameNumber();

    /**
     * The engine's game tic (35 per second while the game runs), or -1 if unknown.
     * Unlike the frame count, it stops while a deathmatch engine waits for its peers.
     */
    default int getGameTic() { return -1; }

    // ── Input ────────────────────────────────────────────────────────────────

    /** Updates the pressed key set. Servlet thread writes, game loop reads at 35 Hz. */
    void updatePressedKeys(Set<Integer> pressedKeys);

    /**
     * Mouse input from the browser, added up until the next game tic.
     *
     * @param dx      horizontal movement, positive = right
     * @param dy      vertical movement in DOOM's convention, positive = mouse pushed away (up)
     * @param buttons current button state: 1 left, 2 right, 4 middle
     * @param wheel   weapon steps from the wheel: positive = next weapon, negative = previous
     */
    default void addMouseInput(int dx, int dy, int buttons, int wheel) {}

    /** Shows or hides the crosshair. Display only, so it can change at any time. */
    default void setCrosshair(boolean on) {}

    // ── Game control ─────────────────────────────────────────────────────────

    /** Sends a cheat string as key events. Handles the W/S bypass for IDSPISPOPD. */
    void sendCheatKeys(String cheat);

    /** Warps to ep/map at the given skill. Thread-safe. */
    void warp(int episode, int map, int skill);

    // ── Saves ────────────────────────────────────────────────────────────────

    /**
     * The folder this game's saves go in (absolute, ending in a separator). Call before
     * {@code start}; without one the engine saves in the working directory, as vanilla does.
     */
    default void setSaveDir(String dir) {}

    /** Told the slot (0-5) after each save is written, on the game thread. Call before {@code start}. */
    default void setSaveListener(java.util.function.IntConsumer listener) {}

    /** True once the game has ended on an error (not a quit or End Game from its menu). */
    default boolean endedWithError() { return false; }

    /**
     * A save slot (0-5) of the save folder to start the game from, instead of the title screen.
     * Call before {@code start}, with {@link #setSaveDir}.
     */
    default void setStartSave(int slot) {}

    /**
     * Where the game is: {episode, map, state, skill} with state 0 in a level, 1 at the
     * intermission, 2 at the finale, 3 at the title and demos, and skill 0-4 (-1 if unknown); null
     * before the engine is up. Thread-safe (a
     * snapshot of fields the game thread writes).
     */
    default int[] currentLevel() { return null; }

    /**
     * Quick save, as the play page's [Quick Save]: to the quick-save slot without the game's
     * prompt, or the first empty slot. Runs on the game thread at its next frame. False if the
     * game isn't in a level (the title and its demos count as not) or a menu is open.
     */
    default boolean quickSave() { return false; }

    // ── The player's state, and commands from the gateway ─────────────────────

    /**
     * The console player's state as plain values (Integer, Long, Double, Boolean, String, int[]
     * and double[][]), taken on the game thread about 9 times a second while someone asks for
     * it; null before the first one. The keys are SessionRunner.playerState's. The first call
     * starts the snapshots: the next one has them.
     */
    default java.util.Map<String, Object> playerState() { return null; }

    /**
     * Spawns up to count monsters of the given kind ("imp" for now) a few meters in front of the
     * player, where they fit and the player can see them, with the teleport fog, at the start of
     * the next tic. False if the game isn't in a level with the player alive.
     */
    default boolean spawnMonsters(String kind, int count) { return false; }

    /** Shows a line in the game's message area (HUD), as a pickup message is shown. */
    default boolean showMessage(String text) { return false; }

    /** Pauses or resumes the game, as the Pause key does. False if the game isn't in a level. */
    default boolean setPaused(boolean paused) { return false; }

    /** Starts the current level over (the player keeps what they carry, unless dead). */
    default boolean restartLevel() { return false; }

    /** Turns on or off a slow pulse of the game's red damage palette (an alarm, in the frame itself). */
    default void setAlarmPulse(boolean on) {}

    /**
     * True if the loaded WAD is a commercial title (DOOM2/Final DOOM).
     * Affects map addressing (MAP01-MAP32) and cheat codes (IDCLIP vs IDSPISPOPD).
     */
    boolean isCommercial();

    // ── Audio — drain-and-clear ───────────────────────────────────────────────

    /** Drains and returns pending sound events. Never null. */
    SoundEventDTO[] pollSoundEvents();

    /** Per-slot audio drain for multiplayer. Default delegates to pollSoundEvents(). */
    default SoundEventDTO[] pollSoundEvents(int slot) {
        return pollSoundEvents();
    }

    /** Returns and clears the latest music state. Null if unchanged since last call. */
    MusicStateDTO pollMusicState();

    // ── Sound cache helpers (called once per WAD by SessionManager) ───────────

    /** Returns all DS* lump names from the WAD. Call after start(). */
    String[] discoverSounds();

    /** Extracts a named sound as a WAV byte array. Null if not found. Call after start(). */
    byte[] extractSoundAsWav(String soundName);

    // ── Multiplayer ───────────────────────────────────────────────────────────

    /** Shared-engine multiplayer start (legacy). Default falls back to start(). */
    default void startMultiplayer(String wadPath, String configDir, int width, int height,
                                  int startEp, int startMap, int skill,
                                  int numPlayers) throws Exception {
        start(wadPath, configDir, width, height, startEp, startMap, skill);
    }

    /** P2P deathmatch — independent engine per player, TikcmdBus for lockstep sync. Default falls back to start(). */
    default void startP2P(String wadPath, String configDir, int width, int height,
                          int startEp, int startMap, int skill,
                          int numPlayers, TikcmdBus bus, int playerSlot) throws Exception {
        start(wadPath, configDir, width, height, startEp, startMap, skill);
    }

    /** Per-slot key update. Default routes slot 0 to updatePressedKeys(). */
    default void updatePressedKeys(int slot, Set<Integer> pressedKeys) {
        if (slot == 0) updatePressedKeys(pressedKeys);
    }

    /** Returns the current frame for the given player slot. Defaults to getCurrentFrame(). */
    default String getPlayerFrame(int slot) {
        return getCurrentFrame();
    }

    /** Number of players in this session (1 = single-player). */
    default int getNumPlayers() { return 1; }

    /** True if this session was started in multiplayer mode. */
    default boolean isMultiplayer() { return false; }
}
