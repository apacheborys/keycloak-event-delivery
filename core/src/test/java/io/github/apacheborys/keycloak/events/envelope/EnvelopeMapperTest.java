package io.github.apacheborys.keycloak.events.envelope;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.keycloak.events.Event;
import org.keycloak.events.EventType;
import org.keycloak.events.admin.AdminEvent;
import org.keycloak.events.admin.OperationType;

class EnvelopeMapperTest {

    private static Event event(String type, Map<String, String> details) {
        Event e = new Event();
        e.setId("ev-1");
        e.setType(EventType.valueOf(type));
        e.setRealmId("realm-id");
        e.setUserId("user-1");
        e.setTime(1_000L);
        e.setDetails(details);
        return e;
    }

    private static AdminEvent admin(OperationType operation, String resource, String path) {
        AdminEvent e = new AdminEvent();
        e.setId("ad-1");
        e.setOperationType(operation);
        e.setResourceTypeAsString(resource);
        e.setResourcePath(path);
        e.setRealmId("realm-id");
        e.setTime(2_000L);
        return e;
    }

    @ParameterizedTest
    @CsvSource({
        "REGISTER, user.created",
        "UPDATE_PROFILE, user.updated",
        "UPDATE_EMAIL, user.email_changed",
        "VERIFY_EMAIL, user.email_verified",
        "UPDATE_PASSWORD, user.password_changed",
        "DELETE_ACCOUNT, user.deleted",
        "USER_DISABLED_BY_TEMPORARY_LOCKOUT, user.locked",
        "USER_DISABLED_BY_PERMANENT_LOCKOUT, user.locked"
    })
    void mapsUserEvents(String keycloakType, String wireName) {
        Envelope e = EnvelopeMapper.map(event(keycloakType, null), "demo").orElseThrow();
        assertEquals(wireName, e.type().wireName());
        assertEquals("ev-1", e.id());
        assertEquals("demo", e.realm());
        assertEquals("user-1", e.userId());
        assertEquals(1_000L, e.occurredAt());
        assertEquals("user", e.originKind());
        assertEquals(keycloakType, e.keycloakType());
    }

    @Test
    void mapsAPasswordCredentialOnly() {
        assertEquals(
                EnvelopeType.USER_PASSWORD_CHANGED,
                EnvelopeMapper.map(
                                event("UPDATE_CREDENTIAL", Map.of("credential_type", "password")),
                                "r")
                        .orElseThrow()
                        .type());
        assertTrue(
                EnvelopeMapper.map(
                                event("UPDATE_CREDENTIAL", Map.of("credential_type", "otp")), "r")
                        .isEmpty());
        assertTrue(EnvelopeMapper.map(event("UPDATE_CREDENTIAL", null), "r").isEmpty());
    }

    @Test
    void ignoresEventsOutsideTheTable() {
        assertTrue(EnvelopeMapper.map(event("LOGIN", null), "r").isEmpty());
        assertTrue(EnvelopeMapper.typeOfUserEvent("LOGIN_ERROR").isEmpty());
    }

    @Test
    void keepsFieldNamesAndNeverValues() {
        Map<String, String> details = new HashMap<>();
        details.put("previous_email", "old@example.com");
        details.put("updated_email", "new@example.com");
        details.put("updated_first_name", "Alice");
        details.put("updated_last_name", "Smith");
        details.put("updated_phone", "+100");
        details.put("updated_", "edge");
        details.put("context", "ACCOUNT");
        Envelope e = EnvelopeMapper.map(event("UPDATE_PROFILE", details), "r").orElseThrow();
        assertEquals(List.of("email", "firstName", "lastName", "phone"), e.changes());
        String json = e.toJson();
        for (String value : List.of("example.com", "Alice", "Smith", "+100", "ACCOUNT", "edge")) {
            assertFalse(json.contains(value), json);
        }
    }

    @Test
    void sendsNoChangesForOtherTypes() {
        assertEquals(
                List.of(),
                EnvelopeMapper.map(event("UPDATE_EMAIL", Map.of("updated_email", "x")), "r")
                        .orElseThrow()
                        .changes());
    }

    @Test
    void givesAnIdWhenKeycloakGaveNone() {
        Event e = event("REGISTER", null);
        e.setId(null);
        String id = EnvelopeMapper.map(e, "r").orElseThrow().id();
        assertEquals(36, id.length());
        e.setId(" ");
        assertEquals(36, EnvelopeMapper.map(e, "r").orElseThrow().id().length());
    }

    @ParameterizedTest
    @CsvSource({
        "CREATE, USER, users/u1, user.created",
        "UPDATE, USER, users/u1, user.updated",
        "DELETE, USER, users/u1, user.deleted",
        "ACTION, USER, users/u1/reset-password, user.password_changed",
        "CREATE, REALM_ROLE_MAPPING, users/u1/role-mappings/realm, user.roles_changed",
        "DELETE, CLIENT_ROLE_MAPPING, users/u1/role-mappings/clients/c1, user.roles_changed",
        "CREATE, REALM_ROLE_MAPPING, users/u1/role-mappings, user.roles_changed",
        "CREATE, GROUP_MEMBERSHIP, users/u1/groups/g1, user.groups_changed",
        "DELETE, GROUP_MEMBERSHIP, users/u1/groups/g1, user.groups_changed"
    })
    void mapsAdminEvents(String operation, String resource, String path, String wireName) {
        Envelope e =
                EnvelopeMapper.map(admin(OperationType.valueOf(operation), resource, path), "demo")
                        .orElseThrow();
        assertEquals(wireName, e.type().wireName());
        assertEquals("u1", e.userId());
        assertEquals("ad-1", e.id());
        assertEquals("admin", e.originKind());
        assertEquals(operation + ":" + resource, e.keycloakType());
        assertEquals(2_000L, e.occurredAt());
    }

    @ParameterizedTest
    @CsvSource({
        "ACTION, USER, users/u1",
        "UPDATE, USER, users/u1/reset-password",
        "ACTION, USER, users/u1/logout",
        "UPDATE, USER, users/u1/disable-credential-types",
        "UPDATE, REALM_ROLE_MAPPING, users/u1/role-mappings/realm",
        "CREATE, REALM_ROLE_MAPPING, groups/g1/role-mappings/realm",
        "CREATE, GROUP_MEMBERSHIP, groups/g1",
        "ACTION, GROUP_MEMBERSHIP, users/u1/groups/g1",
        "CREATE, CLIENT, clients/c1",
        "CREATE, USER, groups/g1"
    })
    void ignoresOtherAdminEvents(String operation, String resource, String path) {
        assertTrue(
                EnvelopeMapper.map(admin(OperationType.valueOf(operation), resource, path), "r")
                        .isEmpty());
    }

    @Test
    void ignoresIncompleteAdminEvents() {
        assertTrue(EnvelopeMapper.map(admin(null, "USER", "users/u1"), "r").isEmpty());
        AdminEvent noResource = admin(OperationType.CREATE, "USER", "users/u1");
        noResource.setResourceTypeAsString(null);
        assertTrue(EnvelopeMapper.map(noResource, "r").isEmpty());
        assertTrue(EnvelopeMapper.map(admin(OperationType.CREATE, "USER", null), "r").isEmpty());
    }

    @Test
    void dropsChangesFromAnEnvelopeOverTheBound() {
        Map<String, String> details = new HashMap<>();
        for (int i = 0; i < 2_000; i++) {
            details.put("updated_attribute_number_" + i, "v");
        }
        Optional<Envelope> e = EnvelopeMapper.map(event("UPDATE_PROFILE", details), "r");
        assertTrue(e.orElseThrow().toJson().length() > EnvelopeMapper.MAX_PAYLOAD_BYTES);
        String payload = EnvelopeMapper.payload(e.get());
        assertTrue(
                payload.getBytes(StandardCharsets.UTF_8).length
                        <= EnvelopeMapper.MAX_PAYLOAD_BYTES);
        assertFalse(payload.contains("changes"));
    }

    @Test
    void keepsAnEnvelopeUnderTheBound() {
        Envelope e = EnvelopeMapper.map(event("REGISTER", null), "r").orElseThrow();
        assertEquals(e.toJson(), EnvelopeMapper.payload(e));
    }
}
