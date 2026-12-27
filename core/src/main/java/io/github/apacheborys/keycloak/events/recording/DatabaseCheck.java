package io.github.apacheborys.keycloak.events.recording;

import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import org.jboss.logging.Logger;

/**
 * Whether the database is PostgreSQL, asked again until it can be told and then kept. Until then
 * the answer is {@code false}, so the portable JPA query timeout applies.
 */
final class DatabaseCheck implements BooleanSupplier {

    private static final Logger LOG = Logger.getLogger(DatabaseCheck.class);

    private final Supplier<Optional<Boolean>> identify;
    private volatile Boolean known;

    DatabaseCheck(Supplier<Optional<Boolean>> identify) {
        this.identify = identify;
    }

    @Override
    public boolean getAsBoolean() {
        Boolean answer = known;
        if (answer != null) {
            return answer;
        }
        Optional<Boolean> found = identify.get();
        if (found.isEmpty()) {
            return false;
        }
        known = found.get();
        LOG.infof(
                "Event delivery outbox writes use %s",
                found.get() ? "PostgreSQL statement and lock timeouts" : "the JPA query timeout");
        return found.get();
    }
}
