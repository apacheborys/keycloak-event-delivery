package io.github.apacheborys.keycloak.events.transport.http;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;
import javax.net.SocketFactory;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * One HTTP/1.1 POST over a socket connected to an address chosen by the caller (TDD-004 §4.4, DNS
 * rebinding). The {@code Host} header and the TLS server name are the URL's host, and the
 * certificate is checked against that name. Redirects are not followed and the response body is not
 * read.
 */
final class WebhookClient {

    static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(2);
    static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(5);
    private static final int MAX_HEAD_BYTES = 16 * 1024;

    /** The status and the {@code Retry-After} hint, if the target sent one. */
    record Response(int status, Optional<Duration> retryAfter) {}

    private final SocketFactory plain;
    private final SSLSocketFactory tls;
    private final Supplier<Instant> clock;

    WebhookClient(SocketFactory plain, SSLSocketFactory tls, Supplier<Instant> clock) {
        this.plain = plain;
        this.tls = tls;
        this.clock = clock;
    }

    /** Uses the JVM's default trust store. */
    static WebhookClient system() {
        return new WebhookClient(
                SocketFactory.getDefault(),
                (SSLSocketFactory) SSLSocketFactory.getDefault(),
                Instant::now);
    }

    /**
     * Posts the body and reads the status line and headers, within the request timeout and the
     * deadline, whichever comes first.
     *
     * @throws SocketTimeoutException if the target is too slow
     * @throws IOException if the connection or the TLS handshake fails, or the response is not HTTP
     */
    Response post(
            Endpoint endpoint,
            InetAddress address,
            Map<String, String> headers,
            byte[] body,
            Instant deadline)
            throws IOException {
        Instant now = clock.get();
        Instant until = min(now.plus(REQUEST_TIMEOUT), deadline);
        Socket raw = plain.createSocket();
        Socket socket = raw;
        try {
            raw.connect(
                    new InetSocketAddress(address, endpoint.port()),
                    millis(min(now.plus(CONNECT_TIMEOUT), until)));
            if (endpoint.https()) {
                if (!(tls.createSocket(raw, endpoint.host(), endpoint.port(), true)
                        instanceof SSLSocket ssl)) {
                    throw new IOException("the TLS socket factory gave no TLS socket");
                }
                SSLParameters params = ssl.getSSLParameters();
                params.setEndpointIdentificationAlgorithm("HTTPS");
                ssl.setSSLParameters(params);
                socket = ssl;
                socket.setSoTimeout(millis(until));
                ssl.startHandshake();
            }
            OutputStream out = socket.getOutputStream();
            out.write(head(endpoint, headers, body.length));
            out.write(body);
            out.flush();
            return read(socket, until);
        } finally {
            socket.close();
            raw.close();
        }
    }

    private byte[] head(Endpoint endpoint, Map<String, String> headers, int length) {
        StringBuilder head = new StringBuilder(256);
        head.append("POST ").append(endpoint.target()).append(" HTTP/1.1\r\n");
        line(head, "Host", endpoint.hostHeader());
        line(head, "Content-Type", "application/json");
        line(head, "Content-Length", Integer.toString(length));
        line(head, "User-Agent", "keycloak-event-delivery");
        line(head, "Connection", "close");
        headers.forEach((name, value) -> line(head, name, value));
        head.append("\r\n");
        return head.toString().getBytes(StandardCharsets.US_ASCII);
    }

    private static void line(StringBuilder head, String name, String value) {
        if (value.indexOf('\r') >= 0 || value.indexOf('\n') >= 0) {
            throw new IllegalArgumentException("header " + name + " holds a line break");
        }
        head.append(name).append(": ").append(value).append("\r\n");
    }

    private Response read(Socket socket, Instant until) throws IOException {
        InputStream in = socket.getInputStream();
        int[] budget = {MAX_HEAD_BYTES};
        String status = readLine(socket, in, until, budget);
        String[] parts = status.split(" ", 3);
        if (parts.length < 2 || !parts[0].startsWith("HTTP/1.")) {
            throw new IOException("not an HTTP response");
        }
        int code;
        try {
            code = Integer.parseInt(parts[1]);
        } catch (NumberFormatException e) {
            throw new IOException("not an HTTP status", e);
        }
        Optional<Duration> retryAfter = Optional.empty();
        while (budget[0] > 0) {
            String header = readLine(socket, in, until, budget);
            if (header.isEmpty()) {
                break;
            }
            int colon = header.indexOf(':');
            if (colon > 0 && Ascii.lower(header.substring(0, colon).trim()).equals("retry-after")) {
                retryAfter = retryAfter(header.substring(colon + 1).trim());
            }
        }
        return new Response(code, retryAfter);
    }

    /** One header line, each read bounded by the time left, the whole head by its size. */
    private String readLine(Socket socket, InputStream in, Instant until, int[] budget)
            throws IOException {
        ByteArrayOutputStream line = new ByteArrayOutputStream(64);
        while (budget[0]-- > 0) {
            socket.setSoTimeout(millis(until));
            int b = in.read();
            if (b == -1) {
                throw new EOFException("connection closed before the response head ended");
            }
            if (b == '\n') {
                break;
            }
            if (b != '\r') {
                line.write(b);
            }
        }
        return line.toString(StandardCharsets.ISO_8859_1);
    }

    /** Seconds, or an HTTP date; a value in the past or unreadable gives no hint. */
    Optional<Duration> retryAfter(String value) {
        try {
            long seconds = Long.parseLong(value);
            return seconds >= 0 ? Optional.of(Duration.ofSeconds(seconds)) : Optional.empty();
        } catch (NumberFormatException e) {
            try {
                Duration wait =
                        Duration.between(
                                clock.get(),
                                ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME)
                                        .toInstant());
                return wait.isNegative() ? Optional.empty() : Optional.of(wait);
            } catch (DateTimeParseException notADate) {
                return Optional.empty();
            }
        }
    }

    /** The time left until the instant, at least 1 ms (0 would mean no timeout). */
    private int millis(Instant until) throws SocketTimeoutException {
        long left = Duration.between(clock.get(), until).toMillis();
        if (left <= 0) {
            throw new SocketTimeoutException("deadline passed");
        }
        return (int) Math.min(left, Integer.MAX_VALUE);
    }

    private static Instant min(Instant a, Instant b) {
        return a.isBefore(b) ? a : b;
    }
}
