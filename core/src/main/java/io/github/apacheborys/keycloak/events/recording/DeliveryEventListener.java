package io.github.apacheborys.keycloak.events.recording;

import io.github.apacheborys.keycloak.events.envelope.Envelope;
import io.github.apacheborys.keycloak.events.envelope.EnvelopeMapper;
import io.github.apacheborys.keycloak.events.settings.Destination;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import org.jboss.logging.Logger;
import org.keycloak.events.Event;
import org.keycloak.events.EventListenerProvider;
import org.keycloak.events.admin.AdminEvent;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RealmModel;

/**
 * Records mapped events of realms with delivery on (TDD-004 §4.2). It does no network I/O and holds
 * no lock: the row is written after commit, and sending is the dispatcher's job.
 */
class DeliveryEventListener implements EventListenerProvider {

    private static final Logger LOG = Logger.getLogger(DeliveryEventListener.class);

    private static final Set<String> ADMIN_RESOURCES =
            Set.of("USER", "REALM_ROLE_MAPPING", "CLIENT_ROLE_MAPPING", "GROUP_MEMBERSHIP");

    private final KeycloakSession session;
    private final OutboxWriter writer;

    DeliveryEventListener(KeycloakSession session, OutboxWriter writer) {
        this.session = session;
        this.writer = writer;
    }

    @Override
    public void onEvent(Event event) {
        if (event.getType() == null
                || EnvelopeMapper.typeOfUserEvent(event.getType().name()).isEmpty()) {
            return;
        }
        record(event.getRealmId(), realm -> EnvelopeMapper.map(event, realm.getName()));
    }

    @Override
    public void onEvent(AdminEvent event, boolean includeRepresentation) {
        if (!ADMIN_RESOURCES.contains(event.getResourceTypeAsString())) {
            return;
        }
        record(event.getRealmId(), realm -> EnvelopeMapper.map(event, realm.getName()));
    }

    private void record(String realmId, Function<RealmModel, Optional<Envelope>> mapping) {
        try {
            RealmModel realm = realmId == null ? null : session.realms().getRealm(realmId);
            if (realm == null) {
                return;
            }
            List<Destination> destinations =
                    Destination.of(realm).stream().filter(d -> d.settings().enabled()).toList();
            if (destinations.isEmpty()) {
                return;
            }
            mapping.apply(realm)
                    .ifPresent(
                            envelope -> {
                                List<OutboxRow> rows = rows(envelope, realm, destinations);
                                if (!rows.isEmpty()) {
                                    writer.recordAfterCommit(session, rows, realm.getName());
                                }
                            });
        } catch (RuntimeException e) {
            // The request must never fail because of delivery.
            LOG.errorf("An event of realm %s was not recorded: %s", realmId, e);
        }
    }

    /** One row per destination that records this event type, all with the same payload. */
    static List<OutboxRow> rows(
            Envelope envelope, RealmModel realm, List<Destination> destinations) {
        List<OutboxRow> rows = new ArrayList<>(destinations.size());
        String payload = null;
        long now = System.currentTimeMillis();
        for (Destination destination : destinations) {
            if (!destination.settings().records(envelope.type())) {
                continue;
            }
            if (payload == null) {
                payload = EnvelopeMapper.payload(envelope);
            }
            rows.add(
                    new OutboxRow(
                            UUID.randomUUID().toString(),
                            envelope.id(),
                            destination.id(),
                            realm.getId(),
                            envelope.userId(),
                            envelope.type().wireName(),
                            payload,
                            now));
        }
        return rows;
    }

    @Override
    public void close() {
        // Nothing to release.
    }
}
