package io.github.apacheborys.keycloak.events.dispatch;

import io.github.apacheborys.keycloak.events.transport.DeliveryResult;
import io.github.apacheborys.keycloak.events.transport.OutboxMessage;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.DoubleSupplier;
import java.util.stream.Collectors;

/** The dispatcher's queries on {@code EVD_OUTBOX}. Each method runs in the caller's transaction. */
class OutboxStore {

    /** Hibernate reads a lock timeout of -2 as {@code SKIP LOCKED}, in each database's syntax. */
    static final int SKIP_LOCKED = -2;

    static final int LAST_ERROR_LENGTH = 255;

    private static final String DUE =
            " o.status = 'PENDING' and o.nextAttemptAt <= :now"
                    + " and (o.leaseUntil is null or o.leaseUntil < :now)";

    /** A destination of a realm that has rows (TDD-009 §4.2): the unit of delivery. */
    record Lane(String realmId, String destinationId) {}

    /**
     * A claimed row: its own id, its destination, and the message for the transport, whose id is
     * the event id.
     */
    record Claimed(String rowId, String destinationId, OutboxMessage message) {}

    /** What settling did to a row. */
    enum Outcome {
        DELIVERED,
        RETRIED,
        DEAD
    }

    /** What settling did, for the metrics and the log. */
    record Settled(String destinationId, String eventId, Outcome outcome, String reason) {}

    private final int maxAttempts;
    private final DoubleSupplier random;

    OutboxStore(int maxAttempts, DoubleSupplier random) {
        this.maxAttempts = maxAttempts;
        this.random = random;
    }

    /** The destinations that have due rows. */
    List<Lane> dueLanes(EntityManager em, long now) {
        return em
                .createQuery(
                        "select distinct o.realmId, o.destinationId from OutboxEntity o where"
                                + DUE
                                + " and o.destinationId is not null",
                        Object[].class)
                .setParameter("now", now)
                .getResultList()
                .stream()
                .map(r -> new Lane((String) r[0], (String) r[1]))
                .toList();
    }

    /**
     * A user's row waits while an earlier row of the same user for the same destination is pending
     * and not due: in backoff, or leased to a node that is sending it (TDD-004 §4.3, per-user
     * order; TDD-009 §4.2, per destination). A dead row no longer holds the user's later rows. Rows
     * without a user are never held.
     */
    private static final String NOT_HELD =
            " and not exists (select 1 from OutboxEntity e where e.destinationId = o.destinationId"
                    + " and e.userId = o.userId and e.status = 'PENDING'"
                    + " and e.createdAt < o.createdAt"
                    + " and (e.nextAttemptAt > :now"
                    + " or (e.leaseUntil is not null and e.leaseUntil >= :now)))";

    /**
     * Claims up to {@code limit} due rows of the given destinations, oldest first, skipping rows
     * another node has locked, and leases them to this node. A user's row is not claimed while an
     * earlier row of that user waits outside the claim, so each user's events are sent in the order
     * they were recorded.
     */
    List<Claimed> claim(
            EntityManager em,
            Collection<String> destinationIds,
            long now,
            String node,
            long leaseMs,
            int limit) {
        if (destinationIds.isEmpty()) {
            return List.of();
        }
        List<OutboxEntity> rows =
                em.createQuery(
                                "select o from OutboxEntity o where"
                                        + DUE
                                        + NOT_HELD
                                        + " and o.destinationId in :destinations"
                                        + " order by o.createdAt, o.id",
                                OutboxEntity.class)
                        .setParameter("now", now)
                        .setParameter("destinations", destinationIds)
                        .setMaxResults(limit)
                        .setLockMode(LockModeType.PESSIMISTIC_WRITE)
                        .setHint("jakarta.persistence.lock.timeout", SKIP_LOCKED)
                        .getResultList();
        rows = withoutOvertaking(em, rows);
        List<Claimed> claimed = new ArrayList<>(rows.size());
        for (OutboxEntity row : rows) {
            row.leaseOwner = node;
            row.leaseUntil = now + leaseMs;
            claimed.add(
                    new Claimed(
                            row.id,
                            row.destinationId,
                            new OutboxMessage(
                                    row.eventId,
                                    row.realmId,
                                    row.userId,
                                    row.type,
                                    row.payload,
                                    row.attempts)));
        }
        return claimed;
    }

    /**
     * Drops the rows that would overtake an earlier pending row of the same user that is not in
     * this claim. The claim query already holds rows behind one in backoff or leased; this closes
     * the race where another node has just locked the earlier row and skip-locked hid it from us.
     */
    static List<OutboxEntity> withoutOvertaking(EntityManager em, List<OutboxEntity> rows) {
        Set<String> users = new HashSet<>();
        Set<String> destinations = new HashSet<>();
        List<String> ids = new ArrayList<>(rows.size());
        for (OutboxEntity row : rows) {
            ids.add(row.id);
            if (row.userId != null) {
                users.add(row.userId);
                destinations.add(row.destinationId);
            }
        }
        if (users.isEmpty()) {
            return rows;
        }
        Map<String, Long> earliestOutside = new HashMap<>();
        em.createQuery(
                        "select o.destinationId, o.userId, min(o.createdAt) from OutboxEntity o"
                                + " where o.status = 'PENDING' and o.destinationId in :destinations"
                                + " and o.userId in :users and o.id not in :ids"
                                + " group by o.destinationId, o.userId",
                        Object[].class)
                .setParameter("destinations", destinations)
                .setParameter("users", users)
                .setParameter("ids", ids)
                .getResultList()
                .forEach(r -> earliestOutside.put(r[0] + "\0" + r[1], ((Number) r[2]).longValue()));
        if (earliestOutside.isEmpty()) {
            return rows;
        }
        List<OutboxEntity> kept = new ArrayList<>(rows.size());
        for (OutboxEntity row : rows) {
            Long earlier =
                    row.userId == null
                            ? null
                            : earliestOutside.get(row.destinationId + "\0" + row.userId);
            if (earlier == null || row.createdAt <= earlier) {
                kept.add(row);
            }
        }
        return kept;
    }

    /**
     * Applies the results, keyed by row id, to the rows this node still leases. A row whose lease
     * expired and was claimed again belongs to its new owner and is left alone.
     */
    List<Settled> settle(
            EntityManager em, String node, Map<String, DeliveryResult> results, long now) {
        List<Settled> settled = new ArrayList<>();
        for (Map.Entry<String, DeliveryResult> entry : results.entrySet()) {
            OutboxEntity row =
                    em.find(OutboxEntity.class, entry.getKey(), LockModeType.PESSIMISTIC_WRITE);
            if (row == null || !node.equals(row.leaseOwner)) {
                continue;
            }
            settled.add(apply(em, row, entry.getValue(), now));
        }
        return settled;
    }

    private Settled apply(EntityManager em, OutboxEntity row, DeliveryResult result, long now) {
        if (result instanceof DeliveryResult.Delivered) {
            em.remove(row);
            return new Settled(row.destinationId, row.eventId, Outcome.DELIVERED, null);
        }
        row.leaseOwner = null;
        row.leaseUntil = null;
        if (result instanceof DeliveryResult.Retry retry) {
            row.attempts++;
            row.lastError = truncate(retry.reason());
            if (row.attempts >= maxAttempts) {
                row.status = OutboxEntity.DEAD;
                return new Settled(
                        row.destinationId,
                        row.eventId,
                        Outcome.DEAD,
                        "attempts exhausted: " + retry.reason());
            }
            row.nextAttemptAt = now + Backoff.delayMs(row.attempts, retry.retryAfter(), random);
            return new Settled(row.destinationId, row.eventId, Outcome.RETRIED, retry.reason());
        }
        DeliveryResult.Dead dead = (DeliveryResult.Dead) result;
        row.attempts++;
        row.status = OutboxEntity.DEAD;
        row.lastError = truncate(dead.reason());
        return new Settled(row.destinationId, row.eventId, Outcome.DEAD, dead.reason());
    }

    /** Clears this node's lease on rows it did not send; no attempt is counted. */
    void release(EntityManager em, String node, Collection<String> ids) {
        if (ids.isEmpty()) {
            return;
        }
        em.createQuery(
                        "update OutboxEntity o set o.leaseOwner = null, o.leaseUntil = null"
                                + " where o.id in :ids and o.leaseOwner = :node")
                .setParameter("ids", ids)
                .setParameter("node", node)
                .executeUpdate();
    }

    /** Deletes dead rows created before the cutoff; returns how many. */
    int deleteDeadBefore(EntityManager em, long cutoff) {
        return em.createQuery(
                        "delete from OutboxEntity o where o.status = 'DEAD' and o.createdAt <"
                                + " :cutoff")
                .setParameter("cutoff", cutoff)
                .executeUpdate();
    }

    /** Deletes every row of a realm; returns how many. */
    int deleteRealm(EntityManager em, String realmId) {
        return em.createQuery("delete from OutboxEntity o where o.realmId = :realm")
                .setParameter("realm", realmId)
                .executeUpdate();
    }

    /** Deletes every row of a destination; returns how many. */
    int deleteDestination(EntityManager em, String destinationId) {
        return em.createQuery("delete from OutboxEntity o where o.destinationId = :destination")
                .setParameter("destination", destinationId)
                .executeUpdate();
    }

    /**
     * Marks dead the waiting rows that have no destination: rows of 0.2 whose realm had no tab at
     * the upgrade (TDD-009 §4.2). Nothing could ever send them. Returns how many.
     */
    int killWithoutDestination(EntityManager em) {
        return em.createQuery(
                        "update OutboxEntity o set o.status = 'DEAD', o.lastError = :reason"
                                + " where o.destinationId is null and o.status = 'PENDING'")
                .setParameter("reason", NO_DESTINATION)
                .executeUpdate();
    }

    static final String NO_DESTINATION = "no destination";

    /** Pending rows per destination. */
    Map<Lane, Long> depth(EntityManager em) {
        return em
                .createQuery(
                        "select o.realmId, o.destinationId, count(o) from OutboxEntity o"
                                + " where o.status = 'PENDING' and o.destinationId is not null"
                                + " group by o.realmId, o.destinationId",
                        Object[].class)
                .getResultList()
                .stream()
                .collect(
                        Collectors.toMap(
                                r -> new Lane((String) r[0], (String) r[1]),
                                r -> ((Number) r[2]).longValue()));
    }

    /** The realms that have rows of any status. */
    List<String> realms(EntityManager em) {
        return em.createQuery("select distinct o.realmId from OutboxEntity o", String.class)
                .getResultList();
    }

    /** The destinations that have rows of any status. */
    List<Lane> lanes(EntityManager em) {
        return em
                .createQuery(
                        "select distinct o.realmId, o.destinationId from OutboxEntity o"
                                + " where o.destinationId is not null",
                        Object[].class)
                .getResultList()
                .stream()
                .map(r -> new Lane((String) r[0], (String) r[1]))
                .toList();
    }

    /** Deletes a destination's oldest pending rows beyond the bound; returns how many. */
    int bound(EntityManager em, String destinationId, long pending, int max) {
        if (pending <= max) {
            return 0;
        }
        List<String> oldest =
                em.createQuery(
                                "select o.id from OutboxEntity o where o.destinationId ="
                                    + " :destination and o.status = 'PENDING' order by o.createdAt",
                                String.class)
                        .setParameter("destination", destinationId)
                        .setMaxResults((int) Math.min(pending - max, Integer.MAX_VALUE))
                        .getResultList();
        int dropped = 0;
        for (int from = 0; from < oldest.size(); from += 500) {
            dropped +=
                    em.createQuery("delete from OutboxEntity o where o.id in :ids")
                            .setParameter(
                                    "ids",
                                    oldest.subList(from, Math.min(from + 500, oldest.size())))
                            .executeUpdate();
        }
        return dropped;
    }

    static String truncate(String reason) {
        String text = Optional.ofNullable(reason).orElse("");
        return text.length() <= LAST_ERROR_LENGTH ? text : text.substring(0, LAST_ERROR_LENGTH);
    }
}
