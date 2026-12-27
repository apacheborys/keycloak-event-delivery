package io.github.apacheborys.keycloak.events.transport.http;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.apacheborys.keycloak.events.transport.DeliveryResult;
import io.github.apacheborys.keycloak.events.transport.OutboxMessage;
import io.github.apacheborys.keycloak.events.transport.RealmDeliverySettings;
import io.github.apacheborys.keycloak.events.transport.http.TestServers.Answer;
import io.github.apacheborys.keycloak.events.transport.http.TestServers.Received;
import io.github.apacheborys.keycloak.events.transport.http.TestServers.Recorder;
import java.io.IOException;
import java.net.ConnectException;
import java.net.InetAddress;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import javax.net.SocketFactory;
import javax.net.ssl.SSLHandshakeException;
import org.junit.jupiter.api.Test;

class HttpTransportTest {

    private static final String SECRET = "0123456789abcdef-secret";
    private static final HttpPolicy LOOSE = new HttpPolicy(List.of(), true, false);
    private static final HttpPolicy STRICT = new HttpPolicy(List.of(), false, true);
    private static final Instant NOW = Instant.parse("2026-12-27T10:00:00Z");
    private static final Instant DEADLINE = NOW.plusSeconds(10);
    private static final Endpoint.Resolver LOCAL = host -> new InetAddress[] {TestServers.LOOPBACK};
    private static final Endpoint.Resolver PUBLIC =
            host -> new InetAddress[] {InetAddress.getByName("93.184.216.34")};
    private static final Function<String, Optional<String>> PLAIN = Optional::of;

    private final WebhookClient client = mock(WebhookClient.class);

    private static OutboxMessage message(String id) {
        return new OutboxMessage(id, "r1", "u1", "user.updated", "{\"id\":\"" + id + "\"}", 0);
    }

    private static RealmDeliverySettings settings(String url) {
        return new RealmDeliverySettings(
                "r1", "http", Map.of("http.url", url, "http.secret", SECRET));
    }

    private HttpTransport mocked(HttpPolicy policy, Endpoint.Resolver resolver) {
        return new HttpTransport(policy, resolver, client, PLAIN, () -> NOW);
    }

    private void answer(Object... outcomes) throws IOException {
        var stub = when(client.post(any(), any(), any(), any(), any()));
        for (Object o : outcomes) {
            stub =
                    o instanceof IOException e
                            ? stub.thenThrow(e)
                            : stub.thenReturn(
                                    new WebhookClient.Response((Integer) o, Optional.empty()));
        }
    }

    @Test
    void signsAndPostsEachEventToALocalReceiver() throws Exception {
        AtomicReference<Instant> clock = new AtomicReference<>(Instant.now());
        try (Recorder server =
                new Recorder(false, r -> Answer.of(r.body().contains("e2") ? 410 : 202))) {
            HttpTransport transport =
                    new HttpTransport(
                            LOOSE,
                            LOCAL,
                            new WebhookClient(SocketFactory.getDefault(), null, clock::get),
                            PLAIN,
                            clock::get);
            List<DeliveryResult> results =
                    transport.send(
                            settings("http://receiver.test:" + server.port() + "/events"),
                            List.of(message("e1"), message("e2"), message("e3")),
                            Instant.now().plusSeconds(10));
            assertEquals(
                    List.of(
                            new DeliveryResult.Delivered("e1"),
                            new DeliveryResult.Dead("e2", "HTTP 410"),
                            new DeliveryResult.Delivered("e3")),
                    results);
            Received first = server.received.get(0);
            assertEquals("e1", first.header("X-Keycloak-Event-Id"));
            assertEquals("receiver.test:" + server.port(), first.header("Host"));
            long t = clock.get().getEpochSecond();
            String signature = first.header("X-Keycloak-Signature");
            String ts = signature.substring(2, signature.indexOf(','));
            assertEquals(
                    Signature.header(
                            SECRET,
                            Long.parseLong(ts),
                            first.body().getBytes(StandardCharsets.UTF_8)),
                    signature);
            assertEquals(true, Math.abs(Long.parseLong(ts) - t) < 60);
        }
    }

    @Test
    void mapsStatusesToResults() throws Exception {
        when(client.post(any(), any(), any(), any(), any()))
                .thenReturn(new WebhookClient.Response(200, Optional.empty()))
                .thenReturn(new WebhookClient.Response(301, Optional.empty()))
                .thenReturn(new WebhookClient.Response(400, Optional.empty()))
                .thenReturn(new WebhookClient.Response(429, Optional.of(Duration.ofSeconds(30))));
        List<DeliveryResult> results =
                mocked(STRICT, PUBLIC)
                        .send(
                                settings("https://hooks.example/"),
                                List.of(
                                        message("a"),
                                        message("b"),
                                        message("c"),
                                        message("d"),
                                        message("e")),
                                DEADLINE);
        assertEquals(new DeliveryResult.Delivered("a"), results.get(0));
        assertEquals(new DeliveryResult.Dead("b", "HTTP 301"), results.get(1));
        assertEquals(new DeliveryResult.Dead("c", "HTTP 400"), results.get(2));
        assertEquals(
                new DeliveryResult.Retry("d", "HTTP 429", Optional.of(Duration.ofSeconds(30))),
                results.get(3));
        assertEquals(
                new DeliveryResult.Retry(
                        "e",
                        "not sent: an earlier event to this target failed (HTTP 429)",
                        Optional.of(Duration.ofSeconds(30))),
                results.get(4));
        verify(client, times(4)).post(any(), any(), any(), any(), any());
    }

    @Test
    void retriesOnTheRetryableStatuses() throws Exception {
        for (int status : new int[] {408, 500, 502, 503, 504}) {
            WebhookClient c = mock(WebhookClient.class);
            when(c.post(any(), any(), any(), any(), any()))
                    .thenReturn(new WebhookClient.Response(status, Optional.empty()));
            DeliveryResult r =
                    new HttpTransport(STRICT, PUBLIC, c, PLAIN, () -> NOW)
                            .send(
                                    settings("https://hooks.example/"),
                                    List.of(message("a")),
                                    DEADLINE)
                            .get(0);
            assertEquals(new DeliveryResult.Retry("a", "HTTP " + status), r);
        }
    }

    @Test
    void namesTheKindOfFailureNeverItsText() throws Exception {
        Object[][] cases = {
            {new SocketTimeoutException("Read timed out at 10.0.0.1"), "timeout"},
            {new ConnectException("Connection refused: secret-host"), "connection refused"},
            {new SSLHandshakeException("PKIX path ..."), "TLS failed: SSLHandshakeException"},
            {new IOException("broken pipe"), "I/O error: IOException"},
        };
        for (Object[] c : cases) {
            WebhookClient wc = mock(WebhookClient.class);
            when(wc.post(any(), any(), any(), any(), any())).thenThrow((IOException) c[0]);
            DeliveryResult r =
                    new HttpTransport(STRICT, PUBLIC, wc, PLAIN, () -> NOW)
                            .send(
                                    settings("https://hooks.example/"),
                                    List.of(message("a")),
                                    DEADLINE)
                            .get(0);
            assertEquals(new DeliveryResult.Retry("a", (String) c[1]), r);
        }
    }

    @Test
    void sendsNothingAfterTheDeadline() throws Exception {
        answer(200);
        List<DeliveryResult> results =
                mocked(STRICT, PUBLIC)
                        .send(
                                settings("https://hooks.example/"),
                                List.of(message("a"), message("b")),
                                NOW);
        assertEquals(
                List.of(
                        new DeliveryResult.Retry("a", "not sent: the time budget ran out"),
                        new DeliveryResult.Retry("b", "not sent: the time budget ran out")),
                results);
        verify(client, never()).post(any(), any(), any(), any(), any());
    }

    @Test
    void stopsMidBatchWhenTheDeadlinePasses() throws Exception {
        AtomicReference<Instant> clock = new AtomicReference<>(NOW);
        when(client.post(any(), any(), any(), any(), any()))
                .thenAnswer(
                        i -> {
                            clock.set(DEADLINE);
                            return new WebhookClient.Response(204, Optional.empty());
                        });
        List<DeliveryResult> results =
                new HttpTransport(STRICT, PUBLIC, client, PLAIN, clock::get)
                        .send(
                                settings("https://hooks.example/"),
                                List.of(message("a"), message("b")),
                                DEADLINE);
        assertEquals(new DeliveryResult.Delivered("a"), results.get(0));
        assertEquals(
                new DeliveryResult.Retry("b", "not sent: the time budget ran out"), results.get(1));
    }

    @Test
    void retriesWhenTheSettingsOrTheSecretAreUnusable() throws Exception {
        List<OutboxMessage> batch = List.of(message("a"));
        assertEquals(
                new DeliveryResult.Retry(
                        "a", "invalid settings: http.url: must use https; the server requires it"),
                mocked(STRICT, PUBLIC)
                        .send(settings("http://hooks.example/"), batch, DEADLINE)
                        .get(0));
        HttpTransport noVault =
                new HttpTransport(STRICT, PUBLIC, client, s -> Optional.empty(), () -> NOW);
        assertEquals(
                new DeliveryResult.Retry("a", "the secret is not set or not found in the vault"),
                noVault.send(settings("https://hooks.example/"), batch, DEADLINE).get(0));
        verify(client, never()).post(any(), any(), any(), any(), any());
    }

    @Test
    void refusesAnAddressThatChangedAfterTheCheck() throws Exception {
        int[] calls = {0};
        Endpoint.Resolver rebinding =
                host ->
                        new InetAddress[] {
                            InetAddress.getByName(
                                    calls[0]++ < 0 ? "93.184.216.34" : "169.254.169.254")
                        };
        DeliveryResult r =
                mocked(STRICT, rebinding)
                        .send(settings("https://hooks.example/"), List.of(message("a")), DEADLINE)
                        .get(0);
        assertEquals(
                new DeliveryResult.Retry("a", "host resolves to an address the server refuses"), r);
        verify(client, never()).post(any(), any(), any(), any(), any());
    }

    @Test
    void retriesWhenTheHostStopsResolving() throws Exception {
        int[] calls = {0};
        Endpoint.Resolver flaky =
                host -> {
                    if (calls[0]++ >= 0) {
                        throw new UnknownHostException(host);
                    }
                    return new InetAddress[] {InetAddress.getByName("93.184.216.34")};
                };
        DeliveryResult r =
                mocked(STRICT, flaky)
                        .send(settings("https://hooks.example/"), List.of(message("a")), DEADLINE)
                        .get(0);
        assertInstanceOf(DeliveryResult.Retry.class, r);
        assertEquals("host does not resolve", ((DeliveryResult.Retry) r).reason());
    }

    @Test
    void closesWithoutError() {
        mocked(STRICT, PUBLIC).close();
    }
}
