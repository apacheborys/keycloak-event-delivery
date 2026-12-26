package io.github.apacheborys.keycloak.events.transport;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class OutboxMessageTest {

    private static OutboxMessage message(String userId, String payload, int attempts) {
        return new OutboxMessage("e1", "r1", userId, "user.updated", payload, attempts);
    }

    @Test
    void acceptsAMessageWithOrWithoutUser() {
        assertEquals("u1", message("u1", "{}", 0).userId());
        assertEquals(null, message(null, "{}", 3).userId());
    }

    @Test
    void boundsThePayloadInUtf8Bytes() {
        assertDoesNotThrow(() -> message("u1", "a".repeat(OutboxMessage.MAX_PAYLOAD_BYTES), 0));
        assertThrows(
                IllegalArgumentException.class,
                () -> message("u1", "a".repeat(OutboxMessage.MAX_PAYLOAD_BYTES + 1), 0));
        // 2 bytes per character in UTF-8: half the characters reach the bound.
        assertThrows(
                IllegalArgumentException.class,
                () -> message("u1", "é".repeat(OutboxMessage.MAX_PAYLOAD_BYTES / 2 + 1), 0));
    }

    @Test
    void rejectsInvalidFields() {
        assertThrows(IllegalArgumentException.class, () -> message(" ", "{}", 0));
        assertThrows(IllegalArgumentException.class, () -> message("u1", "{}", -1));
        assertThrows(IllegalArgumentException.class, () -> message("u1", "", 0));
        assertThrows(
                IllegalArgumentException.class,
                () -> new OutboxMessage(null, "r1", null, "t", "{}", 0));
        assertThrows(
                IllegalArgumentException.class,
                () -> new OutboxMessage("e1", " ", null, "t", "{}", 0));
        assertThrows(
                IllegalArgumentException.class,
                () -> new OutboxMessage("e1", "r1", null, null, "{}", 0));
    }

    @Test
    void toStringNeverShowsThePayload() {
        String text = message("u1", "{\"secret\":\"s3cr3t\"}", 2).toString();
        assertFalse(text.contains("s3cr3t"));
        assertTrue(text.contains("id=e1") && text.contains("type=user.updated"));
    }
}
