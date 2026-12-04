# Building Ignition DOOM

[← Back to the README](../README.md)

How to build, package, sign and test the module. To install and run a finished `.modl`, see
[Deployment](deployment.md).

- [Prerequisites](#prerequisites)
- [Get the assets](#get-the-assets)
- [Ignition SDK (one-time setup)](#ignition-sdk-one-time-setup)
- [Build](#build)
- [Package the .modl](#package-the-modl)
- [Signing the module (recommended)](#signing-the-module-recommended)
- [Testing Ignition versions](#testing-ignition-versions)
- [Engine integration tests](#engine-integration-tests)
- [Releases](#releases)

---

## Prerequisites

- Java 11+ and Maven 3.8+ *(the module compiles to Java 11 bytecode; Ignition brings its own
  runtime: Java 17 for 8.3, Java 25 for the 2027 beta)*
- Docker, to extract the Ignition SDK and for the test gateways
- On Linux/Mac, `zip` for packaging (`xmllint` is used if present)
- Internet access for first-run asset downloads (soundfonts; DOOM1.WAD ships with the repo)

---

## Get the assets

Run once:

```powershell
powershell -ExecutionPolicy Bypass -File scripts\get-assets.ps1          # Windows
```
```bash
scripts/get-assets.sh                                                    # Linux/Mac
```

Downloads the FluidR3_GM soundfonts (~99 MB) into `assets/`. DOOM1.WAD (shareware, ~4 MB) is
already in the repo; the script restores it from git if it is missing.

For the commercial games, `powershell -ExecutionPolicy Bypass -File scripts\import-game-data.ps1
<your Doom folder>` (or `scripts/import-game-data.sh <your Doom folder>`) copies
`DOOM.WAD`, `DOOM2.WAD`, `TNT.WAD` and `PLUTONIA.WAD` from an install (Steam's and GOG's work as
they are) into `assets/iwads/`. Both scripts take a second argument to write somewhere else, a
gateway's `user-lib/doom/` for instance.

---

## Ignition SDK (one-time setup)

The build compiles against two Ignition 8.3.1 SDK jars, `ignition-common` and `gateway-api`, under
the Maven coordinates `com.inductiveautomation.ignitionsdk:<name>:8.3.1`. Inductive Automation's
public Maven repository publishes only a POM for those coordinates; the jars themselves live under a
different group (`com.inductiveautomation.ignition`). So `mvn package` can't download them as
configured. Do this once per machine: copy the jars out of a running **8.3.1** gateway container,
for example one created with `scripts/setup-ignition-container` (see [Deployment](deployment.md)),
and install them into your local Maven repository.

On Windows, `ignition-module\install-sdk.bat` does all of this interactively. Otherwise, run these
from the `ignition-module/` folder:

```bash
# Find your container name
docker ps
mkdir -p sdk

# Copy SDK JARs from container
docker cp <container-name>:/usr/local/bin/ignition/lib/core/common/common.jar ./sdk/ignition-common.jar
docker cp <container-name>:/usr/local/bin/ignition/lib/core/gateway/gateway-api-8.3.1.jar ./sdk/gateway-api.jar

# Install to local Maven repository
mvn install:install-file -Dfile=sdk/ignition-common.jar \
    -DgroupId=com.inductiveautomation.ignitionsdk \
    -DartifactId=ignition-common \
    -Dversion=8.3.1 \
    -Dpackaging=jar

mvn install:install-file -Dfile=sdk/gateway-api.jar \
    -DgroupId=com.inductiveautomation.ignitionsdk \
    -DartifactId=gateway-api \
    -Dversion=8.3.1 \
    -Dpackaging=jar
```

Check that it worked:

```bash
ls ~/.m2/repository/com/inductiveautomation/ignitionsdk/ignition-common/8.3.1/
ls ~/.m2/repository/com/inductiveautomation/ignitionsdk/gateway-api/8.3.1/
```

---

## Build

```bash
cd ignition-module
mvn clean package -DskipTests
```

This one command builds `common`, `headless-renderer` and `gateway` in dependency order. The
`ignition-module/pom.xml` reactor includes `../headless-renderer`. Keep the `clean`: an IDE's Java
extension (VS Code's, for one) writes its own classes into `target/classes`, newer than the
sources, and a plain `mvn package` would ship them. If `clean` fails on a file lock, close the IDE
or delete the `target` folders by hand. The build also copies `LICENSE` and `CREDITS.md` into the
gateway jar, next to the license texts in `gateway/src/main/resources/licenses/`.

The gateway deliberately has no compile dependency on `headless-renderer`. Any accidental import of
engine classes (`mochadoom.*`, `doom.*`, `com.doom.headless.*`, …) into gateway code fails the build.

---

## Package the .modl

Both scripts stage files outside the workspace to avoid file-lock conflicts with open editors.
Output goes to `ignition-module/build/`.

**Windows** — run from PowerShell:

```powershell
powershell -ExecutionPolicy Bypass -File ignition-module\package-doom-modl.ps1
```

**Linux / Mac / Git Bash** — uses `zip` where there is one, Python's zipfile otherwise (`xmllint`
is used if present):

```bash
bash ignition-module/package-doom-modl.sh
```

Both need Python 3 on the path: before packaging, they check that a release `gateway.jar` holds
none of the demo build's code (`scripts/lib/check-jar-demo.py`).

By default this builds for **Ignition 8.3** (requires 8.3.0 or newer). For **Ignition 2027.x**, add
`-Target 2027` (PowerShell) or `--target 2027` (bash). This is **experimental**: it is the same
compiled code with 2027.2.0 declared as the minimum version, written to
`doom-perspective-vX.Y.Z-ign2027.modl`. It runs on 2027.2.0-beta2 but hasn't been compiled against
the 2027 SDK yet. Each line's gateways refuse the other line's build, so they can't be mixed up.

`-Target all` / `--target all` writes both in one run and asks for the signing password just
once. `-Demo` / `--demo` packages the showcase build instead (`doom-perspective-vX.Y.Z-showcase.modl`,
from `mvn -Pdemo clean package`), and `-All` / `--all` writes everything: both targets, release and
showcase.
Each run ends with a short list of the files it wrote.

### The demo build

The demo module ([Deployment](deployment.md#the-live-data-demo)) is the release plus five classes
and a script, added by a Maven profile:

```bash
cd ignition-module
mvn -Pdemo clean package      # gateway/target-demo/gateway.jar
mvn clean package             # gateway/target/gateway.jar, the release, untouched by the demo
```

The profile adds `gateway/src/demo/java` (`DemoExtension`, `DemoPlant`, `DemoLoop`, `DemoLink`,
`DemoFeatured`) and `gateway/src/demo/resources` (the play page's demo script) to what the release
compiles. The release finds the demo by class name at start (`Extension.load()`), and a release jar
has no such class, so nothing of the demo runs there. `scripts/lib/check-jar-demo.py` makes sure of
it: the packaging scripts fail when a release jar holds any class or file from `src/demo`, or a demo
jar lacks one. `common.jar` and `headless-renderer.jar` are the same in both: the engine's player
state and its commands (`ISessionRunner.playerState`, `spawnMonsters` and the rest) are there in
every build, and only the demo calls them.

The demo's Perspective project is files in `demo/project/DoomShowcase/`, written by
`python demo/make-project.py` (views, page config, session properties, a stylesheet, one gateway tag
change script). Change the script rather than the files, and run it again;
`setup-ignition-container --demo` copies the folder onto the gateway. `spike/demo/DemoWalk.java`
plays the demo through headless Chrome against such a gateway and takes a picture at each step;
`spike/demo/LoopWalk.java` plays TIC-101's part (holding the band, the setpoint's steps, the windup,
an overshoot), and `spike/demo/loop-tune.py` is the model the loop was sized with.

---

## Signing the module (recommended)

**Signing is the recommended way to deploy this module.** A signed module installs on a gateway
with its default security settings. Otherwise the gateway has to be set to allow unsigned modules,
which applies to every module installed on it, not just this one. Keep unsigned builds for local
development.

Signing uses Inductive Automation's
[module-signer](https://github.com/inductiveautomation/module-signer) with a self-signed RSA
code-signing certificate.

Create the certificate once. This needs `keytool` from the JDK; the bash version also needs `openssl`.

```powershell
powershell -ExecutionPolicy Bypass -File ignition-module\signing\new-signing-cert.ps1   # Windows
```
```bash
bash ignition-module/signing/new-signing-cert.sh                                       # Linux/Mac
```

This writes `ignition-module/signing/doom-signing.p12` (the private key) and `doom-signing.p7b`
(the certificate chain). Both are gitignored. Back up the `.p12` and keep it private. If you
replace it, every gateway has to accept the new certificate again. The script prints the
certificate's SHA-256 fingerprint. Publish it with releases so gateway admins can check that the
certificate they accept is yours.

Once the keystore exists, the packaging scripts also write
`doom-perspective-vX.Y.Z-signed.modl`, next to the unsigned file. To sign an existing `.modl`
directly, run `powershell -ExecutionPolicy Bypass -File ignition-module\signing\sign-modl.ps1 -ModlIn
<file>` or `ignition-module/signing/sign-modl.sh <file>`.

- **Password**: set `DOOM_SIGNING_PASSWORD`, or enter it when prompted.
- **Skip signing**: pass `-NoSign` / `--no-sign` to the packaging scripts.
- **Different certificate**: set `DOOM_SIGNING_KEYSTORE`, `DOOM_SIGNING_CHAIN` and `DOOM_SIGNING_ALIAS`.
  This works with any RSA code-signing keystore (`.p12`/`.pfx`/`.jks`) and its `.p7b` chain,
  including a certificate issued by a CA.
- **First run**: the module-signer jar is downloaded from IA's public Nexus into
  `ignition-module/signing/tools/` and checked against a pinned SHA-1.

When a module's certificate is self-signed rather than issued by a trusted CA, the gateway asks
the admin to review and accept the certificate when the module is installed.

---

## Testing Ignition versions

`scripts/test-ignition-versions` (`.ps1` or `.sh`) creates a throwaway Docker gateway for each
Ignition version, installs the module, and runs a smoke test: it commissions the gateway, starts a
single-player game, waits for a rendered frame, loads the sound list, and checks that another
browser can't open the game. It prints a PASS/FAIL table. The current results are in the README's
[Compatibility](../README.md#compatibility) section.

Build and package the module first:

```bash
scripts/test-ignition-versions.sh 8.3.0 8.3.10                 # PASS/FAIL table; gateways removed afterwards
scripts/test-ignition-versions.sh --keep-passing 8.3.10        # leave passing gateways running to play on
scripts/test-ignition-versions.sh 2027.2.0-beta2               # uses the -ign2027 build automatically
scripts/test-ignition-versions.sh --min-version 8.2.0 <tag>    # probe a release below the declared minimum
```

Each version gets its own gateway, `doom-test-<version>`, on ports 18130 and up (`--port` for
another start). 2027.x tags automatically use the `-ign2027` build (package it with `-Target 2027`
first). A signed `.modl` (`--modl`) installs without allowing unsigned modules, so the test checks
signing too. Run the script with `--help` for all options.

---

## Engine integration tests

These run real engines (no gateway needed) with the shareware `DOOM1.WAD` from `assets/iwads/`:

- `MouselookEngineIT` checks mouselook (pitch, look limits, centering), turning, wheel weapon
  changes and firing in single-player, and that two deathmatch engines stay in sync, including
  that no mouse movement is lost while one engine waits for the other.
- `DeathmatchLeaveIT` checks that when a player leaves a 2- or 3-player match, the others keep
  playing, drop that player at the same tic, stay in sync, and see "Player N left the game".
- `LoadoutEngineIT` checks the Single Player option "Start with Full Health, Armor and Weapons":
  the loadout on the chosen level (Nightmare too) and again after a death there, none on a loaded
  save, a second new game or with the option off, and the weapons each game has (`DOOM.WAD` and
  `DOOM2.WAD` from `assets/iwads/` when they're there, skipped when not). It also checks the
  inventory between levels, as vanilla: kept through a level's exit (keys and powers taken), the
  loadout with it, a pistol start after a death, and a fresh start on a new game.
- `CheatsEngineIT` types cheat codes the way the play page sends keys: the ones with an S in
  them (IDSPISPOPD, IDBEHOLDS, IDCHOPPERS) while W and S still move, and cheats typed fast, with
  keys overlapping and several presses between two tics, as a quick typist does.
- `PaletteEngineIT` checks that the frames carry the palette the game has set: the red damage
  flash, the gold pickup flash and the radiation suit's green tint, then the plain palette again.
- `TitleScreenEngineIT` starts on the title screen and checks that the attract demo's end doesn't
  end the session (the play page would show "Game closed"), and that End Game still does after a
  New Game from the menu.

They are not part of the normal build (`mvn package` runs only the fast unit tests). Build
first, then run them on their own; together they take about four minutes, three of them the title
screen's demo:

```bash
cd ignition-module && mvn install -DskipTests
cd ../headless-renderer && mvn test -Dtest='MouselookEngineIT,DeathmatchLeaveIT,LoadoutEngineIT,CheatsEngineIT,PaletteEngineIT,TitleScreenEngineIT'
```

---

## Releases

A release's downloads go on a GitHub release of its version tag, never into Git.
`scripts/package-release.ps1` (or `.sh`) gathers them into `release/vX.Y.Z/` (gitignored), using
the version in `module.xml`:

| File | What it is |
|---|---|
| `doom-perspective-vX.Y.Z.BUILD-signed.modl`, `...-ign2027-signed.modl` | The modules for Ignition 8.3 and 2027.x |
| `ignition-doom-X.Y.Z-setup.zip` | For gateway admins: `INSTALL.md` (`docs/install.md`, its links pointing at the tag on GitHub), `get-assets` and `import-game-data`, `LICENSE`, `CREDITS.md` |
| `ignition-doom-X.Y.Z-source.zip` | The repository at the tag. The GPL asks for the source to accompany the modules |
| `SHA256SUMS.txt` | The checksums of the files above |
| `release-notes.md` | The draft notes, not attached: the downloads, the install guide, the modules' certificate and its fingerprint, and a "What's new" to write |

A release, in order:

1. Bump the version: `module.xml` (with the day's build number), `GatewayHook`, the poms.
2. Build, then package and sign both targets (`package-doom-modl.ps1 -Target all`).
3. Run the version test on every Ignition version with the signed modules, and update the
   README's compatibility table.
4. Commit, tag (`git tag -a vX.Y.Z`), and push both (`git push origin master vX.Y.Z`).
5. `powershell -ExecutionPolicy Bypass -File scripts\package-release.ps1 -Publish`
   (`scripts/package-release.sh --publish` in bash) creates a draft GitHub release
   with the files. It needs the GitHub CLI (`gh`, signed in with `gh auth login`). Versions below
   1.0.0 are marked pre-releases (`-Prerelease` marks any).
6. On GitHub, review the draft, write "What's new", and press **Publish**.

The script refuses to publish with uncommitted changes, without the tag at HEAD, or with unsigned
modules. Without `-Publish` those are only warnings and unsigned modules stand in, so the files can
be tried at any time. `-Repo OWNER/NAME` names the repository when there's no `origin` remote.
