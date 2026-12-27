package io.github.apacheborys.keycloak.events.dispatch;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.Tags;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Delivery counters and the outbox depth gauge, tagged by realm name (TDD-004 §4.3). Micrometer
 * holds a gauge's value weakly, so the depths are kept here.
 */
class DispatchMetrics {

    static final String DELIVERED = "event.delivery.delivered";
    static final String RETRIED = "event.delivery.retried";
    static final String DEAD = "event.delivery.dead";
    static final String DROPPED = "event.delivery.dropped";
    static final String DEPTH = "event.delivery.outbox.depth";

    private final MeterRegistry registry;
    private final Map<String, AtomicLong> depths = new ConcurrentHashMap<>();

    DispatchMetrics() {
        this(Metrics.globalRegistry);
    }

    DispatchMetrics(MeterRegistry registry) {
        this.registry = registry;
    }

    void count(String name, String realm, int amount) {
        if (amount > 0) {
            registry.counter(name, "realm", realm).increment(amount);
        }
    }

    /** Sets each realm's depth; realms no longer listed read zero. */
    void depths(Map<String, Long> byRealm) {
        depths.forEach((realm, value) -> value.set(byRealm.getOrDefault(realm, 0L)));
        byRealm.forEach(
                (realm, value) ->
                        depths.computeIfAbsent(
                                        realm,
                                        r ->
                                                registry.gauge(
                                                        DEPTH,
                                                        Tags.of("realm", r),
                                                        new AtomicLong()))
                                .set(value));
    }
}
