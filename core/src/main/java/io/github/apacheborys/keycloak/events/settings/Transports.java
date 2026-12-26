package io.github.apacheborys.keycloak.events.settings;

import io.github.apacheborys.keycloak.events.transport.DeliveryTransport;
import io.github.apacheborys.keycloak.events.transport.DeliveryTransportFactory;
import io.github.apacheborys.keycloak.events.transport.EventDeliveryTransportSpi;
import io.github.apacheborys.keycloak.events.transport.OperatorPolicy;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.function.Function;
import org.keycloak.Config;
import org.keycloak.models.KeycloakSessionFactory;
import org.keycloak.provider.ProviderConfigProperty;

/**
 * The transports installed on this server, each with the operator policy set for it at start
 * (TDD-004 §4.7): the values of the options the transport declares in {@code getConfigMetadata()},
 * read from {@code spi-event-delivery-transport-<id>-*}.
 */
public final class Transports {

    private final Map<String, DeliveryTransportFactory> factories;
    private final Map<String, OperatorPolicy> policies;

    Transports(
            List<DeliveryTransportFactory> factories,
            Function<DeliveryTransportFactory, OperatorPolicy> policyOf) {
        Map<String, DeliveryTransportFactory> byId = new TreeMap<>();
        Map<String, OperatorPolicy> policyById = new HashMap<>();
        for (DeliveryTransportFactory factory : factories) {
            byId.put(factory.getId(), factory);
            policyById.put(factory.getId(), policyOf.apply(factory));
        }
        this.factories = byId;
        this.policies = policyById;
    }

    /** The transports registered with Keycloak, after their factories are initialised. */
    public static Transports load(KeycloakSessionFactory sessionFactory) {
        return new Transports(
                sessionFactory
                        .getProviderFactoriesStream(DeliveryTransport.class)
                        .map(DeliveryTransportFactory.class::cast)
                        .toList(),
                factory ->
                        policyOf(
                                factory,
                                Config.scope(EventDeliveryTransportSpi.NAME, factory.getId())));
    }

    /** The values set for the options a transport declares. */
    static OperatorPolicy policyOf(DeliveryTransportFactory factory, Config.Scope scope) {
        Map<String, String> options = new HashMap<>();
        List<ProviderConfigProperty> declared = factory.getConfigMetadata();
        for (ProviderConfigProperty option :
                declared == null ? List.<ProviderConfigProperty>of() : declared) {
            String value = scope.get(option.getName());
            if (value != null) {
                options.put(option.getName(), value);
            }
        }
        return new OperatorPolicy(options);
    }

    /** The ids, sorted. */
    public List<String> ids() {
        return List.copyOf(factories.keySet());
    }

    /** All factories, sorted by id. */
    public List<DeliveryTransportFactory> factories() {
        return List.copyOf(factories.values());
    }

    public Optional<DeliveryTransportFactory> factory(String id) {
        return Optional.ofNullable(factories.get(id));
    }

    /** The operator policy for a transport; empty options if the id is unknown. */
    public OperatorPolicy policy(String id) {
        return policies.getOrDefault(id, new OperatorPolicy(Map.of()));
    }
}
