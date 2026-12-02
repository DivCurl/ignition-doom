// Copyright (C) 2026 Mike Dillmann (DivCurl)
// GNU General Public License v3 or later; see LICENSE.
//
// The IWADs' levels by their names, for the start page's Level and Map lists and the play page's
// bar ("Level: E1M3 (Toxin Refinery)"), and each IWAD's game as its title is written.

var WAD_GAMES = {
  'DOOM1': 'DOOM Shareware',
  'DOOM': 'Ultimate DOOM',
  'DOOM2': 'DOOM II',
  'TNT': 'TNT: Evilution',
  'PLUTONIA': 'The Plutonia Experiment'
};

/** The level's name ("Toxin Refinery") from its lump name ("E1M3"), or '' if unknown. */
function wadLevelTitle(wad, level) {
  var maps = WAD_MAPS[String(wad || '').toUpperCase()] || [];
  for (var i = 0; i < maps.length; i++) {
    var l = maps[i].l, cut = l.indexOf(' \u2014 ');
    if (cut > 0 && l.substring(0, cut) === level) return l.substring(cut + 3);
  }
  return '';
}

var WAD_MAPS = {
  'DOOM1':[
    {v:'__vanilla',l:'Title screen'},{v:'__random',l:'Random'},{v:'__sep',l:'\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500'},
    {v:'1,1',l:'E1M1 \u2014 Hangar'},{v:'1,2',l:'E1M2 \u2014 Nuclear Plant'},{v:'1,3',l:'E1M3 \u2014 Toxin Refinery'},
    {v:'1,4',l:'E1M4 \u2014 Command Control'},{v:'1,5',l:'E1M5 \u2014 Phobos Lab'},{v:'1,6',l:'E1M6 \u2014 Central Processing'},
    {v:'1,7',l:'E1M7 \u2014 Computer Station'},{v:'1,8',l:'E1M8 \u2014 Phobos Anomaly'},{v:'1,9',l:'E1M9 \u2014 Military Base'}
  ],
  'DOOM':[
    {v:'__vanilla',l:'Title screen'},{v:'__random',l:'Random'},{v:'__sep',l:'\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500'},
    {v:'1,1',l:'E1M1 \u2014 Hangar'},{v:'1,2',l:'E1M2 \u2014 Nuclear Plant'},{v:'1,3',l:'E1M3 \u2014 Toxin Refinery'},
    {v:'1,4',l:'E1M4 \u2014 Command Control'},{v:'1,5',l:'E1M5 \u2014 Phobos Lab'},{v:'1,6',l:'E1M6 \u2014 Central Processing'},
    {v:'1,7',l:'E1M7 \u2014 Computer Station'},{v:'1,8',l:'E1M8 \u2014 Phobos Anomaly'},{v:'1,9',l:'E1M9 \u2014 Military Base'},
    {v:'2,1',l:'E2M1 \u2014 Deimos Anomaly'},{v:'2,2',l:'E2M2 \u2014 Containment Area'},{v:'2,3',l:'E2M3 \u2014 Refinery'},
    {v:'2,4',l:'E2M4 \u2014 Deimos Lab'},{v:'2,5',l:'E2M5 \u2014 Command Center'},{v:'2,6',l:'E2M6 \u2014 Halls of the Damned'},
    {v:'2,7',l:'E2M7 \u2014 Spawning Vats'},{v:'2,8',l:'E2M8 \u2014 Tower of Babel'},{v:'2,9',l:'E2M9 \u2014 Fortress of Mystery'},
    {v:'3,1',l:'E3M1 \u2014 Hell Keep'},{v:'3,2',l:'E3M2 \u2014 Slough of Despair'},{v:'3,3',l:'E3M3 \u2014 Pandemonium'},
    {v:'3,4',l:'E3M4 \u2014 House of Pain'},{v:'3,5',l:'E3M5 \u2014 Unholy Cathedral'},{v:'3,6',l:'E3M6 \u2014 Mt. Erebus'},
    {v:'3,7',l:'E3M7 \u2014 Limbo'},{v:'3,8',l:'E3M8 \u2014 Dis'},{v:'3,9',l:'E3M9 \u2014 Warrens'},
    {v:'4,1',l:'E4M1 \u2014 Hell Beneath'},{v:'4,2',l:'E4M2 \u2014 Perfect Hatred'},{v:'4,3',l:'E4M3 \u2014 Sever the Wicked'},
    {v:'4,4',l:'E4M4 \u2014 Unruly Evil'},{v:'4,5',l:'E4M5 \u2014 They Will Repent'},{v:'4,6',l:'E4M6 \u2014 Against Thee Wickedly'},
    {v:'4,7',l:'E4M7 \u2014 And Hell Followed'},{v:'4,8',l:'E4M8 \u2014 Unto the Cruel'},{v:'4,9',l:'E4M9 \u2014 Fear'}
  ],
  'DOOM2':[
    {v:'__vanilla',l:'Title screen'},{v:'__random',l:'Random'},{v:'__sep',l:'\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500'},
    {v:'1', l:'MAP01 \u2014 Entryway'},{v:'2', l:'MAP02 \u2014 Underhalls'},{v:'3', l:'MAP03 \u2014 The Gantlet'},
    {v:'4', l:'MAP04 \u2014 The Focus'},{v:'5', l:'MAP05 \u2014 The Waste Tunnels'},{v:'6', l:'MAP06 \u2014 The Crusher'},
    {v:'7', l:'MAP07 \u2014 Dead Simple'},{v:'8', l:'MAP08 \u2014 Tricks and Traps'},{v:'9', l:'MAP09 \u2014 The Pit'},
    {v:'10',l:'MAP10 \u2014 Refueling Base'},{v:'11',l:'MAP11 \u2014 \u2019O\u2019 of Destruction!'},{v:'12',l:'MAP12 \u2014 The Factory'},
    {v:'13',l:'MAP13 \u2014 Downtown'},{v:'14',l:'MAP14 \u2014 The Inmost Dens'},{v:'15',l:'MAP15 \u2014 Industrial Zone'},
    {v:'16',l:'MAP16 \u2014 Suburbs'},{v:'17',l:'MAP17 \u2014 Tenements'},{v:'18',l:'MAP18 \u2014 The Courtyard'},
    {v:'19',l:'MAP19 \u2014 The Citadel'},{v:'20',l:'MAP20 \u2014 Gotcha!'},{v:'21',l:'MAP21 \u2014 Nirvana'},
    {v:'22',l:'MAP22 \u2014 The Catacombs'},{v:'23',l:'MAP23 \u2014 Barrels o\u2019 Fun'},{v:'24',l:'MAP24 \u2014 The Chasm'},
    {v:'25',l:'MAP25 \u2014 Bloodfalls'},{v:'26',l:'MAP26 \u2014 The Abandoned Mines'},{v:'27',l:'MAP27 \u2014 Monster Condo'},
    {v:'28',l:'MAP28 \u2014 The Spirit World'},{v:'29',l:'MAP29 \u2014 The Living End'},{v:'30',l:'MAP30 \u2014 Icon of Sin'},
    {v:'31',l:'MAP31 \u2014 Wolfenstein'},{v:'32',l:'MAP32 \u2014 Grosse'}
  ],
  'TNT':[
    {v:'__vanilla',l:'Title screen'},{v:'__random',l:'Random'},{v:'__sep',l:'\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500'},
    {v:'1', l:'MAP01 \u2014 System Control'},{v:'2', l:'MAP02 \u2014 Human BBQ'},{v:'3', l:'MAP03 \u2014 Power Control'},
    {v:'4', l:'MAP04 \u2014 Wormhole'},{v:'5', l:'MAP05 \u2014 Hanger'},{v:'6', l:'MAP06 \u2014 Open Season'},
    {v:'7', l:'MAP07 \u2014 Prison'},{v:'8', l:'MAP08 \u2014 Metal'},{v:'9', l:'MAP09 \u2014 Stronghold'},
    {v:'10',l:'MAP10 \u2014 Redemption'},{v:'11',l:'MAP11 \u2014 Storage Facility'},{v:'12',l:'MAP12 \u2014 Crater'},
    {v:'13',l:'MAP13 \u2014 Nukage Processing'},{v:'14',l:'MAP14 \u2014 Steel Works'},{v:'15',l:'MAP15 \u2014 Dead Zone'},
    {v:'16',l:'MAP16 \u2014 Deepest Reaches'},{v:'17',l:'MAP17 \u2014 Processing Area'},{v:'18',l:'MAP18 \u2014 Mill'},
    {v:'19',l:'MAP19 \u2014 Shipping/Respawning'},{v:'20',l:'MAP20 \u2014 Central Processing'},{v:'21',l:'MAP21 \u2014 Administration Center'},
    {v:'22',l:'MAP22 \u2014 Habitat'},{v:'23',l:'MAP23 \u2014 Lunar Mining Project'},{v:'24',l:'MAP24 \u2014 Quarry'},
    {v:'25',l:'MAP25 \u2014 Baron\u2019s Den'},{v:'26',l:'MAP26 \u2014 Ballistyx'},{v:'27',l:'MAP27 \u2014 Mount Pain'},
    {v:'28',l:'MAP28 \u2014 Heck'},{v:'29',l:'MAP29 \u2014 River Styx'},{v:'30',l:'MAP30 \u2014 Last Call'},
    {v:'31',l:'MAP31 \u2014 Pharaoh'},{v:'32',l:'MAP32 \u2014 Caribbean'}
  ],
  'PLUTONIA':[
    {v:'__vanilla',l:'Title screen'},{v:'__random',l:'Random'},{v:'__sep',l:'\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500'},
    {v:'1', l:'MAP01 \u2014 Congo'},{v:'2', l:'MAP02 \u2014 Well of Souls'},{v:'3', l:'MAP03 \u2014 Aztec'},
    {v:'4', l:'MAP04 \u2014 Caged'},{v:'5', l:'MAP05 \u2014 Ghost Town'},{v:'6', l:'MAP06 \u2014 Baron\u2019s Lair'},
    {v:'7', l:'MAP07 \u2014 Caughtyard'},{v:'8', l:'MAP08 \u2014 Realm'},{v:'9', l:'MAP09 \u2014 Abattoire'},
    {v:'10',l:'MAP10 \u2014 Onslaught'},{v:'11',l:'MAP11 \u2014 Hunted'},{v:'12',l:'MAP12 \u2014 Speed'},
    {v:'13',l:'MAP13 \u2014 The Crypt'},{v:'14',l:'MAP14 \u2014 Genesis'},{v:'15',l:'MAP15 \u2014 The Twilight'},
    {v:'16',l:'MAP16 \u2014 The Omen'},{v:'17',l:'MAP17 \u2014 Compound'},{v:'18',l:'MAP18 \u2014 Neurosphere'},
    {v:'19',l:'MAP19 \u2014 NME'},{v:'20',l:'MAP20 \u2014 The Death Domain'},{v:'21',l:'MAP21 \u2014 Slayer'},
    {v:'22',l:'MAP22 \u2014 Impossible Mission'},{v:'23',l:'MAP23 \u2014 Tombstone'},{v:'24',l:'MAP24 \u2014 The Final Frontier'},
    {v:'25',l:'MAP25 \u2014 The Temple of Darkness'},{v:'26',l:'MAP26 \u2014 Bunker'},{v:'27',l:'MAP27 \u2014 Anti-Christ'},
    {v:'28',l:'MAP28 \u2014 The Sewers'},{v:'29',l:'MAP29 \u2014 Odyssey of Noises'},{v:'30',l:'MAP30 \u2014 The Gateway of Hell'},
    {v:'31',l:'MAP31 \u2014 Cyberden'},{v:'32',l:'MAP32 \u2014 Go 2 It'}
  ]
};
