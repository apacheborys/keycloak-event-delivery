package io.github.apacheborys.keycloak.events.transport.pubsub;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.apacheborys.keycloak.events.transport.InvalidSettingsException;
import io.github.apacheborys.keycloak.events.transport.OperatorPolicy;
import io.github.apacheborys.keycloak.events.transport.RealmDeliverySettings;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.keycloak.Config;
import org.keycloak.provider.ProviderConfigProperty;

class PubSubTransportFactoryTest {

    private final AtomicInteger made = new AtomicInteger();
    private final AtomicInteger closed = new AtomicInteger();

    private PubSubTransportFactory factory() {
        return new PubSubTransportFactory(
                () -> {
                    made.incrementAndGet();
                    return new PubSubTokens() {
                        @Override
                        public String token(Duration timeout) {
                            return "t";
                        }

                        @Override
                        public void close() {
                            closed.incrementAndGet();
                        }
                    };
                },
                mock(HttpClient.class));
    }

    @Test
    void describesItself() {
        PubSubTransportFactory factory = new PubSubTransportFactory();

        assertEquals("gcp-pubsub", factory.getId());
        assertEquals(
                List.of("gcp-pubsub.topic", "gcp-pubsub.ordering"),
                factory.realmSettings().stream().map(ProviderConfigProperty::getName).toList());
        assertEquals(ProviderConfigProperty.BOOLEAN_TYPE, factory.realmSettings().get(1).getType());
        assertEquals(
                List.of("allowed-projects", "endpoint-override"),
                factory.getConfigMetadata().stream().map(ProviderConfigProperty::getName).toList());
        factory.postInit(null);
        factory.close();
    }

    @Test
    void readsTheOperatorOptionsAndMakesTokensOnce() {
        Config.Scope scope = mock(Config.Scope.class);
        when(scope.get(anyString())).thenReturn(null);
        when(scope.get("endpoint-override")).thenReturn("http://pubsub:8085");
        PubSubTransportFactory factory = factory();
        factory.init(scope);

        assertInstanceOf(PubSubTransport.class, factory.create(null));
        factory.create(null);

        assertEquals(1, made.get());
        factory.close();
        factory.close();
        assertEquals(1, closed.get());
        factory.create(null);
        assertEquals(2, made.get());
    }

    @Test
    void validatesAgainstThePolicyItIsGiven() throws InvalidSettingsException {
        PubSubTransportFactory factory = new PubSubTransportFactory();
        RealmDeliverySettings settings =
                new RealmDeliverySettings(
                        "r",
                        "gcp-pubsub",
                        Map.of("gcp-pubsub.topic", "projects/my-project/topics/kce"));

        factory.validate(settings, new OperatorPolicy(Map.of()));
        assertTrue(
                assertThrows(
                                InvalidSettingsException.class,
                                () ->
                                        factory.validate(
                                                settings,
                                                new OperatorPolicy(
                                                        Map.of(
                                                                "allowed-projects",
                                                                "other-project"))))
                        .getMessage()
                        .contains("does not allow"));
        assertEquals(
                "gcp-pubsub.topic",
                assertThrows(
                                InvalidSettingsException.class,
                                () ->
                                        factory.validate(
                                                settings,
                                                new OperatorPolicy(
                                                        Map.of("endpoint-override", "ftp://x"))))
                        .field());
    }

    @Test
    void googleTokensFailWithoutCredentials() throws Exception {
        // No credentials in the build container: the lookup fails with an IOException, in time.
        try (PubSubTokens tokens = PubSubTokens.system()) {
            Exception e = assertThrows(Exception.class, () -> tokens.token(Duration.ofSeconds(20)));
            assertTrue(
                    e instanceof java.io.IOException || e instanceof TimeoutException,
                    e.toString());
        }
    }
}
