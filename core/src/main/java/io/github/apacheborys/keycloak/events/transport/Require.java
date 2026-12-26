package io.github.apacheborys.keycloak.events.transport;

/** Argument checks shared by the SPI's value types. */
final class Require {

    private Require() {}

    static String text(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return value;
    }
}
