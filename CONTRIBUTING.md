# Contributing

Thanks for your interest in improving this project.

## Development Setup

The project is being set up (milestone M6). It will build with JDK 17 and the Maven Wrapper, with the same
quality gates as the legacy-hash extension: format, SpotBugs, coverage and enforcer, checked by `./mvnw verify`.

## Contribution Workflow

1. Fork the repository.
2. Create a feature branch from `main`.
3. Make your changes with tests when applicable.
4. Run `./mvnw verify` before opening a PR.
5. Open a pull request with a clear description of:
   - problem being solved
   - approach taken
   - migration/security impact (if any)

## Commit Message Guidance

Use concise, imperative commit messages.

## Scope and Non-Goals

The extension must never slow down or break Keycloak: no network I/O on the request thread, and an outbox
failure never fails the user's request (ADR 0013). Payloads carry ids and changed field names, never credentials
or representations.
