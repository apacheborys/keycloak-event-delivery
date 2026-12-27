package io.github.apacheborys.keycloak.events.transport.sqs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.apacheborys.keycloak.events.transport.OperatorPolicy;
import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class SqsPolicyTest {

    @Test
    void readsListsAndTheOverride() {
        SqsPolicy policy =
                SqsPolicy.from(
                        new OperatorPolicy(
                                Map.of(
                                        "allowed-accounts", " 1 ,,2 ",
                                        "allowed-regions", "EU-West-1",
                                        "endpoint-override", " http://elasticmq:9324 ")));

        assertEquals(List.of("1", "2"), policy.allowedAccounts());
        assertEquals(List.of("eu-west-1"), policy.allowedRegions());
        assertEquals(Optional.of(URI.create("http://elasticmq:9324")), policy.endpointOverride());
    }

    @Test
    void defaultsAllowAnythingWithoutOverride() {
        SqsPolicy policy = SqsPolicy.from(new OperatorPolicy(Map.of("allowed-accounts", " ")));

        assertTrue(policy.allowedAccounts().isEmpty());
        assertTrue(policy.allowedRegions().isEmpty());
        assertTrue(policy.endpointOverride().isEmpty());
    }

    @Test
    void refusesAnOverrideThatIsNotAnHttpUrl() {
        for (String value :
                new String[] {"ftp://mq:21", "elasticmq:9324", "http://", "http://bad host"}) {
            assertThrows(
                    IllegalArgumentException.class,
                    () -> SqsPolicy.from(new OperatorPolicy(Map.of("endpoint-override", value))),
                    value);
        }
    }
}
