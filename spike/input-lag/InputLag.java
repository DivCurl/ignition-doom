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
import java.util.Base64;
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
 * The input lag test: starts a single-player game on a gateway in headless Chrome (on the GPU),
 * then has spike/input-lag/lag.js turn the view with the mouse many times and time each turn to
 * the gateway's frame stream and to the page's picture. Prints one JSON line.
 *
 *   java spike/input-lag/InputLag.java <gateway base URL> [--samples N] [--label TEXT]
 *        [--console-warp] [--shot FILE] [--browser EXE] [--hz N]
 *
 * --console-warp starts the level through the page console (builds before the play URL took a
 * warp); otherwise the URL's warp=1,1 does. Chrome picks its own DevTools port; each run has a
 * throwaway profile. The host's CPU load is sampled during the measurement.
 */
public class InputLag {

    static final HttpClient http = HttpClient.newHttpClient();
    static final AtomicInteger ids = new AtomicInteger();
    static final Map<Integer, CompletableFuture<String>> pending = new ConcurrentHashMap<>();
    static WebSocket ws;

    public static void main(String[] a) throws Exception {
        if (a.length < 1) {
            System.err.println("usage: java InputLag.java <base URL> [--samples N] [--label TEXT] [--console-warp] [--shot FILE] [--browser EXE] [--hz N]");
            System.exit(2);
        }
        String base = a[0].replaceAll("/+$", "");
        int samples = 60, hz = 240;
        String label = base, shot = null;
        String browser = "C:/Program Files/Google/Chrome/Application/chrome.exe";
        boolean consoleWarp = false;
        for (int i = 1; i < a.length; i++) {
            switch (a[i]) {
                case "--samples": samples = Integer.parseInt(a[++i]); break;
                case "--label": label = a[++i]; break;
                case "--console-warp": consoleWarp = true; break;
                case "--shot": shot = a[++i]; break;
                case "--browser": browser = a[++i]; break;
                case "--hz": hz = Integer.parseInt(a[++i]); break;
                default: throw new IllegalArgumentException("unknown option " + a[i]);
            }
        }
        Path script = Path.of(System.getProperty("lagjs", "spike/input-lag/lag.js"));   // run from the repo root
        String init = "window.LAG_HZ=" + hz + ";\n" + Files.readString(script);

        Path profile = Files.createTempDirectory("doom-inputlag");
        List<String> cmd = new ArrayList<>(List.of(browser, "--headless=new", "--enable-gpu", "--use-angle=default",
                "--remote-debugging-port=0", "--user-data-dir=" + profile, "--window-size=1280,800",
                "--no-first-run", "--no-default-browser-check", "about:blank"));
        Process chrome = new ProcessBuilder(cmd).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        try {
            ws = http.newWebSocketBuilder().buildAsync(URI.create(pageTarget(profile)), new Listener()).get(10, TimeUnit.SECONDS);
            call("Runtime.enable", "{}");
            call("Page.enable", "{}");
            call("Emulation.setFocusEmulationEnabled", "{\"enabled\":true}");
            call("Page.addScriptToEvaluateOnNewDocument", "{\"source\":" + json(init) + "}");
            call("Page.navigate", "{\"url\":" + json(base + "/system/doom/play?wad=DOOM1&skill=2"
                    + (consoleWarp ? "" : "&warp=1,1")) + "}");

            // The play page (after the page that picks the game's id)
            long until = System.currentTimeMillis() + 60_000;
            while (!"true".equals(eval("typeof SESSION_ID==='string' && !!document.getElementById('frame') && document.getElementById('frame').naturalWidth>0"))) {
                if (System.currentTimeMillis() > until) {
                    throw new IllegalStateException("the game didn't start: " + eval("JSON.stringify({url:location.href,title:document.title,"
                            + "sid:typeof SESSION_ID,img:!!document.getElementById('frame'),w:(document.getElementById('frame')||{}).naturalWidth,"
                            + "src:(document.getElementById('frame')||{}).src,text:document.body&&document.body.innerText.slice(0,200)})"));
                }
                Thread.sleep(250);
            }
            if (consoleWarp) {
                eval("fetch('/system/doom/console?session='+SESSION_ID,{method:'POST',headers:{'Content-Type':'application/x-www-form-urlencoded'},body:'command='+encodeURIComponent('warp 1 1')}).then(r=>r.status)");
            }
            Thread.sleep(5000);   // the level loads and the view settles

            // The host's CPU load while measuring
            var os = (com.sun.management.OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean();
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
            String r = call("Runtime.evaluate", "{\"expression\":" + json("doomLag({samples:" + samples + "}).then(r=>JSON.stringify(r))")
                    + ",\"awaitPromise\":true,\"returnByValue\":true,\"timeout\":600000}", 600);
            sampler.interrupt();
            double avg;
            synchronized (load) { avg = load.stream().mapToDouble(Double::doubleValue).average().orElse(-1); }
            Matcher m = Pattern.compile("\"value\":\"((?:[^\"\\\\]++|\\\\.)*+)\"").matcher(r);
            String res = m.find() ? m.group(1).replace("\\\"", "\"").replace("\\\\", "\\") : r;
            System.out.println("{\"label\":" + json(label) + ",\"hostCpu\":" + Math.round(avg * 1000) / 10.0 + ",\"result\":" + res + "}");

            if (shot != null) {
                String s = call("Page.captureScreenshot", "{\"format\":\"png\"}");
                Matcher sm = Pattern.compile("\"data\":\"([^\"]++)\"").matcher(s);
                if (sm.find()) Files.write(Path.of(shot), Base64.getDecoder().decode(sm.group(1)));
            }
            // End the game, so the gateway is idle for the other build's turn
            try {
                if (consoleWarp) {
                    // No End Game route in those builds: quit from the game's menu (Esc, Up to Quit
                    // Game, Enter, Y)
                    eval("(async()=>{const w=ms=>new Promise(r=>setTimeout(r,ms));for(const k of [27,38,13,89]){pressed[k]=true;sendState();await w(150);delete pressed[k];sendState();await w(350);}return 1;})()");
                    Thread.sleep(3000);
                } else {
                    eval("fetch('/system/doom/game/end',{method:'POST',body:new URLSearchParams({session:SESSION_ID})}).then(r=>r.status)");
                }
                Thread.sleep(500);
                if (shot != null) {
                    // The page after the game ended (its overlay over the last frame)
                    Thread.sleep(2500);
                    String s = call("Page.captureScreenshot", "{\"format\":\"png\"}");
                    Matcher sm = Pattern.compile("\"data\":\"([^\"]++)\"").matcher(s);
                    if (sm.find()) Files.write(Path.of(shot.replaceAll("\\.png$", "") + "-ended.png"), Base64.getDecoder().decode(sm.group(1)));
                }
                call("Browser.close", "{}");
            } catch (Exception e) {
                // closing anyway
            }
        } finally {
            chrome.destroy();
            chrome.waitFor(10, TimeUnit.SECONDS);
            deleteTree(profile);
        }
    }

    static String eval(String expr) throws Exception {
        String r = call("Runtime.evaluate", "{\"expression\":" + json(expr) + ",\"returnByValue\":true,\"awaitPromise\":true}");
        Matcher m = Pattern.compile("\"value\":([^,}]++)").matcher(r);
        return m.find() ? m.group(1) : r;
    }

    static String call(String method, String params) throws Exception {
        return call(method, params, 30);
    }

    static String call(String method, String params, int seconds) throws Exception {
        int id = ids.incrementAndGet();
        CompletableFuture<String> f = new CompletableFuture<>();
        pending.put(id, f);
        ws.sendText("{\"id\":" + id + ",\"method\":\"" + method + "\",\"params\":" + params + "}", true).join();
        return f.get(seconds, TimeUnit.SECONDS);
    }

    static class Listener implements WebSocket.Listener {
        final StringBuilder buf = new StringBuilder();
        static final Pattern ID = Pattern.compile("^\\{\"id\":(\\d++)");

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

    /** The page's DevTools socket, from the port Chrome picked (DevToolsActivePort in the profile). */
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
