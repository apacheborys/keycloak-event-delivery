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
| `core` | `keycloak-event-delivery-<v>.jar` | The transport SPI (`event-delivery-transport`), the realm settings, the listener, the outbox, the dispatcher and the `http` transport |
| `transport-aws-sqs` | `keycloak-event-delivery-aws-sqs-<v>.jar` | The `aws-sqs` transport, with the AWS SDK shaded (about 5.5 MB) |
| `transport-gcp-pubsub` | `keycloak-event-delivery-gcp-pubsub-<v>.jar` | The `gcp-pubsub` transport over REST, with Google's auth library shaded (about 7 MB) |

The core has no third-party dependencies. A new target is a new jar that implements the SPI. A transport jar shades
its dependencies under `io.github.apacheborys.keycloak.events.shaded`, so they cannot clash with Keycloak's.

## Install

1. Copy the core jar, and the jar of each transport you use, into Keycloak's `providers/`, then run `kc.sh build`
   (or start with `--optimized` off).
2. Start Keycloak. At the first start, Keycloak creates the `EVD_OUTBOX` table with the extension's Liquibase
   changelog. The log then shows `Event delivery recording ready (outbox timeout 200 ms)`, and at the first
   recorded event `Event delivery outbox writes use PostgreSQL statement and lock timeouts` (or `the JPA query
   timeout` on other databases).
   - On a fresh database, Keycloak 26.0 creates the table only after the extension has started. The dispatcher's
     first batches then fail, and are logged as warnings during the first two minutes.
3. Keycloak warns that the extension implements internal SPIs (`eventsListener`, `jpa-entity-provider`,
   `ui-tab`). That is expected: each supported Keycloak version is built and tested.

Supported: Keycloak 26.0.5 to 26.8.4.

## Realm settings

A realm sends its events to one or more **destinations**. Each destination gets every event on its own: its own
outbox rows, retries, order per user, dead events and circuit breaker, so one destination that is down never
delays another. Delivery is off until a destination is enabled.

| Field | Meaning |
|---|---|
| `name` | The destination's name, unique in the realm; shown in the list, the metrics and the log |
| `enabled` | Send this realm's events to this destination |
| `transport` | One of the installed transports; required when enabled |
| `events` | The envelope types to send; empty means all of them |
| `<transport>.*` | The chosen transport's own fields, for example `http.url` |

**In the console.** *Event destinations*, under Configure: a list of destinations, with Create and a menu per row. The page appears
only when the console's experimental `declarative-ui` feature is on (`--features=declarative-ui`).

**Over the Admin REST API** (also realm import, or Terraform), with any Keycloak setup, one component per
destination:

```sh
curl -X POST "$KC/admin/realms/demo/components" -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' -d '{
    "name": "billing",
    "providerId": "Event destinations",
    "providerType": "org.keycloak.services.ui.extend.UiPageProvider",
    "parentId": "<realm id>",
    "config": { "name": ["billing"], "enabled": ["true"], "transport": ["http"],
                "http.url": ["https://billing.example.com/keycloak/events"], "http.secret": ["${vault.billing-events}"] }
  }'
```

To change a destination, `PUT` its component by id; `DELETE` removes it and its waiting events. Saving validates
the name, the transport's fields and the operator's limits, and an invalid value is refused with its reason.

**The tab of 0.2.** A realm set up with 0.2 has one component of the tab *Event delivery* (Realm settings). 0.3
reads it as one more destination, named `default`, and never writes to it: the realm keeps delivering after the
upgrade, without being set up again. The tab is still there to edit it. To move it to the page, create a
destination with the same settings, then delete the tab's component: while both exist, each event is sent twice to
that target (receivers drop the repeat by the envelope `id`). The tab will be removed in a later version.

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

[docs/mapping-vectors.json](docs/mapping-vectors.json) gives Keycloak events, as its Admin API returns them, with the
envelope each must produce (or none). The listener's tests and the PHP client's stored-event mapper both check
against it, so an event that arrives by push and the same event read back from Keycloak's store look the same.

Recording never slows a request down or makes it fail:
- the row is written after the change commits, in a transaction of its own; a rolled-back change records
  nothing;
- the insert has a statement and lock timeout (`outbox-timeout-ms`, 200 ms by default). On PostgreSQL it is
  exact; on other databases the JPA query timeout applies, which many drivers round up to whole seconds;
- if the insert fails (table locked, missing or full), the request still succeeds. The failure is logged at
  ERROR with the event id and type, never the payload, and counted.

## Delivery

A background dispatcher on every node sends the recorded events through the realm's transport:
- **Claim.** Every `interval-ms`, a node claims up to `batch-size` due rows, oldest first, with a lease
  (`lease-ms`), skipping rows another node holds (`SKIP LOCKED`). Nodes share the work; a row has one owner at a
  time.
- **Order per user.** A user's event is not claimed while an earlier event of the same user is still pending
  outside the claim, for the same destination: waiting for a retry, or being sent by another node. Each user's events therefore leave in
  the order they were recorded, from any node.
  - The cost: an event that keeps failing holds that user's later events until it is delivered or goes dead
    (`max-attempts`). A dead event no longer holds them, so the user's next events follow; the reconcile repairs
    what the dead one carried.
  - Other users' events are not held.
  - "Recorded" means the time the node recorded the event, in milliseconds. Two events of one user in the same
    millisecond, or on nodes whose clocks disagree by more than the gap between them, have no defined order.
  - Events without a user are not ordered.
  - Whether order survives the target is the target's business: see each transport.
- **Send.** Outside any transaction, on `threads` sender threads, one call per destination. No send starts later than
  two `send-timeout-ms` before the lease ends; such rows are released and claimed again. Each send gets a
  deadline of `send-timeout-ms` (and at least one `send-timeout-ms` before the lease ends): events the transport
  has not sent by then are retried.
- **Settle.** Delivered rows are deleted. A retry is due again after a full-jitter backoff (at most 15 minutes,
  or the target's own hint). After `max-attempts` attempts, or a permanent refusal, the row is `DEAD` and an
  ERROR is logged.
- **Circuit breaker.** After 5 retries in a row, a destination is paused for 60 s on that node; the next batch
  probes. The realm's other destinations go on.
- **A node that dies** mid-send leaves its lease, and another node sends the rows once it expires. Delivery is at
  least once: receivers deduplicate by the envelope `id`.
- **Housekeeping**, every minute: dead rows older than `retention-days` are deleted, rows of deleted realms and
  destinations too, and a destination with more than `max-rows-per-realm` pending rows loses its oldest ones
  (logged at ERROR and counted). The reconcile repairs what they carried.
- A destination that is disabled is not sent; its rows wait, or age out.
- Settings that no longer pass the transport's checks (for example after the operator narrows a policy) are
  retried like a failing target, and go dead after `max-attempts`.
- The claim relies on Hibernate's `SKIP LOCKED` for each database. It is tested on PostgreSQL.

Metrics, on Keycloak's management port when `metrics-enabled` is on, tagged by realm (the delivery metrics also
by destination name):
`event_delivery_recorded_total`, `event_delivery_record_failures_total`, `event_delivery_delivered_total`,
`event_delivery_retried_total`, `event_delivery_dead_total`, `event_delivery_dropped_total`, and the gauge
`event_delivery_outbox_depth` (pending rows, refreshed every minute; each node reports the same value).

## HTTP transport

The `http` transport, in the core jar, posts each event to the realm's webhook URL.

| Realm field | Meaning |
|---|---|
| `http.url` | The webhook URL. `https://` unless the operator allows `http://` |
| `http.secret` | Signs each request. At least 16 characters, or a vault reference such as `${vault.events-secret}` |

**The request.** One `POST` per event, a user's events in order (after a retry the rest of the batch waits), with
the envelope as a JSON body and these headers:
- `X-Keycloak-Event-Id`: the envelope `id`, for deduplication;
- `X-Keycloak-Signature: t=<unix seconds>,v1=<hex HMAC-SHA256(secret, t + "." + body)>`. A receiver recomputes
  it over the raw body, compares in constant time, and refuses an old `t` (5 minutes is a good window).
  [docs/signature-vectors.json](docs/signature-vectors.json) holds test vectors.

**The answer.**

| Answer | Result |
|---|---|
| 2xx | Delivered |
| 408, 429, 5xx, a timeout, a refused connection, a TLS failure | Retry; `Retry-After` (seconds or a date) is honoured |
| Any other status, redirects included (they are not followed) | Dead |

- After a retry, the rest of that realm's batch is not sent and is retried too. A target that is down then costs
  one timeout per batch, not one per event.
- Timeouts: 2 s to connect, 5 s for the whole exchange, never past the send's deadline. The response body is
  not read.
- `LAST_ERROR` and the logs carry the status or the kind of failure (`HTTP 503`, `timeout`), never the response
  body.

**Operator policy.** Options of the `event-delivery-transport` SPI, provider `http`, checked when the settings
are saved and again before each send:

| Option | Default | Meaning |
|---|---|---|
| `allowed-hosts` | empty: any host | Comma-separated host names a URL may use, exact or `*.suffix` |
| `allow-private-addresses` | `false` | Allow loopback, private, link-local (cloud metadata), carrier-grade NAT, unique-local and reserved addresses |
| `require-https` | `true` | Refuse `http://` URLs |

Set them with `KC_SPI_EVENT_DELIVERY_TRANSPORT_HTTP_ALLOWED_HOSTS` and so on, on 26.0 and 26.8.
- **DNS rebinding.** The host is resolved again before each send, and the connection goes to an address that
  passes the policy. The `Host` header and the TLS server name stay the URL's host, and the certificate is
  checked against it.
- **Trust.** Certificates are checked against the JVM's default trust store, which Keycloak's `truststore-paths`
  feeds: a private CA added there is trusted, and nothing else changes.
- **No user info.** A URL with a user name or password is refused; the host must be ASCII (punycode for
  international names).

## AWS SQS transport

The `aws-sqs` transport, in its own jar, sends each event as one SQS message.

| Realm field | Meaning |
|---|---|
| `aws-sqs.queueUrl` | `https://sqs.<region>.amazonaws.com/<account id>/<queue name>`; a name ending in `.fifo` is a FIFO queue |
| `aws-sqs.region` | The queue's region, such as `eu-west-1`; it must match the URL |

**The message.** `SendMessageBatch`, ten messages per call. The body is the envelope; message attributes
`eventId`, `type`, `realm` and `occurredAt` (strings) allow routing and filtering without parsing it. On a FIFO
queue the message group is the user id (the realm id for an event without one), so each user's events arrive in
order, and the deduplication id is the event id, so a resend within SQS's 5-minute window is dropped. On a
standard queue, order and single delivery are not guaranteed: deduplicate by `eventId`, as for the webhook.

**The answer.**

| Answer | Result |
|---|---|
| The entry succeeded | Delivered |
| A failed entry with `SenderFault` (for example an invalid body) | Dead |
| A failed entry without `SenderFault` | Retry |
| Throttling, 5xx, a timeout, SQS not reached | Retry |
| 403, `AccessDenied`, a queue that does not exist | Dead |
| Another error | Retry |

- On a FIFO queue, a call carries at most one event per message group: SQS may refuse one entry of a call and
  take the next, which would swap two of a user's events. After a call with a retry the rest of the batch waits
  for the next round. With the dispatcher's order per user, order holds.
- Timeouts: 2 s to connect, 5 s per read, and the whole call never past the send's deadline. The SDK's own
  retries are off: the dispatcher's backoff applies.
- `LAST_ERROR` and the logs carry the status and the error code (`SQS 503 ServiceUnavailable`), never the body.

**Credentials.** Only the AWS default chain of the Keycloak server: environment variables, web identity (EKS
IRSA, EKS Pod Identity), the ECS task role, the EC2 instance profile, or a profile in `~/.aws`. A realm
administrator cannot enter keys, and the realm settings hold none. Give the server's role only this:

```json
{
  "Version": "2012-10-17",
  "Statement": [
    {
      "Effect": "Allow",
      "Action": "sqs:SendMessage",
      "Resource": "arn:aws:sqs:eu-west-1:123456789012:keycloak-events.fifo"
    }
  ]
}
```

`SendMessageBatch` is authorised by `sqs:SendMessage`. A queue encrypted with a customer managed KMS key also
needs `kms:GenerateDataKey` and `kms:Decrypt` on that key.

**Operator policy.** Options of the `event-delivery-transport` SPI, provider `aws-sqs`, checked when the settings
are saved and again before each send:

| Option | Default | Meaning |
|---|---|---|
| `allowed-accounts` | empty: any account | Comma-separated AWS account ids a queue may belong to |
| `allowed-regions` | empty: any region | Comma-separated regions a queue may be in |
| `endpoint-override` | none | An SQS-compatible endpoint such as ElasticMQ, for tests. Queue URLs must then use its scheme, host and port |

Set them with `KC_SPI_EVENT_DELIVERY_TRANSPORT_AWS_SQS_ALLOWED_ACCOUNTS` and so on. Without
`endpoint-override`, a queue URL must be an AWS SQS URL over `https`, so a realm cannot send events elsewhere.

## GCP Pub/Sub transport

The `gcp-pubsub` transport, in its own jar, publishes each event as one Pub/Sub message over REST (no gRPC).

| Realm field | Meaning |
|---|---|
| `gcp-pubsub.topic` | `projects/<project id>/topics/<topic>` |
| `gcp-pubsub.ordering` | `true`: the user id (the realm id for an event without one) is the ordering key. Default `false` |

**The message.** `topics.publish`, up to 100 messages per call; a call succeeds or fails as a whole. Data is the
envelope; attributes `eventId`, `type`, `realm` and `occurredAt`. Pub/Sub delivers at least once: deduplicate by
`eventId`. With ordering on, a subscription created with message ordering gets each user's events in order, and
after a failed call the rest of the batch waits for the next round. Pub/Sub keeps that order only for messages
published in one region: if Keycloak nodes run in several regions, set `endpoint-override` to one regional
endpoint (`https://<region>-pubsub.googleapis.com`).

**The answer.**

| Answer | Result |
|---|---|
| 2xx | Delivered |
| 429, 5xx, 401, a timeout, Pub/Sub not reached, no token, any other status | Retry |
| 403, 404 (no permission, or the topic does not exist) | Dead |

- Timeouts: 2 s to connect, 5 s for the call, never past the send's deadline; the token lookup counts against it.
  Redirects are not followed.
- `LAST_ERROR` and the logs carry the status or the kind of failure (`Pub/Sub HTTP 503`), never a body.

**Credentials.** Only Application Default Credentials of the Keycloak server: the attached service account on
GCE, GKE (Workload Identity) or Cloud Run, or a key file named by `GOOGLE_APPLICATION_CREDENTIALS`. A realm
administrator cannot enter keys. Grant the server's service account `roles/pubsub.publisher` on the one topic:

```sh
gcloud pubsub topics add-iam-policy-binding keycloak-events \
  --project=my-project \
  --member=serviceAccount:keycloak@my-project.iam.gserviceaccount.com \
  --role=roles/pubsub.publisher
```

A topic encrypted with a customer-managed key also needs the Pub/Sub service agent to hold
`roles/cloudkms.cryptoKeyEncrypterDecrypter` on that key (a project setting, not the server's).

**Operator policy.** Options of the `event-delivery-transport` SPI, provider `gcp-pubsub`, checked when the
settings are saved and again before each send:

| Option | Default | Meaning |
|---|---|---|
| `allowed-projects` | empty: any project | Comma-separated project ids a topic may belong to |
| `endpoint-override` | `https://pubsub.googleapis.com` | Another endpoint: the emulator for tests, or a private one. Tokens go only over `https`; the emulator over `http` gets none |

Set them with `KC_SPI_EVENT_DELIVERY_TRANSPORT_GCP_PUBSUB_ALLOWED_PROJECTS` and so on. A topic name is checked
character by character (no `%`), so it stays one path of the Google endpoint.

## Options

| Option | Default | Meaning |
|---|---|---|
| `outbox-timeout-ms` | `200` | Statement and lock timeout of the outbox insert |
| `interval-ms` | `2000` | How often a node looks for due rows |
| `batch-size` | `50` | The most rows one batch claims |
| `threads` | `4` | Sender threads per node |
| `lease-ms` | `60000` | How long a claim lasts; more than twice `send-timeout-ms` |
| `send-timeout-ms` | `10000` | The deadline of one destination's send; what is not sent by then is retried |
| `max-attempts` | `20` | Attempts before an event is dead (about 3 days with the backoff) |
| `retention-days` | `7` | Days dead events are kept |
| `max-rows-per-realm` | `100000` | The bound on a destination's pending events (the name is kept from 0.2) |

All are options of the `events-listener` SPI, provider `event-delivery`. Set them with environment variables
such as `KC_SPI_EVENTS_LISTENER_EVENT_DELIVERY_OUTBOX_TIMEOUT_MS` or `…_BATCH_SIZE`, which work on 26.0 and
26.8, or with the matching CLI options.

## Uninstall

1. Disable or delete each realm's destinations, and its *Event delivery* tab component if it has one.
2. On Keycloak before 26.8, remove `event-delivery` from each realm's event listeners.
3. Remove the jars from `providers/` and run `kc.sh build`.
4. The `EVD_OUTBOX` table and its Liquibase entries stay. Drop them by hand once nothing is left to deliver:
   `DROP TABLE EVD_OUTBOX;` and
   `DELETE FROM DATABASECHANGELOG WHERE ID LIKE 'evd-outbox-%';`.

## Build

```sh
./mvnw verify                                 # oldest supported Keycloak (26.0.5); every module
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

Receivers for PHP (an SQS or Pub/Sub worker can hand each message body to the same handler):
- [`keycloak-php-client`](https://github.com/apacheborys/keycloak-php-client): signature check and typed events;
- [`symfony-keycloak-bundle`](https://github.com/apacheborys/symfony-keycloak-bundle): webhook route and catch-up.

The [stack rules](https://github.com/apacheborys/keycloak-cluster/blob/main/docs/stack.md) apply.

## License

MIT, see [LICENSE](LICENSE).
