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

import com.doom.common.ISessionRunner;
import com.inductiveautomation.ignition.common.alarming.AlarmEvent;
import com.inductiveautomation.ignition.common.alarming.AlarmFilter;
import com.inductiveautomation.ignition.common.alarming.AlarmPriority;
import com.inductiveautomation.ignition.common.config.BoundPropertySet;
import com.inductiveautomation.ignition.common.gson.Gson;
import com.inductiveautomation.ignition.common.gson.JsonParser;
import com.inductiveautomation.ignition.common.model.values.QualityCode;
import com.inductiveautomation.ignition.common.tags.config.BasicTagConfiguration;
import com.inductiveautomation.ignition.common.tags.config.CollisionPolicy;
import com.inductiveautomation.ignition.common.tags.config.TagConfiguration;
import com.inductiveautomation.ignition.common.tags.config.TagGson;
import com.inductiveautomation.ignition.common.tags.config.TagProviderValuePersistence;
import com.inductiveautomation.ignition.common.tags.paths.parser.TagPathParser;
import com.inductiveautomation.ignition.gateway.model.GatewayContext;
import com.inductiveautomation.ignition.gateway.tags.managed.ManagedTagProvider;
import com.inductiveautomation.ignition.gateway.tags.managed.ManagedTagProviderConfiguration;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * The demo build's extension (compiled only into -showcase.modl: Maven profile "demo"). With demo mode
 * on it makes the module's own tag provider [GameDoom] with three folders: DemoPlant/ (Frag Line A,
 * {@link DemoPlant}, with TIC-101's loop, {@link DemoLoop}, and real Ignition alarms on it), DemoLink/
 * (commands Perspective may write, {@link DemoLink}) and Featured/ (the presenter's player, {@link DemoFeatured}); turns the game's
 * red damage palette into a slow pulse while a High plant alarm is active; and gives the play page
 * its script (the plant mirror and the alarm banner, and the kiosk page the dashboard frames).
 * <p>
 * <b>The featured game</b> is the single-player game whose play page said so last (the dashboard's
 * kiosk frame, or any play page of this build), else the newest one running.
 * <p>
 * <b>The guard.</b> Demo mode starts on only on a gateway that looks like a demo gateway: no
 * project but the demo's own (DoomShowcase) and no tag provider but default, System and this module's.
 * Otherwise it stays off and says why; the admin can turn it on (POST demo/mode). The setting is
 * kept in user-lib/doom/demo.properties.
 */
final class DemoExtension implements Extension {

    private static final Logger logger = LoggerFactory.getLogger("DOOM.Demo");
    static final String PROVIDER = "GameDoom";
    static final String PROJECT = "DoomShowcase";
    static final Set<String> OWN_PROVIDERS = Set.of("default", "System", PROVIDER);

    private GatewayContext context;
    private SessionManager games;
    private File settingsFile;
    private volatile String mode = "auto";   // auto (the guard decides), on, off
    private volatile boolean on;
    private volatile String reason = "";
    private final DemoPlant plant = new DemoPlant();
    private final DemoFeatured featured = new DemoFeatured();
    private DemoLink link;
    private ManagedTagProvider provider;
    private ScheduledExecutorService timer;
    private volatile boolean configured, alarmsApplied;
    private volatile String claimed;       // the game a play page said is on screen
    private volatile String featuredId;    // the game followed now
    private ISessionRunner pulsing;        // the engine whose palette pulses
    private long lastError;
    private volatile String alarmJson = "{\"active\":false}";

    public DemoExtension() {
    }

    @Override
    public void start(GatewayContext context, SessionManager games, File dir) {
        this.context = context;
        this.games = games;
        this.settingsFile = new File(dir, "demo.properties");
        load();
        decide();
        link = new DemoLink(plant, this::featuredEngine, () -> on);
        timer = Executors.newScheduledThreadPool(1, r -> {
            Thread t = new Thread(r, "DOOM-demo");
            t.setDaemon(true);
            return t;
        });
        timer.scheduleWithFixedDelay(this::second, 2, 1, TimeUnit.SECONDS);
        // The plant follows the featured player four times a second, the player is read five times (one thread: one at a time)
        timer.scheduleWithFixedDelay(this::plantTick, 2500, DemoPlant.TICK_MS, TimeUnit.MILLISECONDS);
        timer.scheduleAtFixedRate(this::poll, 3000, 200, TimeUnit.MILLISECONDS);
        logger.info("DOOM demo build: demo mode {}{}", on ? "on" : "off", reason.isEmpty() ? "" : " (" + reason + ")");
    }

    @Override
    public void stop() {
        if (timer != null) {
            timer.shutdownNow();
        }
        ISessionRunner r = pulsing;
        if (r != null) {
            try {
                r.setAlarmPulse(false);
            } catch (RuntimeException | LinkageError e) {
                // the game has gone
            }
        }
        ManagedTagProvider p = provider;
        provider = null;
        if (p != null) {
            try {
                p.shutdown(false);   // the provider stays, with what a project put on its tags
            } catch (RuntimeException e) {
                logger.warn("DOOM demo: closing the tag provider: {}", e.toString());
            }
        }
    }

    /** Demo mode from the setting and the guard. */
    private void decide() {
        if (mode.equals("on")) {
            on = true;
            reason = "turned on by the admin";
            return;
        }
        if (mode.equals("off")) {
            on = false;
            reason = "turned off by the admin";
            return;
        }
        List<String> others = new ArrayList<>();
        try {
            for (String p : context.getProjectManager().getNames()) {
                if (!p.equals(PROJECT)) {
                    others.add("project " + p);
                }
            }
            for (String p : context.getTagManager().getTagProviderNames()) {
                if (!OWN_PROVIDERS.contains(p)) {
                    others.add("tag provider " + p);
                }
            }
        } catch (RuntimeException e) {
            others.add("the gateway's projects couldn't be read (" + e + ")");
        }
        on = others.isEmpty();
        reason = on ? "a gateway with nothing but the demo"
                : "This gateway has other projects or tag providers (" + String.join(", ", others.subList(0, Math.min(4, others.size())))
                        + "); demo mode stays off. Turn it on if this gateway is only for demos.";
    }

    // ---------------------------------------------------------------- the featured game

    /** The game on the presenter's screen: the one a play page claimed, else the newest running. */
    private DoomSession featuredSession() {
        String c = claimed;
        DoomSession newest = null;
        for (DoomSession s : games.getActiveSessions()) {
            if (s.getSessionId().equals(c)) {
                return s;
            }
            if (newest == null || s.getStartTimeMs() > newest.getStartTimeMs()) {
                newest = s;
            }
        }
        return newest;
    }

    private ISessionRunner featuredEngine() {
        DoomSession s = featuredSession();
        return s == null ? null : s.engine();
    }

    // ---------------------------------------------------------------- once a second

    private void second() {
        try {
            if (!on) {
                pulse(null);
                return;
            }
            if (provider == null) {
                ManagedTagProviderConfiguration config = ManagedTagProviderConfiguration.builder(PROVIDER)
                        // a project may add its own alarms, event scripts and history to these tags
                        .allowTagCustomization(true)
                        .persistTags(false)
                        .valuePersistence(TagProviderValuePersistence.None)
                        .build();
                provider = context.getTagManager().getOrCreateManagedProvider(config);
            }
            if (!configured) {
                plant.configure(provider);
                link.configure(provider);
                featured.configure(provider);
                configured = true;
                logger.info("DOOM demo: DemoPlant/, DemoLink/ and Featured/ made in [{}]", PROVIDER);
            }
            if (!alarmsApplied) {
                alarmsApplied = applyAlarms();
            }
            alarmJson = alarmState();
            // Doom's own red palette pulses while a High plant alarm is active, in the featured game
            boolean high = alarmJson.contains("\"high\":true");
            DoomSession s = featuredSession();
            pulse(high && s != null ? s.engine() : null);
        } catch (Throwable e) {   // a scheduled task that throws stops for good
            logger.warn("DOOM demo: tick failed: {}", e.toString(), e);
        }
    }

    /** The palette pulse in this engine only (null: none). */
    private void pulse(ISessionRunner r) {
        ISessionRunner was = pulsing;
        try {
            if (was != null && was != r) {
                was.setAlarmPulse(false);
            }
            if (r != null) {
                r.setAlarmPulse(true);
            }
        } catch (RuntimeException | LinkageError e) {
            // a game that ended meanwhile
        }
        pulsing = r;
    }

    /** The featured player, five times a second. */
    private void poll() {
        try {
            if (!on || !configured) {
                return;
            }
            DoomSession s = featuredSession();
            featuredId = s == null ? null : s.getSessionId();
            featured.poll(featuredId, s == null ? null : s.engine());
        } catch (Throwable e) {
            quiet("poll", e);
        }
    }

    /** The plant a step on, from the featured player as they are now. */
    private void plantTick() {
        try {
            if (!on || !configured) {
                return;
            }
            plant.drive(featured.drive(), featured.live());
            plant.tick();
        } catch (Throwable e) {
            quiet("plant tick", e);
        }
    }

    private void quiet(String what, Throwable e) {
        long now = System.currentTimeMillis();
        if (now - lastError > 60_000) {
            lastError = now;
            logger.warn("DOOM demo: {} failed: {}", what, e.toString(), e);
        }
    }

    // ---------------------------------------------------------------- alarms

    /** The alarms on the demo plant, saved on the tags as the Designer's tag editor saves them, each start. */
    private boolean applyAlarms() {
        String[][] alarms = {
                // tag, name, mode, setpoint, deadband, priority, ack
                {"DemoPlant/TIC101/PV", "Lead Smelter Overheat", "AboveValue", "76.0", "0.5", "High", "Manual"},
                {"DemoPlant/WindupFurnace/Zone3/Temp", "Integral Windup", "AboveValue", "76.0", "0.5", "High", "Manual"},
                {"DemoPlant/Line/ManDown", "Man Down", "Equality", "1.0", "0", "Medium", "Manual"},
                {"DemoPlant/BloodBank/Low", "Blood Bank Low", "Equality", "1.0", "0", "Low", "Auto"},
        };
        try {
            Gson gson = TagGson.create();
            List<TagConfiguration> edits = new ArrayList<>();
            for (String[] a : alarms) {
                String name = a[0].substring(a[0].lastIndexOf('/') + 1);
                String j = "{\"name\":" + json(name) + ",\"tagType\":\"AtomicTag\",\"alarms\":[{\"name\":" + json(a[1])
                        + ",\"mode\":\"" + a[2] + "\",\"setpointA\":" + a[3] + ",\"deadband\":" + a[4] + ",\"priority\":\"" + a[5]
                        + "\",\"ackMode\":\"" + a[6] + "\",\"displayPath\":" + json(a[1])
                        + (a[0].endsWith("ManDown") ? ",\"notes\":{\"bindType\":\"Expression\",\"value\":\"{[.]DownDetail}\"}" : "") + "}]}";
                BoundPropertySet props = gson.fromJson(JsonParser.parseString(j), BoundPropertySet.class);
                edits.add(BasicTagConfiguration.createEdit(TagPathParser.parse("[" + PROVIDER + "]" + a[0]), props));
            }
            List<QualityCode> r = context.getTagManager().getTagProvider(PROVIDER)
                    .saveTagConfigsAsync(edits, CollisionPolicy.MergeOverwrite).get(30, TimeUnit.SECONDS);
            logger.info("DOOM demo: alarms applied to [{}]DemoPlant/: {}", PROVIDER, r);
            return true;
        } catch (Exception e) {
            logger.warn("DOOM demo: alarms not applied yet: {}", e.toString());
            return false;
        }
    }

    private static long activeSince(AlarmEvent a) {
        try {
            return a.getActiveData() == null ? 0 : a.getActiveData().getTimestamp();
        } catch (RuntimeException e) {
            return 0;
        }
    }

    /** The plant's alarms as the play page shows them: the worst active one, acknowledged or not. */
    private String alarmState() {
        AlarmEvent worst = null, down = null;
        int count = 0;
        try {
            for (AlarmEvent a : context.getAlarmManager().queryStatus(new AlarmFilter())) {
                String src = String.valueOf(a.getSource());
                if (!src.contains(PROVIDER) || !src.contains("DemoPlant") || a.isCleared()) {
                    continue;
                }
                count++;
                if (src.contains("ManDown")) {
                    down = a;
                    continue;   // shown on its own line, not as the banner's alarm
                }
                // The worst, and of two as bad the newest (the one the player just caused)
                if (worst == null || a.getPriority().ordinal() > worst.getPriority().ordinal()
                        || a.getPriority() == worst.getPriority() && activeSince(a) > activeSince(worst)) {
                    worst = a;
                }
            }
        } catch (RuntimeException e) {
            return "{\"active\":false}";
        }
        String downJson = ",\"down\":" + (down != null) + ",\"downAcked\":" + (down != null && down.isAcked())
                + ",\"downNotes\":" + json(down == null || down.getNotes() == null ? "" : down.getNotes());
        if (worst == null) {
            return "{\"active\":" + (down != null) + ",\"count\":" + count + ",\"high\":false" + downJson + "}";
        }
        return "{\"active\":true,\"count\":" + count + ",\"high\":" + (worst.getPriority().ordinal() >= AlarmPriority.High.ordinal())
                + ",\"acked\":" + worst.isAcked() + ",\"priority\":" + json(String.valueOf(worst.getPriority()))
                + ",\"displayPath\":" + json(String.valueOf(worst.getDisplayPath())) + downJson + "}";
    }

    // ---------------------------------------------------------------- routes

    @Override
    public String playPageExtra() {
        return "<script src=\"/system/doom/demo/play.js\"></script>\n";
    }

    @Override
    public void handle(String path, boolean post, String browser, boolean admin, HttpServletRequest req, HttpServletResponse resp)
            throws IOException {
        switch (path) {
            case "play.js":
                if (post) {
                    break;
                }
                try (InputStream in = DemoExtension.class.getResourceAsStream("/demo/play.js")) {
                    if (in == null) {
                        resp.sendError(404);
                        return;
                    }
                    resp.setContentType("text/javascript; charset=UTF-8");
                    resp.setHeader("Cache-Control", "no-cache");
                    try (OutputStream out = resp.getOutputStream()) {
                        in.transferTo(out);
                    }
                }
                return;
            case "state": {   // the play page's mirror and banner, once a second
                String session = req.getParameter("session");
                boolean isFeatured = session != null && session.equals(featuredId);
                json(resp, 200, "{\"demo\":true,\"on\":" + on + ",\"featured\":" + isFeatured + ",\"mirror\":" + plant.mirrorJson()
                        + ",\"alarm\":" + alarmJson + ",\"player\":" + (isFeatured ? featured.where() : "null") + "}");
                return;
            }
            case "featured": {   // a play page says its game is the one on the presenter's screen
                String session = req.getParameter("session");
                DoomSession s = session == null ? null : games.get(session);
                if (!post || browser == null || s == null || !s.ownedBy(browser)) {
                    json(resp, 403, "{\"ok\":false}");
                    return;
                }
                claimed = session;
                json(resp, 200, "{\"ok\":true}");
                return;
            }
            case "mode":
                if (post) {
                    if (!admin) {
                        json(resp, 403, "{\"error\":\"Log in to Admin Settings first.\"}");
                        return;
                    }
                    String m = String.valueOf(req.getParameter("mode")).toLowerCase(Locale.ROOT);
                    if (!m.equals("on") && !m.equals("off") && !m.equals("auto")) {
                        json(resp, 400, "{\"error\":\"mode is on, off or auto\"}");
                        return;
                    }
                    mode = m;
                    save();
                    decide();
                    logger.info("DOOM demo: demo mode set to {}: {}", m, on ? "on" : "off");
                }
                json(resp, 200, "{\"on\":" + on + ",\"mode\":" + json(mode) + ",\"reason\":" + json(reason) + "}");
                return;
            default:
                break;
        }
        resp.sendError(404);
    }

    private static void json(HttpServletResponse resp, int status, String body) throws IOException {
        resp.setStatus(status);
        resp.setContentType("application/json; charset=UTF-8");
        resp.setHeader("Cache-Control", "no-store");
        resp.getOutputStream().write(body.getBytes(StandardCharsets.UTF_8));
    }

    /** A string as a JSON string literal, safe inside a script element. */
    static String json(String s) {
        if (s == null) {
            return "null";
        }
        StringBuilder sb = new StringBuilder(s.length() + 2).append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"' || c == '\\') {
                sb.append('\\').append(c);
            } else if (c < 0x20 || c == '<' || c == '>' || c == '&') {
                sb.append(String.format("\\u%04x", (int) c));
            } else {
                sb.append(c);
            }
        }
        return sb.append('"').toString();
    }

    // ---------------------------------------------------------------- settings

    private void load() {
        Properties p = new Properties();
        if (settingsFile.isFile()) {
            try (InputStream in = Files.newInputStream(settingsFile.toPath())) {
                p.load(in);
            } catch (IOException | IllegalArgumentException e) {
                logger.warn("DOOM demo: could not read {}: {}", settingsFile, e.getMessage());
            }
        }
        String m = p.getProperty("mode", "auto");
        mode = m.equals("on") || m.equals("off") ? m : "auto";
    }

    private void save() {
        Properties p = new Properties();
        p.setProperty("mode", mode);
        try {
            File tmp = new File(settingsFile.getPath() + ".tmp");
            try (OutputStream out = Files.newOutputStream(tmp.toPath())) {
                p.store(out, "Ignition DOOM demo build: demo mode (auto: on only on a gateway with nothing but the demo)");
            }
            Files.move(tmp.toPath(), settingsFile.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            logger.warn("DOOM demo: could not save {}: {}", settingsFile, e.getMessage());
        }
    }
}
