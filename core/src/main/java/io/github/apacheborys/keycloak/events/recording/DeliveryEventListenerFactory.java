package io.github.apacheborys.keycloak.events.recording;

import io.github.apacheborys.keycloak.events.settings.EventDeliveryTab;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Locale;
import org.jboss.logging.Logger;
import org.keycloak.Config;
import org.keycloak.connections.jpa.JpaConnectionProvider;
import org.keycloak.connections.jpa.JpaConnectionProviderFactory;
import org.keycloak.events.EventListenerProvider;
import org.keycloak.events.EventListenerProviderFactory;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.KeycloakSessionFactory;
import org.keycloak.models.utils.KeycloakModelUtils;
import org.keycloak.provider.ProviderConfigProperty;
import org.keycloak.provider.ProviderConfigurationBuilder;

/**
 * Registers the listener as {@code event-delivery}. Option: {@code outbox-timeout-ms} (default
 * 200), the statement and lock timeout of the outbox insert.
 */
public class DeliveryEventListenerFactory implements EventListenerProviderFactory {

    static final String TIMEOUT_OPTION = "outbox-timeout-ms";
    static final int DEFAULT_TIMEOUT_MS = 200;

    private static final Logger LOG = Logger.getLogger(DeliveryEventListenerFactory.class);

    private volatile int timeoutMs = DEFAULT_TIMEOUT_MS;
    private volatile OutboxWriter writer;

    @Override
    public String getId() {
        return EventDeliveryTab.LISTENER_ID;
    }

    /**
     * Called for every realm on Keycloak 26.8 and later; realms without delivery on return at once.
     * Older versions do not have this method, and the settings tab adds the listener to the realm.
     */
    public boolean isGlobal() {
        return true;
    }

    @Override
    public void init(Config.Scope config) {
        timeoutMs = timeout(config.getInt(TIMEOUT_OPTION, DEFAULT_TIMEOUT_MS));
    }

    static int timeout(int value) {
        if (value <= 0) {
            throw new IllegalArgumentException(TIMEOUT_OPTION + " must be positive, got " + value);
        }
        return value;
    }

    @Override
    public void postInit(KeycloakSessionFactory factory) {
        boolean postgres = isPostgres(factory);
        writer =
                new OutboxWriter(
                        job -> KeycloakModelUtils.runJobInTransaction(factory, job::accept),
                        timeoutMs,
                        postgres,
                        new RecordingMetrics());
        LOG.infof("Event delivery recording ready (outbox timeout %d ms)", timeoutMs);
    }

    /** Whether the database is PostgreSQL, read once from a connection's metadata. */
    static boolean isPostgres(KeycloakSessionFactory factory) {
        if (!(factory.getProviderFactory(JpaConnectionProvider.class)
                instanceof JpaConnectionProviderFactory jpa)) {
            return false;
        }
        try (Connection connection = jpa.getConnection()) {
            return connection
                    .getMetaData()
                    .getDatabaseProductName()
                    .toLowerCase(Locale.ROOT)
                    .contains("postgres");
        } catch (SQLException | RuntimeException e) {
            LOG.warnf("Database not identified, so the JPA query timeout applies: %s", e);
            return false;
        }
    }

    @Override
    public EventListenerProvider create(KeycloakSession session) {
        return new DeliveryEventListener(session, writer);
    }

    @Override
    public List<ProviderConfigProperty> getConfigMetadata() {
        return ProviderConfigurationBuilder.create()
                .property()
                .name(TIMEOUT_OPTION)
                .type(ProviderConfigProperty.STRING_TYPE)
                .defaultValue(DEFAULT_TIMEOUT_MS)
                .helpText("Statement and lock timeout of the outbox insert, in milliseconds.")
                .add()
                .build();
    }

    @Override
    public void close() {
        // Nothing to release.
    }
}
