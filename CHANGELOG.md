# Changelog

All notable changes to this project are documented here. The format follows
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and the project uses [Semantic Versioning](https://semver.org/).

## [Unreleased]

## [0.3.0] - 2026-12-31

### Added

- Several destinations per realm (keycloak-cluster ADR 0018, TDD-009). A new provider, *Event destinations*: a page
  in the admin console under Configure, or components over the Admin REST API, one per destination, each with a
  name, a transport and its settings. Each event gets one outbox row per enabled destination; each destination is
  delivered, ordered per user, retried, bounded and paused on its own, so one that is down never delays another.
- Deleting a destination deletes its waiting events.
- Metrics and log lines of delivery name the destination (`destination` tag).
- A transport that throws is logged at WARN with the exception, the destination and the number of events retried;
  before, only the retry reason "transport error: <class>" said so.

### Changed

- Schema: changeSet `evd-outbox-4` adds `DESTINATION_ID` and `EVENT_ID` to `EVD_OUTBOX`, and two indexes led by
  the destination. `ID` is now the row's own id; transports still receive the event id. Rows waiting at the upgrade
  are kept and delivered: they belong to the realm's tab.
- `max-rows-per-realm` bounds each destination's pending events.
- The changeSet and the upgrade are tested on PostgreSQL (Keycloak 26.8.4); the fill of `DESTINATION_ID` uses a
  correlated subquery, not yet tried on other databases.

### Upgrade from 0.2

- Nothing to set up: the tab *Event delivery* of a realm is read as its destination `default`, and is never written
  to. Waiting events are delivered after the upgrade.
- A waiting row whose realm had no tab at the upgrade cannot be sent; housekeeping marks it dead with "no
  destination".
- **The way back to 0.2** needs an empty outbox: 0.2 would send a 0.3 row's own id as the event id. Wait until
  `EVD_OUTBOX` has no `PENDING` rows (or delete them, and let the apps' catch-up repair what they carried), stop
  Keycloak, then put back the 0.2 jars. 0.2 ignores the page's destinations and keeps only the tab.

## [0.2.0] - 2026-12-28

### Fixed

- Order per user. A user's events could arrive out of order on every transport: a retried event was overtaken by
  the user's next one, and two nodes could send a user's events at once. The dispatcher now claims rows oldest
  first, and holds a user's row while an earlier row of that user is pending outside the claim. A failing event
  holds that user's later events until it is delivered or dead. (keycloak-cluster post-M6 audit B1, TASK-068.)
- `aws-sqs`: on a FIFO queue a call carries at most one event per message group, so SQS refusing one entry of a
  call cannot swap two of a user's events.

### Changed

- Schema: two indexes on `EVD_OUTBOX`, added by new changeSets (`evd-outbox-2`, `evd-outbox-3`): realm, user and
  creation time for the order check, and status and creation time for the oldest-first claim. With 100 000
  pending rows the claim takes 0.4 ms (PostgreSQL 17).

## [0.1.0] - 2026-12-27

### Added

- Build: a Maven multi-module project (Java 17) with the quality gates of the legacy-hash extension (Spotless,
  SpotBugs with Find Security Bugs, JaCoCo floor, enforcer, reproducible jars), built against Keycloak 26.0.5
  and 26.8.4.
- Core: the `event-delivery-transport` SPI. A transport sends one realm's batch and reports, per message,
  delivered, retry (with an optional hint) or dead.
- Core: realm settings in one component per realm, edited in Realm settings → *Event delivery* (with the
  console's `declarative-ui` feature) or over the Admin REST API, validated by the chosen transport.
- Core: the `event-delivery` listener maps user and admin events about users to envelope v1, with Keycloak's
  event id, and writes them to the `EVD_OUTBOX` table after commit, in a transaction of its own with a 200 ms
  timeout (`outbox-timeout-ms`). A failure is logged and counted and never fails the request.
- Metrics: `event_delivery_recorded_total` and `event_delivery_record_failures_total` per realm.
- Core: the dispatcher. Each node claims due rows with a lease and `SKIP LOCKED`, sends them outside any
  transaction on a bounded pool, and settles the results: delete, retry with full-jitter backoff (15 min cap,
  or the target's hint), or dead after `max-attempts`. A circuit breaker pauses a failing realm for 60 s.
  Housekeeping deletes old dead rows and rows of deleted realms, and bounds each realm's pending rows.
- Metrics: delivered, retried, dead and dropped counters, and the outbox depth gauge, per realm.
- Transport SPI: `send` takes the deadline by which the dispatcher needs the results.
- Core: the `http` transport. One signed POST per event (`X-Keycloak-Signature`, HMAC-SHA256 with a timestamp;
  test vectors in `docs/signature-vectors.json`); 2xx delivered, 408/429/5xx retried with `Retry-After`, other
  statuses dead; redirects not followed. The operator policy (`allowed-hosts`, `allow-private-addresses`,
  `require-https`) is checked on save and before each send, against the address actually connected to.
- Core: the database is identified at the first write, so on Keycloak 26.0 with a fresh database the PostgreSQL
  timeouts apply without a restart. Batches that fail while Keycloak starts are logged as warnings.
- `transport-gcp-pubsub`: the `gcp-pubsub` transport, a jar of its own with Google's auth library shaded. REST
  `topics.publish`, 100 messages per call, the envelope as data with `eventId`, `type`, `realm`, `occurredAt`
  attributes; the user id as ordering key when the realm turns ordering on. Tokens only from Application Default
  Credentials, and only over https. Operator policy `allowed-projects` and `endpoint-override`.
- Core: `MessageAttributes`, the attributes queue and topic transports put next to the envelope.
- `transport-aws-sqs`: the `aws-sqs` transport, a jar of its own with the AWS SDK shaded. `SendMessageBatch`
  with the envelope as body and `eventId`, `type`, `realm`, `occurredAt` attributes; on a FIFO queue the user id
  as message group and the event id as deduplication id. Credentials only from the AWS default chain. Operator
  policy `allowed-accounts`, `allowed-regions` and `endpoint-override`; queue URLs outside AWS are refused unless
  the operator sets an endpoint.
- Docs: mapping vectors (`docs/mapping-vectors.json`), stored Keycloak events in and envelopes out, shared with the
  PHP client's stored-event mapper.
