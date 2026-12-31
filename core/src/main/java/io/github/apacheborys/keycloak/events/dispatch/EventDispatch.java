package io.github.apacheborys.keycloak.events.dispatch;

import io.github.apacheborys.keycloak.events.settings.Destination;
import io.github.apacheborys.keycloak.events.settings.Transports;
import io.github.apacheborys.keycloak.events.transport.DeliveryTransportFactory;
import io.github.apacheborys.keycloak.events.transport.RealmDeliverySettings;
import jakarta.persistence.EntityManager;
import java.security.SecureRandom;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import org.jboss.logging.Logger;
import org.keycloak.connections.jpa.JpaConnectionProvider;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.KeycloakSessionFactory;
import org.keycloak.models.RealmModel;
import org.keycloak.models.utils.KeycloakModelUtils;
import org.keycloak.timer.TimerProvider;

/** Wires the dispatcher to Keycloak: transactions, realms, transports and the timer. */
public final class EventDispatch {

    static final String DISPATCH_TASK = "event-delivery-dispatcher";
    static final String HOUSEKEEPING_TASK = "event-delivery-housekeeping";
    static final long HOUSEKEEPING_MS = 60_000;

    private static final Logger LOG = Logger.getLogger(EventDispatch.class);
    private static final SecureRandom RANDOM = new SecureRandom();

    private final KeycloakSessionFactory sessionFactory;
    private final ExecutorService coordinator;
    private final ExecutorService senders;
    private final Dispatcher dispatcher;

    private EventDispatch(KeycloakSessionFactory sessionFactory, DispatcherOptions options) {
        this.sessionFactory = sessionFactory;
        this.coordinator = Executors.newSingleThreadExecutor(threads(DISPATCH_TASK));
        this.senders =
                Executors.newFixedThreadPool(options.threads(), threads("event-delivery-sender"));
        Transports transports = Transports.load(sessionFactory);
        this.dispatcher =
                new Dispatcher(
                        new KeycloakTransactions(sessionFactory, transports),
                        new OutboxStore(options.maxAttempts(), RANDOM::nextDouble),
                        options,
                        new CircuitBreaker(),
                        new DispatchMetrics(),
                        coordinator,
                        senders,
                        System::currentTimeMillis,
                        nodeName());
    }

    /** Starts the dispatcher and housekeeping on this node. */
    public static EventDispatch start(
            KeycloakSessionFactory sessionFactory, DispatcherOptions options) {
        EventDispatch dispatch = new EventDispatch(sessionFactory, options);
        KeycloakModelUtils.runJobInTransaction(
                sessionFactory,
                session -> {
                    TimerProvider timer = session.getProvider(TimerProvider.class);
                    timer.schedule(
                            dispatch.dispatcher::trigger, options.intervalMs(), DISPATCH_TASK);
                    timer.schedule(dispatch::housekeepLater, HOUSEKEEPING_MS, HOUSEKEEPING_TASK);
                });
        return dispatch;
    }

    /** Runs housekeeping on the dispatcher's thread, so Keycloak's timer thread never waits. */
    private void housekeepLater() {
        coordinator.execute(
                () -> {
                    try {
                        dispatcher.housekeep();
                    } catch (RuntimeException e) {
                        LOG.errorf("Event delivery housekeeping failed: %s", e);
                    }
                });
    }

    /** Cancels the timer tasks and stops the threads. */
    public void stop() {
        try {
            KeycloakModelUtils.runJobInTransaction(
                    sessionFactory,
                    session -> {
                        TimerProvider timer = session.getProvider(TimerProvider.class);
                        timer.cancelTask(DISPATCH_TASK);
                        timer.cancelTask(HOUSEKEEPING_TASK);
                    });
        } catch (RuntimeException e) {
            LOG.debugf("Timer tasks not cancelled at shutdown: %s", e);
        }
        coordinator.shutdownNow();
        senders.shutdownNow();
    }

    /** A name unique to this node and start, for the lease owner column (64 characters). */
    static String nodeName() {
        String host = Optional.ofNullable(System.getenv("HOSTNAME")).orElse("node");
        String name = host + "-" + UUID.randomUUID().toString().substring(0, 8);
        return name.length() <= 64 ? name : name.substring(name.length() - 64);
    }

    private static ThreadFactory threads(String prefix) {
        AtomicInteger count = new AtomicInteger();
        return runnable -> {
            Thread thread = new Thread(runnable, prefix + "-" + count.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        };
    }

    /** Transactions over Keycloak sessions. */
    record KeycloakTransactions(KeycloakSessionFactory sessionFactory, Transports transports)
            implements Dispatcher.Transactions {

        @Override
        public <T> T inTransaction(Function<Dispatcher.Work, T> work) {
            return KeycloakModelUtils.runJobInTransactionWithResult(
                    sessionFactory, session -> work.apply(new SessionWork(session, this)));
        }
    }

    /** One transaction's view of Keycloak. */
    record SessionWork(KeycloakSession session, KeycloakTransactions owner)
            implements Dispatcher.Work {

        @Override
        public EntityManager em() {
            return session.getProvider(JpaConnectionProvider.class).getEntityManager();
        }

        @Override
        public Map<String, Dispatcher.Target> targets(List<OutboxStore.Lane> lanes) {
            Map<String, Dispatcher.Target> targets = new LinkedHashMap<>();
            for (OutboxStore.Lane lane : lanes) {
                RealmModel realm = session.realms().getRealm(lane.realmId());
                Optional<Destination> destination =
                        Optional.ofNullable(realm)
                                .flatMap(r -> Destination.byId(r, lane.destinationId()))
                                .filter(d -> d.settings().enabled());
                Optional<RealmDeliverySettings> settings =
                        destination.flatMap(d -> d.settings().forTransport(lane.realmId()));
                Optional<DeliveryTransportFactory> factory =
                        settings.flatMap(s -> owner.transports().factory(s.transport()));
                if (factory.isPresent()) {
                    targets.put(
                            lane.destinationId(),
                            new TransportTarget(
                                    realm.getName(),
                                    destination.get().name(),
                                    factory.get(),
                                    settings.get(),
                                    owner.transports().policy(settings.get().transport()),
                                    owner.sessionFactory()::create));
                }
            }
            return targets;
        }

        @Override
        public boolean destinationExists(OutboxStore.Lane lane) {
            RealmModel realm = session.realms().getRealm(lane.realmId());
            return realm != null && Destination.byId(realm, lane.destinationId()).isPresent();
        }

        @Override
        public String destinationName(OutboxStore.Lane lane) {
            RealmModel realm = session.realms().getRealm(lane.realmId());
            return Optional.ofNullable(realm)
                    .flatMap(r -> Destination.byId(r, lane.destinationId()))
                    .map(Destination::name)
                    .orElse(lane.destinationId());
        }

        @Override
        public boolean realmExists(String realmId) {
            return session.realms().getRealm(realmId) != null;
        }

        @Override
        public String realmName(String realmId) {
            RealmModel realm = session.realms().getRealm(realmId);
            return realm == null ? realmId : realm.getName();
        }
    }
}
