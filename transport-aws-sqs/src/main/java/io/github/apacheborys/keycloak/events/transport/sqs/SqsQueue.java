package io.github.apacheborys.keycloak.events.transport.sqs;

import io.github.apacheborys.keycloak.events.transport.InvalidSettingsException;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A queue a realm delivers to, parsed from {@code aws-sqs.queueUrl} and {@code aws-sqs.region} and
 * checked against the operator policy.
 *
 * @param url the queue URL
 * @param region the queue's region
 * @param accountId the account the queue belongs to
 * @param fifo whether the queue is a FIFO queue (its name ends in {@code .fifo})
 */
record SqsQueue(String url, String region, String accountId, boolean fifo) {

    static final String QUEUE_URL = "aws-sqs.queueUrl";
    static final String REGION = "aws-sqs.region";

    private static final Pattern PATH =
            Pattern.compile("/(\\d{12})/([A-Za-z0-9_-]{1,80}(\\.fifo)?)");

    static SqsQueue parse(Optional<String> queueUrl, Optional<String> region, SqsPolicy policy)
            throws InvalidSettingsException {
        String value =
                queueUrl.orElseThrow(() -> new InvalidSettingsException(QUEUE_URL, "is required"));
        String regionName =
                region.map(String::trim)
                        .orElseThrow(() -> new InvalidSettingsException(REGION, "is required"));
        if (!isRegion(regionName)) {
            throw new InvalidSettingsException(REGION, "is not an AWS region, such as eu-west-1");
        }
        URI uri;
        try {
            uri = new URI(value.trim());
        } catch (URISyntaxException e) {
            throw new InvalidSettingsException(QUEUE_URL, "is not a URL");
        }
        if (uri.getHost() == null || uri.getRawQuery() != null || uri.getRawFragment() != null) {
            throw new InvalidSettingsException(QUEUE_URL, "is not a queue URL");
        }
        Matcher path = PATH.matcher(uri.getRawPath() == null ? "" : uri.getRawPath());
        if (!path.matches()) {
            throw new InvalidSettingsException(
                    QUEUE_URL, "must end in /<12-digit account id>/<queue name>");
        }
        if (policy.endpointOverride().isPresent()) {
            URI endpoint = policy.endpointOverride().get();
            if (!sameOrigin(uri, endpoint)) {
                throw new InvalidSettingsException(
                        QUEUE_URL, "must use the endpoint the server's operator configured");
            }
        } else {
            Optional<String> hostRegion = awsHostRegion(uri.getHost());
            if (!"https".equals(uri.getScheme()) || uri.getPort() != -1 || hostRegion.isEmpty()) {
                throw new InvalidSettingsException(
                        QUEUE_URL,
                        "must be https://sqs.<region>.amazonaws.com/<account id>/<queue name>");
            }
            if (!hostRegion.get().equals(regionName)) {
                throw new InvalidSettingsException(REGION, "does not match the queue URL");
            }
        }
        String account = path.group(1);
        if (!policy.allowedAccounts().isEmpty() && !policy.allowedAccounts().contains(account)) {
            throw new InvalidSettingsException(
                    QUEUE_URL, "belongs to an account the server's operator does not allow");
        }
        if (!policy.allowedRegions().isEmpty() && !policy.allowedRegions().contains(regionName)) {
            throw new InvalidSettingsException(
                    REGION, "is a region the server's operator does not allow");
        }
        return new SqsQueue(uri.toString(), regionName, account, path.group(3) != null);
    }

    /**
     * The region of {@code sqs.<region>.amazonaws.com} or {@code ….amazonaws.com.cn}, if the host
     * is one.
     */
    private static Optional<String> awsHostRegion(String host) {
        for (String suffix : new String[] {".amazonaws.com", ".amazonaws.com.cn"}) {
            if (host.length() > 4 + suffix.length()
                    && host.startsWith("sqs.")
                    && host.endsWith(suffix)) {
                String region = host.substring(4, host.length() - suffix.length());
                if (isRegion(region)) {
                    return Optional.of(region);
                }
            }
        }
        return Optional.empty();
    }

    /**
     * {@code eu-west-1}, {@code us-gov-west-1}: two letters, one or two words, a number. No regex
     * (ReDoS).
     */
    static boolean isRegion(String value) {
        String[] parts = value.split("-", -1);
        if (parts.length < 3 || parts.length > 4 || !letters(parts[0], 2, 2)) {
            return false;
        }
        for (int i = 1; i < parts.length - 1; i++) {
            if (!letters(parts[i], 1, 16)) {
                return false;
            }
        }
        String number = parts[parts.length - 1];
        return !number.isEmpty()
                && number.length() <= 2
                && number.chars().allMatch(c -> c >= '0' && c <= '9');
    }

    private static boolean letters(String part, int min, int max) {
        return part.length() >= min
                && part.length() <= max
                && part.chars().allMatch(c -> c >= 'a' && c <= 'z');
    }

    /** The same scheme, host and port as the override, spelled the same way. */
    private static boolean sameOrigin(URI a, URI b) {
        return a.getScheme() != null
                && a.getScheme().equals(b.getScheme())
                && a.getHost().equals(b.getHost())
                && port(a) == port(b);
    }

    private static int port(URI uri) {
        if (uri.getPort() != -1) {
            return uri.getPort();
        }
        return "https".equals(uri.getScheme()) ? 443 : 80;
    }
}
