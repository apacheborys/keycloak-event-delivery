package io.github.apacheborys.keycloak.events.recording;

import io.github.apacheborys.keycloak.events.dispatch.DispatcherOptions;
import io.github.apacheborys.keycloak.events.dispatch.EventDispatch;
import io.github.apacheborys.keycloak.events.settings.EventDeliveryTab;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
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
 * Registers the listener as {@code event-delivery} and starts the dispatcher. Options: {@code
 * outbox-timeout-ms} (default 200), the statement and lock timeout of the outbox insert, and the
 * dispatcher's options ({@link DispatcherOptions}).
 */
public class DeliveryEventListenerFactory implements EventListenerProviderFactory {

    static final String TIMEOUT_OPTION = "outbox-timeout-ms";
    static final int DEFAULT_TIMEOUT_MS = 200;

    private static final Logger LOG = Logger.getLogger(DeliveryEventListenerFactory.class);

    private volatile int timeoutMs = DEFAULT_TIMEOUT_MS;
    private volatile DispatcherOptions dispatcherOptions = DispatcherOptions.DEFAULTS;
    private volatile OutboxWriter writer;
    private volatile EventDispatch dispatch;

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
        dispatcherOptions = DispatcherOptions.from(config);
    }

    static int timeout(int value) {
        if (value <= 0) {
            throw new IllegalArgumentException(TIMEOUT_OPTION + " must be positive, got " + value);
        }
        return value;
    }

    @Override
    public void postInit(KeycloakSessionFactory factory) {
        startRecording(factory);
        dispatch = EventDispatch.start(factory, dispatcherOptions);
    }

    void startRecording(KeycloakSessionFactory factory) {
        writer =
                new OutboxWriter(
                        job -> KeycloakModelUtils.runJobInTransaction(factory, job::accept),
                        timeoutMs,
                        new DatabaseCheck(() -> identifyPostgres(factory)),
                        new RecordingMetrics());
        LOG.infof("Event delivery recording ready (outbox timeout %d ms)", timeoutMs);
    }

    /**
     * Whether the database is PostgreSQL, from a connection's metadata; empty while the database
     * cannot be reached yet. On Keycloak 26.0 a fresh database is not ready at {@code postInit}, so
     * the check runs at the first write instead (TASK-060).
     */
    static Optional<Boolean> identifyPostgres(KeycloakSessionFactory factory) {
        if (!(factory.getProviderFactory(JpaConnectionProvider.class)
                instanceof JpaConnectionProviderFactory jpa)) {
            return Optional.of(false);
        }
        try (Connection connection = jpa.getConnection()) {
            return Optional.of(
                    connection
                            .getMetaData()
                            .getDatabaseProductName()
                            .toLowerCase(Locale.ROOT)
                            .contains("postgres"));
        } catch (SQLException | RuntimeException e) {
            LOG.debugf("Database not identified yet: %s", e);
            return Optional.empty();
        }
    }

    @Override
    public EventListenerProvider create(KeycloakSession session) {
        return new DeliveryEventListener(session, writer);
    }

    @Override
    public List<ProviderConfigProperty> getConfigMetadata() {
        List<ProviderConfigProperty> options = new ArrayList<>();
        options.addAll(
                ProviderConfigurationBuilder.create()
                        .property()
                        .name(TIMEOUT_OPTION)
                        .type(ProviderConfigProperty.STRING_TYPE)
                        .defaultValue(DEFAULT_TIMEOUT_MS)
                        .helpText(
                                "Statement and lock timeout of the outbox insert, in milliseconds.")
                        .add()
                        .build());
        options.addAll(DispatcherOptions.metadata());
        return options;
    }

    @Override
    public void close() {
        EventDispatch running = dispatch;
        if (running != null) {
            running.stop();
        }
    }
}
