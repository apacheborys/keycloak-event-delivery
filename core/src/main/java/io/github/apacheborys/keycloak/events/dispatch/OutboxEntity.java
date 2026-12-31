package io.github.apacheborys.keycloak.events.dispatch;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** A row of {@code EVD_OUTBOX} (TDD-004 §4.2), as the dispatcher reads and settles it. */
@Entity
@Table(name = "EVD_OUTBOX")
public class OutboxEntity {

    static final String PENDING = "PENDING";
    static final String DEAD = "DEAD";

    @Id
    @Column(name = "ID", length = 36)
    String id;

    @Column(name = "REALM_ID", length = 36, nullable = false)
    String realmId;

    /**
     * The destination's component; empty only for a 0.2 row whose realm had no tab (TDD-009 §4.2).
     */
    @Column(name = "DESTINATION_ID", length = 36)
    String destinationId;

    /** The event id, which the transports send; {@code id} is the row's own id since 0.3. */
    @Column(name = "EVENT_ID", length = 36, nullable = false)
    String eventId;

    @Column(name = "USER_ID", length = 36)
    String userId;

    @Column(name = "TYPE", length = 64, nullable = false)
    String type;

    @Column(name = "PAYLOAD", nullable = false)
    String payload;

    @Column(name = "STATUS", length = 16, nullable = false)
    String status;

    @Column(name = "ATTEMPTS", nullable = false)
    int attempts;

    @Column(name = "NEXT_ATTEMPT_AT", nullable = false)
    long nextAttemptAt;

    @Column(name = "LEASE_OWNER", length = 64)
    String leaseOwner;

    @Column(name = "LEASE_UNTIL")
    Long leaseUntil;

    @Column(name = "LAST_ERROR", length = 255)
    String lastError;

    @Column(name = "CREATED_AT", nullable = false)
    long createdAt;
}
