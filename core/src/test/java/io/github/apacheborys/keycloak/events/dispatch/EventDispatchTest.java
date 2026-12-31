package io.github.apacheborys.keycloak.events.dispatch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.apacheborys.keycloak.events.settings.EventDeliveryTab;
import io.github.apacheborys.keycloak.events.settings.Transports;
import io.github.apacheborys.keycloak.events.transport.DeliveryTransport;
import io.github.apacheborys.keycloak.events.transport.DeliveryTransportFactory;
import jakarta.persistence.EntityManager;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.keycloak.Config;
import org.keycloak.component.ComponentModel;
import org.keycloak.connections.jpa.JpaConnectionProvider;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.KeycloakSessionFactory;
import org.keycloak.models.RealmModel;
import org.keycloak.models.RealmProvider;
import org.keycloak.services.ui.extend.UiTabProvider;

class EventDispatchTest {

    @Test
    void namesTheNodeWithinTheColumn() {
        String a = EventDispatch.nodeName();
        assertTrue(a.length() <= 64);
        assertFalse(a.equals(EventDispatch.nodeName()), "unique per start");
    }

    private static RealmModel realm(RealmProvider realms, String id, Map<String, String> config) {
        RealmModel realm = mock(RealmModel.class);
        when(realm.getId()).thenReturn(id);
        when(realm.getName()).thenReturn(id + "-name");
        ComponentModel c = new ComponentModel();
        c.setId("c-" + id);
        c.setProviderId(EventDeliveryTab.ID);
        config.forEach(c::put);
        c.setParentId(id);
        when(realm.getComponentsStream(id, UiTabProvider.class.getName()))
                .thenAnswer(i -> Stream.of(c));
        when(realm.getComponent("c-" + id)).thenReturn(c);
        when(realms.getRealm(id)).thenReturn(realm);
        return realm;
    }

    @Test
    void findsTargetsOfRealmsWithDeliveryOn() {
        KeycloakSession session = mock(KeycloakSession.class);
        RealmProvider realms = mock(RealmProvider.class);
        when(session.realms()).thenReturn(realms);
        realm(realms, "on", Map.of("enabled", "true", "transport", "probe"));
        realm(realms, "off", Map.of("enabled", "false", "transport", "probe"));
        realm(realms, "missing", Map.of("enabled", "true", "transport", "sqs"));
        DeliveryTransportFactory probe = mock(DeliveryTransportFactory.class);
        when(probe.getId()).thenReturn("probe");
        KeycloakSessionFactory sessionFactory = mock(KeycloakSessionFactory.class);
        when(sessionFactory.getProviderFactoriesStream(DeliveryTransport.class))
                .thenAnswer(i -> Stream.of(probe));
        Config.ConfigProvider provider = mock(Config.ConfigProvider.class);
        when(provider.scope("event-delivery-transport", "probe"))
                .thenReturn(mock(Config.Scope.class));
        Config.init(provider);
        var owner =
                new EventDispatch.KeycloakTransactions(
                        sessionFactory, Transports.load(sessionFactory));
        var work = new EventDispatch.SessionWork(session, owner);

        Map<String, Dispatcher.Target> targets =
                work.targets(
                        List.of(
                                new OutboxStore.Lane("on", "c-on"),
                                new OutboxStore.Lane("off", "c-off"),
                                new OutboxStore.Lane("missing", "c-missing"),
                                new OutboxStore.Lane("on", "gone"),
                                new OutboxStore.Lane("deleted", "c-deleted")));
        assertEquals(List.of("c-on"), List.copyOf(targets.keySet()));
        TransportTarget target = (TransportTarget) targets.get("c-on");
        assertEquals("on-name", target.realmName());
        assertEquals("default", target.destinationName(), "the tab of 0.2");
        assertSame(probe, target.factory());
        assertEquals("probe", target.settings().transport());

        assertTrue(work.realmExists("on"));
        assertFalse(work.realmExists("deleted"));
        assertEquals("on-name", work.realmName("on"));
        assertEquals("deleted", work.realmName("deleted"));
        assertTrue(work.destinationExists(new OutboxStore.Lane("on", "c-on")));
        assertFalse(work.destinationExists(new OutboxStore.Lane("on", "gone")));
        assertFalse(work.destinationExists(new OutboxStore.Lane("deleted", "c-deleted")));
        assertEquals("default", work.destinationName(new OutboxStore.Lane("on", "c-on")));
        assertEquals("gone", work.destinationName(new OutboxStore.Lane("on", "gone")));

        JpaConnectionProvider jpa = mock(JpaConnectionProvider.class);
        EntityManager em = mock(EntityManager.class);
        when(session.getProvider(JpaConnectionProvider.class)).thenReturn(jpa);
        when(jpa.getEntityManager()).thenReturn(em);
        assertSame(em, work.em());
    }
}
