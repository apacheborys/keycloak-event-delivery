package io.github.apacheborys.keycloak.events.transport.sqs;

import io.github.apacheborys.keycloak.events.transport.OperatorPolicy;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * The operator's limits for the {@code aws-sqs} transport (TDD-004 §4.7).
 *
 * @param allowedAccounts account ids a queue may belong to; empty allows any
 * @param allowedRegions regions a queue may be in; empty allows any
 * @param endpointOverride an SQS-compatible endpoint for tests, such as ElasticMQ; never per realm
 */
record SqsPolicy(
        List<String> allowedAccounts, List<String> allowedRegions, Optional<URI> endpointOverride) {

    static final String ALLOWED_ACCOUNTS = "allowed-accounts";
    static final String ALLOWED_REGIONS = "allowed-regions";
    static final String ENDPOINT_OVERRIDE = "endpoint-override";

    SqsPolicy {
        allowedAccounts = List.copyOf(allowedAccounts);
        allowedRegions = List.copyOf(allowedRegions);
    }

    static SqsPolicy from(OperatorPolicy policy) {
        return new SqsPolicy(
                list(policy.option(ALLOWED_ACCOUNTS)),
                list(policy.option(ALLOWED_REGIONS)).stream()
                        .map(r -> r.toLowerCase(Locale.ROOT))
                        .toList(),
                policy.option(ENDPOINT_OVERRIDE).map(SqsPolicy::endpoint));
    }

    private static List<String> list(Optional<String> value) {
        return value.map(v -> Arrays.stream(v.split(",")).map(String::trim))
                .orElseGet(java.util.stream.Stream::empty)
                .filter(s -> !s.isEmpty())
                .toList();
    }

    private static URI endpoint(String value) {
        try {
            URI uri = new URI(value.trim());
            if (uri.getHost() == null
                    || !("http".equals(uri.getScheme()) || "https".equals(uri.getScheme()))) {
                throw new IllegalArgumentException(
                        ENDPOINT_OVERRIDE + " must be an http or https URL");
            }
            return uri;
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException(
                    ENDPOINT_OVERRIDE + " must be an http or https URL", e);
        }
    }
}
