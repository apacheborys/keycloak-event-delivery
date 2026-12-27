package io.github.apacheborys.keycloak.events.transport.http;

import java.net.Inet6Address;
import java.net.InetAddress;

/** Tells public addresses from the ones a webhook must not reach by default. */
final class Addresses {

    private Addresses() {}

    /**
     * Whether the address is public: not loopback, any-local, link-local (cloud metadata), private,
     * carrier-grade NAT, unique-local, multicast, reserved or documentation space.
     */
    static boolean isPublic(InetAddress address) {
        if (address.isAnyLocalAddress()
                || address.isLoopbackAddress()
                || address.isLinkLocalAddress()
                || address.isSiteLocalAddress()
                || address.isMulticastAddress()) {
            return false;
        }
        byte[] b = address.getAddress();
        if (address instanceof Inet6Address) {
            if ((b[0] & 0xfe) == 0xfc) {
                return false; // fc00::/7 unique local
            }
            if ((b[0] & 0xff) == 0xfe && (b[1] & 0xc0) == 0xc0) {
                return false; // fec0::/10 site local (deprecated)
            }
            if ((b[0] & 0xff) == 0x20
                    && (b[1] & 0xff) == 0x01
                    && b[2] == 0x0d
                    && (b[3] & 0xff) == 0xb8) {
                return false; // 2001:db8::/32 documentation
            }
            if (embedsIpv4(b)) {
                return isPublicIpv4(b[12], b[13], b[14], b[15]);
            }
            return true;
        }
        return isPublicIpv4(b[0], b[1], b[2], b[3]);
    }

    /** ::/96 (IPv4-compatible) and 64:ff9b::/96 (NAT64) carry an IPv4 address in the low bits. */
    private static boolean embedsIpv4(byte[] b) {
        boolean nat64 =
                b[0] == 0
                        && (b[1] & 0xff) == 0x64
                        && (b[2] & 0xff) == 0xff
                        && (b[3] & 0xff) == 0x9b;
        for (int i = nat64 ? 4 : 0; i < 12; i++) {
            if (b[i] != 0) {
                return false;
            }
        }
        return true;
    }

    private static boolean isPublicIpv4(byte b0, byte b1, byte b2, byte b3) {
        int a = b0 & 0xff;
        int b = b1 & 0xff;
        int c = b2 & 0xff;
        return !(a == 0 // 0.0.0.0/8
                || a == 10
                || a == 127
                || (a == 100 && (b & 0xc0) == 64) // 100.64.0.0/10
                || (a == 169 && b == 254)
                || (a == 172 && (b & 0xf0) == 16)
                || (a == 192 && b == 168)
                || (a == 192 && b == 0 && (c == 0 || c == 2)) // 192.0.0.0/24, 192.0.2.0/24
                || (a == 198 && (b & 0xfe) == 18) // 198.18.0.0/15
                || (a == 198 && b == 51 && c == 100)
                || (a == 203 && b == 0 && c == 113)
                || a >= 224); // multicast, reserved, broadcast
    }
}
