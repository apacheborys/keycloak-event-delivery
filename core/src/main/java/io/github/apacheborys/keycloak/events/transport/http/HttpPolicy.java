package io.github.apacheborys.keycloak.events.transport.http;

import io.github.apacheborys.keycloak.events.transport.OperatorPolicy;
import java.util.Arrays;
import java.util.List;

/**
 * The operator's limits for webhook URLs (TDD-004 §4.7).
 *
 * @param allowedHosts host names a URL may use, exact or {@code *.suffix}; empty allows any
 * @param allowPrivateAddresses whether loopback, private, link-local and similar addresses are
 *     allowed
 * @param requireHttps whether {@code http://} URLs are refused
 */
record HttpPolicy(List<String> allowedHosts, boolean allowPrivateAddresses, boolean requireHttps) {

    static final String ALLOWED_HOSTS = "allowed-hosts";
    static final String ALLOW_PRIVATE_ADDRESSES = "allow-private-addresses";
    static final String REQUIRE_HTTPS = "require-https";

    HttpPolicy {
        allowedHosts = List.copyOf(allowedHosts);
    }

    static HttpPolicy from(OperatorPolicy policy) {
        return new HttpPolicy(
                policy.option(ALLOWED_HOSTS)
                        .map(
                                v ->
                                        Arrays.stream(v.split(","))
                                                .map(h -> Ascii.lower(h.trim()))
                                                .filter(h -> !h.isEmpty())
                                                .toList())
                        .orElse(List.of()),
                policy.option(ALLOW_PRIVATE_ADDRESSES).map(Boolean::parseBoolean).orElse(false),
                policy.option(REQUIRE_HTTPS).map(Boolean::parseBoolean).orElse(true));
    }

    /** Whether the host name passes {@code allowed-hosts}. */
    boolean allowsHost(String host) {
        if (allowedHosts.isEmpty()) {
            return true;
        }
        String name = Ascii.lower(host);
        for (String entry : allowedHosts) {
            if (entry.startsWith("*.")
                    ? name.endsWith(entry.substring(1)) && name.length() > entry.length() - 1
                    : name.equals(entry)) {
                return true;
            }
        }
        return false;
    }
}
