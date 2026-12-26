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
