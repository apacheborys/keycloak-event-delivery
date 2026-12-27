package io.github.apacheborys.keycloak.events.transport.pubsub;

import io.github.apacheborys.keycloak.events.transport.InvalidSettingsException;
import java.util.Optional;

/**
 * A realm's topic, {@code projects/<project>/topics/<topic>}, and whether messages carry an
 * ordering key. Checked character by character, so the name is safe as a URL path (TDD-004 §4.5).
 */
record PubSubTopic(String project, String topic, boolean ordering) {

    static final String TOPIC = "gcp-pubsub.topic";
    static final String ORDERING = "gcp-pubsub.ordering";

    String name() {
        return "projects/" + project + "/topics/" + topic;
    }

    static PubSubTopic parse(Optional<String> name, Optional<String> ordering, PubSubPolicy policy)
            throws InvalidSettingsException {
        String value =
                name.map(String::trim)
                        .filter(v -> !v.isEmpty())
                        .orElseThrow(() -> new InvalidSettingsException(TOPIC, "is required"));
        String[] parts = value.split("/", -1);
        if (parts.length != 4 || !"projects".equals(parts[0]) || !"topics".equals(parts[2])) {
            throw new InvalidSettingsException(TOPIC, "must be projects/<project>/topics/<topic>");
        }
        String project = parts[1];
        String topic = parts[3];
        if (!isProject(project)) {
            throw new InvalidSettingsException(
                    TOPIC,
                    "the project must be a project id: 6 to 30 lowercase letters, digits or"
                            + " hyphens");
        }
        if (!isTopic(topic)) {
            throw new InvalidSettingsException(
                    TOPIC,
                    "the topic must be 3 to 255 letters, digits or - _ . ~ +, start with a letter"
                            + " and not with goog");
        }
        if (!policy.allowedProjects().isEmpty() && !policy.allowedProjects().contains(project)) {
            throw new InvalidSettingsException(
                    TOPIC, "is in a project the server's operator does not allow");
        }
        String order = ordering.map(String::trim).orElse("false");
        if (!"true".equals(order) && !"false".equals(order)) {
            throw new InvalidSettingsException(ORDERING, "must be true or false");
        }
        return new PubSubTopic(project, topic, "true".equals(order));
    }

    static boolean isProject(String value) {
        if (value.length() < 6 || value.length() > 30 || !lower(value.charAt(0))) {
            return false;
        }
        if (value.charAt(value.length() - 1) == '-') {
            return false;
        }
        return value.chars().allMatch(c -> lower(c) || digit(c) || c == '-');
    }

    /** Google's rule, minus {@code %}: an escape would not stay one path segment. */
    static boolean isTopic(String value) {
        if (value.length() < 3 || value.length() > 255 || value.startsWith("goog")) {
            return false;
        }
        char first = value.charAt(0);
        if (!lower(first) && !(first >= 'A' && first <= 'Z')) {
            return false;
        }
        return value.chars()
                .allMatch(
                        c ->
                                lower(c)
                                        || (c >= 'A' && c <= 'Z')
                                        || digit(c)
                                        || c == '-'
                                        || c == '_'
                                        || c == '.'
                                        || c == '~'
                                        || c == '+');
    }

    private static boolean lower(int c) {
        return c >= 'a' && c <= 'z';
    }

    private static boolean digit(int c) {
        return c >= '0' && c <= '9';
    }
}
