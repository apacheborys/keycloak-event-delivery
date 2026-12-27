package io.github.apacheborys.keycloak.events.transport.http;

import io.github.apacheborys.keycloak.events.transport.DeliveryResult;
import io.github.apacheborys.keycloak.events.transport.DeliveryTransport;
import io.github.apacheborys.keycloak.events.transport.InvalidSettingsException;
import io.github.apacheborys.keycloak.events.transport.OutboxMessage;
import io.github.apacheborys.keycloak.events.transport.RealmDeliverySettings;
import java.io.IOException;
import java.net.ConnectException;
import java.net.InetAddress;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Supplier;
import javax.net.ssl.SSLException;

/**
 * Sends each message as one signed POST, in order (TDD-004 §4.4).
 *
 * <ul>
 *   <li>2xx: delivered. 408, 429 and 5xx, a timeout or a connection failure: retry, with {@code
 *       Retry-After} as the hint. Any other status: dead.
 *   <li>After a retry, the rest of the batch is not sent: it gets the same retry, so a target that
 *       is down costs one timeout per batch, not one per message.
 *   <li>A message not started by the deadline gets a retry.
 *   <li>Reasons carry the status or the kind of failure, never the response body.
 * </ul>
 */
final class HttpTransport implements DeliveryTransport {

    static final String EVENT_ID_HEADER = "X-Keycloak-Event-Id";

    private final HttpPolicy policy;
    private final Endpoint.Resolver resolver;
    private final WebhookClient client;
    private final Function<String, Optional<String>> secrets;
    private final Supplier<Instant> clock;

    /**
     * @param secrets resolves the stored secret, which may be a vault reference
     */
    HttpTransport(
            HttpPolicy policy,
            Endpoint.Resolver resolver,
            WebhookClient client,
            Function<String, Optional<String>> secrets,
            Supplier<Instant> clock) {
        this.policy = policy;
        this.resolver = resolver;
        this.client = client;
        this.secrets = secrets;
        this.clock = clock;
    }

    @Override
    public List<DeliveryResult> send(
            RealmDeliverySettings settings, List<OutboxMessage> batch, Instant deadline) {
        Endpoint endpoint;
        try {
            endpoint = Endpoint.parseUrl(settings.value(Endpoint.URL).orElse(""), policy);
        } catch (InvalidSettingsException e) {
            return retryAll(batch, 0, "invalid settings: " + e.getMessage(), Optional.empty());
        }
        Optional<String> secret =
                settings.value(HttpTransportFactory.SECRET)
                        .flatMap(secrets)
                        .filter(s -> !s.isEmpty());
        if (secret.isEmpty()) {
            return retryAll(
                    batch, 0, "the secret is not set or not found in the vault", Optional.empty());
        }
        InetAddress address;
        try {
            address = endpoint.address(policy, resolver);
        } catch (Endpoint.RefusedAddressException e) {
            return retryAll(
                    batch, 0, "host resolves to an address the server refuses", Optional.empty());
        } catch (UnknownHostException e) {
            return retryAll(batch, 0, "host does not resolve", Optional.empty());
        }
        List<DeliveryResult> results = new ArrayList<>(batch.size());
        for (int i = 0; i < batch.size(); i++) {
            if (!clock.get().isBefore(deadline)) {
                results.addAll(
                        retryAll(batch, i, "not sent: the time budget ran out", Optional.empty()));
                break;
            }
            DeliveryResult result = post(endpoint, address, secret.get(), batch.get(i), deadline);
            results.add(result);
            if (result instanceof DeliveryResult.Retry retry) {
                results.addAll(
                        retryAll(
                                batch,
                                i + 1,
                                "not sent: an earlier event to this target failed ("
                                        + retry.reason()
                                        + ")",
                                retry.retryAfter()));
                break;
            }
        }
        return results;
    }

    private DeliveryResult post(
            Endpoint endpoint,
            InetAddress address,
            String secret,
            OutboxMessage message,
            Instant deadline) {
        byte[] body = message.payload().getBytes(StandardCharsets.UTF_8);
        Map<String, String> headers =
                Map.of(
                        EVENT_ID_HEADER,
                        message.id(),
                        Signature.HEADER,
                        Signature.header(secret, clock.get().getEpochSecond(), body));
        WebhookClient.Response response;
        try {
            response = client.post(endpoint, address, headers, body, deadline);
        } catch (SocketTimeoutException e) {
            return new DeliveryResult.Retry(message.id(), "timeout");
        } catch (ConnectException e) {
            return new DeliveryResult.Retry(message.id(), "connection refused");
        } catch (SSLException e) {
            return new DeliveryResult.Retry(
                    message.id(), "TLS failed: " + e.getClass().getSimpleName());
        } catch (IOException e) {
            return new DeliveryResult.Retry(
                    message.id(), "I/O error: " + e.getClass().getSimpleName());
        }
        int status = response.status();
        String reason = "HTTP " + status;
        if (status >= 200 && status < 300) {
            return new DeliveryResult.Delivered(message.id());
        }
        if (status == 408 || status == 429 || status >= 500) {
            return new DeliveryResult.Retry(message.id(), reason, response.retryAfter());
        }
        return new DeliveryResult.Dead(message.id(), reason);
    }

    private static List<DeliveryResult> retryAll(
            List<OutboxMessage> batch, int from, String reason, Optional<Duration> retryAfter) {
        return batch.subList(from, batch.size()).stream()
                .<DeliveryResult>map(m -> new DeliveryResult.Retry(m.id(), reason, retryAfter))
                .toList();
    }

    @Override
    public void close() {
        // Nothing is held between batches: each POST opens and closes its own connection.
    }
}
