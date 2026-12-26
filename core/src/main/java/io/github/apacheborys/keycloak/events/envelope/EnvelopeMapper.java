package io.github.apacheborys.keycloak.events.envelope;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.keycloak.events.Event;
import org.keycloak.events.admin.AdminEvent;
import org.keycloak.events.admin.OperationType;

/**
 * Maps Keycloak's events to envelope v1 with the table of TDD-004 §4.6. Types outside the table
 * give an empty result. Values never leave the mapper: from {@code UPDATE_PROFILE} details only the
 * field names are kept.
 */
public final class EnvelopeMapper {

    /** The bound on one envelope, as in the outbox (TDD-004 §4.2). */
    public static final int MAX_PAYLOAD_BYTES = 16 * 1024;

    private static final String UPDATED_PREFIX = "updated_";
    private static final Map<String, String> PROFILE_FIELDS =
            Map.of("first_name", "firstName", "last_name", "lastName", "email", "email");

    private static final Pattern USER_PATH = Pattern.compile("users/([^/]+)");
    private static final Pattern RESET_PASSWORD_PATH =
            Pattern.compile("users/([^/]+)/reset-password");
    private static final Pattern ROLE_MAPPING_PATH =
            Pattern.compile("users/([^/]+)/role-mappings(/.*)?");
    private static final Pattern GROUP_PATH = Pattern.compile("users/([^/]+)/groups/[^/]+");

    private EnvelopeMapper() {}

    /** The envelope type for a user event type, by Keycloak's name, if the table maps it. */
    public static Optional<EnvelopeType> typeOfUserEvent(String keycloakType) {
        return Optional.ofNullable(
                switch (keycloakType) {
                    case "REGISTER" -> EnvelopeType.USER_CREATED;
                    case "UPDATE_PROFILE" -> EnvelopeType.USER_UPDATED;
                    case "UPDATE_EMAIL" -> EnvelopeType.USER_EMAIL_CHANGED;
                    case "VERIFY_EMAIL" -> EnvelopeType.USER_EMAIL_VERIFIED;
                    case "UPDATE_PASSWORD", "UPDATE_CREDENTIAL" ->
                            EnvelopeType.USER_PASSWORD_CHANGED;
                    case "DELETE_ACCOUNT" -> EnvelopeType.USER_DELETED;
                    case "USER_DISABLED_BY_TEMPORARY_LOCKOUT",
                            "USER_DISABLED_BY_PERMANENT_LOCKOUT" ->
                            EnvelopeType.USER_LOCKED;
                    default -> null;
                });
    }

    /** Maps a user event of the given realm. */
    public static Optional<Envelope> map(Event event, String realmName) {
        String keycloakType = event.getType().name();
        Map<String, String> details = event.getDetails() == null ? Map.of() : event.getDetails();
        if ("UPDATE_CREDENTIAL".equals(keycloakType)
                && !"password".equals(details.get("credential_type"))) {
            return Optional.empty();
        }
        return typeOfUserEvent(keycloakType)
                .map(
                        type ->
                                new Envelope(
                                        idOrNew(event.getId()),
                                        type,
                                        realmName,
                                        event.getTime(),
                                        event.getUserId(),
                                        type == EnvelopeType.USER_UPDATED
                                                ? changedFields(details).stream().toList()
                                                : List.of(),
                                        "user",
                                        keycloakType));
    }

    /** Maps an admin event of the given realm. */
    public static Optional<Envelope> map(AdminEvent event, String realmName) {
        String resource = event.getResourceTypeAsString();
        OperationType operation = event.getOperationType();
        String path = event.getResourcePath() == null ? "" : event.getResourcePath();
        if (resource == null || operation == null) {
            return Optional.empty();
        }
        Optional<EnvelopeType> type = Optional.empty();
        Matcher matcher = null;
        switch (resource) {
            case "USER" -> {
                Matcher user = USER_PATH.matcher(path);
                Matcher reset = RESET_PASSWORD_PATH.matcher(path);
                if (user.matches()) {
                    matcher = user;
                    type = adminUserType(operation);
                } else if (reset.matches() && operation == OperationType.ACTION) {
                    matcher = reset;
                    type = Optional.of(EnvelopeType.USER_PASSWORD_CHANGED);
                }
            }
            case "REALM_ROLE_MAPPING", "CLIENT_ROLE_MAPPING" -> {
                matcher = ROLE_MAPPING_PATH.matcher(path);
                type = membership(matcher, operation, EnvelopeType.USER_ROLES_CHANGED);
            }
            case "GROUP_MEMBERSHIP" -> {
                matcher = GROUP_PATH.matcher(path);
                type = membership(matcher, operation, EnvelopeType.USER_GROUPS_CHANGED);
            }
            default -> {
                // Not about a user: not in the table.
            }
        }
        if (type.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(
                new Envelope(
                        idOrNew(event.getId()),
                        type.get(),
                        realmName,
                        event.getTime(),
                        matcher.group(1),
                        List.of(),
                        "admin",
                        operation.name() + ":" + resource));
    }

    /** The envelope as JSON, without {@code changes} if the full JSON is over the bound. */
    public static String payload(Envelope envelope) {
        String json = envelope.toJson();
        if (json.getBytes(StandardCharsets.UTF_8).length <= MAX_PAYLOAD_BYTES) {
            return json;
        }
        return envelope.withoutChanges().toJson();
    }

    private static Optional<EnvelopeType> adminUserType(OperationType operation) {
        return Optional.ofNullable(
                switch (operation) {
                    case CREATE -> EnvelopeType.USER_CREATED;
                    case UPDATE -> EnvelopeType.USER_UPDATED;
                    case DELETE -> EnvelopeType.USER_DELETED;
                    default -> null;
                });
    }

    private static Optional<EnvelopeType> membership(
            Matcher matcher, OperationType operation, EnvelopeType type) {
        boolean change = operation == OperationType.CREATE || operation == OperationType.DELETE;
        return change && matcher.matches() ? Optional.of(type) : Optional.empty();
    }

    /** Field names from {@code updated_*} detail keys; the values are never read. */
    static Set<String> changedFields(Map<String, String> details) {
        Set<String> fields = new TreeSet<>();
        for (String key : details.keySet()) {
            if (key.startsWith(UPDATED_PREFIX) && key.length() > UPDATED_PREFIX.length()) {
                String name = key.substring(UPDATED_PREFIX.length());
                fields.add(PROFILE_FIELDS.getOrDefault(name, name));
            }
        }
        return fields;
    }

    private static String idOrNew(String id) {
        return id == null || id.isBlank() ? UUID.randomUUID().toString() : id;
    }
}
