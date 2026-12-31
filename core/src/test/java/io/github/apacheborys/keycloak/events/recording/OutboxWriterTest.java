package io.github.apacheborys.keycloak.events.recording;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.RETURNS_SELF;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceException;
import jakarta.persistence.Query;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.keycloak.connections.jpa.JpaConnectionProvider;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.KeycloakTransaction;
import org.keycloak.models.KeycloakTransactionManager;
import org.mockito.ArgumentCaptor;

class OutboxWriterTest {

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final List<Consumer<KeycloakSession>> jobs = new ArrayList<>();
    private final OutboxWriter writer =
            new OutboxWriter(jobs::add, 200, () -> true, new RecordingMetrics(registry));
    private final List<OutboxRow> row =
            List.of(
                    new OutboxRow(
                            "id", "event", "dest", "realm-id", "user", "user.created", "{}", 1L));

    private KeycloakSession session(boolean active) {
        KeycloakSession session = mock(KeycloakSession.class);
        KeycloakTransactionManager manager = mock(KeycloakTransactionManager.class);
        when(session.getTransactionManager()).thenReturn(manager);
        when(manager.isActive()).thenReturn(active);
        return session;
    }

    private double count(String name) {
        var counter = registry.find(name).tag("realm", "demo").counter();
        return counter == null ? 0 : counter.count();
    }

    @Test
    void writesOnlyAfterTheRequestCommits() {
        KeycloakSession session = session(true);
        writer.recordAfterCommit(session, row, "demo");
        assertTrue(jobs.isEmpty(), "nothing is written inside the request's transaction");
        ArgumentCaptor<KeycloakTransaction> after =
                ArgumentCaptor.forClass(KeycloakTransaction.class);
        verify(session.getTransactionManager()).enlistAfterCompletion(after.capture());
        after.getValue().begin();
        after.getValue().commit();
        assertEquals(1, jobs.size());
        assertEquals(1, count(RecordingMetrics.RECORDED));
    }

    @Test
    void writesNothingWhenTheRequestRollsBack() {
        KeycloakSession session = session(true);
        writer.recordAfterCommit(session, row, "demo");
        ArgumentCaptor<KeycloakTransaction> after =
                ArgumentCaptor.forClass(KeycloakTransaction.class);
        verify(session.getTransactionManager()).enlistAfterCompletion(after.capture());
        after.getValue().begin();
        after.getValue().rollback();
        assertTrue(jobs.isEmpty());
    }

    @Test
    void writesAtOnceWithoutATransaction() {
        KeycloakSession session = session(false);
        writer.recordAfterCommit(session, row, "demo");
        verify(session.getTransactionManager(), never())
                .enlistAfterCompletion(org.mockito.ArgumentMatchers.any());
        assertEquals(1, jobs.size());
    }

    @Test
    void insertsThroughTheNewTransactionsEntityManager() {
        KeycloakSession inner = mock(KeycloakSession.class);
        JpaConnectionProvider jpa = mock(JpaConnectionProvider.class);
        EntityManager em = mock(EntityManager.class);
        Query query = mock(Query.class, RETURNS_SELF);
        when(inner.getProvider(JpaConnectionProvider.class)).thenReturn(jpa);
        when(jpa.getEntityManager()).thenReturn(em);
        when(em.createNativeQuery(anyString())).thenReturn(query);
        writer.write(row, "demo");
        jobs.get(0).accept(inner);
        verify(em).createNativeQuery(OutboxInsert.POSTGRES_TIMEOUTS);
        verify(query).executeUpdate();
    }

    @Test
    void countsAFailureAndNeverThrows() {
        OutboxWriter failing =
                new OutboxWriter(
                        job -> {
                            throw new PersistenceException(
                                    "wrapped", new IllegalStateException("relation missing"));
                        },
                        200,
                        () -> false,
                        new RecordingMetrics(registry));
        failing.write(row, "demo");
        assertEquals(1, count(RecordingMetrics.RECORD_FAILURES));
        assertEquals(0, count(RecordingMetrics.RECORDED));
    }

    @Test
    void writesNothingForAnEventWithoutRows() {
        writer.recordAfterCommit(session(true), List.of(), "demo");
        assertTrue(jobs.isEmpty());
    }

    @Test
    void reportsTheInnermostCause() {
        assertEquals(
                "java.lang.IllegalStateException: inner",
                OutboxWriter.rootCause(
                        new RuntimeException("outer", new IllegalStateException("inner"))));
        assertEquals(
                "java.lang.RuntimeException: only",
                OutboxWriter.rootCause(new RuntimeException("only")));
    }

    @Test
    void neverPrintsAPayload() {
        assertTrue(
                !new OutboxRow("i", "e", "d", "r", null, "t", "{\"secret\":1}", 0)
                        .toString()
                        .contains("secret"));
    }
}
