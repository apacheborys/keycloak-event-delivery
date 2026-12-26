package io.github.apacheborys.keycloak.events.recording;

import io.github.apacheborys.keycloak.events.dispatch.OutboxEntity;
import java.util.List;
import org.keycloak.Config;
import org.keycloak.connections.jpa.entityprovider.JpaEntityProvider;
import org.keycloak.connections.jpa.entityprovider.JpaEntityProviderFactory;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.KeycloakSessionFactory;

/**
 * Hands Keycloak the outbox changelog, which creates {@code EVD_OUTBOX} at start (TDD-004 §4.2),
 * and the entity the dispatcher reads it through. Rows are written with native SQL.
 */
public class OutboxSchema implements JpaEntityProvider, JpaEntityProviderFactory {

    static final String ID = "event-delivery";

    // Required on 26.0; deprecated for removal on 26.8.
    @Override
    @SuppressWarnings({"deprecation", "removal"})
    public List<Class<?>> getEntities() {
        return List.of(OutboxEntity.class);
    }

    @Override
    public String getChangelogLocation() {
        return "META-INF/event-delivery-changelog.xml";
    }

    @Override
    public String getFactoryId() {
        return ID;
    }

    @Override
    public JpaEntityProvider create(KeycloakSession session) {
        return this;
    }

    @Override
    public void init(Config.Scope config) {
        // No options.
    }

    @Override
    public void postInit(KeycloakSessionFactory factory) {
        // Nothing to start.
    }

    @Override
    public String getId() {
        return ID;
    }

    @Override
    public void close() {
        // Nothing to release.
    }
}
