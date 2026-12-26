package io.github.apacheborys.keycloak.events.transport;

import java.util.Map;
import java.util.Optional;

/**
 * One realm's delivery settings, read from its settings component (TDD-004 §4.5).
 *
 * @param realmId the realm
 * @param transport the id of the chosen transport factory
 * @param values the transport's fields, keyed by their full name such as {@code http.url}; secrets
 *     are already resolved from the vault
 */
public record RealmDeliverySettings(String realmId, String transport, Map<String, String> values) {

    public RealmDeliverySettings {
        Require.text(realmId, "realmId");
        Require.text(transport, "transport");
        values = Map.copyOf(values);
    }

    /** The value of a field, if set and not blank. */
    public Optional<String> value(String name) {
        return Optional.ofNullable(values.get(name)).filter(v -> !v.isBlank());
    }

    /** Never prints the values: they may hold a secret. */
    @Override
    public String toString() {
        return "RealmDeliverySettings[realmId="
                + realmId
                + ", transport="
                + transport
                + ", fields="
                + values.keySet().stream().sorted().toList()
                + "]";
    }
}
