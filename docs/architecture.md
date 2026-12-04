# Architecture

[← Back to the README](../README.md)

How the module is put together: what runs where, how a game starts, how games, players and saves
are kept apart, the multiplayer design, and where everything lives in the repository.

- [Architecture Overview](#architecture-overview)
- [Technology Stack](#technology-stack)
- [Key Design Decisions](#key-design-decisions)
- [The demo build](#the-demo-build)
- [Repository Structure](#repository-structure)

---

## Architecture Overview

```mermaid
flowchart TB
    subgraph Browser["Each player's browser"]
        direction LR
        Start["Start page<br/>/system/doom<br/>player.js, owner.js, maps.js"]
        Play["Play page, in the doom-game tab<br/>/system/doom/play<br/>play.js, mouse.js, maps.js"]
        Start -.->|"Start Game"| Play
    end

    subgraph Gateway["Ignition gateway"]
        direction TB
        subgraph Web["Servlets"]
            direction LR
            Socket["DoomWebSocketServlet<br/>/system/doom-ws"]
            Servlet["DoomInputServlet<br/>pages, PlayerRoutes, LicensesPage<br/>frames, sounds, music"]
        end
        subgraph Games["Games"]
            direction TB
            Manager["SessionManager<br/>cap, idle timeout, sound cache<br/>AccessControl, Players"]
            subgraph Match["A deathmatch"]
                direction TB
                MatchS["MatchSession<br/>a DoomSession and engine per player"]
                Bus["TikcmdBus<br/>tic commands, in lockstep"]
                MatchS --- Bus
            end
            subgraph Game["A single-player game"]
                direction TB
                Session["DoomSession"]
                Engine["SessionClassLoader: headless-renderer.jar<br/>SessionRunner, Mocha DOOM, FrameEncoder"]
                Session --> Engine
            end
            Manager --> Session
            Manager --> MatchS
        end
        Files[("user-lib/doom/<br/>iwads, pwads, soundfonts<br/>players, games, settings")]
        Manager --- Files
        Session ---|"saves"| Files
    end

    Start -->|"health, player, owner"| Servlet
    Play -->|"play, game"| Servlet
    Play <==>|"frame stream,<br/>sounds, music"| Servlet
    Play <==>|"WebSocket: input,<br/>sound, music, ended"| Socket
    Servlet --> Manager
    Socket <==> Session
    Socket <==> MatchS
```

| Part | Where | What it does |
|---|---|---|
| Start page | `GET /system/doom` (`DoomLandingPage`) | The Player bar, Single Player, Deathmatch, Saves, Matches, the Games table, Admin Settings |
| `player.js` | start page | The Player bar, sign-in dialogs, the Saves card, Continue |
| `owner.js` | start page | First-run setup, the master password, Admin Settings, ending games |
| `maps.js` | both pages | Each IWAD's levels by name, and its game's title |
| Play page | `GET /system/doom/play?session=ID`, a match's `match/join` (`DoomPlayPage`) | The frame stream in an `<img>`, the keyboard, the WebSocket (or SSE and POST), Web Audio sound and the music |
| `play.js` | play page | The bar ([Sound], [Quick Save], [End Game] or [Leave], [Back]), the level and skill, the connection watchdog, the end-of-game overlays |
| `mouse.js` | play page | Pointer lock and mouse messages, [Fullscreen] |
| Controls Help | `GET /system/doom/controls` (`DoomControlsPage`) | The keys and the mouse |
| Licenses | `GET /system/doom/licenses` (`LicensesPage`) | The module's license and each component's, from the jar |
| WebSocket | `/system/doom-ws?session=ID` (`&match=ID` in a match) | Text messages: input one way, sound, music, quality and the end of the game the other |
| Requests | `/system/doom/frame/stream`, `sounds`, `music/midi`, `music/sf/*`, `input`, `events/stream`, `match/*` | Frames, sound effects as WAV, music as MIDI, the soundfonts; the POST and SSE fallback; the same for a match player |
| Player and game routes | `/system/doom/player/*`, `game/*` (`PlayerRoutes`) | Sign in and out, the saves, load a save; the bar's level, Quick Save, End Game |
| Owner routes | `/system/doom/owner/*`, `auth` (`DoomInputServlet`, `AccessControl`) | The master password, Admin Settings, the play password |
| `GatewayHook` | gateway | Finds `headless-renderer.jar`, opens `SessionManager` on `user-lib/doom/`, registers both servlets |
| `SessionManager` | gateway | The games and matches: the cap, the idle timeout, the WADs, each WAD's sound cache, the health JSON |
| `AccessControl` | gateway | Passwords, the setup code, the settings in `doom-settings.properties` |
| `Players` | gateway | Signed-in players' folders and saves, the hourly saves sweep |
| `BrowserId` | gateway | The browser's cookie that games and match players belong to |
| `DoomSession` | gateway | One engine in its own class loader; the game's save folder, owner and player |
| `MatchSession` | gateway | A deathmatch: an engine per player, started together once every slot is taken |
| `SessionClassLoader` | gateway | Child-first class loader over `headless-renderer.jar`, one per engine |
| `ISessionRunner`, `TikcmdBus`, DTOs | `common.jar` | What the gateway and the engines share, loaded once by the module |
| `SessionRunner` | `headless-renderer.jar` | Drives Mocha DOOM on its own thread: input in, frames, sound and music out, saves |
| `FrameEncoder` | `headless-renderer.jar` | Palette frames to PNG or JPEG, on an encoder thread of the game's |
| `P2PNetDriver` | `headless-renderer.jar` | A match engine's network: tic commands through the `TikcmdBus` |

**Starting a game.** What happens between **[Start Game]** and the first frame:

```mermaid
sequenceDiagram
    autonumber
    participant S as Start page
    participant T as Game tab (doom-game)
    participant G as Gateway servlets
    participant M as SessionManager
    participant E as The game (DoomSession, engine)
    S->>T: opens /play (WAD, skill, level) during the click
    T->>G: GET /play
    G-->>T: a small page that makes the game's id<br/>(or keeps the tab's)
    T->>G: GET /play?session=ID
    Note over G: the play password, the browser's cookie<br/>(made if it has none), the signed-in player
    G->>M: getOrCreate: the cap, the WAD, the save folder
    M->>E: a new DoomSession, then start()
    Note over E: a SessionClassLoader loads headless-renderer.jar<br/>SessionRunner starts the encoder and game threads<br/>and waits for Mocha DOOM to initialize (up to 30 s)
    E-->>M: running
    M-->>G: the game (none at the cap: the Gateway Full page)
    Note over G: the game is this browser's, and its other games end
    G-->>T: the play page, with the game's id
    T->>G: GET frame/stream?session=ID
    T->>G: WebSocket /system/doom-ws?session=ID
    E->>G: the first frame, rendered and encoded (PNG)
    G-->>T: the first frame, one part of the stream
    loop while the game runs
        T->>G: key and mouse changes (WebSocket)
        G-->>T: sound events, music changes (WebSocket)
        G-->>T: each new frame (the stream)
        T->>G: game/state every 2 s, for the bar's level
    end
```

**Everything runs on the gateway.** Each game is a Mocha DOOM engine in the gateway's own JVM,
rendering in software at 640x400 and 35 tics a second. The browser doesn't need the WAD. It shows
the frames the gateway pushes, plays the sound effects it's told about (fetched once as WAV files
cut from the WAD) and each music track (converted from MUS to MIDI on the gateway, played with a
soundfont in the browser), and sends the keys and the mouse back.

**One game in one tab.** The start page opens games in a tab of its own, named `doom-game`,
during the click (pop-up blockers allow only that; if the browser still blocks it, the game plays
in the start page's tab). Each Start Game makes a new id (a UUID, made in the tab) and puts it in
the play page's address, so a reload goes back to the same game. A browser has one game at a
time: starting a new one, or creating or joining a match, ends its others, as two would share one
player's saves. A link from another site can't start a game (it would end the running one; the
browser's `Sec-Fetch-Site` header tells). The play page's [Back] closes the game tab and brings the
start page forward, refreshed; in a match, [Leave] tells the gateway first, which frees the
player's slot in the lobby or drops them from the running match.

**Games belong to a browser.** The first game a browser starts gives it a random id in an HttpOnly
cookie (`doombrowser`, `BrowserId`). A game belongs to the browser that started it, and every
request about it (the frames, the WebSocket, input, sounds, the bar's routes) must carry that
cookie, so a game's id seen in a URL opens nothing anywhere else ("Not your game"). A match player
belongs to the browser that joined with it the same way, and a match's frames and sounds go only
to its players. The WebSocket opens only from this gateway's pages (its `Origin`) and only for a
game or match player that already exists and is that browser's; each message checks again. The start page's Games table and the
health JSON don't show game ids at all: each game appears by a short reference (the first 10 hex
digits of a SHA-256 of its id), with its WAD, whether its player signed in (never the name),
its level and times, and no server paths. The admin's End button ends a game by that reference.

**Players and saves.** A player is anonymous unless they sign in. An anonymous game saves in a
folder of its own, `user-lib/doom/games/<id>/`, deleted when the game ends (and cleared at every
module start, for any a restart left behind). A signed-in player has a name and a password. Their
id is PBKDF2 of both, keyed with a key of the gateway's own (in the settings file), so no password
is stored, and the browser keeps the id in a cookie (`doomplayer`). Their folder in
`user-lib/doom/players/` is named by a hash of that id, and holds `player.properties` and a folder
of saves per game: `DOOM2/`, or `DOOM2+mymod/` with a PWAD. Each has DOOM's six slots
(`doomsav0.dsg` to `doomsav5.dsg`) and a 192-pixel-wide JPEG picture of the game beside each,
taken from the player's frame a moment after the save. A player signing in mid-game can keep that game's
saves: they're copied over, and the game saves in the player's folder from then on. Saves of
players who haven't played for the admin's **Saves kept** days are deleted by an hourly sweep; the
folder and the sign-in stay. Loading a save from the Saves card starts a new game from it
(`-loadgame`), so the engine skips its title screen. A match has no save folder, so its engines
refuse to save ("you can't save in a match!"); vanilla would write `doomsavN.dsg` into the
gateway's working directory from every player's engine at once. An engine's config folder in the
temp folder gets a random name the gateway makes, and cleanup deletes links there without
following them.

**The play page.** `DoomPlayPage` serves the page with the game's id in it and keeps the
transport: the frame stream, the WebSocket, the keyboard, Web Audio. `play.js` owns the bar and
the end of the game. Over the WebSocket the gateway sends `ended:quit` when the game ended itself
from its own menu (Quit, or End Game back to the title screen), `ended:error` when the engine
stopped on an error, and `ended` when the gateway stopped it (End Game on the bar, the idle
timeout, an admin, or another game in this browser). The page then shows the family's overlay:
**Game Closed** after a quit, counting down 5 seconds before it closes the tab (with **Stay on
this page**); **Game Error** after an error; or **Game Ended** after a stop, each saying where the
player's saves are. Only a quit counts down. The overlay's buttons take the keyboard. On the SSE fallback the gateway only says the game ended, so the page asks
`/frame`: 410 means the engine quit. The page pings every 2 seconds, and if it hears nothing for
20 seconds while shown, it says **Connection Lost** and offers Reload. So does a WebSocket the
gateway refuses (a 403, as behind a proxy that hides the browser's host): the page doesn't play on
without input. In a match, `stall:1` and
`stall:0` show and hide "Waiting for other players…".

**Licenses.** `/system/doom/licenses` lists the module's license and each component's, and serves
each text from the jar's `licenses/` folder: `LICENSE` and `CREDITS.md`, copied there by Maven,
and the texts kept in `gateway/src/main/resources/licenses/`. Only names on its list are served.

**The engine interface.** The gateway drives each engine through `ISessionRunner` (in `common.jar`),
which `SessionRunner` implements. The main calls:

| Call | Purpose |
|---|---|
| `start(wad, configDir, width, height, episode, map, skill)` | Starts the encoder and game threads; returns once Mocha DOOM has initialized (30 s at most) |
| `startP2P(..., numPlayers, bus, slot)` | The same, as one player of a match, its network through the `TikcmdBus` |
| `waitForNextFrame`, `getCurrentFrameBytes`, `getFrameSeq` | The newest encoded frame, for the stream |
| `updatePressedKeys`, `addMouseInput` | Input: the keys held, mouse movement, buttons and wheel |
| `pollSoundEvents`, `pollMusicState`, `extractSoundAsWav` | Sound effects and music changes since the last poll; a sound's WAV |
| `setSaveDir`, `setStartSave`, `quickSave`, `loadGame`, `setSaveListener` | The game's save folder, a save to start from, the bar's Quick Save, a callback after each save |
| `currentLevel`, `getGameTic`, `isCommercial` | The episode, map, game state and skill; the game tic (a match's stall notice); DOOM II style maps or not |
| `setGameplayOptions`, `setCrosshair`, `setFrameFormat`, `setJpegQuality` | Mouselook and autoaim (fixed at start), the crosshair, PNG or JPEG, the JPEG quality |

---

## Technology Stack

| Component | Technology |
|---|---|
| Game engine | Mocha DOOM: a pure-Java port of id Software's original DOOM source, with some prBoom extensions |
| Rendering | Palette-indexed software renderer, 640x400, frames as PNG (default) or JPEG (`?format=jpeg`) |
| Transport | HTTP servlet: a `multipart/x-mixed-replace` push stream of PNG (or JPEG) frames; WebSocket (SSE and POST fallback) for input and events |
| Multiplayer | P2P tikcmd sync via the TikcmdBus ring buffer |
| Sound effects | DMX sounds from the WAD, as WAV; Web Audio API, 44100 Hz 16-bit |
| Music | MUS to MIDI on the gateway, SoundFont playback in the browser |
| SoundFonts | FluidR3_GM (gleitz fork for melodic, paulrosen fork for percussion) |
| Players | PBKDF2 ids from a name and a password; no passwords stored |
| Java | Compiled to Java 11 bytecode; runs on Ignition's Java 17 (8.3) and Java 25 (2027) |
| Platform | Ignition Gateway Module (Ignition 8.3.0+; tested 8.3.0 to 8.3.11-rc1; experimental 2027.x build) |

---

## Key Design Decisions

**ClassLoader isolation**: each game gets a child-first `SessionClassLoader` that loads
`headless-renderer.jar`. Mocha DOOM is full of statics (palette, WAD cache, game state, the engine
singleton), so this gives each game its own copy, with no collisions between games. The loader is
closed when the game ends.

**Interface bridge**: `ISessionRunner` lives in `common.jar` (the parent class loader).
`SessionRunner` in `headless-renderer.jar` (the child) implements it. All calls across the
boundary go through this interface, and the DTOs are plain Java types, so neither side needs the
other's classes. `gateway.jar` has no imports of engine types at all.

**Session cap**: `SessionManager` caps the number of running engines across single-player games
and deathmatch players combined (default 8, set from 1 to 64 under **Max concurrent games** in
Admin Settings and saved across restarts). A game counts from the moment it's made, not once
its engine is up (that takes seconds), and the check and the slot are taken under one lock, so
requests arriving together can't all start. A match holds a slot for each of its players from its
lobby on. A request over the cap gets HTTP 503 (the Gateway Full page). Each game (or match
player) keeps at most 3 WebSockets, 3 frame streams and 3 sound streams (`GameConnections`), as
each holds a thread for the game's life: a newer one closes the oldest.

**Idle timeout**: every minute `SessionManager` ends single-player games and matches nothing has
asked about for 10 minutes, and drops engines that have stopped. The single-player play page asks
for its level every 2 seconds, so an open page keeps its game. An anonymous game's saves go with it.

**Games belong to a browser, not a URL**: a game's id travels in its play page's URL, which gets
copied, shared and logged. So the id alone isn't enough: the browser's HttpOnly cookie must match
too, and the public lists show only a hash of it. Owner, player and game POSTs and the WebSocket must come from this
gateway's own pages: their `Origin` must be where the browser addressed the gateway, the `Host`
header, or from a trusted proxy its `X-Forwarded-Host` or a port-less `Host`. Lockouts count the
client's address, behind a trusted proxy the one it forwards in `X-Forwarded-For`
(`TrustedProxies`, listed in Admin Settings).

**Full loadout**: the Single Player option rides on the play URL (`loadout=1`, a `GameplayOptions`
flag that matches and save loads drop). `DoomMain` gives it as the session's first new game's
level is set up, and again when that level restarts after a death: IDFA's arsenal (only the
weapons the game has, as Crispy Doom) plus 100 health, set on the player directly, so no cheat
message and Nightmare too. A loaded save, a second new game or the next level is the game's own,
so the kit carries on to the following levels like anything picked up, until a death.

**Inventory between levels, as vanilla**: in single player, finishing a level keeps weapons, ammo,
health and armor (`G_PlayerFinishLevel` takes only keys, powers and the screen effects), since
`G_DoLoadLevel` reborns only a dead player, as id's `g_game.c` and Chocolate Doom do. Dying starts
the level over from a pistol start (`G_PlayerReborn`); a new game starts fresh. Secret levels and
DOOM II's text screens are ordinary level changes, so the inventory goes through them; Ultimate
DOOM's episodes end in their finale, and the next one is a new game. Up to 1.1.0 this port gave
every player a pistol start at every level; matches still do.

**Players without stored passwords**: a signed-in player is found by hashing their name and
password (PBKDF2, 600,000 iterations, with the gateway's own key), so the gateway keeps no
password, and the same pair finds the same saves from any browser. Two players may share a name. A
forgotten password is a new player. Anonymous is the default, and an anonymous game cleans up after
itself.

**Multiplayer (P2P tikcmd sync)**: each player gets their own independent DOOM engine
(`DoomSession`) running on its own thread. Engines share a `TikcmdBus` ring buffer (`common.jar`,
parent class loader) and exchange 11-byte serialized tikcmds each game tic via `P2PNetDriver`: the
vanilla 8 bytes plus `lookfly` and the mouselook pitch change `lookdelta`, so every engine applies
the same vertical aim. The vanilla 8-byte format is unchanged for demos. DOOM's deterministic
simulation keeps all engines in lockstep. Each browser naturally gets the correct POV, HUD, sound,
and music. Engines start in parallel background threads once all player slots are filled;
browsers poll `/match/status` during the lobby.

**Players leaving a match**: `MatchSession` watches each player: a player has left when their
engine stops (Leave, Quit, error) or their browser has had no WebSocket and no status poll for 15
seconds (long enough for a page reload). It then calls `TikcmdBus.playerDisconnected()`, which
records that player's last published tic. Remaining engines still receive the player's real
commands up to that tic, then a `PLAYER_LEFT` marker; the game loop drops the player there
(vanilla's NCMD_EXIT behavior: "Player N left the game", body left in place, node no longer waited
for). Every engine sees the marker at the same tic, so they stay in lockstep. When the game stops
advancing for 2 seconds (waiting on a slow player), the WebSocket sends `stall:1` and the page
shows "Waiting for other players…" until `stall:0`. A closed bus returns no command rather than a
blank one, so shutting a match down doesn't log consistency failures. A match can't be joined or
rejoined once it has started, as in vanilla and the source ports.

**Push streaming**: frames are served via `GET /system/doom/frame/stream?session=ID` as a
`multipart/x-mixed-replace` stream. The server holds the response open and pushes each encoded
frame (PNG by default, or JPEG) as it's rendered, decoupling the frame rate from the browser's
round trip. No memory tags, no polling. The game thread only copies each frame and hands it to the
encoder thread, so encoding never holds up the game (or a match's lockstep); the game thread wakes
the encoder as it hands a frame over. Each frame goes out with the next part's delimiter and
headers right behind it, so the parts carry no Content-Length: Chrome shows a part only once the
next part's headers arrive, and sending them with the next frame held every frame back a tic
(about 28 ms). With JPEG frames the
quality adapts to a stream falling behind: from 0.85 down to 0.55 in steps of 0.10, at most once
every 5 seconds, and back up as it catches up; the bar shows the quality while it's below 85%.

**WebSocket transport**: input and audio events (sound and music) go over a single bidirectional
WebSocket (`/system/doom-ws`), with no SSE or POST round trips. From the page: the keys held
(comma-separated key codes), `m:dx,dy,buttons,wheel`, `opt:xhair=1` and `ping:`. From the gateway:
`pong:`, `sound:`, `music:`, `quality:`, `stall:` and `ended` or `ended:quit`. The browser falls
back to SSE and POST if the WebSocket handshake fails, and reconnects if an open socket drops.

**Keys**: the page sends the keys held after every press and release. `SessionRunner` turns each
message into presses and releases on a queue and posts them all as the next tic starts, in the
order they came, as the engine's own event queue would: a key tapped between two tics still
counts, and a cheat code typed fast reaches the cheat checker in the order typed. W and S move as
the up and down arrows but their events still carry the letters, as Chocolate Doom's events
carry the bound key and the typed character apart, so cheats with an S in them work.

**Mouse and mouselook**: `static/mouse.js` captures the mouse with the Pointer Lock API and sends
`m:dx,dy,buttons,wheel` messages (parsed by `InputMessages`, the same over WebSocket and POST).
`SessionRunner` adds movement up and posts it, with the keys, as each tic starts, just before the
tic's command is built (where vanilla's `I_StartTic` reads the devices; a hook in
`DoomMain.NetUpdate`). Posted after the frame was drawn instead, input waited a tic longer. With
mouselook on,
`BuildTiccmd` turns vertical movement into `ticcmd_t.lookdelta` (Crispy Doom style, 8 mouse units
per look unit) and `player_t` clamps `lookdir` to -110..90; the renderer's existing y-shearing
does the rest. Mouselook and autoaim are `GameplayOptions` fixed at launch (match rules in a
deathmatch, since autoaim changes the simulation); the crosshair is display-only and can change at
any time. The wheel uses Chocolate Doom's next/previous weapon logic, which needs no network
change.

**Self-hosted audio**: all assets are served from the Ignition gateway. `soundfont-player.min.js`
is bundled in `gateway.jar`; the instrument JS files are on the gateway's file system under
`user-lib/doom/soundfonts/`. No external network dependencies, so it works air-gapped. Each WAD's
sound effects are extracted once into a cache, warmed in the background as a game starts.

**VerifyError fix**: Java 17's bytecode verifier rejects nested ternaries with generic array
casts. `SoftwareGraphicsSystem.colormap()` uses explicit if-else chains to avoid this.

**The palette in use**: each frame goes out with the one of PLAYPAL's 14 palettes the status bar
picked for it (`BufferedRenderer`), so the red damage flash, the gold pickup flash and the
radiation suit's green show as in Doom.

---

## The demo build

The demo module ([Deployment](deployment.md#the-live-data-demo)) is the release with five classes
and a script added by a Maven profile (`src/demo/`). The release code knows only an `Extension`
interface and looks for one class by name at start; in a release jar there is none (the packaging
scripts check), so the hooks below do nothing there.

| Hook in the release code | What the demo does with it |
|---|---|
| `GatewayHook` start and stop | `DemoExtension` starts after the `SessionManager`: the guard, the tag provider, the timers |
| `DoomInputServlet` | Routes under `/system/doom/demo/`, and a script tag on the single-player play page |
| `DoomSession.engine()` | The featured game's engine, for its state and the commands |
| `ISessionRunner` (in every build) | `playerState()`: the console player's state, a snapshot the game thread takes about 9 times a second while someone asks (health, armor, weapon and ammo, the level's tally and title, time and par, position, angle and speed, the live monsters within 1024 units, and counts of attacks with their weapon's damage, damage dealt and taken, deaths). `spawnMonsters`, `showMessage`, `setPaused`, `restartLevel`, run as the next tic starts, and `setAlarmPulse`, which mixes a slow pulse into the status bar's damage palette |

| Class | What it does |
|---|---|
| `DemoExtension` | Demo mode and its guard, the `[GameDoom]` provider, the alarms saved on the tags at start (`saveTagConfigsAsync`, as the Designer's tag editor saves), the plant's alarm state (the alarm manager's status query) and the palette pulse in the featured game while a High one is active, which game is featured, the routes |
| `DemoPlant` | `DemoPlant/`: follows the featured player 4 times a second, each device named for what it follows (movement runs the Stride Pump and the Cardio Fans and is the Footwork Flow, the ammo in hand is the Ammo Vat, health the Blood Bank, each attack's damage heats the Lead Smelter through `DemoLoop`, the damage taken heats the Windup Furnace with a 30 s time constant; a death trips the line, Man Down, a level's start runs the start-up, its exit or a pause idles it), the line's own log, the KPIs as game rates, the manual trip (a 20 s ramp to 78.6, 2 minutes held, 30 s back), histories as datasets |
| `DemoLoop` | TIC-101, with the player as the final control element. The process: each attack's heat (1.2 %·s a point of its weapon's damage, so 100 % OUT is 500 pistol rounds a minute) arrives 0.5 s late at a heater (a first-order lag of 2 s) feeding the zone (8 s), and PV is 60 + 0.6 × the zone's heat in %. The actuator saturates while the weapon can't fire (being changed, or too little ammo for a shot: the engine's snapshot says which), as Doom has no reload. The PI is SIMC on the half rule's fit (K 0.6 °C/%, τ 9 s, θ 1.6 s with the plant's tick): Kc 4.6 %/°C, Ti 9 s. It runs on a twin of the furnace that fires the player's weapon at most at its own rate, held while the player can't fire; its integral gives the PID's suggestion on the player's error. IAE and time in tolerance over a rolling 2 minutes, an automatic SP step every 45 s after 2 minutes without a write, and AUTO (the twin is the loop) with nobody playing. `spike/demo/loop-tune.py` sized it |
| `DemoLink` | `DemoLink/`: a write handler per command tag (`ManagedTagProvider.registerWriteHandler`), demo mode checked, one command per 2 s, the message cut to the HUD font's characters; the commands go to the featured game's engine |
| `DemoFeatured` | `Featured/`: asks the featured game's engine for its state 5 times a second, writes what changed, and works out for the plant the deaths and returns, a level begun or left, shots, hurts, and rates over the last minutes |
| `demo/play.js` | The play page's plant mirror (TIC-101's SP/PV bar, OUT and the PID's figure, WINDUP, the scores, the Windup Furnace's Zone 3, the line's state with the Man Down alarm) and the alarm banner, from `demo/state` once a second; the "this game is featured" claim; and with `kiosk=1` (the dashboard's frame) no bar, and a new game offered in place when one ends |

**The Perspective project** (`demo/project/DoomShowcase`, written by `demo/make-project.py`) is stock
Perspective: flex and coordinate containers, an Inline Frame with the kiosk play page, labels,
simple gauges, sparklines, a time series chart, P&ID symbols, cylindrical tanks, drawings (the
compass, the radar and the fans), alarm status tables, buttons and a text field. Every tag binding
is indirect through the session property `gameProvider`. The game in the frame gets its id from the
session (`doomSession`, made by the page's startup script), so it is that session's game.

---

## Repository Structure

```
ignition-doom/
├── README.md                        Overview, features, roadmap, quick start, compatibility
├── CREDITS.md                       Third-party licenses and attribution
├── LICENSE                          GNU General Public License v3
├── .gitattributes                   Forces LF for .sh and CRLF for .bat scripts on every platform
├── docs/                            building.md, deployment.md, architecture.md (this file)
├── demo/                            The demo build's Perspective project (project/DoomShowcase) and make-project.py, which writes it
├── scripts/                         Setup, deploy and test scripts (.ps1 + .sh; run from any directory)
│   ├── get-assets                   DOOM1.WAD and the FluidR3_GM soundfonts
│   ├── import-game-data             The IWADs from a DOOM install, in the module's folder layout
│   ├── setup-ignition-container     Throwaway Docker gateway with the module and your assets
│   ├── deploy-module, deploy-assets A new build, or the assets again, into that gateway
│   ├── set-unsigned-modules         Turn "allow unsigned modules" on or off in a test gateway
│   ├── test-ignition-versions       Deploy and smoke-test the module on several Ignition versions
│   ├── package-release              A release's downloads into release/, and a draft GitHub release
│   └── lib/                         Shared script code (gateway.sh, Gateway.ps1, unsigned-modules.sh, check-jar-demo.py)
├── headless-renderer/               Mocha DOOM + headless rendering pipeline (JAR)
│   └── src/
│       ├── main/java/
│       │   ├── com/doom/headless/   SessionRunner, FrameEncoder, DoomSoundExtractor
│       │   ├── doom/                P2PNetDriver (package-private field access)
│       │   ├── s/                   HeadlessMusicDriver, HeadlessSoundDriver
│       │   ├── v/renderers/         BufferedRenderer, HeadlessIndexedRenderer
│       │   └── mochadoom/           Engine entry point (headless + singleton)
│       └── test/java/               Frame encoding, controls, mouselook, P2P and match-leave tests
├── ignition-module/                 Ignition Gateway Module; its pom.xml is the build reactor (also builds ../headless-renderer)
│   ├── common/                      ISessionRunner, TikcmdBus, GameplayOptions, DTOs (parent classloader)
│   ├── gateway/
│   │   ├── src/demo/                The demo build only (mvn -Pdemo): DemoExtension, DemoPlant, DemoLink,
│   │   │                            DemoFeatured, and the play page's demo/play.js
│   │   └── src/main/
│   │       ├── java/com/doom/gateway/
│   │       │   ├── GatewayHook.java          Module startup: SessionManager, servlets, the build's Extension
│   │       │   ├── DoomInputServlet.java     The /system/doom routes: pages, frames, sounds, music, matches, owner
│   │       │   ├── DoomWebSocketServlet.java The /system/doom-ws WebSocket
│   │       │   ├── PlayerRoutes.java         player/* and game/* routes
│   │       │   ├── LicensesPage.java         /system/doom/licenses
│   │       │   ├── DoomLandingPage.java      The start page
│   │       │   ├── DoomPlayPage.java         The play pages (single player and match)
│   │       │   ├── DoomControlsPage.java     Controls Help
│   │       │   ├── SessionManager.java       Games and matches: cap, idle timeout, sound cache, health JSON
│   │       │   ├── DoomSession.java          One engine, its save folder and owner
│   │       │   ├── MatchSession.java         A deathmatch
│   │       │   ├── SessionClassLoader.java   Child-first loader over headless-renderer.jar
│   │       │   ├── Players.java              Signed-in players and their saves
│   │       │   ├── AccessControl.java        Master and play passwords, setup code, persisted settings
│   │       │   ├── BrowserId.java            The browser cookie games belong to
│   │       │   ├── InputMessages.java        Input message parsing (WebSocket and POST)
│   │       │   └── WadInspector.java         A PWAD's IWAD and first map
│   │       └── resources/
│   │           ├── static/                   player.js, owner.js, maps.js, play.js, play.css, mouse.js,
│   │           │                             soundfont-player.min.js, doom-logo.png
│   │           └── licenses/                 The components' license texts (LICENSE, CREDITS.md added by Maven)
│   ├── module.xml                   Module descriptor
│   ├── package-doom-modl.ps1        Windows: packages JARs into .modl files, release and demo (PowerShell)
│   ├── package-doom-modl.sh         Linux/Mac/Git Bash: the same (bash)
│   ├── signing/                     Optional module signing (new-signing-cert / sign-modl, .ps1 + .sh)
│   ├── build/                       Deployable .modl artifacts (gitignored)
│   └── install-sdk.bat              Extract the Ignition SDK JARs from a gateway container into Maven (Windows) (see docs/building.md)
└── assets/                          Local game assets (most gitignored)
    ├── iwads/                       IWAD files: DOOM1.WAD committed; DOOM.WAD, DOOM2.WAD, etc. gitignored
    ├── pwads/                       Optional PWAD/mod files (gitignored)
    ├── branding/                    Optional start page logos (gitignored)
    └── soundfonts/                  FluidR3_GM JS files (gitignored, fetched by get-assets)
```
