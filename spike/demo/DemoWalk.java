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
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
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
 * The live data demo's walk, headless: one Chrome at 1920x1080 opens the DoomShowcase dashboard (the
 * game in its frame on the left), and plays E1M1 through it with the keyboard as a presenter would,
 * clicking the dashboard's Game Link buttons between: move, take damage from spawned imps until the
 * player dies (Man Down), start over, fire the chaingun at more imps until the Lead Smelter overheats, send a
 * message, pause and resume, walk to the exit (noclip, steered by the player's position) and leave
 * the level, go on to E1M2, trip the Windup Furnace (the banner and Doom's red pulse), acknowledge
 * and clear it. A picture of the dashboard (and one of the game alone) at each step, and the demo's
 * state route logged.
 *
 *   java DemoWalk.java <chrome.exe> <gateway base url> <out dir>
 *
 * Environment: DEMO_CHROME_GPU=1 (default) draws with the machine's default GPU, 0 with SwiftShader.
 * Chrome picks its own DevTools port.
 */
public class DemoWalk {
    static final HttpClient HTTP = HttpClient.newHttpClient();
    static WebSocket ws;
    static final AtomicInteger ids = new AtomicInteger();
    static final Map<Integer, CompletableFuture<String>> pending = new ConcurrentHashMap<>();
    static long started;
    static String base, session;
    static Path out;

    // E1M1's exit switch (linedef 330, special 11: x 2912, y -4800 to -4736, its front facing east)
    static final double EXIT_X = 2946, EXIT_Y = -4768, EXIT_FACING = 180;
    // Where the game sits on the dashboard at 1920x1080 (the Inline Frame), for the clicks and the crops
    static int gameX, gameY, gameW, gameH;

    public static void main(String[] a) throws Exception {
        String chrome = a[0];
        base = a[1];
        out = Path.of(a[2]);
        Files.createDirectories(out);
        Path profile = Files.createTempDirectory("doomdemo-chrome-");
        List<String> cmd = new ArrayList<>(List.of(chrome, "--headless=new", "--remote-debugging-port=0", "--user-data-dir=" + profile,
                "--window-size=1920,1080", "--mute-audio", "--autoplay-policy=no-user-gesture-required", "--hide-scrollbars"));
        if (!"0".equals(System.getenv("DEMO_CHROME_GPU"))) {
            cmd.addAll(List.of("--use-angle=d3d11", "--enable-gpu", "--ignore-gpu-blocklist"));
        } else {
            cmd.addAll(List.of("--use-angle=swiftshader", "--enable-unsafe-swiftshader"));
        }
        cmd.add("about:blank");
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).redirectOutput(out.resolve("chrome.log").toFile()).start();
        // A walk that hangs (a step waiting on a game that went wrong) ends after 7 minutes, Chrome with it
        Thread watchdog = new Thread(() -> {
            try {
                Thread.sleep(420_000);
                say("TIMED OUT: the walk took over 7 minutes");
                p.descendants().forEach(ProcessHandle::destroyForcibly);
                p.destroyForcibly();
                System.exit(2);
            } catch (InterruptedException e) {
                // the walk ended
            }
        });
        watchdog.setDaemon(true);
        watchdog.start();
        try {
            connect(profile);
            call("Runtime.enable", "{}");
            call("Page.enable", "{}");
            // The page at exactly 1920x1080, as a presenter's screen in full screen
            call("Emulation.setDeviceMetricsOverride", "{\"width\":1920,\"height\":1080,\"deviceScaleFactor\":1,\"mobile\":false}");
            started = System.currentTimeMillis();
            walk();
        } finally {
            try {
                call("Browser.close", "{}");
            } catch (Exception e) {
                // killed below
            }
            p.waitFor(5, TimeUnit.SECONDS);
            p.destroyForcibly();
        }
    }

    static void walk() throws Exception {
        call("Page.navigate", "{\"url\":" + quote(base + "/data/perspective/client/DoomShowcase/overview") + "}");
        say("loading the dashboard");
        // The game's frame and its session
        for (int i = 0; i < 60 && (session == null || session.isEmpty()); i++) {
            Thread.sleep(500);
            String src = eval("(document.querySelector('iframe')||{}).src||''");
            Matcher m = Pattern.compile("session=([0-9a-f-]{36})").matcher(src);
            session = m.find() ? m.group(1) : null;
        }
        if (session == null) {
            throw new IllegalStateException("no game frame on the dashboard");
        }
        String box = eval("(()=>{const b=document.querySelector('iframe').getBoundingClientRect();return [b.x,b.y,b.width,b.height].map(Math.round).join(',')})()");
        String[] bx = box.split(",");
        gameX = Integer.parseInt(bx[0]);
        gameY = Integer.parseInt(bx[1]);
        gameW = Integer.parseInt(bx[2]);
        gameH = Integer.parseInt(bx[3]);
        say("game " + session + " at " + box);
        waitFor("the player in E1M1", s -> s.contains("\"state\":0"), 40);
        Thread.sleep(7000);   // the start-up sequence runs to the end
        shot("01-start");

        // Move: the pump runs, the fans spin, the flow follows the speed
        focusGame();
        key("up", true);
        Thread.sleep(900);
        key("right", true);
        Thread.sleep(250);
        key("right", false);
        Thread.sleep(500);
        shot("02-moving");
        key("up", false);
        Thread.sleep(1500);

        // A message on the player's screen, from Perspective
        clickButton("Send");
        Thread.sleep(700);
        shot("03-message");

        // Imps in front of the player, again and again until the player is down
        for (int i = 0; i < 6; i++) {
            clickButton("Spawn");
            Thread.sleep(2300);
            if (i == 1) {
                shot("04-hurt");
            }
            if (state().contains("\"alive\":false")) {
                break;
            }
        }
        waitFor("the player down", s -> s.contains("\"alive\":false"), 60);
        Thread.sleep(2500);
        shot("05-down");

        // Back in: Use starts the level over (the start-up sequence)
        focusGame();
        key("space", 150);
        waitFor("the player back", s -> s.contains("\"alive\":true") && s.contains("\"state\":0"), 20);
        Thread.sleep(2500);
        shot("06-restart");

        // Fire: every weapon (IDKFA), the chaingun, ten seconds of it at imps in front of the player:
        // the Lead Smelter overheats, and the kills count as units produced. God mode (IDDQD) from
        // here on, so the walk to the exit can't end in another death
        typeCheat("iddqd");
        Thread.sleep(300);
        typeCheat("idkfa");
        Thread.sleep(400);
        key("4", 120);
        Thread.sleep(300);
        clickButton("Spawn");
        Thread.sleep(600);
        focusGame();
        key("ctrl", true);
        Thread.sleep(9000);
        shot("07-firing");
        key("ctrl", false);
        Thread.sleep(3000);
        shot("08-overheat");

        // Pause from Perspective, then resume
        clickButton("Pause");
        Thread.sleep(1800);
        shot("09-paused");
        Thread.sleep(800);
        clickButton("Resume");
        Thread.sleep(1500);

        // To the exit: noclip, steered by the player's own position, then Use on the switch
        focusGame();
        typeCheat("idspispopd");
        Thread.sleep(500);
        goTo(EXIT_X, EXIT_Y, 18);
        face(EXIT_FACING);
        key("space", 150);
        waitFor("the intermission", s -> s.contains("\"state\":1"), 15);
        Thread.sleep(3000);
        shot("10-exit");

        // On to E1M2: a new level, its start-up
        key("space", 150);
        Thread.sleep(1500);
        key("space", 150);
        waitFor("E1M2", s -> s.contains("\"state\":0"), 20);
        Thread.sleep(3000);
        shot("11-next-level");

        // The manual trip: the Windup Furnace past its limit, the banner and the game's red pulse
        clickButton("Trip");
        Thread.sleep(23000);
        shot("12-trip");
        Thread.sleep(1000);
        shot("12-trip-b");
        // Acknowledge it in the alarm table, then clear the trip
        say("ack " + eval("(()=>{const h=[...document.querySelectorAll('*')].filter(e=>e.children.length===0&&e.textContent.trim()==='Integral Windup');"
                + "if(!h.length)return 'no row';const r=h[0].closest('.ia_table__body__row');if(!r)return 'no table row';"
                + "const c=r.querySelector('label.ia_checkbox, .ia_checkbox, input[type=checkbox]');if(c)c.click();"
                + "setTimeout(()=>{const b=document.querySelector('button.ackAlarmsButton, .ackAlarmsButton');if(b)b.click()},700);return 'acknowledging'})()"));
        Thread.sleep(3000);
        shot("13-acked");
        clickButton("Clear");
        Thread.sleep(35000);
        shot("14-cleared");
        say("done; state " + state());
    }

    // ---------------------------------------------------------------- the game

    static void focusGame() throws Exception {
        mouse("mouseMoved", gameX + gameW / 2, gameY + gameH / 2);
        Thread.sleep(50);
        mouse("mousePressed", gameX + gameW / 2, gameY + gameH / 2);
        Thread.sleep(50);
        mouse("mouseReleased", gameX + gameW / 2, gameY + gameH / 2);
        Thread.sleep(300);
        // Esc leaves the pointer lock a click may have taken, so the frame keeps the keys and the page its cursor
        say("focus game");
    }

    /** The cheat's letters, a key each (the game reads them as typed). */
    static void typeCheat(String s) throws Exception {
        for (char c : s.toCharArray()) {
            key(String.valueOf(c), 60);
            Thread.sleep(40);
        }
        say("typed " + s);
    }

    /** Turns to a heading (Doom's degrees: 0 east, counterclockwise), within 4 degrees. */
    static void face(double want) throws Exception {
        for (int i = 0; i < 30; i++) {
            double ang = num(state(), "angle");
            double d = ((want - ang) % 360 + 540) % 360 - 180;   // + is counterclockwise: left
            if (Math.abs(d) < 4) {
                return;
            }
            String k = d > 0 ? "left" : "right";
            // A tap turns slowly (about 1.4 degrees a tic for the first 6 tics), a hold fast (about 5.6)
            long ms = Math.abs(d) < 12 ? 40 : Math.min(600, (long) (Math.abs(d) / 5.6 * 28 * 0.8));
            key(k, ms);
            Thread.sleep(250);
        }
        say("face " + want + ": gave up at " + num(state(), "angle"));
    }

    /** Walks to a point (noclip), facing it, in steps. */
    static void goTo(double x, double y, double within) throws Exception {
        for (int i = 0; i < 60; i++) {
            String s = state();
            double px = num(s, "x"), py = num(s, "y");
            double dist = Math.hypot(x - px, y - py);
            if (dist < within) {
                say(String.format("at %.0f,%.0f (%.0f from the target)", px, py, dist));
                return;
            }
            face(Math.toDegrees(Math.atan2(y - py, x - px)));
            // Running (about 550 units a second) while far; close by, short walking taps, as the
            // player slides on after a key's release (and past a wall, in noclip)
            boolean far = dist > 160;
            long ms = far ? (long) Math.min(1500, dist / 550.0 * 1000 * 0.7) : 60;
            if (far) {
                key("shift", true);
            }
            key("up", ms);
            if (far) {
                key("shift", false);
            }
            Thread.sleep(350);
        }
        say("goTo: gave up at " + state());
    }

    // ---------------------------------------------------------------- the dashboard

    static void clickButton(String prefix) throws Exception {
        String r = eval("(()=>{const b=[...document.querySelectorAll('button')].find(x=>x.innerText.trim().startsWith(" + quote(prefix)
                + "));if(!b)return 'none';const r=b.getBoundingClientRect();return Math.round(r.x+r.width/2)+','+Math.round(r.y+r.height/2)})()");
        if (!r.contains(",")) {
            say("no button " + prefix);
            return;
        }
        int x = Integer.parseInt(r.split(",")[0]), y = Integer.parseInt(r.split(",")[1]);
        mouse("mouseMoved", x, y);
        Thread.sleep(40);
        mouse("mousePressed", x, y);
        Thread.sleep(40);
        mouse("mouseReleased", x, y);
        Thread.sleep(400);
        say("clicked " + prefix + ": " + eval("(()=>{const e=[...document.querySelectorAll('*')].find(x=>x.children.length===0&&/DemoLink\\//.test(x.textContent));return e?e.textContent:''})()"));
    }

    static String state() throws Exception {
        return HTTP.send(HttpRequest.newBuilder(URI.create(base + "/system/doom/demo/state?session=" + session)).build(),
                HttpResponse.BodyHandlers.ofString()).body();
    }

    interface Test {
        boolean ok(String s);
    }

    static void waitFor(String what, Test t, int seconds) throws Exception {
        long end = System.currentTimeMillis() + seconds * 1000L;
        String s = "";
        while (System.currentTimeMillis() < end) {
            s = state();
            int i = s.indexOf("\"player\":");
            String player = i < 0 ? "" : s.substring(i);
            if (t.ok(player)) {
                say(what + ": " + player);
                return;
            }
            Thread.sleep(300);
        }
        say("TIMED OUT waiting for " + what + ": " + s);
    }

    static double num(String s, String k) {
        int i = s.indexOf("\"player\":");
        Matcher m = Pattern.compile("\"" + k + "\":(-?[0-9.]+)").matcher(i < 0 ? s : s.substring(i));
        return m.find() ? Double.parseDouble(m.group(1)) : Double.NaN;
    }

    // ---------------------------------------------------------------- DevTools

    static void connect(Path profile) throws Exception {
        String target = null;
        for (int i = 0; i < 75 && target == null; i++) {
            Thread.sleep(200);
            try {
                Path active = profile.resolve("DevToolsActivePort");
                if (!Files.exists(active)) {
                    continue;
                }
                List<String> lines = Files.readAllLines(active);
                if (lines.isEmpty() || lines.get(0).isBlank()) {
                    continue;
                }
                String json = HTTP.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + lines.get(0).trim() + "/json")).build(),
                        HttpResponse.BodyHandlers.ofString()).body();
                Matcher m = Pattern.compile("\"type\": \"page\"[\\s\\S]*?\"webSocketDebuggerUrl\": \"([^\"]+)\"").matcher(json);
                if (m.find()) {
                    target = m.group(1);
                }
            } catch (IOException e) {
                // not up yet
            }
        }
        if (target == null) {
            throw new IllegalStateException("Chrome's DevTools endpoint didn't come up");
        }
        ws = HTTP.newWebSocketBuilder().buildAsync(URI.create(target), new Listener()).get(10, TimeUnit.SECONDS);
    }

    static void say(String s) {
        System.out.printf("[%6.1f s] %s%n", (System.currentTimeMillis() - started) / 1000.0, s);
    }

    static final Map<String, Object[]> KEYS = Map.ofEntries(
            Map.entry("space", new Object[] {" ", "Space", 32}), Map.entry("enter", new Object[] {"Enter", "Enter", 13}),
            Map.entry("escape", new Object[] {"Escape", "Escape", 27}), Map.entry("ctrl", new Object[] {"Control", "ControlLeft", 17}),
            Map.entry("shift", new Object[] {"Shift", "ShiftLeft", 16}),
            Map.entry("up", new Object[] {"ArrowUp", "ArrowUp", 38}), Map.entry("down", new Object[] {"ArrowDown", "ArrowDown", 40}),
            Map.entry("left", new Object[] {"ArrowLeft", "ArrowLeft", 37}), Map.entry("right", new Object[] {"ArrowRight", "ArrowRight", 39}));

    static void key(String name, long holdMs) throws Exception {
        key(name, true);
        Thread.sleep(holdMs);
        key(name, false);
    }

    static void key(String name, boolean down) throws Exception {
        Object[] k = KEYS.get(name);
        if (k == null) {
            char c = name.charAt(0);
            String code = Character.isDigit(c) ? "Digit" + c : "Key" + Character.toUpperCase(c);
            k = new Object[] {String.valueOf(c), code, (int) Character.toUpperCase(c)};
        }
        call("Input.dispatchKeyEvent", "{\"type\":\"" + (down ? "keyDown" : "keyUp") + "\",\"key\":" + quote((String) k[0])
                + ",\"code\":\"" + k[1] + "\",\"windowsVirtualKeyCode\":" + k[2] + ",\"nativeVirtualKeyCode\":" + k[2] + "}");
    }

    static void mouse(String type, int x, int y) throws Exception {
        call("Input.dispatchMouseEvent", "{\"type\":\"" + type + "\",\"x\":" + x + ",\"y\":" + y + ",\"button\":\"left\",\"clickCount\":1}");
    }

    /** The dashboard, and the game alone (its frame's area). */
    static void shot(String name) throws Exception {
        save(call("Page.captureScreenshot", "{\"format\":\"png\"}"), out.resolve(name + ".png"));
        save(call("Page.captureScreenshot", "{\"format\":\"png\",\"clip\":{\"x\":" + gameX + ",\"y\":" + gameY + ",\"width\":" + gameW
                + ",\"height\":" + gameH + ",\"scale\":1}}"), out.resolve(name + "-game.png"));
        say("shot " + name + "  state " + state());
    }

    static void save(String r, Path file) throws IOException {
        Matcher m = Pattern.compile("\"data\":\"([^\"]+)\"").matcher(r);
        if (m.find()) {
            Files.write(file, Base64.getDecoder().decode(m.group(1)));
        }
    }

    static String eval(String expr) throws Exception {
        String r = call("Runtime.evaluate", "{\"expression\":" + quote(expr) + ",\"returnByValue\":true}");
        Matcher m = Pattern.compile("\"value\":(\"(?:[^\"\\\\]++|\\\\.)*+\"|[^,}]+)").matcher(r);
        if (!m.find()) {
            return r;
        }
        String v = m.group(1);
        return v.startsWith("\"") ? v.substring(1, v.length() - 1).replace("\\\"", "\"") : v;
    }

    static String quote(String s) {
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    static String call(String method, String params) throws Exception {
        int id = ids.incrementAndGet();
        CompletableFuture<String> f = new CompletableFuture<>();
        pending.put(id, f);
        ws.sendText("{\"id\":" + id + ",\"method\":\"" + method + "\",\"params\":" + params + "}", true).get();
        return f.get(30, TimeUnit.SECONDS);
    }

    static final class Listener implements WebSocket.Listener {
        private final StringBuilder buf = new StringBuilder();

        @Override
        public CompletionStage<?> onText(WebSocket w, CharSequence data, boolean last) {
            buf.append(data);
            if (last) {
                String msg = buf.toString();
                buf.setLength(0);
                Matcher m = Pattern.compile("^\\{\"id\":(\\d+),").matcher(msg);
                if (m.find()) {
                    CompletableFuture<String> f = pending.remove(Integer.parseInt(m.group(1)));
                    if (f != null) {
                        f.complete(msg);
                    }
                }
            }
            w.request(1);
            return null;
        }
    }
}
