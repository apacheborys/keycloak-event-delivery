package io.github.apacheborys.keycloak.events.transport;

import java.nio.charset.StandardCharsets;

/**
 * One row of the outbox, as a transport sees it.
 *
 * @param id the event id, also the idempotency key
 * @param realmId the realm the event belongs to
 * @param userId the user the event is about, the ordering key; {@code null} when there is none
 * @param type the envelope type, for example {@code user.updated}
 * @param payload the envelope JSON, at most {@link #MAX_PAYLOAD_BYTES} bytes in UTF-8
 * @param attempts how many sends were tried before this one
 */
public record OutboxMessage(
        String id, String realmId, String userId, String type, String payload, int attempts) {

    /** The largest payload a row holds (TDD-004 §4.2). */
    public static final int MAX_PAYLOAD_BYTES = 16 * 1024;

    public OutboxMessage {
        Require.text(id, "id");
        Require.text(realmId, "realmId");
        Require.text(type, "type");
        Require.text(payload, "payload");
        if (userId != null && userId.isBlank()) {
            throw new IllegalArgumentException("userId must be null or not blank");
        }
        if (attempts < 0) {
            throw new IllegalArgumentException("attempts must not be negative");
        }
        if (payload.getBytes(StandardCharsets.UTF_8).length > MAX_PAYLOAD_BYTES) {
            throw new IllegalArgumentException("payload exceeds " + MAX_PAYLOAD_BYTES + " bytes");
        }
    }

    /** Never prints the payload: logs carry the event id and type only. */
    @Override
    public String toString() {
        return "OutboxMessage[id="
                + id
                + ", realmId="
                + realmId
                + ", type="
                + type
                + ", attempts="
                + attempts
                + "]";
    }
}
