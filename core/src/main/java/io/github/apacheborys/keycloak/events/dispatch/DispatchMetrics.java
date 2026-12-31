package io.github.apacheborys.keycloak.events.dispatch;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.Tags;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Delivery counters and the outbox depth gauge, tagged by realm name and destination name (TDD-004
 * §4.3, TDD-009 §4.2). Micrometer holds a gauge's value weakly, so the depths are kept here.
 */
class DispatchMetrics {

    static final String DELIVERED = "event.delivery.delivered";
    static final String RETRIED = "event.delivery.retried";
    static final String DEAD = "event.delivery.dead";
    static final String DROPPED = "event.delivery.dropped";
    static final String DEPTH = "event.delivery.outbox.depth";

    private final MeterRegistry registry;
    private final Map<List<String>, AtomicLong> depths = new ConcurrentHashMap<>();

    DispatchMetrics() {
        this(Metrics.globalRegistry);
    }

    DispatchMetrics(MeterRegistry registry) {
        this.registry = registry;
    }

    void count(String name, String realm, String destination, int amount) {
        if (amount > 0) {
            registry.counter(name, "realm", realm, "destination", destination).increment(amount);
        }
    }

    /**
     * Sets each destination's depth, keyed by [realm, destination]; destinations no longer listed
     * read zero.
     */
    void depths(Map<List<String>, Long> byDestination) {
        depths.forEach((key, value) -> value.set(byDestination.getOrDefault(key, 0L)));
        byDestination.forEach(
                (key, value) ->
                        depths.computeIfAbsent(
                                        key,
                                        k ->
                                                registry.gauge(
                                                        DEPTH,
                                                        Tags.of(
                                                                "realm",
                                                                k.get(0),
                                                                "destination",
                                                                k.get(1)),
                                                        new AtomicLong()))
                                .set(value));
    }
}
