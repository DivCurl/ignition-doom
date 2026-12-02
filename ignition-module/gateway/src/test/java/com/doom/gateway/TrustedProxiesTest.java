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
import org.junit.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class TrustedProxiesTest {

    /** A request with these headers ("Name: value" each, a name may repeat) from this address. */
    private static HttpServletRequest request(String remote, String... headers) {
        return (HttpServletRequest) Proxy.newProxyInstance(TrustedProxiesTest.class.getClassLoader(),
            new Class<?>[] {HttpServletRequest.class}, (proxy, method, args) -> {
                List<String> values = new ArrayList<>();
                if (args != null && args.length == 1 && args[0] instanceof String) {
                    for (String h : headers) {
                        int colon = h.indexOf(':');
                        if (h.substring(0, colon).equalsIgnoreCase((String) args[0])) values.add(h.substring(colon + 1).trim());
                    }
                }
                switch (method.getName()) {
                    case "getRemoteAddr": return remote;
                    case "getHeader":     return values.isEmpty() ? null : values.get(0);
                    case "getHeaders":    return Collections.enumeration(values);
                    default:              return null;
                }
            });
    }

    @Test
    public void parsesAddressesAndRanges() {
        TrustedProxies p = TrustedProxies.parse(" 10.20.0.5, 10.30.0.0/16  2001:db8::/32 ");
        assertNotNull(p);
        assertEquals("10.20.0.5, 10.30.0.0/16, 2001:db8::/32", p.text());
        assertTrue(p.trusted("10.20.0.5"));
        assertFalse(p.trusted("10.20.0.6"));
        assertTrue(p.trusted("10.30.255.1"));
        assertFalse(p.trusted("10.31.0.1"));
        assertTrue(p.trusted("2001:db8:1::7"));
        assertFalse(p.trusted("gateway.example"));   // names are never looked up
        assertTrue(TrustedProxies.parse("").isEmpty());
        assertTrue(TrustedProxies.parse(null).isEmpty());

        String[] why = new String[1];
        assertNull(TrustedProxies.check("10.0.0.1, proxy.example", why));
        assertEquals("Not an address or range: proxy.example", why[0]);
        assertNull(TrustedProxies.check("10.0.0.0/33", why));
        assertNull(TrustedProxies.check("300.1.1.1", why));
        assertNull(TrustedProxies.check("10.0.0.0/x", why));
        // Every address: every client could choose its own
        assertNull(TrustedProxies.check("10.0.0.1, 0.0.0.0/0", why));
        assertEquals("0.0.0.0/0 would trust every client. List the proxies themselves.", why[0]);
        assertNull(TrustedProxies.check("::/0", why));
        assertNull(TrustedProxies.parse("0.0.0.0/0"));   // a settings file's is dropped at load
        assertNotNull(TrustedProxies.parse("0.0.0.0"));   // one address (odd, but only itself)
    }

    @Test
    public void limitsCountAnIpv6ClientByIts64() {
        assertEquals("203.0.113.9", TrustedProxies.limitKey("203.0.113.9"));
        assertEquals("2001:db8:1:2::/64", TrustedProxies.limitKey("2001:db8:1:2:aaaa:bbbb:cccc:dddd"));
        assertEquals("2001:db8:1:2::/64", TrustedProxies.limitKey("2001:0db8:0001:0002::1"));
        assertEquals("2001:db8:1:2::/64", TrustedProxies.limitKey("[2001:db8:1:2::ffff]"));
        assertEquals("2001:db8:1:3::/64", TrustedProxies.limitKey("2001:db8:1:3::1"));
        assertEquals("0:0:0:0::/64", TrustedProxies.limitKey("::1"));
        assertEquals("198.51.100.7", TrustedProxies.limitKey("::ffff:198.51.100.7"));   // IPv4-mapped
        assertEquals("unknown", TrustedProxies.limitKey("unknown"));
        assertNull(TrustedProxies.limitKey(null));
    }

    @Test
    public void believesForwardedForOnlyFromTrustedProxies() {
        TrustedProxies p = TrustedProxies.parse("172.31.254.10, 10.9.0.0/24");
        String nginx = "172.31.254.10", client = "172.31.254.21";
        // Straight to the gateway: the remote address, whatever the client claims
        assertEquals(client, p.address(request(client, "X-Forwarded-For: 203.0.113.9")));
        // Through the trusted proxy: the address it appended
        assertEquals(client, p.address(request(nginx, "X-Forwarded-For: " + client)));
        // A forged entry sits further left and is never reached
        assertEquals(client, p.address(request(nginx, "X-Forwarded-For: 203.0.113.9, " + client)));
        // Two header lines are one list, read from the right
        assertEquals(client, p.address(request(nginx, "X-Forwarded-For: 203.0.113.9", "X-Forwarded-For: " + client)));
        // Past a second trusted proxy
        assertEquals(client, p.address(request(nginx, "X-Forwarded-For: 203.0.113.9, " + client + ", 10.9.0.4")));
        // Not an address: reading stops, the last good one stands
        assertEquals("10.9.0.4", p.address(request(nginx, "X-Forwarded-For: unknown, 10.9.0.4")));
        assertEquals(nginx, p.address(request(nginx, "X-Forwarded-For: unknown")));
        // No header from the proxy: the proxy's own address
        assertEquals(nginx, p.address(request(nginx)));
        assertEquals(nginx, p.via(request(nginx, "X-Forwarded-For: " + client)));
        assertNull(p.via(request(client)));
        // Nothing trusted: always the remote address
        assertEquals(nginx, TrustedProxies.NONE.address(request(nginx, "X-Forwarded-For: " + client)));
    }

    @Test
    public void theSameOriginCheckBelievesOnlyTrustedProxies() {
        TrustedProxies p = TrustedProxies.parse("172.31.254.10");
        String proxy = "172.31.254.10", client = "198.51.100.4";
        // Straight to the gateway: the Host header, port and all
        assertTrue(p.sameHost(request(client, "Host: gw.example:8088"), "gw.example:8088"));
        assertFalse(p.sameHost(request(client, "Host: gw.example"), "gw.example:8088"));
        assertFalse(p.sameHost(request(client, "Host: gw.example:8088"), "evil.example"));
        // nginx's default rewrites Host to its upstream: X-Forwarded-Host, from the trusted proxy only
        assertTrue(p.sameHost(request(proxy, "Host: doom-gw:8088", "X-Forwarded-Host: gw.example:18135"), "gw.example:18135"));
        assertTrue(p.sameHost(request(proxy, "Host: doom-gw:8088", "X-Forwarded-Host: gw.example"), "gw.example:18135"));
        assertFalse(p.sameHost(request(client, "Host: doom-gw:8088", "X-Forwarded-Host: gw.example"), "gw.example:18135"));
        assertFalse(TrustedProxies.NONE.sameHost(request(proxy, "Host: doom-gw:8088", "X-Forwarded-Host: gw.example:18135"), "gw.example:18135"));
        // The nearest proxy's X-Forwarded-Host counts, not one a client sent along
        assertFalse(p.sameHost(request(proxy, "Host: doom-gw:8088", "X-Forwarded-Host: evil.example, gw.example:18135"), "evil.example"));
        // nginx's $host drops the port: believed from the trusted proxy, not from anyone else
        assertTrue(p.sameHost(request(proxy, "Host: gw.example"), "gw.example:18135"));
        assertTrue(p.sameHost(request(proxy, "Host: [2001:db8::5]"), "[2001:db8::5]:18135"));
        assertFalse(p.sameHost(request(client, "Host: gw.example"), "gw.example:18135"));
        assertFalse(p.sameHost(request(proxy, "Host: gw.example"), "evil.example:18135"));
        assertFalse(p.sameHost(request(proxy, "Host: gw.example:8088"), "gw.example:18135"));
        assertFalse(p.sameHost(request(proxy, "Host: gw.example"), ""));
    }
}
