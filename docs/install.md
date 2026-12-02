# Installing Ignition DOOM

[← Back to the README](../README.md)

Installing a release download is four steps; the slowest is fetching the soundfonts (about 99 MB).
Building from source instead? See [building.md](building.md). Once it's running,
[deployment.md](deployment.md) has the rest.

- [What you need](#what-you-need)
- [1. Choose the module](#1-choose-the-module)
- [2. Copy the WADs and soundfonts](#2-copy-the-wads-and-soundfonts)
- [3. Install the module](#3-install-the-module)
- [4. Finish setup](#4-finish-setup)
- [More](#more)

---

## What you need

- An Ignition gateway, 8.3.0 or later (2027.x with the experimental build), and access to its
  Gateway Config pages (the tested versions are under Compatibility in the README)
- **WADs.** The shareware episode (`DOOM1.WAD`) is free and the setup zip fetches it. For the full
  games, your own copy of The Ultimate Doom, Doom II or Final Doom (Steam, GOG or the original
  disks): the module plays their `.WAD` files
- CPU to spare: each game takes more than a core of the gateway's, all the time it runs (see
  [Resource Requirements](deployment.md#resource-requirements))
- Any current browser. The game is drawn on the gateway, so the browser only shows pictures: no
  WebGL, no download to speak of

---

## 1. Choose the module

| Gateway | File |
|---|---|
| Ignition 8.3 | `doom-perspective-vX.Y.Z.BUILD-signed.modl` |
| Ignition 2027 (experimental) | `doom-perspective-vX.Y.Z.BUILD-ign2027-signed.modl` |

To check a download against the release's `SHA256SUMS.txt`:

```powershell
Get-FileHash doom-perspective-*.modl -Algorithm SHA256      # Windows
```
```bash
sha256sum -c SHA256SUMS.txt --ignore-missing                 # Linux, macOS (shasum -a 256)
```

---

## 2. Copy the WADs and soundfonts

The setup zip has two scripts. `get-assets` fetches the free ones: the shareware `DOOM1.WAD` and
the FluidR3_GM soundfonts the music plays with (about 99 MB). `import-game-data` copies the IWADs
from your own DOOM install. Unzip the setup zip on the gateway machine and run them from there,
straight into the gateway's `user-lib/doom/` (on Windows, in a PowerShell run as administrator,
since they write under `C:\Program Files`):

```powershell
powershell -ExecutionPolicy Bypass -File scripts\get-assets.ps1 "C:\Program Files\Inductive Automation\Ignition\user-lib\doom"
powershell -ExecutionPolicy Bypass -File scripts\import-game-data.ps1 "C:\Games\Doom" "C:\Program Files\Inductive Automation\Ignition\user-lib\doom"
```
```bash
bash scripts/get-assets.sh /usr/local/bin/ignition/user-lib/doom
bash scripts/import-game-data.sh ~/doom /usr/local/bin/ignition/user-lib/doom
```

Swap in your own DOOM and Ignition folders. `import-game-data` looks for `DOOM.WAD`, `DOOM2.WAD`,
`TNT.WAD`, `PLUTONIA.WAD` and `DOOM1.WAD` anywhere under the folder you give it, so Steam's and
GOG's installs work as they are; it lists what it took and what it skipped. Gateway on another
machine? Leave out the second argument; the files land in `assets/` next to the scripts, and you
copy that folder's contents to the gateway's `user-lib/doom/`.

On Linux, the gateway has to own that folder: it creates its `players/` and `games/` folders
there. If you ran the scripts as root (with `sudo`), give the folder to the user the gateway runs
as. The first column of `ps` names that user:

```bash
ps -eo user,args | grep '[i]gnition'
sudo chown -R <gateway user> /usr/local/bin/ignition/user-lib/doom
```

Windows needs nothing.

Mods (PWADs) go in `user-lib/doom/pwads/` by hand. Steps 2 and 3 can go in either order: the start
page lists the WADs it finds each time it loads.

---

## 3. Install the module

1. **Gateway Config → Modules → Install or Upgrade Module**, and choose the `.modl`.
2. The module is signed with a self-signed certificate (I'm one person, not a certificate
   authority), so the gateway asks you to review and accept it. The release notes have its SHA-256
   fingerprint to compare.

Upgrading is the same: install the newer `.modl`. Settings, signed-in players' saves and the WADs
are kept. Running games end with the restart, and an anonymous player's saves go with them.

---

## 4. Finish setup

1. Open `http://<gateway>:8088/system/doom`.
2. The first visit asks you to set a master password, using a **setup code** from the gateway log
   (the gateway's web interface, or `logs/wrapper.log` in the Ignition folder; search for "setup
   code"). The master password opens Admin Settings: an optional play password, how many games at
   once, and how long signed-in players' saves are kept (7 days by default).
3. Pick a game and press **Start Game**. It opens in a tab of its own; the start page stays open.
   Rip and tear.

---

## More

- [deployment.md](deployment.md): access and passwords, players and saves, file locations,
  resource requirements, reverse proxies
- [Compatibility](../README.md#compatibility): the Ignition versions, browsers and WADs tested
- `/system/doom/licenses` on the gateway: the licenses of the module and what it includes
