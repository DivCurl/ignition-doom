// Copyright (C) 2026 Mike Dillmann (DivCurl)
// GNU General Public License v3 or later; see LICENSE.
//
// A headless Chrome run from a script of steps (spike/proxy/Drive.java plus typing), for the cheat
// codes typed on the play page. Chrome on the GPU (--use-angle=default), its DevTools port picked
// by Chrome itself.
//
// Usage: java spike/cheats/CheatDrive.java <steps file> [--browser EXE]
// Steps, one a line (# comments):
//   init JS                 run on every new document before its scripts
//   open URL                navigate the tab
//   wait SECONDS JS         until JS is true (prints "wait ok" or "wait TIMEOUT")
//   eval JS                 prints its value (promises awaited)
//   sleep MS
//   key CODE HOLD_MS        press and release a key (Windows virtual key code) on the focused element
//   type TEXT HOLD GAP      type letters and digits as a person does: a key goes down every GAP ms
//                           and is held HOLD ms, so HOLD > GAP overlaps the keys (fast typing)
//   shot FILE               PNG screenshot
// The page's console lines are printed as "console: ...".
import java.io.IOException;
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

public class CheatDrive {

    static final HttpClient http = HttpClient.newHttpClient();
    static final AtomicInteger ids = new AtomicInteger();
    static final Map<Integer, CompletableFuture<String>> pending = new ConcurrentHashMap<>();
    static WebSocket ws;

    public static void main(String[] a) throws Exception {
        String browser = "C:/Program Files/Google/Chrome/Application/chrome.exe";
        for (int i = 1; i < a.length; i++) {
            if (a[i].equals("--browser")) browser = a[++i];
        }
        List<String> steps = Files.readAllLines(Path.of(a[0]));
        Path profile = Files.createTempDirectory("doom-drive");
        Process chrome = new ProcessBuilder(browser, "--headless=new", "--enable-gpu", "--use-angle=default",
                "--remote-debugging-port=0", "--user-data-dir=" + profile, "--window-size=1600,1000",
                "--autoplay-policy=no-user-gesture-required",
                "--no-first-run", "--no-default-browser-check", "about:blank")
                .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        try {
            ws = http.newWebSocketBuilder().buildAsync(URI.create(pageTarget(profile)), new Listener()).get(10, TimeUnit.SECONDS);
            call("Runtime.enable", "{}");
            call("Page.enable", "{}");
            call("Emulation.setFocusEmulationEnabled", "{\"enabled\":true}");
            for (String line : steps) {
                line = line.strip();
                if (line.isEmpty() || line.startsWith("#")) continue;
                String[] p = line.split(" ", 2);
                String rest = p.length > 1 ? p[1] : "";
                switch (p[0]) {
                    case "init":
                        call("Page.addScriptToEvaluateOnNewDocument", "{\"source\":" + json(rest) + "}");
                        break;
                    case "open":
                        call("Page.navigate", "{\"url\":" + json(rest) + "}");
                        break;
                    case "wait": {
                        String[] q = rest.split(" ", 2);
                        long until = System.currentTimeMillis() + (long) (Double.parseDouble(q[0]) * 1000);
                        boolean ok = false;
                        while (System.currentTimeMillis() < until) {
                            try {
                                if ("true".equals(eval(q[1]))) { ok = true; break; }
                            } catch (Exception e) {
                                // navigating
                            }
                            Thread.sleep(250);
                        }
                        out("wait " + (ok ? "ok" : "TIMEOUT") + ": " + q[1]);
                        break;
                    }
                    case "eval":
                        out("eval " + eval(rest));
                        break;
                    case "sleep":
                        Thread.sleep(Long.parseLong(rest.trim()));
                        break;
                    case "key": {
                        String[] q = rest.trim().split(" ");
                        int code = Integer.parseInt(q[0]);
                        call("Input.dispatchKeyEvent", "{\"type\":\"rawKeyDown\",\"windowsVirtualKeyCode\":" + code + ",\"nativeVirtualKeyCode\":" + code + "}");
                        Thread.sleep(q.length > 1 ? Long.parseLong(q[1]) : 100);
                        call("Input.dispatchKeyEvent", "{\"type\":\"keyUp\",\"windowsVirtualKeyCode\":" + code + ",\"nativeVirtualKeyCode\":" + code + "}");
                        break;
                    }
                    case "type": {
                        String[] q = rest.trim().split(" ");
                        String text = q[0].toUpperCase();
                        long hold = Long.parseLong(q[1]), gap = Long.parseLong(q[2]);
                        // Every key's down and up on one timeline, sent in time order
                        List<long[]> evs = new ArrayList<>();   // {time, code, down}
                        for (int i = 0; i < text.length(); i++) {
                            long up = i * gap + hold;
                            // A finger can't press a key it still holds: the key is let go before
                            // the same letter comes again
                            int again = text.indexOf(text.charAt(i), i + 1);
                            if (again > 0) up = Math.min(up, again * gap - Math.min(15, gap / 2));
                            evs.add(new long[] {i * gap, text.charAt(i), 1});
                            evs.add(new long[] {up, text.charAt(i), 0});
                        }
                        evs.sort((x, y) -> x[0] != y[0] ? Long.compare(x[0], y[0]) : Long.compare(x[2], y[2]));
                        long t0 = System.nanoTime();
                        for (long[] e : evs) {
                            long wait = e[0] - (System.nanoTime() - t0) / 1_000_000;
                            if (wait > 0) Thread.sleep(wait);
                            int code = (int) e[1];
                            String ch = String.valueOf((char) Character.toLowerCase(code));
                            String keyCode = Character.isDigit(code) ? "Digit" + (char) code : "Key" + (char) code;
                            call("Input.dispatchKeyEvent", "{\"type\":\"" + (e[2] == 1 ? "rawKeyDown" : "keyUp")
                                    + "\",\"windowsVirtualKeyCode\":" + code + ",\"nativeVirtualKeyCode\":" + code
                                    + ",\"key\":\"" + ch + "\",\"code\":\"" + keyCode + "\"}");
                        }
                        out("typed " + text);
                        break;
                    }
                    case "shot": {
                        String s = call("Page.captureScreenshot", "{\"format\":\"png\"}");
                        Matcher sm = Pattern.compile("\"data\":\"([^\"]++)\"").matcher(s);
                        if (sm.find()) Files.write(Path.of(rest.trim()), Base64.getDecoder().decode(sm.group(1)));
                        out("shot " + rest.trim());
                        break;
                    }
                    default:
                        throw new IllegalArgumentException("unknown step " + line);
                }
            }
            try { call("Browser.close", "{}"); } catch (Exception e) { /* closing anyway */ }
        } finally {
            chrome.destroy();
            chrome.waitFor(10, TimeUnit.SECONDS);
            deleteTree(profile);
        }
    }

    static synchronized void out(String s) {
        System.out.println(s);
        System.out.flush();
    }

    static String eval(String expr) throws Exception {
        String r = call("Runtime.evaluate", "{\"expression\":" + json(expr) + ",\"returnByValue\":true,\"awaitPromise\":true}", 60);
        Matcher m = Pattern.compile("\"value\":((?:\"(?:[^\"\\\\]++|\\\\.)*+\")|[^,}]++)").matcher(r);
        if (m.find()) return m.group(1);
        Matcher ex = Pattern.compile("\"description\":\"((?:[^\"\\\\]++|\\\\.)*+)\"").matcher(r);
        return ex.find() ? "ERROR " + ex.group(1) : "undefined";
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
        static final Pattern CONSOLE = Pattern.compile("\"method\":\"Runtime.consoleAPICalled\".*?\"args\":\\[\\{\"type\":\"string\",\"value\":\"((?:[^\"\\\\]++|\\\\.)*+)\"");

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
                } else {
                    Matcher c = CONSOLE.matcher(msg);
                    if (c.find()) out("console: " + c.group(1));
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
