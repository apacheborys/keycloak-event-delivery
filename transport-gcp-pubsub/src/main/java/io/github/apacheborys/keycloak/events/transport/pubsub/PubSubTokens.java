package io.github.apacheborys.keycloak.events.transport.pubsub;

import com.google.auth.oauth2.AccessToken;
import com.google.auth.oauth2.GoogleCredentials;
import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Access tokens for Pub/Sub from Application Default Credentials (the server's service account,
 * workload identity, or {@code GOOGLE_APPLICATION_CREDENTIALS}); never from realm settings. The
 * library caches a token until shortly before it expires.
 */
interface PubSubTokens extends AutoCloseable {

    /**
     * A bearer token, within the timeout.
     *
     * @throws IOException if no credentials are found or Google refuses them
     * @throws TimeoutException if the token did not come in time
     */
    String token(Duration timeout) throws IOException, TimeoutException, InterruptedException;

    @Override
    void close();

    static PubSubTokens system() {
        return new Google();
    }

    /**
     * The default implementation: lookups and refreshes run on one thread, bounded by the caller.
     */
    final class Google implements PubSubTokens {
        static final String SCOPE = "https://www.googleapis.com/auth/pubsub";

        private final ExecutorService refresher =
                Executors.newSingleThreadExecutor(
                        r -> {
                            Thread thread = new Thread(r, "event-delivery-pubsub-token");
                            thread.setDaemon(true);
                            return thread;
                        });
        private volatile GoogleCredentials credentials;

        @Override
        public String token(Duration timeout)
                throws IOException, TimeoutException, InterruptedException {
            Future<String> token = refresher.submit(this::fetch);
            try {
                return token.get(Math.max(1, timeout.toMillis()), TimeUnit.MILLISECONDS);
            } catch (ExecutionException e) {
                if (e.getCause() instanceof IOException io) {
                    throw io;
                }
                throw new IOException("token lookup failed", e.getCause());
            } catch (TimeoutException e) {
                token.cancel(true);
                throw e;
            }
        }

        private String fetch() throws IOException {
            GoogleCredentials current = credentials;
            if (current == null) {
                current = GoogleCredentials.getApplicationDefault().createScoped(List.of(SCOPE));
                credentials = current;
            }
            current.refreshIfExpired();
            AccessToken token = current.getAccessToken();
            if (token == null) {
                throw new IOException("the credentials gave no access token");
            }
            return token.getTokenValue();
        }

        @Override
        public void close() {
            refresher.shutdownNow();
        }
    }
}
