package io.github.apacheborys.keycloak.events.recording;

import io.github.apacheborys.keycloak.events.envelope.Envelope;
import io.github.apacheborys.keycloak.events.envelope.EnvelopeMapper;
import io.github.apacheborys.keycloak.events.settings.DeliverySettings;
import io.github.apacheborys.keycloak.events.settings.EventDeliveryTab;
import java.util.Optional;
import java.util.Set;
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
            Optional<DeliverySettings> settings = EventDeliveryTab.settingsOf(realm);
            if (settings.isEmpty() || !settings.get().enabled()) {
                return;
            }
            mapping.apply(realm)
                    .filter(envelope -> settings.get().records(envelope.type()))
                    .ifPresent(
                            envelope ->
                                    writer.recordAfterCommit(
                                            session,
                                            new OutboxRow(
                                                    envelope.id(),
                                                    realm.getId(),
                                                    envelope.userId(),
                                                    envelope.type().wireName(),
                                                    EnvelopeMapper.payload(envelope),
                                                    System.currentTimeMillis()),
                                            realm.getName()));
        } catch (RuntimeException e) {
            // The request must never fail because of delivery.
            LOG.errorf("An event of realm %s was not recorded: %s", realmId, e);
        }
    }

    @Override
    public void close() {
        // Nothing to release.
    }
}
