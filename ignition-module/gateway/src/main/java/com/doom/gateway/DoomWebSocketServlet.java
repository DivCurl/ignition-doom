/*
 * Copyright (C) 2026 Mike Dillmann (DivCurl)
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.doom.gateway;

import com.doom.common.MusicStateDTO;
import com.doom.common.SoundEventDTO;
import org.eclipse.jetty.ee10.websocket.server.JettyWebSocketServlet;
import org.eclipse.jetty.ee10.websocket.server.JettyWebSocketServletFactory;
import org.eclipse.jetty.websocket.api.Callback;
import org.eclipse.jetty.websocket.api.Session;
import org.eclipse.jetty.websocket.api.annotations.OnWebSocketClose;
import org.eclipse.jetty.websocket.api.annotations.OnWebSocketError;
import org.eclipse.jetty.websocket.api.annotations.OnWebSocketMessage;
import org.eclipse.jetty.websocket.api.annotations.OnWebSocketOpen;
import org.eclipse.jetty.websocket.api.annotations.WebSocket;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;

import java.io.IOException;
import java.time.Duration;
import java.util.HashSet;
import java.util.Set;

/**
 * WebSocket endpoint for DOOM input + audio events.
 *
 * Single-player:  ws://.../system/doom-ws?session=UUID
 * Deathmatch:     ws://.../system/doom-ws?match=MATCH_ID&session=SESSION_ID
 *
 * Protocol:
 *   Client→Server  "87,65"          — comma-separated pressed keycodes (empty = no keys)
 *   Client→Server  "ping:1234"      — RTT probe; server echoes "pong:1234"
 *
 *   Server→Client  "pong:1234"      — RTT echo
 *   Server→Client  "sound:[{...}]"  — sound events JSON array
 *   Server→Client  "music:{...}"    — music state change JSON
 *
 * Registration note:
 *   Ignition's addServlet() wraps requests in HttpServletRequestWrapper. Jetty 12's
 *   JettyWebSocketServerContainer.upgrade() needs the raw ServletApiRequest to access
 *   the underlying HTTP channel. We override service() to unwrap before delegating.
 *
 *   We also explicitly call JettyWebSocketServletContainerInitializer.configure() in
 *   init() to ensure the WebSocket container is installed in Ignition's context before
 *   super.init() runs, providing a second chance if ensureContainer() alone isn't enough.
 */
public class DoomWebSocketServlet extends JettyWebSocketServlet {

    private static final Logger logger = LoggerFactory.getLogger("DOOM.WebSocket");

    @Override
    public void init() throws ServletException {
        super.init();
        logger.info("DOOM WS: init() complete — servlet ready");
    }

    /**
     * Unwrap Ignition's HttpServletRequestWrapper before delegating to Jetty's WebSocket
     * upgrade logic. JettyWebSocketServerContainer.upgrade() calls
     * ServletContextRequest.getServletContextRequest(req), which needs to reach the raw
     * ServletApiRequest to locate the underlying HTTP channel. If the wrapper is opaque to
     * Jetty's unwrapping logic, the upgrade silently falls through to normal HTTP handling.
     */
    @Override
    protected void service(HttpServletRequest req, HttpServletResponse resp)
            throws IOException, ServletException {
        // Unwrap Ignition's HttpServletRequestWrapper so Jetty's WebSocket upgrade
        // logic can reach the underlying ServletApiRequest and its HTTP channel.
        HttpServletRequest unwrapped = req;
        while (unwrapped instanceof HttpServletRequestWrapper) {
            unwrapped = (HttpServletRequest) ((HttpServletRequestWrapper) unwrapped).getRequest();
        }
        super.service(unwrapped, resp);
    }

    @Override
    protected void configure(JettyWebSocketServletFactory factory) {
        logger.info("DOOM WS: configure() — WebSocket factory ready");
        factory.setIdleTimeout(Duration.ofSeconds(120));
        factory.setCreator((req, resp) -> {
            String sessionId = req.getHttpServletRequest().getParameter("session");
            String matchId   = req.getHttpServletRequest().getParameter("match");
            // A game or player belongs to the browser that started or joined it (BrowserId)
            // Only this gateway's pages, and only for a game or match player that exists and is
            // this browser's: the socket steers the game and hears its sounds
            String browser = BrowserId.peek(req.getHttpServletRequest());
            SessionManager sm = GatewayHook.getSessionManager();
            try {
                if (sm == null || sessionId == null || browser == null
                        || !DoomInputServlet.isSameOrigin(req.getHttpServletRequest())) {
                    resp.sendForbidden("Not from this gateway's game page");
                    return null;
                }
                if (matchId != null) {
                    MatchSession m = sm.getMatch(matchId);
                    if (m == null || !m.isPlayersBrowser(sessionId, browser)) {
                        resp.sendForbidden("No such player in this browser");
                        return null;
                    }
                } else {
                    DoomSession s = sm.get(sessionId);
                    if (s == null || !s.ownedBy(browser)) {
                        resp.sendForbidden("No such game in this browser");
                        return null;
                    }
                }
            } catch (java.io.IOException e) {
                return null;
            }
            return new DoomWebSocketHandler(sessionId, matchId, browser);
        });
    }

    // ── WebSocket handler ─────────────────────────────────────────────────────

    @WebSocket
    public static class DoomWebSocketHandler {

        private static final Logger log = LoggerFactory.getLogger("DOOM.WebSocket.Handler");

        private final String sessionId;
        private final String matchId;
        /** The browser that opened the socket: each lookup checks the game is still its own. */
        private final String browser;

        private volatile Session wsSession;
        private volatile boolean closed = false;

        private Thread pushThread;

        DoomWebSocketHandler(String sessionId, String matchId, String browser) {
            this.sessionId = sessionId;
            this.matchId   = matchId;
            this.browser   = browser;
        }

        /** This socket among its game's (a few per game; a newer one closes the oldest). */
        private volatile GameConnections.Handle slot;

        @OnWebSocketOpen
        public void onOpen(Session session) {
            this.wsSession = session;
            log.debug("WS open: session={} match={}", sessionId, matchId);
            slot = GameConnections.ALL.open("ws:" + (matchId != null ? matchId + "/" : "") + sessionId,
                () -> closeSocket("A newer connection to this game replaced this one"));
            MatchSession match = currentMatch();
            if (match != null) {
                match.socketOpened(sessionId);   // presence: an open socket means the player is here
                countedInMatch = true;
            }

            pushThread = new Thread(this::pushLoop, "DOOM-WSPush-" + sessionId);
            pushThread.setDaemon(true);
            pushThread.start();
        }

        @OnWebSocketMessage
        public void onMessage(String message) {
            if (message == null) return;

            if (message.startsWith("ping:")) {
                sendText("pong:" + message.substring(5));
                return;
            }

            InputMessages.Target target = resolveInputTarget();
            if (target != null) InputMessages.dispatch(message, target);
        }

        /**
         * Where this socket's input goes. For a match this is the match itself, so a
         * crosshair choice sent from the lobby is kept until the player's engine starts.
         */
        private InputMessages.Target resolveInputTarget() {
            SessionManager sm = GatewayHook.getSessionManager();
            if (sm == null || sessionId == null) return null;
            if (matchId != null) {
                MatchSession match = sm.getMatch(matchId);
                return match != null && match.isPlayersBrowser(sessionId, browser)
                    ? InputMessages.forMatchPlayer(match, sessionId) : null;
            }
            DoomSession session = sm.getSession(sessionId);
            return session != null && session.ownedBy(browser) ? InputMessages.forSession(session) : null;
        }

        @OnWebSocketClose
        public void onClose(int statusCode, String reason) {
            closed = true;
            DoomSession session = resolveSession();
            if (session != null) {
                session.updatePressedKeys(new HashSet<>());
                session.addMouseInput(0, 0, 0, 0);   // release any held mouse buttons
            }
            if (pushThread != null) pushThread.interrupt();
            leaveMatchPresence();
            releaseSlot();
            log.debug("WS close: session={} status={}", sessionId, statusCode);
        }

        @OnWebSocketError
        public void onError(Throwable cause) {
            closed = true;
            if (pushThread != null) pushThread.interrupt();
            leaveMatchPresence();
            releaseSlot();
            log.debug("WS error: session={} cause={}", sessionId, cause.getMessage());
        }

        /** True while this socket is counted as the player's presence in their match. */
        private boolean countedInMatch = false;

        private void releaseSlot() {
            GameConnections.Handle h = slot;
            if (h != null) h.close();
        }

        /** Close and error can both fire: count the socket out once. */
        private synchronized void leaveMatchPresence() {
            if (!countedInMatch) return;
            countedInMatch = false;
            MatchSession match = currentMatch();
            if (match != null) match.socketClosed(sessionId);
        }

        private MatchSession currentMatch() {
            if (matchId == null || sessionId == null) return null;
            SessionManager sm = GatewayHook.getSessionManager();
            return sm != null ? sm.getMatch(matchId) : null;
        }

        // ── Push loop ─────────────────────────────────────────────────────────

        /** Game tic seen last, when it last changed, and whether "stall:1" is showing. */
        private int lastTic = Integer.MIN_VALUE;
        private long lastTicChangeMs = System.currentTimeMillis();
        private boolean stallSent = false;
        private static final long STALL_NOTICE_MS = 2000;

        /** A socket whose game hasn't run within this time is closed (it holds a thread). */
        private static final long NEVER_RAN_MS = 90_000;
        private final long openedAt = System.currentTimeMillis();

        private void closeSocket(String reason) {
            Session s = wsSession;
            if (s != null && s.isOpen()) {
                try { s.close(1000, reason, Callback.NOOP); } catch (Exception e) { /* closing anyway */ }
            }
        }

        private void pushLoop() {
            MusicStateDTO lastSentMusic = null;
            float lastSentQuality = -1f;
            boolean wasRunning = false;

            while (!closed && !Thread.currentThread().isInterrupted()) {
                GameConnections.Handle h = slot;
                if (h != null && h.evicted()) {
                    closeSocket("A newer connection to this game replaced this one");
                    break;
                }
                try {
                    DoomSession session = resolveSession();
                    if (session == null || !session.isRunning()) {
                        if (!wasRunning && System.currentTimeMillis() - openedAt > NEVER_RAN_MS) {
                            closeSocket("The game never started");
                            break;
                        }
                        if (wasRunning) {
                            // Session was running but has now stopped — notify client immediately
                            // so the "GAME ENDED" overlay appears regardless of MJPEG stream state.
                            // "ended:quit": the game quit from its own menu (the engine left its
                            // sentinel); "ended": the gateway stopped it (End Game, idle, admin).
                            // "ended:error" when the engine stopped on an error (the page keeps it up)
                            sendText(session == null || !"GAME_ENDED".equals(session.getCurrentFrame()) ? "ended"
                                : session.endedWithError() ? "ended:error" : "ended:quit");
                            break;
                        }
                        Thread.sleep(100);
                        continue;
                    }
                    wasRunning = true;

                    SoundEventDTO[] events = session.pollSoundEvents();
                    if (events.length > 0) sendText("sound:" + buildSoundEventsJson(events));

                    MusicStateDTO music = session.peekMusicState();
                    if (music != null && music != lastSentMusic) {
                        lastSentMusic = music;
                        sendText("music:{\"playing\":" + music.playing
                            + ",\"changed\":true,\"looping\":" + music.looping
                            + ",\"volume\":" + music.volume + "}");
                    }

                    float q = session.getCurrentJpegQuality();
                    if (q != lastSentQuality) {
                        lastSentQuality = q;
                        sendText("quality:" + Math.round(q * 100));
                    }

                    // Deathmatch: tell the page when the game stops advancing (waiting on
                    // another player), so a stall never looks like a frozen engine.
                    if (matchId != null) {
                        int tic = session.getGameTic();
                        long now = System.currentTimeMillis();
                        if (tic != lastTic) {
                            lastTic = tic;
                            lastTicChangeMs = now;
                            if (stallSent) { sendText("stall:0"); stallSent = false; }
                        } else if (!stallSent && now - lastTicChangeMs > STALL_NOTICE_MS) {
                            sendText("stall:1");
                            stallSent = true;
                        }
                    }

                    Thread.sleep(10);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                } catch (Exception e) {
                    if (!closed) log.debug("WS push error: {}", e.getMessage());
                }
            }
        }

        // ── Helpers ───────────────────────────────────────────────────────────

        private DoomSession resolveSession() {
            SessionManager sm = GatewayHook.getSessionManager();
            if (sm == null || sessionId == null) return null;
            if (matchId != null) {
                MatchSession match = sm.getMatch(matchId);
                return match != null && match.isPlayersBrowser(sessionId, browser)
                    ? match.getSlotSession(sessionId) : null;
            }
            DoomSession s = sm.getSession(sessionId);
            return s != null && s.ownedBy(browser) ? s : null;
        }

        private void sendText(String msg) {
            Session s = wsSession;
            if (s != null && s.isOpen() && !closed) {
                try { s.sendText(msg, Callback.NOOP); }
                catch (Exception e) { log.debug("WS send failed: {}", e.getMessage()); }
            }
        }

        private static String buildSoundEventsJson(SoundEventDTO[] events) {
            StringBuilder sb = new StringBuilder("[");
            for (int i = 0; i < events.length; i++) {
                if (i > 0) sb.append(",");
                SoundEventDTO ev = events[i];
                sb.append("{\"name\":\"").append(escapeJson(ev.sfxName)).append("\",")
                  .append("\"volume\":").append(ev.volume).append(",")
                  .append("\"separation\":").append(ev.separation).append(",")
                  .append("\"pitch\":").append(ev.pitch).append("}");
            }
            return sb.append("]").toString();
        }

        private static String escapeJson(String s) {
            if (s == null) return "";
            return s.replace("\\", "\\\\").replace("\"", "\\\"");
        }
    }
}
