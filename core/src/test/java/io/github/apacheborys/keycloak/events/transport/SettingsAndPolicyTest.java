package io.github.apacheborys.keycloak.events.transport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class SettingsAndPolicyTest {

    @Test
    void settingsReturnOnlyNonBlankValues() {
        var settings =
                new RealmDeliverySettings(
                        "r1", "http", Map.of("http.url", "https://x.test", "http.secret", " "));
        assertEquals(Optional.of("https://x.test"), settings.value("http.url"));
        assertEquals(Optional.empty(), settings.value("http.secret"));
        assertEquals(Optional.empty(), settings.value("missing"));
    }

    @Test
    void settingsAreACopy() {
        var source = new HashMap<String, String>();
        source.put("http.url", "https://x.test");
        var settings = new RealmDeliverySettings("r1", "http", source);
        source.put("http.url", "https://changed.test");
        assertEquals(Optional.of("https://x.test"), settings.value("http.url"));
        assertThrows(UnsupportedOperationException.class, () -> settings.values().put("a", "b"));
    }

    @Test
    void settingsNeedARealmAndATransport() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new RealmDeliverySettings(" ", "http", Map.of()));
        assertThrows(
                IllegalArgumentException.class,
                () -> new RealmDeliverySettings(null, "http", Map.of()));
        assertThrows(
                IllegalArgumentException.class,
                () -> new RealmDeliverySettings("r1", "", Map.of()));
        assertThrows(
                IllegalArgumentException.class,
                () -> new RealmDeliverySettings("r1", null, Map.of()));
    }

    @Test
    void settingsToStringNeverShowsValues() {
        String text =
                new RealmDeliverySettings(
                                "r1", "http", Map.of("http.secret", "s3cr3t", "http.url", "u"))
                        .toString();
        assertFalse(text.contains("s3cr3t"));
        assertTrue(text.contains("[http.secret, http.url]"));
    }

    @Test
    void policyReturnsOnlyNonBlankOptions() {
        var policy = new OperatorPolicy(Map.of("http.allowed-hosts", "*.example.test", "x", ""));
        assertEquals(Optional.of("*.example.test"), policy.option("http.allowed-hosts"));
        assertEquals(Optional.empty(), policy.option("x"));
        assertEquals(Optional.empty(), policy.option("missing"));
    }

    @Test
    void invalidSettingsNameTheField() {
        var e = new InvalidSettingsException("http.url", "must use https");
        assertEquals("http.url", e.field());
        assertEquals("http.url: must use https", e.getMessage());
    }
}
