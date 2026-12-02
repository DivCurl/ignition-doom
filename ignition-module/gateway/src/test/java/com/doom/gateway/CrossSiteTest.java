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

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.Test;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** A link on another site neither joins nor creates a match by itself. */
public class CrossSiteTest {

    private static HttpServletRequest request(String secFetchSite) {
        return (HttpServletRequest) Proxy.newProxyInstance(CrossSiteTest.class.getClassLoader(),
            new Class<?>[] {HttpServletRequest.class}, (proxy, method, args) ->
                "getHeader".equals(method.getName()) && "Sec-Fetch-Site".equals(args[0]) ? secFetchSite : null);
    }

    /** A response that keeps its status, headers and body. */
    private static final class Answer {
        int status = 200;
        final Map<String, String> headers = new HashMap<>();
        final StringWriter body = new StringWriter();
        final HttpServletResponse resp = (HttpServletResponse) Proxy.newProxyInstance(
            CrossSiteTest.class.getClassLoader(), new Class<?>[] {HttpServletResponse.class}, (proxy, method, args) -> {
                switch (method.getName()) {
                    case "setStatus": status = (Integer) args[0]; return null;
                    case "setHeader": headers.put((String) args[0], (String) args[1]); return null;
                    case "getWriter": return new PrintWriter(body, true);
                    default: return null;
                }
            });
    }

    @Test
    public void aJoinLinkFromAnotherSiteAsksFirst() throws Exception {
        Answer a = new Answer();
        assertTrue(DoomInputServlet.refuseCrossSiteJoin(request("cross-site"), a.resp, "ABCDEF", "DOOM2"));
        assertEquals(403, a.status);
        assertEquals("DENY", a.headers.get("X-Frame-Options"));
        String page = a.body.toString();
        // No script: nothing navigates on its own; the player's click on this page joins
        assertFalse(page.contains("<script"));
        assertTrue(page.contains("href='/system/doom/match/join?match=ABCDEF&amp;wad=DOOM2'"));

        // Same site, typed or bookmarked (none), or an older browser (no header): joins as before
        for (String site : new String[] {"same-origin", "none", null}) {
            assertFalse(DoomInputServlet.refuseCrossSiteJoin(request(site), new Answer().resp, "ABCDEF", "DOOM2"));
        }
        assertTrue(DoomInputServlet.refuseCrossSiteJoin(request("same-site"), new Answer().resp, "ABCDEF", "DOOM2"));
    }

    @Test
    public void aMatchIdIsEscapedOnTheJoinPage() throws Exception {
        Answer a = new Answer();
        DoomInputServlet.refuseCrossSiteJoin(request("cross-site"), a.resp, "<b>'x", "DOOM2");
        String page = a.body.toString();
        assertFalse(page.contains("<b>"));
        assertTrue(page.contains("href='/system/doom/match/join?match=%3Cb%3E%27x&amp;wad=DOOM2'"));
    }

    @Test
    public void createLinksFromAnotherSiteAreRefused() throws Exception {
        Answer a = new Answer();
        assertTrue(DoomInputServlet.refuseCrossSiteStart(request("cross-site"), a.resp));
        assertEquals(403, a.status);
        assertFalse(DoomInputServlet.refuseCrossSiteStart(request("same-origin"), new Answer().resp));
    }
}
