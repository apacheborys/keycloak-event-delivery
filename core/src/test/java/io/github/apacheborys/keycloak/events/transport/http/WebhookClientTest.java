package io.github.apacheborys.keycloak.events.transport.http;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.apacheborys.keycloak.events.transport.http.TestServers.Answer;
import io.github.apacheborys.keycloak.events.transport.http.TestServers.Raw;
import io.github.apacheborys.keycloak.events.transport.http.TestServers.Received;
import io.github.apacheborys.keycloak.events.transport.http.TestServers.Recorder;
import java.io.EOFException;
import java.io.IOException;
import java.net.ConnectException;
import java.net.ServerSocket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import javax.net.SocketFactory;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLSocketFactory;
import org.junit.jupiter.api.Test;

class WebhookClientTest {

    private static final byte[] BODY = "{\"id\":\"e1\"}".getBytes(StandardCharsets.UTF_8);

    private static WebhookClient client() throws Exception {
        return new WebhookClient(
                SocketFactory.getDefault(), TestServers.trustingClient(), Instant::now);
    }

    private static Instant later() {
        return Instant.now().plusSeconds(30);
    }

    @Test
    void postsToThePinnedAddressWithTheUrlsHost() throws Exception {
        try (Recorder server =
                new Recorder(false, r -> new Answer(503, Map.of("Retry-After", "7")))) {
            Endpoint endpoint = new Endpoint(false, "hooks.test", server.port(), "/k/events?x=1");
            WebhookClient.Response response =
                    client().post(
                                    endpoint,
                                    TestServers.LOOPBACK,
                                    Map.of("X-Keycloak-Event-Id", "e1"),
                                    BODY,
                                    later());
            assertEquals(503, response.status());
            assertEquals(Optional.of(Duration.ofSeconds(7)), response.retryAfter());
            Received r = server.received.get(0);
            assertEquals("POST", r.method());
            assertEquals("/k/events?x=1", r.uri());
            assertEquals("hooks.test:" + server.port(), r.header("Host"));
            assertEquals("application/json", r.header("Content-Type"));
            assertEquals("keycloak-event-delivery", r.header("User-Agent"));
            assertEquals("e1", r.header("X-Keycloak-Event-Id"));
            assertEquals("{\"id\":\"e1\"}", r.body());
        }
    }

    @Test
    void checksTheCertificateAgainstTheUrlsHost() throws Exception {
        try (Recorder server = new Recorder(true, r -> Answer.of(204))) {
            Endpoint good = new Endpoint(true, "hooks.test", server.port(), "/");
            assertEquals(
                    204,
                    client().post(good, TestServers.LOOPBACK, Map.of(), BODY, later()).status());
            assertEquals("hooks.test:" + server.port(), server.received.get(0).header("Host"));

            Endpoint wrongName = new Endpoint(true, "other.test", server.port(), "/");
            assertThrows(
                    SSLException.class,
                    () -> client().post(wrongName, TestServers.LOOPBACK, Map.of(), BODY, later()));

            WebhookClient untrusting =
                    new WebhookClient(
                            SocketFactory.getDefault(),
                            (SSLSocketFactory) SSLSocketFactory.getDefault(),
                            Instant::now);
            assertThrows(
                    SSLException.class,
                    () -> untrusting.post(good, TestServers.LOOPBACK, Map.of(), BODY, later()));
        }
    }

    @Test
    void timesOutOnASlowTarget() throws Exception {
        try (Raw server =
                new Raw("HTTP/1.1 200 OK\r\n\r\n".getBytes(StandardCharsets.US_ASCII), 3_000)) {
            Endpoint endpoint = new Endpoint(false, "hooks.test", server.port(), "/");
            long start = System.nanoTime();
            assertThrows(
                    SocketTimeoutException.class,
                    () ->
                            client().post(
                                            endpoint,
                                            TestServers.LOOPBACK,
                                            Map.of(),
                                            BODY,
                                            Instant.now().plusMillis(300)));
            assertTrue(Duration.ofNanos(System.nanoTime() - start).toMillis() < 2_000);
        }
    }

    @Test
    void refusesAPassedDeadline() throws Exception {
        Endpoint endpoint = new Endpoint(false, "hooks.test", 9, "/");
        assertThrows(
                SocketTimeoutException.class,
                () ->
                        client().post(
                                        endpoint,
                                        TestServers.LOOPBACK,
                                        Map.of(),
                                        BODY,
                                        Instant.now().minusSeconds(1)));
    }

    @Test
    void reportsAClosedPort() throws Exception {
        int port;
        try (ServerSocket s = new ServerSocket(0, 1, TestServers.LOOPBACK)) {
            port = s.getLocalPort();
        }
        Endpoint endpoint = new Endpoint(false, "hooks.test", port, "/");
        assertThrows(
                ConnectException.class,
                () -> client().post(endpoint, TestServers.LOOPBACK, Map.of(), BODY, later()));
    }

    @Test
    void refusesWhatIsNotHttp() throws Exception {
        for (String reply :
                new String[] {"SSH-2.0-x\r\n", "HTTP/1.1 abc\r\n\r\n", "HTTP/1.1\r\n"}) {
            try (Raw server = new Raw(reply.getBytes(StandardCharsets.US_ASCII), 0)) {
                Endpoint endpoint = new Endpoint(false, "hooks.test", server.port(), "/");
                IOException e =
                        assertThrows(
                                IOException.class,
                                () ->
                                        client().post(
                                                        endpoint,
                                                        TestServers.LOOPBACK,
                                                        Map.of(),
                                                        BODY,
                                                        later()));
                assertTrue(e.getMessage().startsWith("not an HTTP"), reply);
            }
        }
        try (Raw server =
                new Raw("HTTP/1.1 200 OK\r\nX: y".getBytes(StandardCharsets.US_ASCII), 0)) {
            Endpoint endpoint = new Endpoint(false, "hooks.test", server.port(), "/");
            assertThrows(
                    EOFException.class,
                    () -> client().post(endpoint, TestServers.LOOPBACK, Map.of(), BODY, later()));
        }
    }

    @Test
    void stopsReadingAnEndlessHead() throws Exception {
        String head = "HTTP/1.1 202 Accepted\r\nX-Long: " + "a".repeat(20_000) + "\r\n\r\n";
        try (Raw server = new Raw(head.getBytes(StandardCharsets.US_ASCII), 0)) {
            Endpoint endpoint = new Endpoint(false, "hooks.test", server.port(), "/");
            assertEquals(
                    202,
                    client().post(endpoint, TestServers.LOOPBACK, Map.of(), BODY, later())
                            .status());
        }
    }

    @Test
    void refusesALineBreakInAHeader() throws Exception {
        try (Recorder server = new Recorder(false, r -> Answer.of(200))) {
            Endpoint endpoint = new Endpoint(false, "hooks.test", server.port(), "/");
            assertThrows(
                    IllegalArgumentException.class,
                    () ->
                            client().post(
                                            endpoint,
                                            TestServers.LOOPBACK,
                                            Map.of("X-Keycloak-Event-Id", "e1\r\nX-Evil: 1"),
                                            BODY,
                                            later()));
        }
    }

    @Test
    void readsRetryAfterAsSecondsOrADate() {
        Instant now = Instant.parse("2026-12-27T10:00:00Z");
        WebhookClient c = new WebhookClient(SocketFactory.getDefault(), null, () -> now);
        assertEquals(Optional.of(Duration.ofSeconds(120)), c.retryAfter("120"));
        assertEquals(Optional.empty(), c.retryAfter("-1"));
        assertEquals(
                Optional.of(Duration.ofSeconds(90)), c.retryAfter("Sun, 27 Dec 2026 10:01:30 GMT"));
        assertEquals(Optional.empty(), c.retryAfter("Sun, 27 Dec 2026 09:00:00 GMT"));
        assertEquals(Optional.empty(), c.retryAfter("soon"));
    }
}
