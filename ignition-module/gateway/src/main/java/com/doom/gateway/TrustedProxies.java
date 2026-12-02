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

import java.net.InetAddress;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.regex.Pattern;

/**
 * The reverse proxies the admin lists in Admin Settings (Trusted Proxies), by address or range.
 * Behind a proxy every request comes from the proxy's address, so without them everyone shares
 * one address for the lockouts and limits. From a trusted proxy only:
 *
 * <ul>
 *   <li>the client's address is read from {@code X-Forwarded-For}, from the right, past any other
 *       trusted proxy ({@link #address}); a client's own (perhaps forged) entries sit further left
 *       and are never reached;</li>
 *   <li>the same-origin check also takes the {@code X-Forwarded-Host} it set, and a Host or
 *       X-Forwarded-Host without the port (nginx's {@code $host}) matching the origin's host
 *       ({@link #sameHost}).</li>
 * </ul>
 *
 * Addresses only, never names (no lookups). Immutable: a new list replaces the old one.
 */
final class TrustedProxies {

    static final int MAX = 64;
    static final TrustedProxies NONE = new TrustedProxies(List.of(), List.of());

    private final List<String> typed;
    private final List<Net> nets;

    private static final class Net {
        final byte[] base;
        final int bits;

        Net(byte[] base, int bits) {
            this.base = base;
            this.bits = bits;
        }

        boolean contains(byte[] a) {
            if (a.length != base.length) return false;
            int left = bits;
            for (int i = 0; i < a.length && left > 0; i++, left -= 8) {
                int mask = left >= 8 ? 0xff : (0xff << (8 - left)) & 0xff;
                if ((a[i] & mask) != (base[i] & mask)) return false;
            }
            return true;
        }
    }

    private TrustedProxies(List<String> typed, List<Net> nets) {
        this.typed = typed;
        this.nets = nets;
    }

    /** The proxies as typed (addresses or ranges, by commas or spaces), or null if one isn't. */
    static TrustedProxies parse(String text) {
        return check(text, null);
    }

    /** As parse, with why not in why[0] when the text won't do. */
    static TrustedProxies check(String text, String[] why) {
        List<String> typed = new ArrayList<>();
        List<Net> nets = new ArrayList<>();
        for (String p : (text == null ? "" : text).trim().split("[,\\s]+")) {
            if (p.isEmpty()) continue;
            String addr = p;
            int bits = -1;
            int slash = p.indexOf('/');
            if (slash >= 0) {
                addr = p.substring(0, slash);
                try {
                    bits = Integer.parseInt(p.substring(slash + 1));
                } catch (NumberFormatException e) {
                    return refuse(why, "Not an address or range: " + p);
                }
            }
            byte[] a = literal(addr);
            if (a == null || bits > a.length * 8 || slash >= 0 && bits < 0) {
                return refuse(why, "Not an address or range: " + p);
            }
            if (bits == 0) {
                // Every address: every client's X-Forwarded-For believed, every per-address limit gone
                return refuse(why, p + " would trust every client. List the proxies themselves.");
            }
            if (typed.size() >= MAX) {
                return refuse(why, "At most " + MAX + " trusted proxies.");
            }
            typed.add(p);
            nets.add(new Net(a, bits < 0 ? a.length * 8 : bits));
        }
        return typed.isEmpty() ? NONE : new TrustedProxies(List.copyOf(typed), List.copyOf(nets));
    }

    private static TrustedProxies refuse(String[] why, String message) {
        if (why != null && why.length > 0) why[0] = message;
        return null;
    }

    /** As the admin typed them, joined with ", "; empty for none. */
    String text() {
        return String.join(", ", typed);
    }

    boolean isEmpty() {
        return nets.isEmpty();
    }

    boolean trusted(String addr) {
        if (nets.isEmpty()) return false;
        byte[] a = literal(addr);
        if (a == null) return false;
        for (Net n : nets) {
            if (n.contains(a)) return true;
        }
        return false;
    }

    // ---------------------------------------------------------------- the client's address

    /** The request's client address (see {@link #address(String, String)}). */
    String address(HttpServletRequest req) {
        return address(req.getRemoteAddr(), joined(req, "X-Forwarded-For"));
    }

    /**
     * The client's address: the remote address, or, when that is a trusted proxy, the first
     * address in X-Forwarded-For, read from the right, that isn't one of the trusted proxies.
     * Only address literals are believed: anything else ends the reading.
     */
    String address(String remote, String forwardedFor) {
        String addr = remote == null ? "" : remote;
        if (forwardedFor == null || forwardedFor.isBlank() || !trusted(addr)) return addr;
        String[] hops = forwardedFor.split(",");
        String client = null;
        for (int i = hops.length - 1; i >= 0; i--) {
            String h = hops[i].trim();
            if (literal(h) == null) break;   // not an address: the chain can't be read further
            client = h;
            if (!trusted(h)) break;
        }
        return client != null ? client : addr;
    }

    /** The proxy a request came through, when its client address was read past it; else null. */
    String via(HttpServletRequest req) {
        String remote = req.getRemoteAddr();
        return remote != null && !remote.equals(address(req)) ? remote : null;
    }

    /**
     * Every line of a header, joined with commas, as one list: a proxy that adds a line of its own
     * rather than appending to the one it got leaves the client's line first, and the list is
     * read from the right.
     */
    static String joined(HttpServletRequest req, String header) {
        Enumeration<String> e = req.getHeaders(header);
        if (e == null) return req.getHeader(header);
        StringBuilder sb = new StringBuilder();
        while (e.hasMoreElements()) {
            String v = e.nextElement();
            if (v != null && !v.isBlank()) sb.append(sb.length() > 0 ? "," : "").append(v);
        }
        return sb.length() == 0 ? null : sb.toString();
    }

    // ---------------------------------------------------------------- the same-origin check

    /**
     * Whether the page's origin (its authority: host and port) is where the browser addressed this
     * gateway: the Host header; and from a trusted proxy (which may rewrite Host) also the last
     * X-Forwarded-Host (the nearest proxy's), and a Host or X-Forwarded-Host without a port (nginx's
     * {@code $host}) that is the origin's host.
     */
    boolean sameHost(HttpServletRequest req, String authority) {
        if (authority == null || authority.isEmpty()) return false;
        String host = req.getHeader("Host");
        if (host != null && host.trim().equalsIgnoreCase(authority)) return true;
        if (!trusted(req.getRemoteAddr())) return false;
        String fwd = joined(req, "X-Forwarded-Host");
        if (fwd != null) {
            String[] hops = fwd.split(",");
            String h = hops[hops.length - 1].trim();
            if (h.equalsIgnoreCase(authority) || sameWithoutPort(h, authority)) return true;
        }
        return host != null && sameWithoutPort(host.trim(), authority);
    }

    /** A host without a port ("example.com", "[::1]") is the origin's host, whatever its port. */
    private static boolean sameWithoutPort(String h, String authority) {
        String bare = hostOnly(authority);
        return !h.isEmpty() && h.equals(hostOnly(h)) && !bare.equals(authority) && h.equalsIgnoreCase(bare);
    }

    /** An authority's host, without its port: "example.com:8088" is "example.com", "[::1]:80" is "[::1]". */
    private static String hostOnly(String authority) {
        if (authority.startsWith("[")) {
            int end = authority.indexOf(']');
            return end < 0 ? authority : authority.substring(0, end + 1);
        }
        int colon = authority.lastIndexOf(':');
        return colon < 0 ? authority : authority.substring(0, colon);
    }

    // ---------------------------------------------------------------- addresses

    /**
     * An address as the lockouts and limits count it: an IPv4 address itself, an IPv6 address by
     * its /64 (one client's network: it may use any of its 2^64 addresses), as "2001:db8:1:2::/64".
     * Anything not an address stays as it is.
     */
    static String limitKey(String addr) {
        byte[] a = literal(addr);
        if (a == null) return addr;
        if (a.length == 4) {   // IPv4, an IPv4-mapped IPv6 address too: the IPv4 address
            return (a[0] & 0xff) + "." + (a[1] & 0xff) + "." + (a[2] & 0xff) + "." + (a[3] & 0xff);
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 8; i += 2) {
            sb.append(Integer.toHexString(((a[i] & 0xff) << 8) | (a[i + 1] & 0xff))).append(':');
        }
        return sb.append(":/64").toString();
    }

    private static final Pattern V4 = Pattern.compile("\\d{1,3}(\\.\\d{1,3}){3}");
    private static final Pattern V6 = Pattern.compile("\\[?[0-9A-Fa-f:.]{2,45}]?");

    /** An IP address literal's bytes, or null (never a name lookup). */
    static byte[] literal(String s) {
        if (s == null) return null;
        s = s.trim();
        boolean v4 = V4.matcher(s).matches();
        if (!v4 && !(V6.matcher(s).matches() && s.indexOf(':') >= 0)) return null;
        if (v4) {
            for (String part : s.split("\\.")) {
                if (Integer.parseInt(part) > 255) return null;
            }
        }
        try {
            return InetAddress.getByName(s.startsWith("[") ? s.substring(1, s.length() - 1) : s).getAddress();
        } catch (java.io.IOException | RuntimeException e) {
            return null;
        }
    }
}
