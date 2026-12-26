package io.github.apacheborys.keycloak.events.recording;

import static org.junit.jupiter.api.Assertions.assertEquals;

import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

class RecordingMetricsTest {

    @Test
    void countsPerRealmInTheGlobalRegistry() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        Metrics.addRegistry(registry);
        try {
            RecordingMetrics metrics = new RecordingMetrics();
            metrics.recorded("demo");
            metrics.recorded("demo");
            metrics.recordFailed("other");
            assertEquals(
                    2,
                    registry.get(RecordingMetrics.RECORDED).tag("realm", "demo").counter().count());
            assertEquals(
                    1,
                    registry.get(RecordingMetrics.RECORD_FAILURES)
                            .tag("realm", "other")
                            .counter()
                            .count());
        } finally {
            Metrics.removeRegistry(registry);
        }
    }
}
