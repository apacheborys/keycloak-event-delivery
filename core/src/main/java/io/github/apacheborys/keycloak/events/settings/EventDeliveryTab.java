package io.github.apacheborys.keycloak.events.settings;

import io.github.apacheborys.keycloak.events.envelope.EnvelopeType;
import io.github.apacheborys.keycloak.events.transport.InvalidSettingsException;
import io.github.apacheborys.keycloak.events.transport.OperatorPolicy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.jboss.logging.Logger;
import org.keycloak.Config;
import org.keycloak.component.ComponentModel;
import org.keycloak.component.ComponentValidationException;
import org.keycloak.events.EventListenerProviderFactory;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.KeycloakSessionFactory;
import org.keycloak.models.RealmModel;
import org.keycloak.provider.ProviderConfigProperty;
import org.keycloak.provider.ProviderConfigurationBuilder;
import org.keycloak.services.ui.extend.UiTabProvider;
import org.keycloak.services.ui.extend.UiTabProviderFactory;

/**
 * The "Event delivery" tab in Realm settings (TDD-004 §4.5). Its values are one component of the
 * realm; without the console's {@code declarative-ui} feature the same component is managed over
 * the Admin REST API.
 */
public class EventDeliveryTab implements UiTabProvider, UiTabProviderFactory<ComponentModel> {

    /** The provider id. The console shows it as the tab title. */
    public static final String ID = "Event delivery";

    /** The listener's id, added to a realm's event listeners where Keycloak has no global ones. */
    public static final String LISTENER_ID = "event-delivery";

    private static final Logger LOG = Logger.getLogger(EventDeliveryTab.class);

    private static final boolean GLOBAL_LISTENERS =
            Arrays.stream(EventListenerProviderFactory.class.getMethods())
                    .anyMatch(m -> "isGlobal".equals(m.getName()));

    static final boolean GLOBAL = GLOBAL_LISTENERS;

    private final boolean globalListeners;
    private volatile Transports transports =
            new Transports(List.of(), f -> new OperatorPolicy(Map.of()));
    private volatile List<ProviderConfigProperty> properties = buildProperties(transports);

    public EventDeliveryTab() {
        this(GLOBAL_LISTENERS);
    }

    EventDeliveryTab(boolean globalListeners) {
        this.globalListeners = globalListeners;
    }

    /**
     * The realm's tab component, if it has one: since 0.3 it is read as the destination {@code
     * default}.
     */
    public static Optional<ComponentModel> componentOf(RealmModel realm) {
        return realm.getComponentsStream(realm.getId(), UiTabProvider.class.getName())
                .filter(c -> ID.equals(c.getProviderId()))
                .findFirst();
    }

    @Override
    public String getId() {
        return ID;
    }

    @Override
    public String getPath() {
        return "/:realm/realm-settings/:tab?";
    }

    @Override
    public Map<String, String> getParams() {
        return Map.of("tab", "event-delivery");
    }

    @Override
    public String getHelpText() {
        return "Where Keycloak sends this realm's user and admin events. Events are queued and sent"
                + " in the background with the settings in force at send time.";
    }

    @Override
    public List<ProviderConfigProperty> getConfigProperties() {
        return List.copyOf(properties);
    }

    @Override
    public void validateConfiguration(
            KeycloakSession session, RealmModel realm, ComponentModel model)
            throws ComponentValidationException {
        boolean another =
                realm.getComponentsStream(realm.getId(), UiTabProvider.class.getName())
                        .anyMatch(
                                c ->
                                        ID.equals(c.getProviderId())
                                                && !c.getId().equals(model.getId()));
        if (another) {
            throw new ComponentValidationException(
                    "This realm already has event delivery settings; update them instead.");
        }
        validateTransport(transports, realm, DeliverySettings.parse(model.getConfig()));
    }

    /** Checks enabled settings against the installed transport and its operator policy. */
    static void validateTransport(
            Transports transports, RealmModel realm, DeliverySettings settings)
            throws ComponentValidationException {
        if (!settings.enabled()) {
            return;
        }
        var factory =
                transports
                        .factory(settings.transport())
                        .orElseThrow(
                                () ->
                                        new ComponentValidationException(
                                                "Choose an installed transport: "
                                                        + transports.ids()));
        try {
            factory.validate(
                    settings.forTransport(realm.getId()).orElseThrow(),
                    transports.policy(settings.transport()));
        } catch (InvalidSettingsException e) {
            // Keycloak formats the message with MessageFormat: pass the transport's text as a
            // parameter, so braces or quotes in it are shown as written.
            throw new ComponentValidationException("{0}", e.getMessage());
        }
    }

    @Override
    public void onCreate(KeycloakSession session, RealmModel realm, ComponentModel model) {
        ensureListener(globalListeners, realm, DeliverySettings.parse(model.getConfig()));
    }

    @Override
    public void onUpdate(
            KeycloakSession session,
            RealmModel realm,
            ComponentModel oldModel,
            ComponentModel newModel) {
        ensureListener(globalListeners, realm, DeliverySettings.parse(newModel.getConfig()));
    }

    /**
     * Keycloak 26.8 calls global listeners for every realm. Older versions call only the listeners
     * a realm names, so enabling delivery there adds ours to the realm's list.
     */
    static void ensureListener(
            boolean globalListeners, RealmModel realm, DeliverySettings settings) {
        if (globalListeners || !settings.enabled()) {
            return;
        }
        Set<String> listeners = new LinkedHashSet<>(realm.getEventsListenersStream().toList());
        if (listeners.add(LISTENER_ID)) {
            realm.setEventsListeners(listeners);
            LOG.infof("Added the %s event listener to realm %s", LISTENER_ID, realm.getName());
        }
    }

    @Override
    public ComponentModel create(KeycloakSession session, ComponentModel model) {
        return model;
    }

    @Override
    public void init(Config.Scope config) {
        // No server-wide options of its own: the operator policy belongs to each transport.
    }

    @Override
    public void postInit(KeycloakSessionFactory factory) {
        useTransports(Transports.load(factory));
    }

    /** Rebuilds the tab's fields from the installed transports. */
    void useTransports(Transports installed) {
        this.transports = installed;
        this.properties = buildProperties(installed);
    }

    static List<ProviderConfigProperty> buildProperties(Transports installed) {
        List<String> eventNames =
                Arrays.stream(EnvelopeType.values()).map(EnvelopeType::wireName).toList();
        List<ProviderConfigProperty> list =
                new ArrayList<>(
                        ProviderConfigurationBuilder.create()
                                .property()
                                .name(DeliverySettings.ENABLED)
                                .label("Enabled")
                                .type(ProviderConfigProperty.BOOLEAN_TYPE)
                                .defaultValue("false")
                                .helpText("Record this realm's events and deliver them.")
                                .add()
                                .property()
                                .name(DeliverySettings.TRANSPORT)
                                .label("Transport")
                                .type(ProviderConfigProperty.LIST_TYPE)
                                .options(installed.ids())
                                .helpText(
                                        "Where events go. The fields below are for this transport.")
                                .add()
                                .property()
                                .name(DeliverySettings.EVENTS)
                                .label("Events")
                                .type(ProviderConfigProperty.MULTIVALUED_LIST_TYPE)
                                .options(eventNames)
                                .helpText(
                                        "The event types to deliver. Leave empty for all of them.")
                                .add()
                                .build());
        installed.factories().forEach(f -> list.addAll(f.realmSettings()));
        return List.copyOf(list);
    }

    @Override
    public void close() {
        // Nothing to release.
    }
}
