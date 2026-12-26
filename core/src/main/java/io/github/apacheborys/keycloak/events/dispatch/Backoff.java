package io.github.apacheborys.keycloak.events.dispatch;

import java.time.Duration;
import java.util.Optional;
import java.util.function.DoubleSupplier;

/** When a retried row is due again (TDD-004 §4.3): full jitter, capped at 15 minutes. */
final class Backoff {

    static final long BASE_MS = 1_000;
    static final long CAP_MS = Duration.ofMinutes(15).toMillis();

    private Backoff() {}

    /**
     * The delay before the next attempt.
     *
     * @param attempts the attempts made so far, this one included
     * @param hint the target's own hint, such as {@code Retry-After}, used as given up to the cap
     * @param random a value in [0, 1)
     */
    static long delayMs(int attempts, Optional<Duration> hint, DoubleSupplier random) {
        if (hint.isPresent()) {
            return Math.min(hint.get().toMillis(), CAP_MS);
        }
        int exponent = Math.min(Math.max(attempts, 0), 30);
        long ceiling = Math.min(BASE_MS << exponent, CAP_MS);
        return (long) (random.getAsDouble() * ceiling);
    }
}
