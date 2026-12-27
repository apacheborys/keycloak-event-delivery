package io.github.apacheborys.keycloak.events.transport.pubsub;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.apacheborys.keycloak.events.transport.InvalidSettingsException;
import io.github.apacheborys.keycloak.events.transport.OperatorPolicy;
import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class PubSubTopicTest {

    private static final PubSubPolicy ANY = policy(Map.of());

    private static PubSubPolicy policy(Map<String, String> options) {
        return PubSubPolicy.from(new OperatorPolicy(options));
    }

    private static PubSubTopic parse(String topic, String ordering, PubSubPolicy policy)
            throws InvalidSettingsException {
        return PubSubTopic.parse(Optional.ofNullable(topic), Optional.ofNullable(ordering), policy);
    }

    @Test
    void parsesATopicName() throws InvalidSettingsException {
        PubSubTopic topic = parse(" projects/my-project-1/topics/Keycloak.events_1~+ ", null, ANY);

        assertEquals("my-project-1", topic.project());
        assertEquals("Keycloak.events_1~+", topic.topic());
        assertEquals("projects/my-project-1/topics/Keycloak.events_1~+", topic.name());
        assertFalse(topic.ordering());
        assertTrue(parse("projects/my-project/topics/kce", "true", ANY).ordering());
        assertFalse(parse("projects/my-project/topics/kce", " false ", ANY).ordering());
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "||gcp-pubsub.topic: is required",
                "' '||gcp-pubsub.topic: is required",
                "my-project/topics/kce||must be projects/",
                "projects/my-project/subscriptions/kc||must be projects/",
                "projects/my-project/topics/kce/x||must be projects/",
                "projects/short/topics/kce||project id",
                "projects/1project/topics/kce||project id",
                "projects/my-project-/topics/kce||project id",
                "projects/My-project/topics/kce||project id",
                "projects/my-project-that-is-far-too-long-1/topics/kce||project id",
                "projects/my-project/topics/k||the topic must",
                "projects/my-project/topics/goog-x||the topic must",
                "projects/my-project/topics/1kc||the topic must",
                "projects/my-project/topics/k%2Fc||the topic must",
                "projects/my-project/topics/k?c||the topic must",
                "projects/my-project/topics/kce|yes|gcp-pubsub.ordering: must be true or false",
            })
    void refusesMalformedSettings(String topic, String ordering, String message) {
        InvalidSettingsException e =
                assertThrows(InvalidSettingsException.class, () -> parse(topic, ordering, ANY));

        assertTrue(e.getMessage().contains(message), e.getMessage());
    }

    @Test
    void appliesTheAllowedProjects() throws InvalidSettingsException {
        PubSubPolicy limited = policy(Map.of("allowed-projects", "other-one, my-project"));

        assertEquals(
                "my-project", parse("projects/my-project/topics/kce", null, limited).project());
        assertTrue(
                assertThrows(
                                InvalidSettingsException.class,
                                () -> parse("projects/third-one/topics/kce", null, limited))
                        .getMessage()
                        .contains("does not allow"));
    }

    @Test
    void readsThePolicy() {
        assertEquals(PubSubPolicy.GOOGLE, ANY.endpoint());
        assertTrue(ANY.sendsTokens());
        assertTrue(ANY.allowedProjects().isEmpty());

        PubSubPolicy emulator = policy(Map.of("endpoint-override", " http://pubsub:8085/ "));
        assertEquals(URI.create("http://pubsub:8085"), emulator.endpoint());
        assertFalse(emulator.sendsTokens(), "no token over plain http");

        PubSubPolicy private_ =
                policy(Map.of("endpoint-override", "https://pubsub-x.p.googleapis.com"));
        assertTrue(private_.sendsTokens());
        assertEquals(List.of(), policy(Map.of("allowed-projects", " , ")).allowedProjects());
        assertEquals(PubSubPolicy.GOOGLE, policy(Map.of("endpoint-override", " ")).endpoint());

        for (String bad :
                new String[] {
                    "ftp://pubsub",
                    "pubsub:8085",
                    "http://",
                    "http://pubsub/v1",
                    "http://pubsub?x=1",
                    "http://u:p@pubsub",
                    "http://pubsub#f",
                    "http://bad host"
                }) {
            assertThrows(
                    IllegalArgumentException.class,
                    () -> policy(Map.of("endpoint-override", bad)),
                    bad);
        }
    }
}
