package io.github.apacheborys.keycloak.events.dispatch;

import java.util.List;
import org.keycloak.Config;
import org.keycloak.provider.ProviderConfigProperty;
import org.keycloak.provider.ProviderConfigurationBuilder;

/**
 * The dispatcher's server-wide options (TDD-004 §4.3, §4.7), set on the {@code event-delivery}
 * listener provider.
 *
 * @param intervalMs how often a node looks for due rows
 * @param batchSize the most rows one batch claims
 * @param threads the sender pool size
 * @param leaseMs how long a claim lasts before another node may take the rows
 * @param sendTimeoutMs the longest one send may take; no send starts later than two of these before
 *     the lease ends
 * @param maxAttempts attempts before a row goes dead
 * @param retentionDays how long dead rows are kept
 * @param maxRowsPerRealm the bound on a realm's pending rows
 */
public record DispatcherOptions(
        long intervalMs,
        int batchSize,
        int threads,
        long leaseMs,
        long sendTimeoutMs,
        int maxAttempts,
        int retentionDays,
        int maxRowsPerRealm) {

    public static final DispatcherOptions DEFAULTS =
            new DispatcherOptions(2_000, 50, 4, 60_000, 10_000, 20, 7, 100_000);

    public DispatcherOptions {
        positive("interval-ms", intervalMs);
        positive("batch-size", batchSize);
        positive("threads", threads);
        positive("send-timeout-ms", sendTimeoutMs);
        positive("max-attempts", maxAttempts);
        positive("retention-days", retentionDays);
        positive("max-rows-per-realm", maxRowsPerRealm);
        if (leaseMs <= 2 * sendTimeoutMs) {
            throw new IllegalArgumentException(
                    "lease-ms must be more than twice send-timeout-ms, got "
                            + leaseMs
                            + " and "
                            + sendTimeoutMs);
        }
    }

    private static void positive(String name, long value) {
        if (value <= 0) {
            throw new IllegalArgumentException(name + " must be positive, got " + value);
        }
    }

    /** Reads the options, with the defaults for those not set. */
    public static DispatcherOptions from(Config.Scope scope) {
        DispatcherOptions d = DEFAULTS;
        return new DispatcherOptions(
                scope.getLong("interval-ms", d.intervalMs()),
                scope.getInt("batch-size", d.batchSize()),
                scope.getInt("threads", d.threads()),
                scope.getLong("lease-ms", d.leaseMs()),
                scope.getLong("send-timeout-ms", d.sendTimeoutMs()),
                scope.getInt("max-attempts", d.maxAttempts()),
                scope.getInt("retention-days", d.retentionDays()),
                scope.getInt("max-rows-per-realm", d.maxRowsPerRealm()));
    }

    /** The options, for Keycloak's option listing. */
    public static List<ProviderConfigProperty> metadata() {
        DispatcherOptions d = DEFAULTS;
        return ProviderConfigurationBuilder.create()
                .property(
                        "interval-ms",
                        "Interval",
                        "How often a node looks for due rows, in ms.",
                        ProviderConfigProperty.STRING_TYPE,
                        d.intervalMs(),
                        null)
                .property(
                        "batch-size",
                        "Batch size",
                        "The most rows one batch claims.",
                        ProviderConfigProperty.STRING_TYPE,
                        d.batchSize(),
                        null)
                .property(
                        "threads",
                        "Threads",
                        "Sender threads per node.",
                        ProviderConfigProperty.STRING_TYPE,
                        d.threads(),
                        null)
                .property(
                        "lease-ms",
                        "Lease",
                        "How long a claim lasts, in ms; more than twice send-timeout-ms.",
                        ProviderConfigProperty.STRING_TYPE,
                        d.leaseMs(),
                        null)
                .property(
                        "send-timeout-ms",
                        "Send timeout",
                        "The longest one send may take, in ms.",
                        ProviderConfigProperty.STRING_TYPE,
                        d.sendTimeoutMs(),
                        null)
                .property(
                        "max-attempts",
                        "Max attempts",
                        "Attempts before an event goes dead.",
                        ProviderConfigProperty.STRING_TYPE,
                        d.maxAttempts(),
                        null)
                .property(
                        "retention-days",
                        "Retention",
                        "Days dead events are kept.",
                        ProviderConfigProperty.STRING_TYPE,
                        d.retentionDays(),
                        null)
                .property(
                        "max-rows-per-realm",
                        "Max rows per realm",
                        "The bound on a realm's pending events; the oldest are dropped beyond it.",
                        ProviderConfigProperty.STRING_TYPE,
                        d.maxRowsPerRealm(),
                        null)
                .build();
    }
}
