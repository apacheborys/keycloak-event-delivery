package io.github.apacheborys.keycloak.events.transport;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class MessageAttributesTest {

    private static OutboxMessage message(String payload) {
        return new OutboxMessage("e1", "r", null, "user.created", payload, 0);
    }

    @Test
    void takesRealmAndTimeFromTheEnvelope() {
        Map<String, String> attributes =
                MessageAttributes.of(
                        message(
                                "{\"realm\":\"demo\",\"occurredAt\":\"2026-12-27T10:00:00Z\",\"id\":\"e1\"}"));

        assertEquals(
                Map.of(
                        "eventId", "e1",
                        "type", "user.created",
                        "realm", "demo",
                        "occurredAt", "2026-12-27T10:00:00Z"),
                attributes);
        assertEquals(
                List.of("eventId", "type", "realm", "occurredAt"),
                List.copyOf(attributes.keySet()));
    }

    @Test
    void leavesOutWhatTheEnvelopeLacks() {
        Map<String, String> base = Map.of("eventId", "e1", "type", "user.created");

        assertEquals(base, MessageAttributes.of(message("not json")));
        assertEquals(base, MessageAttributes.of(message("{\"realm\":\"\",\"occurredAt\":1}")));
    }
}
