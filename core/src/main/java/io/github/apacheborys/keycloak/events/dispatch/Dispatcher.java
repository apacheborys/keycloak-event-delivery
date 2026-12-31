package io.github.apacheborys.keycloak.events.dispatch;

import io.github.apacheborys.keycloak.events.dispatch.OutboxStore.Claimed;
import io.github.apacheborys.keycloak.events.dispatch.OutboxStore.Lane;
import io.github.apacheborys.keycloak.events.dispatch.OutboxStore.Settled;
import io.github.apacheborys.keycloak.events.transport.DeliveryResult;
import io.github.apacheborys.keycloak.events.transport.OutboxMessage;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import java.util.function.LongSupplier;
import org.jboss.logging.Logger;

/**
 * Sends due outbox rows (TDD-004 §4.3). A batch claims rows with a lease in one short transaction,
 * sends them outside any transaction on the sender pool, and settles the results in another short
 * transaction. One batch runs at a time on a node; nodes share the work through the lease.
 */
class Dispatcher {

    private static final Logger LOG = Logger.getLogger(Dispatcher.class);

    /** Runs work in a transaction of its own and returns its result. */
    interface Transactions {
        <T> T inTransaction(Function<Work, T> work);
    }

    /** What a transaction offers the dispatcher. */
    interface Work {
        EntityManager em();

        /**
         * The delivery target of each destination that is enabled and whose transport exists, keyed
         * by destination id.
         */
        Map<String, Target> targets(List<Lane> lanes);

        /** Whether a realm still exists. */
        boolean realmExists(String realmId);

        /** Whether a realm's destination still exists. */
        boolean destinationExists(Lane lane);

        /** A destination's name for the metrics, or its id if it is gone. */
        String destinationName(Lane lane);

        /** A realm's name for the metrics, or its id if it is gone. */
        String realmName(String realmId);
    }

    /**
     * Sends one destination's messages through its transport; never throws for a target failure.
     */
    interface Target {
        String realmName();

        String destinationName();

        List<DeliveryResult> send(List<OutboxMessage> messages, Instant deadline);
    }

    private final Transactions transactions;
    private final OutboxStore store;
    private final DispatcherOptions options;
    private final CircuitBreaker circuits;
    private final DispatchMetrics metrics;
    private final ExecutorService coordinator;
    private final ExecutorService senders;
    private final LongSupplier clock;
    private final String node;
    private final AtomicBoolean running = new AtomicBoolean();
    private final long quietUntil;

    /**
     * While Keycloak starts, the outbox table may not exist yet (on 26.0 the schema is updated
     * after this extension starts), so a failing batch is logged as a warning, not an error.
     */
    static final long STARTUP_GRACE_MS = 120_000;

    Dispatcher(
            Transactions transactions,
            OutboxStore store,
            DispatcherOptions options,
            CircuitBreaker circuits,
            DispatchMetrics metrics,
            ExecutorService coordinator,
            ExecutorService senders,
            LongSupplier clock,
            String node) {
        this.transactions = transactions;
        this.store = store;
        this.options = options;
        this.circuits = circuits;
        this.metrics = metrics;
        this.coordinator = coordinator;
        this.senders = senders;
        this.clock = clock;
        this.node = node;
        this.quietUntil = clock.getAsLong() + STARTUP_GRACE_MS;
    }

    /** Starts a batch unless one is running; returns at once, so the timer never waits. */
    void trigger() {
        if (!running.compareAndSet(false, true)) {
            return;
        }
        try {
            coordinator.execute(
                    () -> {
                        try {
                            runBatch();
                        } catch (RuntimeException e) {
                            if (clock.getAsLong() < quietUntil) {
                                LOG.warnf(
                                        "Event delivery batch failed while Keycloak starts: %s", e);
                            } else {
                                LOG.errorf("Event delivery batch failed: %s", e);
                            }
                        } finally {
                            running.set(false);
                        }
                    });
        } catch (RejectedExecutionException e) {
            // The dispatcher is stopping.
            running.set(false);
        }
    }

    /**
     * When a send must return: one send timeout from its start, and never later than one send
     * timeout before the lease ends, which leaves time to settle.
     */
    private Instant deadline(long leaseUntil) {
        long sendTimeout = options.sendTimeoutMs();
        return Instant.ofEpochMilli(
                Math.min(clock.getAsLong() + sendTimeout, leaseUntil - sendTimeout));
    }

    /** One batch: claim, send, settle. Returns the number of rows claimed. */
    int runBatch() {
        long now = clock.getAsLong();
        long leaseUntil = now + options.leaseMs();
        Batch batch = transactions.inTransaction(work -> claim(work, now));
        if (batch.rows().isEmpty()) {
            return 0;
        }
        long lastStart = leaseUntil - 2 * options.sendTimeoutMs();
        Map<String, List<Claimed>> byDestination = batch.byDestination();
        Map<String, Future<List<DeliveryResult>>> started = new LinkedHashMap<>();
        List<String> notStarted = new ArrayList<>();
        byDestination.forEach(
                (destinationId, rows) -> {
                    if (clock.getAsLong() >= lastStart) {
                        rows.forEach(c -> notStarted.add(c.rowId()));
                        return;
                    }
                    Target target = batch.targets().get(destinationId);
                    List<OutboxMessage> messages = rows.stream().map(Claimed::message).toList();
                    started.put(
                            destinationId,
                            senders.submit(() -> target.send(messages, deadline(leaseUntil))));
                });
        // Results are keyed by row id: an event has one row per destination, and the transports
        // answer by event id, which is unique within one destination's batch.
        Map<String, DeliveryResult> results = new HashMap<>();
        List<String> unknown = new ArrayList<>();
        started.forEach(
                (destinationId, future) -> {
                    List<Claimed> rows = byDestination.get(destinationId);
                    List<DeliveryResult> answers =
                            await(future, leaseUntil - clock.getAsLong(), destinationId);
                    if (answers == null) {
                        rows.forEach(c -> unknown.add(c.rowId()));
                        return;
                    }
                    Map<String, DeliveryResult> byEvent = new HashMap<>();
                    answers.forEach(r -> byEvent.put(r.messageId(), r));
                    for (Claimed c : rows) {
                        String eventId = c.message().id();
                        results.put(
                                c.rowId(),
                                byEvent.getOrDefault(
                                        eventId,
                                        new DeliveryResult.Retry(
                                                eventId, "no result from the transport")));
                    }
                });
        if (!unknown.isEmpty()) {
            LOG.warnf(
                    "%d events were still sending when their lease ended; they will be sent again",
                    unknown.size());
        }
        long settleAt = clock.getAsLong();
        List<Settled> settled =
                transactions.inTransaction(
                        work -> {
                            store.release(work.em(), node, notStarted);
                            return store.settle(work.em(), node, results, settleAt);
                        });
        record(batch, settled, settleAt);
        return batch.rows().size();
    }

    private Batch claim(Work work, long now) {
        List<Lane> due = store.dueLanes(work.em(), now);
        List<Lane> closed =
                due.stream().filter(l -> circuits.allows(l.destinationId(), now)).toList();
        Map<String, Target> targets = closed.isEmpty() ? Map.of() : work.targets(closed);
        List<Claimed> rows =
                store.claim(
                        work.em(),
                        targets.keySet(),
                        now,
                        node,
                        options.leaseMs(),
                        options.batchSize());
        return new Batch(rows, targets);
    }

    private List<DeliveryResult> await(
            Future<List<DeliveryResult>> future, long waitMs, String destinationId) {
        try {
            return future.get(Math.max(waitMs, 0), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            future.cancel(true);
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            future.cancel(true);
            return null;
        } catch (ExecutionException | CancellationException e) {
            LOG.errorf("The transport of destination %s failed: %s", destinationId, e);
            return null;
        }
    }

    private void record(Batch batch, List<Settled> settled, long now) {
        for (Settled s : settled) {
            Target target = batch.targets().get(s.destinationId());
            String realm = target.realmName();
            String destination = target.destinationName();
            switch (s.outcome()) {
                case DELIVERED -> {
                    circuits.answered(s.destinationId());
                    metrics.count(DispatchMetrics.DELIVERED, realm, destination, 1);
                }
                case RETRIED -> {
                    metrics.count(DispatchMetrics.RETRIED, realm, destination, 1);
                    if (circuits.retried(s.destinationId(), now)) {
                        LOG.warnf(
                                "Event delivery to %s of realm %s paused for %d s after %d retries"
                                        + " in a row",
                                destination,
                                realm,
                                CircuitBreaker.OPEN_MS / 1000,
                                CircuitBreaker.THRESHOLD);
                    }
                }
                case DEAD -> {
                    circuits.answered(s.destinationId());
                    metrics.count(DispatchMetrics.DEAD, realm, destination, 1);
                    LOG.errorf(
                            "Event %s to %s of realm %s is dead: %s",
                            s.eventId(), destination, realm, s.reason());
                }
            }
        }
    }

    /**
     * Retention and the bound (TDD-004 §4.3, TDD-009 §4.2): dead rows past retention, rows of
     * deleted realms and destinations, waiting rows without a destination, and a destination's
     * oldest pending rows beyond the bound; then the depth gauge.
     */
    void housekeep() {
        long now = clock.getAsLong();
        transactions.inTransaction(
                work -> {
                    long cutoff = now - TimeUnit.DAYS.toMillis(options.retentionDays());
                    int expired = store.deleteDeadBefore(work.em(), cutoff);
                    if (expired > 0) {
                        LOG.infof(
                                "Deleted %d dead events older than %d days",
                                expired, options.retentionDays());
                    }
                    int orphans = store.killWithoutDestination(work.em());
                    if (orphans > 0) {
                        LOG.errorf(
                                "%d waiting events had no destination (their realm had no settings"
                                        + " at the upgrade to 0.3) and are dead",
                                orphans);
                    }
                    for (String realmId : store.realms(work.em())) {
                        if (!work.realmExists(realmId)) {
                            int gone = store.deleteRealm(work.em(), realmId);
                            LOG.infof("Deleted %d events of deleted realm %s", gone, realmId);
                        }
                    }
                    for (Lane lane : store.lanes(work.em())) {
                        if (work.realmExists(lane.realmId()) && !work.destinationExists(lane)) {
                            int gone = store.deleteDestination(work.em(), lane.destinationId());
                            LOG.infof(
                                    "Deleted %d events of removed destination %s of realm %s",
                                    gone, lane.destinationId(), work.realmName(lane.realmId()));
                        }
                    }
                    Map<List<String>, Long> byName = new HashMap<>();
                    for (Map.Entry<Lane, Long> entry : store.depth(work.em()).entrySet()) {
                        Lane lane = entry.getKey();
                        String realm = work.realmName(lane.realmId());
                        String destination = work.destinationName(lane);
                        int dropped =
                                store.bound(
                                        work.em(),
                                        lane.destinationId(),
                                        entry.getValue(),
                                        options.maxRowsPerRealm());
                        if (dropped > 0) {
                            metrics.count(DispatchMetrics.DROPPED, realm, destination, dropped);
                            LOG.errorf(
                                    "Destination %s of realm %s had more than %d pending events;"
                                            + " dropped the %d oldest. Run the reconcile to repair"
                                            + " what they carried",
                                    destination, realm, options.maxRowsPerRealm(), dropped);
                        }
                        byName.merge(
                                List.of(realm, destination), entry.getValue() - dropped, Long::sum);
                    }
                    metrics.depths(byName);
                    return null;
                });
    }

    /** A claimed batch, grouped by destination in claim order. */
    record Batch(List<Claimed> rows, Map<String, Target> targets) {
        Map<String, List<Claimed>> byDestination() {
            Map<String, List<Claimed>> groups = new LinkedHashMap<>();
            rows.forEach(
                    c -> groups.computeIfAbsent(c.destinationId(), d -> new ArrayList<>()).add(c));
            return groups;
        }
    }
}
