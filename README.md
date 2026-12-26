# Keycloak event delivery

A Keycloak extension that delivers user and admin events to your services without ever slowing Keycloak down.
Each event is recorded in an outbox table right after its change commits. A background dispatcher then delivers
it, with timeouts, retries and a circuit breaker:
- as a signed HTTP webhook;
- to AWS SQS (optional module);
- to GCP Pub/Sub (optional module).

A slow or dead target only delays delivery; it never delays a login. Each realm has its own settings, in Realm
settings → *Event delivery*.

Status: in development (milestone M6). Nothing is released yet.

## Modules

| Module | Jar | Contents |
|---|---|---|
| `core` | `keycloak-event-delivery-<v>.jar` | Today, the transport SPI (`event-delivery-transport`). To come: listener, outbox, dispatcher, `http` transport, realm settings |
| `transport-aws-sqs` (to come) | `keycloak-event-delivery-aws-sqs-<v>.jar` | SQS transport, AWS SDK shaded |
| `transport-gcp-pubsub` (to come) | `keycloak-event-delivery-gcp-pubsub-<v>.jar` | Pub/Sub transport, Google auth library shaded |

The core has no third-party dependencies. A new target is a new jar that implements the SPI.

## Build

```sh
./mvnw verify                                 # oldest supported Keycloak (26.0.5)
./mvnw verify -Dkeycloak.version=26.8.4       # latest supported Keycloak
./mvnw spotless:apply                         # fix formatting
```

`verify` runs every gate:
- formatting (Spotless, google-java-format AOSP);
- SpotBugs with Find Security Bugs; every finding fails the build;
- the JaCoCo coverage floor, which only goes up;
- the enforcer: pinned plugins, Java 17, Maven 3.9;
- reproducible jars.

GitHub Actions minutes are exhausted, so CI runs locally: `make test REPO=keycloak-event-delivery` in
[keycloak-cluster](https://github.com/apacheborys/keycloak-cluster).

## Design

- [ADR 0012](https://github.com/apacheborys/keycloak-cluster/blob/main/docs/architecture/adr/0012-keycloak-webhooks-through-a-transactional-outbox.md):
  outbox and dispatcher.
- [ADR 0013](https://github.com/apacheborys/keycloak-cluster/blob/main/docs/architecture/adr/0013-outbox-row-in-its-own-transaction-after-commit.md):
  the row is written after commit, in its own transaction.
- [ADR 0014](https://github.com/apacheborys/keycloak-cluster/blob/main/docs/architecture/adr/0014-pluggable-delivery-transports-and-realm-settings.md):
  pluggable transports and realm settings.
- [TDD-004](https://github.com/apacheborys/keycloak-cluster/blob/main/docs/architecture/tdd/TDD-004-event-delivery-extension.md):
  the design.
- [EPIC-008](https://github.com/apacheborys/keycloak-cluster/blob/main/docs/backlog/epics/EPIC-008-keycloak-event-webhooks.md):
  delivery.

Receivers for PHP, once released:
- [`keycloak-php-client`](https://github.com/apacheborys/keycloak-php-client): signature check and typed events;
- [`symfony-keycloak-bundle`](https://github.com/apacheborys/symfony-keycloak-bundle): webhook route and catch-up.

The [stack rules](https://github.com/apacheborys/keycloak-cluster/blob/main/docs/stack.md) apply.

## License

MIT, see [LICENSE](LICENSE).
