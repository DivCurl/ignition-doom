# Writes a CheatDrive steps file: every common cheat typed on the play page (Ultimate DOOM, E1M1,
# Hurt Me Plenty), at a steady pace, fast and very fast; and W/S still moving.
# Usage: python make-steps.py <port> <shots dir> <out file>
import sys, uuid
port, shots, out = sys.argv[1], sys.argv[2].replace("\\", "/"), sys.argv[3]
base = "http://127.0.0.1:%s/system/doom" % port
LEVEL = "eval document.getElementById('barLevel').textContent"
L = []
def game(wad, warp):
    L.extend(["open %s/play?wad=%s&skill=2&warp=%s&session=%s" % (base, wad, warp, uuid.uuid4()),
              "wait 40 typeof SESSION_ID==='string' && !!document.getElementById('frame') && document.getElementById('frame').naturalWidth>0",
              "sleep 4000",
              # The mouse hint hidden, so it doesn't cover the messages
              "eval (function(){var s=document.createElement('style');s.textContent='#mouseHint{visibility:hidden!important}';"
              "document.head.appendChild(s);document.getElementById('game-container').focus();return document.activeElement.id;})()"])
def cheat(name, text, hold, gap, after=700):
    L.extend(["type %s %d %d" % (text, hold, gap), "sleep %d" % after, "shot %s/%s.png" % (shots, name), "sleep 4200"])
L.append("open %s" % base)
L.append("sleep 3000")
# Game 1: a steady pace (each key let go before the next goes down)
game("DOOM", "1,1")
# IDMYPOS shows the position: W walks forward and S back (first, as noclip and the D and A in the
# cheats, which strafe, can leave the player inside a wall)
L.extend(["type IDMYPOS 90 200", "sleep 700", "shot %s/00a-idmypos.png" % shots,
          "key 87 1200", "sleep 300", "shot %s/00b-after-w.png" % shots,
          "key 83 1200", "sleep 300", "shot %s/00c-after-s.png" % shots,
          "type IDMYPOS 90 200", "sleep 4200"])
for n, t in [("01-iddqd", "IDDQD"), ("02-idkfa", "IDKFA"), ("03-idfa", "IDFA"), ("04-idspispopd", "IDSPISPOPD"),
             ("05-idclip", "IDCLIP"), ("06-idbeholds", "IDBEHOLDS"), ("07-idbeholdr", "IDBEHOLDR"),
             ("08-idbeholdv", "IDBEHOLDV"), ("09-idchoppers", "IDCHOPPERS")]:
    cheat(n, t, 90, 200)
L.extend(["key 9 80", "sleep 600"])
cheat("11-iddt", "IDDT", 90, 200)
cheat("12-iddt2", "IDDT", 90, 200)
L.extend(["key 9 80", "sleep 600"])
L.extend(["type IDCLEV12 90 200", "sleep 4000", LEVEL, "shot %s/13-idclev12.png" % shots])
# Game 2: fast, keys overlapping (each held 110 ms, the next down 60 ms after)
game("DOOM", "1,1")
for n, t in [("21-fast-idkfa", "IDKFA"), ("22-fast-iddqd", "IDDQD"), ("23-fast-idspispopd", "IDSPISPOPD"),
             ("24-fast-idbeholdv", "IDBEHOLDV")]:
    cheat(n, t, 110, 60)
L.extend(["type IDCLEV13 110 60", "sleep 4000", LEVEL, "shot %s/25-fast-idclev13.png" % shots])
# Game 3: very fast rollover (the next key down 20 ms after the last, often in the same tic)
game("DOOM", "1,1")
for n, t in [("31-roll-idkfa", "IDKFA"), ("32-roll-iddqd", "IDDQD"), ("33-roll-idfa", "IDFA"),
             ("34-roll-idbeholds", "IDBEHOLDS"), ("35-roll-idspispopd", "IDSPISPOPD")]:
    cheat(n, t, 100, 20)
L.extend(["type IDCLEV14 100 20", "sleep 4000", LEVEL, "shot %s/36-roll-idclev14.png" % shots])
open(out, "w", newline="\n").write("\n".join(L) + "\n")
