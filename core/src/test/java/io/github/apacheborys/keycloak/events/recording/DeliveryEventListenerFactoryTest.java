package io.github.apacheborys.keycloak.events.recording;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.keycloak.Config;
import org.keycloak.connections.jpa.JpaConnectionProvider;
import org.keycloak.connections.jpa.JpaConnectionProviderFactory;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.KeycloakSessionFactory;
import org.keycloak.provider.ProviderFactory;

class DeliveryEventListenerFactoryTest {

    private final DeliveryEventListenerFactory factory = new DeliveryEventListenerFactory();

    private static KeycloakSessionFactory database(String product) throws SQLException {
        KeycloakSessionFactory sessionFactory = mock(KeycloakSessionFactory.class);
        JpaConnectionProviderFactory jpa = mock(JpaConnectionProviderFactory.class);
        Connection connection = mock(Connection.class);
        DatabaseMetaData meta = mock(DatabaseMetaData.class);
        when(sessionFactory.getProviderFactory(JpaConnectionProvider.class)).thenAnswer(i -> jpa);
        when(jpa.getConnection()).thenReturn(connection);
        when(connection.getMetaData()).thenReturn(meta);
        when(meta.getDatabaseProductName()).thenReturn(product);
        return sessionFactory;
    }

    @Test
    void isTheGlobalEventDeliveryListener() {
        assertEquals("event-delivery", factory.getId());
        assertTrue(factory.isGlobal());
        assertEquals("outbox-timeout-ms", factory.getConfigMetadata().get(0).getName());
        assertEquals(9, factory.getConfigMetadata().size());
        factory.close();
    }

    @Test
    void readsAPositiveTimeout() {
        Config.Scope scope = mock(Config.Scope.class);
        when(scope.getLong(
                        org.mockito.ArgumentMatchers.anyString(),
                        org.mockito.ArgumentMatchers.anyLong()))
                .thenAnswer(i -> i.getArgument(1));
        when(scope.getInt(
                        org.mockito.ArgumentMatchers.anyString(),
                        org.mockito.ArgumentMatchers.anyInt()))
                .thenAnswer(i -> i.getArgument(1));
        when(scope.getInt("outbox-timeout-ms", 200)).thenReturn(150);
        factory.init(scope);
        assertEquals(200, DeliveryEventListenerFactory.timeout(200));
        assertThrows(IllegalArgumentException.class, () -> DeliveryEventListenerFactory.timeout(0));
    }

    @Test
    void identifiesPostgres() throws SQLException {
        assertEquals(
                Optional.of(true),
                DeliveryEventListenerFactory.identifyPostgres(database("PostgreSQL")));
        assertEquals(
                Optional.of(false),
                DeliveryEventListenerFactory.identifyPostgres(database("MySQL")));
    }

    @Test
    void saysNothingWhileTheDatabaseIsNotReady() throws SQLException {
        KeycloakSessionFactory broken = database("x");
        JpaConnectionProviderFactory jpa =
                (JpaConnectionProviderFactory)
                        broken.getProviderFactory(JpaConnectionProvider.class);
        when(jpa.getConnection()).thenThrow(new IllegalStateException("no pool"));
        assertEquals(Optional.empty(), DeliveryEventListenerFactory.identifyPostgres(broken));
        KeycloakSessionFactory other = mock(KeycloakSessionFactory.class);
        ProviderFactory<?> notJpa = mock(ProviderFactory.class);
        when(other.getProviderFactory(JpaConnectionProvider.class)).thenAnswer(i -> notJpa);
        assertEquals(Optional.of(false), DeliveryEventListenerFactory.identifyPostgres(other));
    }

    @Test
    void createsListenersAfterPostInit() throws SQLException {
        factory.startRecording(database("PostgreSQL"));
        assertInstanceOf(
                DeliveryEventListener.class,
                factory.create(mock(KeycloakSession.class, withSettings())));
    }
}
