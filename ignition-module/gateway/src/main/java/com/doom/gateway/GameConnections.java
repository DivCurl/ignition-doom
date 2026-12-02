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

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;

/**
 * A few long-lived connections per game: its WebSockets, its frame streams, its event streams, each
 * counted on its own. Each holds a thread for the game's life (a WebSocket's push thread, a stream's
 * Jetty request thread), so a browser opening hundreds for its own game could starve the gateway's
 * web server. Past the limit the oldest is told to close: a reload's new page wins over the old one.
 */
final class GameConnections {

    /** Connections of each kind per game (or per match player): a page holds one, a reload two. */
    static final int MAX_PER_GAME = 3;

    /** The gateway's own (every game's). */
    static final GameConnections ALL = new GameConnections(MAX_PER_GAME);

    private final int max;
    private final Map<String, ArrayDeque<Handle>> open = new HashMap<>();

    GameConnections(int max) {
        this.max = max;
    }

    /** One open connection; close it when the connection ends. */
    final class Handle implements AutoCloseable {
        private final String key;
        private final Runnable onEvict;
        private volatile boolean evicted;

        private Handle(String key, Runnable onEvict) {
            this.key = key;
            this.onEvict = onEvict;
        }

        /** True once a newer connection took this one's place: end it. */
        boolean evicted() {
            return evicted;
        }

        @Override
        public void close() {
            release(this);
        }
    }

    /**
     * A new connection of a kind for a game ({@code key}: the kind and the game, e.g. "ws:" + id).
     * When the game already has the most, the oldest is marked evicted and its {@code onEvict}
     * runs (a socket closes itself; a stream's loop sees {@link Handle#evicted()}).
     */
    Handle open(String key, Runnable onEvict) {
        Handle h = new Handle(key, onEvict);
        Handle oldest = null;
        synchronized (open) {
            ArrayDeque<Handle> q = open.computeIfAbsent(key, k -> new ArrayDeque<>());
            q.addLast(h);
            if (q.size() > max) oldest = q.pollFirst();
        }
        if (oldest != null) {
            oldest.evicted = true;
            if (oldest.onEvict != null) {
                try {
                    oldest.onEvict.run();
                } catch (RuntimeException e) {
                    // closing anyway: its loop sees evicted()
                }
            }
        }
        return h;
    }

    private void release(Handle h) {
        synchronized (open) {
            ArrayDeque<Handle> q = open.get(h.key);
            if (q != null) {
                q.remove(h);
                if (q.isEmpty()) open.remove(h.key);
            }
        }
    }

    /** Connections open for this key (tests). */
    int count(String key) {
        synchronized (open) {
            ArrayDeque<Handle> q = open.get(key);
            return q == null ? 0 : q.size();
        }
    }
}
