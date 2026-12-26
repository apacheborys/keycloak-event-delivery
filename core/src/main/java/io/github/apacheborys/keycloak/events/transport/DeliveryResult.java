package io.github.apacheborys.keycloak.events.transport;

import java.time.Duration;
import java.util.Objects;
import java.util.Optional;

/** What happened to one message of a batch. */
public sealed interface DeliveryResult
        permits DeliveryResult.Delivered, DeliveryResult.Retry, DeliveryResult.Dead {

    /** The {@link OutboxMessage#id()} this result is for. */
    String messageId();

    /** The target accepted the message; the dispatcher deletes the row. */
    record Delivered(String messageId) implements DeliveryResult {
        public Delivered {
            Require.text(messageId, "messageId");
        }
    }

    /**
     * The target failed for now (timeout, throttling, server error); the dispatcher tries again
     * later.
     *
     * @param retryAfter the target's own hint, such as {@code Retry-After}; empty to use the
     *     dispatcher's backoff
     */
    record Retry(String messageId, String reason, Optional<Duration> retryAfter)
            implements DeliveryResult {
        public Retry {
            Require.text(messageId, "messageId");
            Require.text(reason, "reason");
            Objects.requireNonNull(retryAfter, "retryAfter");
            if (retryAfter.isPresent() && retryAfter.get().isNegative()) {
                throw new IllegalArgumentException("retryAfter must not be negative");
            }
        }

        public Retry(String messageId, String reason) {
            this(messageId, reason, Optional.empty());
        }
    }

    /**
     * The target refused the message for good (for example access denied); the dispatcher marks it
     * dead.
     */
    record Dead(String messageId, String reason) implements DeliveryResult {
        public Dead {
            Require.text(messageId, "messageId");
            Require.text(reason, "reason");
        }
    }
}
