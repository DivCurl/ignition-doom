// Copyright (C) 2026 Mike Dillmann (DivCurl)
// GNU General Public License v3 or later; see LICENSE.
//
// The demo build's part of the play page (served only by -showcase.modl, at /system/doom/demo/play.js):
// the plant mirror over the game (TIC-101, the Lead Smelter's loop that the player's fire closes: PV
// and SP on the faceplate's bar, OUT and the PID's figure, WINDUP, the scores; the Windup Furnace,
// heated by the damage they take; and the line's state with the Man Down alarm), and a banner while
// a High plant alarm is active (the gateway pulses the game's own red palette meanwhile). With
// kiosk=1 in the address it is the dashboard's kiosk page: no bar, and a finished game offers a new
// one in place. It reads only the demo module's own state route once a second, and tells the
// gateway that this game is the one on the presenter's screen (the Featured Player panel).
(function () {
  'use strict';
  var BASE = '/system/doom/';
  var q = new URLSearchParams(location.search);
  var kiosk = q.get('kiosk') === '1';
  var session = window.SESSION_ID || '';
  var shown = true;
  try { shown = localStorage.getItem('doom.demoPlant') !== 'off'; } catch (e) { /* private window: on */ }

  var css = ''
    + 'body.kiosk .bar { display: none; }'
    + 'body.kiosk #game-container:focus { outline: none; }'
    + '.demo-mirror { position: absolute; right: 12px; top: 12px; width: 236px; background: rgba(20, 20, 22, .86); border: 1px solid #3a3a3e;'
    + '  border-top: 2px solid #ff4444; border-radius: 3px; padding: 9px 12px; font: 12px "Segoe UI", Arial, sans-serif; color: #c9ced6;'
    + '  z-index: 5; pointer-events: none; }'
    + '.demo-mirror .h { display: flex; justify-content: space-between; align-items: center; letter-spacing: 1.5px; font-size: 11px;'
    + '  color: #d7dbe0; text-transform: uppercase; font-weight: 600; }'
    + '.demo-mirror .chip { font-size: 10px; font-weight: 600; letter-spacing: .8px; color: #e9c9c5; background: #2a1d1e;'
    + '  border: 1px solid #6a3434; border-radius: 3px; padding: 1px 6px; }'
    + '.demo-mirror .what { margin-top: 6px; color: #9aa3ad; font-size: 11px; letter-spacing: .5px; }'
    + '.demo-mirror .row { display: flex; justify-content: space-between; align-items: baseline; margin-top: 1px; }'
    + '.demo-mirror .v { font-size: 24px; color: #e6e9ed; }'
    + '.demo-mirror .v.dev { color: #f0c36a; }'
    + '.demo-mirror .v small { font-size: 12px; color: #9aa3ad; margin-left: 3px; }'
    + '.demo-mirror .sp { font-size: 11px; color: #9aa3ad; }'
    + '.demo-mirror .sp b { font-size: 15px; color: #e6e9ed; font-weight: 400; margin-left: 4px; }'
    + '.demo-mirror svg { display: block; width: 100%; height: 25px; margin-top: 4px; overflow: visible; }'
    + '.demo-mirror .lim { display: flex; justify-content: space-between; align-items: center; margin-top: 5px; font-size: 11px; color: #9aa3ad; }'
    + '.demo-mirror .lim b { color: #d7dbe0; font-weight: 400; }'
    + '.demo-mirror .lamp { font-size: 10px; font-weight: 600; letter-spacing: .8px; color: #5d646d; border: 1px solid #3a3a3e;'
    + '  border-radius: 3px; padding: 1px 6px; }'
    + '.demo-mirror .lamp.on { color: #f0c36a; background: #2b2310; border-color: #8a6a1f; }'
    + '.demo-mirror .w { margin-top: 6px; display: flex; justify-content: space-between; font-size: 11px; color: #9aa3ad; letter-spacing: .5px; }'
    + '.demo-mirror .w b { color: #e6e9ed; font-weight: 400; font-size: 13px; }'
    + '.demo-mirror .w.hot b { color: #ff6b5e; }'
    + '.demo-mirror .line { margin-top: 7px; padding: 3px 6px; border: 1px solid #333338; border-radius: 3px; font-size: 11px; color: #d7dbe0;'
    + '  letter-spacing: .5px; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }'
    + '.demo-mirror .line.tripped { border-color: #c0392b; background: rgba(120, 20, 15, .45); color: #ffb3ae; }'
    + '.demo-mirror .line.idle, .demo-mirror .line.waiting { color: #9aa3ad; }'
    + '.demo-mirror .line .d { display: block; color: #d9a9a4; font-size: 10px; margin-top: 1px; white-space: normal; }'
    + '.demo-mirror .v.hot { color: #ff6b5e; }'
    + '.demo-banner { position: absolute; left: 12px; top: 12px; max-width: 420px; background: rgba(30, 10, 10, .9); border: 1px solid #7a2a22;'
    + '  border-left: 4px solid #e74c3c; padding: 8px 14px; font: 13px "Segoe UI", Arial, sans-serif; color: #f1d2ce; z-index: 5;'
    + '  pointer-events: none; display: none; }'
    + '.demo-banner .t { color: #ff6b5e; font-weight: 700; letter-spacing: 2px; font-size: 12px; }'
    + '.demo-banner .s { margin-top: 2px; color: #f4e6e4; }'
    + '.demo-off .demo-mirror, .demo-off .demo-banner { display: none !important; }';
  var style = document.createElement('style');
  style.textContent = css;
  document.head.appendChild(style);
  if (kiosk) document.body.classList.add('kiosk');

  var stage = document.getElementById('game-container') || document.body;
  var banner = document.createElement('div');
  banner.className = 'demo-banner';
  banner.innerHTML = '<div class="t" id="demoBannerTitle">HIGH ALARM</div><div class="s" id="demoBannerText"></div>';
  var mirror = document.createElement('div');
  mirror.className = 'demo-mirror';
  mirror.style.display = 'none';
  // TIC-101's bar, as on the dashboard's faceplate: 64 to 80 °C, the band shaded, PV a fill, SP a
  // line, the High limit dashed
  var BW = 212, BH = 12, LO = 64, HI = 80;
  var bx = function (v) { return Math.max(0, Math.min(BW, (v - LO) / (HI - LO) * BW)).toFixed(1); };
  var scale = '';
  for (var t = LO; t <= HI; t += 4) {
    scale += '<line x1="' + bx(t) + '" y1="' + BH + '" x2="' + bx(t) + '" y2="' + (BH + 3) + '" stroke="#5d646d"/>'
      + '<text x="' + Math.min(BW - 5, Math.max(5, +bx(t))) + '" y="' + (BH + 12) + '" fill="#8b939c" font-size="9" text-anchor="middle">' + t + '</text>';
  }
  mirror.innerHTML = '<div class="h"><span>Frag Line A</span><span class="chip" id="demoMode">MAN: PLAYER</span></div>'
    + '<div class="what">TIC-101 · LEAD SMELTER</div>'
    + '<div class="row"><div class="v" id="demoV"><span id="demoVal">--</span><small>°C</small></div><div class="sp">SP<b id="demoSp">--</b></div></div>'
    + '<svg viewBox="0 0 ' + BW + ' ' + (BH + 13) + '"><rect x="0" y="0" width="' + BW + '" height="' + BH + '" fill="#15171b" stroke="#2e333a"/>'
    + '<rect id="demoBand" y="0" height="' + BH + '" fill="#8b939c" opacity=".22"/>'
    + '<rect id="demoFill" x="0" y="' + BH * 0.3 + '" height="' + BH * 0.4 + '"/>'
    + '<line x1="' + bx(76) + '" y1="0" x2="' + bx(76) + '" y2="' + BH + '" stroke="#e5484d" stroke-width="1.2" stroke-dasharray="2 2"/>'
    + '<line id="demoSpLine" y1="-3" y2="' + (BH + 3) + '" stroke="#d7dbe0" stroke-width="2"/>' + scale + '</svg>'
    + '<div class="lim"><span id="demoOut">OUT -- · PID --</span><span class="lamp" id="demoLamp">WINDUP</span></div>'
    + '<div class="lim"><span id="demoIae">IAE -- · PID --</span><span id="demoTol">in tol --</span></div>'
    + '<div class="w" id="demoWindup"><span>WINDUP FURNACE · Z3</span><b id="demoWindupV">--</b></div>'
    + '<div class="line" id="demoLineBox">--</div>';
  stage.appendChild(banner);
  stage.appendChild(mirror);

  // [Plant: On] on the bar, before [End Game] (the kiosk page has no bar)
  var links = document.querySelector('.bar-links');
  function label(b) {
    if (b) b.textContent = shown ? '[Plant: On]' : '[Plant: Off]';
    document.body.classList.toggle('demo-off', !shown);
  }
  if (links && !kiosk) {
    var b = document.createElement('a');
    b.href = '#';
    b.id = 'plantLink';
    b.title = 'Frag Line A over the game: the plant mirror, and the banner during a High alarm';
    links.insertBefore(b, document.getElementById('endLink'));
    b.addEventListener('click', function (e) {
      e.preventDefault();
      shown = !shown;
      try { localStorage.setItem('doom.demoPlant', shown ? 'on' : 'off'); } catch (x) { /* not kept */ }
      label(b);
      var c = document.getElementById('game-container');
      if (c) c.focus();
    });
    label(b);
  }

  // The kiosk page: a finished game offers a new one here (no tab to close, no start page to go back to)
  if (kiosk && window.DoomPlay) {
    window.DoomPlay.ended = function (kind) {
      if (document.querySelector('.ended')) return;
      var titles = { quit: 'Game Closed', lost: 'Connection Lost', error: 'Game Error' };
      var ov = document.createElement('div');
      ov.className = 'ended';
      var box = document.createElement('div');
      box.className = 'ended-box';
      var t = document.createElement('div');
      t.className = 'ended-title';
      t.textContent = titles[kind] || 'Game Ended';
      var actions = document.createElement('div');
      actions.className = 'ended-actions';
      var again = document.createElement('button');
      again.textContent = kind === 'lost' ? 'Reload' : 'New Game';
      again.addEventListener('click', function () {
        if (kind === 'lost') { location.reload(); return; }
        var p = new URLSearchParams(location.search);
        p.set('session', uuid4());
        location.replace(location.pathname + '?' + p.toString());
      });
      actions.appendChild(again);
      box.appendChild(t);
      box.appendChild(actions);
      ov.appendChild(box);
      stage.appendChild(ov);
      if (document.pointerLockElement) document.exitPointerLock();
      again.focus();
    };
  }
  function uuid4() {
    return 'xxxxxxxx-xxxx-4xxx-yxxx-xxxxxxxxxxxx'.replace(/[xy]/g, function (c) {
      var r = Math.random() * 16 | 0;
      return (c === 'x' ? r : (r & 3 | 8)).toString(16);
    });
  }

  // This game is the featured player (the dashboard's Featured Player panel, and what the plant follows)
  function claim() {
    fetch(BASE + 'demo/featured?session=' + encodeURIComponent(session), { method: 'POST', credentials: 'same-origin' })
      .catch(function () {});
  }
  claim();
  setInterval(claim, 30000);   // again now and then: another play page may have claimed it meanwhile

  var $ = function (id) { return document.getElementById(id); };
  var LINE = { running: 'LINE RUNNING', starting: 'LINE STARTING UP', idle: 'LINE IDLE', tripped: 'LINE TRIPPED · MAN DOWN',
    waiting: 'WAITING FOR A PLAYER' };

  function draw(s) {
    if (!s || !s.on) {
      mirror.style.display = 'none';
      banner.style.display = 'none';
      return;
    }
    mirror.style.display = '';
    var m = s.mirror || {};
    var a = s.alarm || {};
    if (typeof m.pv !== 'number') return;
    // TIC-101: PV (amber outside the band, red over the High limit), SP, the bar, OUT and the PID's
    // figure, WINDUP, the scores
    var inBand = Math.abs(m.pv - m.sp) <= m.band;
    $('demoVal').textContent = m.pv.toFixed(1);
    $('demoV').className = 'v' + (m.pv > m.hi ? ' hot' : inBand ? '' : ' dev');
    $('demoSp').textContent = m.sp.toFixed(1);
    $('demoMode').textContent = m.mode;
    $('demoBand').setAttribute('x', bx(m.sp - m.band));
    $('demoBand').setAttribute('width', (bx(m.sp + m.band) - bx(m.sp - m.band)).toFixed(1));
    $('demoFill').setAttribute('width', bx(m.pv));
    $('demoFill').setAttribute('fill', inBand ? '#56b6c2' : m.pv > m.hi ? '#ff6b5e' : '#f0c36a');
    $('demoSpLine').setAttribute('x1', bx(m.sp));
    $('demoSpLine').setAttribute('x2', bx(m.sp));
    $('demoOut').innerHTML = 'OUT <b>' + m.out.toFixed(0) + ' %</b> · PID <b>' + m.pid.toFixed(0) + ' %</b>';
    $('demoLamp').className = 'lamp' + (m.windup ? ' on' : '');
    var n = function (v) { return v < 0 ? '--' : v.toFixed(0); };
    $('demoIae').innerHTML = 'IAE <b>' + n(m.iae) + '</b> · PID <b>' + n(m.iaePid) + '</b>';
    $('demoTol').innerHTML = 'in tol <b>' + n(m.inTol) + (m.inTol < 0 ? '' : ' %') + '</b>';
    $('demoWindupV').textContent = m.windupZ3.toFixed(1) + ' °C';
    $('demoWindup').className = 'w' + (m.windupZ3 > m.hi ? ' hot' : '');
    var st = m.line || 'waiting';
    var box = $('demoLineBox');
    box.className = 'line ' + st;
    box.textContent = st === 'idle' && m.lineText ? String(m.lineText).toUpperCase() : (LINE[st] || st.toUpperCase());
    if (st === 'tripped') {
      var d = document.createElement('span');
      d.className = 'd';
      d.textContent = (a.down ? 'Medium · ' + (a.downAcked ? 'acknowledged' : 'unacknowledged') : 'Alarm cleared')
        + (m.downDetail ? ' · ' + m.downDetail : '');
      box.appendChild(d);
    }
    var alarm = a.active && a.high;
    mirror.classList.toggle('alarm', !!alarm);
    // The banner follows the real alarm (Ignition's alarm state): the worst High one
    if (alarm) {
      $('demoBannerTitle').textContent = String(a.priority || 'High').toUpperCase() + ' ALARM';
      $('demoBannerText').textContent = String(a.displayPath || '') + (a.acked ? ' · acknowledged' : '');
      banner.style.display = 'block';
    } else {
      banner.style.display = 'none';
    }
  }

  function tick() {
    fetch(BASE + 'demo/state?session=' + encodeURIComponent(session), { credentials: 'same-origin', cache: 'no-store' })
      .then(function (r) { return r.ok ? r.json() : null; })
      .then(draw)
      .catch(function () { /* the gateway restarting: the next second tries again */ });
  }
  tick();
  setInterval(tick, 1000);
})();
