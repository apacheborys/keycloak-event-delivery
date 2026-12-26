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
| `core` | `keycloak-event-delivery-<v>.jar` | Today: the transport SPI (`event-delivery-transport`), the realm settings, the listener and the outbox. To come: dispatcher, `http` transport |
| `transport-aws-sqs` (to come) | `keycloak-event-delivery-aws-sqs-<v>.jar` | SQS transport, AWS SDK shaded |
| `transport-gcp-pubsub` (to come) | `keycloak-event-delivery-gcp-pubsub-<v>.jar` | Pub/Sub transport, Google auth library shaded |

The core has no third-party dependencies. A new target is a new jar that implements the SPI.

## Install

1. Copy the core jar, and the jar of each transport you use, into Keycloak's `providers/`, then run `kc.sh build`
   (or start with `--optimized` off).
2. Start Keycloak. At the first start, Keycloak creates the `EVD_OUTBOX` table with the extension's Liquibase
   changelog. The log then shows `Event delivery recording ready (outbox timeout 200 ms)`.
3. Keycloak warns that the extension implements internal SPIs (`eventsListener`, `jpa-entity-provider`,
   `ui-tab`). That is expected: each supported Keycloak version is built and tested.

Supported: Keycloak 26.0.5 to 26.8.4.

## Realm settings

Each realm has one settings component. Delivery is off until it is enabled there.

| Field | Meaning |
|---|---|
| `enabled` | Record this realm's events |
| `transport` | One of the installed transports; required when enabled |
| `events` | The envelope types to record; empty means all of them |
| `<transport>.*` | The chosen transport's own fields, for example `http.url` |

**In the console.** Realm settings → *Event delivery*. The tab appears only when the console's experimental
`declarative-ui` feature is on (`--features=declarative-ui`).

**Over the Admin REST API** (also realm import, or Terraform), with any Keycloak setup:

```sh
curl -X POST "$KC/admin/realms/demo/components" -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' -d '{
    "name": "Event delivery",
    "providerId": "Event delivery",
    "providerType": "org.keycloak.services.ui.extend.UiTabProvider",
    "parentId": "<realm id>",
    "config": { "enabled": ["true"], "transport": ["http"], "events": ["user.created", "user.deleted"] }
  }'
```

To change the settings, `PUT` the same component by its id; a second component in the same realm is refused.
Saving validates the transport's fields and the operator's limits, and an invalid value is refused with its
reason.

**Event listener.** On Keycloak 26.8 and later the listener runs for every realm, and returns at once where
delivery is off. On older versions Keycloak calls only the listeners a realm names, so enabling delivery adds
`event-delivery` to the realm's event listeners (Realm settings → Events).

**Secrets.** The console and the API mask secret fields, but a full `kc.sh export` writes them in clear. Store a
vault reference such as `${vault.events-secret}` instead of the secret itself.

## What is recorded

User and admin events about users, mapped to [envelope v1](docs/envelope-v1.json): `user.created`,
`user.updated`, `user.email_changed`, `user.email_verified`, `user.password_changed`, `user.deleted`,
`user.roles_changed`, `user.groups_changed`, `user.locked`. The envelope holds ids and field names only, never
values: no emails, names or previous values. Its `id` is Keycloak's own event id, the same one Keycloak's stored
events carry, so a receiver can deduplicate events that reach it twice.

Recording never slows a request down or makes it fail:
- the row is written after the change commits, in a transaction of its own; a rolled-back change records
  nothing;
- the insert has a statement and lock timeout (`outbox-timeout-ms`, 200 ms by default). On PostgreSQL it is
  exact; on other databases the JPA query timeout applies, which many drivers round up to whole seconds;
- if the insert fails (table locked, missing or full), the request still succeeds. The failure is logged at
  ERROR with the event id and type, never the payload, and counted.

Metrics, on Keycloak's management port when `metrics-enabled` is on: `event_delivery_recorded_total` and
`event_delivery_record_failures_total`, tagged by realm.

## Options

| Option | Default | Meaning |
|---|---|---|
| `outbox-timeout-ms` of the `events-listener` SPI, provider `event-delivery` | `200` | Statement and lock timeout of the outbox insert, in ms |

Set it with the environment variable `KC_SPI_EVENTS_LISTENER_EVENT_DELIVERY_OUTBOX_TIMEOUT_MS`, which works on
26.0 and 26.8, or with the matching CLI option.

## Uninstall

1. Disable delivery in each realm, or delete its *Event delivery* component.
2. On Keycloak before 26.8, remove `event-delivery` from each realm's event listeners.
3. Remove the jars from `providers/` and run `kc.sh build`.
4. The `EVD_OUTBOX` table and its Liquibase entries stay. Drop them by hand once nothing is left to deliver:
   `DROP TABLE EVD_OUTBOX;` and
   `DELETE FROM DATABASECHANGELOG WHERE ID = 'evd-outbox-1';`.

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
- [ADR 0015](https://github.com/apacheborys/keycloak-cluster/blob/main/docs/architecture/adr/0015-catch-up-through-keycloak-stored-events.md):
  one id for push and catch-up.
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
