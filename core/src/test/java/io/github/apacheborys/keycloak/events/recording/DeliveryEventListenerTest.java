package io.github.apacheborys.keycloak.events.recording;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.apacheborys.keycloak.events.settings.EventDeliveryTab;
import io.github.apacheborys.keycloak.events.settings.EventDestinationsPage;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.keycloak.component.ComponentModel;
import org.keycloak.events.Event;
import org.keycloak.events.EventType;
import org.keycloak.events.admin.AdminEvent;
import org.keycloak.events.admin.OperationType;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RealmModel;
import org.keycloak.models.RealmProvider;
import org.keycloak.services.ui.extend.UiPageProvider;
import org.keycloak.services.ui.extend.UiTabProvider;
import org.mockito.ArgumentCaptor;

class DeliveryEventListenerTest {

    private final KeycloakSession session = mock(KeycloakSession.class);
    private final RealmProvider realms = mock(RealmProvider.class);
    private final RealmModel realm = mock(RealmModel.class);
    private final OutboxWriter writer = mock(OutboxWriter.class);
    private final DeliveryEventListener listener = new DeliveryEventListener(session, writer);

    DeliveryEventListenerTest() {
        when(session.realms()).thenReturn(realms);
        destinations();
        when(realms.getRealm("realm-id")).thenReturn(realm);
        when(realm.getId()).thenReturn("realm-id");
        when(realm.getName()).thenReturn("demo");
    }

    private void settings(Map<String, String> config) {
        ComponentModel c = new ComponentModel();
        c.setId("c1");
        c.setProviderId(EventDeliveryTab.ID);
        config.forEach(c::put);
        when(realm.getComponentsStream("realm-id", UiTabProvider.class.getName()))
                .thenAnswer(i -> Stream.of(c));
    }

    /** The realm's components of the page "Event destinations". */
    private void destinations(ComponentModel... pages) {
        when(realm.getComponentsStream("realm-id", UiPageProvider.class.getName()))
                .thenAnswer(i -> Stream.of(pages));
    }

    private static ComponentModel page(String id, String name, Map<String, String> config) {
        ComponentModel c = new ComponentModel();
        c.setId(id);
        c.setProviderId(EventDestinationsPage.ID);
        c.setProviderType(UiPageProvider.class.getName());
        c.put("name", name);
        config.forEach(c::put);
        return c;
    }

    @SuppressWarnings("unchecked")
    private List<OutboxRow> recorded() {
        ArgumentCaptor<List<OutboxRow>> rows = ArgumentCaptor.forClass(List.class);
        verify(writer).recordAfterCommit(eq(session), rows.capture(), eq("demo"));
        return rows.getValue();
    }

    private static Event event(EventType type) {
        Event e = new Event();
        e.setId("ev-1");
        e.setType(type);
        e.setRealmId("realm-id");
        e.setUserId("user-1");
        return e;
    }

    @Test
    void recordsAMappedEventOfAnEnabledRealm() {
        settings(Map.of("enabled", "true", "transport", "http"));
        listener.onEvent(event(EventType.REGISTER));
        List<OutboxRow> rows = recorded();
        assertEquals(1, rows.size());
        OutboxRow row = rows.get(0);
        assertEquals("ev-1", row.eventId());
        assertNotEquals("ev-1", row.id(), "the row has an id of its own");
        assertEquals("c1", row.destinationId(), "the tab of 0.2 is the destination default");
        assertEquals("realm-id", row.realmId());
        assertEquals("user-1", row.userId());
        assertEquals("user.created", row.type());
        assertTrue(row.payload().contains("\"realm\":\"demo\""));
    }

    @Test
    void recordsOneRowPerEnabledDestinationThatWantsTheType() {
        destinations(
                page("d1", "symfony", Map.of("enabled", "true", "transport", "http")),
                page("d2", "laravel", Map.of("enabled", "true", "transport", "http")),
                page("d3", "paused", Map.of("enabled", "false", "transport", "http")),
                page("d4", "deletes-only", Map.of("enabled", "true", "events", "user.deleted")));
        when(realm.getComponentsStream("realm-id", UiTabProvider.class.getName()))
                .thenAnswer(i -> Stream.of());
        listener.onEvent(event(EventType.REGISTER));
        List<OutboxRow> rows = recorded();
        assertEquals(List.of("d1", "d2"), rows.stream().map(OutboxRow::destinationId).toList());
        assertEquals(2, rows.stream().map(OutboxRow::id).distinct().count());
        assertTrue(rows.stream().allMatch(r -> r.eventId().equals("ev-1")));
        assertEquals(rows.get(0).payload(), rows.get(1).payload());
    }

    @Test
    void skipsUnmappedTypesBeforeReadingTheRealm() {
        listener.onEvent(event(EventType.LOGIN));
        Event typeless = event(EventType.LOGIN);
        typeless.setType(null);
        listener.onEvent(typeless);
        verifyNoInteractions(realms, writer);
    }

    @Test
    void skipsRealmsWithoutDeliveryOn() {
        when(realm.getComponentsStream(anyString(), anyString())).thenAnswer(i -> Stream.of());
        listener.onEvent(event(EventType.REGISTER));
        destinations();
        settings(Map.of("enabled", "false"));
        listener.onEvent(event(EventType.REGISTER));
        verifyNoInteractions(writer);
    }

    @Test
    void skipsUnknownAndMissingRealms() {
        Event e = event(EventType.REGISTER);
        e.setRealmId("gone");
        listener.onEvent(e);
        e.setRealmId(null);
        listener.onEvent(e);
        verifyNoInteractions(writer);
    }

    @Test
    void skipsTypesTheRealmDidNotSelect() {
        settings(Map.of("enabled", "true", "events", "user.deleted"));
        listener.onEvent(event(EventType.REGISTER));
        verifyNoInteractions(writer);
    }

    @Test
    void recordsAdminEventsAboutUsers() {
        settings(Map.of("enabled", "true"));
        AdminEvent e = new AdminEvent();
        e.setId("ad-1");
        e.setRealmId("realm-id");
        e.setOperationType(OperationType.DELETE);
        e.setResourceTypeAsString("USER");
        e.setResourcePath("users/u1");
        listener.onEvent(e, false);
        OutboxRow row = recorded().get(0);
        assertEquals("user.deleted", row.type());
        assertEquals("u1", row.userId());
    }

    @Test
    void skipsAdminEventsAboutOtherResources() {
        AdminEvent e = new AdminEvent();
        e.setResourceTypeAsString("CLIENT");
        listener.onEvent(e, false);
        verifyNoInteractions(realms, writer);
    }

    @Test
    void neverFailsTheRequest() {
        when(realms.getRealm("realm-id")).thenThrow(new IllegalStateException("database down"));
        assertDoesNotThrow(() -> listener.onEvent(event(EventType.REGISTER)));
        verify(writer, never()).recordAfterCommit(any(), any(), any());
        assertDoesNotThrow(listener::close);
    }
}
