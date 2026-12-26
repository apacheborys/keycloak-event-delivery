/**
 * The delivery transport SPI (keycloak-cluster ADR 0014, TDD-004 §4.4).
 *
 * <p>A transport only sends: it gets one realm's settings and a batch of outbox messages, and
 * reports for each message whether it was delivered, should be retried, or is dead. Leases,
 * backoff, the circuit breaker, dead letters and retention belong to the dispatcher and are the
 * same for every transport.
 */
package io.github.apacheborys.keycloak.events.transport;
