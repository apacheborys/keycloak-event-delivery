package io.github.apacheborys.keycloak.events.recording;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.RETURNS_SELF;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import java.util.List;
import org.junit.jupiter.api.Test;

class OutboxInsertTest {

    private final EntityManager em = mock(EntityManager.class);
    private final Query query = mock(Query.class, RETURNS_SELF);

    OutboxInsertTest() {
        when(em.createNativeQuery(anyString())).thenReturn(query);
    }

    @Test
    void setsPostgresTimeoutsInMillisecondsFirst() {
        OutboxInsert.insert(
                em,
                List.of(
                        new OutboxRow(
                                "id", "event", "dest", "realm", "user", "user.created", "{}", 5L)),
                200,
                true);
        verify(em).createNativeQuery(OutboxInsert.POSTGRES_TIMEOUTS);
        verify(query).setParameter(1, "200ms");
        verify(query).getSingleResult();
        verify(em).createNativeQuery(OutboxInsert.INSERT);
        verify(query).setHint(OutboxInsert.TIMEOUT_HINT, 200);
        verify(query).setParameter(1, "id");
        verify(query).setParameter(2, "realm");
        verify(query).setParameter(3, "user.created");
        verify(query).setParameter(4, "{}");
        verify(query).setParameter(5, 5L);
        verify(query).setParameter(6, "event");
        verify(query).setParameter(7, "dest");
        verify(query).setParameter(8, "user");
        verify(query).executeUpdate();
    }

    @Test
    void usesTheQueryTimeoutElsewhereAndSkipsAMissingUser() {
        OutboxInsert.insert(
                em,
                List.of(
                        new OutboxRow(
                                "id", "event", "dest", "realm", null, "user.created", "{}", 5L)),
                300,
                false);
        verify(em, never()).createNativeQuery(OutboxInsert.POSTGRES_TIMEOUTS);
        verify(em).createNativeQuery(OutboxInsert.INSERT_WITHOUT_USER);
        verify(query).setHint(OutboxInsert.TIMEOUT_HINT, 300);
        verify(query, never()).setParameter(eq(8), any());
        verify(query).executeUpdate();
    }

    @Test
    void insertsEveryDestinationsRowAfterOneTimeoutSetting() {
        OutboxInsert.insert(
                em,
                List.of(
                        new OutboxRow(
                                "a", "event", "d1", "realm", "user", "user.created", "{}", 5L),
                        new OutboxRow(
                                "b", "event", "d2", "realm", "user", "user.created", "{}", 5L)),
                200,
                true);
        verify(em).createNativeQuery(OutboxInsert.POSTGRES_TIMEOUTS);
        verify(query).setParameter(1, "a");
        verify(query).setParameter(1, "b");
        verify(query).setParameter(7, "d1");
        verify(query).setParameter(7, "d2");
        verify(query, times(2)).executeUpdate();
    }
}
