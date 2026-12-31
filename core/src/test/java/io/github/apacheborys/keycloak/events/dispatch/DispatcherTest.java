package io.github.apacheborys.keycloak.events.dispatch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.apacheborys.keycloak.events.dispatch.OutboxStore.Claimed;
import io.github.apacheborys.keycloak.events.dispatch.OutboxStore.Lane;
import io.github.apacheborys.keycloak.events.dispatch.OutboxStore.Settled;
import io.github.apacheborys.keycloak.events.transport.DeliveryResult;
import io.github.apacheborys.keycloak.events.transport.OutboxMessage;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class DispatcherTest {

    private static final DispatcherOptions OPTIONS =
            new DispatcherOptions(2_000, 50, 2, 1_000, 100, 20, 7, 10);

    private final OutboxStore store = mock(OutboxStore.class);
    private final EntityManager em = mock(EntityManager.class);
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final CircuitBreaker circuits = new CircuitBreaker();
    private final AtomicLong now = new AtomicLong(10_000);
    private final ExecutorService senders = Executors.newFixedThreadPool(2);
    private final Map<String, Dispatcher.Target> targets = new HashMap<>();
    private final Set<String> existing = new java.util.HashSet<>(Set.of("r1", "r2"));
    private final Set<String> destinations = new java.util.HashSet<>(Set.of("r1", "r2", "d9"));

    /** In these tests a destination's id is its realm's id, unless a test says otherwise. */
    private static List<Lane> lanes(String... ids) {
        return java.util.Arrays.stream(ids).map(id -> new Lane(id, id)).toList();
    }

    private ExecutorService coordinator = new Direct();

    @AfterEach
    void tearDown() {
        senders.shutdownNow();
    }

    /** Runs submitted work on the calling thread. */
    static class Direct extends AbstractExecutorService {
        @Override
        public void execute(Runnable command) {
            command.run();
        }

        @Override
        public void shutdown() {}

        @Override
        public List<Runnable> shutdownNow() {
            return List.of();
        }

        @Override
        public boolean isShutdown() {
            return false;
        }

        @Override
        public boolean isTerminated() {
            return false;
        }

        @Override
        public boolean awaitTermination(long timeout, TimeUnit unit) {
            return true;
        }
    }

    private final Dispatcher.Work work =
            new Dispatcher.Work() {
                @Override
                public EntityManager em() {
                    return em;
                }

                @Override
                public Map<String, Dispatcher.Target> targets(List<Lane> lanes) {
                    Map<String, Dispatcher.Target> found = new HashMap<>();
                    lanes.stream()
                            .map(Lane::destinationId)
                            .filter(targets::containsKey)
                            .forEach(d -> found.put(d, targets.get(d)));
                    return found;
                }

                @Override
                public boolean destinationExists(Lane lane) {
                    return destinations.contains(lane.destinationId());
                }

                @Override
                public String destinationName(Lane lane) {
                    return lane.destinationId() + "-dest";
                }

                @Override
                public boolean realmExists(String realmId) {
                    return existing.contains(realmId);
                }

                @Override
                public String realmName(String realmId) {
                    return existing.contains(realmId) ? realmId + "-name" : realmId;
                }
            };

    private final Dispatcher.Transactions transactions =
            new Dispatcher.Transactions() {
                @Override
                public <T> T inTransaction(Function<Dispatcher.Work, T> fn) {
                    return fn.apply(work);
                }
            };

    private Dispatcher dispatcher() {
        return new Dispatcher(
                transactions,
                store,
                OPTIONS,
                circuits,
                new DispatchMetrics(registry),
                coordinator,
                senders,
                now::get,
                "node-a");
    }

    private static Claimed row(String destination, String id) {
        return new Claimed(
                id, destination, new OutboxMessage(id, destination, null, "user.created", "{}", 0));
    }

    private static Dispatcher.Target target(
            String name, Function<List<OutboxMessage>, List<DeliveryResult>> send) {
        return new Dispatcher.Target() {
            @Override
            public String realmName() {
                return name;
            }

            @Override
            public String destinationName() {
                return name + "-dest";
            }

            @Override
            public List<DeliveryResult> send(List<OutboxMessage> messages, Instant deadline) {
                return send.apply(messages);
            }
        };
    }

    @SuppressWarnings("unchecked")
    private Map<String, DeliveryResult> settledResults() {
        ArgumentCaptor<Map<String, DeliveryResult>> results = ArgumentCaptor.forClass(Map.class);
        verify(store).settle(eq(em), eq("node-a"), results.capture(), anyLong());
        return results.getValue();
    }

    private double counter(String name, String realm) {
        var c = registry.find(name).tag("realm", realm).counter();
        return c == null ? 0 : c.count();
    }

    @Test
    void doesNothingWithoutDueRows() {
        when(store.dueLanes(em, 10_000)).thenReturn(lanes());
        when(store.claim(eq(em), anyCollection(), anyLong(), anyString(), anyLong(), anyInt()))
                .thenReturn(List.of());
        assertEquals(0, dispatcher().runBatch());
        verify(store, never()).settle(any(), any(), anyMap(), anyLong());
    }

    @Test
    void givesEachSendADeadlineInsideTheLease() {
        when(store.dueLanes(em, 10_000)).thenReturn(lanes("r1"));
        List<Instant> deadlines = new ArrayList<>();
        targets.put(
                "r1",
                new Dispatcher.Target() {
                    @Override
                    public String realmName() {
                        return "demo";
                    }

                    @Override
                    public String destinationName() {
                        return "demo-dest";
                    }

                    @Override
                    public List<DeliveryResult> send(
                            List<OutboxMessage> messages, Instant deadline) {
                        deadlines.add(deadline);
                        return List.of(new DeliveryResult.Delivered("m1"));
                    }
                });
        when(store.claim(eq(em), anyCollection(), anyLong(), anyString(), anyLong(), anyInt()))
                .thenReturn(List.of(row("r1", "m1")));
        when(store.settle(eq(em), eq("node-a"), anyMap(), anyLong())).thenReturn(List.of());
        dispatcher().runBatch();
        long leaseUntil = 10_000 + OPTIONS.leaseMs();
        assertEquals(
                List.of(
                        Instant.ofEpochMilli(
                                Math.min(
                                        10_000 + OPTIONS.sendTimeoutMs(),
                                        leaseUntil - OPTIONS.sendTimeoutMs()))),
                deadlines);
    }

    @Test
    void claimsSendsAndSettles() {
        when(store.dueLanes(em, 10_000)).thenReturn(lanes("r1", "r2"));
        targets.put(
                "r1",
                target(
                        "demo",
                        msgs ->
                                List.of(
                                        new DeliveryResult.Delivered("m1"),
                                        new DeliveryResult.Retry("m2", "503"))));
        when(store.claim(em, Set.of("r1"), 10_000, "node-a", 1_000, 50))
                .thenReturn(List.of(row("r1", "m1"), row("r1", "m2"), row("r1", "m3")));
        when(store.settle(eq(em), eq("node-a"), anyMap(), anyLong()))
                .thenReturn(
                        List.of(
                                new Settled("r1", "m1", OutboxStore.Outcome.DELIVERED, null),
                                new Settled("r1", "m2", OutboxStore.Outcome.RETRIED, "503"),
                                new Settled("r1", "m3", OutboxStore.Outcome.DEAD, "gone")));
        assertEquals(3, dispatcher().runBatch());
        Map<String, DeliveryResult> results = settledResults();
        assertTrue(results.get("m1") instanceof DeliveryResult.Delivered);
        assertEquals("503", ((DeliveryResult.Retry) results.get("m2")).reason());
        assertEquals(
                "no result from the transport",
                ((DeliveryResult.Retry) results.get("m3")).reason());
        verify(store).release(em, "node-a", List.of());
        assertEquals(1, counter(DispatchMetrics.DELIVERED, "demo"));
        assertEquals(1, counter(DispatchMetrics.RETRIED, "demo"));
        assertEquals(1, counter(DispatchMetrics.DEAD, "demo"));
    }

    @Test
    void sendsAnEventToEachDestinationAndSettlesEachRow() {
        when(store.dueLanes(em, 10_000))
                .thenReturn(List.of(new Lane("r1", "symfony"), new Lane("r1", "laravel")));
        targets.put(
                "symfony", target("demo", msgs -> List.of(new DeliveryResult.Delivered("ev-1"))));
        targets.put(
                "laravel",
                target("demo", msgs -> List.of(new DeliveryResult.Retry("ev-1", "503"))));
        Claimed toSymfony =
                new Claimed(
                        "row-s",
                        "symfony",
                        new OutboxMessage("ev-1", "r1", null, "user.created", "{}", 0));
        Claimed toLaravel =
                new Claimed(
                        "row-l",
                        "laravel",
                        new OutboxMessage("ev-1", "r1", null, "user.created", "{}", 0));
        when(store.claim(eq(em), anyCollection(), anyLong(), anyString(), anyLong(), anyInt()))
                .thenReturn(List.of(toSymfony, toLaravel));
        when(store.settle(eq(em), eq("node-a"), anyMap(), anyLong())).thenReturn(List.of());
        assertEquals(2, dispatcher().runBatch());
        Map<String, DeliveryResult> results = settledResults();
        assertTrue(results.get("row-s") instanceof DeliveryResult.Delivered);
        assertTrue(results.get("row-l") instanceof DeliveryResult.Retry);
    }

    @Test
    void skipsRealmsWithAnOpenCircuit() {
        for (int i = 0; i < CircuitBreaker.THRESHOLD; i++) {
            circuits.retried("r1", 10_000);
        }
        when(store.dueLanes(em, 10_000)).thenReturn(lanes("r1"));
        targets.put("r1", target("demo", msgs -> List.of()));
        dispatcher().runBatch();
        verify(store).claim(em, Set.of(), 10_000, "node-a", 1_000, 50);
    }

    @Test
    void opensTheCircuitAfterARunOfRetries() {
        when(store.dueLanes(em, 10_000)).thenReturn(lanes("r1"));
        targets.put("r1", target("demo", msgs -> List.of()));
        List<Claimed> rows = new ArrayList<>();
        List<Settled> settled = new ArrayList<>();
        for (int i = 0; i < CircuitBreaker.THRESHOLD; i++) {
            rows.add(row("r1", "m" + i));
            settled.add(new Settled("r1", "m" + i, OutboxStore.Outcome.RETRIED, "timeout"));
        }
        when(store.claim(eq(em), anyCollection(), anyLong(), anyString(), anyLong(), anyInt()))
                .thenReturn(rows);
        when(store.settle(eq(em), eq("node-a"), anyMap(), anyLong())).thenReturn(settled);
        dispatcher().runBatch();
        assertFalse(circuits.allows("r1", 10_001));
    }

    @Test
    void releasesRowsItHasNoTimeLeftToSend() {
        when(store.dueLanes(any(), anyLong())).thenReturn(lanes("r1"));
        targets.put(
                "r1",
                target(
                        "demo",
                        msgs -> {
                            throw new AssertionError("must not send");
                        }));
        when(store.claim(eq(em), anyCollection(), anyLong(), anyString(), anyLong(), anyInt()))
                .thenAnswer(
                        i -> {
                            now.set(10_000 + OPTIONS.leaseMs() - 2 * OPTIONS.sendTimeoutMs());
                            return List.of(row("r1", "m1"));
                        });
        dispatcher().runBatch();
        verify(store).release(em, "node-a", List.of("m1"));
        assertTrue(settledResults().isEmpty());
    }

    @Test
    void leavesRowsThatAreStillSendingWhenTheLeaseEnds() throws Exception {
        CountDownLatch never = new CountDownLatch(1);
        when(store.dueLanes(any(), anyLong())).thenReturn(lanes("r1"));
        targets.put(
                "r1",
                target(
                        "demo",
                        msgs -> {
                            try {
                                never.await();
                            } catch (InterruptedException e) {
                                Thread.currentThread().interrupt();
                            }
                            return List.of();
                        }));
        when(store.claim(eq(em), anyCollection(), anyLong(), anyString(), anyLong(), anyInt()))
                .thenReturn(List.of(row("r1", "m1")));
        Dispatcher d = dispatcher();
        d.runBatch();
        assertTrue(settledResults().isEmpty(), "the outcome is unknown: the lease decides");
    }

    @Test
    void treatsAFailedSendAsUnknown() {
        when(store.dueLanes(em, 10_000)).thenReturn(lanes("r1"));
        targets.put(
                "r1",
                target(
                        "demo",
                        msgs -> {
                            throw new IllegalStateException("bug");
                        }));
        when(store.claim(eq(em), anyCollection(), anyLong(), anyString(), anyLong(), anyInt()))
                .thenReturn(List.of(row("r1", "m1")));
        dispatcher().runBatch();
        assertTrue(settledResults().isEmpty());
    }

    @Test
    void runsOneBatchAtATime() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        coordinator = Executors.newSingleThreadExecutor();
        when(store.dueLanes(any(), anyLong()))
                .thenAnswer(
                        i -> {
                            started.countDown();
                            release.await();
                            return List.of();
                        });
        Dispatcher d = dispatcher();
        d.trigger();
        started.await();
        d.trigger();
        release.countDown();
        coordinator.shutdown();
        assertTrue(coordinator.awaitTermination(5, TimeUnit.SECONDS));
        verify(store).dueLanes(any(), anyLong());
    }

    @Test
    void survivesAFailingBatchAndARejectedTrigger() {
        when(store.dueLanes(any(), anyLong())).thenThrow(new IllegalStateException("db down"));
        Dispatcher d = dispatcher();
        d.trigger();
        now.addAndGet(Dispatcher.STARTUP_GRACE_MS);
        d.trigger();
        verify(store, org.mockito.Mockito.times(2)).dueLanes(any(), anyLong());
        java.util.concurrent.atomic.AtomicInteger attempts =
                new java.util.concurrent.atomic.AtomicInteger();
        coordinator =
                new Direct() {
                    @Override
                    public void execute(Runnable command) {
                        attempts.incrementAndGet();
                        throw new RejectedExecutionException("stopped");
                    }
                };
        Dispatcher rejected = dispatcher();
        rejected.trigger();
        rejected.trigger();
        assertEquals(2, attempts.get(), "the guard was reset after the rejection");
    }

    @Test
    void housekeeps() {
        existing.remove("r2");
        when(store.deleteDeadBefore(em, 10_000 - TimeUnit.DAYS.toMillis(7))).thenReturn(2);
        when(store.realms(em)).thenReturn(List.of("r1", "r2"));
        when(store.lanes(em)).thenReturn(List.of(new Lane("r1", "r1"), new Lane("r1", "gone")));
        when(store.killWithoutDestination(em)).thenReturn(3);
        when(store.depth(em)).thenReturn(Map.of(new Lane("r1", "r1"), 12L));
        when(store.bound(em, "r1", 12L, 10)).thenReturn(2);
        dispatcher().housekeep();
        verify(store).deleteRealm(em, "r2");
        verify(store, never()).deleteRealm(em, "r1");
        verify(store).killWithoutDestination(em);
        verify(store).deleteDestination(em, "gone");
        verify(store, never()).deleteDestination(em, "r1");
        assertEquals(2, counter(DispatchMetrics.DROPPED, "r1-name"));
        assertEquals(
                10,
                registry.get(DispatchMetrics.DEPTH)
                        .tag("realm", "r1-name")
                        .tag("destination", "r1-dest")
                        .gauge()
                        .value());
    }

    @Test
    void housekeepsQuietly() {
        when(store.realms(em)).thenReturn(List.of());
        when(store.lanes(em)).thenReturn(List.of());
        when(store.depth(em)).thenReturn(Map.of());
        dispatcher().housekeep();
        verify(store, never()).deleteRealm(any(), anyString());
        verify(store, never()).deleteDestination(any(), anyString());
    }
}
