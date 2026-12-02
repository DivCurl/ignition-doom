// Copyright (C) 2026 Mike Dillmann (DivCurl)
// GNU General Public License v3 or later; see LICENSE.
//
// The play pages' bar and end-of-game overlays. The page sets DOOM_PLAY before this script:
//   { session, wad, pwad, match (its ID, or '' in single player), player (the signed-in
//     player's name, or null) }
// and keeps its own transport (WebSocket or SSE), which calls:
//   DoomPlay.heard()          on every message from the gateway (the connection watchdog)
//   DoomPlay.ended(kind)      when the game ends: 'quit' (the game's own menu), 'stopped' (the
//                             gateway ended it), 'lost' (connection), or undefined (not known)
// The bar's links: [Sound] [Quick Save] (single player) [End Game] or [Leave] (a match) [Back].
// The game opens in a tab of its own ("doom-game"); Back closes it, back to the start page.

(function () {
  'use strict';

  var P = window.DOOM_PLAY || {};
  var START = '/system/doom/';
  var GAME_TAB = 'doom-game';
  var SKILLS = ["I'm Too Young to Die", 'Hey, Not Too Rough', 'Hurt Me Plenty', 'Ultra-Violence', 'Nightmare!'];
  var $ = function (id) { return document.getElementById(id); };
  var container = $('game-container');

  // ---- The game's name in the bar ----

  var wad = String(P.wad || '').toUpperCase();
  var game = (window.WAD_GAMES && WAD_GAMES[wad]) || P.wad || 'DOOM';
  if ($('barGame')) $('barGame').textContent = game;
  if (P.pwad && $('barMod')) $('barMod').textContent = '· Mod: ' + P.pwad;

  // ---- Back to the start page ----

  function backToStart() {
    if (window.name === GAME_TAB && window.opener && !window.opener.closed) {
      try {
        if (typeof window.opener.refresh === 'function') window.opener.refresh();
        if (typeof window.opener.playerRefresh === 'function') window.opener.playerRefresh();
        window.opener.focus();
      } catch (e) { /* another site's page: leave it */ }
      window.close();
      // Still open (the browser refused): go to the start page here instead
      setTimeout(function () { location.href = START; }, 300);
      return;
    }
    location.href = START;
  }
  link('backLink', backToStart);

  function link(id, fn) {
    var a = $(id);
    if (!a) return;
    a.addEventListener('click', function (e) {
      e.preventDefault();
      if (a.classList.contains('off')) return;
      fn(a);
      if (container && !ended) container.focus();
    });
  }

  function flash(text) {
    var f = $('barFlash');
    if (!f) return;
    f.textContent = text;
    clearTimeout(flash.t);
    flash.t = setTimeout(function () { f.textContent = ''; }, 3000);
  }

  // ---- Sound: on or off, remembered in this browser ----

  var soundOff = false;
  try { soundOff = localStorage.getItem('doomSound') === '0'; } catch (e) { /* storage blocked */ }
  function applySound() {
    window._soundOff = soundOff;
    if (window._masterGain) window._masterGain.gain.value = soundOff ? 0 : 0.9;
    if ($('soundLink')) $('soundLink').textContent = soundOff ? '[Sound: Off]' : '[Sound: On]';
  }
  applySound();
  link('soundLink', function () {
    soundOff = !soundOff;
    try { localStorage.setItem('doomSound', soundOff ? '0' : '1'); } catch (e) { /* storage blocked */ }
    // The click is a user gesture: the browser lets the page start its audio now
    if (!soundOff && typeof window.initAudio === 'function') {
      if (!window.audioContext) window.initAudio();
      else if (window.audioContext.state === 'suspended') window.audioContext.resume();
    }
    applySound();
  });

  // ---- The level, the skill and Quick Save (single player) ----

  var player = P.player || null;   // the signed-in player's name, or null (anonymous)
  var levelState = -1;
  function setLevel(s) {
    levelState = s.state;
    player = s.player || null;
    var text = '';
    if (s.state === 3) text = '· Title screen';
    else if (s.level) {
      var title = P.pwad ? '' : (window.wadLevelTitle ? wadLevelTitle(wad, s.level) : '');
      text = '· Level: ' + s.level + (title ? ' (' + title + ')' : '')
        + (s.state === 1 ? ', Intermission' : s.state === 2 ? ', Finale' : '');
    }
    if ($('barLevel')) $('barLevel').textContent = text;
    if ($('barSkill')) $('barSkill').textContent = s.skill >= 0 && s.state !== 3 ? '· ' + SKILLS[s.skill] : '';
    if ($('qsLink')) $('qsLink').classList.toggle('off', s.state !== 0);
  }
  function pollState() {
    if (ended || P.match) return;
    fetch('/system/doom/game/state?session=' + encodeURIComponent(P.session), { cache: 'no-store' })
      .then(function (r) { return r.ok ? r.json() : null; })
      .then(function (s) { if (s) setLevel(s); })
      .catch(function () { /* the watchdog speaks for the connection */ });
  }
  if (!P.match) {
    pollState();
    setInterval(pollState, 2000);
  }

  function post(route) {
    return fetch('/system/doom/' + route, {
      method: 'POST', body: new URLSearchParams({ session: P.session })
    });
  }

  link('qsLink', function () {
    post('game/quicksave').then(function (r) {
      if (r.status === 409) flash("Can't save now: not in a level, or a menu is open");
      else if (!r.ok) flash('Not saved');
    }).catch(function () { flash('Not saved'); });
  });

  // End Game (single player); in a match, Leave (the match goes on without this player)
  var endedByPlayer = false;
  link('endLink', function () {
    if (P.match) {
      var q = 'match=' + encodeURIComponent(P.match) + '&session=' + encodeURIComponent(P.session);
      fetch('/system/doom/match/leave?' + q, { method: 'POST' })
        .catch(function () { /* the gateway notices the page going anyway */ })
        .then(backToStart);
      return;
    }
    if (!confirm(player
      ? 'End this game? Progress since your last save is lost; your saves are kept.'
      : 'End this game? You are playing anonymously: its saves are deleted too.')) return;
    endedByPlayer = true;
    post('game/end').catch(function () { endedByPlayer = false; });
  });

  // ---- The connection watchdog ----

  // The gateway answers the page's pings every 2 s. Nothing for 20 s while the page is shown
  // means the connection is gone (a hidden tab's timers are slowed, so it only counts when shown)
  var lastHeard = Date.now();
  document.addEventListener('visibilitychange', function () {
    if (!document.hidden) lastHeard = Date.now();
  });
  setInterval(function () {
    if (!ended && !document.hidden && Date.now() - lastHeard > 20000) {
      if (typeof window.showGameEnded === 'function') window.showGameEnded('lost');
      else showEnded('lost');
    }
  }, 2000);

  // ---- When the game ends ----

  var ended = false;
  function showEnded(kind) {
    if (ended) return;
    ended = true;
    if (kind === undefined) {
      // Not told why (the SSE fallback): the frame route answers 410 after a quit
      var url = P.match
        ? '/system/doom/match/frame?match=' + encodeURIComponent(P.match) + '&session=' + encodeURIComponent(P.session)
        : '/system/doom/frame?session=' + encodeURIComponent(P.session);
      fetch(url, { cache: 'no-store' })
        .then(function (r) { overlay(r.status === 410 ? 'quit' : 'stopped'); })
        .catch(function () { overlay('lost'); });
      return;
    }
    overlay(kind);
  }

  function savesNote() {
    return player
      ? 'Your saves are on the gateway: load one from the start page, or close this tab.'
      : 'You were playing anonymously, so its saves are gone with it. Close this tab, or go back to the start page.';
  }

  function overlay(kind) {
    var title, text, reload = false, countdown = false;
    if (kind === 'lost') {
      title = 'Connection Lost';
      text = 'The connection to the gateway was lost. Reload to go back in.';
      reload = true;
    } else if (kind === 'error') {
      title = 'Game Error';
      text = 'The game stopped with an error (the gateway log has the details). '
        + (P.match ? 'Close this tab, or go back to the start page.' : savesNote());
    } else if (P.match) {
      title = kind === 'quit' ? 'Game Closed' : 'Match Ended';
      text = kind === 'quit'
        ? 'The game has quit. Close this tab, or go back to the start page.'
        : 'The match has ended. Close this tab, or go back to the start page.';
      countdown = kind === 'quit';
    } else if (kind === 'quit') {
      title = 'Game Closed';
      text = 'The game has quit. ' + savesNote();
      countdown = true;
    } else if (endedByPlayer) {
      title = 'Game Ended';
      text = 'You ended the game. ' + savesNote();
    } else {
      title = 'Game Ended';
      text = 'The gateway ended this game: it sat idle too long, an admin ended it, or another game'
        + ' started in this browser. ' + savesNote();
    }

    var box = el('div', 'ended-box');
    box.appendChild(el('div', 'ended-title', title));
    box.appendChild(el('div', 'ended-text', text));
    var count = el('div', 'ended-count');
    var actions = el('div', 'ended-actions');
    if (reload) actions.appendChild(button('Reload', '', function () { location.reload(); }));
    actions.appendChild(button('Back to the Start Page', reload ? 'alt' : '', backToStart));
    box.appendChild(count);
    box.appendChild(actions);
    var ov = el('div', 'ended');
    ov.setAttribute('role', 'alertdialog');
    ov.setAttribute('aria-label', title);
    ov.appendChild(box);
    (container || document.body).appendChild(ov);
    var first = actions.querySelector('button');
    if (first) first.focus();
    if (document.pointerLockElement) document.exitPointerLock();
    if ($('qsLink')) $('qsLink').classList.add('off');
    if ($('endLink')) $('endLink').classList.add('off');
    if (countdown) closeSoon(count);
    else count.style.display = 'none';
  }

  // After a clean quit: back to the start page in a few seconds (the game tab closes), unless the
  // player chooses to stay
  function closeSoon(note) {
    var left = 5, timer;
    var label = el('span');
    var stay = el('a', '', 'Stay on this page');
    stay.href = '';
    stay.addEventListener('click', function (e) {
      e.preventDefault();
      clearInterval(timer);
      note.style.display = 'none';
    });
    note.appendChild(label);
    note.appendChild(stay);
    var show = function () {
      var closes = window.name === GAME_TAB && window.opener && !window.opener.closed;
      label.textContent = (closes ? 'Closing this tab in ' : 'Back to the start page in ') + left + ' s.';
    };
    show();
    timer = setInterval(function () {
      if (--left > 0) { show(); return; }
      clearInterval(timer);
      backToStart();
    }, 1000);
  }

  function el(tag, cls, text) {
    var e = document.createElement(tag);
    if (cls) e.className = cls;
    if (text) e.textContent = text;
    return e;
  }
  function button(text, cls, fn) {
    var b = el('button', cls, text);
    b.addEventListener('click', fn);
    return b;
  }

  window.DoomPlay = {
    heard: function () { lastHeard = Date.now(); },
    ended: showEnded,
    applySound: applySound
  };
})();
