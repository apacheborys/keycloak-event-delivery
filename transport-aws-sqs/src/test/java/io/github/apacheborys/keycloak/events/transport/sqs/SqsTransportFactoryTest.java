package io.github.apacheborys.keycloak.events.transport.sqs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.apacheborys.keycloak.events.transport.InvalidSettingsException;
import io.github.apacheborys.keycloak.events.transport.OperatorPolicy;
import io.github.apacheborys.keycloak.events.transport.RealmDeliverySettings;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.keycloak.Config;
import org.keycloak.provider.ProviderConfigProperty;
import software.amazon.awssdk.services.sqs.SqsClient;

class SqsTransportFactoryTest {

    private final List<SqsPolicy> made = new ArrayList<>();
    private final AtomicInteger closed = new AtomicInteger();

    private SqsTransportFactory factory() {
        return new SqsTransportFactory(
                policy -> {
                    made.add(policy);
                    return new SqsClients() {
                        @Override
                        public SqsClient client(String region) {
                            return mock(SqsClient.class);
                        }

                        @Override
                        public void close() {
                            closed.incrementAndGet();
                        }
                    };
                });
    }

    @Test
    void describesItself() {
        SqsTransportFactory factory = new SqsTransportFactory();

        assertEquals("aws-sqs", factory.getId());
        assertEquals(
                List.of("aws-sqs.queueUrl", "aws-sqs.region"),
                factory.realmSettings().stream().map(ProviderConfigProperty::getName).toList());
        assertEquals(
                List.of("allowed-accounts", "allowed-regions", "endpoint-override"),
                factory.getConfigMetadata().stream().map(ProviderConfigProperty::getName).toList());
        factory.postInit(null);
        factory.close();
    }

    @Test
    void readsTheOperatorOptionsAndMakesClientsOnce() {
        Config.Scope scope = mock(Config.Scope.class);
        when(scope.get(anyString())).thenReturn(null);
        when(scope.get("endpoint-override")).thenReturn("http://elasticmq:9324");
        when(scope.get("allowed-regions")).thenReturn("eu-west-1");
        SqsTransportFactory factory = factory();
        factory.init(scope);

        assertInstanceOf(SqsTransport.class, factory.create(null));
        factory.create(null);

        assertEquals(1, made.size());
        assertEquals(
                Optional.of(URI.create("http://elasticmq:9324")), made.get(0).endpointOverride());
        assertEquals(List.of("eu-west-1"), made.get(0).allowedRegions());
        factory.close();
        factory.close();
        assertEquals(1, closed.get());
        factory.create(null);
        assertEquals(2, made.size());
    }

    @Test
    void validatesAgainstThePolicyItIsGiven() throws InvalidSettingsException {
        SqsTransportFactory factory = new SqsTransportFactory();
        RealmDeliverySettings settings =
                new RealmDeliverySettings(
                        "r",
                        "aws-sqs",
                        Map.of(
                                "aws-sqs.queueUrl",
                                        "https://sqs.eu-west-1.amazonaws.com/123456789012/q",
                                "aws-sqs.region", "eu-west-1"));

        factory.validate(settings, new OperatorPolicy(Map.of()));
        InvalidSettingsException refused =
                assertThrows(
                        InvalidSettingsException.class,
                        () ->
                                factory.validate(
                                        settings,
                                        new OperatorPolicy(Map.of("allowed-accounts", "1"))));
        assertTrue(refused.getMessage().contains("account"));
        InvalidSettingsException broken =
                assertThrows(
                        InvalidSettingsException.class,
                        () ->
                                factory.validate(
                                        settings,
                                        new OperatorPolicy(
                                                Map.of("endpoint-override", "ftp://x"))));
        assertSame("aws-sqs.queueUrl", broken.field());
    }
}
