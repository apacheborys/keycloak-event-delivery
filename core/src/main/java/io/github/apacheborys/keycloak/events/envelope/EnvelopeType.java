package io.github.apacheborys.keycloak.events.envelope;

import java.util.Arrays;
import java.util.Optional;

/** The envelope types of envelope v1 (TDD-004 §4.6). */
public enum EnvelopeType {
    USER_CREATED("user.created"),
    USER_UPDATED("user.updated"),
    USER_EMAIL_CHANGED("user.email_changed"),
    USER_EMAIL_VERIFIED("user.email_verified"),
    USER_PASSWORD_CHANGED("user.password_changed"),
    USER_DELETED("user.deleted"),
    USER_ROLES_CHANGED("user.roles_changed"),
    USER_GROUPS_CHANGED("user.groups_changed"),
    USER_LOCKED("user.locked");

    private final String wireName;

    EnvelopeType(String wireName) {
        this.wireName = wireName;
    }

    /** The name sent in the envelope's {@code type} field, for example {@code user.created}. */
    public String wireName() {
        return wireName;
    }

    /** The type with this wire name, if there is one. */
    public static Optional<EnvelopeType> fromWireName(String wireName) {
        return Arrays.stream(values()).filter(t -> t.wireName.equals(wireName)).findFirst();
    }
}
