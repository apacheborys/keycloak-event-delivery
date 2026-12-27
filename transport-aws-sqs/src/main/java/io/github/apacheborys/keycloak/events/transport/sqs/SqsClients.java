package io.github.apacheborys.keycloak.events.transport.sqs;

import java.net.URI;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.awscore.retry.AwsRetryStrategy;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.SqsClientBuilder;

/**
 * One SQS client per region, made on first use and kept until the server stops. Credentials come
 * only from the AWS default chain (environment, web identity, instance profile; ADR 0014), never
 * from realm settings. The SDK does not retry: the dispatcher owns retries and backoff.
 */
interface SqsClients extends AutoCloseable {

    Duration CONNECT_TIMEOUT = Duration.ofSeconds(2);
    Duration SOCKET_TIMEOUT = Duration.ofSeconds(5);

    SqsClient client(String region);

    @Override
    void close();

    static SqsClients system(Optional<URI> endpointOverride) {
        return new Cached(endpointOverride);
    }

    /** The default implementation. */
    final class Cached implements SqsClients {
        private final Optional<URI> endpointOverride;
        private final Map<String, SqsClient> clients = new ConcurrentHashMap<>();

        Cached(Optional<URI> endpointOverride) {
            this.endpointOverride = endpointOverride;
        }

        @Override
        public SqsClient client(String region) {
            return clients.computeIfAbsent(region, this::build);
        }

        private SqsClient build(String region) {
            SqsClientBuilder builder =
                    SqsClient.builder()
                            .region(Region.of(region))
                            .httpClientBuilder(
                                    UrlConnectionHttpClient.builder()
                                            .connectionTimeout(CONNECT_TIMEOUT)
                                            .socketTimeout(SOCKET_TIMEOUT))
                            .credentialsProvider(DefaultCredentialsProvider.builder().build())
                            .overrideConfiguration(
                                    c -> c.retryStrategy(AwsRetryStrategy.doNotRetry()));
            endpointOverride.ifPresent(builder::endpointOverride);
            return builder.build();
        }

        @Override
        public void close() {
            clients.values().forEach(SqsClient::close);
            clients.clear();
        }
    }
}
