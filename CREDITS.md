# Credits and Licenses

## Ignition DOOM

Copyright (C) 2026 Mike Dillmann (DivCurl)
https://github.com/DivCurl/ignition-doom

This project is licensed under the GNU General Public License v3 or later. See [LICENSE](LICENSE)
for the full text.

The module carries this file, LICENSE and the license texts of everything it includes
(`ignition-module/gateway/src/main/resources/licenses/`), and serves them at
`/system/doom/licenses`, linked from the start page.

This project is not affiliated with or endorsed by Inductive Automation, id Software,
Bethesda Softworks, or the Mocha DOOM project. "Ignition" is a trademark of Inductive
Automation, Inc. "DOOM" is a trademark of id Software LLC.

---

## Mocha DOOM

Copyright (C) 1993-1996 id Software, Inc.
Copyright (C) 2017 Good Sign, and the Mocha DOOM contributors
https://github.com/GoodSign2017/mochadoom

Mocha DOOM is a Java port of the DOOM game engine, licensed under the GNU General Public License
v3 or later. Many of its files carry no notice of their own, and those come under that license.
The files translated from id Software's DOOM source carry id's GPL v2 or later notice, and a few
carry PrBoom's (see Boom and PrBoom below).

This project incorporates Mocha DOOM's source (`headless-renderer/src/main/java/`), modified in
2026 for headless rendering, saves and browser-based multiplayer. The modified files keep their
original notices, with a line saying they were modified for Ignition DOOM.

---

## Boom and PrBoom

Copyright (C) 1999 by id Software, Chi Hoang, Lee Killough, Jim Flynn, Rand Phares, Ty Halderman
Copyright (C) 1999-2000 by Jess Haas, Nicolas Kalkhof, Colin Phipps, Florian Schulze
Copyright 2005, 2006 by Florian Schulze, Colin Phipps, Neil Stevens, Andrey Budko

Parts of Mocha DOOM are translated from PrBoom and PrBoom+, the DOOM ports built on Boom ("a modified
and improved DOOM engine", as PrBoom's notice puts it). Three files carry PrBoom's notice above under the GNU General
Public License v2 or later: `boom/E6Y.java`, `g/Overflow.java` and `p/BoomLevelLoader.java` (a
translation of PrBoom+'s `p_setup.c`). Other code adapted from Boom, such as the column drawers in
`rr/drawfuns/` and the blockmap and lighting code, is credited to Lee Killough and Colin Phipps in
its comments.

---

## Other Code in Mocha DOOM

| File | Origin | License |
|---|---|---|
| `w/DoomIO.java` | Carries id Software's "Copyright (C) 1997-2001 Id Software, Inc." notice | GPL v2 or later, as its header says |
| `s/DSP.java` | Its resampler follows Ronald H. Nicholson Jr.'s QDSS and QDDS recipes (2006-2007) | The recipe's own words: "consider this code Open Source under a BSD style license" |

---

## DOOM Source Code (id Software)

Copyright (C) 1993-1996 id Software, Inc.

The original DOOM source code was released by id Software in 1997, and under the GNU General
Public License v2 or later in 1999. Mocha DOOM is a translation of it.

---

## DOOM1.WAD (Shareware Release)

Copyright (C) 1993-1996 id Software, Inc.

`assets/iwads/DOOM1.WAD` is the unmodified v1.9 DOOM shareware WAD
(MD5 `f0cefca49926d00903cf57551d901abe`). It is included under id Software's
original shareware distribution terms: it may be shared freely as long as it is
not modified and no fee is charged, and commercial distribution requires
permission from id Software.

**DOOM1.WAD is not covered by this project's GPLv3 license.** It is a separate
work with its own terms. It is not packaged inside the `.modl` file; it is
copied to the gateway's `user-lib/doom/iwads/` folder separately.

The commercial WADs (DOOM.WAD, DOOM2.WAD, TNT.WAD, PLUTONIA.WAD) are not included in this
repository or in the module. The user supplies their own copy.

---

## DOOM Logo (Start Page Header and Play Page Bar)

Copyright (C) id Software LLC. All rights reserved.

`ignition-module/gateway/src/main/resources/static/doom-logo.png` is the original DOOM logo,
scaled down, used as the start page logo and the play page's bar icon. It is id Software's
artwork, **not covered by this project's GPLv3 license**, and included without a license from
id Software. It will be removed on request from the rights holder.

---

## FluidR3_GM Soundfont

Copyright (C) 2000-2002 Frank Wen <getfrank@gmail.com>

Licensed under the Creative Commons Attribution 3.0 Unported (CC-BY 3.0).
https://creativecommons.org/licenses/by/3.0/

Instrument files are derived from the FluidR3_GM soundfont and distributed
in JavaScript format via the midi-js-soundfonts project:
https://github.com/gleitz/midi-js-soundfonts

Percussion file sourced from the paulrosen fork:
https://github.com/paulrosen/midi-js-soundfonts

These files are not included in the repository or in the module. `scripts/get-assets.ps1`
(Windows) or `scripts/get-assets.sh` downloads them, and the module serves them from the
gateway's `user-lib/doom/soundfonts/` folder.

---

## soundfont-player

Copyright (C) 2015 Daniel Gómez Blasco
https://github.com/danigb/soundfont-player

Licensed under the MIT License. `ignition-module/gateway/src/main/resources/static/soundfont-player.min.js`
is its browser build, which bundles the small libraries it uses:

| Library | Copyright | License |
|---|---|---|
| [audio-loader](https://github.com/danigb/audio-loader), [sample-player](https://github.com/danigb/sample-player), [note-parser](https://github.com/danigb/note-parser) | Copyright (c) 2015 danigb | MIT |
| [midimessage](https://github.com/notthetup/midimessage) | Copyright (c) 2015 Chinmay Pendharkar | MIT |
| [adsr](https://github.com/mmckegg/adsr) | Matt McKegg (no copyright line in the package) | ISC, as its package.json declares |

The module's `licenses/soundfont-player.txt` reproduces each notice.
