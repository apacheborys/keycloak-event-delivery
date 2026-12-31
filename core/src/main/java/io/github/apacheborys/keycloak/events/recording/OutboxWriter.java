package io.github.apacheborys.keycloak.events.recording;

import jakarta.persistence.EntityManager;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import org.jboss.logging.Logger;
import org.keycloak.connections.jpa.JpaConnectionProvider;
import org.keycloak.models.AbstractKeycloakTransaction;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.KeycloakTransactionManager;

/**
 * Writes outbox rows after the request's transaction commits, each in its own transaction (ADR
 * 0013). A failure is logged and counted, and never reaches the request.
 */
class OutboxWriter {

    private static final Logger LOG = Logger.getLogger(OutboxWriter.class);

    /** Runs a job in a new transaction of its own. */
    @FunctionalInterface
    interface NewTransaction {
        void run(Consumer<KeycloakSession> job);
    }

    private final NewTransaction newTransaction;
    private final int timeoutMs;
    private final BooleanSupplier postgres;
    private final RecordingMetrics metrics;

    OutboxWriter(
            NewTransaction newTransaction,
            int timeoutMs,
            BooleanSupplier postgres,
            RecordingMetrics metrics) {
        this.newTransaction = newTransaction;
        this.timeoutMs = timeoutMs;
        this.postgres = postgres;
        this.metrics = metrics;
    }

    /**
     * Writes an event's rows, one per destination, once the request's transaction has committed;
     * nothing if it rolls back. Without an active transaction the rows are written at once, still
     * in a transaction of their own.
     */
    void recordAfterCommit(KeycloakSession session, List<OutboxRow> rows, String realmName) {
        if (rows.isEmpty()) {
            return;
        }
        KeycloakTransactionManager transaction = session.getTransactionManager();
        if (!transaction.isActive()) {
            write(rows, realmName);
            return;
        }
        transaction.enlistAfterCompletion(
                new AbstractKeycloakTransaction() {
                    @Override
                    protected void commitImpl() {
                        write(rows, realmName);
                    }

                    @Override
                    protected void rollbackImpl() {
                        // The change did not happen, so there is no event to deliver.
                    }
                });
    }

    /** All of an event's rows in one transaction: either every destination gets it, or none. */
    void write(List<OutboxRow> rows, String realmName) {
        try {
            newTransaction.run(
                    session -> {
                        EntityManager em =
                                session.getProvider(JpaConnectionProvider.class).getEntityManager();
                        OutboxInsert.insert(em, rows, timeoutMs, postgres.getAsBoolean());
                    });
            metrics.recorded(realmName);
        } catch (RuntimeException e) {
            metrics.recordFailed(realmName);
            LOG.errorf(
                    "Event %s (%s) in realm %s was not recorded for its %d destinations: %s",
                    rows.get(0).eventId(),
                    rows.get(0).type(),
                    realmName,
                    rows.size(),
                    rootCause(e));
        }
    }

    /** The innermost cause's class and message; never the payload, which is not in them. */
    static String rootCause(Throwable e) {
        Throwable cause = e;
        while (cause.getCause() != null && cause.getCause() != cause) {
            cause = cause.getCause();
        }
        return cause.getClass().getName() + ": " + cause.getMessage();
    }
}
