package io.github.apacheborys.keycloak.events.envelope;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.keycloak.events.Event;
import org.keycloak.events.EventType;
import org.keycloak.events.admin.AdminEvent;
import org.keycloak.events.admin.AuthDetails;
import org.keycloak.events.admin.OperationType;
import org.keycloak.util.JsonSerialization;

/**
 * The mapping vectors shared with the PHP stored-event mapper (ADR 0015): a Keycloak event as its
 * Admin API returns it, and the envelope this listener must produce from the same event.
 */
class MappingVectorsTest {

    @SuppressWarnings("unchecked")
    static Stream<Arguments> vectors() throws IOException {
        Map<String, Object> file;
        try (InputStream in = Files.newInputStream(Path.of("../docs/mapping-vectors.json"))) {
            file = JsonSerialization.readValue(in, Map.class);
        }
        List<Map<String, Object>> vectors = (List<Map<String, Object>>) file.get("vectors");
        assertTrue(vectors.size() > 20, "the shared vectors are present");
        return vectors.stream().map(v -> Arguments.of(v.get("name"), v));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("vectors")
    @SuppressWarnings("unchecked")
    void producesTheSharedEnvelope(String name, Map<String, Object> vector) throws IOException {
        Map<String, Object> raw = (Map<String, Object>) vector.get("event");
        String realm = (String) vector.get("realm");
        Optional<Envelope> envelope =
                "user".equals(vector.get("kind"))
                        ? EnvelopeMapper.map(userEvent(raw), realm)
                        : EnvelopeMapper.map(adminEvent(raw), realm);

        Object expected = vector.get("envelope");
        Object actual =
                envelope.isEmpty()
                        ? null
                        : JsonSerialization.readValue(
                                EnvelopeMapper.payload(envelope.get()), Map.class);
        assertEquals(expected, actual, name);
    }

    @SuppressWarnings("unchecked")
    private static Event userEvent(Map<String, Object> raw) {
        Event e = new Event();
        e.setId((String) raw.get("id"));
        e.setTime(((Number) raw.get("time")).longValue());
        e.setType(EventType.valueOf((String) raw.get("type")));
        e.setRealmId((String) raw.get("realmId"));
        e.setClientId((String) raw.get("clientId"));
        e.setUserId((String) raw.get("userId"));
        e.setSessionId((String) raw.get("sessionId"));
        e.setIpAddress((String) raw.get("ipAddress"));
        e.setError((String) raw.get("error"));
        e.setDetails((Map<String, String>) raw.get("details"));
        return e;
    }

    @SuppressWarnings("unchecked")
    private static AdminEvent adminEvent(Map<String, Object> raw) {
        AdminEvent e = new AdminEvent();
        e.setId((String) raw.get("id"));
        e.setTime(((Number) raw.get("time")).longValue());
        e.setRealmId((String) raw.get("realmId"));
        Map<String, String> auth = (Map<String, String>) raw.get("authDetails");
        AuthDetails details = new AuthDetails();
        details.setRealmId(auth.get("realmId"));
        details.setClientId(auth.get("clientId"));
        details.setUserId(auth.get("userId"));
        details.setIpAddress(auth.get("ipAddress"));
        e.setAuthDetails(details);
        e.setOperationType(OperationType.valueOf((String) raw.get("operationType")));
        e.setResourceTypeAsString((String) raw.get("resourceType"));
        e.setResourcePath((String) raw.get("resourcePath"));
        e.setRepresentation((String) raw.get("representation"));
        return e;
    }
}
