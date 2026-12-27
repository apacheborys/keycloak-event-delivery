package io.github.apacheborys.keycloak.events.dispatch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.Map;
import org.junit.jupiter.api.Test;

class DispatchMetricsTest {

    @Test
    void countsAndKeepsDepthsAlive() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        DispatchMetrics metrics = new DispatchMetrics(registry);
        metrics.count(DispatchMetrics.DELIVERED, "demo", 3);
        metrics.count(DispatchMetrics.DEAD, "demo", 0);
        assertEquals(
                3, registry.get(DispatchMetrics.DELIVERED).tag("realm", "demo").counter().count());
        assertNull(registry.find(DispatchMetrics.DEAD).counter());
        metrics.depths(Map.of("demo", 7L));
        System.gc();
        assertEquals(7, registry.get(DispatchMetrics.DEPTH).tag("realm", "demo").gauge().value());
        metrics.depths(Map.of());
        assertEquals(0, registry.get(DispatchMetrics.DEPTH).tag("realm", "demo").gauge().value());
    }

    @Test
    void usesTheGlobalRegistryByDefault() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        Metrics.addRegistry(registry);
        try {
            new DispatchMetrics().count(DispatchMetrics.RETRIED, "r", 1);
            assertEquals(1, registry.get(DispatchMetrics.RETRIED).counter().count());
        } finally {
            Metrics.removeRegistry(registry);
        }
    }
}
