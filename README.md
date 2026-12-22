<p align="center">
  <img src="docs/images/logo.svg" width="128" alt="Argos logo: seven eyes that look around and blink">
</p>

<h1 align="center">Argos</h1>

<p align="center">
  <b>Small, self-hosted uptime monitoring.</b><br>
  Checks your services by HTTP, TCP and ping, calls a webhook when one goes down and shows a public status page.
  One JAR, one JSON file, no database.
</p>

<p align="center">
  <a href="https://github.com/nexus421/Argos/actions/workflows/build.yml"><img src="https://github.com/nexus421/Argos/actions/workflows/build.yml/badge.svg" alt="Build"></a>
  <a href="https://github.com/nexus421/Argos/releases/latest"><img src="https://img.shields.io/github/v/release/nexus421/Argos?label=release" alt="Latest release"></a>
  <img src="https://img.shields.io/badge/Kotlin-2.5-7F52FF?logo=kotlin&logoColor=white" alt="Kotlin 2.5">
  <img src="https://img.shields.io/badge/Java-25%2B-ED8B00?logo=openjdk&logoColor=white" alt="Java 25 or newer">
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-MIT-blue" alt="License MIT"></a>
</p>

<p align="center">
  <img src="docs/images/status.png" width="900" alt="Status page: four services with their state, 30 daily bars and uptime in percent">
</p>

## Features

- HTTP checks by status code and text in the body, TCP ports, ping
- DOWN only after several failures in a row, UP with the length of the outage
- Alerts by webhook with retries: [KNot](https://github.com/nexus421/KNot) turns them into mail without any setup,
  others like ntfy or Slack take a template
- Reports on its next start that Argos itself was offline, and for how long
- Public status page with 30 days of history and uptime in percent, dark, animated with CSS only,
  no JavaScript
- `/healthz` for whoever monitors the monitor, also fails when alerts cannot be delivered
- Strict config: a typo stops the start instead of silently losing alerts
- Runs as a systemd service with a dynamic user, without root

## Scope

Argos follows KISS and should stay small, in the code and in daily use: as little configuration as possible, as much
as needed. So new features are not ruled out, but most requests will be declined, good ideas included.

Argos will not get:

- A web UI for the configuration, users or a login
- Access control for the status page, a reverse proxy does that
- Mail, use KNot or another webhook
- A database or years of history
- Agents, server metrics or log monitoring
- Maintenance windows, escalation or on-call schedules
- TLS, that belongs to the reverse proxy

If you need these, a larger tool like Uptime Kuma is a better fit. Bug reports are always welcome. Report security
issues privately, see [SECURITY.md](SECURITY.md). Please open an issue before you send a pull request for a new
feature.

## Quick start

Needs Linux and Java 25 or newer. Take `argos.jar` from the
[latest release](https://github.com/nexus421/Argos/releases/latest) or build it with `./gradlew build shadowJar`.
Write a `config.json`:

```json
{
  "monitors": [
    { "name": "Website", "http": "https://www.example.com" },
    { "name": "SSH", "tcp": "server.example.com:22" },
    { "name": "Router", "ping": "192.168.1.1" }
  ],
  "webhooks": [
    { "url": "http://127.0.0.1:8080/hook", "headers": { "X-API-Key": "the-knot-api-key" } }
  ]
}
```

```bash
java -jar argos.jar config=config.json
```

The status page is on `http://127.0.0.1:8081`. As a service with systemd see [Deployment](docs/deployment.md).

## Documentation

- [Configuration](docs/configuration.md): all fields, checks, webhooks, templates
- [Deployment](docs/deployment.md): systemd, reverse proxy, monitoring Argos, updates
- [Security](docs/security.md): what is public and what you should do
- [Development](docs/development.md): build, tests, release, project layout
- [Decisions](docs/decisions.md): what was decided and why, in short

## Why Argos

Argos does one thing: it tells you when one of your services is down. It is reduced to what that needs and aims to be
simple, stable and reliable. It replaced Kuvasz, which was too complex for what it does: a heavy database behind a
simple uptime check.

It is named after Argos Panoptes, the giant of Greek mythology with a hundred eyes who never closed all of them at
once.

Argos is written with AI. Code, tests and documentation were created with Claude by Anthropic, directed, tested and
reviewed by me.

## License

[MIT](LICENSE), Copyright (c) 2026 Marvin Kickner.
