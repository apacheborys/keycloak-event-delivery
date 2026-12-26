package io.github.apacheborys.keycloak.events.transport;

import java.util.List;
import org.keycloak.provider.ProviderConfigProperty;
import org.keycloak.provider.ProviderFactory;

/**
 * Creates a transport and describes the realm settings it needs. Its id is the transport's name.
 */
public interface DeliveryTransportFactory extends ProviderFactory<DeliveryTransport> {

    /**
     * The fields this transport adds to the realm settings tab. Every name starts with the factory
     * id and a dot, for example {@code http.url}.
     */
    List<ProviderConfigProperty> realmSettings();

    /**
     * Rejects settings that are incomplete, malformed, or outside the operator policy. Runs when
     * the realm settings are saved and again before each send.
     */
    void validate(RealmDeliverySettings settings, OperatorPolicy policy)
            throws InvalidSettingsException;
}
