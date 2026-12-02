// Copyright (C) 2026 Mike Dillmann (DivCurl)
// GNU General Public License v3 or later; see LICENSE.
//
// The start page's Player bar, sign-in dialogs, Saves card and Continue My Game. A player is
// anonymous (their game's saves end with it) or signed in with a name and a password (their
// saves stay on the gateway, for any browser they sign in from). Uses the page's globals:
// esc, WAD_MAPS, WAD_LABELS, openGameTab, GAME_TAB, _takeTab, _optQuery, _playToken, needPlayPassword.

(function () {
  'use strict';

  var BASE = '/system/doom/';
  var SKILLS = ["I'm Too Young to Die", 'Hey, Not Too Rough', 'Hurt Me Plenty', 'Ultra-Violence', 'Nightmare!'];
  var state = null;

  function $(id) { return document.getElementById(id); }

  function el(tag, attrs, children) {
    var e = document.createElement(tag);
    Object.keys(attrs || {}).forEach(function (k) {
      if (k === 'text') e.textContent = attrs[k];
      else if (k.indexOf('on') === 0) e.addEventListener(k.substring(2), attrs[k]);
      else e.setAttribute(k, attrs[k]);
    });
    (children || []).forEach(function (c) { if (c) e.appendChild(typeof c === 'string' ? document.createTextNode(c) : c); });
    return e;
  }

  function post(route, params) {
    var body = new URLSearchParams();
    Object.keys(params || {}).forEach(function (k) { if (params[k] != null) body.append(k, params[k]); });
    return fetch(BASE + route, { method: 'POST', body: body, credentials: 'same-origin' })
      .then(function (r) {
        return r.json().catch(function () { return {}; }).then(function (d) {
          if (!r.ok) { var e = new Error(d.error || ('The gateway answered ' + r.status + '.')); e.data = d; e.status = r.status; throw e; }
          return d;
        });
      });
  }

  function get(route) {
    return fetch(BASE + route, { credentials: 'same-origin', cache: 'no-store' }).then(function (r) {
      return r.json().then(function (d) { if (!r.ok) throw new Error(d.error || 'Error'); return d; });
    });
  }

  // ── Player bar ──────────────────────────────────────────────────────────────

  function keptText(days) { return days > 0 ? days + (days === 1 ? ' day' : ' days') : null; }

  function render() {
    var s = state;
    if (!s) return;
    var who = $('pWho'), btn = $('pSignBtn'), note = $('pNote');
    who.textContent = s.signedIn ? s.name : 'Anonymous';
    who.className = 'who' + (s.signedIn ? ' signed' : '');
    btn.textContent = s.signedIn ? 'Sign Out' : 'Sign In';
    note.innerHTML = '';
    var kept = keptText(s.keptDays);
    if (s.signedIn) {
      note.appendChild(document.createTextNode('Signed in as '));
      note.appendChild(el('b', { text: s.name }));
      note.appendChild(document.createTextNode(' (' + s.saves + (s.saves === 1 ? ' save' : ' saves') + '): your saves are kept on the gateway '
        + (kept ? 'until ' + kept + ' after you last play' : 'for good')
        + '. Sign in with the same name and password in any browser to play them there.'));
      if (s.savesDeleted > 0 && s.saves === 0) {
        note.appendChild(document.createTextNode(' Your earlier saves were deleted after ' + s.savesDeletedDays + ' days without play.'));
      }
    } else {
      note.appendChild(document.createTextNode('Playing anonymously: your game and its saves end when it does (End Game, a new game, or '
        + s.idleMinutes + ' minutes idle). '));
      note.appendChild(el('b', { text: 'Sign in' }));
      note.appendChild(document.createTextNode(' to keep your saves on the gateway and play them from any browser.'));
    }
    var cont = $('spContinue');
    if (s.game) {
      cont.disabled = false;
      cont.title = 'Back to your game: ' + (WAD_LABELS[s.game.wad] || s.game.wad) + (s.game.level ? ', ' + s.game.level : '');
    } else if (s.signedIn && s.saves > 0) {
      cont.disabled = false;
      cont.title = 'No game running: loads your newest save';
    } else {
      cont.disabled = true;
      cont.title = s.signedIn ? 'No game running and no saves yet' : 'No game running. Sign in to keep saves';
    }
    $('savesCard').hidden = !s.signedIn;
    if (s.signedIn) loadSaves();
  }

  function refreshState() {
    return get('player/state').then(function (s) { state = s; render(); })
      .catch(function () { /* the next refresh */ });
  }

  // ── Opening a game ──────────────────────────────────────────────────────────

  function playUrl(session, wad, pwad) {
    var u = BASE + 'play?session=' + encodeURIComponent(session) + '&wad=' + encodeURIComponent(wad);
    if (pwad) u += '&pwad=' + encodeURIComponent(pwad);
    return u;
  }

  /**
   * Loads a save in the game tab. The tab is opened during the click (pop-up blockers allow only
   * that), blank, and sent to the game once the gateway has started it.
   */
  function loadSave(save, btn) {
    if (needPlayPassword(function () { loadSave(save, btn); }, true)) return;
    var tab = _takeTab() || window.open('', GAME_TAB);   // _takeTab: the play password's click opened it
    if (btn) btn.disabled = true;
    var params = { game: save.game, slot: save.slot, auth: _playToken };
    _optQuery('sp').split('&').forEach(function (kv) { if (kv) { var p = kv.split('='); params[p[0]] = p[1]; } });
    post('player/load', params).then(function (d) {
      var url = playUrl(d.session, d.wad, d.pwad);
      if (tab) tab.location.href = url; else location.href = url;
      setTimeout(function () { if (window.refresh) window.refresh(); refreshState(); }, 1500);
    }).catch(function (e) {
      if (tab && tab.location.href === 'about:blank') tab.close();
      if (e.data && e.data.needPassword) { _playToken = null; needPlayPassword(function () { loadSave(save, btn); }, true); return; }
      $('savesNote').textContent = e.message;
    }).then(function () { if (btn) btn.disabled = false; });
  }

  function continueGame() {
    var s = state;
    if (!s) return;
    if (s.game) { openGameTab(playUrl(s.game.session, s.game.wad, s.game.pwad)); return; }
    if (s.signedIn && savesList.length > 0) loadSave(savesList[0], $('spContinue'));
  }

  // ── Saves card ──────────────────────────────────────────────────────────────

  var savesList = [];

  function levelTitle(save) {
    var maps = WAD_MAPS[save.wad];
    if (!maps || save.pwad) return save.level;   // a mod's maps have their own names
    var key = /^E(\d)M(\d)$/.exec(save.level), v = key ? key[1] + ',' + key[2] : null;
    var mp = /^MAP(\d+)$/.exec(save.level);
    if (mp) v = String(parseInt(mp[1], 10));
    for (var i = 0; i < maps.length; i++) {
      if (maps[i].v === v) {
        var parts = maps[i].l.split(' — ');
        return parts.length > 1 ? parts[0] + ' (' + parts[1] + ')' : maps[i].l;
      }
    }
    return save.level;
  }

  function when(t, now) {
    var mins = Math.max(0, Math.round((now - t) / 60000)), ago;
    if (mins < 1) ago = 'Just now';
    else if (mins < 60) ago = mins + ' min ago';
    else if (mins < 24 * 60) ago = Math.round(mins / 60) + ' h ago';
    else if (mins < 48 * 60) ago = 'Yesterday';
    else ago = Math.round(mins / (24 * 60)) + ' days ago';
    var d = new Date(t);
    return ago + ' · ' + d.toLocaleDateString(undefined, { month: 'short', day: 'numeric' }) + ', '
      + d.toLocaleTimeString(undefined, { hour: 'numeric', minute: '2-digit' });
  }

  function saveCard(save, now) {
    var pic = save.picture
      ? el('img', { src: BASE + 'player/picture?game=' + encodeURIComponent(save.game) + '&slot=' + save.slot + '&t=' + save.time, alt: '' })
      : el('div', { 'class': 'nopic' });
    var load = el('button', { 'class': 'btn', text: 'Load' });
    load.addEventListener('click', function () { loadSave(save, load); });
    var del = el('button', { 'class': 'o-small-btn', text: 'Delete' });
    var armed = null;
    del.addEventListener('click', function () {
      if (!armed) {
        del.textContent = 'Sure?'; del.classList.add('confirm');
        deleteArmed++;
        armed = setTimeout(function () { armed = null; deleteArmed--; del.textContent = 'Delete'; del.classList.remove('confirm'); }, 4000);
        return;
      }
      clearTimeout(armed); armed = null; deleteArmed--;
      post('player/deletesave', { game: save.game, slot: save.slot })
        .then(function () { refreshState(); })
        .catch(function (e) { $('savesNote').textContent = e.message; });
    });
    var game = (WAD_LABELS[save.wad] || save.wad) + (save.pwad ? ' + ' + save.pwad : '') + ' · ' + (SKILLS[save.skill] || '');
    return el('div', { 'class': 'save' }, [
      pic,
      el('div', { 'class': 'save-text' }, [
        el('div', { 'class': 'save-name', text: 'Slot ' + (save.slot + 1) + (save.name ? ' · ' + save.name : '') }),
        el('div', { 'class': 'save-level', text: levelTitle(save) }),
        el('div', { 'class': 'save-game', text: game }),
        el('div', { 'class': 'save-when', text: when(save.time, now) })
      ]),
      el('div', { 'class': 'save-actions' }, [load, del])
    ]);
  }

  // A Delete waiting for its second click: the grid isn't rebuilt under it
  var deleteArmed = 0;

  function loadSaves() {
    get('player/saves').then(function (d) {
      if (deleteArmed > 0) return;
      savesList = d.saves || [];
      var grid = $('savesGrid');
      grid.innerHTML = '';
      savesList.forEach(function (s) { grid.appendChild(saveCard(s, d.now)); });
      var kept = keptText(d.keptDays), n = savesList.length;
      $('savesNote').textContent = n === 0
        ? 'No saves yet. Save in the game (F2, or Quick Save on the play bar) and they show here.'
        : n + (n === 1 ? ' save' : ' saves') + ', newest first, each with the picture from the moment it was made. DOOM keeps six save slots per game. '
          + 'Load starts a game from the save (it ends the game you have running). Your saves are kept on the gateway '
          + (kept ? 'until ' + kept + ' after you last play' : 'for good') + ', for any browser you sign in from.';
    }).catch(function () { /* the next refresh */ });
  }

  // ── Sign in ─────────────────────────────────────────────────────────────────

  function openModal(content) {
    var box = $('playerBox');
    box.innerHTML = '';
    box.appendChild(content);
    $('playerModal').classList.add('visible');
    var first = box.querySelector('input');
    if (first) setTimeout(function () { first.focus(); }, 50);
  }

  function closeModal() { $('playerModal').classList.remove('visible'); }

  function field(label, input, hint) {
    return el('div', { 'class': 'field' }, [el('label', { text: label }), input, hint ? el('div', { 'class': 'o-hint', text: hint }) : null]);
  }

  function signInDialog(name) {
    var n = el('input', { 'class': 'o-input', type: 'text', maxlength: '15', autocomplete: 'username', spellcheck: 'false', placeholder: 'Your name' });
    n.value = name || '';
    var pw = el('input', { 'class': 'o-input', type: 'password', maxlength: '128', autocomplete: 'current-password' });
    var msg = el('div', { 'class': 'o-msg' });
    function submit() {
      msg.textContent = 'Checking…'; msg.className = 'o-msg ok';
      post('player/signin', { name: n.value, password: pw.value, auth: _playToken }).then(function (d) {
        if (d['new']) { newPlayerDialog(n.value, pw.value, d); return; }
        closeModal(); refreshState(); if (window.refresh) window.refresh();
      }).catch(function (e) {
        if (e.data && e.data.needPassword) { closeModal(); _playToken = null; needPlayPassword(function () { signInDialog(n.value); }); return; }
        msg.textContent = e.message; msg.className = 'o-msg';
      });
    }
    [n, pw].forEach(function (i) { i.addEventListener('keydown', function (ev) { if (ev.key === 'Enter') submit(); if (ev.key === 'Escape') closeModal(); }); });
    openModal(el('div', {}, [
      el('div', { 'class': 'auth-title', text: 'Sign In' }),
      el('div', { 'class': 'o-text', text: 'Sign in to keep your saves on the gateway and play them from any browser. A name and password you haven\'t used before make a new player.' }),
      field('Name', n),
      field('Password', pw, 'At least 6 characters. Use one just for this gateway: it guards your saves, and can\'t be recovered (a forgotten password means a new player).'),
      msg,
      el('div', { 'class': 'o-actions' }, [
        el('button', { 'class': 'btn o-btn', text: 'Sign In', onclick: submit }),
        el('button', { 'class': 'o-link', text: 'Cancel', onclick: closeModal })
      ])
    ]));
  }

  function newPlayerDialog(name, password, d) {
    var keep = el('input', { type: 'checkbox' });
    keep.checked = true;
    var msg = el('div', { 'class': 'o-msg' });
    var keepRow = d.anonGame
      ? el('label', { 'class': 'o-check' }, [keep, document.createTextNode(d.anonSaves > 0
          ? ' Keep the ' + d.anonSaves + (d.anonSaves === 1 ? ' save' : ' saves') + ' of the game you\'re playing now'
          : ' Make the game you\'re playing now yours (its saves go to you)')])
      : null;
    function create() {
      msg.textContent = 'Creating…'; msg.className = 'o-msg ok';
      post('player/signin', { name: name, password: password, create: 1, keep: keep.checked && d.anonGame ? 1 : 0, auth: _playToken })
        .then(function () { closeModal(); refreshState(); if (window.refresh) window.refresh(); })
        .catch(function (e) { msg.textContent = e.message; msg.className = 'o-msg'; });
    }
    openModal(el('div', {}, [
      el('div', { 'class': 'auth-title', text: 'New Player' }),
      el('div', { 'class': 'o-text' }, [document.createTextNode('No player named '), el('span', { 'class': 'p-who', text: d.name }),
        document.createTextNode(' has that password on this gateway yet.')]),
      el('div', { 'class': 'o-text', text: 'If you\'ve played as ' + d.name + ' before, go back and check the password: a different password makes a different player, with no saves.' }),
      keepRow,
      msg,
      el('div', { 'class': 'o-actions' }, [
        el('button', { 'class': 'btn o-btn', text: 'Create Player', onclick: create }),
        el('button', { 'class': 'o-link', text: 'Back', onclick: function () { signInDialog(name); } })
      ])
    ]));
  }

  function signOut() {
    post('player/signout', {}).then(function () { refreshState(); if (window.refresh) window.refresh(); })
      .catch(function () { refreshState(); });
  }

  // ── Wiring ──────────────────────────────────────────────────────────────────

  $('pSignBtn').addEventListener('click', function () { if (state && state.signedIn) signOut(); else signInDialog(''); });
  $('spContinue').addEventListener('click', continueGame);
  $('playerModal').addEventListener('click', function (e) { if (e.target === $('playerModal')) closeModal(); });
  window.playerRefresh = refreshState;
  refreshState();
  setInterval(refreshState, 10000);
})();
