# Repository settings

This document describes any changes that have been made to the settings in this repository outside
the settings tracked in the private admin repo.

## Moderation > Interaction limits > Pull request limits

- Limit open pull requests from users without write access - check
  - Maximum open pull requests per user - set to 3
  - Count draft pull requests toward the limit - check

## Environments

### `protected` environment

Deployment branches: `main`, `release/*`

Secrets:

- `GPG_PASSWORD` - stored in OpenTelemetry-Java 1Password
- `GPG_PRIVATE_KEY` - stored in OpenTelemetry-Java 1Password
- `SONATYPE_GUIDE_PAT` - owned by [@jack-berg](https://github.com/jack-berg)
- `SONATYPE_KEY` - owned by [@jack-berg](https://github.com/jack-berg)
- `SONATYPE_USER` - owned by [@jack-berg](https://github.com/jack-berg)

## Secrets and variables > Actions

### Organization secrets

- `CODECOV_TOKEN`
- `DEVELOCITY_ACCESS_KEY` (scoped only to Java repos)
- `FOSSA_API_KEY`
- `OTELBOT_PRIVATE_KEY`

### Organization variables

- `OTELBOT_APP_ID`
