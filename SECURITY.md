# Security Policy

## Supported Versions

Security fixes are applied to the active development line only.

| Version | Supported |
| --- | --- |
| `main` | Yes |
| older tags/branches | No |

## Reporting a Vulnerability

Please do not open public GitHub issues for sensitive vulnerabilities.

Report security issues privately with:

- clear description of the issue
- impact and attack scenario
- steps to reproduce
- affected versions/commits

If no private security channel is configured yet, contact the maintainer directly and request a private disclosure path.

## Scope Notes

This project records Keycloak events and delivers them to configured targets: signed HTTP webhooks, AWS SQS or GCP Pub/Sub.
When reporting security issues, include whether the issue affects:

- webhook signing or the secret's handling
- what a payload carries (it must never carry credentials or representations)
- Keycloak availability or login latency (the outbox must never block or fail a request)
- requests to unintended endpoints
- dependency or supply-chain concerns

