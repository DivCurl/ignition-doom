# Deploying and Running Ignition DOOM

[← Back to the README](../README.md)

How to install the module on a gateway, where its files go, how access works, and how much the
gateway needs. Installing a release download? [install.md](install.md) is the short version. To
build the module yourself, see [Building](building.md).

- [Requirements](#requirements)
- [Install on a gateway](#install-on-a-gateway)
- [Play](#play)
- [Deployment File Locations](#deployment-file-locations)
- [Key URLs](#key-urls)
- [Access Control](#access-control)
- [Reverse proxies](#reverse-proxies)
- [Resource Requirements](#resource-requirements)
- [Testing in Docker](#testing-in-docker)

---

## Requirements

- Ignition gateway 8.3.0 or newer (the tested versions are under
  [Compatibility](../README.md#compatibility)); 2027.x with the experimental `-ign2027` build
- A signed `.modl` (**recommended**, see [Signing the module](building.md#signing-the-module-recommended)),
  or, for development, a gateway set to allow unsigned modules (the
  `-Dignition.allowunsignedmodules=true` JVM option)
- The IWADs you want to play: the shareware `DOOM1.WAD` comes with this repository and the setup
  zip; the commercial ones are your own
- Enough CPU for the games you expect to run; see [Resource Requirements](#resource-requirements)

---

## Install on a gateway

1. Use the `-signed.modl` build (**recommended**). For development only, you can instead allow
   unsigned modules: in `<ignition-install>/data/ignition.conf`, add
   `wrapper.java.additional.N=-Dignition.allowunsignedmodules=true`, where `N` is the next unused
   number after the existing `wrapper.java.additional` entries, then restart the gateway.
2. Fetch the free assets (the shareware WAD and the soundfonts) and copy your own IWADs, straight
   into the gateway's `user-lib/doom/`:

   ```powershell
   powershell -ExecutionPolicy Bypass -File scripts\get-assets.ps1 "C:\Program Files\Inductive Automation\Ignition\user-lib\doom"
   powershell -ExecutionPolicy Bypass -File scripts\import-game-data.ps1 "C:\Games\Doom" "C:\Program Files\Inductive Automation\Ignition\user-lib\doom"
   ```
   ```bash
   scripts/get-assets.sh /usr/local/bin/ignition/user-lib/doom
   scripts/import-game-data.sh ~/doom /usr/local/bin/ignition/user-lib/doom
   ```

   Without the destination, both fill `assets/` instead, laid out the same way, for you to copy
   over. `import-game-data` finds `DOOM.WAD`, `DOOM2.WAD`, `TNT.WAD`, `PLUTONIA.WAD` and
   `DOOM1.WAD` anywhere under the folder you give it (Steam's and GOG's installs work as they are).
   PWADs go in `user-lib/doom/pwads/` by hand.

   On Linux, the folder must belong to the user the gateway runs as, since the module creates its
   `players/` and `games/` folders there. Scripts run as root leave it owned by root, so hand it
   over (the first column of `ps` names the gateway's user; Windows needs nothing):

   ```bash
   ps -eo user,args | grep '[i]gnition'
   sudo chown -R <gateway user> /usr/local/bin/ignition/user-lib/doom
   ```
3. Install the module: **Gateway Config → Modules → Install or Upgrade Module**, select the `.modl`.

Upgrading is the same: install the newer `.modl`. Settings, signed-in players' saves and the WADs
are kept. Running games end with the restart, and an anonymous player's saves go with them.

---

## Play

Open the start page at `/system/doom` on your gateway, for example
`http://localhost:8088/system/doom`. On the first visit it asks you to set a master password
([Access Control](#access-control)).

- **Players.** The Player bar says who's playing. Anonymous is the default: the game's saves end
  with it (End Game, a new game, the idle timeout, a gateway restart). **Sign In** with a name and
  a password keeps your saves on the gateway, for any browser. A name and password the gateway
  hasn't seen asks before making a new player, and can keep the anonymous game's saves. There's no
  password reset: a forgotten password is a new player. The bar also holds this browser's mouse
  settings (sensitivity, Y-axis, crosshair).
- **Saves.** A signed-in player's saves show on the **Saves** card, newest first, with a picture,
  the level and when it was saved. **Load** starts a game from one, and Single Player's
  **Continue My Game** loads the newest. DOOM's own six save slots work as always (F2, F3), one set
  per game and mod.
- **The game** opens in a tab of its own, so the start page stays open. A new game replaces the one
  running in that tab. The bar on top shows the game, level and skill, and has
  **[Controls Help]**, **[Sound]**, **[Fullscreen]**, **[Quick Save]** (saves to your quick-save
  slot without asking), **[End Game]** and **[Back]** (back to the start page). When the game
  ends, the page says why and how to go on. After a quit from the game's menu it closes its tab
  after 5 seconds, unless you choose to stay.
- **Start with Full Health, Armor and Weapons**, on the Single Player card (off by default, kept
  in this browser): the chosen level begins with every weapon the game has, full ammo, 200 blue
  armor (as Doom's IDFA cheat) and 100 health, and again if you die there. No keys. Loading a save
  gives nothing extra. Past that level the game is the usual one: the kit carries on to the next
  levels, as anything picked up does, until you die.
- **Deathmatch.** Create a match from the Deathmatch card; it opens with a link to share. The others
  join with the link or with **Join** in the Matches list, and the match starts when everyone's in.

---

## Deployment File Locations

All paths are relative to the gateway's install folder, `<ignition-install>`. The module asks the
gateway for its `user-lib` folder, so the same layout works wherever Ignition is installed:

- **Docker** (`setup-ignition-container`) and Linux: `/usr/local/bin/ignition/`
- **Windows**: typically `C:\Program Files\Inductive Automation\Ignition\`

| Path under `<ignition-install>` | Contents |
|---|---|
| `user-lib/doom/iwads/` | Game IWADs: DOOM1, DOOM, DOOM2, TNT, PLUTONIA (`.WAD`) |
| `user-lib/doom/pwads/` | Optional PWADs and mods (`.wad`, `.pk3`, `.pk7`) |
| `user-lib/doom/soundfonts/` | FluidR3_GM instrument JS files (music) |
| `user-lib/doom/branding/` | Optional logo images shown on the start page (up to 3) |
| `user-lib/doom/doom-settings.properties` | Module settings: master password hash, play password, max games, how long saves are kept, the trusted proxies, the key players' ids are made with. Created by the module |
| `user-lib/doom/players/` | A folder per signed-in player: `player.properties` (the name, when they joined and last played) and a folder of saves per game (`DOOM2/`, `DOOM2+mymod/`), DOOM's six slots (`doomsav0.dsg` to `doomsav5.dsg`) with a small picture of each. Created by the module |
| `user-lib/doom/games/` | Each anonymous game's own folder of saves. Deleted when the game ends, and cleared at every start |
| `data/ignition.conf` | `-Dignition.allowunsignedmodules=true` JVM option, only for unsigned development builds |

The module writes its own folders inside `user-lib/doom/`, so the gateway's user (`ignition` in
Docker) must be able to write there; `scripts/deploy-assets` sees to that in Docker. If it can't,
games still play, with their saves in a temporary folder and a warning in the gateway log.

---

## Key URLs

All paths are relative to your Ignition gateway root (e.g. `http://localhost:8088`).

| Path | Description |
|---|---|
| `/system/doom` | The start page: start games, sign in, saves, running games and matches |
| `/system/doom/play?wad=DOOM2` | Start a single-player game (in the browser's game tab) |
| `/system/doom/play?wad=DOOM2&pwad=mymod.wad&skill=3&warp=7` | With a PWAD, skill (0-4) and level (`warp=7` for MAP07, `warp=1,3` for E1M3) |
| `/system/doom/play?wad=DOOM2&mlook=0&autoaim=0` | With mouselook and autoaim set (`1` = on, the default) |
| `/system/doom/play?wad=DOOM2&warp=7&loadout=1` | Start with full health, armor and weapons (single player only; off by default) |
| `/system/doom/play?wad=DOOM2&format=jpeg` | Stream JPEG frames instead of PNG, for less bandwidth (`match/create` takes it too) |
| `/system/doom/match/create?wad=DOOM2&players=2` | Create a 2-player deathmatch (`mlook` and `autoaim` work here too, as match rules) |
| `/system/doom/controls` | Controls reference (keyboard and mouse); no password needed |
| `/system/doom/licenses` | The licenses of the module and what it includes |
| `/system/doom/health` | JSON: the gateway's load, the WADs, running games (a short reference, whether the player signed in, the level) and matches. No player names |
| `/system/doom/?settings=1` | The start page with the Admin Settings panel open (the old `/system/doom/admin` URL redirects here) |

When a play password is required, the `/play` and `/match/create` links only work after the
password has been entered on the start page.

---

## Access Control

**First visit.** The start page asks you to set a **master password**. To prove you own the
gateway, you also need the **setup code** from the gateway log:

```
DOOM setup code: XXXX-XXXX-XXXX  (enter it at /system/doom to set the master password)
```

In Docker, run `docker logs <container> | grep "setup code"`. A new code is printed every time the
module starts and after each use. You can choose **Not now** and set the password later from
**[Admin Settings]**. If you forget the master password, use **Forgot it?** on the login prompt to
reset it with the current setup code.

**Admin Settings** (the **[Admin Settings]** link on the start page, master password required):

- **Play password.** Off by default, so anyone who can reach the start page can play. Turn it on to
  make players enter a shared password before starting a single-player game or creating a match.
  Type your own, or click **Generate** for a strong one (16 characters such as
  `K7QM-2XRA-9DPF-HW4T`). Players can type it in any case, with or without dashes. Changing the
  password, or turning it on, asks players for the new one; games already running keep going. The
  owner never has to enter it.
- **Joining a match never needs the play password**, only the match ID. Players join with the
  link the match creator shares, or with the **Join** button in the start page's Matches list.
  Anyone who can open the start page can therefore join any match that still has free slots.
- **Max concurrent games** (default 8), which is saved across restarts.
- **Saves kept**: how long a signed-in player's saves stay after their last game (1 to 90 days, or
  Forever; default 7). Their folder and sign-in stay. Checked every hour.
- **Trusted proxies**: the reverse proxies in front of the gateway, by address or range
  (`10.20.0.5, 10.30.0.0/16`; none by default). List only the proxies, never a range players are
  in; `0.0.0.0/0` and `::/0` are refused. See [Reverse proxies](#reverse-proxies).
- **Change master password.** Other logged-in browsers are logged out.
- When you're logged in, **End** buttons appear next to running games and matches.

**Games and players.**

- **A game belongs to the browser that started it.** Its id is in the play page's address, but
  only that browser (it keeps a cookie for the gateway) can watch or play it, and the start page's
  Games list shows a short reference instead of the id. A match player is tied to their browser
  the same way. The game pages accept requests from this gateway's own pages only.
- **One game per browser**: starting another ends the first. So a link from another site can't
  start a game or create a match, and a match link opened from another site (webmail, a chat in
  the browser) asks once before joining.
- **Signed-in players** are a name and a password, kept as nothing but a folder: its name comes from
  a slow salted hash of both (PBKDF2, with a key kept in the settings file), and the password
  itself isn't stored. Two players can share a name if their passwords differ.

**How it's stored.** Settings are saved in `user-lib/doom/doom-settings.properties`. The master
password is stored as a salted PBKDF2 hash, and the file is readable only by the gateway's user.
After 5 wrong passwords or setup codes, further attempts from that address (behind a trusted
proxy, the player's own) are refused for 5 minutes. Sign-ins are counted on their own: 5 that find no one, at most 20 in all, and 5 new
players per address in 5 minutes. An IPv6 client counts by its /64, since it can use any address
in it. Owner logins don't survive a gateway restart, so you log in
again after one.

---

## Reverse proxies

Behind a reverse proxy (nginx, IIS, a load balancer), every request reaches the gateway from the
proxy's address. List the proxy under **Trusted proxies** in Admin Settings, or the module can't
tell players apart:

| What | Without the proxy listed | With it listed |
|---|---|---|
| Lockouts (play password, admin login, setup code, sign-in, new players) | Five wrong guesses from anyone lock everyone out for 5 minutes | Counted per player's address |
| Admin Settings' "This browser" line | The proxy's address | The player's address, "via proxy" |

The proxy must send the client's address in `X-Forwarded-For`, appending to any it got (nginx:
`proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;`). The module joins every
`X-Forwarded-For` line and reads the list from the right, so a client's own forged entry is never
believed, and it ignores the header from anyone not listed.

| The proxy should | Why |
|---|---|
| Pass the WebSocket (`/system/doom-ws`) with its `Upgrade` and `Connection` headers | Each play page holds one for input and sound. The page pings every 2 s |
| Not buffer `/system/doom/frame/stream` (nginx: `proxy_buffering off`) | It's the game's picture, a never-ending stream of frames. A buffering proxy holds them back |
| Pass the host and port the browser asked for (below) | The page's POSTs and its WebSocket must come from the gateway's own pages: their `Origin` has to match, or they get 403 and the page says **Connection Lost** |
| Send `X-Forwarded-Proto: https` when it ends TLS | The module's cookies (browser, player, admin) are then marked `Secure` |

This nginx setup works, with the proxy listed or not (tested with nginx 1.27 in front of a
gateway, games played through it in Chrome):

```nginx
map $http_upgrade $connection_upgrade {
    default upgrade;
    ''      close;
}
server {
    listen 80;
    location / {
        proxy_pass http://gateway-host:8088;
        proxy_http_version 1.1;
        proxy_set_header Upgrade $http_upgrade;
        proxy_set_header Connection $connection_upgrade;
        proxy_set_header Host $http_host;
        proxy_set_header X-Forwarded-Host $http_host;
        proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;
        proxy_buffering off;
        proxy_read_timeout 300s;
    }
}
```

| nginx's Host | Same-origin POSTs and the WebSocket |
|---|---|
| `$http_host` (above) | Work, listed or not |
| `$host` | `$host` drops the port: works when the browser uses the default port (tested on 80), otherwise only with the proxy listed |
| Left alone (nginx sends the gateway's address) | 403, unless the proxy is listed and sends `X-Forwarded-Host` |

Have the proxy set `X-Forwarded-Host` itself, as above, rather than pass on one a client sent.
Don't list addresses you don't control, or a range your players are in: a trusted proxy's
`X-Forwarded-For` is believed, so a client inside a listed range can choose its own address and
slip the lockouts. A range of every address (`0.0.0.0/0`, `::/0`) is refused for that reason.

---

## Resource Requirements

Every running game is a full DOOM engine inside the gateway's JVM. In deathmatch each player runs
their own engine, so a 4-player match counts as 4 games. With no games running, the module's
overhead is negligible.

**Per game** (measured on Ignition 8.3.10 in Docker on a 32-core host):

| Resource | Per game | Notes |
|---|---|---|
| CPU | 1.2–1.7 cores | Rendering and frame encoding at 35 frames per second. Nearly the same with no viewer attached |
| Live heap | ~16 MB | Budget about 50 MB of `-Xmx` per game to leave room for garbage collection |
| Gateway process memory | ~18 MB | On top of the gateway's own footprint |
| Threads | ~3 | Game loop, frame encoder, and their helpers |
| Network, per viewer | ~2.5 MB/s (PNG, ~20 Mbit/s) or ~1.75 MB/s (JPEG, ~14 Mbit/s) | 35 frames/s; PNG frames ~75 KB, JPEG ~50 KB. Games stream PNG unless started with `format=jpeg` |
| Web server threads | 1 per viewer | Each viewer's frame stream holds one of Ignition's web server threads (300 by default). A game keeps at most 3 frame streams, 3 sound streams and 3 WebSockets: a newer one closes the oldest, so a reload takes over |
| Start-up | ~0.3 s to start, first frame in ~1 s | |
| Disk, per signed-in player | Up to six saves per game and mod | A save in E1M3 is about 70 KB and its picture about 6 KB; bigger levels make bigger saves |

**Totals for common sizes** (the 16-game row is extrapolated from the per-game figures):

| Games | CPU cores | Heap to budget | Network (PNG) | Network (JPEG) | Web server threads |
|---|---|---|---|---|---|
| 1 | 1.2–1.7 | ~50 MB | ~20 Mbit/s | ~14 Mbit/s | 1 |
| 2 | 2.4–3.4 | ~100 MB | ~40 Mbit/s | ~28 Mbit/s | 2 |
| 4 | 4.8–6.8 | ~200 MB | ~80 Mbit/s | ~56 Mbit/s | 4 |
| 8 | 10–14 | ~400 MB | ~160 Mbit/s | ~110 Mbit/s | 8 |
| 16 | 19–27 | ~800 MB | ~320 Mbit/s | ~220 Mbit/s | 16 |

**Impact on the gateway:**

- **CPU is the limit.** Each game needs more than a full core, all the time. Set
  **Max concurrent games** in [Admin Settings](#access-control) (default 8) so the games plus the
  gateway's own work (tags, Perspective sessions, historian) fit on the host's cores.
- **Unattended games keep running.** A game keeps rendering when nobody is watching, for example
  after a browser tab is closed, until idle cleanup ends it after 10 minutes. The owner can end
  games at once with the **End** buttons on the start page.
- **Bandwidth is significant over slow links.** One viewer uses about 20 Mbit/s with PNG, which
  matters on VPN or site-to-site connections.
- **Memory is modest.** Even 16 games fit in an extra 1 GB of heap.

These figures come from games idling at the start of E1M1, measured on a fast machine; an average
gateway host needs more CPU per game. Busy scenes cost somewhat more too. In the test, frame
delivery fell from 35 to about 27 frames per second per viewer once 4 or more viewers streamed at
the same time. This may be a limit of the single test client rather than of the gateway.

---

## Testing in Docker

A throwaway gateway for development and testing. You need Docker.

Four scripts, each as `.ps1` and `.sh`, taking the container name first:

| Script | What it does |
|---|---|
| `setup-ignition-container` | Creates the gateway, installs the newest built module and the assets in `assets/`, commissions it, and waits until the module answers. Prints the login and the module's setup code |
| `deploy-module` | Installs a new build into a running gateway and restarts it (the `-ign2027` build on a 2027 image) |
| `deploy-assets` | Copies the IWADs, PWADs, soundfonts and logos in again (`-w -p -s -b` for some of them, `--clean` to empty those folders first) |
| `set-unsigned-modules` | Turns unsigned modules `on` or `off` for an existing gateway, or shows the `status` |

```powershell
powershell -ExecutionPolicy Bypass -File scripts\setup-ignition-container.ps1 doom-test           # Windows
powershell -ExecutionPolicy Bypass -File scripts\setup-ignition-container.ps1 doom-test -Signed
powershell -ExecutionPolicy Bypass -File scripts\deploy-module.ps1 doom-test
powershell -ExecutionPolicy Bypass -File scripts\deploy-assets.ps1 doom-test
```

```bash
scripts/setup-ignition-container.sh doom-test            # unsigned build; the gateway allows unsigned modules
scripts/setup-ignition-container.sh doom-test --signed   # signed build; the gateway keeps its default security
scripts/deploy-module.sh doom-test                       # install a new build and restart
scripts/deploy-assets.sh doom-test                       # copy the assets in again
```

> **Warning:** `setup-ignition-container` deletes and recreates an existing container of the same
> name, with all its gateway data. It asks you to type the name to confirm; `-Yes` / `-y` skips the
> prompt.

Defaults: port 18089, Ignition 8.3.1, a 3 GB heap, assets from `assets/` (fill it with
`get-assets` and `import-game-data`). Options are `--port`, `--image`, `--data`, `--modl` (a
specific build), `--signed`, `--heap` (MB) and `-y`, or `-Port`, `-Image`, `-Data`, `-Modl`,
`-Signed`, `-Heap` and `-Yes` in PowerShell. The gateway login is `admin` with the password in `DOOM_TEST_ADMIN_PASSWORD` (default
`doom-test-pw`). A gateway made without `--signed` allows unsigned modules through a JVM option
fixed when it was created, so `set-unsigned-modules off` can't turn that off: make it again with
`--signed`. `deploy-module` keeps the module file name the gateway first installed, since under
another name the gateway sees two modules. It installs the `-ign2027` build on its own when the
container's image tag starts with 2027; `--target 2027` / `-Target 2027` (or `8.3`) picks the
build yourself. `docker rm -f <name>` removes the gateway.

To check the module on several Ignition versions, see
[Testing Ignition versions](building.md#testing-ignition-versions).
