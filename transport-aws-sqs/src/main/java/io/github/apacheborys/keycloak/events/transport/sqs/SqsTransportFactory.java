package io.github.apacheborys.keycloak.events.transport.sqs;

import io.github.apacheborys.keycloak.events.transport.DeliveryTransport;
import io.github.apacheborys.keycloak.events.transport.DeliveryTransportFactory;
import io.github.apacheborys.keycloak.events.transport.InvalidSettingsException;
import io.github.apacheborys.keycloak.events.transport.OperatorPolicy;
import io.github.apacheborys.keycloak.events.transport.RealmDeliverySettings;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.keycloak.Config;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.KeycloakSessionFactory;
import org.keycloak.provider.ProviderConfigProperty;
import org.keycloak.provider.ProviderConfigurationBuilder;

/**
 * The {@code aws-sqs} transport (TDD-004 §4.4): realm fields {@code aws-sqs.queueUrl} and {@code
 * aws-sqs.region}; operator options {@code allowed-accounts}, {@code allowed-regions} and {@code
 * endpoint-override}.
 */
public final class SqsTransportFactory implements DeliveryTransportFactory {

    public static final String ID = "aws-sqs";

    private final Function<SqsPolicy, SqsClients> clientsFor;
    private volatile SqsPolicy policy = SqsPolicy.from(new OperatorPolicy(Map.of()));
    private volatile SqsClients clients;

    public SqsTransportFactory() {
        this(p -> SqsClients.system(p.endpointOverride()));
    }

    SqsTransportFactory(Function<SqsPolicy, SqsClients> clientsFor) {
        this.clientsFor = clientsFor;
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
        policy = SqsPolicy.from(new OperatorPolicy(options));
    }

    @Override
    public void postInit(KeycloakSessionFactory factory) {
        // Clients are made on first use, per region.
    }

    @Override
    public DeliveryTransport create(KeycloakSession session) {
        return new SqsTransport(policy, clients(), Instant::now);
    }

    private SqsClients clients() {
        SqsClients current = clients;
        if (current == null) {
            synchronized (this) {
                if (clients == null) {
                    clients = clientsFor.apply(policy);
                }
                current = clients;
            }
        }
        return current;
    }

    @Override
    public void close() {
        synchronized (this) {
            if (clients != null) {
                clients.close();
                clients = null;
            }
        }
    }

    @Override
    public List<ProviderConfigProperty> realmSettings() {
        return List.of(
                new ProviderConfigProperty(
                        SqsQueue.QUEUE_URL,
                        "SQS queue URL",
                        "For example"
                            + " https://sqs.eu-west-1.amazonaws.com/123456789012/keycloak-events. A"
                            + " name ending in .fifo keeps each user's events in order. Keycloak"
                            + " needs sqs:SendMessage on it; credentials come from the server's"
                            + " environment, never from here.",
                        ProviderConfigProperty.STRING_TYPE,
                        null),
                new ProviderConfigProperty(
                        SqsQueue.REGION,
                        "SQS region",
                        "The queue's region, for example eu-west-1.",
                        ProviderConfigProperty.STRING_TYPE,
                        null));
    }

    @Override
    public void validate(RealmDeliverySettings settings, OperatorPolicy policy)
            throws InvalidSettingsException {
        SqsPolicy sqs;
        try {
            sqs = SqsPolicy.from(policy);
        } catch (IllegalArgumentException e) {
            throw new InvalidSettingsException(
                    SqsQueue.QUEUE_URL, "the server's SQS options are invalid");
        }
        SqsQueue.parse(settings.value(SqsQueue.QUEUE_URL), settings.value(SqsQueue.REGION), sqs);
    }

    @Override
    public List<ProviderConfigProperty> getConfigMetadata() {
        return ProviderConfigurationBuilder.create()
                .property()
                .name(SqsPolicy.ALLOWED_ACCOUNTS)
                .type(ProviderConfigProperty.STRING_TYPE)
                .helpText(
                        "Comma-separated AWS account ids a queue may belong to; empty allows any.")
                .add()
                .property()
                .name(SqsPolicy.ALLOWED_REGIONS)
                .type(ProviderConfigProperty.STRING_TYPE)
                .helpText("Comma-separated regions a queue may be in; empty allows any.")
                .add()
                .property()
                .name(SqsPolicy.ENDPOINT_OVERRIDE)
                .type(ProviderConfigProperty.STRING_TYPE)
                .helpText(
                        "An SQS-compatible endpoint, such as ElasticMQ, for tests. Queue URLs must"
                                + " then use it.")
                .add()
                .build();
    }
}
