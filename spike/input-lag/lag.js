// Copyright (C) 2026 Mike Dillmann (DivCurl)
// GNU General Public License v3 or later; see LICENSE.
//
// The input lag test: an init script for InputLag.java, run on the play page before its own
// scripts. It measures how long a mouse turn takes to show, in three legs:
//   send     the mousemove event to the page sending "m:..." over the WebSocket (mouse.js sends
//            once per display refresh)
//   wire     the event to the first frame on the gateway's frame stream whose view has turned
//            (a second copy of the stream, read here with fetch: the bytes as they arrive)
//   shown    the event to the page's own <img> holding that turned frame (what the next paint
//            puts on screen)
// Headless Chrome has no real display: requestAnimationFrame fires on a grid of LAG_HZ refreshes
// a second (240 if unset), and pointer lock is faked so mouse.js takes the synthetic moves.
//
// doomLag({samples}) (once the game is in a level) leaves its result in window.doomLagResult.
(function () {
  'use strict';
  const HZ = window.LAG_HZ || 240, PERIOD = 1000 / HZ;

  // ---- The display: requestAnimationFrame on a HZ grid ----
  let callbacks = [], nextAt = 0, scheduled = false;
  const channel = new MessageChannel();
  channel.port1.onmessage = () => { scheduled = false; pump(); };
  const schedule = () => { if (!scheduled) { scheduled = true; channel.port2.postMessage(0); } };
  function pump() {
    const now = performance.now();
    if (!nextAt) nextAt = now;
    if (now < nextAt) { schedule(); return; }
    while (nextAt <= now) nextAt += PERIOD;
    const due = callbacks;
    callbacks = [];
    for (const f of due) { try { f(now); } catch (e) { console.error(e); } }
    if (callbacks.length) schedule();
  }
  window.requestAnimationFrame = (f) => { callbacks.push(f); schedule(); return 1; };
  window.cancelAnimationFrame = () => {};

  // ---- Pointer lock, faked: mouse.js takes moves only while the game holds the mouse ----
  Object.defineProperty(Document.prototype, 'pointerLockElement', {
    configurable: true,
    get() { return window.__lagLocked ? document.getElementById('game-container') : null; },
  });

  // ---- When "m:" leaves for the gateway ----
  let lastMouseSend = 0;
  const origSend = WebSocket.prototype.send;
  WebSocket.prototype.send = function (d) {
    if (typeof d === 'string' && d.startsWith('m:')) lastMouseSend = performance.now();
    return origSend.call(this, d);
  };

  // ---- A frame's signature: the 3D view (640x336 of 640x400) shrunk to 64x32 grays ----
  const SW = 64, SH = 32;
  const sigCanvas = document.createElement('canvas');
  sigCanvas.width = SW; sigCanvas.height = SH;
  const sigCtx = sigCanvas.getContext('2d', { willReadFrequently: true });
  function signature(src, w, h) {
    sigCtx.drawImage(src, 0, 0, w, Math.round(h * 336 / 400), 0, 0, SW, SH);
    const d = sigCtx.getImageData(0, 0, SW, SH).data, s = new Uint8Array(SW * SH);
    for (let i = 0; i < s.length; i++) s[i] = (d[i * 4] * 3 + d[i * 4 + 1] * 6 + d[i * 4 + 2]) / 10;
    return s;
  }
  function diff(a, b) {
    if (!a || !b) return 0;
    let t = 0;
    for (let i = 0; i < a.length; i++) t += Math.abs(a[i] - b[i]);
    return t / a.length;
  }
  function imgSig() {
    const img = document.getElementById('frame');
    if (!img || !img.naturalWidth) return null;
    return signature(img, img.naturalWidth, img.naturalHeight);
  }

  // ---- The frame stream, read part by part as it arrives ----
  const wire = [];            // {t, sig} in arrival order, decoded
  let wireWaiters = [];
  const enc = new TextDecoder();
  function indexOf(buf, seq, from) {
    outer: for (let i = from; i <= buf.length - seq.length; i++) {
      for (let j = 0; j < seq.length; j++) if (buf[i + j] !== seq[j]) continue outer;
      return i;
    }
    return -1;
  }
  const CRLF2 = [13, 10, 13, 10];
  const BOUNDARY = Array.from('\r\n--DOOM_FRAME', (c) => c.charCodeAt(0));
  let decodeChain = Promise.resolve();
  async function readStream() {
    // A match player's stream is the match's (this player's view), a single player's the game's
    const url = typeof window.MATCH_ID === 'string'
      ? '/system/doom/match/frame/stream?match=' + encodeURIComponent(window.MATCH_ID) + '&session=' + encodeURIComponent(window.SESSION_ID)
      : '/system/doom/frame/stream?session=' + encodeURIComponent(window.SESSION_ID);
    const r = await fetch(url, { cache: 'no-store' });
    const reader = r.body.getReader();
    let buf = new Uint8Array(0);
    for (;;) {
      const { value, done } = await reader.read();
      if (done) return;
      const t = performance.now();
      const nb = new Uint8Array(buf.length + value.length);
      nb.set(buf); nb.set(value, buf.length); buf = nb;
      for (;;) {
        const he = indexOf(buf, CRLF2, 0);
        if (he < 0) break;
        // A part ends at its Content-Length when it has one, else at the next boundary
        const m = /Content-Length: (\d+)/.exec(enc.decode(buf.subarray(0, he)));
        let part;
        if (m) {
          const len = +m[1];
          if (buf.length < he + 4 + len + 2) break;
          part = buf.slice(he + 4, he + 4 + len);
          buf = buf.slice(he + 4 + len + 2);
        } else {
          const end = indexOf(buf, BOUNDARY, he + 4);
          if (end < 0) break;
          part = buf.slice(he + 4, end);
          buf = buf.slice(end + 2);   // from the delimiter "--DOOM_FRAME"
        }
        decodeChain = decodeChain.then(async () => {
          const bmp = await createImageBitmap(new Blob([part]));
          const f = { t, sig: signature(bmp, bmp.width, bmp.height) };
          bmp.close();
          wire.push(f);
          if (wire.length > 400) wire.splice(0, 200);
          const ws = wireWaiters; wireWaiters = [];
          ws.forEach((w) => w(f));
        }).catch(() => {});
      }
    }
  }

  const wait = (ms) => new Promise((r) => setTimeout(r, ms));
  const nextWire = () => new Promise((r) => wireWaiters.push(r));
  const pct = (a, p) => { const b = a.slice().sort((x, y) => x - y); return b.length ? b[Math.min(b.length - 1, Math.floor(b.length * p))] : NaN; };
  const round = (v) => Math.round(v * 10) / 10;
  const stats = (a) => ({ n: a.length, median: round(pct(a, 0.5)), p95: round(pct(a, 0.95)), min: round(pct(a, 0)), max: round(pct(a, 1)) });

  // Polls the page's <img> until its view differs from ref (a busy loop over a message channel,
  // only while waiting), resolving with the time it changed
  function imgChange(ref, threshold, timeout) {
    return new Promise((resolve) => {
      const ch = new MessageChannel(), start = performance.now();
      ch.port1.onmessage = () => {
        const now = performance.now();
        if (diff(imgSig(), ref) > threshold) { resolve(now); return; }
        if (now - start > timeout) { resolve(NaN); return; }
        ch.port2.postMessage(0);
      };
      ch.port2.postMessage(0);
    });
  }

  window.doomLag = async function (opts) {
    opts = opts || {};
    const N = opts.samples || 60, DX = opts.dx || 400;
    const result = window.doomLagResult = { hz: HZ, running: true };
    try {
      if (!window.__lagStreaming) {   // once a page: a match measures each player in rounds
        window.__lagStreaming = true;
        readStream().catch((e) => { result.streamError = String(e); window.__lagStreaming = false; });
      }
      while (wire.length < 20) await wait(50);
      // Idle noise: frames 1 s apart with nobody touching anything
      const idle = [];
      const s0 = wire[wire.length - 1].sig;
      await wait(1000);
      for (const f of wire.slice(-30)) idle.push(diff(f.sig, s0));
      const noise = Math.max(...idle);
      const threshold = Math.max(4, noise * 3);
      result.idleNoise = round(noise); result.threshold = round(threshold);

      // Frame pacing on the wire over 2 s
      const tPace = performance.now();
      await wait(2000);
      const paced = wire.filter((f) => f.t >= tPace);
      const gaps = [];
      for (let i = 1; i < paced.length; i++) gaps.push(paced[i].t - paced[i - 1].t);
      result.pacing = { fps: round(paced.length / 2), gap: stats(gaps) };

      window.__lagLocked = true;
      const send = [], wireLag = [], shown = [], paint = [], misses = [];
      let dir = 1;
      for (let i = 0; i < N + 3; i++) {
        await wait(150 + Math.random() * 200);   // still, and a random phase against the tics
        const refWire = wire[wire.length - 1].sig, refImg = imgSig();
        const sentBefore = lastMouseSend;
        const tIn = performance.now();
        document.dispatchEvent(new MouseEvent('mousemove', { bubbles: true, movementX: dir * DX, movementY: 0 }));
        dir = -dir;
        const shownP = imgChange(refImg, threshold, 1500);
        let tWire = NaN;
        const deadline = tIn + 1500;
        // Frames already decoded after the event, then new ones
        for (const f of wire) if (f.t > tIn && diff(f.sig, refWire) > threshold) { tWire = f.t; break; }
        while (isNaN(tWire) && performance.now() < deadline) {
          const f = await Promise.race([nextWire(), wait(200).then(() => null)]);
          if (f && f.t > tIn && diff(f.sig, refWire) > threshold) tWire = f.t;
        }
        const tShown = await shownP;
        if (i < 3) continue;   // warming up
        if (isNaN(tWire) || isNaN(tShown) || lastMouseSend === sentBefore) { misses.push((isNaN(tWire) ? 'w' : '') + (isNaN(tShown) ? 's' : '') + (lastMouseSend === sentBefore ? 'm' : '')); continue; }
        send.push(lastMouseSend - tIn);
        wireLag.push(tWire - tIn);
        shown.push(tShown - tIn);
        paint.push(tShown - tWire);
      }
      window.__lagLocked = false;
      Object.assign(result, { send: stats(send), wire: stats(wireLag), shown: stats(shown), wireToShown: stats(paint), misses: misses.length, missWhy: misses.join(' '), raw: { wire: wireLag.map(round), shown: shown.map(round) } });
    } catch (e) {
      result.error = String(e && e.stack || e);
    }
    result.running = false;
    return result;
  };
})();
