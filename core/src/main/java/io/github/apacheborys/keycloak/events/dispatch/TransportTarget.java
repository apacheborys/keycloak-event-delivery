package io.github.apacheborys.keycloak.events.dispatch;

import io.github.apacheborys.keycloak.events.transport.DeliveryResult;
import io.github.apacheborys.keycloak.events.transport.DeliveryTransport;
import io.github.apacheborys.keycloak.events.transport.DeliveryTransportFactory;
import io.github.apacheborys.keycloak.events.transport.InvalidSettingsException;
import io.github.apacheborys.keycloak.events.transport.OperatorPolicy;
import io.github.apacheborys.keycloak.events.transport.OutboxMessage;
import io.github.apacheborys.keycloak.events.transport.RealmDeliverySettings;
import java.time.Instant;
import java.util.List;
import java.util.function.Supplier;
import org.jboss.logging.Logger;
import org.keycloak.models.KeycloakSession;

/**
 * One destination's transport for one batch. The settings are checked again against the operator
 * policy before the send (TDD-004 §4.4); a failure of the transport itself becomes a retry.
 */
record TransportTarget(
        String realmName,
        String destinationName,
        DeliveryTransportFactory factory,
        RealmDeliverySettings settings,
        OperatorPolicy policy,
        Supplier<KeycloakSession> sessions)
        implements Dispatcher.Target {

    private static final Logger LOG = Logger.getLogger(TransportTarget.class);

    @Override
    public List<DeliveryResult> send(List<OutboxMessage> messages, Instant deadline) {
        try {
            factory.validate(settings, policy);
        } catch (InvalidSettingsException e) {
            return retryAll(messages, "invalid settings: " + e.getMessage());
        }
        try (KeycloakSession session = sessions.get()) {
            DeliveryTransport transport = factory.create(session);
            try {
                return transport.send(settings, messages, deadline);
            } finally {
                transport.close();
            }
        } catch (RuntimeException e) {
            LOG.warnf(
                    e,
                    "Transport %s to %s of realm %s failed; %d events will be retried",
                    factory.getId(),
                    destinationName,
                    realmName,
                    messages.size());
            return retryAll(messages, "transport error: " + e.getClass().getSimpleName());
        }
    }

    private static List<DeliveryResult> retryAll(List<OutboxMessage> messages, String reason) {
        return messages.stream()
                .<DeliveryResult>map(m -> new DeliveryResult.Retry(m.id(), reason))
                .toList();
    }
}
