package io.github.apacheborys.keycloak.events.settings;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.RETURNS_SELF;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.apacheborys.keycloak.events.transport.DeliveryTransportFactory;
import io.github.apacheborys.keycloak.events.transport.OperatorPolicy;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.keycloak.component.ComponentModel;
import org.keycloak.component.ComponentValidationException;
import org.keycloak.connections.jpa.JpaConnectionProvider;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RealmModel;
import org.keycloak.provider.ProviderConfigProperty;
import org.keycloak.services.ui.extend.UiPageProvider;
import org.keycloak.services.ui.extend.UiTabProvider;

class EventDestinationsPageTest {

    private final EventDestinationsPage page = new EventDestinationsPage(false);
    private final RealmModel realm = mock(RealmModel.class);

    @BeforeEach
    void setUp() {
        DeliveryTransportFactory http = TransportsTest.factory("http");
        when(http.realmSettings())
                .thenReturn(
                        List.of(
                                new ProviderConfigProperty(
                                        "http.url",
                                        "URL",
                                        null,
                                        ProviderConfigProperty.STRING_TYPE,
                                        null)));
        page.useTransports(new Transports(List.of(http), f -> new OperatorPolicy(Map.of())));
        when(realm.getId()).thenReturn("realm-id");
        when(realm.getName()).thenReturn("demo");
        when(realm.getEventsListenersStream()).thenAnswer(i -> Stream.of());
        pages();
        tab(null);
    }

    static ComponentModel destination(String id, String name, Map<String, String> config) {
        ComponentModel c = new ComponentModel();
        c.setId(id);
        c.setProviderId(EventDestinationsPage.ID);
        c.setProviderType(UiPageProvider.class.getName());
        c.setParentId("realm-id");
        if (name != null) {
            c.put(EventDestinationsPage.NAME, name);
        }
        config.forEach(c::put);
        return c;
    }

    private void pages(ComponentModel... components) {
        when(realm.getComponentsStream("realm-id", UiPageProvider.class.getName()))
                .thenAnswer(i -> Stream.of(components));
        for (ComponentModel c : components) {
            when(realm.getComponent(c.getId())).thenReturn(c);
        }
    }

    private void tab(ComponentModel tab) {
        when(realm.getComponentsStream("realm-id", UiTabProvider.class.getName()))
                .thenAnswer(i -> tab == null ? Stream.of() : Stream.of(tab));
        if (tab != null) {
            when(realm.getComponent(tab.getId())).thenReturn(tab);
        }
    }

    private void validate(ComponentModel model) {
        page.validateConfiguration(null, realm, model);
    }

    @Test
    void describesThePageWithTheNameFirst() {
        assertEquals("Event destinations", page.getId());
        assertTrue(page.getHelpText().contains("on its own"));
        List<String> names =
                page.getConfigProperties().stream().map(ProviderConfigProperty::getName).toList();
        assertEquals(List.of("name", "enabled", "transport", "events", "http.url"), names);
        assertTrue(page.getConfigProperties().get(0).isRequired());
        assertDoesNotThrow(() -> page.init(null));
        assertDoesNotThrow(page::close);
    }

    @Test
    void acceptsANamedDestination() {
        assertDoesNotThrow(
                () -> validate(destination("d1", "symfony", Map.of("enabled", "false"))));
    }

    @Test
    void requiresAName() {
        var e =
                assertThrows(
                        ComponentValidationException.class,
                        () -> validate(destination("d1", null, Map.of())));
        assertTrue(e.getMessage().contains("name"));
        assertThrows(
                ComponentValidationException.class,
                () -> validate(destination("d1", "  ", Map.of())));
        assertThrows(
                ComponentValidationException.class,
                () -> validate(destination("d1", "x".repeat(65), Map.of())));
    }

    @Test
    void keepsDefaultForTheTab() {
        assertThrows(
                ComponentValidationException.class,
                () -> validate(destination("d1", "default", Map.of())));
    }

    @Test
    void refusesANameAnotherDestinationHasButNotItsOwn() {
        ComponentModel symfony = destination("d1", "symfony", Map.of());
        pages(symfony);
        assertThrows(
                ComponentValidationException.class,
                () -> validate(destination("d2", "symfony", Map.of())));
        assertDoesNotThrow(() -> validate(destination("d1", "symfony", Map.of())));
    }

    @Test
    void checksTheTransportWhenEnabled() {
        assertThrows(
                ComponentValidationException.class,
                () ->
                        validate(
                                destination(
                                        "d1", "s", Map.of("enabled", "true", "transport", "sqs"))));
    }

    @Test
    void deletesTheRowsOfARemovedDestination() {
        KeycloakSession session = mock(KeycloakSession.class);
        JpaConnectionProvider jpa = mock(JpaConnectionProvider.class);
        EntityManager em = mock(EntityManager.class);
        Query query = mock(Query.class, RETURNS_SELF);
        when(session.getProvider(JpaConnectionProvider.class)).thenReturn(jpa);
        when(jpa.getEntityManager()).thenReturn(em);
        when(em.createNativeQuery(anyString())).thenReturn(query);
        when(query.executeUpdate()).thenReturn(2);
        page.preRemove(session, realm, destination("d1", "symfony", Map.of()));
        verify(em).createNativeQuery(EventDestinationsPage.DELETE_ROWS);
        verify(query).setParameter(1, "d1");
    }

    @Test
    void addsTheListenerOnlyWhereKeycloakHasNoGlobalOnes() {
        page.onCreate(null, realm, destination("d1", "s", Map.of("enabled", "true")));
        verify(realm).setEventsListeners(java.util.Set.of(EventDeliveryTab.LISTENER_ID));
        RealmModel other = mock(RealmModel.class);
        new EventDestinationsPage(true)
                .onUpdate(null, other, null, destination("d1", "s", Map.of("enabled", "true")));
        verify(other, never()).setEventsListeners(org.mockito.ArgumentMatchers.any());
    }

    @Test
    void listsTheRealmsDestinationsWithTheTabAsDefault() {
        ComponentModel symfony = destination("d1", "symfony", Map.of("enabled", "true"));
        ComponentModel unnamed = destination("d2", null, Map.of());
        ComponentModel tab = new ComponentModel();
        tab.setId("t1");
        tab.setProviderId(EventDeliveryTab.ID);
        tab.setProviderType(UiTabProvider.class.getName());
        tab.setParentId("realm-id");
        pages(symfony, unnamed);
        tab(tab);
        List<Destination> all = Destination.of(realm);
        assertEquals(
                List.of("symfony", "d2", "default"), all.stream().map(Destination::name).toList());
        assertTrue(all.get(0).settings().enabled());
        assertEquals("default", Destination.byId(realm, "t1").orElseThrow().name());
        assertEquals("symfony", Destination.byId(realm, "d1").orElseThrow().name());
        assertFalse(Destination.byId(realm, "gone").isPresent());
        assertFalse(Destination.byId(realm, null).isPresent());
    }

    @Test
    void ignoresAComponentOfAnotherRealmOrProvider() {
        ComponentModel foreign = destination("d1", "x", Map.of());
        foreign.setParentId("other-realm");
        ComponentModel otherProvider = destination("d2", "y", Map.of());
        otherProvider.setProviderId("something else");
        pages(foreign, otherProvider);
        assertFalse(Destination.byId(realm, "d1").isPresent());
        assertFalse(Destination.byId(realm, "d2").isPresent());
    }

    @Test
    void neverPrintsTheSettingsValues() {
        Destination d =
                new Destination(
                        "d1",
                        "symfony",
                        DeliverySettings.parse(Map.of("http.secret", List.of("hunter2"))));
        assertFalse(d.toString().contains("hunter2"));
    }
}
