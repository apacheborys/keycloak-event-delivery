package io.github.apacheborys.keycloak.events.settings;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.apacheborys.keycloak.events.transport.DeliveryTransport;
import io.github.apacheborys.keycloak.events.transport.DeliveryTransportFactory;
import io.github.apacheborys.keycloak.events.transport.OperatorPolicy;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.keycloak.Config;
import org.keycloak.models.KeycloakSessionFactory;
import org.keycloak.provider.ProviderConfigProperty;
import org.keycloak.provider.ProviderFactory;

class TransportsTest {

    static DeliveryTransportFactory factory(String id) {
        DeliveryTransportFactory f = mock(DeliveryTransportFactory.class);
        when(f.getId()).thenReturn(id);
        return f;
    }

    @Test
    void sortsTransportsAndKeepsTheirPolicies() {
        var http = factory("http");
        var sqs = factory("aws-sqs");
        Transports t =
                new Transports(
                        List.of(http, sqs), f -> new OperatorPolicy(Map.of("owner", f.getId())));
        assertEquals(List.of("aws-sqs", "http"), t.ids());
        assertEquals(List.of(sqs, http), t.factories());
        assertEquals(http, t.factory("http").orElseThrow());
        assertTrue(t.factory("gcp-pubsub").isEmpty());
        assertEquals("http", t.policy("http").option("owner").orElseThrow());
        assertTrue(t.policy("gcp-pubsub").options().isEmpty());
    }

    @Test
    void readsTheOptionsATransportDeclares() {
        var http = factory("http");
        when(http.getConfigMetadata())
                .thenReturn(
                        List.of(
                                new ProviderConfigProperty(
                                        "allowed-hosts", null, null, "String", null),
                                new ProviderConfigProperty("unset", null, null, "String", null)));
        Config.Scope scope = mock(Config.Scope.class);
        when(scope.get("allowed-hosts")).thenReturn("*.example.com");
        when(scope.get("undeclared")).thenReturn("ignored");
        assertEquals(
                Map.of("allowed-hosts", "*.example.com"),
                Transports.policyOf(http, scope).options());
        when(http.getConfigMetadata()).thenReturn(null);
        assertTrue(Transports.policyOf(http, scope).options().isEmpty());
    }

    @Test
    void loadsTheRegisteredFactories() {
        KeycloakSessionFactory sessionFactory = mock(KeycloakSessionFactory.class);
        ProviderFactory<?> http = factory("http");
        when(sessionFactory.getProviderFactoriesStream(DeliveryTransport.class))
                .thenAnswer(i -> Stream.of(http));
        Config.Scope scope = mock(Config.Scope.class);
        Config.ConfigProvider provider = mock(Config.ConfigProvider.class);
        when(provider.scope("event-delivery-transport", "http")).thenReturn(scope);
        Config.init(provider);
        assertEquals(List.of("http"), Transports.load(sessionFactory).ids());
    }
}
