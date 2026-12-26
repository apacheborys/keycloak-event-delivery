## Summary

Describe what changed and why.

## Type of Change

- [ ] Bug fix
- [ ] New feature
- [ ] Documentation update
- [ ] Refactor / maintenance

## Validation

- [ ] `./mvnw verify` passes locally on both supported Keycloak versions (`make test REPO=keycloak-event-delivery`)
- [ ] I added/updated tests where relevant

## Migration / Compatibility Notes

List any impact on:

- the payload format or the signature header
- the outbox table and its Liquibase changelog
- runtime dependencies

## Checklist

- [ ] I followed `CONTRIBUTING.md`
- [ ] I updated documentation if behavior changed
- [ ] I did not include local IDE/config artifacts

