package io.github.apacheborys.keycloak.events.settings;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.apacheborys.keycloak.events.envelope.EnvelopeType;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class DeliverySettingsTest {

    @Test
    void readsAComponentConfiguration() {
        Map<String, List<String>> config = new HashMap<>();
        config.put("enabled", List.of("true"));
        config.put("transport", List.of(" http "));
        config.put("events", List.of("user.created", "user.deleted", "user.unknown"));
        config.put("http.url", List.of("https://app.example/hook"));
        config.put("empty", List.of());
        config.put("nothing", null);
        config.put("nullValue", Arrays.asList((String) null));
        DeliverySettings s = DeliverySettings.parse(config);
        assertTrue(s.enabled());
        assertEquals("http", s.transport());
        assertEquals(EnumSet.of(EnvelopeType.USER_CREATED, EnvelopeType.USER_DELETED), s.events());
        assertEquals(
                Map.of(
                        "enabled",
                        "true",
                        "transport",
                        " http ",
                        "http.url",
                        "https://app.example/hook"),
                s.values());
        assertTrue(s.records(EnvelopeType.USER_CREATED));
        assertFalse(s.records(EnvelopeType.USER_UPDATED));
        var forTransport = s.forTransport("realm-id").orElseThrow();
        assertEquals("realm-id", forTransport.realmId());
        assertEquals("https://app.example/hook", forTransport.value("http.url").orElseThrow());
    }

    @Test
    void readsAMultiSelectJoinedIntoOneValue() {
        DeliverySettings s =
                DeliverySettings.parse(
                        Map.of("events", Arrays.asList("user.created##user.locked", null)));
        assertEquals(EnumSet.of(EnvelopeType.USER_CREATED, EnvelopeType.USER_LOCKED), s.events());
    }

    @Test
    void defaultsToOffWithEveryType() {
        DeliverySettings s = DeliverySettings.parse(Map.of());
        assertFalse(s.enabled());
        assertEquals(EnumSet.allOf(EnvelopeType.class), s.events());
        assertFalse(s.records(EnvelopeType.USER_CREATED));
        assertTrue(s.forTransport("r").isEmpty());
    }

    @Test
    void neverPrintsValues() {
        DeliverySettings s =
                DeliverySettings.parse(
                        Map.of("http.secret", List.of("s3cr3t"), "transport", List.of("http")));
        assertFalse(s.toString().contains("s3cr3t"), s.toString());
        assertTrue(s.toString().contains("http.secret"));
    }
}
