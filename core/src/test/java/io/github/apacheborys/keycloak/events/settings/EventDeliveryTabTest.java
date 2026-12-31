package io.github.apacheborys.keycloak.events.settings;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.apacheborys.keycloak.events.transport.DeliveryTransport;
import io.github.apacheborys.keycloak.events.transport.DeliveryTransportFactory;
import io.github.apacheborys.keycloak.events.transport.InvalidSettingsException;
import io.github.apacheborys.keycloak.events.transport.OperatorPolicy;
import io.github.apacheborys.keycloak.events.transport.RealmDeliverySettings;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.keycloak.component.ComponentModel;
import org.keycloak.component.ComponentValidationException;
import org.keycloak.models.KeycloakSessionFactory;
import org.keycloak.models.RealmModel;
import org.keycloak.provider.ProviderConfigProperty;
import org.keycloak.services.ui.extend.UiTabProvider;

class EventDeliveryTabTest {

    private final EventDeliveryTab tab = new EventDeliveryTab();
    private final RealmModel realm = mock(RealmModel.class);
    private DeliveryTransportFactory http;

    @BeforeEach
    void setUp() {
        http = TransportsTest.factory("http");
        when(http.realmSettings())
                .thenReturn(
                        List.of(
                                new ProviderConfigProperty(
                                        "http.url",
                                        "URL",
                                        null,
                                        ProviderConfigProperty.STRING_TYPE,
                                        null)));
        tab.useTransports(
                new Transports(List.of(http), f -> new OperatorPolicy(Map.of("p", f.getId()))));
        when(realm.getId()).thenReturn("realm-id");
        when(realm.getName()).thenReturn("demo");
    }

    private static ComponentModel component(String id, Map<String, String> config) {
        ComponentModel c = new ComponentModel();
        c.setId(id);
        c.setProviderId(EventDeliveryTab.ID);
        c.setProviderType(UiTabProvider.class.getName());
        c.setParentId("realm-id");
        config.forEach(c::put);
        return c;
    }

    private void realmHas(ComponentModel... components) {
        when(realm.getComponentsStream("realm-id", UiTabProvider.class.getName()))
                .thenAnswer(i -> Stream.of(components));
    }

    @Test
    void describesTheTab() {
        assertEquals("Event delivery", tab.getId());
        assertEquals("/:realm/realm-settings/:tab?", tab.getPath());
        assertEquals(Map.of("tab", "event-delivery"), tab.getParams());
        assertTrue(tab.getHelpText().contains("background"));
        ComponentModel model = new ComponentModel();
        assertSame(model, tab.create(null, model));
        assertDoesNotThrow(() -> tab.init(null));
        assertDoesNotThrow(tab::close);
    }

    @Test
    void buildsFieldsFromTheInstalledTransports() {
        List<String> names =
                tab.getConfigProperties().stream().map(ProviderConfigProperty::getName).toList();
        assertEquals(List.of("enabled", "transport", "events", "http.url"), names);
        assertEquals(List.of("http"), tab.getConfigProperties().get(1).getOptions());
        assertEquals(9, tab.getConfigProperties().get(2).getOptions().size());
    }

    @Test
    void postInitLoadsTheRegisteredTransports() {
        KeycloakSessionFactory factory = mock(KeycloakSessionFactory.class);
        when(factory.getProviderFactoriesStream(DeliveryTransport.class))
                .thenAnswer(i -> Stream.of());
        tab.postInit(factory);
        assertEquals(3, tab.getConfigProperties().size());
    }

    @Test
    void acceptsDisabledSettingsWithoutChecks() {
        realmHas();
        assertDoesNotThrow(
                () ->
                        tab.validateConfiguration(
                                null, realm, component("c1", Map.of("transport", "missing"))));
    }

    @Test
    void requiresAnInstalledTransportWhenEnabled() {
        realmHas();
        var e =
                assertThrows(
                        ComponentValidationException.class,
                        () ->
                                tab.validateConfiguration(
                                        null, realm, component("c1", Map.of("enabled", "true"))));
        assertTrue(e.getMessage().contains("[http]"), e.getMessage());
    }

    @Test
    void passesTheTransportsVerdictOn() throws Exception {
        realmHas();
        doThrow(new InvalidSettingsException("http.url", "must use https, not {}"))
                .when(http)
                .validate(any(RealmDeliverySettings.class), any(OperatorPolicy.class));
        var e =
                assertThrows(
                        ComponentValidationException.class,
                        () ->
                                tab.validateConfiguration(
                                        null,
                                        realm,
                                        component(
                                                "c1",
                                                Map.of(
                                                        "enabled",
                                                        "true",
                                                        "transport",
                                                        "http",
                                                        "http.url",
                                                        "http://x"))));
        assertEquals(
                "http.url: must use https, not {}",
                java.text.MessageFormat.format(e.getMessage(), e.getParameters()));
    }

    @Test
    void validatesWithTheTransportsPolicy() throws Exception {
        realmHas(component("c1", Map.of()));
        tab.validateConfiguration(
                null, realm, component("c1", Map.of("enabled", "true", "transport", "http")));
        verify(http)
                .validate(
                        new RealmDeliverySettings(
                                "realm-id", "http", Map.of("enabled", "true", "transport", "http")),
                        new OperatorPolicy(Map.of("p", "http")));
    }

    @Test
    void refusesASecondComponent() {
        realmHas(component("c1", Map.of()));
        assertThrows(
                ComponentValidationException.class,
                () -> tab.validateConfiguration(null, realm, component("c2", Map.of())));
    }

    @Test
    void findsTheRealmsTabComponent() {
        ComponentModel other = component("x", Map.of("enabled", "true"));
        other.setProviderId("Attributes");
        realmHas(other, component("c1", Map.of("enabled", "true", "transport", "http")));
        ComponentModel tab = EventDeliveryTab.componentOf(realm).orElseThrow();
        assertEquals("c1", tab.getId());
        assertEquals("http", DeliverySettings.parse(tab.getConfig()).transport());
        realmHas(other);
        assertTrue(EventDeliveryTab.componentOf(realm).isEmpty());
    }

    @Test
    void addsTheListenerWhereKeycloakHasNoGlobalOnes() {
        when(realm.getEventsListenersStream()).thenAnswer(i -> Stream.of("jboss-logging"));
        new EventDeliveryTab(false)
                .onCreate(null, realm, component("c1", Map.of("enabled", "true")));
        verify(realm).setEventsListeners(Set.of("jboss-logging", "event-delivery"));
    }

    @Test
    void leavesTheListenersAloneWhereKeycloakHasGlobalOnes() {
        new EventDeliveryTab(true)
                .onCreate(null, realm, component("c1", Map.of("enabled", "true")));
        verify(realm, never()).setEventsListeners(any());
    }

    @Test
    void leavesTheListenersAloneWhenDisabledOrPresent() {
        when(realm.getEventsListenersStream()).thenAnswer(i -> Stream.of("event-delivery"));
        EventDeliveryTab old = new EventDeliveryTab(false);
        old.onUpdate(null, realm, null, component("c1", Map.of("enabled", "false")));
        old.onUpdate(null, realm, null, component("c1", Map.of("enabled", "true")));
        verify(realm, never()).setEventsListeners(any());
    }
}
