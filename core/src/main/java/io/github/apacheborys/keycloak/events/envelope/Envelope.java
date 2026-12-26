package io.github.apacheborys.keycloak.events.envelope;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.keycloak.util.JsonSerialization;

/**
 * One event in envelope v1 (TDD-004 §4.6). It holds ids and field names only, never values.
 *
 * @param id Keycloak's event id (ADR 0015), the idempotency key
 * @param type the envelope type
 * @param realm the realm name
 * @param occurredAt when Keycloak recorded the event, in epoch milliseconds
 * @param userId the user the event is about; null only if Keycloak gave none
 * @param changes the names of the changed fields, for {@code user.updated} from a user event
 * @param originKind {@code user} or {@code admin}
 * @param keycloakType Keycloak's own name for the event, for debugging
 */
public record Envelope(
        String id,
        EnvelopeType type,
        String realm,
        long occurredAt,
        String userId,
        List<String> changes,
        String originKind,
        String keycloakType) {

    /** The version written in {@code specversion}. */
    public static final String SPEC_VERSION = "1";

    private static final DateTimeFormatter TIME =
            DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC);

    public Envelope {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(realm, "realm");
        Objects.requireNonNull(originKind, "originKind");
        Objects.requireNonNull(keycloakType, "keycloakType");
        changes = List.copyOf(changes);
    }

    /** The same envelope without {@code changes}, for when the full one is too large. */
    public Envelope withoutChanges() {
        return new Envelope(
                id, type, realm, occurredAt, userId, List.of(), originKind, keycloakType);
    }

    /** The envelope as JSON, with its fields in the documented order. */
    public String toJson() {
        Map<String, Object> json = new LinkedHashMap<>();
        json.put("specversion", SPEC_VERSION);
        json.put("id", id);
        json.put("type", type.wireName());
        json.put("source", "keycloak");
        json.put("realm", realm);
        json.put("occurredAt", TIME.format(Instant.ofEpochMilli(occurredAt)));
        if (userId != null) {
            json.put("userId", userId);
        }
        if (!changes.isEmpty()) {
            json.put("changes", changes);
        }
        Map<String, String> origin = new LinkedHashMap<>();
        origin.put("kind", originKind);
        origin.put("keycloakType", keycloakType);
        json.put("origin", origin);
        try {
            return JsonSerialization.writeValueAsString(json);
        } catch (IOException e) {
            throw new UncheckedIOException("envelope " + id + " could not be written", e);
        }
    }
}
