package io.github.apacheborys.keycloak.events.transport.pubsub;

import io.github.apacheborys.keycloak.events.transport.DeliveryTransport;
import io.github.apacheborys.keycloak.events.transport.DeliveryTransportFactory;
import io.github.apacheborys.keycloak.events.transport.InvalidSettingsException;
import io.github.apacheborys.keycloak.events.transport.OperatorPolicy;
import io.github.apacheborys.keycloak.events.transport.RealmDeliverySettings;
import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.keycloak.Config;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.KeycloakSessionFactory;
import org.keycloak.provider.ProviderConfigProperty;
import org.keycloak.provider.ProviderConfigurationBuilder;

/**
 * The {@code gcp-pubsub} transport (TDD-004 §4.4): realm fields {@code gcp-pubsub.topic} and {@code
 * gcp-pubsub.ordering}; operator options {@code allowed-projects} and {@code endpoint-override}.
 */
public final class PubSubTransportFactory implements DeliveryTransportFactory {

    public static final String ID = "gcp-pubsub";
    static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(2);

    private final Supplier<PubSubTokens> tokensFactory;
    private final HttpClient http;
    private volatile PubSubPolicy policy = PubSubPolicy.from(new OperatorPolicy(Map.of()));
    private volatile PubSubTokens tokens;

    public PubSubTransportFactory() {
        this(
                PubSubTokens::system,
                HttpClient.newBuilder()
                        .connectTimeout(CONNECT_TIMEOUT)
                        .followRedirects(HttpClient.Redirect.NEVER)
                        .build());
    }

    PubSubTransportFactory(Supplier<PubSubTokens> tokensFactory, HttpClient http) {
        this.tokensFactory = tokensFactory;
        this.http = http;
    }

    @Override
    public String getId() {
        return ID;
    }

    @Override
    public void init(Config.Scope config) {
        Map<String, String> options = new HashMap<>();
        for (ProviderConfigProperty option : getConfigMetadata()) {
            String value = config.get(option.getName());
            if (value != null) {
                options.put(option.getName(), value);
            }
        }
        policy = PubSubPolicy.from(new OperatorPolicy(options));
    }

    @Override
    public void postInit(KeycloakSessionFactory factory) {
        // Credentials are looked up at the first publish.
    }

    @Override
    public DeliveryTransport create(KeycloakSession session) {
        return new PubSubTransport(policy, http, tokens(), Instant::now);
    }

    private PubSubTokens tokens() {
        PubSubTokens current = tokens;
        if (current == null) {
            synchronized (this) {
                if (tokens == null) {
                    tokens = tokensFactory.get();
                }
                current = tokens;
            }
        }
        return current;
    }

    @Override
    public void close() {
        synchronized (this) {
            if (tokens != null) {
                tokens.close();
                tokens = null;
            }
        }
    }

    @Override
    public List<ProviderConfigProperty> realmSettings() {
        return List.of(
                new ProviderConfigProperty(
                        PubSubTopic.TOPIC,
                        "Pub/Sub topic",
                        "projects/<project>/topics/<topic>. Keycloak needs roles/pubsub.publisher"
                            + " on it; credentials come from the server's environment, never from"
                            + " here.",
                        ProviderConfigProperty.STRING_TYPE,
                        null),
                new ProviderConfigProperty(
                        PubSubTopic.ORDERING,
                        "Order per user",
                        "Publish with the user id as ordering key, so a subscription with message"
                                + " ordering gets each user's events in order.",
                        ProviderConfigProperty.BOOLEAN_TYPE,
                        "false"));
    }

    @Override
    public void validate(RealmDeliverySettings settings, OperatorPolicy policy)
            throws InvalidSettingsException {
        PubSubPolicy pubsub;
        try {
            pubsub = PubSubPolicy.from(policy);
        } catch (IllegalArgumentException e) {
            throw new InvalidSettingsException(
                    PubSubTopic.TOPIC, "the server's Pub/Sub options are invalid");
        }
        PubSubTopic.parse(
                settings.value(PubSubTopic.TOPIC), settings.value(PubSubTopic.ORDERING), pubsub);
    }

    @Override
    public List<ProviderConfigProperty> getConfigMetadata() {
        return ProviderConfigurationBuilder.create()
                .property()
                .name(PubSubPolicy.ALLOWED_PROJECTS)
                .type(ProviderConfigProperty.STRING_TYPE)
                .helpText("Comma-separated project ids a topic may belong to; empty allows any.")
                .add()
                .property()
                .name(PubSubPolicy.ENDPOINT_OVERRIDE)
                .type(ProviderConfigProperty.STRING_TYPE)
                .helpText(
                        "A Pub/Sub endpoint other than https://pubsub.googleapis.com, such as the"
                                + " emulator for tests. Tokens are sent only over https.")
                .add()
                .build();
    }
}
