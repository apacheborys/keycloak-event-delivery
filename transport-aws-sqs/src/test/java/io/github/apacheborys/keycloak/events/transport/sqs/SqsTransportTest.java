package io.github.apacheborys.keycloak.events.transport.sqs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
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
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.awscore.exception.AwsErrorDetails;
import software.amazon.awssdk.core.exception.ApiCallTimeoutException;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.BatchResultErrorEntry;
import software.amazon.awssdk.services.sqs.model.SendMessageBatchRequest;
import software.amazon.awssdk.services.sqs.model.SendMessageBatchRequestEntry;
import software.amazon.awssdk.services.sqs.model.SendMessageBatchResponse;
import software.amazon.awssdk.services.sqs.model.SendMessageBatchResultEntry;
import software.amazon.awssdk.services.sqs.model.SqsException;

class SqsTransportTest {

    private static final String QUEUE = "https://sqs.eu-west-1.amazonaws.com/123456789012/events";
    private static final Instant NOW = Instant.parse("2026-12-27T10:00:00Z");
    private static final Instant DEADLINE = NOW.plusSeconds(4);

    private SqsClient client;
    private List<String> regions;
    private Instant now;
    private SqsTransport transport;

    @BeforeEach
    void setUp() {
        client = mock(SqsClient.class);
        regions = new ArrayList<>();
        now = NOW;
        SqsClients clients =
                new SqsClients() {
                    @Override
                    public SqsClient client(String region) {
                        regions.add(region);
                        return client;
                    }

                    @Override
                    public void close() {}
                };
        transport =
                new SqsTransport(SqsPolicy.from(new OperatorPolicy(Map.of())), clients, () -> now);
    }

    private static RealmDeliverySettings settings(String queue) {
        return new RealmDeliverySettings(
                "realm-id",
                "aws-sqs",
                Map.of("aws-sqs.queueUrl", queue, "aws-sqs.region", "eu-west-1"));
    }

    private static OutboxMessage message(String id, String userId) {
        String payload =
                "{\"specversion\":\"1\",\"id\":\""
                        + id
                        + "\",\"type\":\"user.created\",\"realm\":\"demo\","
                        + "\"occurredAt\":\"2026-12-27T09:59:59.123Z\"}";
        return new OutboxMessage(id, "realm-id", userId, "user.created", payload, 0);
    }

    private static List<OutboxMessage> messages(int count) {
        return IntStream.range(0, count).mapToObj(i -> message("e" + i, "u" + i)).toList();
    }

    private static SendMessageBatchResponse allAccepted(SendMessageBatchRequest request) {
        return SendMessageBatchResponse.builder()
                .successful(
                        request.entries().stream()
                                .map(
                                        e ->
                                                SendMessageBatchResultEntry.builder()
                                                        .id(e.id())
                                                        .messageId("x")
                                                        .build())
                                .toList())
                .build();
    }

    private static SqsException sqsError(int status, String code) {
        return (SqsException)
                SqsException.builder()
                        .statusCode(status)
                        .awsErrorDetails(AwsErrorDetails.builder().errorCode(code).build())
                        .build();
    }

    @Test
    void sendsTheEnvelopeWithItsAttributes() {
        ArgumentCaptor<SendMessageBatchRequest> sent =
                ArgumentCaptor.forClass(SendMessageBatchRequest.class);
        when(client.sendMessageBatch(sent.capture()))
                .thenAnswer(i -> allAccepted(i.getArgument(0)));

        List<DeliveryResult> results =
                transport.send(settings(QUEUE), List.of(message("e1", "u1")), DEADLINE);

        assertEquals(List.of(new DeliveryResult.Delivered("e1")), results);
        assertEquals(List.of("eu-west-1"), regions);
        SendMessageBatchRequest request = sent.getValue();
        assertEquals(QUEUE, request.queueUrl());
        assertEquals(
                Duration.ofSeconds(4),
                request.overrideConfiguration().orElseThrow().apiCallTimeout().orElseThrow());
        SendMessageBatchRequestEntry entry = request.entries().get(0);
        assertEquals("m0", entry.id());
        assertTrue(entry.messageBody().contains("\"id\":\"e1\""));
        assertEquals("e1", entry.messageAttributes().get("eventId").stringValue());
        assertEquals("user.created", entry.messageAttributes().get("type").stringValue());
        assertEquals("demo", entry.messageAttributes().get("realm").stringValue());
        assertEquals(
                "2026-12-27T09:59:59.123Z",
                entry.messageAttributes().get("occurredAt").stringValue());
        assertEquals("String", entry.messageAttributes().get("eventId").dataType());
        assertNull(entry.messageGroupId());
        assertNull(entry.messageDeduplicationId());
    }

    @Test
    void groupsByUserAndDeduplicatesByEventIdOnAFifoQueue() {
        ArgumentCaptor<SendMessageBatchRequest> sent =
                ArgumentCaptor.forClass(SendMessageBatchRequest.class);
        when(client.sendMessageBatch(sent.capture()))
                .thenAnswer(i -> allAccepted(i.getArgument(0)));

        transport.send(
                settings(QUEUE + ".fifo"),
                List.of(message("e1", "u1"), message("e2", null)),
                DEADLINE);

        List<SendMessageBatchRequestEntry> entries = sent.getValue().entries();
        assertEquals("u1", entries.get(0).messageGroupId());
        assertEquals("e1", entries.get(0).messageDeduplicationId());
        assertEquals("realm-id", entries.get(1).messageGroupId());
        assertEquals("e2", entries.get(1).messageDeduplicationId());
    }

    @Test
    void leavesOutEnvelopeAttributesThatDoNotParse() {
        SendMessageBatchRequestEntry entry =
                SqsTransport.entry(
                        "m0",
                        new OutboxMessage("e1", "r", null, "user.created", "not json", 0),
                        false);
        SendMessageBatchRequestEntry blank =
                SqsTransport.entry(
                        "m0",
                        new OutboxMessage(
                                "e1",
                                "r",
                                null,
                                "user.created",
                                "{\"realm\":\"\",\"occurredAt\":1}",
                                0),
                        false);

        assertEquals(Map.of("eventId", "e1", "type", "user.created"), values(entry));
        assertEquals(Map.of("eventId", "e1", "type", "user.created"), values(blank));
    }

    private static Map<String, String> values(SendMessageBatchRequestEntry entry) {
        Map<String, String> values = new HashMap<>();
        entry.messageAttributes().forEach((k, v) -> values.put(k, v.stringValue()));
        return values;
    }

    @Test
    void sendsTenPerCall() {
        when(client.sendMessageBatch(any(SendMessageBatchRequest.class)))
                .thenAnswer(i -> allAccepted(i.getArgument(0)));

        List<DeliveryResult> results = transport.send(settings(QUEUE), messages(23), DEADLINE);

        assertEquals(23, results.size());
        assertTrue(results.stream().allMatch(DeliveryResult.Delivered.class::isInstance));
        assertEquals("e22", results.get(22).messageId());
        ArgumentCaptor<SendMessageBatchRequest> sent =
                ArgumentCaptor.forClass(SendMessageBatchRequest.class);
        verify(client, times(3)).sendMessageBatch(sent.capture());
        assertEquals(
                List.of(10, 10, 3),
                sent.getAllValues().stream().map(r -> r.entries().size()).toList());
    }

    @Test
    void mapsEntryFailuresBySenderFault() {
        when(client.sendMessageBatch(any(SendMessageBatchRequest.class)))
                .thenReturn(
                        SendMessageBatchResponse.builder()
                                .successful(
                                        SendMessageBatchResultEntry.builder()
                                                .id("m0")
                                                .messageId("x")
                                                .build())
                                .failed(
                                        BatchResultErrorEntry.builder()
                                                .id("m1")
                                                .code("InvalidMessageContents")
                                                .senderFault(true)
                                                .build(),
                                        BatchResultErrorEntry.builder()
                                                .id("m2")
                                                .code("InternalError")
                                                .senderFault(false)
                                                .build())
                                .build());

        List<DeliveryResult> results = transport.send(settings(QUEUE), messages(4), DEADLINE);

        assertEquals(new DeliveryResult.Delivered("e0"), results.get(0));
        assertEquals(
                new DeliveryResult.Dead("e1", "SQS refused the message: InvalidMessageContents"),
                results.get(1));
        assertEquals(
                new DeliveryResult.Retry("e2", "SQS refused the message: InternalError"),
                results.get(2));
        assertEquals(new DeliveryResult.Retry("e3", "no result from SQS"), results.get(3));
    }

    @Test
    void ignoresAnAnswerForAnEntryThatWasNotSent() {
        when(client.sendMessageBatch(any(SendMessageBatchRequest.class)))
                .thenReturn(
                        SendMessageBatchResponse.builder()
                                .successful(
                                        SendMessageBatchResultEntry.builder()
                                                .id("m0")
                                                .messageId("x")
                                                .build(),
                                        SendMessageBatchResultEntry.builder()
                                                .id("zz")
                                                .messageId("y")
                                                .build())
                                .build());

        assertEquals(
                List.of(
                        new DeliveryResult.Delivered("e0"),
                        new DeliveryResult.Retry("e1", "no result from SQS")),
                transport.send(settings(QUEUE), messages(2), DEADLINE));
    }

    @Test
    void retriesThrottlingServerErrorsAndUnknownRefusals() {
        for (SqsException e :
                List.of(
                        sqsError(400, "ThrottlingException"),
                        sqsError(503, "ServiceUnavailable"),
                        sqsError(500, "InternalError"),
                        sqsError(400, "InvalidParameterValue"))) {
            when(client.sendMessageBatch(any(SendMessageBatchRequest.class))).thenThrow(e);

            List<DeliveryResult> results = transport.send(settings(QUEUE), messages(2), DEADLINE);

            assertEquals(2, results.size());
            assertTrue(
                    results.stream().allMatch(DeliveryResult.Retry.class::isInstance),
                    e.toString());
        }
    }

    @Test
    void retryReasonsCarryStatusAndCode() {
        when(client.sendMessageBatch(any(SendMessageBatchRequest.class)))
                .thenThrow(sqsError(503, "ServiceUnavailable"));

        DeliveryResult result = transport.send(settings(QUEUE), messages(1), DEADLINE).get(0);

        assertEquals(new DeliveryResult.Retry("e0", "SQS 503 ServiceUnavailable"), result);
    }

    @Test
    void marksAccessDeniedAndMissingQueuesDead() {
        for (SqsException e :
                List.of(
                        sqsError(403, "SignatureDoesNotMatch"),
                        sqsError(400, "AccessDenied"),
                        sqsError(400, "AccessDeniedException"),
                        sqsError(400, "AWS.SimpleQueueService.NonExistentQueue"),
                        sqsError(400, "QueueDoesNotExist"))) {
            when(client.sendMessageBatch(any(SendMessageBatchRequest.class))).thenThrow(e);

            List<DeliveryResult> results = transport.send(settings(QUEUE), messages(2), DEADLINE);

            assertTrue(
                    results.stream().allMatch(DeliveryResult.Dead.class::isInstance), e.toString());
        }
    }

    @Test
    void anErrorWithoutDetailsIsUnknown() {
        when(client.sendMessageBatch(any(SendMessageBatchRequest.class)))
                .thenThrow((SqsException) SqsException.builder().statusCode(400).build());

        assertEquals(
                new DeliveryResult.Retry("e0", "SQS 400 unknown"),
                transport.send(settings(QUEUE), messages(1), DEADLINE).get(0));
    }

    @Test
    void retriesWhenSqsCannotBeReached() {
        when(client.sendMessageBatch(any(SendMessageBatchRequest.class)))
                .thenThrow(ApiCallTimeoutException.create(4000))
                .thenThrow(SdkClientException.create("connection refused"));

        assertEquals(
                new DeliveryResult.Retry("e0", "SQS not reached: ApiCallTimeoutException"),
                transport.send(settings(QUEUE), messages(1), DEADLINE).get(0));
        assertEquals(
                new DeliveryResult.Retry("e0", "SQS not reached: SdkClientException"),
                transport.send(settings(QUEUE), messages(1), DEADLINE).get(0));
    }

    @Test
    void stopsWhenTheTimeBudgetRunsOut() {
        when(client.sendMessageBatch(any(SendMessageBatchRequest.class)))
                .thenAnswer(
                        i -> {
                            now = DEADLINE;
                            return allAccepted(i.getArgument(0));
                        });

        List<DeliveryResult> results = transport.send(settings(QUEUE), messages(12), DEADLINE);

        assertEquals(
                10, results.stream().filter(DeliveryResult.Delivered.class::isInstance).count());
        assertEquals(
                new DeliveryResult.Retry("e10", "not sent: the time budget ran out"),
                results.get(10));
        assertEquals(12, results.size());

        now = DEADLINE.plusSeconds(1);
        assertTrue(
                transport.send(settings(QUEUE), messages(1), DEADLINE).stream()
                        .allMatch(DeliveryResult.Retry.class::isInstance));
    }

    @Test
    void onAFifoQueueTheRestWaitsAfterARetry() {
        when(client.sendMessageBatch(any(SendMessageBatchRequest.class)))
                .thenThrow(sqsError(503, "ServiceUnavailable"));

        List<DeliveryResult> results =
                transport.send(settings(QUEUE + ".fifo"), messages(25), DEADLINE);

        verify(client, times(1)).sendMessageBatch(any(SendMessageBatchRequest.class));
        assertEquals(25, results.size());
        assertEquals(
                new DeliveryResult.Retry(
                        "e10", "not sent: an earlier event to this FIFO queue failed"),
                results.get(10));
        assertEquals("e24", results.get(24).messageId());
    }

    @Test
    void onAFifoQueueACallHoldsOneEventPerUser() {
        List<OutboxMessage> batch =
                List.of(
                        message("a1", "alice"),
                        message("b1", "bob"),
                        message("a2", "alice"),
                        message("c1", "carol"),
                        message("a3", "alice"));

        List<List<String>> fifo =
                SqsTransport.chunks(batch, true).stream()
                        .map(c -> c.stream().map(OutboxMessage::id).toList())
                        .toList();
        List<List<String>> standard =
                SqsTransport.chunks(batch, false).stream()
                        .map(c -> c.stream().map(OutboxMessage::id).toList())
                        .toList();

        assertEquals(List.of(List.of("a1", "b1"), List.of("a2", "c1"), List.of("a3")), fifo);
        assertEquals(List.of(List.of("a1", "b1", "a2", "c1", "a3")), standard);
        assertEquals(3, SqsTransport.chunks(messages(25), true).size());
    }

    @Test
    void onAFifoQueueAUsersNextEventWaitsWhenItsEarlierOneIsRefused() {
        when(client.sendMessageBatch(any(SendMessageBatchRequest.class)))
                .thenAnswer(
                        i -> {
                            SendMessageBatchRequest request = i.getArgument(0);
                            return SendMessageBatchResponse.builder()
                                    .failed(
                                            BatchResultErrorEntry.builder()
                                                    .id("m0")
                                                    .code("InternalError")
                                                    .senderFault(false)
                                                    .build())
                                    .successful(
                                            request.entries().stream()
                                                    .skip(1)
                                                    .map(
                                                            e ->
                                                                    SendMessageBatchResultEntry
                                                                            .builder()
                                                                            .id(e.id())
                                                                            .messageId("x")
                                                                            .build())
                                                    .toList())
                                    .build();
                        });

        List<DeliveryResult> results =
                transport.send(
                        settings(QUEUE + ".fifo"),
                        List.of(
                                message("a1", "alice"),
                                message("b1", "bob"),
                                message("a2", "alice")),
                        DEADLINE);

        verify(client, times(1)).sendMessageBatch(any(SendMessageBatchRequest.class));
        assertEquals(
                new DeliveryResult.Retry("a1", "SQS refused the message: InternalError"),
                results.get(0));
        assertEquals(new DeliveryResult.Delivered("b1"), results.get(1));
        assertEquals(
                new DeliveryResult.Retry(
                        "a2", "not sent: an earlier event to this FIFO queue failed"),
                results.get(2));
    }

    @Test
    void onAFifoQueueALastChunkRetryNeedsNoWaiting() {
        when(client.sendMessageBatch(any(SendMessageBatchRequest.class)))
                .thenAnswer(i -> allAccepted(i.getArgument(0)))
                .thenThrow(sqsError(503, "ServiceUnavailable"));

        List<DeliveryResult> results =
                transport.send(settings(QUEUE + ".fifo"), messages(20), DEADLINE);

        assertEquals(20, results.size());
        assertEquals(
                new DeliveryResult.Retry("e19", "SQS 503 ServiceUnavailable"), results.get(19));
    }

    @Test
    void onAStandardQueueLaterChunksStillGo() {
        when(client.sendMessageBatch(any(SendMessageBatchRequest.class)))
                .thenThrow(sqsError(503, "ServiceUnavailable"))
                .thenAnswer(i -> allAccepted(i.getArgument(0)));

        List<DeliveryResult> results = transport.send(settings(QUEUE), messages(15), DEADLINE);

        verify(client, times(2)).sendMessageBatch(any(SendMessageBatchRequest.class));
        assertInstanceOf(DeliveryResult.Retry.class, results.get(9));
        assertInstanceOf(DeliveryResult.Delivered.class, results.get(10));
    }

    @Test
    void retriesEverythingOnInvalidSettingsOrNoClient() {
        List<DeliveryResult> invalid =
                transport.send(
                        settings("https://example.com/123456789012/q"), messages(2), DEADLINE);

        assertEquals(2, invalid.size());
        DeliveryResult.Retry retry = assertInstanceOf(DeliveryResult.Retry.class, invalid.get(0));
        assertTrue(retry.reason().startsWith("invalid settings: "), retry.reason());
        verify(client, never()).sendMessageBatch(any(SendMessageBatchRequest.class));

        SqsTransport broken =
                new SqsTransport(
                        SqsPolicy.from(new OperatorPolicy(Map.of())),
                        new SqsClients() {
                            @Override
                            public SqsClient client(String region) {
                                throw SdkClientException.create("no region");
                            }

                            @Override
                            public void close() {}
                        },
                        () -> NOW);
        assertEquals(
                List.of(new DeliveryResult.Retry("e0", "no SQS client: SdkClientException")),
                broken.send(settings(QUEUE), messages(1), DEADLINE));
        broken.close();
    }
}
