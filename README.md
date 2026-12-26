# Keycloak event webhook

A Keycloak extension that sends user and admin events to your services as signed webhooks, without ever slowing
Keycloak down. Each event is recorded in an outbox table right after its change commits, and a background
dispatcher delivers it with timeouts, retries and a circuit breaker. A slow or dead endpoint only delays
delivery; it never delays a login.

Status: in development (milestone M6). Nothing is released yet.

Design and decisions:
[ADR 0012](https://github.com/apacheborys/keycloak-cluster/blob/main/docs/architecture/adr/0012-keycloak-webhooks-through-a-transactional-outbox.md),
[ADR 0013](https://github.com/apacheborys/keycloak-cluster/blob/main/docs/architecture/adr/0013-outbox-row-in-its-own-transaction-after-commit.md),
[EPIC-008](https://github.com/apacheborys/keycloak-cluster/blob/main/docs/backlog/epics/EPIC-008-keycloak-event-webhooks.md).

Receivers for PHP: [`keycloak-php-client`](https://github.com/apacheborys/keycloak-php-client) (signature check,
typed events) and [`symfony-keycloak-bundle`](https://github.com/apacheborys/symfony-keycloak-bundle) (webhook
route), once released.
