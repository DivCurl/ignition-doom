# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later; see LICENSE.
#
# TIC-101's process and PI for DOOM: the Lead Smelter (two first-order lags after a transport delay,
# heated by each attack's damage) with the player in MANUAL and a PI twin in AUTO, as DemoLoop.java
# runs them. Doom has no magazine: the actuator saturates while the weapon is being changed (about
# 0.9 s down and up again) and while it has too little ammo for a shot. The twin fires the player's
# weapon at most at that weapon's own cadence, so a shotgun's coarse 70-point shots cost it too.
#
# For each heat scale (%.s of heat per point of damage: 1.2 is 100 % OUT at 83 damage a second) it
# prints what each E1M1 weapon can reach held down, a shot's peak rise, the ripple of holding SP 72,
# a weapon change's dip and a rocket's overshoot, and a human model's IAE and time in tolerance
# against the twin's over 2 minutes.
#
#   python spike/demo/loop-tune.py
import math
import random

DT = 0.05
T0, BAND, HI = 60.0, 2.0, 76.0
K, TAU1, TAU2, THETA0, TICK = 0.6, 2.0, 8.0, 0.5, 0.25
KC, TI = 4.6, 9.0
# weapontype_t order: damage per attack (DoomMain.WEAPON_DAMAGE) and tics per attack held down
WEAPONS = {"fist": (10, 17), "pistol": (10, 14), "shotgun": (70, 37), "chaingun": (20, 8), "rocket": (200, 20),
           "plasma": (22, 3), "bfg": (800, 40), "chainsaw": (10, 8), "ssg": (200, 57)}
SWITCH_S = 0.9


class Plant:
    def __init__(self, sp):
        self.x1 = self.x2 = (sp - T0) / K
        self.queue, self.pending, self.t = [], 0.0, 0.0

    def pv(self):
        return T0 + K * self.x2

    def step(self, heat):
        self.t += DT
        self.pending += heat
        if abs(self.t / TICK - round(self.t / TICK)) < 1e-6:
            if self.pending:
                self.queue.append((self.t + THETA0, self.pending))
            self.pending = 0.0
        due = sum(h for (td, h) in self.queue if td <= self.t + 1e-9)
        self.queue = [(td, h) for (td, h) in self.queue if td > self.t + 1e-9]
        self.x1 += -self.x1 * DT / TAU1 + due / TAU1
        self.x2 += (self.x1 - self.x2) * DT / TAU2


class Gun:
    """A weapon held down at its cadence: rps asked, attacks out."""
    def __init__(self, w):
        self.dmg, tics = WEAPONS[w]
        self.gap = tics / 35.0
        self.acc, self.wait = 0.0, 0.0

    def fire(self, rps, can=True):
        self.wait = max(0.0, self.wait - DT)
        if not can:
            self.acc = 0
            return 0
        self.acc = min(1.5, self.acc + max(0.0, rps) * DT)
        if self.acc >= 1.0 and self.wait <= 1e-9:
            self.acc -= 1.0
            self.wait = self.gap
            return 1
        return 0


def held(w, scale, secs=60.0):
    p, g = Plant(T0), Gun(w)
    for _ in range(int(secs / DT)):
        p.step(g.fire(100) * g.dmg * scale)
    return p.pv()


def peak(w, scale):
    """One attack's peak rise over PV at rest (the plant's response alone)"""
    p = Plant(T0)
    p.queue.append((THETA0, WEAPONS[w][0] * scale))
    top = T0
    for _ in range(int(20 / DT)):
        p.step(0)
        top = max(top, p.pv())
    return top - T0


def run(w, scale, seed=3, secs=240.0, human=True, switch_every=40.0):
    """The player (a human model) and the twin on the same weapon; SP steps every 45 s."""
    rnd = random.Random(seed)
    sp = 72.0
    pp, tp = Plant(sp), Plant(sp)
    pg, tg = Gun(w), Gun(w)
    shot = pg.dmg * scale
    integ = (sp - T0) / K
    iae = iaet = inb = inbt = 0.0
    t, sw_left, next_sw = 0.0, 0.0, switch_every
    hist = []
    rate = 0.0
    lo_dip = 0.0
    while t < secs:
        t += DT
        if abs(t % 45.0) < DT / 2 and t > 1:
            sp = rnd.choice([70.0, 71.0, 73.0, 74.0, 72.0])
        if t >= next_sw:
            sw_left, next_sw = SWITCH_S, next_sw + switch_every
        can = sw_left <= 0
        sw_left -= DT
        # The twin
        e = sp - tp.pv()
        u = KC * e + integ
        umax = 100.0 if w != "x" else 100.0
        if can and 0 < u < umax:
            integ += KC * e * DT / TI
        tp.step(tg.fire(max(0.0, u) / shot, can) * shot)
        # The human: watches PV half a second late, fires a little ahead of the error
        hist.append(pp.pv())
        seen = hist[-10] if len(hist) > 10 else hist[0]
        slope = (hist[-1] - hist[-21]) / 1.0 if len(hist) > 21 else 0.0
        want = max(0.0, (sp - T0) / K + 3.0 * (sp - seen) - 9.0 * slope + rnd.gauss(0, 4))
        rate += (want - rate) * 0.3
        pp.step(pg.fire(rate / shot, can) * shot)
        if t > secs - 120:
            iae += abs(sp - pp.pv()) * DT
            iaet += abs(sp - tp.pv()) * DT
            inb += DT if abs(sp - pp.pv()) <= BAND else 0
            inbt += DT if abs(sp - tp.pv()) <= BAND else 0
    return iae, iaet, 100 * inb / 120, 100 * inbt / 120


def dip(w, scale):
    """Holding SP 72 at the weapon's steady rate, then 0.9 s of a weapon change: PV's lowest."""
    p, g = Plant(72.0), Gun(w)
    shot = g.dmg * scale
    rps = (72.0 - T0) / K / shot
    for _ in range(int(60 / DT)):
        p.step(g.fire(rps) * shot)
    base = p.pv()
    low = base
    for i in range(int(15 / DT)):
        can = i * DT >= SWITCH_S
        p.step(g.fire(rps, can) * shot)
        low = min(low, p.pv())
    return base, low


def ripple(w, scale):
    p, g = Plant(72.0), Gun(w)
    shot = g.dmg * scale
    rps = (72.0 - T0) / K / shot
    lo, hi = 99, 0
    for i in range(int(90 / DT)):
        p.step(g.fire(rps) * shot)
        if i * DT > 60:
            lo, hi = min(lo, p.pv()), max(hi, p.pv())
    return lo, hi


for scale in (1.0, 1.2, 1.5):
    print("heat %.1f %%.s a point of damage: 100 %% OUT is %.0f damage a second" % (scale, 100 / scale))
    for w in ("fist", "pistol", "shotgun", "chaingun", "rocket", "plasma", "ssg"):
        d, tics = WEAPONS[w]
        print("  %-8s held: %5.1f %%, PV %5.1f  one attack +%4.1f °C" % (w, d * 35.0 / tics * scale, held(w, scale), peak(w, scale)), end="")
        if w in ("fist", "pistol", "shotgun", "chaingun"):
            lo, hi = ripple(w, scale)
            b, low = dip(w, scale)
            print("  hold 72: %.1f to %.1f, a change dips to %.1f" % (lo, hi, low), end="")
        print()
    for w in ("pistol", "shotgun"):
        r = [run(w, scale, seed=s) for s in range(1, 6)]
        avg = [sum(x[i] for x in r) / len(r) for i in range(4)]
        print("  %-8s human IAE %4.0f vs twin %4.0f, in tolerance %3.0f %% vs %3.0f %%" % (w, *avg))
