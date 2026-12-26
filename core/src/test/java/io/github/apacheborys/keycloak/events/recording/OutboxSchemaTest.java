package io.github.apacheborys.keycloak.events.recording;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.apacheborys.keycloak.events.settings.EventDeliveryTab;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.keycloak.connections.jpa.entityprovider.JpaEntityProviderFactory;
import org.keycloak.events.EventListenerProviderFactory;
import org.keycloak.services.ui.extend.UiTabProviderFactory;

class OutboxSchemaTest {

    @Test
    void handsKeycloakTheChangelog() {
        OutboxSchema schema = new OutboxSchema();
        assertEquals("event-delivery", schema.getId());
        assertEquals("event-delivery", schema.getFactoryId());
        assertEquals(1, schema.getEntities().size());
        assertSame(schema, schema.create(null));
        assertNotNull(getClass().getClassLoader().getResource(schema.getChangelogLocation()));
        schema.init(null);
        schema.postInit(null);
        schema.close();
    }

    @Test
    void registersEveryProvider() throws IOException {
        assertTrue(
                registered(EventListenerProviderFactory.class, DeliveryEventListenerFactory.class));
        assertTrue(registered(UiTabProviderFactory.class, EventDeliveryTab.class));
        assertTrue(registered(JpaEntityProviderFactory.class, OutboxSchema.class));
    }

    /** Reads the service files, without loading Keycloak's own providers. */
    private static boolean registered(Class<?> service, Class<?> provider) throws IOException {
        var files =
                OutboxSchemaTest.class
                        .getClassLoader()
                        .getResources("META-INF/services/" + service.getName());
        while (files.hasMoreElements()) {
            try (var in = files.nextElement().openStream()) {
                String text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                if (text.lines().map(String::trim).anyMatch(provider.getName()::equals)) {
                    return true;
                }
            }
        }
        return false;
    }
}
