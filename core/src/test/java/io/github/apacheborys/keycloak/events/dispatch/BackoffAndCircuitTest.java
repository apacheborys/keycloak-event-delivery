package io.github.apacheborys.keycloak.events.dispatch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class BackoffAndCircuitTest {

    @Test
    void jittersUpToTheExponentialCeiling() {
        assertEquals(0, Backoff.delayMs(3, Optional.empty(), () -> 0.0));
        assertEquals(7_992, Backoff.delayMs(3, Optional.empty(), () -> 0.999));
        assertEquals(1_000, Backoff.delayMs(0, Optional.empty(), () -> 1.0));
        assertEquals(1_000, Backoff.delayMs(-1, Optional.empty(), () -> 1.0));
    }

    @Test
    void capsAtFifteenMinutes() {
        assertEquals(Backoff.CAP_MS, Backoff.delayMs(20, Optional.empty(), () -> 1.0));
        assertEquals(Backoff.CAP_MS, Backoff.delayMs(500, Optional.empty(), () -> 1.0));
        assertEquals(
                Backoff.CAP_MS, Backoff.delayMs(1, Optional.of(Duration.ofHours(2)), () -> 0.5));
    }

    @Test
    void followsTheTargetsHint() {
        assertEquals(30_000, Backoff.delayMs(1, Optional.of(Duration.ofSeconds(30)), () -> 0.5));
    }

    @Test
    void opensAfterARunOfRetriesAndProbesLater() {
        CircuitBreaker c = new CircuitBreaker();
        assertTrue(c.allows("r", 0));
        for (int i = 1; i < CircuitBreaker.THRESHOLD; i++) {
            assertFalse(c.retried("r", 0));
        }
        assertTrue(c.retried("r", 0), "the fifth retry opens");
        assertFalse(c.retried("r", 0), "already open");
        assertFalse(c.allows("r", CircuitBreaker.OPEN_MS - 1));
        assertTrue(c.allows("r", CircuitBreaker.OPEN_MS), "the probe");
        assertTrue(c.retried("r", CircuitBreaker.OPEN_MS), "one failed probe opens it again");
        assertFalse(c.allows("r", CircuitBreaker.OPEN_MS + 1));
        c.answered("r");
        assertTrue(c.allows("r", CircuitBreaker.OPEN_MS + 1));
        assertTrue(c.allows("other", 0));
    }
}
