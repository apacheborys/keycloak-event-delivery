package io.github.apacheborys.keycloak.events.transport.pubsub;

import io.github.apacheborys.keycloak.events.transport.OperatorPolicy;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

/**
 * The operator's options for the {@code gcp-pubsub} transport (TDD-004 §4.6), set once per server:
 * which projects a topic may belong to, and an endpoint other than {@code
 * https://pubsub.googleapis.com}, such as the emulator.
 */
record PubSubPolicy(List<String> allowedProjects, URI endpoint) {

    static final String ALLOWED_PROJECTS = "allowed-projects";
    static final String ENDPOINT_OVERRIDE = "endpoint-override";
    static final URI GOOGLE = URI.create("https://pubsub.googleapis.com");

    PubSubPolicy {
        allowedProjects = List.copyOf(allowedProjects);
    }

    static PubSubPolicy from(OperatorPolicy policy) {
        List<String> projects =
                policy.option(ALLOWED_PROJECTS)
                        .map(
                                v ->
                                        Arrays.stream(v.split(","))
                                                .map(String::trim)
                                                .filter(s -> !s.isEmpty())
                                                .toList())
                        .orElse(List.of());
        Optional<URI> override =
                policy.option(ENDPOINT_OVERRIDE)
                        .map(String::trim)
                        .filter(v -> !v.isEmpty())
                        .map(PubSubPolicy::endpoint);
        return new PubSubPolicy(projects, override.orElse(GOOGLE));
    }

    /**
     * Tokens go only over https. The emulator over plain http gets none, so an operator cannot leak
     * the server's Google token by pointing the endpoint at an http host.
     */
    boolean sendsTokens() {
        return "https".equals(endpoint.getScheme());
    }

    private static URI endpoint(String value) {
        URI uri;
        try {
            uri = new URI(value);
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException("gcp-pubsub endpoint-override is not a URL", e);
        }
        boolean web = "http".equals(uri.getScheme()) || "https".equals(uri.getScheme());
        boolean bare =
                (uri.getRawPath() == null
                                || uri.getRawPath().isEmpty()
                                || "/".equals(uri.getRawPath()))
                        && uri.getRawQuery() == null
                        && uri.getRawFragment() == null
                        && uri.getRawUserInfo() == null;
        if (!web || uri.getHost() == null || !bare) {
            throw new IllegalArgumentException(
                    "gcp-pubsub endpoint-override must be http(s)://host[:port], without a path");
        }
        return URI.create(uri.getScheme() + "://" + uri.getRawAuthority());
    }
}
