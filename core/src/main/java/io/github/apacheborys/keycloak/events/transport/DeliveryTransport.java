package io.github.apacheborys.keycloak.events.transport;

import java.util.List;
import org.keycloak.provider.Provider;

/** Sends a batch of outbox messages to one realm's target. */
public interface DeliveryTransport extends Provider {

    /**
     * Sends the batch and returns one result per message, matched by {@link OutboxMessage#id()}.
     *
     * <p>A target failure (timeout, refusal, error response) is reported as {@link
     * DeliveryResult.Retry} or {@link DeliveryResult.Dead}, never thrown. Every call must be
     * bounded by connect and request timeouts. A message without a result is treated as a retry.
     */
    List<DeliveryResult> send(RealmDeliverySettings settings, List<OutboxMessage> batch);
}
