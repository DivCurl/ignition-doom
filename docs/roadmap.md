# Roadmap

[← Back to the README](../README.md)

How DOOM ended up running inside an industrial automation server, one milestone at a time, and
what might come next. The README has the short version.

Statuses: **Done**, **In progress**, **Next**, **Planned**, **Idea**, **On hold**.

- [Milestones](#milestones)
- [M0 — Engine on the gateway](#m0--engine-on-the-gateway)
- [M1 — Sound and music](#m1--sound-and-music)
- [M2 — Many games at once](#m2--many-games-at-once)
- [M3 — Deathmatch](#m3--deathmatch)
- [M4 — Release 0.9](#m4--release-09)
- [M5 — Release 1.0 and 1.1](#m5--release-10-and-11)
- [M6 — Players, saves and the new pages (1.2.0)](#m6--players-saves-and-the-new-pages-120)
- [Demo build](#demo-build)
- [Later](#later)
- [Decisions](#decisions)

---

## Milestones

| Milestone | Goal | Status |
|---|---|---|
| [M0 — Engine on the gateway](#m0--engine-on-the-gateway) | Mocha DOOM running in the gateway's JVM, its frames in a browser, keys going back | Done |
| [M1 — Sound and music](#m1--sound-and-music) | The sound effects and the MIDI music, in the browser | Done |
| [M2 — Many games at once](#m2--many-games-at-once) | One engine per game, a start page, an admin who can end things | Done |
| [M3 — Deathmatch](#m3--deathmatch) | 2-4 players in a match, each with their own view | Done |
| [M4 — Release 0.9](#m4--release-09) | The first public release | Done (2026-02-28) |
| [M5 — Release 1.0 and 1.1](#m5--release-10-and-11) | Passwords, version tests, docs; deathmatch that survives a player leaving | Done (2026-11-27) |
| [M6 — Players, saves and the new pages (1.2.0)](#m6--players-saves-and-the-new-pages-120) | Locked-down games, players and saves, new start and play pages, licenses, scripts | Done (2026-12-02) |
| [Demo build](#demo-build) | A separate module for showing Ignition and the game in one window: a plant run by the player, a Perspective dashboard, buttons that reach the game | Done (2026-12-02), on the `scada-showcase` branch |

---

## M0 — Engine on the gateway

Mocha DOOM, a Java port of id's original source, runs inside the gateway with its window taken
away: each frame lands in memory, gets encoded, and goes to the browser. Keys and the mouse come
back the other way.

| Deliverable | Status | Notes |
|---|---|---|
| Pipeline proof of concept | Done | A servlet in the gateway serving frames to a browser page |
| Mocha DOOM headless | Done | The engine draws into a buffer instead of a window ([Architecture](architecture.md)) |
| Keyboard and mouse | Done | Keys, mouselook (Heretic / Crispy Doom style freelook) and the mouse wheel for weapons |
| Frames | Done | A push stream of PNG frames (JPEG with `format=jpeg`) at 35 frames per second, at higher resolution and quality than the first try |

## M1 — Sound and music

| Deliverable | Status | Notes |
|---|---|---|
| Sound effects | Done | The game's own sounds, played by the browser with their volume and stereo position |
| Music | Done | The MUS tracks as MIDI, played with the FluidR3_GM soundfont, served by the gateway itself |

## M2 — Many games at once

| Deliverable | Status | Notes |
|---|---|---|
| One engine per game | Done | Each game in a class loader of its own, so Mocha's statics don't collide |
| Start page | Done | Pick a WAD, a mod and a level; see what's running |
| Admin | Done | End games, cap how many run at once |
| PWADs and mods | Done | Vanilla-format mods, with the IWAD they need detected ([WADs and mods](../README.md#wads-and-mods)) |

## M3 — Deathmatch

| Deliverable | Status | Notes |
|---|---|---|
| A match between browsers | Done | 2-4 players. A link to share, and the match starts when everyone's in |
| One engine per player, in lockstep | Done | Like the original game's peer-to-peer netcode, with the network swapped for memory. Each player sees their own view, HUD and sounds |
| Spawns | Done | No more spawning inside walls or on top of each other, a surprisingly deep rabbit hole |

## M4 — Release 0.9

| Deliverable | Status | Notes |
|---|---|---|
| First public release | Done | 0.9.0 on GitHub, with 0.9.2 and 0.9.8 fixes after |

## M5 — Release 1.0 and 1.1

| Deliverable | Status | Notes |
|---|---|---|
| Access control | Done | A master password for the admin, an optional play password for players ([Access Control](deployment.md#access-control)) |
| Version tests | Done | The module installed and played on each Ignition version in Docker ([Testing Ignition versions](building.md#testing-ignition-versions)) |
| Ignition 2027 | Done | An experimental build, tested on 2027.2.0-beta2 |
| A player leaving a match | Done | 1.1.0: the others play on, as in vanilla, instead of freezing |

## M6 — Players, saves and the new pages (1.2.0)

Bringing Doom in line with the other Ignition game ports: the same pages, players and tools,
without rebuilding the engine.

| Deliverable | Status | Notes |
|---|---|---|
| Games locked to their browser | Done | Only the browser that started a game can watch or play it; no game IDs on public pages |
| Saves out of the install folder | Done | Each game saves in a folder of its own, with a picture of each save |
| Players | Done | Anonymous (the saves end with the game) or signed in with a name and password, saves kept on the gateway ([Play](deployment.md#play)) |
| Saves card, Continue, Quick Save | Done | Load any save from the start page; [Quick Save] on the game's bar |
| Start page | Done | The Player bar, the cards and the Games list in the family's layout |
| Play page | Done | A bar with the level's name, Sound, Quick Save, End Game and Back; the game in a tab of its own; overlays that say what happened when it ends |
| Less input lag | Done | Input goes into the tic that starts next, and each frame shows the moment it arrives: a mouse turn reaches the page in about 28 ms instead of 87 |
| Licenses | Done | `/system/doom/licenses`, the license texts in the module, CREDITS for the logo |
| Full loadout option | Done | "Start with Full Health, Armor and Weapons" on the Single Player card, off by default: Doom's IDFA plus 100 health as the chosen level begins, and again after dying there |
| Inventory between levels | Done | Single player keeps its weapons, ammo, health and armor from one level to the next, as vanilla Doom; up to 1.1.0 every level was a pistol start |
| Behind a reverse proxy | Done | **Trusted proxies** in Admin Settings, so lockouts count each player's address; tested behind nginx ([Reverse proxies](deployment.md#reverse-proxies)) |
| Scripts | Done | PowerShell versions of everything, a test gateway that sets itself up, `import-game-data`, `package-release` |
| Docs | Done | This roadmap, [install.md](install.md), the Mermaid diagrams in [architecture.md](architecture.md) |
| Release 1.2.0 | Done | Signed and out as `v1.2.0.2026120200-stable` |

---

## Demo build

| Deliverable | Status | Notes |
|---|---|---|
| `-Demo` packaging and the release check | Done | `mvn -Pdemo`, then `package-doom-modl -Demo`; the packaging fails if a release jar holds any demo code ([Building](building.md#the-demo-build)) |
| One window | Done | The game in a Perspective Inline Frame (the play page without its bar), played with the keyboard and mouse, the dashboard beside it |
| A plant with real alarms | Done | `[GameDoom]DemoPlant/`: Frag Line A, with a Lead Smelter, a Windup Furnace, a Blood Bank, an Ammo Vat and fans; a manual trip that raises a High alarm you acknowledge |
| The game drives the plant | Done | Moving runs the Stride Pump and spins the Cardio Fans, the ammo in hand is the Ammo Vat, health the Blood Bank, each shot heats the Lead Smelter by its damage, the damage you take heats the Windup Furnace (Integral Windup); dying trips the line (Man Down), a level's start is the start-up and its exit idles it. Monsters killed are Units Produced |
| Doom's own red as the alarm | Done | Doom's damage palette pulses slowly in the frame while a High plant alarm is active. That needed the frames to carry the palette in use, which brings the damage and pickup flashes back to every game: they'd been missing all along |
| Perspective to the game | Done | `DemoLink/` commands: the trip, spawn imps, a message on the HUD, pause, restart the level. One every 2 seconds |
| Featured Player panel | Done | Health, armor, weapon and ammo, kills, items and secrets, the level and its time against par, a compass, and a radar of the monsters nearby. Read from the engine 5 times a second |
| The Perspective project | Done | Written by a script as files, installed by `setup-ignition-container --demo` |
| A loop the player closes | Done | TIC-101 on the Lead Smelter: your fire holds the temperature in a band, a PID on a copy of the furnace keeps score. Changing weapons is the windup, as Doom has no reload |
| Consoles | Idea | Play from Perspective buttons (tags as the controls) on a screen with no keyboard ([Later](#later), Perspective controls) |
| The demo on an ordinary laptop | Planned | The whole script under the test bed's average profile, before the first real demo |

---

## Later

| Idea | Status | Notes |
|---|---|---|
| Community WAD checks | In progress | Several vanilla-compatible PWADs verified so far |
| Ignition 2027, properly | In progress | Runs on 2027.2.0-beta2; building against the 2027 SDK is still to do |
| In-game "Aim and Mouse" menu | Planned | So mouselook and the crosshair can change mid-game; they're set on the start page for now |
| Music closer to the original | Planned | A soundfont nearer to what the score was written for |
| Deathmatch latency | Planned | Netcode for players far from the gateway, and the last spawn edge cases |
| Perspective controls | Idea | Play from Perspective push buttons (tags as the controls) on a display with no keyboard, the game in an Inline Frame beside them, and the player's health and ammo as tags. Touch controls on the play page first |
| Frame rate cap | Idea | A lower stream rate as an option, to save the gateway's CPU and the network |
| Purge player files | Idea | Admin Settings lists the players' folders and saves, and deletes chosen or old ones |
| Metrics page | Idea | Players, games and frame rates over time, on a page of the gateway's |
| Drop-in deathmatch | Idea | Join a match under way. Vanilla can't, and a new engine would have to replay the match so far |
| README screenshots | Idea | Stills of the start page and a few fights |
| Ignition 8.1 | On hold | Needs `javax` servlets and a Jetty 9.4 WebSocket rewrite |

---

## Decisions

| Date | Decision |
|---|---|
| 2026-11-27 | A player leaving a deathmatch drops out as in vanilla; the others play on |
| 2026-12-01 | Doom joins the family's layout, pages and tools, without drastic engine changes |
| 2026-12-01 | Players anonymous or signed in, with a Saves card and Quick Save, as in the other ports |
| 2026-12-01 | The shareware DOOM1.WAD stays in the repository: id's shareware terms allow it |
| 2026-12-01 | The match card stays "Deathmatch" |
| 2026-12-01 | The page's cheat console and the keyboard capture page go |
| 2026-12-01 | Saves keep their pictures |
| 2026-12-02 | The start page and bars use the original DOOM logo at its own aspect ratio |
| 2026-12-02 | A full loadout option for single player, off by default, given again after dying on that level (provisional) |
| 2026-12-02 | Single player carries its inventory between levels, as vanilla Doom; only a death or a new game resets it |
| 2026-12-02 | A demo build, on its own branch: Doom's one-window showcase (the game in an Inline Frame beside the dashboard, played with the keyboard), the plant in the module's own provider and driven by the player, real alarms with Doom's own red palette as the pulse, no disclaimers, cheeky device names; consoles (tag-driven play) later |
