package io.github.apacheborys.keycloak.events.transport.sqs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.apacheborys.keycloak.events.transport.InvalidSettingsException;
import io.github.apacheborys.keycloak.events.transport.OperatorPolicy;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class SqsQueueTest {

    private static final String URL =
            "https://sqs.eu-west-1.amazonaws.com/123456789012/keycloak-events";
    private static final SqsPolicy ANY = policy(Map.of());

    private static SqsPolicy policy(Map<String, String> options) {
        return SqsPolicy.from(new OperatorPolicy(options));
    }

    private static SqsQueue parse(String url, String region, SqsPolicy policy)
            throws InvalidSettingsException {
        return SqsQueue.parse(Optional.ofNullable(url), Optional.ofNullable(region), policy);
    }

    @Test
    void parsesAnAwsQueueUrl() throws InvalidSettingsException {
        SqsQueue queue = parse(URL, "eu-west-1", ANY);

        assertEquals(URL, queue.url());
        assertEquals("eu-west-1", queue.region());
        assertEquals("123456789012", queue.accountId());
        assertFalse(queue.fifo());
    }

    @Test
    void recognisesFifoQueuesAndChinaHosts() throws InvalidSettingsException {
        assertTrue(parse(URL + ".fifo", "eu-west-1", ANY).fifo());
        assertEquals(
                "cn-north-1",
                parse("https://sqs.cn-north-1.amazonaws.com.cn/123456789012/q", "cn-north-1", ANY)
                        .region());
        assertEquals(
                "us-gov-west-1",
                parse(
                                "https://sqs.us-gov-west-1.amazonaws.com/123456789012/q",
                                "us-gov-west-1",
                                ANY)
                        .region());
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "|eu-west-1|aws-sqs.queueUrl: is required",
                URL + "||aws-sqs.region: is required",
                URL + "|EU-WEST-1|is not an AWS region",
                URL + "|us-east-1|does not match the queue URL",
                "http://sqs.eu-west-1.amazonaws.com/123456789012/q|eu-west-1|must be https://sqs",
                "https://sqs.eu-west-1.amazonaws.com:8443/123456789012/q|eu-west-1|must be"
                        + " https://sqs",
                "https://sqs.eu-west-1.example.com/123456789012/q|eu-west-1|must be https://sqs",
                "https://sqs.eu-west-1.amazonaws.com/12345/q|eu-west-1|12-digit account id",
                "https://sqs.eu-west-1.amazonaws.com/123456789012/q/extra|eu-west-1|12-digit"
                        + " account id",
                "https://sqs.eu-west-1.amazonaws.com/123456789012/bad.name|eu-west-1|12-digit"
                        + " account id",
                "https://sqs.eu-west-1.amazonaws.com/123456789012/q?x=1|eu-west-1|is not a queue"
                        + " URL",
                "https://sqs.eu-west-1.amazonaws.com/123456789012/q#f|eu-west-1|is not a queue URL",
                "/123456789012/q|eu-west-1|is not a queue URL",
                "https://sqs eu/123456789012/q|eu-west-1|is not a URL",
            })
    void refusesMalformedSettings(String url, String region, String message) {
        InvalidSettingsException e =
                assertThrows(InvalidSettingsException.class, () -> parse(url, region, ANY));

        assertTrue(e.getMessage().contains(message), e.getMessage());
    }

    @Test
    void knowsWhatARegionLooksLike() {
        for (String ok :
                new String[] {"eu-west-1", "us-gov-west-1", "ap-southeast-12", "il-central-1"}) {
            assertTrue(SqsQueue.isRegion(ok), ok);
        }
        for (String bad :
                new String[] {
                    "e-west-1",
                    "eu-west-123",
                    "eu-west-",
                    "eu-west-x",
                    "eu-1",
                    "eu-a-b-c-1",
                    "eu-WEST-1",
                    "eu--1",
                    "euw-west-1",
                    "eu-abcdefghijklmnopq-1"
                }) {
            assertFalse(SqsQueue.isRegion(bad), bad);
        }
    }

    @Test
    void refusesHostsThatOnlyLookLikeAws() {
        for (String host :
                new String[] {
                    "sqs.eu-west-x.amazonaws.com",
                    "sqs.amazonaws.com",
                    "xsqs.eu-west-1.amazonaws.com"
                }) {
            assertThrows(
                    InvalidSettingsException.class,
                    () -> parse("https://" + host + "/123456789012/q", "eu-west-1", ANY),
                    host);
        }
    }

    @Test
    void appliesTheAllowedAccountsAndRegions() throws InvalidSettingsException {
        SqsPolicy limited =
                policy(
                        Map.of(
                                "allowed-accounts",
                                "111111111111, 123456789012",
                                "allowed-regions",
                                "EU-WEST-1"));

        assertEquals("123456789012", parse(URL, "eu-west-1", limited).accountId());
        assertTrue(
                assertThrows(
                                InvalidSettingsException.class,
                                () ->
                                        parse(
                                                URL.replace("123456789012", "999999999999"),
                                                "eu-west-1",
                                                limited))
                        .getMessage()
                        .contains("account"));
        assertTrue(
                assertThrows(
                                InvalidSettingsException.class,
                                () ->
                                        parse(
                                                "https://sqs.us-east-1.amazonaws.com/123456789012/q",
                                                "us-east-1",
                                                limited))
                        .getMessage()
                        .contains("region the server's operator does not allow"));
    }

    @Test
    void withAnEndpointOverrideTheQueueMustUseIt() throws InvalidSettingsException {
        SqsPolicy local = policy(Map.of("endpoint-override", "http://elasticmq:9324"));

        SqsQueue queue =
                parse("http://elasticmq:9324/000000000000/events.fifo", "eu-west-1", local);
        assertTrue(queue.fifo());
        assertEquals("000000000000", queue.accountId());
        assertEquals(
                "000000000000",
                parse(
                                "https://mq.test/000000000000/q",
                                "eu-west-1",
                                policy(Map.of("endpoint-override", "https://mq.test:443")))
                        .accountId());

        for (String other :
                new String[] {
                    URL,
                    "http://elasticmq:9325/000000000000/q",
                    "https://elasticmq:9324/000000000000/q",
                    "http://other:9324/000000000000/q"
                }) {
            assertThrows(
                    InvalidSettingsException.class, () -> parse(other, "eu-west-1", local), other);
        }
    }
}
