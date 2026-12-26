# Changelog

All notable changes to this project are documented here. The format follows
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and the project uses [Semantic Versioning](https://semver.org/).

## [Unreleased]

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
