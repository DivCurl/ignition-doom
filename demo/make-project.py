# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later; see LICENSE.
#
# Writes the demo's Perspective project, DoomShowcase, as Ignition 8.3 file-based project resources in
# demo/project/DoomShowcase/ (setup-ignition-container --demo copies it to the gateway's data/projects/).
# Everything in the project is stock Perspective: views of flex and coordinate containers, labels,
# gauges, sparklines, a time series chart, symbols, drawings, an inline frame, alarm status tables,
# buttons, a text field, tables; one gateway tag change script (the toasts), one popup view, and a
# project stylesheet with the fans' two animations (spinning, and spinning down).
#
# One window: the game itself (the module's kiosk play page in an Inline Frame) on the left, played
# with the keyboard and mouse as usual, with the Game Link buttons under it; Frag Line A on the
# right, a plant that follows the featured player's game (the module's DemoPlant), each device named
# for what it follows (the Blood Bank is health, the Ammo Vat the ammo in hand), so a card's title and
# its values explain themselves; a short tooltip says the rest. The Lead Smelter is a temperature
# loop, TIC-101, with the player as its final control element: its faceplate sits in the smelter's
# box, its trend and scores (the player's against a PID's) beside it.
#
# The look: a dark industrial theme, gray by default, color only where it means something. Red and
# amber belong to the plant's alarms; DOOM's red accent is used lightly (the header's rule, the
# titles' rules, the compass needle).
#
# Tag bindings are indirect through the session's custom property gameProvider ("GameDoom").
#
#   python demo/make-project.py            (writes demo/project/DoomShowcase, replacing what's there)
import json
import math
import os
import shutil

ROOT = os.path.dirname(os.path.abspath(__file__))
OUT = os.path.join(ROOT, "project", "DoomShowcase")
PROVIDER = "GameDoom"

# ---------------------------------------------------------------- the palette
BG = "#15171b"
CARD = "#1d2025"
CARD2 = "#23272d"
LINE = "#2e333a"
TEXT = "#d7dbe0"
MUTED = "#8b939c"
FAINT = "#5d646d"
K1 = "#56b6c2"     # TIC-101's PV (cyan)
WARN_FG, WARN_BG, WARN_B = "#f0c36a", "#2b2310", "#8a6a1f"   # a value outside its band, a lit lamp
OUT_C = "#c9a9a5"  # TIC-101's OUT (a quiet tint of the accent)
# DOOM's accent and the quiet colors that go with it
GAME = "#ff4444"        # accent: the header's rule, the compass needle, lit game indicators
GAME_SOFT = "#e9c9c5"   # card titles
GAME_DIM = "#4a2a2a"    # card heads' rules, the badges' borders
GAME_BG = "#2a1d1e"     # lit indicators, badges
ALARM = "#e5484d"
FONT = "'Segoe UI', 'Noto Sans', Arial, sans-serif"
MONO = "Consolas, 'Courier New', monospace"

# The game in the frame: the shareware IWAD's first level at Hurt Me Plenty
PLAY = "/system/doom/play?kiosk=1&wad=DOOM1&skill=2&warp=1,1&session="


# ---------------------------------------------------------------- builders
def tagb(path, transforms=None):
    """An indirect tag binding through session.custom.gameProvider."""
    b = {"type": "tag", "config": {"mode": "indirect", "tagPath": "[{p}]" + path,
                                    "references": {"p": "{session.custom.gameProvider}"}, "fallbackDelay": 2.5}}
    if transforms:
        b["transforms"] = transforms
    return {"binding": b}


def exprb(expression, transforms=None):
    b = {"type": "expr", "config": {"expression": expression}}
    if transforms:
        b["transforms"] = transforms
    return {"binding": b}


def script(code):
    """A script transform: code is the body, value in scope."""
    return {"type": "script", "code": "\n".join("\t" + line for line in code.strip("\n").split("\n"))}


def fmt(pattern):
    return {"type": "format", "formatType": "numeric", "formatValue": pattern}


def expr(e):
    return {"type": "expression", "expression": e}


_names = {}


def nm(base):
    n = _names.get(base, 0) + 1
    _names[base] = n
    return base if n == 1 else "%s_%d" % (base, n)


def comp(ctype, name, props=None, position=None, propConfig=None, children=None, events=None, custom=None, scripts=None):
    c = {"type": ctype, "meta": {"name": nm(name)}, "props": props or {}}
    if position is not None:
        c["position"] = position
    if propConfig:
        c["propConfig"] = propConfig
    if children is not None:
        c["children"] = children
    if events:
        c["events"] = events
    if custom:
        c["custom"] = custom
    if scripts:
        c["scripts"] = scripts
    return c


def flex(name, direction, children, basis=None, grow=0, shrink=1, style=None, extra=None):
    # Never a scrollbar: a container whose content doesn't fit clips it (and the layout is sized so
    # nothing has to be clipped)
    props = {"direction": direction, "style": dict({"overflow": "hidden"}, **(style or {}))}
    if extra:
        props.update(extra)
    return comp("ia.container.flex", name, props, {"basis": basis or "auto", "grow": grow, "shrink": shrink}, children=children)


def label(name, text="", basis=None, grow=0, style=None, bind=None, shrink=0, props=None):
    # One line, cut with an ellipsis when it's too long: a label never wraps onto the one below it
    p = {"text": text, "style": dict({"color": TEXT, "fontFamily": FONT, "fontSize": "13px", "whiteSpace": "nowrap",
                                      "overflow": "hidden", "textOverflow": "ellipsis"}, **(style or {}))}
    if props:
        p.update(props)
    pc = {"props.text": bind} if bind else None
    return comp("ia.display.label", name, p, {"basis": basis or "auto", "grow": grow, "shrink": shrink}, pc)


def onclick(code):
    return {"component": {"onActionPerformed": {"type": "script", "scope": "G",
                                                "config": {"script": "\n".join("\t" + l for l in code.strip("\n").split("\n"))}}}}


def tooltip(c, text=None, bind=None):
    c["meta"]["tooltip"] = {"enabled": True, "text": text or "", "location": "top", "style": {"fontFamily": FONT, "fontSize": "12px"}}
    if bind:
        c.setdefault("propConfig", {})["meta.tooltip.text"] = bind
    return c


def card(name, title, subtitle, badge, body, basis=None, grow=0, shrink=1, extra_style=None, body_style=None):
    head = [
        label(name + "Title", title, style={"color": GAME_SOFT, "fontWeight": "700", "fontSize": "13px", "letterSpacing": "1.5px",
                                             "textTransform": "uppercase", "marginRight": "10px"}),
        label(name + "Sub", subtitle, grow=1, shrink=1, basis="0px", style={"color": MUTED, "fontSize": "12px"}),
    ]
    if badge:
        head.append(label(name + "Badge", badge, style={
            "color": MUTED, "fontSize": "11px", "border": "1px solid " + GAME_DIM, "borderRadius": "10px", "padding": "1px 9px"}))
    style = {"backgroundColor": CARD, "border": "1px solid " + LINE, "borderRadius": "4px", "overflow": "hidden", "margin": "5px"}
    if extra_style:
        style.update(extra_style)
    return flex(name, "column", [
        flex(name + "Head", "row", head, basis="38px", shrink=0,
             style={"alignItems": "center", "padding": "0 14px", "borderBottom": "1px solid " + GAME_DIM}),
        flex(name + "Body", "column", body, grow=1, style=dict({"padding": "8px 14px", "overflow": "hidden"}, **(body_style or {}))),
    ], basis=basis, grow=grow, shrink=shrink, style=style)


def view(root, custom=None, propConfig=None, size=(1920, 1080), params=None):
    v = {"custom": custom or {}, "params": params or {}, "props": {"defaultSize": {"width": size[0], "height": size[1]}}, "root": root}
    if propConfig:
        v["propConfig"] = propConfig
    return v


def custom_tags(mapping):
    """View custom properties bound to tags: {name: path}."""
    custom = {k: None for k in mapping}
    pc = {"custom." + k: tagb(p) for k, p in mapping.items()}
    return custom, pc


def led(name, title, on_expr):
    """A small indicator: a dot and its name, lit in DOOM's accent."""
    dot = label(name + "D", "●", style={"fontSize": "12px", "marginRight": "6px"})
    dot["propConfig"] = {"props.style.color": exprb("if(" + on_expr + ", '" + GAME + "', '" + FAINT + "')")}
    box = flex(name, "row", [dot, label(name + "T", title, style={"fontSize": "12px"})], basis="auto", shrink=0,
               style={"alignItems": "center", "border": "1px solid " + LINE, "borderRadius": "3px", "padding": "2px 9px", "marginLeft": "8px"})
    box["propConfig"] = {"props.style.borderColor": exprb("if(" + on_expr + ", '" + GAME_DIM + "', '" + LINE + "')"),
                         "props.style.backgroundColor": exprb("if(" + on_expr + ", '" + GAME_BG + "', 'transparent')")}
    return box


def mmss(e):
    return "numberFormat(floor((" + e + ") / 60), '0') + ':' + numberFormat((" + e + ") % 60, '00')"


# ---------------------------------------------------------------- the header
def header():
    alarm_count = exprb("now(2000)", [script("""
rows = system.alarm.queryStatus(source=["*DemoPlant*"], state=["ActiveUnacked", "ActiveAcked"])
return len(rows)""")])
    chip = flex("AlarmChip", "row", [
        label("AlarmDot", "●", style={"fontSize": "14px", "marginRight": "6px"}),
        label("AlarmText", "No plant alarms"),
    ], basis="auto", shrink=0, style={"alignItems": "center", "border": "1px solid " + LINE, "borderRadius": "4px",
                                      "padding": "3px 10px", "marginRight": "14px"})
    chip["children"][0]["propConfig"] = {"props.style.color": exprb("if({view.custom.plantAlarms} > 0, '" + ALARM + "', '" + FAINT + "')")}
    chip["children"][1]["propConfig"] = {"props.text": exprb(
        "if({view.custom.plantAlarms} = 0, 'No plant alarms', {view.custom.plantAlarms} + if({view.custom.plantAlarms} = 1, ' plant alarm', ' plant alarms'))")}
    chip["propConfig"] = {"props.style.borderColor": exprb("if({view.custom.plantAlarms} > 0, '" + ALARM + "', '" + LINE + "')"),
                          "props.style.backgroundColor": exprb("if({view.custom.plantAlarms} > 0, '#3a1416', 'transparent')")}
    left = [
        comp("ia.display.icon", "Logo", {"path": "material/insert_chart", "color": GAME, "style": {"marginRight": "10px"}},
             {"basis": "30px", "shrink": 0}),
        flex("Titles", "column", [
            label("Line", "Frag Line A", style={"fontSize": "17px", "fontWeight": "600", "lineHeight": "20px"}),
            label("Page", "Plant Overview", style={"fontSize": "12px", "color": MUTED, "lineHeight": "15px"}),
        ], basis="160px", shrink=0, style={"justifyContent": "center"}),
    ]
    for i, t in enumerate(["Overview", "Furnaces", "Utilities", "Game Link"]):
        left.append(label("Nav", t, style={"color": TEXT if i == 0 else MUTED, "padding": "0 14px", "fontSize": "14px",
                                            "borderBottom": ("2px solid " + GAME) if i == 0 else "2px solid transparent",
                                            "height": "56px", "lineHeight": "54px"}))
    right = [
        chip,
        label("Clock", "", style={"fontSize": "15px", "marginRight": "14px"}, bind=exprb("dateFormat(now(1000), 'HH:mm:ss')")),
        comp("ia.display.icon", "User", {"path": "material/account_circle", "color": MUTED}, {"basis": "26px", "shrink": 0}),
        label("UserName", "demo", style={"color": MUTED, "marginLeft": "4px"}),
    ]
    root = flex("root", "row", left + [label("Spacer", "", grow=1)] + right, style={
        "backgroundColor": BG, "alignItems": "center", "padding": "0 18px", "borderBottom": "1px solid " + GAME})
    return view(root, {"plantAlarms": 0}, {"custom.plantAlarms": alarm_count}, size=(1920, 56))


# ---------------------------------------------------------------- the process graphic
def process_view():
    # The mimic: Ammo Vat, Stride Pump, Blood Bank and Footwork Flow, then the Lead Smelter and the
    # Windup Furnace with their four zones, valves and Cardio Fans, each following the featured
    # player. One reading per part: its name above it and its reading below it (or inside it, for the
    # zones); a short tooltip says what it follows. Drawn on a canvas the size the card gives it, so
    # the text sits at its own size there; on a smaller screen it shrinks with the drawing.
    W, H, dx = 920.0, 232.0, 4
    F = {"cap": 11, "small": 11, "tank": 17, "flow": 14, "zone": 20, "zlabel": 10, "kiln": 12}
    tank, tank_cap, tank_val = (34, 28, 64, 118), (6, 8, 120, 16), (16, 154, 100, 24)
    pump, pump_cap, pump_state = (128, 104, 28), (100, 84, 84, 16), (100, 136, 84, 16)
    pipe_y = 118
    bank, bank_cap, bank_val = (204, 28, 64, 118), (176, 8, 120, 16), (186, 154, 100, 24)
    steam_y, ft, ft_cap, ft_val = 65, (312, 10), (272, 31, 80, 16), (268, 85, 88, 20)
    riser_x, kiln_x, zone_w = 368, 410, 104
    kilns = [(4, 22, 86), (120, 138, 70)]        # caption y, box y, box height
    zlabel, ztemp = (6, 4, 28, 14), (3, 18, 98, 46)
    valve_s, fan_x, fan_s = 16, 866, 32
    fan_cap, fan_state = (-36, 80, 15), (18, 92, 15)
    kiln_cap_w, vcap = (260, 16), (10, 13)
    # TIC-101's faceplate in the Lead Smelter's box: its cells (x from the box's left) and each part's
    # (y from the box's top, height, font size, width)
    FP = {"cells": (0, 86, 206, 290, 416), "pad": 7, "tag": (8, 16, 13), "tt": (26, 13, 10.5), "chip": (56, 20, 9.5, 72),
          "pv": (6, 28, 11, 21), "bar": (48, 106, 12, 13, 9), "spl": (8, 14, 10.5), "step": (34, 28, 19, 32, 15),
          "out": (8, 15, 10.5), "obar": (28, 5), "pid": (40, 14, 10.5), "lamp": (60, 18, 9.5, 66)}

    def at(x, y, w, h):
        return {"x": (x + dx) / W, "y": y / H, "width": w / W, "height": h / H}

    def fs(px):
        return "min(%gpx, %.2fcqh, %.2fcqw)" % (px, px * 100.0 / H, px * 100.0 / W)

    PIPE_W = 2
    pipe = {"paint": "#59606a", "width": PIPE_W}
    els = []

    def line(x1, y1, x2, y2, stroke=pipe):
        els.append({"type": "line", "x1": x1 + dx, "y1": y1, "x2": x2 + dx, "y2": y2, "stroke": stroke})

    def rect(x, y, w, h, fill="none"):
        els.append({"type": "rect", "x": x + dx, "y": y, "width": w, "height": h, "rx": 2, "fill": {"paint": fill},
                    "stroke": {"paint": "#454b54", "width": 1}})

    kiln_w = 4 * zone_w
    kiln_mid = [by + bh / 2.0 for _, by, bh in kilns]
    # vat -> pump -> blood bank, then the flow line with its transmitter straight on to the Lead
    # Smelter, and down the riser to the Windup Furnace. The riser runs half a pipe's width past both
    # of its ends, so the corner at its foot is square where the branch meets it (two butt-ended
    # lines leave a notch at the outer corner)
    half = PIPE_W / 2.0
    line(tank[0] + tank[2], pipe_y, pump[0], pipe_y)
    line(pump[0] + pump[2], pipe_y, bank[0], pipe_y)
    line(bank[0] + bank[2], steam_y, riser_x, steam_y)
    line(riser_x, kiln_mid[0] - half, riser_x, kiln_mid[1] + half)
    for m in kiln_mid:
        line(riser_x, m, kiln_x, m)
        line(kiln_x + kiln_w, m, fan_x, m)
    for i, (_, by, bh) in enumerate(kilns):
        rect(kiln_x, by, kiln_w, bh, fill=CARD2)
        if i == 1:
            for z in range(1, 4):
                line(kiln_x + zone_w * z, by, kiln_x + zone_w * z, by + bh, {"paint": "#33383f", "width": 1})
    # The faceplate's cells
    fby, fbh = kilns[0][1], kilns[0][2]
    for cx in FP["cells"][1:-1]:
        line(kiln_x + cx, fby, kiln_x + cx, fby + fbh, {"paint": "#33383f", "width": 1})
    els.append({"type": "circle", "cx": ft[0] + dx, "cy": steam_y, "r": ft[1], "fill": {"paint": CARD}, "stroke": {"paint": "#8b939c", "width": 1.2}})
    els.append({"type": "text", "x": ft[0] + dx, "y": steam_y + ft[1] * 0.36, "text": "FT", "textAnchor": "middle", "fill": {"paint": "#c0c6cd"},
                "style": {"fontSize": "%dpx" % round(ft[1] * 0.9), "fontFamily": FONT}})
    kids = [comp("ia.shapes.svg", "Pipes", {"viewBox": "0 0 %d %d" % (W, H), "preserveAspectRatio": "none", "elements": els},
                 {"x": 0, "y": 0, "width": 1, "height": 1})]

    def val(name, path, box, digits, unit, size, color=TEXT, extra_pc=None):
        p = {"text": "", "style": {"color": color, "fontFamily": FONT, "fontSize": fs(size), "textAlign": "center", "whiteSpace": "nowrap"}}
        pc = {"props.text": tagb(path, [fmt(digits)] + ([expr("{value} + ' " + unit + "'")] if unit else []))}
        if extra_pc:
            pc.update(extra_pc)
        c = comp("ia.display.label", name, p, at(*box), pc)
        kids.append(c)
        return c

    def text(name, t, box, size, color=MUTED, align="center", bind=None, weight="400", spacing="0"):
        c = comp("ia.display.label", name, {"text": t, "style": {"color": color, "fontFamily": FONT, "fontSize": fs(size), "textAlign": align,
                                                              "fontWeight": weight, "letterSpacing": spacing, "whiteSpace": "nowrap"}},
                 at(*box), {"props.text": bind} if bind else None)
        kids.append(c)
        return c

    def symbol(ctype, name, box, path, extra=None):
        props = {"appearance": "p&id", "state": "running", "orientation": "right",
                 "label": {"text": "", "location": "bottom", "justify": "center"},
                 "value": {"text": "", "location": "bottom", "justify": "center"}, "style": {"color": "#c0c6cd"}}
        if extra:
            props.update(extra)
        pc = {"props.state": tagb(path, [expr("if({value}, 'running', 'stopped')")])} if path else None
        c = comp(ctype, name, props, at(*box), pc)
        kids.append(c)
        return c

    def what(t):
        # Ends the expression's open string literal with what the part follows (no apostrophes in it)
        assert "'" not in t, t
        return " · " + t + "'"

    def vessel(name, path, box, color):
        kids.append(comp("ia.display.cylindrical-tank", name, {
            "value": 65, "capacity": 105, "liquidColor": color, "tankColor": "#4a5059", "liquidOpacity": 0.85, "strokeWidth": 1.5,
            "valueDisplay": {"enabled": False, "format": "0.0", "unit": {"enabled": True, "value": "%", "fix": "post"}},
            "style": {"color": TEXT, "fontFamily": FONT}}, at(*box), {"props.value": tagb(path)}))

    # Ammo Vat: the ammo for the weapon in hand
    vessel("AmmoVat", "DemoPlant/AmmoVat/Level", tank, "#2f6aa3")
    text("AmmoVatL", "Ammo Vat", tank_cap, F["cap"])
    tooltip(val("AmmoVatV", "DemoPlant/AmmoVat/Level", tank_val, "0", "%", F["tank"]),
            bind=exprb("'Ammo Vat ' + numberFormat({view.custom.ammo}, '0') + ' %" + what("the ammo for the weapon in hand")))
    # Stride Pump
    tooltip(symbol("ia.symbol.pump", "StridePump", (pump[0], pump[1], pump[2], pump[2]), "DemoPlant/StridePump/Running"),
            bind=exprb("'Stride Pump ' + if({view.custom.pump}, 'running', 'stopped') + '" + what("runs while the player moves")))
    text("StridePumpL", "Stride Pump", pump_cap, F["cap"])
    text("StridePumpS", "", pump_state, F["small"], color=TEXT,
         bind=tagb("DemoPlant/StridePump/Running", [expr("if({value}, 'Running', 'Stopped')")]))
    # Blood Bank: health, its reading red below 25
    vessel("BloodBank", "DemoPlant/BloodBank/Level", bank, "#7a2630")
    text("BloodBankL", "Blood Bank", bank_cap, F["cap"])
    tooltip(val("BloodBankV", "DemoPlant/BloodBank/Level", bank_val, "0", "%", F["tank"], extra_pc={
        "props.style.color": exprb("if({view.custom.bloodLow}, '#ffb3ae', '" + TEXT + "')"),
        "props.style.backgroundColor": exprb("if({view.custom.bloodLow}, '#3a1416', 'transparent')")}),
        bind=exprb("'Blood Bank ' + numberFormat({view.custom.blood}, '0') + ' %" + what("the health of the player")))
    # Footwork Flow: the player's speed
    text("FootworkL", "Footwork Flow", ft_cap, F["cap"])
    tooltip(val("FootworkV", "DemoPlant/FootworkFlow/Rate", ft_val, "0", "u/s", F["flow"]),
            bind=exprb("'Footwork Flow ' + numberFormat({view.custom.flow}, '0') + ' u/s" + what("the speed of the player, in map units a second")))
    # The valves on the furnaces' branches: the Trigger Valve (the player's fire), the Pain Valve (hurt)
    # TV-101 is TIC-101's final control element
    for m, k, vname, cap, vpath, follows in ((kiln_mid[0], 1, "Trigger Valve TV-101", "TV-101", "DemoPlant/LeadSmelter/TriggerValve",
                                              "opens while the player fires"),
                                             (kiln_mid[1], 2, "Pain Valve", "Pain", "DemoPlant/WindupFurnace/PainValve",
                                              "opens while the player is hurt")):
        vx = (riser_x + kiln_x) / 2.0 - valve_s / 2.0
        v = symbol("ia.symbol.valve", "Valve%d" % k, (vx, m - valve_s / 2.0, valve_s, valve_s), None, {"state": "default", "valve": "top"})
        tooltip(v, bind=tagb(vpath, [expr("'" + vname + " ' + numberFormat({value}, '0') + ' % open" + what(follows))]))
        text("Valve%dL" % k, cap, (riser_x + 1, m - valve_s / 2.0 - vcap[1] - 1, kiln_x - riser_x - 2, vcap[1]), vcap[0])
        vs = text("Valve%dS" % k, "", (riser_x + 1, m + valve_s / 2.0 + 1, kiln_x - riser_x - 2, vcap[1]), vcap[0],
                  bind=tagb(vpath, [expr("if({value} > 50, 'Open', 'Shut')")]))
        vs["propConfig"]["props.style.color"] = tagb(vpath, [expr("if({value} > 50, '" + TEXT + "', '" + MUTED + "')")])
    # The furnaces' captions
    for (cap_y, _, _), k, title, tipx in zip(kilns, ("LeadSmelter", "WindupFurnace"), ("LEAD SMELTER", "WINDUP FURNACE"), (
            exprb("'Lead Smelter · TT-101 ' + numberFormat({view.custom.pv}, '0.0') + ' °C" + what("heated by each attack the player makes, by its damage")),
            exprb("'Windup Furnace · Zone 3 ' + numberFormat({view.custom.wz3}, '0.0') + ' °C · Damage taken, integrated. Mind the windup.'"))):
        tooltip(text(k + "T", title, (kiln_x, cap_y, kiln_cap_w[0], kiln_cap_w[1]), F["kiln"], color=TEXT, align="left", weight="600",
                     spacing="1px"), bind=tipx)
    faceplate(kids, at, fs, kiln_x, kilns[0][1], FP, text)
    # The Windup Furnace: zone temperatures, Zone 3 lit when above its limit
    by = kilns[1][1]
    for z in range(1, 5):
        x = kiln_x + zone_w * (z - 1)
        text("WZ%dL" % z, "Z%d" % z, (x + zlabel[0], by + zlabel[1], zlabel[2], zlabel[3]), F["zlabel"], color=FAINT, align="left")
        hi = None
        if z == 3:
            hi = {"props.style.backgroundColor": exprb("if({view.custom.wz3} > 76, '#5a1a1c', 'transparent')"),
                  "props.style.border": exprb("if({view.custom.wz3} > 76, '2px solid " + ALARM + "', '2px solid transparent')"),
                  "props.style.color": exprb("if({view.custom.wz3} > 76, '#ffb3ae', '" + TEXT + "')")}
        val("WZ%d" % z, "DemoPlant/WindupFurnace/Zone%d/Temp" % z, (x + ztemp[0], by + ztemp[1], ztemp[2], ztemp[3]), "0.0", "°C",
            F["zone"], extra_pc=hi)
    for m, k, tagname in zip(kiln_mid, (1, 2), ("LeadSmelter", "WindupFurnace")):
        # Cardio Fan: a drawn fan that spins while it runs and spins down over its run-down
        fan_path = "DemoPlant/%s/CardioFan/State" % tagname
        fy = m - fan_s / 2.0
        blades = [{"type": "path", "d": "M50,50 C44,34 44,18 50,10 C60,18 60,34 50,50 Z", "transform": "rotate(%d 50 50)" % a,
                   "fill": {"paint": "#9aa3ad"}, "stroke": {"paint": "#c0c6cd", "width": 1}} for a in (0, 90, 180, 270)]
        fan = comp("ia.shapes.svg", "CardioFan%d" % k, {
            "viewBox": "0 0 100 100",
            "elements": [{"type": "circle", "cx": 50, "cy": 50, "r": 46, "fill": {"paint": CARD2}, "stroke": {"paint": "#8b939c", "width": 3}}]
                        + blades + [{"type": "circle", "cx": 50, "cy": 50, "r": 7, "fill": {"paint": "#d7dbe0"}}],
            "style": {"transformOrigin": "50% 50%"}}, at(fan_x, fy, fan_s, fan_s), {
            "props.style.animation": tagb(fan_path, [expr(
                "if({value} = 'running', 'demoFanSpin 0.45s linear infinite', if({value} = 'rundown', 'demoFanSpinDown 3s cubic-bezier(0.1, 0.65, 0.35, 1) forwards', 'none'))")]),
            "props.elements[0].stroke.paint": tagb(fan_path, [expr("if({value} = 'stopped', '#5d646d', '#c0c6cd')")])})
        kids.append(fan)
        tooltip(fan, bind=tagb(fan_path, [expr("'Cardio Fan ' + if({value} = 'rundown', 'running down', {value}) + '" + what("runs while the player moves"))]))
        cx = fan_x + fan_s / 2.0
        text("CardioFan%dL" % k, "Cardio Fan", (cx - fan_cap[1] / 2.0, m + fan_cap[0], fan_cap[1], fan_cap[2]), F["cap"])
        text("CardioFan%dA" % k, "", (cx - fan_state[1] / 2.0, m + fan_state[0], fan_state[1], fan_state[2]), F["small"], color=TEXT,
             bind=tagb(fan_path, [expr("if({value} = 'running', 'Running', if({value} = 'rundown', 'Run-down', 'Stopped'))")]))
    root = comp("ia.container.coord", "root", {"mode": "percent", "style": {"backgroundColor": CARD, "containerType": "size", "overflow": "hidden"}},
                None, children=kids)
    custom, pc = custom_tags(dict({"wz3": "DemoPlant/WindupFurnace/Zone3/Temp", "ammo": "DemoPlant/AmmoVat/Level",
                                   "pump": "DemoPlant/StridePump/Running", "blood": "DemoPlant/BloodBank/Level",
                                   "bloodLow": "DemoPlant/BloodBank/Low", "flow": "DemoPlant/FootworkFlow/Rate"}, **LOOP_TAGS))
    return view(root, custom, pc, size=(int(W), int(H)))


# TIC-101's tags, as the faceplate reads them
LOOP_TAGS = {"pv": "DemoPlant/TIC101/PV", "sp": "DemoPlant/TIC101/SP", "band": "DemoPlant/TIC101/Band", "hi": "DemoPlant/TIC101/HiLimit",
             "out": "DemoPlant/TIC101/Out", "pid": "DemoPlant/TIC101/PidOut", "pidRate": "DemoPlant/TIC101/PidRate",
             "mode": "DemoPlant/TIC101/Mode", "windup": "DemoPlant/TIC101/Windup", "next": "DemoPlant/TIC101/NextStepIn"}
BAR_LO, BAR_HI = 64, 80
INBAND = "abs({view.custom.pv} - {view.custom.sp}) <= {view.custom.band}"


def faceplate(kids, at, fs, x0, y0, FP, text):
    """TIC-101's one-row faceplate in the Lead Smelter's box: the loop and its mode, PV over the SP/PV
    bar (the band shaded, SP a line, the High limit dashed), the SP stepper with its countdown to the
    next automatic step, OUT, the PID's figure and the WINDUP lamp."""
    c = FP["cells"]
    pad = FP["pad"]

    def box(cell, y, h, w=None, dxx=0):
        x = x0 + c[cell] + pad + dxx
        return (x, y0 + y, w if w is not None else c[cell + 1] - c[cell] - 2 * pad, h)

    # The loop: its tag, its transmitter, its mode
    text("TicTag", "TIC-101", box(0, FP["tag"][0], FP["tag"][1]), FP["tag"][2], color=TEXT, align="left", weight="700", spacing="1px")
    text("TicTT", "TT-101", box(0, FP["tt"][0], FP["tt"][1]), FP["tt"][2], align="left")
    chip = text("TicMode", "", box(0, FP["chip"][0], FP["chip"][1], FP["chip"][3]), FP["chip"][2], color=GAME_SOFT, weight="600",
                spacing="0.8px", bind=exprb("{view.custom.mode}"))
    chip["props"]["style"].update({"backgroundColor": GAME_BG, "border": "1px solid #6a3434", "borderRadius": "3px",
                                   "display": "flex", "alignItems": "center", "justifyContent": "center"})
    tooltip(chip, "Manual, with the featured player as the final control element: their fire is the output")
    # PV, amber outside the band
    pv = FP["pv"]
    text("TicPvL", "PV", box(1, pv[0] + (pv[1] - pv[2]) * 0.55, pv[2] + 2, 22), pv[2], align="left")
    pvv = text("TicPv", "", box(1, pv[0], pv[1], dxx=pv[2] * 2.2), pv[3], color=K1, align="left",
               bind=exprb("numberFormat({view.custom.pv}, '0.0') + ' °C'"))
    pvv["propConfig"]["props.style.color"] = exprb("if({view.custom.pv} > {view.custom.hi}, '#ff6b5e', if(" + INBAND + ", '" + TEXT
                                                   + "', '" + WARN_FG + "'))")
    # The SP/PV bar, its scale under it
    by, bw, bh, sh, sf = FP["bar"]
    x = lambda v: "max(0, min(%d, (%s - %d) / %d.0 * %d))" % (bw, v, BAR_LO, BAR_HI - BAR_LO, bw)
    xs = lambda v: max(0, min(bw, (v - BAR_LO) / float(BAR_HI - BAR_LO) * bw))
    els = [{"type": "rect", "x": 0, "y": 0, "width": bw, "height": bh, "fill": {"paint": BG}, "stroke": {"paint": LINE, "width": 1}},
           {"type": "rect", "x": 0, "y": 0, "width": 0, "height": bh, "fill": {"paint": "#8b939c", "opacity": 0.22}},
           {"type": "rect", "x": 0, "y": bh * 0.3, "width": 0, "height": bh * 0.4, "fill": {"paint": K1}},
           {"type": "line", "x1": xs(76), "y1": 0, "x2": xs(76), "y2": bh, "stroke": {"paint": ALARM, "width": 1.2, "dashArray": "2 2"}},
           {"type": "line", "x1": 0, "y1": -3, "x2": 0, "y2": bh + 3, "stroke": {"paint": TEXT, "width": 2}}]
    for v in range(BAR_LO, BAR_HI + 1, 4):
        els.append({"type": "line", "x1": xs(v), "y1": bh, "x2": xs(v), "y2": bh + 3, "stroke": {"paint": FAINT, "width": 1}})
        els.append({"type": "text", "x": min(bw - 5, max(5, xs(v))), "y": bh + sh - 1, "text": str(v), "textAnchor": "middle",
                    "fill": {"paint": MUTED}, "style": {"fontSize": "%gpx" % sf, "fontFamily": FONT}})
    bar = comp("ia.shapes.svg", "TicBar", {"viewBox": "0 -3 %d %d" % (bw, bh + sh + 3), "elements": els, "style": {"overflow": "visible"}},
               at(*box(1, by - 3, bh + sh + 3, bw)), {
                   "props.elements[1].x": exprb(x("({view.custom.sp} - {view.custom.band})")),
                   "props.elements[1].width": exprb(x("({view.custom.sp} + {view.custom.band})") + " - " + x("({view.custom.sp} - {view.custom.band})")),
                   "props.elements[2].width": exprb(x("{view.custom.pv}")),
                   "props.elements[2].fill.paint": exprb("if({view.custom.pv} > {view.custom.hi}, '#ff6b5e', if(" + INBAND + ", '" + K1 + "', '"
                                                         + WARN_FG + "'))"),
                   "props.elements[4].x1": exprb(x("{view.custom.sp}")),
                   "props.elements[4].x2": exprb(x("{view.custom.sp}"))})
    tooltip(bar, bind=exprb("'PV ' + numberFormat({view.custom.pv}, '0.0') + ' · SP ' + numberFormat({view.custom.sp}, '0.0') + ' ± '"
                            " + numberFormat({view.custom.band}, '0.0') + ' °C · High ' + numberFormat({view.custom.hi}, '0.0')"))
    kids.append(bar)
    # SP: the countdown to the next automatic step, and the stepper (each click a DemoLink write)
    text("TicSpL", "", box(2, FP["spl"][0], FP["spl"][1]), FP["spl"][2], align="left", bind=exprb(
        "'SP · ' + numberFormat(floor({view.custom.next} / 60), '0') + ':' + numberFormat({view.custom.next} % 60, '00')"))
    sy, sh2, bwid, vw, sfs = FP["step"]
    for name, label_, dx_, delta in (("TicSpDown", "−", 0, -1), ("TicSpUp", "+", bwid + vw, 1)):
        b = comp("ia.input.button", name, {"text": label_, "primary": False, "style": {
            "fontFamily": FONT, "fontSize": fs(sfs), "padding": "0", "minWidth": "0", "minHeight": "0", "lineHeight": "1",
            "backgroundColor": CARD2, "color": TEXT, "border": "1px solid " + LINE,
            "borderRadius": "3px 0 0 3px" if delta < 0 else "0 3px 3px 0"}}, at(*box(2, sy, sh2, bwid, dx_)),
            events=onclick("system.tag.writeBlocking(['[%%s]DemoLink/TIC101SP' %% self.session.custom.gameProvider], [self.view.custom.sp %s 1])"
                           % ("-" if delta < 0 else "+")))
        tooltip(b, "SP %s 1 °C (64 to 74)" % ("−" if delta < 0 else "+"))
        kids.append(b)
    spv = text("TicSp", "", box(2, sy, sh2, vw, bwid), sfs - 1, color=TEXT, bind=exprb("numberFormat({view.custom.sp}, '0.0')"))
    spv["props"]["style"].update({"backgroundColor": BG, "borderTop": "1px solid " + LINE, "borderBottom": "1px solid " + LINE,
                                  "display": "flex", "alignItems": "center", "justifyContent": "center"})
    # OUT, the PID's figure, WINDUP
    oy, oh, ofs = FP["out"]
    text("TicOutL", "OUT", box(3, oy, oh), ofs, align="left")
    text("TicOut", "", box(3, oy, oh), ofs + 2, color=TEXT, align="right", bind=exprb("numberFormat({view.custom.out}, '0') + ' %'"))
    kids.append(comp("ia.display.progress", "TicOutBar", {"min": 0, "max": 100, "value": 0, "bar": {"color": OUT_C}, "track": {"color": "#3a4048"},
                                                         "valueDisplay": {"enabled": False}, "style": {"borderRadius": "1px"}},
                     at(*box(3, FP["obar"][0], FP["obar"][1])), {"props.value": exprb("min(100, {view.custom.out})")}))
    pid = text("TicPid", "", box(3, FP["pid"][0], FP["pid"][1]), FP["pid"][2], align="left", bind=exprb(
        "'PID ' + numberFormat({view.custom.pid}, '0') + ' % · ' + numberFormat({view.custom.pidRate}, '0') + '/min'"))
    tooltip(pid, bind=exprb("'What AUTO would output now: ' + numberFormat({view.custom.pid}, '0') + ' %, '"
                            " + numberFormat({view.custom.pidRate}, '0') + ' attacks a minute with the weapon in hand (PI: Kc 4.6 %/°C, Ti 9 s)'"))
    ly, lh, lfs, lw = FP["lamp"]
    lamp = text("TicWindup", "WINDUP", box(3, ly, lh, lw), lfs, color=FAINT, weight="600", spacing="0.8px")
    lamp["props"]["style"].update({"border": "1px solid " + LINE, "borderRadius": "3px", "display": "flex", "alignItems": "center",
                                   "justifyContent": "center"})
    lamp["propConfig"] = {"props.style.color": exprb("if({view.custom.windup}, '" + WARN_FG + "', '" + FAINT + "')"),
                          "props.style.backgroundColor": exprb("if({view.custom.windup}, '" + WARN_BG + "', 'transparent')"),
                          "props.style.borderColor": exprb("if({view.custom.windup}, '" + WARN_B + "', '" + LINE + "')")}
    tooltip(lamp, "Lit while the weapon can't fire (being changed, or out of ammo): the output is stuck at 0 while the controller asks for more")


# ---------------------------------------------------------------- the trend and the plant KPIs
def styled(key, color, width=None, dash=None, fill="", fill_opacity=None, stroke_opacity=None):
    """A chart column with its look in every state (normal, highlighted, selected, muted)."""
    st = {"stroke": {"color": color, "width": width, "dashArray": dash, "opacity": stroke_opacity}, "fill": {"color": fill, "opacity": fill_opacity}}
    return {"key": key, "color": color, "styles": {"normal": st, "highlighted": st, "selected": st, "muted": st}}


def trend_view():
    # TIC-101 over the last two minutes (DemoPlant/TIC101/History, a row a second): PV against SP and
    # its ±2 °C band (a stacked area: the band's bottom unseen, its width shaded), the High limit
    # dashed; OUT in its own strip below, one axis per plot.
    def trend(kind, cols, axis, interp="curveLinear", stack=False):
        return {"visible": True, "type": kind, "series": "loop", "interpolation": interp, "breakLine": True, "stack": stack,
                "radius": 0, "axis": axis, "columns": cols, "baselines": []}

    def axis(name, lo, hi, count):
        return {"name": name, "min": lo, "max": hi, "alignment": "left", "width": 34,
                "label": {"visible": False, "text": "", "offset": 0, "font": {"color": MUTED, "size": 12}},
                "tick": {"color": LINE, "count": count, "label": {"font": {"color": MUTED, "size": 12}, "format": "0"}},
                "grid": {"visible": True, "color": "#2a2e34", "opacity": 1, "dashArray": 0}}
    chart = comp("ia.chart.timeseries", "Loop", {
        "series": [{"name": "loop", "data": []}],
        "plots": [{
            "relativeWeight": 4,
            "trends": [
                trend("area", [styled("BandLo", "transparent", 0, fill="transparent", fill_opacity=0, stroke_opacity=0),
                               styled("BandW", "#8b939c", 0, fill="#8b939c", fill_opacity=0.18, stroke_opacity=0)], "temp", "curveStepAfter", True),
                trend("line", [styled("SP", "#c0c6cd", 1.2, "5 3")], "temp", "curveStepAfter"),
                trend("line", [styled("PV", K1, 2)], "temp")],
            "axes": [axis("temp", 56, 80, 4)],
            "markers": [
                {"visible": True, "type": "line", "axis": "temp", "value": 76,
                 "line": {"color": ALARM, "width": 1, "opacity": 0.9, "dashArray": 4},
                 "label": {"text": "HI 76", "position": "start", "font": {"color": ALARM, "size": 11}}}]
        }, {
            "relativeWeight": 1,
            "trends": [trend("line", [styled("OUT", OUT_C, 1.5)], "out")],
            "axes": [axis("out", 0, 100, 2)],
            "markers": []
        }],
        "title": {"visible": False},
        "timeAxis": {"visible": True, "tickCount": 4, "height": 24, "color": LINE,
                     "tick": {"color": LINE, "label": {"angled": False, "format": "HH:mm:ss", "font": {"color": MUTED, "size": 11}}},
                     "grid": {"visible": False}},
        "timeRange": {"visible": False},
        "enablePanZoom": False,
        "xTrace": {"visible": False},
        "legend": {"visible": False},
        "style": {"backgroundColor": CARD}
    }, {"basis": "150px", "grow": 1}, {"props.series[0].data": tagb("DemoPlant/TIC101/History")})
    legend = flex("Legend", "row", [
        label("L1", "— PV", style={"color": K1, "fontSize": "11px", "marginRight": "10px"}),
        label("L2", "- - SP", style={"color": "#c0c6cd", "fontSize": "11px", "marginRight": "10px"}),
        label("L3", "▮ ±2 °C", style={"color": MUTED, "fontSize": "11px", "marginRight": "10px"}),
        label("L4", "- - HI", style={"color": ALARM, "fontSize": "11px", "marginRight": "10px"}),
        label("L5", "— OUT %", style={"color": OUT_C, "fontSize": "11px"}),
    ], basis="auto", shrink=0, style={"alignItems": "center"})
    root = card("Trend", "TIC-101", "TT-101 · 2 min", None, [chart], extra_style={"margin": "0", "height": "100%"},
                body_style={"padding": "4px 8px"})
    root["children"][0]["children"].append(legend)
    root["meta"]["name"] = "root"
    return view(root, size=(520, 210))


def spark_markers(last):
    # Only the newest point is marked (the theme's colored first, low and high markers are off)
    off = {"shape": "circle", "size": 0, "stroke": {"color": "transparent", "width": 0, "opacity": 0, "dashArray": ""},
           "fill": {"color": "transparent", "opacity": 0}, "style": {"classes": ""}}
    return {"first": off, "low": dict(off, shape="square"), "high": dict(off, shape="square"),
            "last": {"shape": "circle", "size": 4, "stroke": {"color": last, "width": 0.5, "opacity": 1, "dashArray": ""},
                     "fill": {"color": last, "opacity": 1}, "style": {"classes": ""}}}


def kpi_tile(name, title, path, hist, digits, unit, tip_text, sub=None, none_below=None):
    # A KPI: its name, the value (and its unit), a sparkline of the last ten minutes or a line under
    # it; the tooltip names the game value behind it. none_below: a value below it shows "--"
    big_bind = tagb(path, [fmt(digits)])
    if none_below is not None:
        big_bind = tagb(path, [expr("if({value} < %s, '--', numberFormat({value}, '%s'))" % (none_below, digits))])
    big = label(name + "V", "", style={"fontSize": "22px", "color": TEXT}, bind=big_bind)
    unitl = label(name + "U", unit, style={"fontSize": "12px", "color": MUTED, "marginLeft": "4px", "marginTop": "7px"})
    kids = [label(name + "T", title, style={"fontSize": "12px", "color": MUTED}), flex(name + "Row", "row", [big, unitl], basis="30px", shrink=0)]
    if hist:
        kids.append(comp("ia.display.sparkline", name + "Spark", {"points": [], "stroke": "", "color": "#9aa3ad", "width": 1.25,
                                                                   "marker": spark_markers(TEXT), "style": {}},
                         {"basis": "20px", "grow": 1}, {"props.points": tagb(hist, [script("return [r['value'] for r in system.dataset.toPyDataSet(value)][-60:]")])}))
    elif sub is not None:
        kids.append(label(name + "S", "", style={"fontSize": "11px", "color": MUTED}, bind=sub))
    t = flex(name, "column", kids, basis="120px", grow=1, style={
        "backgroundColor": CARD, "border": "1px solid " + LINE, "borderRadius": "4px", "padding": "5px 10px", "margin": "0 0 0 8px",
        "overflow": "hidden"})
    return tooltip(t, tip_text)


def score_tile(name, title, unit, mine, pid, full, tip_text):
    # TIC-101's score: the player's over the last two minutes, and below it "You" against "PID" as
    # two bars on one scale (full: the scale's top, an expression)
    def num(v):
        return "if(%s < 0, '--', numberFormat(%s, '0'))" % (v, v)
    big = label(name + "V", "", style={"fontSize": "22px", "color": TEXT}, bind=exprb(num(mine)))
    unitl = label(name + "U", unit, style={"fontSize": "12px", "color": MUTED, "marginLeft": "4px", "marginTop": "7px"})
    kids = [label(name + "T", title, style={"fontSize": "12px", "color": MUTED}), flex(name + "Row", "row", [big, unitl], basis="30px", shrink=0)]
    for who, v, color in (("You", mine, K1), ("PID", pid, "#9aa3ad")):
        kids.append(flex(name + who, "row", [
            label(name + who + "L", who, basis="26px", style={"fontSize": "11px", "color": MUTED}),
            comp("ia.display.progress", name + who + "B", {"min": 0, "max": 100, "value": 0, "bar": {"color": color}, "track": {"color": "#3a4048"},
                                                           "valueDisplay": {"enabled": False}, "style": {"borderRadius": "1px", "alignSelf": "center", "height": "5px"}},
                 {"basis": "30px", "grow": 1}, {"props.value": exprb("max(0, %s)" % v), "props.max": exprb(full)}),
            label(name + who + "V", "", basis="30px", style={"fontSize": "11px", "color": TEXT, "textAlign": "right"}, bind=exprb(num(v))),
        ], basis="15px", shrink=0, style={"alignItems": "center"}))
    t = flex(name, "column", kids, basis="120px", grow=1, style={
        "backgroundColor": CARD, "border": "1px solid " + LINE, "borderRadius": "4px", "padding": "5px 10px", "margin": "0 0 0 8px",
        "overflow": "hidden"})
    return tooltip(t, tip_text)


KPIS = [
    # name, title, path, history, digits, unit, tooltip, line under it, "--" below
    ("CombatOee", "Combat OEE", "DemoPlant/Kpi/CombatOee", "DemoPlant/Kpi/CombatOeeHistory", "0", "%",
     "Time alive x time moving or firing x hit yield", None, None),
    ("UnitsProduced", "Units Produced", "DemoPlant/Kpi/UnitsProduced", None, "0", "",
     "Monsters killed", exprb("numberFormat({view.custom.upm}, '0.0') + ' a minute'"), None),
    ("ManDowns", "Man Downs", "DemoPlant/Kpi/ManDowns", None, "0", "", "Deaths", None, None),
    ("HitYield", "Hit Yield", "DemoPlant/Kpi/HitYield", None, "0", "%",
     "Damage dealt over damage fired, last 3 minutes",
     exprb("{view.custom.dealt} + ' damage dealt'"), 0),
]


def plant_kpis_view():
    tiles = [score_tile("Iae", "IAE · 2 min", "°C·s", "{view.custom.iae}", "{view.custom.iaePid}",
                        "max(1, max({view.custom.iae}, {view.custom.iaePid}) * 1.1)",
                        "Integral of the absolute error, |SP − PV| over the last 2 minutes: yours against the PID's on its own furnace (lower wins)"),
             score_tile("InTol", "In Tolerance · 2 min", "%", "{view.custom.inTol}", "{view.custom.inTolPid}", "100",
                        "Time within ±2 °C of SP over the last 2 minutes: yours against the PID's")]
    tiles += [kpi_tile(n, t, p, h, d, u, tt, sub=sb, none_below=nb) for n, t, p, h, d, u, tt, sb, nb in KPIS]
    root = flex("root", "column", [flex("Row1", "row", tiles[:3], grow=1, style={"marginBottom": "8px"}),
                                   flex("Row2", "row", tiles[3:], grow=1)], style={"backgroundColor": BG})
    # TIC-101's scores, and the lines under Units Produced and Hit Yield
    custom, pc = custom_tags({"iae": "DemoPlant/TIC101/Iae", "iaePid": "DemoPlant/TIC101/IaePid", "inTol": "DemoPlant/TIC101/InTol",
                              "inTolPid": "DemoPlant/TIC101/InTolPid", "upm": "DemoPlant/Kpi/UnitsPerMin", "dealt": "Featured/DamageDealt"})
    return view(root, custom, pc, size=(400, 210))


# ---------------------------------------------------------------- the featured player
def featured_view():
    def tile(name, title, kids, basis="120px"):
        return flex(name, "column", [label(name + "T", title, style={"fontSize": "12px", "color": MUTED})] + kids,
                    basis=basis, grow=1, style={"backgroundColor": CARD2, "border": "1px solid " + LINE, "borderRadius": "4px",
                                                "padding": "6px 10px", "margin": "4px", "overflow": "hidden"})

    def gauge_tile(name, title, path, unit, sub_bind, maxv=100):
        g = comp("ia.chart.simple-gauge", name + "G", {"value": 0, "minValue": 0, "maxValue": maxv, "startAngle": 180, "endAngle": 360,
                                                      "arc": {"width": 7, "color": "#9aa3ad", "cornerRadius": 0},
                                                      "arcBackground": {"color": "#3a4048", "opacity": 1},
                                                      "label": {"visible": False, "size": 12, "units": "", "color": MUTED, "offsetX": 0, "offsetY": 0},
                                                      "animate": True}, {"basis": "44px", "shrink": 0}, {"props.value": tagb(path)})
        v = flex(name + "VR", "row", [label(name + "V", "", style={"fontSize": "20px"}, bind=tagb(path)),
                                      label(name + "U", unit, style={"fontSize": "11px", "color": MUTED, "marginLeft": "3px", "marginTop": "8px"})],
                 basis="28px", shrink=0)
        col = flex(name + "Col", "column", [v, label(name + "S", "", style={"fontSize": "11px", "color": MUTED}, bind=sub_bind)],
                   grow=1, style={"justifyContent": "flex-end", "marginLeft": "6px"})
        return tile(name, title, [flex(name + "Row", "row", [g, col], grow=1)], basis="116px")

    health = gauge_tile("Health", "Health", "Featured/Health", "%", exprb("if({view.custom.alive}, 'alive', 'dead')"))
    armor = gauge_tile("Armor", "Armor", "Featured/Armor", "%", tagb("Featured/ArmorType"))
    weapon = tile("Weapon", "Weapon · ammo", [
        label("WName", "", style={"fontSize": "17px"}, bind=tagb("Featured/Weapon")),
        label("WAmmo", "", style={"fontSize": "11px", "color": MUTED},
              bind=exprb("if({view.custom.ammoMax} > 0, {view.custom.ammo} + ' / ' + {view.custom.ammoMax}, 'no ammo needed')")),
        comp("ia.display.progress", "WBar", {"min": 0, "max": 200, "value": 0, "bar": {"color": "#9aa3ad"}, "track": {"color": "#3a4048"},
                                             "valueDisplay": {"enabled": False}, "style": {"marginTop": "6px"}},
             {"basis": "6px", "shrink": 0}, {"props.value": exprb("{view.custom.ammo}"), "props.max": exprb("max({view.custom.ammoMax}, 1)")})],
        basis="150px")
    tally = tile("Tally", "Kills", [
        label("TallyV", "", style={"fontSize": "20px"}, bind=exprb("{view.custom.killed} + ' / ' + {view.custom.monsters}")),
        label("TallyS", "", style={"fontSize": "10px", "color": MUTED}, bind=exprb(
            "{view.custom.items} + '/' + {view.custom.itemsTotal} + ' items · ' + {view.custom.secrets} + '/' + {view.custom.secretsTotal} + ' secrets'")),
    ], basis="150px")
    level = tile("Level", "Level · time", [
        label("LevelV", "", style={"fontSize": "17px"}, bind=exprb("if(len({view.custom.map}) > 0, {view.custom.map} + ' ' + {view.custom.levelName}, '--')")),
        label("LevelS", "", style={"fontSize": "11px", "color": MUTED}, bind=exprb(
            mmss("{view.custom.levelTime}") + " + ' in' + if({view.custom.par} > 0, ' · par ' + " + mmss("{view.custom.par}") + ", '')")),
    ], basis="150px")
    # The compass: a dial drawn once, a needle turned by the player's heading (it turns smoothly between the 5 updates a second)
    dial = [{"type": "circle", "cx": 50, "cy": 50, "r": 46, "fill": {"paint": "#1a1d22"}, "stroke": {"paint": "#3a4048", "width": 1.5}}]
    for i in range(0, 360, 30):
        a = math.radians(i)
        r1, r2 = (40, 46) if i % 90 else (36, 46)
        dial.append({"type": "line", "x1": 50 + r1 * math.sin(a), "y1": 50 - r1 * math.cos(a), "x2": 50 + r2 * math.sin(a), "y2": 50 - r2 * math.cos(a),
                     "stroke": {"paint": "#6b737d" if i % 90 else "#aab2bb", "width": 1.5}})
    for t, x, y in (("N", 50, 26), ("E", 76, 54), ("S", 50, 82), ("W", 24, 54)):
        dial.append({"type": "text", "x": x, "y": y, "text": t, "textAnchor": "middle", "fill": {"paint": "#aab2bb" if t != "N" else GAME},
                     "style": {"fontSize": "10px", "fontFamily": FONT, "fontWeight": "600"}})
    needle = [{"type": "polygon", "points": "50,10 55,50 50,56 45,50", "fill": {"paint": GAME}, "stroke": {"paint": GAME, "width": 0.5}},
              {"type": "circle", "cx": 50, "cy": 50, "r": 3.5, "fill": {"paint": "#d7dbe0"}}]
    compass = comp("ia.container.coord", "Compass", {"mode": "percent", "aspectRatio": "1:1", "style": {"overflow": "hidden"}}, {"basis": "64px", "shrink": 0}, children=[
        comp("ia.shapes.svg", "Dial", {"viewBox": "0 0 100 100", "elements": dial}, {"x": 0, "y": 0, "width": 1, "height": 1}),
        comp("ia.shapes.svg", "Needle", {"viewBox": "0 0 100 100", "elements": needle,
                                         "style": {"transition": "transform 0.22s linear", "transformOrigin": "50% 50%"}},
             {"x": 0, "y": 0, "width": 1, "height": 1},
             {"props.style.transform": exprb("'rotate(' + {view.custom.yawSmooth} + 'deg)'")}),
    ])
    heading = tile("Heading", "Heading", [
        flex("HRow", "row", [compass, flex("HCol", "column", [
            label("HV", "", style={"fontSize": "20px"}, bind=exprb("numberFormat({view.custom.yaw}, '000') + '°'")),
            label("HS", "", style={"fontSize": "11px", "color": MUTED}, bind=exprb("numberFormat({view.custom.speed}, '0') + ' u/s'")),
        ], grow=1, style={"justifyContent": "center", "marginLeft": "8px"})], grow=1)], basis="160px")
    # The radar: the live monsters around the player, north up, 1024 map units to the edge
    radar = tile("Radar", "Radar", [
        comp("ia.shapes.svg", "RadarSvg", {"viewBox": "0 0 100 100", "elements": [], "style": {}}, {"basis": "64px", "grow": 1},
             {"props.elements": {"binding": {"type": "expr-struct", "config": {"struct": {
                 "r": "{view.custom.radar}", "h": "{view.custom.yaw}"}, "waitOnAll": False},
                 "transforms": [script("""
import math
els = [{"type": "circle", "cx": 50, "cy": 50, "r": 46, "fill": {"paint": "#1a1d22"}, "stroke": {"paint": "#3a4048", "width": 1}},
       {"type": "circle", "cx": 50, "cy": 50, "r": 23, "fill": {"paint": "none"}, "stroke": {"paint": "#2e333a", "width": 1}},
       {"type": "line", "x1": 50, "y1": 4, "x2": 50, "y2": 96, "stroke": {"paint": "#2e333a", "width": 0.6}},
       {"type": "line", "x1": 4, "y1": 50, "x2": 96, "y2": 50, "stroke": {"paint": "#2e333a", "width": 0.6}}]
h = value.get("h")
if h is not None:
    a = math.radians(float(h))
    els.append({"type": "line", "x1": 50, "y1": 50, "x2": 50 + 40 * math.sin(a), "y2": 50 - 40 * math.cos(a), "stroke": {"paint": "%s", "width": 1.5}})
r = value.get("r")
if r is not None:
    for row in system.dataset.toPyDataSet(r):
        dx, dy = float(row["DX"]), float(row["DY"])
        els.append({"type": "circle", "cx": 50 + dx / 1024.0 * 44, "cy": 50 - dy / 1024.0 * 44, "r": 2.6, "fill": {"paint": "#d9a441"}})
els.append({"type": "circle", "cx": 50, "cy": 50, "r": 3.2, "fill": {"paint": "%s"}})
return els""" % (GAME, TEXT))]}}})], basis="104px")
    tooltip(radar, "Live monsters within 1024 map units, north up")
    body = flex("Tiles", "row", [health, armor, weapon, tally, level, heading, radar], grow=1,
                style={"marginLeft": "-4px", "marginRight": "-4px"})
    root = card("root", "Featured player", "Player 1", "[GameDoom]Featured", [body], extra_style={"margin": "0", "height": "100%"},
                body_style={"padding": "4px 10px"})
    root["children"][0]["children"][1]["propConfig"] = {"props.text": exprb(
        "{view.custom.label} + if({view.custom.kills} > 0 || {view.custom.deaths} > 0, ' · ' + {view.custom.kills} + ' kills · ' + {view.custom.deaths} + if({view.custom.deaths} = 1, ' death', ' deaths'), '')")}
    custom, pc = custom_tags({
        "alive": "Featured/Alive", "ammo": "Featured/Ammo", "ammoMax": "Featured/AmmoMax", "killed": "Featured/MonstersKilled",
        "monsters": "Featured/MonstersTotal", "items": "Featured/Items", "itemsTotal": "Featured/ItemsTotal", "secrets": "Featured/Secrets",
        "secretsTotal": "Featured/SecretsTotal", "levelName": "Featured/LevelName", "map": "Featured/Map", "levelTime": "Featured/LevelTime",
        "par": "Featured/Par", "yaw": "Featured/Yaw", "yawSmooth": "Featured/YawSmooth", "speed": "Featured/Speed", "radar": "Featured/Radar",
        "label": "Featured/Label", "kills": "Featured/Kills", "deaths": "Featured/Deaths"})
    return view(root, custom, pc, size=(926, 150))


# ---------------------------------------------------------------- alarms
def plant_alarms_view():
    table = comp("ia.display.alarmstatustable", "PlantAlarms", {
        "refreshRate": 1000,
        "enableShelve": False,
        "enableDetails": False,
        "toolbar": {"enabled": True, "enableActiveTab": True, "enableShelvedTab": True, "enableFilter": True, "toggleableFilter": False,
                    "enableFilterResults": False, "enablePreFilters": False, "enableConfiguration": False},
        "filters": {"active": {"text": "", "states": {"activeUnacked": True, "activeAcked": True, "clearUnacked": True, "clearAcked": False},
                               "priorities": {"diagnostic": False, "low": True, "medium": True, "high": True, "critical": True},
                               "conditions": {"source": "*DemoPlant*", "displayPath": "", "provider": ""},
                               "results": {"enabled": False, "data": []}},
                    "shelved": {"text": "", "results": {"enabled": False, "data": []}}},
        "dateFormat": "HH:mm:ss",
        "pager": {"enabled": False},
        "columns": {"active": {
            "activeTime": {"enabled": True, "sort": "descending", "width": 84, "strictWidth": True, "order": 0},
            "displayPath": {"enabled": True, "sort": "none", "width": 200, "strictWidth": False, "order": 1},
            "priority": {"enabled": True, "sort": "none", "width": 76, "strictWidth": True, "order": 2},
            "state": {"enabled": True, "sort": "none", "width": 170, "strictWidth": True, "order": 3},
            "source": {"enabled": False, "sort": "none", "width": 200, "strictWidth": False, "order": 4},
            "name": {"enabled": False, "sort": "none", "width": "", "strictWidth": False, "order": 6},
            "eventValue": {"enabled": False, "sort": "none", "width": 90, "strictWidth": True, "order": 5}}},
        "style": {"backgroundColor": CARD, "fontFamily": FONT, "fontSize": "13px"}
    }, {"basis": "100px", "grow": 1})
    # The plant's own log beside the alarms, in plant language (Line/Events, newest first)
    log = comp("ia.display.table", "LineLog", {
        "data": [], "enableHeader": True, "virtualized": False, "selection": {"enableRowSelection": False},
        "columns": [
            {"field": "Time", "visible": True, "render": "date", "dateFormat": "HH:mm:ss", "width": 70, "strictWidth": True,
             "header": {"title": "Time"}, "justify": "left"},
            {"field": "Text", "visible": True, "header": {"title": "Line log"}, "justify": "left"}],
        "pager": {"top": False, "bottom": False},
        "style": {"backgroundColor": CARD, "fontFamily": FONT, "fontSize": "12px", "border": "1px solid " + LINE}
    }, {"basis": "100px", "grow": 1}, {"props.data": tagb("DemoPlant/Line/Events", [script("""
# The newest five, so the table never needs a scrollbar
if value is None or value.getRowCount() <= 5:
    return value
return system.dataset.deleteRows(value, range(5, value.getRowCount()))""")])})
    body = flex("Body", "row", [flex("AlarmsCol", "column", [table], grow=1, basis="58%"),
                                flex("LogCol", "column", [log], grow=1, basis="42%", style={"marginLeft": "10px"})], grow=1)
    root = card("root", "Plant alarms and line log", "", None, [body], extra_style={"margin": "0", "height": "100%"})
    return view(root, size=(926, 360))


# ---------------------------------------------------------------- the game
def game_view():
    # The game itself: the module's kiosk play page in an Inline Frame, 960x600 (the game's 16:10),
    # its game made for this session (session.custom.doomSession) and reattached after a reload
    frame = comp("ia.display.iframe", "Game", {"src": "", "style": {"backgroundColor": "#000000"}},
                 {"basis": "600px", "grow": 1, "shrink": 0},
                 {"props.src": exprb("if(len({session.custom.doomSession}) > 0, '" + PLAY + "' + {session.custom.doomSession}, '')")})
    leds = [led("InLevel", "In Level", "{view.custom.state} = 'level'"), led("Paused", "Paused", "{view.custom.paused}"),
            led("Down", "Player Down", "{view.custom.state} = 'level' && !{view.custom.alive}")]
    root = card("root", "DOOM", "", None, [frame], extra_style={"margin": "0", "height": "100%"}, body_style={"padding": "0"})
    head = root["children"][0]["children"]
    head[1]["propConfig"] = {"props.text": exprb(
        "if(len({view.custom.map}) > 0, {view.custom.map} + ' · ' + {view.custom.levelName} + ' · ' + " + mmss("{view.custom.levelTime}")
        + ", if({view.custom.state} = 'intermission', 'Level complete', 'Click the game to play'))")}
    head.extend(leds)
    custom, pc = custom_tags({"state": "Featured/GameState", "paused": "Featured/Paused", "alive": "Featured/Alive", "map": "Featured/Map",
                              "levelName": "Featured/LevelName", "levelTime": "Featured/LevelTime"})
    return view(root, custom, pc, size=(962, 640))


def game_link_view():
    def write(path, value):
        return onclick("system.tag.writeBlocking(['[%%s]DemoLink/%s' %% self.session.custom.gameProvider], [%s])" % (path, value))

    def button(name, text, path, value, danger=False, basis="auto"):
        style = {"fontFamily": FONT, "fontSize": "13px", "fontWeight": "600", "margin": "4px", "borderRadius": "3px",
                 "backgroundColor": CARD2, "color": TEXT, "border": "1px solid #4a5059"}
        if danger:
            style.update({"backgroundColor": "#3a1416", "border": "1px solid #8a2a2a", "color": "#ffb3ae"})
        return comp("ia.input.button", name, {"text": text, "primary": False, "style": style}, {"basis": basis, "grow": 1},
                    events=write(path, value))

    def section(t):
        return label("Sec", t, style={"fontSize": "11px", "color": MUTED, "letterSpacing": "1px", "textTransform": "uppercase", "marginTop": "6px"})

    trip = button("Trip", "Trip: Windup Furnace", "TripFurnace", "True", danger=True)
    trip["propConfig"] = {
        "props.text": exprb("if({view.custom.trip}, 'Tripped · clears in ' + " + mmss("max(0, secondsBetween(now(1000), {view.custom.tripEnds}))")
                            + ", 'Trip: Windup Furnace')"),
        "props.style.backgroundColor": exprb("if({view.custom.trip}, '" + ALARM + "', '#3a1416')"),
        "props.style.color": exprb("if({view.custom.trip}, '#ffffff', '#ffb3ae')")}
    pause = button("Pause", "Pause", "Pause", "not({view.custom.paused})")
    # Pause writes the opposite of what the game is now
    pause["events"] = onclick("p = self.session.custom.gameProvider\npaused = system.tag.readBlocking(['[%s]DemoLink/Pause' % p])[0].value\n"
                              "system.tag.writeBlocking(['[%s]DemoLink/Pause' % p], [not paused])")
    pause["propConfig"] = {"props.text": exprb("if({view.custom.paused}, 'Resume', 'Pause')")}
    msg_field = comp("ia.input.text-field", "MessageText", {"text": "Kiln 2 is running hot.", "placeholder": "A line on the player's screen",
                                                            "deferUpdates": False,
                                                            "style": {"backgroundColor": BG, "color": TEXT, "border": "1px solid " + LINE,
                                                                      "fontFamily": FONT, "fontSize": "13px", "margin": "4px", "padding": "0 10px"}},
                     {"basis": "200px", "grow": 1})
    send = comp("ia.input.button", "Send", {"text": "Send", "primary": False, "style": {
        "fontFamily": FONT, "fontSize": "13px", "fontWeight": "600", "margin": "4px", "backgroundColor": CARD2, "color": TEXT,
        "border": "1px solid #4a5059", "borderRadius": "3px"}}, {"basis": "110px", "shrink": 0},
        events=onclick("system.tag.writeBlocking(['[%s]DemoLink/Message' % self.session.custom.gameProvider], [self.getSibling('MessageText').props.text])"))
    log_text = ("if(len({view.custom.lastCommand}) = 0, 'No command yet', if(left({view.custom.lastResult}, 2) = 'OK', 'OK ', 'NO ')"
                " + if(isNull({view.custom.lastTime}), '', dateFormat({view.custom.lastTime}, 'HH:mm:ss'))"
                " + '  ' + replace(replace({view.custom.lastResult}, 'OK: ', ''), 'Refused: ', 'refused: ')"
                " + '  · DemoLink/' + {view.custom.lastCommand})")
    log = label("Log", "", basis="18px", style={"fontFamily": MONO, "fontSize": "12px", "color": "#9fbf5a", "marginTop": "12px"}, bind=exprb(log_text))
    log["propConfig"]["props.style.color"] = exprb(
        "if(left({view.custom.lastResult}, 2) = 'OK' || len({view.custom.lastCommand}) = 0, '#9fbf5a', '" + ALARM + "')")
    tooltip(log, bind=exprb(log_text))
    row_h = "44px"
    body = [
        flex("Cols", "row", [
            flex("PlantCol", "column", [section("Plant"), flex("PlantRow", "row", [trip, button("Clear", "Clear", "ClearTrip", "True", basis="110px")],
                                                                basis=row_h, shrink=0)], basis="40%", grow=1),
            flex("GameCol", "column", [section("Game"), flex("GameRow", "row", [
                button("Imps", "Spawn 3 Imps", "SpawnImps", "3"), pause, button("Restart", "Restart Level", "RestartLevel", "True")],
                basis=row_h, shrink=0)], basis="60%", grow=1, style={"marginLeft": "14px"}),
        ], basis="auto", shrink=0),
        section("Message to the player"),
        flex("MsgRow", "row", [msg_field, send], basis=row_h, shrink=0),
        log,
    ]
    root = card("root", "Game link", "", "[GameDoom]DemoLink", body, extra_style={"margin": "0", "height": "100%"})
    root["children"][0]["children"][1]["propConfig"] = {"props.text": exprb(
        "if({view.custom.spawned} > 0, {view.custom.spawned} + if({view.custom.spawned} = 1, ' imp', ' imps') + ' spawned', '')")}
    custom, pc = custom_tags({"trip": "DemoPlant/Trip/Active", "tripEnds": "DemoPlant/Trip/Ends", "lastCommand": "DemoLink/LastCommand",
                              "lastResult": "DemoLink/LastResult", "lastTime": "DemoLink/LastTime", "paused": "Featured/Paused",
                              "spawned": "Featured/Spawned"})
    return view(root, custom, pc, size=(962, 360))


# ---------------------------------------------------------------- the pages
def embed(name, path, basis=None, grow=0, shrink=1, style=None):
    return comp("ia.display.view", name, {"path": path, "useDefaultViewWidth": False, "useDefaultViewHeight": False,
                                          "style": dict({"margin": "5px", "overflow": "hidden"}, **(style or {}))},
                {"basis": basis or "auto", "grow": grow, "shrink": shrink})


LINE_COLORS = {"running": (TEXT, GAME_BG, GAME_DIM), "starting": (TEXT, GAME_BG, GAME_DIM), "idle": (MUTED, "transparent", LINE),
               "tripped": ("#ffb3ae", "#3a1416", ALARM), "waiting": (MUTED, "transparent", LINE)}


def line_chip(c):
    """The process card's badge: the line's state, colored by it (Line/State, Line/StateText)."""
    head = c["children"][0]["children"]
    badge = head[-1]
    text = "'WAITING FOR A PLAYER'"
    for st, t in (("running", "LINE RUNNING"), ("starting", "STARTING UP"), ("idle", "LINE IDLE"), ("tripped", "LINE TRIPPED · MAN DOWN")):
        text = "if({view.custom.line} = '%s', '%s', %s)" % (st, t, text)
    badge["propConfig"] = {"props.text": exprb(text)}
    for i, prop in enumerate(("color", "backgroundColor", "borderColor")):
        e = "'" + LINE_COLORS["waiting"][i] + "'"
        for st, cols in LINE_COLORS.items():
            e = "if({view.custom.line} = '%s', '%s', %s)" % (st, cols[i], e)
        badge["propConfig"]["props.style." + prop] = exprb(e)
    badge["props"]["style"].update({"fontWeight": "600", "letterSpacing": "1px"})
    head[1]["propConfig"] = {"props.text": exprb("{view.custom.lastEvent}")}   # the subtitle: the line's last event
    return c


def wide_view():
    custom, pc = custom_tags({"line": "DemoPlant/Line/State"})
    custom["lastEvent"] = ""
    pc["custom.lastEvent"] = tagb("DemoPlant/Line/Events", [script("""
if value is None or value.getRowCount() == 0:
    return ''
return system.date.format(value.getValueAt(0, 'Time'), 'HH:mm:ss') + '  ' + value.getValueAt(0, 'Text')""")])
    left = flex("Left", "column", [
        embed("GameView", "Demo/Game/Doom", basis="642px", shrink=0),
        embed("GameLinkView", "Demo/GameLink/Doom", grow=1),
    ], basis="974px", shrink=0)
    right = flex("Right", "column", [
        line_chip(card("Process", "Process overview", "", "LINE", [embed("ProcessView", "Demo/Process", grow=1, style={"margin": "0"})],
                       basis="290px", shrink=0, body_style={"padding": "4px 6px"})),
        flex("Mid", "row", [embed("TrendView", "Demo/Trend", grow=1), embed("KpiView", "Demo/PlantKpis", basis="400px", shrink=0)],
             basis="252px", shrink=0),
        embed("FeaturedView", "Demo/Player/Doom", basis="150px", shrink=0),
        embed("AlarmsView", "Demo/PlantAlarms", grow=1),
    ], grow=1)
    return view(flex("root", "row", [left, right], style={"backgroundColor": BG, "padding": "4px"}), custom, pc, size=(1920, 1024))


def overview_view():
    root = flex("root", "column", [embed("HeaderView", "Demo/Header", basis="56px", shrink=0, style={"margin": "0"}),
                                   embed("WideView", "Demo/Wide", grow=1, style={"margin": "0"})],
                style={"backgroundColor": BG, "fontFamily": FONT})
    # The game this session plays: made once, kept by the session, so a reload of the page goes back to it
    root["events"] = {"system": {"onStartup": {"type": "script", "scope": "G", "config": {"script": (
        "\tif not self.session.custom.doomSession:\n"
        "\t\timport java.util.UUID\n"
        "\t\tself.session.custom.doomSession = str(java.util.UUID.randomUUID())")}}}}
    # The toasts: a session message from the gateway tag change script on the featured player's deaths and levels
    root["scripts"] = {"messageHandlers": [{
        "messageType": "gameToast", "pageScope": False, "sessionScope": True, "viewScope": False,
        "script": "\tsystem.perspective.openPopup('gameToast', 'Demo/Toast', params={'title': payload.get('title', ''), 'text': payload.get('text', '')}, position={'right': 18, 'bottom': 18, 'width': 420, 'height': 86}, showCloseIcon=False, draggable=False, resizable=False, modal=False, overlayDismiss=False)"}],
        "customMethods": [], "extensionFunctions": None}
    return view(root, size=(1920, 1080))


def toast_view():
    root = flex("root", "column", [
        label("Title", "", style={"fontSize": "11px", "color": GAME_SOFT, "letterSpacing": "1.5px", "fontWeight": "700"}, bind=exprb("{view.params.title}")),
        label("Text", "", style={"fontSize": "15px", "color": TEXT, "marginTop": "2px", "whiteSpace": "normal", "lineHeight": "19px"},
              grow=1, shrink=1, bind=exprb("{view.params.text}")),
    ], style={"backgroundColor": "#221a1b", "border": "1px solid " + GAME_DIM, "borderLeft": "3px solid " + GAME, "padding": "10px 14px",
              "fontFamily": FONT, "boxShadow": "0 4px 18px rgba(0, 0, 0, 0.55)"})
    v = view(root, custom={"opened": None, "expired": False}, size=(420, 86), params={"title": "", "text": ""})
    v["propConfig"] = {
        "params.title": {"paramDirection": "input", "persistent": True},
        "params.text": {"paramDirection": "input", "persistent": True},
        "custom.opened": exprb("now(0)"),
        # Closes itself 6 s after it opened
        "custom.expired": dict(exprb("secondsBetween({view.custom.opened}, now(1000)) >= 6"), onChange={
            "enabled": None, "script": "\tif currentValue is not None and currentValue.value:\n\t\ttry:\n\t\t\tsystem.perspective.closePopup('gameToast')\n"
                                    "\t\texcept Exception:\n\t\t\tpass   # the page has gone meanwhile"}),
    }
    return v


# ---------------------------------------------------------------- write it
RESOURCE = {"scope": "G", "version": 1, "restricted": False, "overridable": True, "files": [], "attributes": {}}


def write(rel, files):
    d = os.path.join(OUT, *rel.split("/"))
    os.makedirs(d, exist_ok=True)
    r = dict(RESOURCE, files=sorted(files))
    for name, content in files.items():
        with open(os.path.join(d, name), "w", encoding="utf-8", newline="\n") as f:
            f.write(content if isinstance(content, str) else json.dumps(content, indent=2, ensure_ascii=False) + "\n")
    with open(os.path.join(d, "resource.json"), "w", encoding="utf-8", newline="\n") as f:
        f.write(json.dumps(r, indent=2) + "\n")
    return d


def vw(path, v):
    _names.clear()
    write("com.inductiveautomation.perspective/views/" + path, {"view.json": v})


TOAST_SCRIPT = (
    "def onTagChange(initialChange, newValue, previousValue, event, executionCount):\n"
    "\t# The featured player died, or began a level: an ordinary Ignition script reacting to the game\n"
    "\tif initialChange or newValue.value is None or not newValue.value:\n"
    "\t\treturn\n"
    "\tp = \"[" + PROVIDER + "]Featured/\"\n"
    "\tlevel, name, death = [v.value for v in system.tag.readBlocking([p + \"Map\", p + \"LevelName\", p + \"LastDeath\"])]\n"
    "\twhere = u\"%s %s\" % (level or \"\", name or \"\")\n"
    "\tif str(event.tagPath).endswith(\"Deaths\"):\n"
    "\t\tpayload = {\"title\": \"MAN DOWN\", \"text\": u\"%s: killed by %s\" % (where.strip(), death or \"the level\")}\n"
    "\telse:\n"
    "\t\tpayload = {\"title\": \"LEVEL START\", \"text\": where.strip()}\n"
    "\tfor s in system.perspective.getSessionInfo(projectFilter=\"DoomShowcase\"):\n"
    "\t\tsystem.perspective.sendMessage(\"gameToast\", payload, scope=\"session\", sessionId=s.id)\n")


def main():
    if os.path.isdir(OUT):
        shutil.rmtree(OUT)
    os.makedirs(OUT)
    with open(os.path.join(OUT, "project.json"), "w", encoding="utf-8", newline="\n") as f:
        f.write(json.dumps({"title": "DoomShowcase", "description": "Ignition DOOM demo: a plant run by the game, and the game run from Perspective.",
                            "parent": "", "enabled": True, "inheritable": False}, indent=2) + "\n")
    vw("Demo/Overview", overview_view())
    vw("Demo/Header", header())
    vw("Demo/Wide", wide_view())
    vw("Demo/Process", process_view())
    vw("Demo/Trend", trend_view())
    vw("Demo/PlantKpis", plant_kpis_view())
    vw("Demo/Player/Doom", featured_view())
    vw("Demo/PlantAlarms", plant_alarms_view())
    vw("Demo/Game/Doom", game_view())
    vw("Demo/GameLink/Doom", game_link_view())
    vw("Demo/Toast", toast_view())
    # The fans' two animations: spinning, and spinning down to a stop over the 3 s run-down. Four
    # blades, so a turn of 540 degrees ends where a stopped fan is drawn.
    write("com.inductiveautomation.perspective/stylesheet", {"stylesheet.css": (
        "/* Ignition DOOM demo: the fans in the process overview */\n"
        "@keyframes demoFanSpin { from { transform: rotate(0deg); } to { transform: rotate(360deg); } }\n"
        "@keyframes demoFanSpinDown { from { transform: rotate(0deg); } to { transform: rotate(540deg); } }\n")})
    write("com.inductiveautomation.perspective/page-config", {"config.json": {"pages": {
        "/": {"viewPath": "Demo/Overview", "title": "Frag Line A - Overview"},
        "/overview": {"viewPath": "Demo/Overview", "title": "Frag Line A - Overview"}}}})
    write("com.inductiveautomation.perspective/session-props", {"props.json": {
        "custom": {"gameProvider": PROVIDER, "game": "Doom", "doomSession": ""},
        "props": {"theme": "dark"}}})
    d = write("ignition/tag-change/featuredPlayer", {"onTagChange.py": TOAST_SCRIPT})
    p = os.path.join(d, "resource.json")
    r = json.load(open(p, encoding="utf-8"))
    r["attributes"] = {"enabled": True, "paths": ["[" + PROVIDER + "]Featured/Deaths", "[" + PROVIDER + "]Featured/Map"],
                       "changeTypes": ["ValueChange"]}
    with open(p, "w", encoding="utf-8", newline="\n") as f:
        f.write(json.dumps(r, indent=2) + "\n")
    n = sum(len(fs) for _, _, fs in os.walk(OUT))
    print("wrote %s (%d files)" % (OUT, n))


if __name__ == "__main__":
    main()
