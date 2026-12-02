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

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The input lag test for a two-player match: player 1 creates a match in one headless browser,
 * player 2 joins it from another (each on the GPU, each with its own throwaway profile and a
 * DevTools port the browser picks), then spike/input-lag/lag.js times each player's mouse turns in
 * turn (player 1, then player 2, for each round), the other player standing still. Prints one
 * JSON line per player per round, in InputLag.java's form (summary.py reads both).
 *
 *   java spike/input-lag/MatchLag.java <gateway base URL> [--samples N] [--rounds N] [--label TEXT]
 *        [--browser1 EXE] [--browser2 EXE] [--hz N] [--wad NAME] [--warp E,M] [--skill 0-4] [--leave]
 *
 * --leave ends with player 2 leaving: player 1's page must then say a player left while its game
 * keeps running (frames still changing), printed as a "leave" JSON line.
 */
public class MatchLag {

    static final HttpClient http = HttpClient.newHttpClient();

    public static void main(String[] a) throws Exception {
        if (a.length < 1) {
            System.err.println("usage: java MatchLag.java <base URL> [--samples N] [--rounds N] [--label TEXT] [--browser1 EXE] [--browser2 EXE] [--hz N] [--wad NAME] [--warp E,M] [--skill 0-4] [--leave]");
            System.exit(2);
        }
        String base = a[0].replaceAll("/+$", "");
        int samples = 40, rounds = 2, hz = 240;
        String label = "match", wad = "DOOM1", warp = "1,1", skill = "2";
        String chrome = "C:/Program Files/Google/Chrome/Application/chrome.exe";
        String b1 = chrome, b2 = chrome;
        boolean leave = false;
        for (int i = 1; i < a.length; i++) {
            switch (a[i]) {
                case "--samples": samples = Integer.parseInt(a[++i]); break;
                case "--rounds": rounds = Integer.parseInt(a[++i]); break;
                case "--label": label = a[++i]; break;
                case "--browser1": b1 = a[++i]; break;
                case "--browser2": b2 = a[++i]; break;
                case "--hz": hz = Integer.parseInt(a[++i]); break;
                case "--wad": wad = a[++i]; break;
                case "--warp": warp = a[++i]; break;
                case "--skill": skill = a[++i]; break;
                case "--leave": leave = true; break;
                default: throw new IllegalArgumentException("unknown option " + a[i]);
            }
        }
        Path script = Path.of(System.getProperty("lagjs", "spike/input-lag/lag.js"));   // run from the repo root
        String init = "window.LAG_HZ=" + hz + ";\n" + Files.readString(script);

        Browser p1 = new Browser(b1), p2 = new Browser(b2);
        try {
            p1.open(init);
            p2.open(init);
            p1.call("Page.navigate", "{\"url\":" + json(base + "/system/doom/match/create?wad=" + wad + "&players=2&warp=" + warp + "&skill=" + skill) + "}");
            String matchId = p1.waitFor("typeof MATCH_ID==='string' ? MATCH_ID : ''", 60, "player 1's match page");
            matchId = matchId.replace("\"", "");
            p2.call("Page.navigate", "{\"url\":" + json(base + "/system/doom/match/join?match=" + matchId + "&wad=" + wad) + "}");
            String ready = "typeof MATCH_ID==='string' && typeof streamStarted!=='undefined' && streamStarted"
                    + " && !!document.getElementById('frame') && document.getElementById('frame').naturalWidth>0 ? 'yes' : ''";
            p2.waitFor(ready, 90, "player 2's game");
            p1.waitFor(ready, 30, "player 1's game");
            System.err.println("match " + matchId + " running");
            Thread.sleep(5000);   // the level loads and the views settle
            for (Browser b : new Browser[] {p1, p2}) {
                System.err.println(b.eval("JSON.stringify({slot:PLAYER_SLOT,ws:_wsOpen(),capture:_canCapture(),"
                        + "lobby:lobbyOverlay&&lobbyOverlay.className,hint:(document.getElementById('mouseHint')||{}).style&&document.getElementById('mouseHint').style.display,"
                        + "ua:navigator.userAgent.slice(-40)})"));
            }
            String shots = System.getProperty("shots");
            if (shots != null) {
                p1.shot(Path.of(shots, "p1.png"));
                p2.shot(Path.of(shots, "p2.png"));
            }

            var os = (com.sun.management.OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean();
            for (int r = 1; r <= rounds; r++) {
                for (int p = 0; p < 2; p++) {
                    Browser b = p == 0 ? p1 : p2;
                    List<Double> load = new ArrayList<>();
                    var sampler = new Thread(() -> {
                        while (!Thread.currentThread().isInterrupted()) {
                            double l = os.getCpuLoad();
                            if (l >= 0) synchronized (load) { load.add(l); }
                            try { Thread.sleep(500); } catch (InterruptedException e) { return; }
                        }
                    });
                    sampler.setDaemon(true);
                    sampler.start();
                    String res = b.call("Runtime.evaluate", "{\"expression\":" + json("doomLag({samples:" + samples + "}).then(r=>JSON.stringify(r))")
                            + ",\"awaitPromise\":true,\"returnByValue\":true,\"timeout\":600000}", 600);
                    sampler.interrupt();
                    double avg;
                    synchronized (load) { avg = load.stream().mapToDouble(Double::doubleValue).average().orElse(-1); }
                    Matcher m = Pattern.compile("\"value\":\"((?:[^\"\\\\]++|\\\\.)*+)\"").matcher(res);
                    String out = m.find() ? m.group(1).replace("\\\"", "\"").replace("\\\\", "\\") : res;
                    String who = "P" + (p + 1) + " " + (p == 0 ? name(b1) : name(b2));
                    System.out.println("{\"label\":" + json(label + " " + who + " r" + r) + ",\"hostCpu\":" + Math.round(avg * 1000) / 10.0 + ",\"result\":" + out + "}");
                    System.out.flush();
                }
            }

            if (leave) {
                // Player 2 leaves: player 1 is told, and its game goes on
                p2.eval("fetch('/system/doom/match/leave?match='+MATCH_ID+'&session='+SESSION_ID,{method:'POST'}).then(r=>r.status)");
                long until = System.currentTimeMillis() + 30_000;
                String status = "";
                while (System.currentTimeMillis() < until) {
                    status = p1.eval("fetch('/system/doom/match/status?match='+MATCH_ID+'&session='+SESSION_ID).then(r=>r.text())");
                    if (status.contains("\\\"left\\\":1")) break;
                    Thread.sleep(500);
                }
                // Player 1 turns and walks: its frames must keep changing
                String moving = p1.eval("(async()=>{const w=ms=>new Promise(r=>setTimeout(r,ms));"
                        + "const c=document.createElement('canvas');c.width=64;c.height=32;const x=c.getContext('2d');"
                        + "const sig=()=>{const i=document.getElementById('frame');x.drawImage(i,0,0,64,32);return x.getImageData(0,0,64,32).data;};"
                        + "let changes=0;let prev=sig();window.__lagLocked=true;"
                        + "for(let k=0;k<10;k++){document.dispatchEvent(new MouseEvent('mousemove',{bubbles:true,movementX:300,movementY:0}));"
                        + "await w(300);const s=sig();let d=0;for(let j=0;j<s.length;j+=4)d+=Math.abs(s[j]-prev[j]);if(d/2048>4)changes++;prev=s;}"
                        + "window.__lagLocked=false;return changes;})()");
                System.out.println("{\"label\":" + json(label + " leave") + ",\"status\":" + json(status) + ",\"p1FramesChanged\":" + moving + "}");
            }
            for (Browser b : new Browser[] {p1, p2}) {
                try {
                    b.eval("fetch('/system/doom/match/leave?match='+MATCH_ID+'&session='+SESSION_ID,{method:'POST'}).then(r=>r.status)");
                } catch (Exception e) {
                    // closing anyway
                }
            }
            Thread.sleep(500);
        } finally {
            p1.close();
            p2.close();
        }
    }

    static String name(String exe) {
        String e = exe.toLowerCase();
        return e.contains("msedge") ? "edge" : e.contains("brave") ? "brave" : "chrome";
    }

    /** One headless browser and its first page, driven over DevTools. */
    static class Browser {
        final String exe;
        final AtomicInteger ids = new AtomicInteger();
        final Map<Integer, CompletableFuture<String>> pending = new ConcurrentHashMap<>();
        Path profile;
        Process proc;
        WebSocket ws;

        Browser(String exe) { this.exe = exe; }

        void open(String init) throws Exception {
            profile = Files.createTempDirectory("doom-matchlag");
            List<String> cmd = new ArrayList<>(List.of(exe, "--headless=new", "--enable-gpu", "--use-angle=default",
                    "--remote-debugging-port=0", "--user-data-dir=" + profile, "--window-size=1280,800",
                    "--no-first-run", "--no-default-browser-check", "about:blank"));
            proc = new ProcessBuilder(cmd).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
            ws = http.newWebSocketBuilder().buildAsync(URI.create(pageTarget(profile)), new Listener(pending)).get(10, TimeUnit.SECONDS);
            call("Runtime.enable", "{}");
            call("Page.enable", "{}");
            call("Emulation.setFocusEmulationEnabled", "{\"enabled\":true}");
            call("Page.addScriptToEvaluateOnNewDocument", "{\"source\":" + json(init) + "}");
        }

        String waitFor(String expr, int seconds, String what) throws Exception {
            long until = System.currentTimeMillis() + seconds * 1000L;
            for (;;) {
                String v = eval(expr);
                if (v.startsWith("\"") && v.length() > 2) return v;
                if (System.currentTimeMillis() > until) {
                    throw new IllegalStateException(what + " didn't start: " + eval("JSON.stringify({url:location.href,"
                            + "text:document.body&&document.body.innerText.slice(0,300)})"));
                }
                Thread.sleep(250);
            }
        }

        String eval(String expr) throws Exception {
            String r = call("Runtime.evaluate", "{\"expression\":" + json(expr) + ",\"returnByValue\":true,\"awaitPromise\":true}");
            Matcher m = Pattern.compile("\"value\":((?:\"(?:[^\"\\\\]++|\\\\.)*+\")|[^,}]++)").matcher(r);
            return m.find() ? m.group(1) : r;
        }

        String call(String method, String params) throws Exception {
            return call(method, params, 30);
        }

        String call(String method, String params, int seconds) throws Exception {
            int id = ids.incrementAndGet();
            CompletableFuture<String> f = new CompletableFuture<>();
            pending.put(id, f);
            ws.sendText("{\"id\":" + id + ",\"method\":\"" + method + "\",\"params\":" + params + "}", true).join();
            return f.get(seconds, TimeUnit.SECONDS);
        }

        void shot(Path file) throws Exception {
            String s = call("Page.captureScreenshot", "{\"format\":\"png\"}");
            Matcher sm = Pattern.compile("\"data\":\"([^\"]++)\"").matcher(s);
            if (sm.find()) Files.write(file, java.util.Base64.getDecoder().decode(sm.group(1)));
        }

        void close() {
            try {
                if (ws != null) call("Browser.close", "{}", 5);
            } catch (Exception e) {
                // closing anyway
            }
            if (proc != null) {
                proc.destroy();
                try { proc.waitFor(10, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            }
            if (profile != null) deleteTree(profile);
        }
    }

    static class Listener implements WebSocket.Listener {
        final StringBuilder buf = new StringBuilder();
        final Map<Integer, CompletableFuture<String>> pending;
        static final Pattern ID = Pattern.compile("^\\{\"id\":(\\d++)");

        Listener(Map<Integer, CompletableFuture<String>> pending) { this.pending = pending; }

        @Override
        public CompletionStage<?> onText(WebSocket w, CharSequence data, boolean last) {
            buf.append(data);
            if (last) {
                String msg = buf.toString();
                buf.setLength(0);
                Matcher m = ID.matcher(msg);
                if (m.find()) {
                    CompletableFuture<String> f = pending.remove(Integer.parseInt(m.group(1)));
                    if (f != null) f.complete(msg);
                }
            }
            w.request(1);
            return null;
        }
    }

    /** The page's DevTools socket, from the port the browser picked (DevToolsActivePort in the profile). */
    static String pageTarget(Path profile) throws Exception {
        Path portFile = profile.resolve("DevToolsActivePort");
        for (int i = 0; i < 200; i++) {
            try {
                if (Files.exists(portFile)) {
                    List<String> lines = Files.readAllLines(portFile);
                    if (!lines.isEmpty()) {
                        String list = http.send(java.net.http.HttpRequest.newBuilder(
                                URI.create("http://127.0.0.1:" + lines.get(0).trim() + "/json/list")).build(),
                                java.net.http.HttpResponse.BodyHandlers.ofString()).body();
                        Matcher m = Pattern.compile("\"type\": \"page\"[^}]*?\"webSocketDebuggerUrl\": \"([^\"]++)\"").matcher(list);
                        if (m.find()) return m.group(1);
                    }
                }
            } catch (IOException e) {
                // not up yet
            }
            Thread.sleep(100);
        }
        throw new IllegalStateException("the browser's DevTools did not come up");
    }

    static String json(String s) {
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "") + "\"";
    }

    static void deleteTree(Path p) {
        try (var s = Files.walk(p)) {
            s.sorted(java.util.Comparator.reverseOrder()).forEach(f -> f.toFile().delete());
        } catch (IOException e) {
            // a leftover temp folder
        }
    }
}
