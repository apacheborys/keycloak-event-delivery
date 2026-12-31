package io.github.apacheborys.keycloak.events.settings;

import io.github.apacheborys.keycloak.events.transport.OperatorPolicy;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.jboss.logging.Logger;
import org.keycloak.Config;
import org.keycloak.component.ComponentModel;
import org.keycloak.component.ComponentValidationException;
import org.keycloak.connections.jpa.JpaConnectionProvider;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.KeycloakSessionFactory;
import org.keycloak.models.RealmModel;
import org.keycloak.provider.ProviderConfigProperty;
import org.keycloak.provider.ProviderConfigurationBuilder;
import org.keycloak.services.ui.extend.UiPageProvider;
import org.keycloak.services.ui.extend.UiPageProviderFactory;

/**
 * The page "Event destinations" (ADR 0018, TDD-009 §4.1): each component is one destination of the
 * realm, with a name, a transport and that transport's settings. Without the console's {@code
 * declarative-ui} feature the same components are managed over the Admin REST API.
 */
public class EventDestinationsPage
        implements UiPageProvider, UiPageProviderFactory<ComponentModel> {

    /** The provider id. The console shows it as the page title. */
    public static final String ID = "Event destinations";

    /** The destination's name: the first setting, so the console lists destinations by it. */
    public static final String NAME = "name";

    static final int NAME_MAX = 64;

    static final String DELETE_ROWS = "DELETE FROM EVD_OUTBOX WHERE DESTINATION_ID = ?1";

    private static final Logger LOG = Logger.getLogger(EventDestinationsPage.class);

    private final boolean globalListeners;
    private volatile Transports transports =
            new Transports(List.of(), f -> new OperatorPolicy(Map.of()));
    private volatile List<ProviderConfigProperty> properties = buildProperties(transports);

    public EventDestinationsPage() {
        this(EventDeliveryTab.GLOBAL);
    }

    EventDestinationsPage(boolean globalListeners) {
        this.globalListeners = globalListeners;
    }

    @Override
    public String getId() {
        return ID;
    }

    @Override
    public String getHelpText() {
        return "Where Keycloak sends this realm's user and admin events. Each destination receives"
                + " every event on its own: one that is down does not delay the others.";
    }

    @Override
    public List<ProviderConfigProperty> getConfigProperties() {
        return List.copyOf(properties);
    }

    @Override
    public void validateConfiguration(
            KeycloakSession session, RealmModel realm, ComponentModel model)
            throws ComponentValidationException {
        String name = model.get(NAME);
        if (name == null || name.isBlank()) {
            throw new ComponentValidationException("Give the destination a name.");
        }
        String trimmed = name.trim();
        if (trimmed.length() > NAME_MAX) {
            throw new ComponentValidationException(
                    "The name is longer than {0} characters.", NAME_MAX);
        }
        if (Destination.DEFAULT.equals(trimmed)) {
            throw new ComponentValidationException(
                    "The name \"default\" is kept for the settings of the Event delivery tab.");
        }
        boolean taken =
                Destination.of(realm).stream()
                        .anyMatch(d -> !d.id().equals(model.getId()) && d.name().equals(trimmed));
        if (taken) {
            throw new ComponentValidationException(
                    "This realm already has a destination with this name.");
        }
        EventDeliveryTab.validateTransport(
                transports, realm, DeliverySettings.parse(model.getConfig()));
    }

    @Override
    public void onCreate(KeycloakSession session, RealmModel realm, ComponentModel model) {
        EventDeliveryTab.ensureListener(
                globalListeners, realm, DeliverySettings.parse(model.getConfig()));
    }

    @Override
    public void onUpdate(
            KeycloakSession session,
            RealmModel realm,
            ComponentModel oldModel,
            ComponentModel newModel) {
        EventDeliveryTab.ensureListener(
                globalListeners, realm, DeliverySettings.parse(newModel.getConfig()));
    }

    /** A deleted destination's rows go with it: nothing would ever send them. */
    @Override
    public void preRemove(KeycloakSession session, RealmModel realm, ComponentModel model) {
        int deleted =
                session.getProvider(JpaConnectionProvider.class)
                        .getEntityManager()
                        .createNativeQuery(DELETE_ROWS)
                        .setParameter(1, model.getId())
                        .executeUpdate();
        if (deleted > 0) {
            LOG.infof(
                    "Deleted %d events of the removed destination %s of realm %s",
                    deleted, model.get(NAME), realm.getName());
        }
    }

    @Override
    public void init(Config.Scope config) {
        // No server-wide options of its own: the operator policy belongs to each transport.
    }

    @Override
    public void postInit(KeycloakSessionFactory factory) {
        useTransports(Transports.load(factory));
    }

    /** Rebuilds the page's fields from the installed transports. */
    void useTransports(Transports installed) {
        this.transports = installed;
        this.properties = buildProperties(installed);
    }

    static List<ProviderConfigProperty> buildProperties(Transports installed) {
        List<ProviderConfigProperty> list =
                new ArrayList<>(
                        ProviderConfigurationBuilder.create()
                                .property()
                                .name(NAME)
                                .label("Name")
                                .type(ProviderConfigProperty.STRING_TYPE)
                                .required(true)
                                .helpText("A name for this destination, unique in the realm.")
                                .add()
                                .build());
        list.addAll(EventDeliveryTab.buildProperties(installed));
        return List.copyOf(list);
    }

    @Override
    public void close() {
        // Nothing to release.
    }
}
