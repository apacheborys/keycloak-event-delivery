package io.github.apacheborys.keycloak.events.transport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ServiceLoader;
import org.junit.jupiter.api.Test;
import org.keycloak.provider.Spi;

class EventDeliveryTransportSpiTest {

    @Test
    void describesTheTransportSpi() {
        var spi = new EventDeliveryTransportSpi();
        assertEquals("event-delivery-transport", spi.getName());
        assertFalse(spi.isInternal());
        assertEquals(DeliveryTransport.class, spi.getProviderClass());
        assertEquals(DeliveryTransportFactory.class, spi.getProviderFactoryClass());
    }

    @Test
    void isRegisteredForKeycloak() {
        assertTrue(
                ServiceLoader.load(Spi.class).stream()
                        .anyMatch(p -> p.type() == EventDeliveryTransportSpi.class));
    }
}
