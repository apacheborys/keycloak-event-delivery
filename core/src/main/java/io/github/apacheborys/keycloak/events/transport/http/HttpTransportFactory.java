package io.github.apacheborys.keycloak.events.transport.http;

import io.github.apacheborys.keycloak.events.transport.DeliveryTransport;
import io.github.apacheborys.keycloak.events.transport.DeliveryTransportFactory;
import io.github.apacheborys.keycloak.events.transport.InvalidSettingsException;
import io.github.apacheborys.keycloak.events.transport.OperatorPolicy;
import io.github.apacheborys.keycloak.events.transport.RealmDeliverySettings;
import java.net.InetAddress;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.keycloak.Config;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.KeycloakSessionFactory;
import org.keycloak.provider.ProviderConfigProperty;
import org.keycloak.provider.ProviderConfigurationBuilder;
import org.keycloak.vault.VaultStringSecret;

/**
 * The {@code http} transport (TDD-004 §4.4): realm fields {@code http.url} and {@code http.secret};
 * operator options {@code allowed-hosts}, {@code allow-private-addresses} and {@code
 * require-https}.
 */
public final class HttpTransportFactory implements DeliveryTransportFactory {

    public static final String ID = "http";
    static final String SECRET = "http.secret";
    private static final int MIN_SECRET_LENGTH = 16;

    private final Endpoint.Resolver resolver;
    private final WebhookClient client;
    private volatile HttpPolicy policy = HttpPolicy.from(new OperatorPolicy(Map.of()));

    public HttpTransportFactory() {
        this(InetAddress::getAllByName, WebhookClient.system());
    }

    HttpTransportFactory(Endpoint.Resolver resolver, WebhookClient client) {
        this.resolver = resolver;
        this.client = client;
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
        policy = HttpPolicy.from(new OperatorPolicy(options));
    }

    @Override
    public void postInit(KeycloakSessionFactory factory) {
        // Nothing to prepare.
    }

    @Override
    public DeliveryTransport create(KeycloakSession session) {
        return new HttpTransport(
                policy,
                resolver,
                client,
                stored -> {
                    try (VaultStringSecret secret = session.vault().getStringSecret(stored)) {
                        return secret.get();
                    }
                },
                Instant::now);
    }

    @Override
    public void close() {
        // Nothing to release.
    }

    @Override
    public List<ProviderConfigProperty> realmSettings() {
        ProviderConfigProperty url =
                new ProviderConfigProperty(
                        Endpoint.URL,
                        "Webhook URL",
                        "Where events are posted, for example"
                            + " https://app.example.com/keycloak/events. The server's operator may"
                            + " limit hosts and addresses.",
                        ProviderConfigProperty.STRING_TYPE,
                        null);
        ProviderConfigProperty secret =
                new ProviderConfigProperty(
                        SECRET,
                        "Webhook secret",
                        "Signs each request (X-Keycloak-Signature). At least "
                                + MIN_SECRET_LENGTH
                                + " characters, or a vault reference such as"
                                + " ${vault.events-secret}.",
                        ProviderConfigProperty.PASSWORD,
                        null);
        secret.setSecret(true);
        return List.of(url, secret);
    }

    @Override
    public void validate(RealmDeliverySettings settings, OperatorPolicy policy)
            throws InvalidSettingsException {
        Optional<String> url = settings.value(Endpoint.URL);
        if (url.isEmpty()) {
            throw new InvalidSettingsException(Endpoint.URL, "is required");
        }
        Endpoint.parse(url.get(), HttpPolicy.from(policy), resolver);
        String secret = settings.value(SECRET).orElse("");
        boolean vault = secret.startsWith("${vault.") && secret.endsWith("}");
        if (!vault && secret.length() < MIN_SECRET_LENGTH) {
            throw new InvalidSettingsException(
                    SECRET,
                    "must have at least "
                            + MIN_SECRET_LENGTH
                            + " characters, or be a vault reference");
        }
    }

    @Override
    public List<ProviderConfigProperty> getConfigMetadata() {
        return ProviderConfigurationBuilder.create()
                .property()
                .name(HttpPolicy.ALLOWED_HOSTS)
                .type(ProviderConfigProperty.STRING_TYPE)
                .helpText(
                        "Comma-separated host names a webhook URL may use, exact or *.suffix;"
                                + " empty allows any host.")
                .add()
                .property()
                .name(HttpPolicy.ALLOW_PRIVATE_ADDRESSES)
                .type(ProviderConfigProperty.BOOLEAN_TYPE)
                .defaultValue(false)
                .helpText(
                        "Allow loopback, private, link-local and other non-public addresses."
                                + " Off by default.")
                .add()
                .property()
                .name(HttpPolicy.REQUIRE_HTTPS)
                .type(ProviderConfigProperty.BOOLEAN_TYPE)
                .defaultValue(true)
                .helpText("Refuse http:// webhook URLs. On by default.")
                .add()
                .build();
    }
}
