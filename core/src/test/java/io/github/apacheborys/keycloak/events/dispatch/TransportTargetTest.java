package io.github.apacheborys.keycloak.events.dispatch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.apacheborys.keycloak.events.transport.DeliveryResult;
import io.github.apacheborys.keycloak.events.transport.DeliveryTransport;
import io.github.apacheborys.keycloak.events.transport.DeliveryTransportFactory;
import io.github.apacheborys.keycloak.events.transport.InvalidSettingsException;
import io.github.apacheborys.keycloak.events.transport.OperatorPolicy;
import io.github.apacheborys.keycloak.events.transport.OutboxMessage;
import io.github.apacheborys.keycloak.events.transport.RealmDeliverySettings;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.keycloak.models.KeycloakSession;

class TransportTargetTest {

    private static final Instant DEADLINE = Instant.ofEpochMilli(5_000);

    private final DeliveryTransportFactory factory = mock(DeliveryTransportFactory.class);
    private final DeliveryTransport transport = mock(DeliveryTransport.class);
    private final KeycloakSession session = mock(KeycloakSession.class);
    private final RealmDeliverySettings settings =
            new RealmDeliverySettings("r", "probe", Map.of());
    private final OperatorPolicy policy = new OperatorPolicy(Map.of());
    private final List<OutboxMessage> messages =
            List.of(new OutboxMessage("m1", "r", null, "user.created", "{}", 0));
    private final TransportTarget target =
            new TransportTarget("demo", "symfony", factory, settings, policy, () -> session);

    @Test
    void sendsThroughAFreshTransportAndClosesIt() {
        when(factory.create(session)).thenReturn(transport);
        List<DeliveryResult> delivered = List.of(new DeliveryResult.Delivered("m1"));
        when(transport.send(settings, messages, DEADLINE)).thenReturn(delivered);
        assertEquals(delivered, target.send(messages, DEADLINE));
        verify(transport).close();
        verify(session).close();
        assertEquals("demo", target.realmName());
        assertEquals("symfony", target.destinationName());
    }

    @Test
    void retriesWhenTheSettingsNoLongerPass() throws Exception {
        doThrow(new InvalidSettingsException("probe.x", "outside policy"))
                .when(factory)
                .validate(settings, policy);
        DeliveryResult r = target.send(messages, DEADLINE).get(0);
        assertEquals(
                "invalid settings: probe.x: outside policy", ((DeliveryResult.Retry) r).reason());
        verify(factory, never()).create(any());
    }

    @Test
    void retriesWhenTheTransportThrows() {
        when(factory.create(session)).thenReturn(transport);
        when(transport.send(settings, messages, DEADLINE))
                .thenThrow(new IllegalStateException("bug"));
        DeliveryResult r = target.send(messages, DEADLINE).get(0);
        assertInstanceOf(DeliveryResult.Retry.class, r);
        assertEquals("transport error: IllegalStateException", ((DeliveryResult.Retry) r).reason());
        verify(transport).close();
    }
}
