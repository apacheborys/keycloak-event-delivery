package io.github.apacheborys.keycloak.events.dispatch;

import io.github.apacheborys.keycloak.events.transport.DeliveryResult;
import io.github.apacheborys.keycloak.events.transport.OutboxMessage;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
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

    /** A claimed row: the message for the transport, and its realm. */
    record Claimed(String realmId, OutboxMessage message) {}

    /** What settling did to a row. */
    enum Outcome {
        DELIVERED,
        RETRIED,
        DEAD
    }

    /** What settling did, for the metrics and the log. */
    record Settled(String realmId, String id, Outcome outcome, String reason) {}

    private final int maxAttempts;
    private final DoubleSupplier random;

    OutboxStore(int maxAttempts, DoubleSupplier random) {
        this.maxAttempts = maxAttempts;
        this.random = random;
    }

    /** The realms that have due rows. */
    List<String> dueRealms(EntityManager em, long now) {
        return em.createQuery(
                        "select distinct o.realmId from OutboxEntity o where" + DUE, String.class)
                .setParameter("now", now)
                .getResultList();
    }

    /**
     * Claims up to {@code limit} due rows of the given realms, skipping rows another node has
     * locked, and leases them to this node.
     */
    List<Claimed> claim(
            EntityManager em,
            Collection<String> realmIds,
            long now,
            String node,
            long leaseMs,
            int limit) {
        if (realmIds.isEmpty()) {
            return List.of();
        }
        List<OutboxEntity> rows =
                em.createQuery(
                                "select o from OutboxEntity o where"
                                        + DUE
                                        + " and o.realmId in :realms order by o.nextAttemptAt",
                                OutboxEntity.class)
                        .setParameter("now", now)
                        .setParameter("realms", realmIds)
                        .setMaxResults(limit)
                        .setLockMode(LockModeType.PESSIMISTIC_WRITE)
                        .setHint("jakarta.persistence.lock.timeout", SKIP_LOCKED)
                        .getResultList();
        List<Claimed> claimed = new ArrayList<>(rows.size());
        for (OutboxEntity row : rows) {
            row.leaseOwner = node;
            row.leaseUntil = now + leaseMs;
            claimed.add(
                    new Claimed(
                            row.realmId,
                            new OutboxMessage(
                                    row.id,
                                    row.realmId,
                                    row.userId,
                                    row.type,
                                    row.payload,
                                    row.attempts)));
        }
        return claimed;
    }

    /**
     * Applies the results to the rows this node still leases. A row whose lease expired and was
     * claimed again belongs to its new owner and is left alone.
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
            return new Settled(row.realmId, row.id, Outcome.DELIVERED, null);
        }
        row.leaseOwner = null;
        row.leaseUntil = null;
        if (result instanceof DeliveryResult.Retry retry) {
            row.attempts++;
            row.lastError = truncate(retry.reason());
            if (row.attempts >= maxAttempts) {
                row.status = OutboxEntity.DEAD;
                return new Settled(
                        row.realmId, row.id, Outcome.DEAD, "attempts exhausted: " + retry.reason());
            }
            row.nextAttemptAt = now + Backoff.delayMs(row.attempts, retry.retryAfter(), random);
            return new Settled(row.realmId, row.id, Outcome.RETRIED, retry.reason());
        }
        DeliveryResult.Dead dead = (DeliveryResult.Dead) result;
        row.attempts++;
        row.status = OutboxEntity.DEAD;
        row.lastError = truncate(dead.reason());
        return new Settled(row.realmId, row.id, Outcome.DEAD, dead.reason());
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

    /** Pending rows per realm. */
    Map<String, Long> depth(EntityManager em) {
        return em
                .createQuery(
                        "select o.realmId, count(o) from OutboxEntity o where o.status = 'PENDING'"
                                + " group by o.realmId",
                        Object[].class)
                .getResultList()
                .stream()
                .collect(Collectors.toMap(r -> (String) r[0], r -> ((Number) r[1]).longValue()));
    }

    /** The realms that have rows of any status. */
    List<String> realms(EntityManager em) {
        return em.createQuery("select distinct o.realmId from OutboxEntity o", String.class)
                .getResultList();
    }

    /** Deletes a realm's oldest pending rows beyond the bound; returns how many. */
    int bound(EntityManager em, String realmId, long pending, int max) {
        if (pending <= max) {
            return 0;
        }
        List<String> oldest =
                em.createQuery(
                                "select o.id from OutboxEntity o where o.realmId = :realm"
                                        + " and o.status = 'PENDING' order by o.createdAt",
                                String.class)
                        .setParameter("realm", realmId)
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
