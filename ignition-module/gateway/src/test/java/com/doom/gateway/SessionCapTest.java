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

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.net.URL;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** The cap holds when many games start at once: a game counts from the moment it's made. */
public class SessionCapTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private String oldTmp;
    private int oldMax;
    private SessionManager sm;
    private final AtomicInteger enginesStarted = new AtomicInteger();

    /** A game whose "engine" takes a moment to start and then runs, with no engine at all. */
    private final class SlowGame extends DoomSession {
        private volatile boolean up;

        SlowGame(String id, String wad) {
            super(id, wad, null);
        }

        @Override
        public synchronized void start(int ep, int map, int skill) throws Exception {
            Thread.sleep(300);
            enginesStarted.incrementAndGet();
            up = true;
        }

        @Override
        public boolean isRunning() {
            return up;
        }

        @Override
        public boolean isStarting() {
            return !up;
        }
    }

    @Before
    public void setUp() throws Exception {
        File doom = tmp.newFolder("doom");
        File iwads = new File(doom, "iwads");
        assertTrue(iwads.mkdirs());
        Files.write(new File(iwads, "DOOM1.WAD").toPath(), new byte[] {'I', 'W', 'A', 'D'});
        // The manager clears leftovers in the temp folder: give it one of the test's own
        oldTmp = System.getProperty("java.io.tmpdir");
        System.setProperty("java.io.tmpdir", tmp.newFolder("tmp").getAbsolutePath());
        oldMax = SessionManager.getMaxSessions();
        SessionManager.setMaxSessions(4);
        sm = new SessionManager((URL) null, doom) {
            @Override
            DoomSession newSession(String sessionId, String wadPath) {
                return new SlowGame(sessionId, wadPath);
            }
        };
    }

    @After
    public void tearDown() {
        sm.shutdown();
        SessionManager.setMaxSessions(oldMax);
        System.setProperty("java.io.tmpdir", oldTmp);
    }

    @Test
    public void fiftyStartsAtOnceStayUnderTheCap() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(50);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<DoomSession>> results = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            String id = UUID.randomUUID().toString();
            results.add(pool.submit(() -> {
                go.await();
                return sm.getOrCreate(id, "DOOM1", 0, 0, 2);
            }));
        }
        go.countDown();
        int started = 0;
        for (Future<DoomSession> f : results) {
            if (f.get(30, TimeUnit.SECONDS) != null) started++;
        }
        pool.shutdown();
        assertEquals(4, started);
        assertEquals(4, enginesStarted.get());
        assertEquals(4, sm.countActiveEngines());
    }

    @Test
    public void theSameGameAskedForTwiceAtOnceStartsOnce() throws Exception {
        String id = UUID.randomUUID().toString();
        ExecutorService pool = Executors.newFixedThreadPool(8);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<DoomSession>> results = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            results.add(pool.submit(() -> {
                go.await();
                return sm.getOrCreate(id, "DOOM1", 0, 0, 2);
            }));
        }
        go.countDown();
        Set<DoomSession> games = ConcurrentHashMap.newKeySet();
        for (Future<DoomSession> f : results) {
            DoomSession s = f.get(30, TimeUnit.SECONDS);
            assertNotNull(s);
            games.add(s);
        }
        pool.shutdown();
        assertEquals(1, games.size());
        assertEquals(1, enginesStarted.get());
    }

    @Test
    public void aMatchLobbyHoldsItsPlayersSlots() throws Exception {
        MatchSession m = sm.createMatch("LOBBY1", "DOOM1", 3, 0, 0, 2);
        assertNotNull(m);
        assertEquals(3, sm.countActiveEngines());
        assertNotNull(sm.getOrCreate(UUID.randomUUID().toString(), "DOOM1", 0, 0, 2));
        // 3 held by the lobby + 1 game: the cap of 4 is reached
        assertNull(sm.getOrCreate(UUID.randomUUID().toString(), "DOOM1", 0, 0, 2));
        assertNull(sm.createMatch("LOBBY2", "DOOM1", 2, 0, 0, 2));
        sm.killMatch("LOBBY1");
        assertEquals(1, sm.countActiveEngines());
    }
}
