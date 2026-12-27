package io.github.apacheborys.keycloak.events.transport;

import java.time.Instant;
import java.util.List;
import org.keycloak.provider.Provider;

/** Sends a batch of outbox messages to one realm's target. */
public interface DeliveryTransport extends Provider {

    /**
     * Sends the batch and returns one result per message, matched by {@link OutboxMessage#id()}.
     *
     * <p>A target failure (timeout, refusal, error response) is reported as {@link
     * DeliveryResult.Retry} or {@link DeliveryResult.Dead}, never thrown. Every call must be
     * bounded by connect and request timeouts, and must return by the deadline: a message not sent
     * by then gets a retry. A message without a result is treated as a retry.
     *
     * @param deadline when the dispatcher needs the results, so the rows are settled inside their
     *     lease
     */
    List<DeliveryResult> send(
            RealmDeliverySettings settings, List<OutboxMessage> batch, Instant deadline);
}
