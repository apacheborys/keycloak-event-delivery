package io.github.apacheborys.keycloak.events.settings;

import io.github.apacheborys.keycloak.events.envelope.EnvelopeType;
import io.github.apacheborys.keycloak.events.transport.RealmDeliverySettings;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * One realm's settings as stored in its settings component (TDD-004 §4.5).
 *
 * @param enabled whether the realm's events are recorded
 * @param transport the chosen transport id; empty if none is set
 * @param events the envelope types to record; all of them when the field is left empty
 * @param values every single-valued field, for the transport
 */
public record DeliverySettings(
        boolean enabled, String transport, Set<EnvelopeType> events, Map<String, String> values) {

    public static final String ENABLED = "enabled";
    public static final String TRANSPORT = "transport";
    public static final String EVENTS = "events";

    public DeliverySettings {
        events = Set.copyOf(events.isEmpty() ? EnumSet.allOf(EnvelopeType.class) : events);
        values = Map.copyOf(values);
    }

    /** Reads a component's configuration. Unknown event names are ignored. */
    public static DeliverySettings parse(Map<String, List<String>> config) {
        Map<String, String> values = new HashMap<>();
        config.forEach(
                (name, list) -> {
                    if (list != null && !list.isEmpty() && list.get(0) != null) {
                        values.put(name, list.get(0));
                    }
                });
        Set<EnvelopeType> events = EnumSet.noneOf(EnvelopeType.class);
        for (String name : config.getOrDefault(EVENTS, List.of())) {
            if (name != null) {
                // The console may store a multi-select as one value joined with "##".
                for (String part : name.split("##")) {
                    EnvelopeType.fromWireName(part.trim()).ifPresent(events::add);
                }
            }
        }
        values.remove(EVENTS);
        return new DeliverySettings(
                Boolean.parseBoolean(values.get(ENABLED)),
                values.getOrDefault(TRANSPORT, "").trim(),
                events,
                values);
    }

    /** Whether an event of this type is to be recorded. */
    public boolean records(EnvelopeType type) {
        return enabled && events.contains(type);
    }

    /** The settings handed to the transport; empty if no transport is chosen. */
    public Optional<RealmDeliverySettings> forTransport(String realmId) {
        return transport.isEmpty()
                ? Optional.empty()
                : Optional.of(new RealmDeliverySettings(realmId, transport, values));
    }

    /** Never prints the values: they may hold a secret. */
    @Override
    public String toString() {
        return "DeliverySettings[enabled="
                + enabled
                + ", transport="
                + transport
                + ", events="
                + events
                + ", fields="
                + values.keySet().stream().sorted().toList()
                + "]";
    }
}
