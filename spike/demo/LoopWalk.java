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
 * TIC-101's walk, headless: one Chrome at 1920x1080 opens the DoomShowcase dashboard and plays E1M1
 * through it as a presenter closing the loop would: god mode and full ammo, the pistol in hand, and
 * single rounds paced by the mirror's PV against SP until the Lead Smelter sits in its band; the
 * setpoint's automatic step; two clicks on the faceplate's stepper; a few seconds of changing
 * weapons back and forth (the weapon can't fire: WINDUP, PV sags); two rockets (an overshoot into
 * Lead Smelter Overheat); back in the band. A picture of the dashboard (and one of the game with its
 * mirror) at each step, and the demo's state 4 times a second in loop-state.jsonl.
 *
 *   java LoopWalk.java <chrome.exe> <gateway base url> <out dir>
 *
 * Environment: DEMO_CHROME_GPU=1 (default) draws with the machine's default GPU, 0 with SwiftShader.
 * Chrome picks its own DevTools port.
 */
public class LoopWalk {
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
        Path profile = Files.createTempDirectory("doomloop-chrome-");
        List<String> cmd = new ArrayList<>(List.of(chrome, "--headless=new", "--remote-debugging-port=0", "--user-data-dir=" + profile,
                "--window-size=1920,1080", "--mute-audio", "--autoplay-policy=no-user-gesture-required", "--hide-scrollbars"));
        if (!"0".equals(System.getenv("DEMO_CHROME_GPU"))) {
            cmd.addAll(List.of("--use-angle=d3d11", "--enable-gpu", "--ignore-gpu-blocklist"));
        } else {
            cmd.addAll(List.of("--use-angle=swiftshader", "--enable-unsafe-swiftshader"));
        }
        cmd.add("about:blank");
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).redirectOutput(out.resolve("chrome.log").toFile()).start();
        // A walk that hangs (a step waiting on a game that went wrong) ends after 10 minutes, Chrome with it
        Thread watchdog = new Thread(() -> {
            try {
                Thread.sleep(600_000);
                say("TIMED OUT: the walk took over 10 minutes");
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
        logger.start();
        shot("loop-01-start");

        // God mode (no deaths in the walk) and full ammo; the pistol in hand
        focusGame();
        typeCheat("iddqd");
        Thread.sleep(300);
        typeCheat("idfa");
        Thread.sleep(300);
        key("2", 120);
        Thread.sleep(1200);

        // The presenter holds TIC-101 in its band with the pistol: single rounds, paced by the gap
        // between PV and SP (the state route four times a second, as a player reads the mirror)
        presenter.start();
        waitMirror("in the band for 12 s", m -> inBandFor(m, 12), 120);
        shot("loop-02-hold");

        // The setpoint's automatic step (45 s after the player was featured, nobody having written it)
        if (mirror().get("sp") == 72.0) {
            waitMirror("an automatic step", m -> m.get("sp") != 72.0, 90);
            Thread.sleep(9000);
        } else {
            say("the automatic step came while the band was held: " + mirror());
        }
        shot("loop-03-autostep");

        // The dashboard's stepper: two clicks 2.6 s apart, toward the middle of 64 to 74
        double sp = mirror().get("sp");
        String sign = sp >= 72 ? "−" : "+";
        presenter.hold = true;   // the trigger let go before the dashboard takes the keyboard
        Thread.sleep(300);
        clickButtonExact(sign);
        Thread.sleep(2600);
        clickButtonExact(sign);
        Thread.sleep(400);
        focusGame();
        presenter.hold = false;
        Thread.sleep(12000);
        shot("loop-04-spwrite");

        // Windup: the presenter fumbles weapons for a few seconds (pistol, shotgun, pistol, ...):
        // the weapon can't fire while it goes down and comes up, OUT is pinned at 0 and PV sags
        presenter.hold = true;
        Thread.sleep(400);
        long end = System.currentTimeMillis() + 5000;
        boolean shotgun = true;
        boolean took = false;
        while (System.currentTimeMillis() < end) {
            key(shotgun ? "3" : "2", 80);
            shotgun = !shotgun;
            Thread.sleep(420);
            if (!took && System.currentTimeMillis() > end - 2600) {
                took = true;
                shot("loop-05-windup");
            }
        }
        key("2", 80);
        Thread.sleep(1200);
        presenter.hold = false;
        Thread.sleep(15000);

        // Overshoot: a rocket at the far wall (the rocket launcher is the bluntest valve there is)
        presenter.hold = true;
        typeCheat("idkfa");
        Thread.sleep(300);
        key("5", 100);
        Thread.sleep(1500);
        key("ctrl", 100);
        waitMirror("Lead Smelter Overheat", m -> m.get("pv") > 76.5, 20);
        Thread.sleep(3500);
        shot("loop-06-overshoot");
        key("2", 100);
        Thread.sleep(1500);
        presenter.hold = false;
        waitMirror("back in the band", m -> Math.abs(m.get("pv") - m.get("sp")) < 1.5, 90);
        Thread.sleep(8000);
        shot("loop-07-after");
        presenter.stop = true;
        logger.stop = true;
        say("done; state " + state());
    }

    // ---------------------------------------------------------------- the presenter at the trigger

    /** TIC-101 as the state route has it now: pv, sp, out, pid, windup (1/0), iae, iaePid, inTol, inTolPid. */
    static Map<String, Double> mirror() throws Exception {
        String s = state();
        Map<String, Double> m = new java.util.HashMap<>();
        for (String k : new String[] {"pv", "sp", "out", "pid", "iae", "iaePid", "inTol", "inTolPid", "windupZ3"}) {
            Matcher x = Pattern.compile("\"" + k + "\":(-?[0-9.]+)").matcher(s);
            m.put(k, x.find() ? Double.parseDouble(x.group(1)) : Double.NaN);
        }
        m.put("windup", s.contains("\"windup\":true") ? 1.0 : 0.0);
        m.put("alarm", s.contains("\"high\":true") ? 1.0 : 0.0);
        return m;
    }

    static int inBandCount;

    static boolean inBandFor(Map<String, Double> m, int seconds) {
        inBandCount = Math.abs(m.get("pv") - m.get("sp")) <= 1.5 ? inBandCount + 1 : 0;
        return inBandCount * 0.3 >= seconds;
    }

    interface MirrorTest {
        boolean ok(Map<String, Double> m);
    }

    static void waitMirror(String what, MirrorTest t, int seconds) throws Exception {
        long end = System.currentTimeMillis() + seconds * 1000L;
        Map<String, Double> m = null;
        while (System.currentTimeMillis() < end) {
            m = mirror();
            if (t.ok(m)) {
                say(what + ": " + m);
                return;
            }
            Thread.sleep(300);
        }
        say("TIMED OUT waiting for " + what + ": " + m);
    }

    /**
     * A presenter who reads the mirror and fires single pistol rounds: the rate a PI on what they see
     * asks for (with their own, rougher gains), a round whenever enough has built up and the pistol
     * is ready (14 tics between rounds). Holds off while told to.
     */
    static final class Presenter extends Thread {
        volatile boolean stop, hold;

        Presenter() {
            setDaemon(true);
        }

        @Override
        public void run() {
            double acc = 0, integ = 20, last = Double.NaN;
            boolean down = false;
            long lastT = System.currentTimeMillis();
            while (!stop) {
                try {
                    Map<String, Double> m = mirror();
                    long now = System.currentTimeMillis();
                    double dt = (now - lastT) / 1000.0;
                    lastT = now;
                    double pv = m.get("pv"), sp = m.get("sp");
                    double slope = Double.isNaN(last) || dt <= 0 ? 0 : (pv - last) / dt;
                    last = pv;
                    double e = sp - pv;
                    double u = Math.max(0, Math.min(30, 4.0 * e - 6.0 * slope + integ));
                    if (!hold && u > 0 && u < 30) {
                        integ = Math.max(0, Math.min(30, integ + 4.0 * e * dt / 10.0));
                    }
                    // Rounds owed (12 %.s each); the trigger held fires 2.5 a second (a tapped pistol
                    // manages only about 1.8, as it waits for the gun to come back to ready)
                    acc += (hold ? 0 : u / 12.0 * dt) - (down ? 2.5 * dt : 0);
                    boolean want = !hold && (down ? acc > -0.2 : acc > 0.6);
                    if (want != down) {
                        down = want;
                        key("ctrl", down);
                    }
                    if (hold) {
                        acc = 0;
                    }
                    Thread.sleep(120);
                } catch (Exception x) {
                    say("presenter: " + x);
                }
            }
        }
    }

    static final Presenter presenter = new Presenter();

    /** The demo's state 4 times a second into loop-state.jsonl, for the summary. */
    static final class StateLog extends Thread {
        volatile boolean stop;

        StateLog() {
            setDaemon(true);
        }

        @Override
        public void run() {
            try (java.io.BufferedWriter w = Files.newBufferedWriter(out.resolve("loop-state.jsonl"))) {
                while (!stop) {
                    w.write("{\"t\":" + (System.currentTimeMillis() - started) / 1000.0 + ",\"s\":" + state() + "}\n");
                    w.flush();
                    Thread.sleep(250);
                }
            } catch (Exception x) {
                say("state log: " + x);
            }
        }
    }

    static final StateLog logger = new StateLog();

    static void clickButtonExact(String label) throws Exception {
        String r = eval("(()=>{const b=[...document.querySelectorAll('button')].find(x=>x.innerText.trim()===" + quote(label)
                + ");if(!b)return 'none';const r=b.getBoundingClientRect();return Math.round(r.x+r.width/2)+','+Math.round(r.y+r.height/2)})()");
        if (!r.contains(",")) {
            say("no button " + label);
            return;
        }
        int x = Integer.parseInt(r.split(",")[0]), y = Integer.parseInt(r.split(",")[1]);
        mouse("mouseMoved", x, y);
        Thread.sleep(40);
        mouse("mousePressed", x, y);
        Thread.sleep(40);
        mouse("mouseReleased", x, y);
        Thread.sleep(400);
        say("clicked " + label + ": " + eval("(()=>{const e=[...document.querySelectorAll('*')].find(x=>x.children.length===0&&/DemoLink\\//.test(x.textContent));return e?e.textContent:''})()"));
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
        synchronized (ws) {
            ws.sendText("{\"id\":" + id + ",\"method\":\"" + method + "\",\"params\":" + params + "}", true).get();
        }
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
