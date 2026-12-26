package io.github.apacheborys.keycloak.events.recording;

import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;

/**
 * Inserts one outbox row with a short timeout, so a locked or slow table never holds the thread
 * long (TDD-004 §4.2). On PostgreSQL the statement and lock timeouts are set for the transaction in
 * milliseconds; elsewhere the JPA query timeout applies, whose granularity depends on the driver.
 */
final class OutboxInsert {

    static final String INSERT =
            "INSERT INTO EVD_OUTBOX (ID, REALM_ID, TYPE, PAYLOAD, STATUS, ATTEMPTS,"
                + " NEXT_ATTEMPT_AT, CREATED_AT, USER_ID) VALUES (?1, ?2, ?3, ?4, 'PENDING', 0, ?5,"
                + " ?5, ?6)";

    /** Without the user id: a null parameter has no type for every driver to bind. */
    static final String INSERT_WITHOUT_USER =
            "INSERT INTO EVD_OUTBOX (ID, REALM_ID, TYPE, PAYLOAD, STATUS, ATTEMPTS,"
                    + " NEXT_ATTEMPT_AT, CREATED_AT) VALUES (?1, ?2, ?3, ?4, 'PENDING', 0, ?5, ?5)";

    static final String POSTGRES_TIMEOUTS =
            "SELECT set_config('statement_timeout', ?1, true), set_config('lock_timeout', ?1,"
                    + " true)";

    static final String TIMEOUT_HINT = "jakarta.persistence.query.timeout";

    private OutboxInsert() {}

    static void insert(EntityManager em, OutboxRow row, int timeoutMs, boolean postgres) {
        if (postgres) {
            em.createNativeQuery(POSTGRES_TIMEOUTS)
                    .setParameter(1, timeoutMs + "ms")
                    .getSingleResult();
        }
        Query insert =
                em.createNativeQuery(row.userId() == null ? INSERT_WITHOUT_USER : INSERT)
                        .setHint(TIMEOUT_HINT, timeoutMs)
                        .setParameter(1, row.id())
                        .setParameter(2, row.realmId())
                        .setParameter(3, row.type())
                        .setParameter(4, row.payload())
                        .setParameter(5, row.createdAt());
        if (row.userId() != null) {
            insert.setParameter(6, row.userId());
        }
        insert.executeUpdate();
    }
}
