package io.github.apacheborys.keycloak.events.recording;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;

/**
 * Counters for recording, tagged by realm name (TDD-004 §4.3). Keycloak exposes Micrometer's global
 * registry on its management port when {@code metrics-enabled} is on; otherwise they cost nothing.
 */
class RecordingMetrics {

    static final String RECORDED = "event.delivery.recorded";
    static final String RECORD_FAILURES = "event.delivery.record.failures";

    private final MeterRegistry registry;

    RecordingMetrics() {
        this(Metrics.globalRegistry);
    }

    RecordingMetrics(MeterRegistry registry) {
        this.registry = registry;
    }

    void recorded(String realm) {
        registry.counter(RECORDED, "realm", realm).increment();
    }

    void recordFailed(String realm) {
        registry.counter(RECORD_FAILURES, "realm", realm).increment();
    }
}
