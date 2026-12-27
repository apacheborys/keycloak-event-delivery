package io.github.apacheborys.keycloak.events.transport;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.keycloak.util.JsonSerialization;

/**
 * The message attributes queue and topic transports put next to the envelope (TDD-004 §4.4): {@code
 * eventId}, {@code type}, {@code realm} and {@code occurredAt}, so consumers can route and filter
 * without parsing the body. The body stays the contract: a field the envelope lacks is left out.
 */
public final class MessageAttributes {

    private MessageAttributes() {}

    /** The attributes of one message, in a stable order. */
    public static Map<String, String> of(OutboxMessage message) {
        Map<String, String> attributes = new LinkedHashMap<>();
        attributes.put("eventId", message.id());
        attributes.put("type", message.type());
        try {
            Map<?, ?> envelope = JsonSerialization.readValue(message.payload(), Map.class);
            for (String name : List.of("realm", "occurredAt")) {
                if (envelope.get(name) instanceof String value && !value.isEmpty()) {
                    attributes.put(name, value);
                }
            }
        } catch (IOException e) {
            // The attributes are a convenience; the body is the contract.
        }
        return attributes;
    }
}
