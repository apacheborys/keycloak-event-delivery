package io.github.apacheborys.keycloak.events.transport;

import org.keycloak.provider.Provider;
import org.keycloak.provider.ProviderFactory;
import org.keycloak.provider.Spi;

/**
 * Registers the {@code event-delivery-transport} SPI, so transport jars plug in as Keycloak
 * providers.
 */
public final class EventDeliveryTransportSpi implements Spi {

    /**
     * The SPI name: the provider jars and the server options ({@code
     * spi-event-delivery-transport-...}) use it.
     */
    public static final String NAME = "event-delivery-transport";

    @Override
    public boolean isInternal() {
        return false;
    }

    @Override
    public String getName() {
        return NAME;
    }

    @Override
    public Class<? extends Provider> getProviderClass() {
        return DeliveryTransport.class;
    }

    @Override
    @SuppressWarnings("rawtypes")
    public Class<? extends ProviderFactory> getProviderFactoryClass() {
        return DeliveryTransportFactory.class;
    }
}
