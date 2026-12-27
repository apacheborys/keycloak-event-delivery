package io.github.apacheborys.keycloak.events.transport.pubsub;

import io.github.apacheborys.keycloak.events.transport.DeliveryResult;
import io.github.apacheborys.keycloak.events.transport.DeliveryTransport;
import io.github.apacheborys.keycloak.events.transport.InvalidSettingsException;
import io.github.apacheborys.keycloak.events.transport.MessageAttributes;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;
import org.keycloak.util.JsonSerialization;

/**
 * Publishes a batch with REST {@code topics.publish}, up to 100 messages per call (TDD-004 §4.4). A
 * call succeeds or fails as a whole. Data is the envelope; attributes {@code eventId}, {@code
 * type}, {@code realm} and {@code occurredAt}. With ordering on, the user id (or the realm id) is
 * the ordering key, and after a failed call the rest of the batch waits.
 */
final class PubSubTransport implements DeliveryTransport {

    static final int MAX_MESSAGES = 100;
    static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(5);

    private final PubSubPolicy policy;
    private final HttpClient http;
    private final PubSubTokens tokens;
    private final Supplier<Instant> clock;

    PubSubTransport(
            PubSubPolicy policy, HttpClient http, PubSubTokens tokens, Supplier<Instant> clock) {
        this.policy = policy;
        this.http = http;
        this.tokens = tokens;
        this.clock = clock;
    }

    @Override
    public List<DeliveryResult> send(
            RealmDeliverySettings settings, List<OutboxMessage> batch, Instant deadline) {
        PubSubTopic topic;
        try {
            topic =
                    PubSubTopic.parse(
                            settings.value(PubSubTopic.TOPIC),
                            settings.value(PubSubTopic.ORDERING),
                            policy);
        } catch (InvalidSettingsException e) {
            return retryAll(batch, 0, "invalid settings: " + e.getMessage());
        }
        List<DeliveryResult> results = new ArrayList<>(batch.size());
        for (int from = 0; from < batch.size(); from += MAX_MESSAGES) {
            Duration remaining = Duration.between(clock.get(), deadline);
            if (remaining.isNegative() || remaining.isZero()) {
                results.addAll(retryAll(batch, from, "not sent: the time budget ran out"));
                break;
            }
            List<OutboxMessage> chunk =
                    batch.subList(from, Math.min(batch.size(), from + MAX_MESSAGES));
            List<DeliveryResult> sent = publish(topic, chunk, remaining);
            results.addAll(sent);
            boolean failed = !(sent.get(0) instanceof DeliveryResult.Delivered);
            if (failed && topic.ordering() && from + MAX_MESSAGES < batch.size()) {
                results.addAll(
                        retryAll(
                                batch,
                                from + MAX_MESSAGES,
                                "not sent: an earlier event with an ordering key failed"));
                break;
            }
        }
        return results;
    }

    private List<DeliveryResult> publish(
            PubSubTopic topic, List<OutboxMessage> chunk, Duration remaining) {
        Instant started = clock.get();
        HttpRequest.Builder request =
                HttpRequest.newBuilder(
                                URI.create(policy.endpoint() + "/v1/" + topic.name() + ":publish"))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(body(topic, chunk)));
        if (policy.sendsTokens()) {
            try {
                request.header("Authorization", "Bearer " + tokens.token(remaining));
            } catch (TimeoutException e) {
                return retryAll(chunk, 0, "no Google token in time");
            } catch (IOException e) {
                return retryAll(chunk, 0, "no Google token: " + e.getClass().getSimpleName());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return retryAll(chunk, 0, "interrupted");
            }
        }
        Duration left = remaining.minus(Duration.between(started, clock.get()));
        if (left.isNegative() || left.isZero()) {
            return retryAll(chunk, 0, "not sent: the time budget ran out");
        }
        request.timeout(left.compareTo(REQUEST_TIMEOUT) < 0 ? left : REQUEST_TIMEOUT);
        HttpResponse<Void> response;
        try {
            response = http.send(request.build(), HttpResponse.BodyHandlers.discarding());
        } catch (HttpTimeoutException e) {
            return retryAll(chunk, 0, "timeout");
        } catch (ConnectException e) {
            return retryAll(chunk, 0, "connection refused");
        } catch (IOException e) {
            return retryAll(chunk, 0, "Pub/Sub not reached: " + e.getClass().getSimpleName());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return retryAll(chunk, 0, "interrupted");
        }
        int status = response.statusCode();
        if (status >= 200 && status < 300) {
            List<DeliveryResult> delivered = new ArrayList<>(chunk.size());
            chunk.forEach(m -> delivered.add(new DeliveryResult.Delivered(m.id())));
            return delivered;
        }
        String reason = "Pub/Sub HTTP " + status;
        if (status == 403 || status == 404) {
            List<DeliveryResult> dead = new ArrayList<>(chunk.size());
            chunk.forEach(m -> dead.add(new DeliveryResult.Dead(m.id(), reason)));
            return dead;
        }
        // 429, 5xx, 401 (a token Google no longer accepts) and anything unknown: retried, never
        // lost.
        return retryAll(chunk, 0, reason);
    }

    static String body(PubSubTopic topic, List<OutboxMessage> chunk) {
        List<Map<String, Object>> messages = new ArrayList<>(chunk.size());
        for (OutboxMessage message : chunk) {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put(
                    "data",
                    Base64.getEncoder()
                            .encodeToString(message.payload().getBytes(StandardCharsets.UTF_8)));
            entry.put("attributes", MessageAttributes.of(message));
            if (topic.ordering()) {
                entry.put(
                        "orderingKey",
                        message.userId() != null ? message.userId() : message.realmId());
            }
            messages.add(entry);
        }
        try {
            return JsonSerialization.writeValueAsString(Map.of("messages", messages));
        } catch (IOException e) {
            throw new IllegalStateException("a publish request did not serialise", e);
        }
    }

    private static List<DeliveryResult> retryAll(
            List<OutboxMessage> batch, int from, String reason) {
        List<DeliveryResult> results = new ArrayList<>(batch.size() - from);
        for (int i = from; i < batch.size(); i++) {
            results.add(new DeliveryResult.Retry(batch.get(i).id(), reason));
        }
        return results;
    }

    @Override
    public void close() {
        // The HTTP client and the tokens belong to the factory.
    }
}
