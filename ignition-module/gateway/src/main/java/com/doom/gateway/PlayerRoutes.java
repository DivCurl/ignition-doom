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

import com.doom.common.GameplayOptions;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

/**
 * The player's routes (the start page's Player bar and Saves card) and the play page's game
 * routes, under /system/doom/:
 * <pre>
 * GET  player/state        who's signed in, and this browser's running game
 * POST player/signin       name, password; create=1 for a new player; keep=1 keeps this browser's
 *                          anonymous game's saves (answers {"new":true} for a pair not seen before)
 * POST player/signout      ends this browser's games in the player's folder, then signs out
 * GET  player/saves        the signed-in player's saves, newest first
 * GET  player/picture      a save's picture (game, slot)
 * POST player/deletesave   game, slot
 * POST player/load         game, slot: a new game from the save; answers its session
 * GET  game/state          session: the game's level, for the play page's bar
 * POST game/quicksave      session: the game's quick save (the play page's [Quick Save])
 * POST game/end            session: ends this browser's own game
 * </pre>
 * Every route but player/state answers this browser only: games by their browser cookie
 * (BrowserId), saves by the player's sign-in cookie (Players).
 */
final class PlayerRoutes {

    private static final Logger logger = LoggerFactory.getLogger("DOOM.Players");
    private static final long SIGN_IN_SECONDS = 365L * 24 * 60 * 60;
    private static final String TOO_MANY = "Too many attempts. Wait a few minutes and try again.";
    private static final String BUSY = "The gateway is busy checking passwords. Try again in a moment.";

    private PlayerRoutes() {}

    /** The route under /system/doom/ ("player/state"), or null if it isn't one of these. */
    static String route(String path) {
        String p = path.startsWith("/doom/") ? path.substring("/doom/".length())
            : path.startsWith("/") ? path.substring(1) : path;
        return p.startsWith("player/") || p.startsWith("game/") ? p : null;
    }

    static void get(String route, HttpServletRequest req, HttpServletResponse resp) throws IOException {
        SessionManager sm = GatewayHook.getSessionManager();
        if (sm == null) { error(resp, 503, "The module isn't ready."); return; }
        resp.setHeader("Cache-Control", "no-store");
        switch (route) {
            case "player/state":   state(sm, req, resp); return;
            case "player/saves":   saves(sm, req, resp); return;
            case "player/picture": picture(sm, req, resp); return;
            case "game/state":     gameState(sm, req, resp); return;
            default:               error(resp, 404, "Not found.");
        }
    }

    static void post(String route, HttpServletRequest req, HttpServletResponse resp) throws IOException {
        SessionManager sm = GatewayHook.getSessionManager();
        if (sm == null) { error(resp, 503, "The module isn't ready."); return; }
        if (!DoomInputServlet.isSameOrigin(req)) { error(resp, 403, "Not from this gateway's pages."); return; }
        switch (route) {
            case "player/signin":     signIn(sm, req, resp); return;
            case "player/signout":    signOut(sm, req, resp); return;
            case "player/deletesave": deleteSave(sm, req, resp); return;
            case "player/load":       load(sm, req, resp); return;
            case "game/quicksave":    quickSave(sm, req, resp); return;
            case "game/end":          endGame(sm, req, resp); return;
            default:                  error(resp, 404, "Not found.");
        }
    }

    // ── Player ────────────────────────────────────────────────────────────────

    static Players.Info signedIn(SessionManager sm, HttpServletRequest req) {
        return sm.players().find(cookie(req, Players.COOKIE));
    }

    /** This browser's running single-player game (the newest if several), or null. */
    private static DoomSession myGame(SessionManager sm, HttpServletRequest req) {
        DoomSession found = null;
        for (DoomSession s : sm.gamesOf(BrowserId.peek(req))) {
            if (found == null || s.getStartTimeMs() > found.getStartTimeMs()) found = s;
        }
        return found;
    }

    private static void state(SessionManager sm, HttpServletRequest req, HttpServletResponse resp) throws IOException {
        Players.Info me = signedIn(sm, req);
        DoomSession g = myGame(sm, req);
        StringBuilder j = new StringBuilder("{\"signedIn\":").append(me != null);
        if (me != null) {
            j.append(",\"name\":").append(Json.str(me.name))
             .append(",\"saves\":").append(Players.saveCount(me))
             .append(",\"lastPlayed\":").append(me.lastPlayed)
             .append(",\"savesDeleted\":").append(me.savesDeleted)
             .append(",\"savesDeletedDays\":").append(me.savesDeletedDays);
        }
        j.append(",\"keptDays\":").append(sm.getAccess().getSavesKeptDays())
         .append(",\"idleMinutes\":").append(SessionManager.IDLE_TIMEOUT_MS / 60000)
         .append(",\"now\":").append(System.currentTimeMillis());
        if (g != null) {
            // This browser's own game: its id is its own to know (the play page's address has it)
            j.append(",\"game\":{\"session\":").append(Json.str(g.getSessionId()))
             .append(",\"wad\":").append(Json.str(g.getWadName()))
             .append(",\"pwad\":").append(Json.str(g.getPwadFileName()))
             .append(",\"level\":").append(Json.str(levelName(g)))
             .append(",\"anonymous\":").append(g.getPlayerName() == null)
             .append(",\"anonSaves\":").append(g.getPlayerName() == null && g.getSaveDir() != null
                 ? Players.savesIn(g.getSaveDir().toPath(), g.getGameKey()).size() : 0)
             .append('}');
        }
        json(resp, 200, j.append('}').toString());
    }

    /**
     * Sign-in: a name and a password find the player (Players), from any browser. A pair not seen
     * before answers {"new": true} (a mistyped password shows here, before anything is made), and
     * create=1 makes the player; keep=1 moves this browser's anonymous game and its saves to them.
     * Counted against the address as the passwords are: every guess counts, and only finding a
     * player takes the attempt back.
     */
    private static void signIn(SessionManager sm, HttpServletRequest req, HttpServletResponse resp) throws IOException {
        AccessControl ac = sm.getAccess();
        if (!ac.playAllowed(req.getParameter("auth")) && !ac.isOwner(DoomInputServlet.ownerCookie(req))) {
            json(resp, 401, "{\"error\":\"The play password is needed.\",\"needPassword\":true}");
            return;
        }
        String name = req.getParameter("name"), pw = req.getParameter("password");
        String bad = Players.checkName(name);
        if (bad == null) bad = Players.checkPassword(pw);
        if (bad != null) { error(resp, 400, bad); return; }

        String client = DoomInputServlet.clientAddress(req);   // behind a trusted proxy, the client's
        String addr = "player:" + client;       // apart from the play and admin passwords
        String newAddr = "newplayer:" + client;  // new players: five per 5 minutes per address
        boolean create = "1".equals(req.getParameter("create"));
        // Refusals that don't depend on the password come before it's checked: answered after,
        // they would tell a right guess from a wrong one without counting it
        if (create && ac.isLockedOut(newAddr)) { error(resp, 429, "Too many new players from here. Wait a few minutes and try again."); return; }
        if (!ac.beginAttempt(addr)) { error(resp, 429, TOO_MANY); return; }
        // Every sign-in is a slow hash, found or not: a known name and password can't keep the
        // gateway hashing (and other players waiting) without limit
        if (!ac.tryUse("signin:" + client, AccessControl.MAX_SIGN_INS)) { ac.undoAttempt(addr); error(resp, 429, TOO_MANY); return; }
        if (!ac.tryHashing()) { ac.undoAttempt(addr); error(resp, 429, BUSY); return; }
        Players players = sm.players();
        String id;
        try {
            id = players.id(name, pw);
        } finally {
            ac.doneHashing();
        }
        Players.Info i = players.find(id);
        DoomSession anon = myGame(sm, req);
        if (anon != null && anon.getPlayerName() != null) anon = null;
        boolean isNew = i == null;
        int kept = 0;
        if (isNew) {
            // A pair that finds nobody stays counted, as a wrong password would
            if (!create) {
                json(resp, 200, "{\"new\":true,\"name\":" + Json.str(name.trim()) + ",\"anonGame\":" + (anon != null)
                    + ",\"anonSaves\":" + (anon != null ? Players.savesIn(anon.getSaveDir().toPath(), anon.getGameKey()).size() : 0) + "}");
                return;
            }
            if (!ac.beginAttempt(newAddr)) { error(resp, 429, "Too many new players from here. Wait a few minutes and try again."); return; }
            try {
                i = players.create(id, name);
            } catch (IOException e) {
                ac.undoAttempt(newAddr);
                logger.warn("DOOM: could not create a player: {}", e.getMessage());
                error(resp, 500, "Could not create the player on the gateway.");
                return;
            }
            java.nio.file.Path keepTo = anon != null ? Players.gameDir(i, anon.getGameKey()) : null;
            if (keepTo != null && "1".equals(req.getParameter("keep"))) {
                final Players.Info player = i;
                final String game = anon.getGameKey();
                try {
                    kept = anon.becomePlayers(i.name, i.dir, keepTo.toFile(), from -> players.keep(player, from, game));
                } catch (IOException e) {
                    logger.warn("DOOM: could not keep an anonymous game's saves: {}", e.getMessage());
                }
            }
        } else {
            // A player found: this attempt is taken back, not the address's earlier misses
            ac.undoAttempt(addr);
        }
        setCookie(req, resp, Players.COOKIE, id, SIGN_IN_SECONDS);
        json(resp, 200, "{\"ok\":true,\"created\":" + isNew + ",\"kept\":" + kept + ",\"name\":" + Json.str(i.name)
            + ",\"saves\":" + Players.saveCount(i) + ",\"keptDays\":" + ac.getSavesKeptDays()
            + ",\"savesDeleted\":" + i.savesDeleted + ",\"savesDeletedDays\":" + i.savesDeletedDays + "}");
    }

    /**
     * Sign-out. This browser's games in the player's folder end too: the next person at this
     * browser mustn't continue them, or load and overwrite the player's saves through them.
     */
    private static void signOut(SessionManager sm, HttpServletRequest req, HttpServletResponse resp) throws IOException {
        Players.Info me = signedIn(sm, req);
        if (me != null) {
            for (DoomSession s : sm.gamesOf(BrowserId.peek(req))) {
                if (me.dir.equals(s.getPlayerDir())) sm.killSession(s.getSessionId());
            }
        }
        setCookie(req, resp, Players.COOKIE, "", 0);
        json(resp, 200, "{\"ok\":true}");
    }

    // ── Saves ─────────────────────────────────────────────────────────────────

    private static void saves(SessionManager sm, HttpServletRequest req, HttpServletResponse resp) throws IOException {
        Players.Info me = signedIn(sm, req);
        if (me == null) { error(resp, 401, "Sign in to see your saves."); return; }
        List<Players.Save> list = Players.saves(me);
        StringBuilder j = new StringBuilder("{\"saves\":[");
        for (int k = 0; k < list.size(); k++) {
            Players.Save s = list.get(k);
            String iwad = s.game.contains("+") ? s.game.substring(0, s.game.indexOf('+')) : s.game;
            String pwad = s.game.contains("+") ? s.game.substring(s.game.indexOf('+') + 1) : null;
            boolean commercial = isCommercialIwad(iwad);
            if (k > 0) j.append(',');
            j.append("{\"game\":").append(Json.str(s.game))
             .append(",\"wad\":").append(Json.str(iwad))
             .append(",\"pwad\":").append(Json.str(pwad))
             .append(",\"slot\":").append(s.slot)
             .append(",\"name\":").append(Json.str(s.header.name))
             .append(",\"level\":").append(Json.str(s.header.level(commercial)))
             .append(",\"skill\":").append(s.header.skill)
             .append(",\"time\":").append(s.time)
             .append(",\"picture\":").append(s.picture)
             .append('}');
        }
        j.append("],\"keptDays\":").append(sm.getAccess().getSavesKeptDays())
         .append(",\"now\":").append(System.currentTimeMillis()).append('}');
        json(resp, 200, j.toString());
    }

    private static void picture(SessionManager sm, HttpServletRequest req, HttpServletResponse resp) throws IOException {
        Players.Info me = signedIn(sm, req);
        Path p = me == null ? null : Players.pictureFile(me, req.getParameter("game"), intParam(req, "slot"));
        if (p == null) { resp.setStatus(404); return; }
        byte[] b = Files.readAllBytes(p);
        resp.setContentType("image/jpeg");
        resp.setHeader("Cache-Control", "private, max-age=300");   // the page asks with the save's time
        resp.setContentLength(b.length);
        resp.getOutputStream().write(b);
    }

    private static void deleteSave(SessionManager sm, HttpServletRequest req, HttpServletResponse resp) throws IOException {
        Players.Info me = signedIn(sm, req);
        if (me == null) { error(resp, 401, "Sign in to delete saves."); return; }
        try {
            if (sm.players().deleteSave(me, req.getParameter("game"), intParam(req, "slot"))) json(resp, 200, "{\"ok\":true}");
            else error(resp, 404, "No such save.");
        } catch (IOException e) {
            logger.warn("DOOM: could not delete a save: {}", e.getMessage());
            error(resp, 500, "Could not delete the save.");
        }
    }

    /**
     * A new game from one of the player's saves: the game the save belongs to (its IWAD and PWAD),
     * started for this browser, which then loads the save. This browser's other games end.
     */
    private static void load(SessionManager sm, HttpServletRequest req, HttpServletResponse resp) throws IOException {
        AccessControl ac = sm.getAccess();
        if (!ac.playAllowed(req.getParameter("auth")) && !ac.isOwner(DoomInputServlet.ownerCookie(req))) {
            json(resp, 401, "{\"error\":\"The play password is needed.\",\"needPassword\":true}");
            return;
        }
        Players.Info me = signedIn(sm, req);
        if (me == null) { error(resp, 401, "Sign in to load your saves."); return; }
        String game = req.getParameter("game");
        int slot = intParam(req, "slot");
        Path save = Players.saveFile(me, game, slot);
        if (save == null) { error(resp, 404, "No such save."); return; }
        String iwad = game.contains("+") ? game.substring(0, game.indexOf('+')) : game;
        String pwad = null;
        if (game.contains("+")) {
            pwad = sm.pwadFileForStem(game.substring(game.indexOf('+') + 1));
            if (pwad == null) { error(resp, 404, "This save needs a mod (PWAD) that's no longer on the gateway."); return; }
        }
        int skill = Players.SaveHeader.read(save).skill;
        String browser = BrowserId.get(req, resp);
        String sid = UUID.randomUUID().toString();
        DoomSession s;
        try {
            s = sm.getOrCreate(sid, iwad, 0, 0, Math.min(4, skill), "png", pwad,
                GameplayOptions.fromParams(req::getParameter), me, slot);   // starts from the save
        } catch (IllegalArgumentException e) {
            error(resp, 404, "This save's game (" + iwad + ") is no longer on the gateway.");
            return;
        } catch (Exception e) {
            logger.error("DOOM: could not start a game to load a save", e);
            error(resp, 500, "Could not start the game.");
            return;
        }
        if (s == null) { error(resp, 503, "The gateway is running as many games as it may. Try again later."); return; }
        s.setOwnerBrowser(browser);
        sm.endOtherGamesOf(browser, sid);
        json(resp, 200, "{\"ok\":true,\"session\":" + Json.str(sid) + ",\"wad\":" + Json.str(iwad)
            + ",\"pwad\":" + Json.str(pwad) + "}");
    }

    // ── Game ──────────────────────────────────────────────────────────────────

    /** The game asked for, if this browser owns it; otherwise answers and returns null. */
    private static DoomSession ownGame(SessionManager sm, HttpServletRequest req, HttpServletResponse resp) throws IOException {
        String sid = req.getParameter("session");
        DoomSession s = sid == null ? null : sm.get(sid);
        if (s == null) { error(resp, 404, "No such game."); return null; }
        if (!s.ownedBy(BrowserId.peek(req))) { error(resp, 403, "This game belongs to another browser."); return null; }
        return s;
    }

    private static void gameState(SessionManager sm, HttpServletRequest req, HttpServletResponse resp) throws IOException {
        DoomSession s = ownGame(sm, req, resp);
        if (s == null) return;
        int[] l = s.currentLevel();
        json(resp, 200, "{\"level\":" + Json.str(levelName(s)) + ",\"state\":" + (l == null ? -1 : l[2])
            + ",\"skill\":" + (l == null || l.length < 4 ? -1 : l[3])
            + ",\"commercial\":" + s.isCommercial() + ",\"wad\":" + Json.str(s.getWadName())
            + ",\"player\":" + Json.str(s.getPlayerName()) + "}");
    }

    private static void quickSave(SessionManager sm, HttpServletRequest req, HttpServletResponse resp) throws IOException {
        DoomSession s = ownGame(sm, req, resp);
        if (s == null) return;
        if (!s.quickSave()) { error(resp, 409, "Can't save now: not in a level, or a menu is open."); return; }
        json(resp, 200, "{\"ok\":true}");
    }

    private static void endGame(SessionManager sm, HttpServletRequest req, HttpServletResponse resp) throws IOException {
        DoomSession s = ownGame(sm, req, resp);
        if (s == null) return;
        sm.killSession(s.getSessionId());
        json(resp, 200, "{\"ok\":true}");
    }

    /** The level as DOOM names it (E1M3, MAP07), or null at the title screen and before the first. */
    static String levelName(DoomSession s) {
        int[] l = s.currentLevel();
        if (l == null || l[2] == 3 || l[1] <= 0) return null;
        return s.isCommercial() ? String.format("MAP%02d", l[1]) : "E" + l[0] + "M" + l[1];
    }

    private static boolean isCommercialIwad(String iwad) {
        String u = iwad.toUpperCase(java.util.Locale.ROOT);
        return u.startsWith("DOOM2") || u.startsWith("TNT") || u.startsWith("PLUTONIA") || u.startsWith("FREEDOOM2");
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    private static int intParam(HttpServletRequest req, String name) {
        try { return Integer.parseInt(String.valueOf(req.getParameter(name)).trim()); }
        catch (NumberFormatException e) { return -1; }
    }

    private static String cookie(HttpServletRequest req, String name) {
        Cookie[] cookies = req.getCookies();
        if (cookies != null) for (Cookie c : cookies) if (name.equals(c.getName())) return c.getValue();
        return null;
    }

    private static void setCookie(HttpServletRequest req, HttpServletResponse resp, String name, String value, long maxAge) {
        boolean secure = req.isSecure()
            || "https".equalsIgnoreCase(String.valueOf(req.getHeader("X-Forwarded-Proto")).trim());
        resp.addHeader("Set-Cookie", name + "=" + value + "; Path=/system; Max-Age=" + maxAge
            + "; HttpOnly; SameSite=Lax" + (secure ? "; Secure" : ""));
    }

    private static void json(HttpServletResponse resp, int status, String body) throws IOException {
        resp.setStatus(status);
        resp.setContentType("application/json; charset=UTF-8");
        resp.setHeader("Cache-Control", "no-store");
        resp.getWriter().write(body);
    }

    private static void error(HttpServletResponse resp, int status, String message) throws IOException {
        json(resp, status, "{\"error\":" + Json.str(message) + "}");
    }

    /** JSON strings, safe inside a page's script too. */
    static final class Json {
        private Json() {}

        static String str(String s) {
            if (s == null) return "null";
            StringBuilder b = new StringBuilder("\"");
            for (char c : s.toCharArray()) {
                switch (c) {
                    case '"':  b.append("\\\""); break;
                    case '\\': b.append("\\\\"); break;
                    case '<':  b.append("\\u003c"); break;
                    default:
                        if (c < 0x20) b.append(String.format("\\u%04x", (int) c)); else b.append(c);
                }
            }
            return b.append('"').toString();
        }
    }
}
