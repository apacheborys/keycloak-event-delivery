package io.github.apacheborys.keycloak.events.transport.sqs;

import io.github.apacheborys.keycloak.events.transport.DeliveryResult;
import io.github.apacheborys.keycloak.events.transport.DeliveryTransport;
import io.github.apacheborys.keycloak.events.transport.InvalidSettingsException;
import io.github.apacheborys.keycloak.events.transport.MessageAttributes;
import io.github.apacheborys.keycloak.events.transport.OutboxMessage;
import io.github.apacheborys.keycloak.events.transport.RealmDeliverySettings;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.BatchResultErrorEntry;
import software.amazon.awssdk.services.sqs.model.MessageAttributeValue;
import software.amazon.awssdk.services.sqs.model.SendMessageBatchRequest;
import software.amazon.awssdk.services.sqs.model.SendMessageBatchRequestEntry;
import software.amazon.awssdk.services.sqs.model.SendMessageBatchResponse;
import software.amazon.awssdk.services.sqs.model.SendMessageBatchResultEntry;
import software.amazon.awssdk.services.sqs.model.SqsException;

/**
 * Sends a batch with SendMessageBatch, ten messages per call (TDD-004 §4.4). The body is the
 * envelope; attributes {@code eventId}, {@code type}, {@code realm} and {@code occurredAt}. On a
 * FIFO queue the user id (or the realm id) is the message group, so a user's events stay in order,
 * and the event id deduplicates; after a call with a retry, the rest of the batch waits.
 */
final class SqsTransport implements DeliveryTransport {

    static final int MAX_ENTRIES = 10;

    /** Refusals that will not pass on a retry (TDD-004 §4.4). */
    private static final Set<String> DEAD_CODES =
            Set.of(
                    "AccessDenied",
                    "AccessDeniedException",
                    "AWS.SimpleQueueService.NonExistentQueue",
                    "QueueDoesNotExist");

    private final SqsPolicy policy;
    private final SqsClients clients;
    private final Supplier<Instant> clock;

    SqsTransport(SqsPolicy policy, SqsClients clients, Supplier<Instant> clock) {
        this.policy = policy;
        this.clients = clients;
        this.clock = clock;
    }

    @Override
    public List<DeliveryResult> send(
            RealmDeliverySettings settings, List<OutboxMessage> batch, Instant deadline) {
        SqsQueue queue;
        try {
            queue =
                    SqsQueue.parse(
                            settings.value(SqsQueue.QUEUE_URL),
                            settings.value(SqsQueue.REGION),
                            policy);
        } catch (InvalidSettingsException e) {
            return retryAll(batch, 0, "invalid settings: " + e.getMessage());
        }
        SqsClient client;
        try {
            client = clients.client(queue.region());
        } catch (SdkException | IllegalArgumentException e) {
            return retryAll(batch, 0, "no SQS client: " + e.getClass().getSimpleName());
        }
        List<DeliveryResult> results = new ArrayList<>(batch.size());
        List<List<OutboxMessage>> chunks = chunks(batch, queue.fifo());
        int from = 0;
        for (List<OutboxMessage> chunk : chunks) {
            Duration remaining = Duration.between(clock.get(), deadline);
            if (remaining.isNegative() || remaining.isZero()) {
                results.addAll(retryAll(batch, from, "not sent: the time budget ran out"));
                break;
            }
            List<DeliveryResult> sent = send(client, queue, chunk, remaining);
            results.addAll(sent);
            from += chunk.size();
            boolean retried = sent.stream().anyMatch(DeliveryResult.Retry.class::isInstance);
            if (queue.fifo() && retried && from < batch.size()) {
                results.addAll(
                        retryAll(
                                batch,
                                from,
                                "not sent: an earlier event to this FIFO queue failed"));
                break;
            }
        }
        return results;
    }

    /**
     * Ten messages per call. On a FIFO queue a call holds at most one message per group: SQS may
     * refuse one entry of a call and take the next, so two of a user's events in one call could
     * swap. The calls go one after another, and after one with a retry the rest wait.
     */
    static List<List<OutboxMessage>> chunks(List<OutboxMessage> batch, boolean fifo) {
        List<List<OutboxMessage>> chunks = new ArrayList<>();
        List<OutboxMessage> current = new ArrayList<>();
        Set<String> groups = new HashSet<>();
        for (OutboxMessage message : batch) {
            String group = group(message);
            if (current.size() == MAX_ENTRIES || (fifo && groups.contains(group))) {
                chunks.add(current);
                current = new ArrayList<>();
                groups.clear();
            }
            current.add(message);
            groups.add(group);
        }
        if (!current.isEmpty()) {
            chunks.add(current);
        }
        return chunks;
    }

    private static String group(OutboxMessage message) {
        return message.userId() != null ? message.userId() : message.realmId();
    }

    private List<DeliveryResult> send(
            SqsClient client, SqsQueue queue, List<OutboxMessage> chunk, Duration remaining) {
        List<SendMessageBatchRequestEntry> entries = new ArrayList<>(chunk.size());
        for (int i = 0; i < chunk.size(); i++) {
            entries.add(entry("m" + i, chunk.get(i), queue.fifo()));
        }
        SendMessageBatchRequest request =
                SendMessageBatchRequest.builder()
                        .queueUrl(queue.url())
                        .entries(entries)
                        .overrideConfiguration(c -> c.apiCallTimeout(remaining))
                        .build();
        SendMessageBatchResponse response;
        try {
            response = client.sendMessageBatch(request);
        } catch (SqsException e) {
            return classify(chunk, e);
        } catch (SdkException e) {
            return retryAll(chunk, 0, "SQS not reached: " + e.getClass().getSimpleName());
        }
        // Keyed by entry id; an answer for an id that was not sent is ignored, so its message is
        // retried.
        Map<String, DeliveryResult> byEntry = new HashMap<>();
        for (SendMessageBatchResultEntry ok : response.successful()) {
            byEntry.put(ok.id(), new DeliveryResult.Delivered(ok.id()));
        }
        for (BatchResultErrorEntry failed : response.failed()) {
            String reason = "SQS refused the message: " + failed.code();
            byEntry.put(
                    failed.id(),
                    Boolean.TRUE.equals(failed.senderFault())
                            ? new DeliveryResult.Dead(failed.id(), reason)
                            : new DeliveryResult.Retry(failed.id(), reason));
        }
        List<DeliveryResult> results = new ArrayList<>(chunk.size());
        for (int i = 0; i < chunk.size(); i++) {
            results.add(withId(byEntry.get("m" + i), chunk.get(i).id()));
        }
        return results;
    }

    /** The entry's result with the outbox id in place of the entry id. */
    private static DeliveryResult withId(DeliveryResult result, String id) {
        if (result instanceof DeliveryResult.Delivered) {
            return new DeliveryResult.Delivered(id);
        }
        if (result instanceof DeliveryResult.Dead dead) {
            return new DeliveryResult.Dead(id, dead.reason());
        }
        if (result instanceof DeliveryResult.Retry retry) {
            return new DeliveryResult.Retry(id, retry.reason());
        }
        return new DeliveryResult.Retry(id, "no result from SQS");
    }

    private static List<DeliveryResult> classify(List<OutboxMessage> chunk, SqsException e) {
        String code =
                e.awsErrorDetails() != null && e.awsErrorDetails().errorCode() != null
                        ? e.awsErrorDetails().errorCode()
                        : "unknown";
        String reason = "SQS " + e.statusCode() + " " + code;
        if (e.isThrottlingException() || e.statusCode() >= 500) {
            return retryAll(chunk, 0, reason);
        }
        if (e.statusCode() == 403 || DEAD_CODES.contains(code)) {
            List<DeliveryResult> dead = new ArrayList<>(chunk.size());
            chunk.forEach(m -> dead.add(new DeliveryResult.Dead(m.id(), reason)));
            return dead;
        }
        return retryAll(chunk, 0, reason);
    }

    static SendMessageBatchRequestEntry entry(String entryId, OutboxMessage message, boolean fifo) {
        Map<String, MessageAttributeValue> attributes = new HashMap<>();
        MessageAttributes.of(message).forEach((k, v) -> attributes.put(k, text(v)));
        SendMessageBatchRequestEntry.Builder entry =
                SendMessageBatchRequestEntry.builder()
                        .id(entryId)
                        .messageBody(message.payload())
                        .messageAttributes(attributes);
        if (fifo) {
            entry.messageGroupId(group(message)).messageDeduplicationId(message.id());
        }
        return entry.build();
    }

    private static MessageAttributeValue text(String value) {
        return MessageAttributeValue.builder().dataType("String").stringValue(value).build();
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
        // The clients belong to the factory.
    }
}
