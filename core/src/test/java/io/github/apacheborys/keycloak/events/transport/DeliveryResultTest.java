package io.github.apacheborys.keycloak.events.transport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Duration;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class DeliveryResultTest {

    @Test
    void resultsCarryTheMessageId() {
        assertEquals("e1", new DeliveryResult.Delivered("e1").messageId());
        assertEquals("e2", new DeliveryResult.Retry("e2", "timeout").messageId());
        assertEquals("e3", new DeliveryResult.Dead("e3", "403").messageId());
    }

    @Test
    void retryWithoutHintUsesTheBackoff() {
        assertEquals(Optional.empty(), new DeliveryResult.Retry("e1", "timeout").retryAfter());
    }

    @Test
    void retryKeepsTheTargetsHint() {
        var retry = new DeliveryResult.Retry("e1", "429", Optional.of(Duration.ofSeconds(30)));
        assertEquals(Optional.of(Duration.ofSeconds(30)), retry.retryAfter());
        assertEquals(
                Duration.ZERO,
                new DeliveryResult.Retry("e1", "503", Optional.of(Duration.ZERO))
                        .retryAfter()
                        .orElseThrow());
    }

    @Test
    void rejectsANegativeHint() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new DeliveryResult.Retry("e1", "429", Optional.of(Duration.ofSeconds(-1))));
    }

    @Test
    void rejectsAMissingHintContainer() {
        assertThrows(NullPointerException.class, () -> new DeliveryResult.Retry("e1", "429", null));
    }

    @Test
    void rejectsBlankIdsAndReasons() {
        assertThrows(IllegalArgumentException.class, () -> new DeliveryResult.Delivered(" "));
        assertThrows(IllegalArgumentException.class, () -> new DeliveryResult.Delivered(null));
        assertThrows(IllegalArgumentException.class, () -> new DeliveryResult.Retry("e1", ""));
        assertThrows(IllegalArgumentException.class, () -> new DeliveryResult.Retry(null, "x"));
        assertThrows(IllegalArgumentException.class, () -> new DeliveryResult.Dead("e1", null));
        assertThrows(IllegalArgumentException.class, () -> new DeliveryResult.Dead("", "x"));
    }
}
