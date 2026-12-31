package io.github.apacheborys.keycloak.events.dispatch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.RETURNS_SELF;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.apacheborys.keycloak.events.transport.DeliveryResult;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.persistence.Query;
import jakarta.persistence.TypedQuery;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

class OutboxStoreTest {

    private final EntityManager em = mock(EntityManager.class);
    private final OutboxStore store = new OutboxStore(3, () -> 0.5);

    @SuppressWarnings("unchecked")
    private <T> TypedQuery<T> typed(Class<T> type, List<T> result) {
        TypedQuery<T> q = mock(TypedQuery.class, RETURNS_SELF);
        when(q.getResultList()).thenReturn(result);
        when(em.createQuery(anyString(), eq(type))).thenReturn(q);
        return q;
    }

    private Query update(int count) {
        Query q = mock(Query.class, RETURNS_SELF);
        when(q.executeUpdate()).thenReturn(count);
        when(em.createQuery(anyString())).thenReturn(q);
        return q;
    }

    private static OutboxEntity entity(String id, String owner, int attempts) {
        OutboxEntity e = new OutboxEntity();
        e.id = id;
        e.realmId = "r1";
        e.destinationId = "d1";
        e.eventId = id;
        e.userId = "u1";
        e.type = "user.created";
        e.payload = "{}";
        e.status = OutboxEntity.PENDING;
        e.attempts = attempts;
        e.leaseOwner = owner;
        e.leaseUntil = owner == null ? null : 99L;
        return e;
    }

    @Test
    void findsDestinationsWithDueRows() {
        TypedQuery<Object[]> q =
                typed(Object[].class, List.<Object[]>of(new Object[] {"r1", "d1"}));
        assertEquals(List.of(new OutboxStore.Lane("r1", "d1")), store.dueLanes(em, 5L));
        verify(q).setParameter("now", 5L);
    }

    private static OutboxEntity row(String id, String userId, long createdAt) {
        OutboxEntity e = entity(id, null, 0);
        e.userId = userId;
        e.createdAt = createdAt;
        return e;
    }

    @Test
    void claimsOldestFirstAndHoldsRowsBehindAWaitingOne() {
        TypedQuery<OutboxEntity> q = typed(OutboxEntity.class, List.of());
        store.claim(em, Set.of("d1"), 1_000, "node-a", 60_000, 50);
        org.mockito.ArgumentCaptor<String> jpql = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(em).createQuery(jpql.capture(), eq(OutboxEntity.class));
        assertTrue(jpql.getValue().endsWith(" order by o.createdAt, o.id"), jpql.getValue());
        assertTrue(
                jpql.getValue().contains("e.destinationId = o.destinationId"),
                "a user's order is kept per destination");
        assertTrue(
                jpql.getValue()
                        .contains(
                                "e.userId = o.userId and e.status = 'PENDING'"
                                        + " and e.createdAt < o.createdAt"
                                        + " and (e.nextAttemptAt > :now"
                                        + " or (e.leaseUntil is not null and e.leaseUntil >="
                                        + " :now))"),
                jpql.getValue());
        verify(q).setParameter("now", 1_000L);
    }

    @Test
    void dropsRowsThatWouldOvertakeAnEarlierRowOutsideTheClaim() {
        // Another node locked a1 a moment ago, so skip-locked hid it: a2 and a3 must wait.
        TypedQuery<Object[]> earliest =
                typed(Object[].class, List.<Object[]>of(new Object[] {"d1", "alice", 10L}));
        List<OutboxEntity> rows =
                List.of(
                        row("a2", "alice", 20),
                        row("b1", "bob", 21),
                        row("a3", "alice", 22),
                        row("r", null, 23));

        List<OutboxEntity> kept = OutboxStore.withoutOvertaking(em, rows);

        assertEquals(List.of("b1", "r"), kept.stream().map(e -> e.id).toList());
        verify(earliest).setParameter("users", Set.of("alice", "bob"));
        verify(earliest).setParameter("ids", List.of("a2", "b1", "a3", "r"));
    }

    @Test
    void keepsRowsRecordedInTheSameMillisecondAsTheEarliestOutside() {
        typed(Object[].class, List.<Object[]>of(new Object[] {"d1", "alice", 20L}));
        List<OutboxEntity> kept =
                OutboxStore.withoutOvertaking(em, List.of(row("a2", "alice", 20)));
        assertEquals(1, kept.size());
    }

    @Test
    void asksNothingWhenNoClaimedRowHasAUser() {
        List<OutboxEntity> rows = List.of(row("r", null, 1));
        assertEquals(rows, OutboxStore.withoutOvertaking(em, rows));
        verifyNoInteractions(em);
    }

    @Test
    void claimsWithSkipLockedAndLeases() {
        OutboxEntity row = entity("m1", null, 1);
        row.eventId = "ev-1";
        TypedQuery<OutboxEntity> q = typed(OutboxEntity.class, List.of(row));
        typed(Object[].class, List.of());
        var claimed = store.claim(em, Set.of("d1"), 1_000, "node-a", 60_000, 50);
        verify(q).setLockMode(LockModeType.PESSIMISTIC_WRITE);
        verify(q).setHint("jakarta.persistence.lock.timeout", OutboxStore.SKIP_LOCKED);
        verify(q).setMaxResults(50);
        verify(q).setParameter("destinations", Set.of("d1"));
        assertEquals("node-a", row.leaseOwner);
        assertEquals(61_000L, row.leaseUntil);
        assertEquals("d1", claimed.get(0).destinationId());
        assertEquals("m1", claimed.get(0).rowId());
        assertEquals("ev-1", claimed.get(0).message().id(), "the transport gets the event id");
        assertEquals(1, claimed.get(0).message().attempts());
    }

    @Test
    void claimsNothingForNoRealms() {
        assertTrue(store.claim(em, Set.of(), 0, "n", 1, 1).isEmpty());
        verifyNoInteractions(em);
    }

    @Test
    void settlesEachOutcome() {
        OutboxEntity delivered = entity("d", "node-a", 0);
        OutboxEntity retried = entity("r", "node-a", 0);
        OutboxEntity exhausted = entity("x", "node-a", 2);
        OutboxEntity dead = entity("k", "node-a", 0);
        OutboxEntity stolen = entity("s", "node-b", 0);
        for (OutboxEntity e : List.of(delivered, retried, exhausted, dead, stolen)) {
            when(em.find(OutboxEntity.class, e.id, LockModeType.PESSIMISTIC_WRITE)).thenReturn(e);
        }
        Map<String, DeliveryResult> results = new LinkedHashMap<>();
        results.put("d", new DeliveryResult.Delivered("d"));
        results.put("r", new DeliveryResult.Retry("r", "503", Optional.of(Duration.ofSeconds(30))));
        results.put("x", new DeliveryResult.Retry("x", "timeout"));
        results.put("k", new DeliveryResult.Dead("k", "x".repeat(300)));
        results.put("s", new DeliveryResult.Delivered("s"));
        results.put("gone", new DeliveryResult.Delivered("gone"));
        var settled = store.settle(em, "node-a", results, 1_000);
        assertEquals(
                List.of(
                        OutboxStore.Outcome.DELIVERED,
                        OutboxStore.Outcome.RETRIED,
                        OutboxStore.Outcome.DEAD,
                        OutboxStore.Outcome.DEAD),
                settled.stream().map(OutboxStore.Settled::outcome).toList());
        verify(em).remove(delivered);
        verify(em, never()).remove(stolen);
        assertEquals(1, retried.attempts);
        assertEquals(31_000, retried.nextAttemptAt);
        assertNull(retried.leaseOwner);
        assertEquals(OutboxEntity.PENDING, retried.status);
        assertEquals(OutboxEntity.DEAD, exhausted.status);
        assertTrue(settled.get(2).reason().startsWith("attempts exhausted"));
        assertEquals(OutboxEntity.DEAD, dead.status);
        assertEquals(255, dead.lastError.length());
        assertEquals("node-b", stolen.leaseOwner);
    }

    @Test
    void backsOffWithJitterWithoutAHint() {
        OutboxEntity row = entity("r", "node-a", 1);
        when(em.find(OutboxEntity.class, "r", LockModeType.PESSIMISTIC_WRITE)).thenReturn(row);
        store.settle(em, "node-a", Map.of("r", new DeliveryResult.Retry("r", "503")), 0);
        assertEquals(2_000, row.nextAttemptAt, "half of 2^2 s");
    }

    @Test
    void releasesOnlyItsOwnLeases() {
        store.release(em, "n", List.of());
        verifyNoInteractions(em);
        Query q = update(1);
        store.release(em, "n", List.of("m1"));
        verify(q).setParameter("node", "n");
        verify(q).executeUpdate();
    }

    @Test
    void deletes() {
        Query q = update(4);
        assertEquals(4, store.deleteDeadBefore(em, 5));
        assertEquals(4, store.deleteRealm(em, "r1"));
        assertEquals(4, store.deleteDestination(em, "d1"));
        assertEquals(4, store.killWithoutDestination(em));
        verify(q).setParameter("cutoff", 5L);
        verify(q).setParameter("realm", "r1");
        verify(q).setParameter("destination", "d1");
        verify(q).setParameter("reason", OutboxStore.NO_DESTINATION);
    }

    @Test
    void reportsDepthAndRealms() {
        List<Object[]> rows = new ArrayList<>();
        rows.add(new Object[] {"r1", "d1", 3L});
        typed(Object[].class, rows);
        assertEquals(Map.of(new OutboxStore.Lane("r1", "d1"), 3L), store.depth(em));
        typed(Object[].class, List.<Object[]>of(new Object[] {"r1", "d1"}));
        assertEquals(List.of(new OutboxStore.Lane("r1", "d1")), store.lanes(em));
        typed(String.class, List.of("r1"));
        assertEquals(List.of("r1"), store.realms(em));
    }

    @Test
    void boundsADestinationInChunks() {
        assertEquals(0, store.bound(em, "r1", 10, 10));
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < 700; i++) {
            ids.add("m" + i);
        }
        TypedQuery<String> select = typed(String.class, ids);
        Query delete = mock(Query.class, RETURNS_SELF);
        when(delete.executeUpdate()).thenReturn(500, 200);
        when(em.createQuery("delete from OutboxEntity o where o.id in :ids")).thenReturn(delete);
        assertEquals(700, store.bound(em, "r1", 710, 10));
        verify(select).setMaxResults(700);
        verify(delete, times(2)).executeUpdate();
    }

    @Test
    void truncatesReasons() {
        assertEquals("", OutboxStore.truncate(null));
        assertEquals("short", OutboxStore.truncate("short"));
    }
}
