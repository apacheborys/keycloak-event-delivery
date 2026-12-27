package io.github.apacheborys.keycloak.events.transport.http;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.apacheborys.keycloak.events.transport.DeliveryResult;
import io.github.apacheborys.keycloak.events.transport.InvalidSettingsException;
import io.github.apacheborys.keycloak.events.transport.OperatorPolicy;
import io.github.apacheborys.keycloak.events.transport.OutboxMessage;
import io.github.apacheborys.keycloak.events.transport.RealmDeliverySettings;
import io.github.apacheborys.keycloak.events.transport.http.TestServers.Answer;
import io.github.apacheborys.keycloak.events.transport.http.TestServers.Recorder;
import java.net.InetAddress;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import javax.net.SocketFactory;
import org.junit.jupiter.api.Test;
import org.keycloak.Config;
import org.keycloak.models.KeycloakSession;
import org.keycloak.provider.ProviderConfigProperty;
import org.keycloak.vault.VaultStringSecret;
import org.keycloak.vault.VaultTranscriber;

class HttpTransportFactoryTest {

    private static final Endpoint.Resolver PUBLIC =
            host -> new InetAddress[] {InetAddress.getByName("93.184.216.34")};
    private static final OperatorPolicy DEFAULT = new OperatorPolicy(Map.of());

    private final HttpTransportFactory factory =
            new HttpTransportFactory(PUBLIC, WebhookClient.system());

    private static RealmDeliverySettings settings(Map<String, String> values) {
        return new RealmDeliverySettings("r1", "http", values);
    }

    private String refusal(Map<String, String> values, OperatorPolicy policy) {
        return assertThrows(
                        InvalidSettingsException.class,
                        () -> factory.validate(settings(values), policy))
                .getMessage();
    }

    @Test
    void describesItself() {
        assertEquals("http", factory.getId());
        assertEquals(
                List.of("http.url", "http.secret"),
                factory.realmSettings().stream().map(ProviderConfigProperty::getName).toList());
        ProviderConfigProperty secret = factory.realmSettings().get(1);
        assertTrue(secret.isSecret());
        assertEquals(ProviderConfigProperty.PASSWORD, secret.getType());
        assertEquals(
                List.of("allowed-hosts", "allow-private-addresses", "require-https"),
                factory.getConfigMetadata().stream().map(ProviderConfigProperty::getName).toList());
        new HttpTransportFactory().close();
        factory.postInit(null);
    }

    @Test
    void validatesUrlAndSecret() throws Exception {
        factory.validate(
                settings(
                        Map.of(
                                "http.url",
                                "https://hooks.example/",
                                "http.secret",
                                "0123456789abcdef")),
                DEFAULT);
        factory.validate(
                settings(
                        Map.of(
                                "http.url",
                                "https://hooks.example/",
                                "http.secret",
                                "${vault.hook}")),
                DEFAULT);
        assertEquals(
                "http.url: is required",
                refusal(Map.of("http.secret", "0123456789abcdef"), DEFAULT));
        assertTrue(
                refusal(
                                Map.of(
                                        "http.url",
                                        "https://hooks.example/",
                                        "http.secret",
                                        "short"),
                                DEFAULT)
                        .startsWith("http.secret: must have at least 16 characters"));
        assertTrue(
                refusal(Map.of("http.url", "https://hooks.example/"), DEFAULT)
                        .startsWith("http.secret:"));
        assertTrue(
                refusal(
                                Map.of(
                                        "http.url",
                                        "https://hooks.example/",
                                        "http.secret",
                                        "0123456789abcdef"),
                                new OperatorPolicy(Map.of("allowed-hosts", "other.example")))
                        .contains("allowed hosts"));
    }

    @Test
    void readsItsPolicyAtInitAndResolvesTheSecretThroughTheVault() throws Exception {
        try (Recorder server = new Recorder(false, r -> Answer.of(204))) {
            HttpTransportFactory local =
                    new HttpTransportFactory(
                            host -> new InetAddress[] {TestServers.LOOPBACK},
                            new WebhookClient(SocketFactory.getDefault(), null, Instant::now));
            Map<String, String> options = new HashMap<>();
            options.put("allow-private-addresses", "true");
            options.put("require-https", "false");
            Config.Scope scope = mock(Config.Scope.class);
            when(scope.get(anyString())).thenAnswer(i -> options.get((String) i.getArgument(0)));
            local.init(scope);

            KeycloakSession session = mock(KeycloakSession.class);
            VaultTranscriber vault = mock(VaultTranscriber.class);
            VaultStringSecret resolved = mock(VaultStringSecret.class);
            when(session.vault()).thenReturn(vault);
            when(vault.getStringSecret("${vault.hook}")).thenReturn(resolved);
            when(resolved.get()).thenReturn(Optional.of("resolved-secret-0123456789"));

            List<DeliveryResult> results =
                    local.create(session)
                            .send(
                                    settings(
                                            Map.of(
                                                    "http.url",
                                                    "http://receiver.test:" + server.port() + "/",
                                                    "http.secret",
                                                    "${vault.hook}")),
                                    List.of(
                                            new OutboxMessage(
                                                    "e1", "r1", null, "user.created", "{}", 0)),
                                    Instant.now().plusSeconds(10));
            assertInstanceOf(DeliveryResult.Delivered.class, results.get(0));
            String signature = server.received.get(0).header("X-Keycloak-Signature");
            long t = Long.parseLong(signature.substring(2, signature.indexOf(',')));
            assertEquals(
                    Signature.header("resolved-secret-0123456789", t, "{}".getBytes()), signature);
            verify(resolved).close();
        }
    }
}
