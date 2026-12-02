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

import jakarta.servlet.http.HttpServletResponse;

import java.io.IOException;
import java.io.InputStream;

/**
 * /system/doom/licenses: this module's license and those of what it includes, and each text from
 * the jar's licenses/ folder (LICENSE and CREDITS.md copied there by Maven).
 */
final class LicensesPage {

    private LicensesPage() {}

    /** {file in the jar's licenses/, what, its license and where it is used} */
    private static final String[][] LICENSES = {
        {"LICENSE", "Ignition DOOM", "GNU General Public License v3 or later: this module's gateway code, pages and scripts, and the module as a whole"},
        {"CREDITS.md", "Credits", "Every component, its authors and its license; the terms of the DOOM logo (id Software's artwork, not covered by the GPL) and of the shareware DOOM1.WAD"},
        {"mocha-doom.txt", "Mocha DOOM", "GNU GPL v3 or later, its files from id Software's DOOM source GPL v2 or later: the game engine on the gateway"},
        {"soundfont-player.txt", "soundfont-player", "MIT License: plays the music in the browser"},
        {"fluidr3-gm.txt", "FluidR3_GM soundfont", "Creative Commons Attribution 3.0: the music's instruments, served from the gateway's files (not part of the module)"},
    };

    static void serve(String name, HttpServletResponse resp) throws IOException {
        if (name == null || name.isEmpty()) {
            resp.setContentType("text/html; charset=UTF-8");
            resp.setHeader("Cache-Control", "no-cache");
            resp.getWriter().write(html());
            return;
        }
        boolean listed = false;
        for (String[] l : LICENSES) listed |= l[0].equals(name);
        try (InputStream in = listed ? LicensesPage.class.getResourceAsStream("/licenses/" + name) : null) {
            if (in == null) {
                resp.sendError(HttpServletResponse.SC_NOT_FOUND);
                return;
            }
            byte[] text = in.readAllBytes();
            resp.setContentType("text/plain; charset=UTF-8");
            resp.setHeader("Cache-Control", "public, max-age=86400");
            resp.setContentLength(text.length);
            resp.getOutputStream().write(text);
        }
    }

    private static String html() {
        StringBuilder rows = new StringBuilder();
        for (String[] l : LICENSES) {
            rows.append("<tr><td class='keys'><a href='/system/doom/licenses/").append(esc(l[0])).append("'>")
                .append(esc(l[1])).append("</a></td><td>").append(esc(l[2])).append("</td></tr>");
        }
        return "<!DOCTYPE html><html lang='en'><head><meta charset='UTF-8'>"
            + "<meta name='viewport' content='width=device-width, initial-scale=1'>"
            + "<title>Ignition DOOM - Licenses</title><style>"
            + "* { margin: 0; padding: 0; box-sizing: border-box; }\n"
            + "body { background: #0d0d0d; color: #c8c8c8; font-family: 'Courier New', monospace; padding: 24px; line-height: 1.45; }\n"
            + ".wrap { max-width: 1040px; margin: 0 auto; }\n"
            + "header { display: flex; align-items: center; gap: 16px; flex-wrap: wrap; border-bottom: 2px solid #ff4444; padding-bottom: 12px; margin-bottom: 18px; }\n"
            + "header img { height: 44px; width: auto; }\n"
            + "h1 { color: #ff4444; font-size: 26px; letter-spacing: 6px; text-transform: uppercase; }\n"
            + "header a { margin-left: auto; }\n"
            + "a { color: #e8a33d; text-decoration: none; font-size: 13px; letter-spacing: 1px; }\n"
            + "a:hover { color: #ffc266; text-decoration: underline; }\n"
            + ".intro { color: #b4b4b4; font-size: 13px; margin-bottom: 18px; max-width: 90ch; }\n"
            + ".sec { background: #111; border: 1px solid #2a2a2a; padding: 16px 18px; }\n"
            + "table { width: 100%; border-collapse: collapse; }\n"
            + "td { padding: 7px 0; font-size: 13px; vertical-align: top; border-bottom: 1px solid #1c1c1c; }\n"
            + "tr:last-child td { border-bottom: none; }\n"
            + "td.keys { width: 30%; padding-right: 14px; }\n"
            + "</style></head><body><div class='wrap'>"
            + "<header><img src='/system/doom/static/doom-logo.png' alt=''><h1>Licenses</h1>"
            + "<a href='/system/doom/'>&larr; Back to the Start Page</a></header>"
            + "<p class='intro'>This module is free software under the GNU General Public License v3 or later. "
            + "It includes the components below, each under its own license; the full texts are here. Its source code, "
            + "with its changes to Mocha DOOM, is at "
            + "<a href='https://github.com/DivCurl/ignition-doom' target='_blank' rel='noopener'>github.com/DivCurl/ignition-doom</a>. "
            + "DOOM's game data is not part of the module: the shareware DOOM1.WAD comes with its source under id Software's "
            + "shareware terms, and the commercial WADs are supplied by whoever installs the module.</p>"
            + "<div class='sec'><table>" + rows + "</table></div>"
            + "</div></body></html>";
    }

    private static String esc(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("'", "&#39;");
    }
}
