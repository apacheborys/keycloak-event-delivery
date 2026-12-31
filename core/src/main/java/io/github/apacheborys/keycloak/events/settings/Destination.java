package io.github.apacheborys.keycloak.events.settings;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.keycloak.component.ComponentModel;
import org.keycloak.models.RealmModel;
import org.keycloak.services.ui.extend.UiPageProvider;

/**
 * One place a realm's events go (ADR 0018, TDD-009 §4.1): a component of the page "Event
 * destinations", or the realm's tab of 0.2, read as the destination {@code default}.
 *
 * @param id the component id, stored with each outbox row
 * @param name the destination's name, for the metrics and the log
 * @param settings its settings
 */
public record Destination(String id, String name, DeliverySettings settings) {

    /** The name the tab of 0.2 is shown under. */
    public static final String DEFAULT = "default";

    public Destination {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(settings, "settings");
    }

    /** Every destination of a realm, enabled or not: the page's components, then the tab of 0.2. */
    public static List<Destination> of(RealmModel realm) {
        List<Destination> all = new ArrayList<>();
        realm.getComponentsStream(realm.getId(), UiPageProvider.class.getName())
                .filter(c -> EventDestinationsPage.ID.equals(c.getProviderId()))
                .map(Destination::fromPage)
                .forEach(all::add);
        EventDeliveryTab.componentOf(realm).map(Destination::fromTab).ifPresent(all::add);
        return List.copyOf(all);
    }

    /** The realm's destination with this component id, if it still exists. */
    public static Optional<Destination> byId(RealmModel realm, String id) {
        if (id == null) {
            return Optional.empty();
        }
        ComponentModel component = realm.getComponent(id);
        if (component == null || !realm.getId().equals(component.getParentId())) {
            return Optional.empty();
        }
        if (EventDestinationsPage.ID.equals(component.getProviderId())
                && UiPageProvider.class.getName().equals(component.getProviderType())) {
            return Optional.of(fromPage(component));
        }
        if (EventDeliveryTab.ID.equals(component.getProviderId())) {
            return Optional.of(fromTab(component));
        }
        return Optional.empty();
    }

    private static Destination fromPage(ComponentModel component) {
        String name = component.get(EventDestinationsPage.NAME);
        return new Destination(
                component.getId(),
                name == null || name.isBlank() ? component.getId() : name.trim(),
                DeliverySettings.parse(component.getConfig()));
    }

    private static Destination fromTab(ComponentModel component) {
        return new Destination(
                component.getId(), DEFAULT, DeliverySettings.parse(component.getConfig()));
    }

    /** Never prints the settings' values: they may hold a secret. */
    @Override
    public String toString() {
        return "Destination[id=" + id + ", name=" + name + ", " + settings + "]";
    }
}
