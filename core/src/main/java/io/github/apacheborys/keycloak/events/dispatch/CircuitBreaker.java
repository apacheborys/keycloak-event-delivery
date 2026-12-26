package io.github.apacheborys.keycloak.events.dispatch;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A circuit per realm, on this node (TDD-004 §4.3). After a run of retry results the realm's rows
 * are not claimed for a while; the next batch after that probes, and one more retry opens it again.
 */
final class CircuitBreaker {

    static final int THRESHOLD = 5;
    static final long OPEN_MS = 60_000;

    private record State(int retries, long openUntil) {}

    private final Map<String, State> states = new ConcurrentHashMap<>();

    /** Whether the realm's rows may be claimed now. */
    boolean allows(String realmId, long now) {
        State state = states.get(realmId);
        return state == null || now >= state.openUntil();
    }

    /** A delivered or dead result: the target answered, so the run of retries ends. */
    void answered(String realmId) {
        states.remove(realmId);
    }

    /** A retry result; returns true if it opened a closed circuit. */
    boolean retried(String realmId, long now) {
        State old = states.getOrDefault(realmId, new State(0, 0));
        int retries = old.retries() + 1;
        boolean open = retries >= THRESHOLD;
        states.put(realmId, new State(retries, open ? now + OPEN_MS : old.openUntil()));
        return open && now >= old.openUntil();
    }
}
