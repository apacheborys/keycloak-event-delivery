package io.github.apacheborys.keycloak.events.transport;

/**
 * Realm settings that a transport cannot use; the message names the field and says what is wrong.
 */
public final class InvalidSettingsException extends Exception {

    private static final long serialVersionUID = 1L;

    /** The full name of the field at fault, such as {@code http.url}. */
    private final String field;

    public InvalidSettingsException(String field, String message) {
        super(field + ": " + message);
        this.field = field;
    }

    public String field() {
        return field;
    }
}
