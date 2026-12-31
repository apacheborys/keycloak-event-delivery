package io.github.apacheborys.keycloak.events.recording;

import java.util.Objects;

/**
 * A new outbox row (TDD-004 §4.2, TDD-009 §4.2): one per destination of an event. It starts {@code
 * PENDING}, with no attempts, due at once.
 *
 * @param id the row's own id
 * @param eventId the event id, which the transports send
 * @param destinationId the destination's component id
 * @param realmId the realm
 * @param userId the user, or null
 * @param type the envelope type
 * @param payload the envelope JSON
 * @param createdAt epoch milliseconds
 */
record OutboxRow(
        String id,
        String eventId,
        String destinationId,
        String realmId,
        String userId,
        String type,
        String payload,
        long createdAt) {

    OutboxRow {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(eventId, "eventId");
        Objects.requireNonNull(destinationId, "destinationId");
        Objects.requireNonNull(realmId, "realmId");
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(payload, "payload");
    }

    /** Never prints the payload. */
    @Override
    public String toString() {
        return "OutboxRow[id="
                + id
                + ", eventId="
                + eventId
                + ", destinationId="
                + destinationId
                + ", realmId="
                + realmId
                + ", type="
                + type
                + "]";
    }
}
