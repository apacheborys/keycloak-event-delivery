package io.github.apacheborys.keycloak.events.transport.pubsub;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.apacheborys.keycloak.events.transport.DeliveryResult;
import io.github.apacheborys.keycloak.events.transport.OperatorPolicy;
import io.github.apacheborys.keycloak.events.transport.OutboxMessage;
import io.github.apacheborys.keycloak.events.transport.RealmDeliverySettings;
import java.io.IOException;
import java.net.ConnectException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeoutException;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.keycloak.util.JsonSerialization;
import org.mockito.ArgumentCaptor;

class PubSubTransportTest {

    private static final String TOPIC = "projects/my-project/topics/keycloak-events";
    private static final Instant NOW = Instant.parse("2026-12-27T10:00:00Z");
    private static final Instant DEADLINE = NOW.plusSeconds(8);

    private HttpClient http;
    private FakeTokens tokens;
    private Instant now;

    /** Tokens that answer as a test tells them. */
    static class FakeTokens implements PubSubTokens {
        Exception failure;
        int calls;
        Duration lastTimeout;

        @Override
        public String token(Duration timeout)
                throws IOException, TimeoutException, InterruptedException {
            calls++;
            lastTimeout = timeout;
            if (failure instanceof IOException io) {
                throw io;
            }
            if (failure instanceof TimeoutException t) {
                throw t;
            }
            if (failure instanceof InterruptedException i) {
                throw i;
            }
            return "token-1";
        }

        @Override
        public void close() {}
    }

    @BeforeEach
    void setUp() {
        http = mock(HttpClient.class);
        tokens = new FakeTokens();
        now = NOW;
    }

    private PubSubTransport transport(Map<String, String> options) {
        return new PubSubTransport(
                PubSubPolicy.from(new OperatorPolicy(options)), http, tokens, () -> now);
    }

    private PubSubTransport google() {
        return transport(Map.of());
    }

    private static RealmDeliverySettings settings(boolean ordering) {
        return new RealmDeliverySettings(
                "realm-id",
                "gcp-pubsub",
                Map.of("gcp-pubsub.topic", TOPIC, "gcp-pubsub.ordering", String.valueOf(ordering)));
    }

    private static List<OutboxMessage> messages(int count) {
        return IntStream.range(0, count)
                .mapToObj(
                        i ->
                                new OutboxMessage(
                                        "e" + i,
                                        "realm-id",
                                        i == 1 ? null : "u" + i,
                                        "user.created",
                                        "{\"id\":\"e" + i + "\",\"realm\":\"demo\"}",
                                        0))
                .toList();
    }

    @SuppressWarnings("unchecked")
    private void answer(int... statuses) throws Exception {
        List<HttpResponse<Void>> responses = new ArrayList<>();
        for (int status : statuses) {
            HttpResponse<Void> response = mock(HttpResponse.class);
            when(response.statusCode()).thenReturn(status);
            responses.add(response);
        }
        var stub = when(http.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)));
        for (HttpResponse<Void> response : responses) {
            stub = stub.thenReturn(response);
        }
    }

    @SuppressWarnings("unchecked")
    private List<HttpRequest> sent(int times) throws Exception {
        ArgumentCaptor<HttpRequest> requests = ArgumentCaptor.forClass(HttpRequest.class);
        verify(http, times(times)).send(requests.capture(), any(HttpResponse.BodyHandler.class));
        return requests.getAllValues();
    }

    @Test
    void publishesWithAGoogleToken() throws Exception {
        answer(200);

        List<DeliveryResult> results = google().send(settings(false), messages(2), DEADLINE);

        assertEquals(
                List.of(new DeliveryResult.Delivered("e0"), new DeliveryResult.Delivered("e1")),
                results);
        HttpRequest request = sent(1).get(0);
        assertEquals(
                URI.create("https://pubsub.googleapis.com/v1/" + TOPIC + ":publish"),
                request.uri());
        assertEquals("POST", request.method());
        assertEquals("Bearer token-1", request.headers().firstValue("Authorization").orElseThrow());
        assertEquals(
                "application/json", request.headers().firstValue("Content-Type").orElseThrow());
        assertEquals(Duration.ofSeconds(5), request.timeout().orElseThrow());
        assertEquals(Duration.ofSeconds(8), tokens.lastTimeout);
    }

    @Test
    void sendsNoTokenToAnHttpEmulator() throws Exception {
        answer(200);

        transport(Map.of("endpoint-override", "http://pubsub:8085"))
                .send(settings(false), messages(1), DEADLINE);

        HttpRequest request = sent(1).get(0);
        assertEquals(URI.create("http://pubsub:8085/v1/" + TOPIC + ":publish"), request.uri());
        assertFalse(request.headers().firstValue("Authorization").isPresent());
        assertEquals(0, tokens.calls);
    }

    @Test
    void theBodyCarriesDataAttributesAndOrderingKeys() throws Exception {
        PubSubTopic ordered = new PubSubTopic("my-project", "kc", true);
        Map<?, ?> body =
                JsonSerialization.readValue(PubSubTransport.body(ordered, messages(2)), Map.class);
        List<?> list = (List<?>) body.get("messages");
        Map<?, ?> first = (Map<?, ?>) list.get(0);

        assertEquals(
                "{\"id\":\"e0\",\"realm\":\"demo\"}",
                new String(
                        Base64.getDecoder().decode((String) first.get("data")),
                        StandardCharsets.UTF_8));
        assertEquals(
                Map.of("eventId", "e0", "type", "user.created", "realm", "demo"),
                first.get("attributes"));
        assertEquals("u0", first.get("orderingKey"));
        assertEquals("realm-id", ((Map<?, ?>) list.get(1)).get("orderingKey"));

        Map<?, ?> unordered =
                JsonSerialization.readValue(
                        PubSubTransport.body(
                                new PubSubTopic("my-project", "kc", false), messages(1)),
                        Map.class);
        assertFalse(
                ((Map<?, ?>) ((List<?>) unordered.get("messages")).get(0))
                        .containsKey("orderingKey"));
    }

    @Test
    void publishesAHundredPerCall() throws Exception {
        answer(200, 200, 200);

        List<DeliveryResult> results = google().send(settings(false), messages(250), DEADLINE);

        assertEquals(250, results.size());
        assertTrue(results.stream().allMatch(DeliveryResult.Delivered.class::isInstance));
        assertEquals("e249", results.get(249).messageId());
        sent(3);
    }

    @Test
    void mapsStatuses() throws Exception {
        Map<Integer, Class<?>> expected = new HashMap<>();
        expected.put(429, DeliveryResult.Retry.class);
        expected.put(500, DeliveryResult.Retry.class);
        expected.put(503, DeliveryResult.Retry.class);
        expected.put(401, DeliveryResult.Retry.class);
        expected.put(400, DeliveryResult.Retry.class);
        expected.put(403, DeliveryResult.Dead.class);
        expected.put(404, DeliveryResult.Dead.class);
        for (Map.Entry<Integer, Class<?>> entry : expected.entrySet()) {
            setUp();
            answer(entry.getKey());

            List<DeliveryResult> results = google().send(settings(false), messages(2), DEADLINE);

            assertEquals(2, results.size());
            for (DeliveryResult result : results) {
                assertInstanceOf(entry.getValue(), result, "HTTP " + entry.getKey());
            }
        }
        setUp();
        answer(404);
        assertEquals(
                new DeliveryResult.Dead("e0", "Pub/Sub HTTP 404"),
                google().send(settings(false), messages(1), DEADLINE).get(0));
    }

    @Test
    @SuppressWarnings("unchecked")
    void retriesWhenPubSubCannotBeReached() throws Exception {
        when(http.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
                .thenThrow(new HttpTimeoutException("slow"))
                .thenThrow(new ConnectException("refused"))
                .thenThrow(new IOException("reset"))
                .thenThrow(new InterruptedException());

        assertEquals(retry("timeout"), google().send(settings(false), messages(1), DEADLINE));
        assertEquals(
                retry("connection refused"), google().send(settings(false), messages(1), DEADLINE));
        assertEquals(
                retry("Pub/Sub not reached: IOException"),
                google().send(settings(false), messages(1), DEADLINE));
        assertEquals(retry("interrupted"), google().send(settings(false), messages(1), DEADLINE));
        assertTrue(Thread.interrupted(), "the interrupt is kept");
    }

    private static List<DeliveryResult> retry(String reason) {
        return List.of(new DeliveryResult.Retry("e0", reason));
    }

    @Test
    @SuppressWarnings("unchecked")
    void retriesWithoutAToken() throws Exception {
        tokens.failure = new IOException("no credentials");
        assertEquals(
                retry("no Google token: IOException"),
                google().send(settings(false), messages(1), DEADLINE));
        tokens.failure = new TimeoutException();
        assertEquals(
                retry("no Google token in time"),
                google().send(settings(false), messages(1), DEADLINE));
        tokens.failure = new InterruptedException();
        assertEquals(retry("interrupted"), google().send(settings(false), messages(1), DEADLINE));
        assertTrue(Thread.interrupted());
        verify(http, never()).send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class));
    }

    @Test
    @SuppressWarnings("unchecked")
    void theTokenLookupCountsAgainstTheBudget() throws Exception {
        PubSubTokens slow =
                new FakeTokens() {
                    @Override
                    public String token(Duration timeout) {
                        now = DEADLINE;
                        return "late";
                    }
                };
        PubSubTransport transport =
                new PubSubTransport(
                        PubSubPolicy.from(new OperatorPolicy(Map.of())), http, slow, () -> now);

        assertEquals(
                retry("not sent: the time budget ran out"),
                transport.send(settings(false), messages(1), DEADLINE));
        verify(http, never()).send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class));
    }

    @Test
    void aShortBudgetShortensTheRequest() throws Exception {
        answer(200);

        google().send(settings(false), messages(1), NOW.plusMillis(1500));

        assertEquals(Duration.ofMillis(1500), sent(1).get(0).timeout().orElseThrow());
    }

    @Test
    void stopsWhenTheTimeBudgetRunsOut() throws Exception {
        now = DEADLINE;

        List<DeliveryResult> results = google().send(settings(false), messages(2), DEADLINE);

        assertEquals(
                new DeliveryResult.Retry("e1", "not sent: the time budget ran out"),
                results.get(1));
        sent(0);
    }

    @Test
    void withOrderingTheRestWaitsAfterAFailure() throws Exception {
        answer(503);

        List<DeliveryResult> results = google().send(settings(true), messages(250), DEADLINE);

        assertEquals(250, results.size());
        assertEquals(
                new DeliveryResult.Retry(
                        "e100", "not sent: an earlier event with an ordering key failed"),
                results.get(100));
        sent(1);
    }

    @Test
    void withoutOrderingLaterCallsStillGo() throws Exception {
        answer(503, 200);

        List<DeliveryResult> results = google().send(settings(false), messages(150), DEADLINE);

        assertInstanceOf(DeliveryResult.Retry.class, results.get(99));
        assertInstanceOf(DeliveryResult.Delivered.class, results.get(100));
        sent(2);
    }

    @Test
    void withOrderingALastCallFailureNeedsNoWaiting() throws Exception {
        answer(200, 503);

        List<DeliveryResult> results = google().send(settings(true), messages(200), DEADLINE);

        assertEquals(200, results.size());
        assertEquals(new DeliveryResult.Retry("e199", "Pub/Sub HTTP 503"), results.get(199));
    }

    @Test
    void retriesEverythingOnInvalidSettings() throws Exception {
        RealmDeliverySettings broken =
                new RealmDeliverySettings("r", "gcp-pubsub", Map.of("gcp-pubsub.topic", "nope"));

        List<DeliveryResult> results = google().send(broken, messages(2), DEADLINE);

        DeliveryResult.Retry retry = assertInstanceOf(DeliveryResult.Retry.class, results.get(1));
        assertTrue(retry.reason().startsWith("invalid settings: "), retry.reason());
        sent(0);
        google().close();
    }
}
