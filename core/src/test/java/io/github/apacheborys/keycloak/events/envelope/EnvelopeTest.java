package io.github.apacheborys.keycloak.events.envelope;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class EnvelopeTest {

    private static Envelope envelope(String userId, List<String> changes) {
        return new Envelope(
                "3b0c",
                EnvelopeType.USER_UPDATED,
                "demo",
                1_798_279_200_123L,
                userId,
                changes,
                "user",
                "UPDATE_PROFILE");
    }

    @Test
    void writesTheDocumentedFieldsInOrder() {
        assertEquals(
                "{\"specversion\":\"1\",\"id\":\"3b0c\",\"type\":\"user.updated\",\"source\":\"keycloak\","
                    + "\"realm\":\"demo\",\"occurredAt\":\"2026-12-26T10:00:00.123Z\",\"userId\":\"8f1e\","
                    + "\"changes\":[\"email\",\"firstName\"],"
                    + "\"origin\":{\"kind\":\"user\",\"keycloakType\":\"UPDATE_PROFILE\"}}",
                envelope("8f1e", List.of("email", "firstName")).toJson());
    }

    @Test
    void leavesOutAMissingUserAndEmptyChanges() {
        String json = envelope(null, List.of()).toJson();
        assertTrue(!json.contains("userId") && !json.contains("changes"), json);
    }

    @Test
    void keepsMillisecondsWhenTheyAreZero() {
        Envelope e =
                new Envelope(
                        "1",
                        EnvelopeType.USER_CREATED,
                        "r",
                        0L,
                        "u",
                        List.of(),
                        "admin",
                        "CREATE:USER");
        assertTrue(e.toJson().contains("\"occurredAt\":\"1970-01-01T00:00:00.000Z\""));
    }

    @Test
    void dropsChanges() {
        assertEquals(List.of(), envelope("u", List.of("email")).withoutChanges().changes());
    }

    @Test
    void requiresItsFields() {
        assertThrows(
                NullPointerException.class,
                () ->
                        new Envelope(
                                null,
                                EnvelopeType.USER_CREATED,
                                "r",
                                0,
                                null,
                                List.of(),
                                "u",
                                "t"));
        assertThrows(
                NullPointerException.class,
                () -> new Envelope("i", null, "r", 0, null, List.of(), "u", "t"));
        assertThrows(
                NullPointerException.class,
                () ->
                        new Envelope(
                                "i",
                                EnvelopeType.USER_CREATED,
                                null,
                                0,
                                null,
                                List.of(),
                                "u",
                                "t"));
        assertThrows(
                NullPointerException.class,
                () ->
                        new Envelope(
                                "i",
                                EnvelopeType.USER_CREATED,
                                "r",
                                0,
                                null,
                                List.of(),
                                null,
                                "t"));
        assertThrows(
                NullPointerException.class,
                () ->
                        new Envelope(
                                "i",
                                EnvelopeType.USER_CREATED,
                                "r",
                                0,
                                null,
                                List.of(),
                                "u",
                                null));
    }

    @Test
    void findsTypesByWireName() {
        for (EnvelopeType type : EnvelopeType.values()) {
            assertEquals(type, EnvelopeType.fromWireName(type.wireName()).orElseThrow());
        }
        assertTrue(EnvelopeType.fromWireName("user.unknown").isEmpty());
    }
}
