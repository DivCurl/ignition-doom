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

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import java.security.SecureRandom;
import java.util.regex.Pattern;

/**
 * This browser's id: a random value in an HttpOnly cookie, so a game belongs to the browser that
 * started it. Its game id alone (in the page's URL) isn't enough to watch or steer it: every
 * request about a game must also carry the cookie of the browser that owns it.
 */
final class BrowserId {

    static final String COOKIE = "doombrowser";
    private static final Pattern VALID = Pattern.compile("[0-9a-f]{32}");
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final long MAX_AGE_SECONDS = 10L * 365 * 24 * 60 * 60;

    private BrowserId() {}

    /** This browser's id, or null when it has none (yet). */
    static String peek(HttpServletRequest req) {
        Cookie[] cookies = req.getCookies();
        if (cookies != null) {
            for (Cookie c : cookies) {
                if (COOKIE.equals(c.getName()) && c.getValue() != null && VALID.matcher(c.getValue()).matches()) {
                    return c.getValue();
                }
            }
        }
        return null;
    }

    /** This browser's id, made and set on the response when it has none. */
    static String get(HttpServletRequest req, HttpServletResponse resp) {
        String id = peek(req);
        if (id != null) return id;
        byte[] b = new byte[16];
        RANDOM.nextBytes(b);
        StringBuilder sb = new StringBuilder(32);
        for (byte x : b) sb.append(String.format("%02x", x));
        id = sb.toString();
        boolean secure = req.isSecure()
            || "https".equalsIgnoreCase(String.valueOf(req.getHeader("X-Forwarded-Proto")).trim());
        resp.addHeader("Set-Cookie", COOKIE + "=" + id + "; Path=/system; Max-Age=" + MAX_AGE_SECONDS
            + "; HttpOnly; SameSite=Lax" + (secure ? "; Secure" : ""));
        return id;
    }
}
