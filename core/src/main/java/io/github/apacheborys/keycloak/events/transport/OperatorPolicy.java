package io.github.apacheborys.keycloak.events.transport;

import java.util.Map;
import java.util.Optional;

/**
 * The server-wide limits the operator sets at start, which realm admins cannot change (TDD-004
 * §4.7), for example {@code http.allowed-hosts}.
 *
 * @param options the options, keyed by their name without the SPI prefix
 */
public record OperatorPolicy(Map<String, String> options) {

    public OperatorPolicy {
        options = Map.copyOf(options);
    }

    /** The value of an option, if set and not blank. */
    public Optional<String> option(String name) {
        return Optional.ofNullable(options.get(name)).filter(v -> !v.isBlank());
    }
}
