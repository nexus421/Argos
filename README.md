# Argos

![Maintenance](https://img.shields.io/badge/maintenance-passive-yellow)
[![Tests](https://github.com/nexus421/Argos/actions/workflows/test.yml/badge.svg)](https://github.com/nexus421/Argos/actions/workflows/test.yml)
![Kotlin](https://img.shields.io/badge/dynamic/regex?url=https%3A%2F%2Fraw.githubusercontent.com%2Fnexus421%2FArgos%2Fmaster%2Fbuild.gradle.kts&search=kotlin%5C%28%22jvm%22%5C%29%20version%20%22%28%5B%5E%22%5D%2B%29%22&replace=%241&label=Kotlin&logo=kotlin&logoColor=white&color=7F52FF)
![Ktor](https://img.shields.io/badge/dynamic/regex?url=https%3A%2F%2Fraw.githubusercontent.com%2Fnexus421%2FArgos%2Fmaster%2Fbuild.gradle.kts&search=id%5C%28%22io%5C.ktor%5C.plugin%22%5C%29%20version%20%22%28%5B%5E%22%5D%2B%29%22&replace=%241&label=Ktor&logo=ktor&logoColor=white&color=087CFA)
![JDK](https://img.shields.io/badge/dynamic/regex?url=https%3A%2F%2Fraw.githubusercontent.com%2Fnexus421%2FArgos%2Fmaster%2Fbuild.gradle.kts&search=JavaLanguageVersion%5C.of%5C%28%28%5Cd%2B%29%5C%29&replace=%241%20%28Corretto%29&label=JDK&logo=openjdk&logoColor=white&color=ED8B00)
[![Release](https://img.shields.io/github/v/release/nexus421/Argos)](https://github.com/nexus421/Argos/releases)

> [!NOTE]
> **Maintenance mode:** This project is no longer under active development.
> Bug reports and pull requests are still welcome and will be reviewed.

**Argos**: a lightweight, self-hosted JVM infrastructure and service monitoring system distributed as a single executable Fat JAR. Argos runs scheduled multi-protocol health checks (HTTP, TCP, Ping, DNS), measures sub-millisecond latencies, maintains 30-day uptime history in SQLite, dispatches alerts via SMTP and webhooks, and serves lightweight server-side rendered status pages.

KISS by design: no Docker required, no login or mutation API, no runtime configuration. One JSON config file, one fat JAR, one systemd service. TLS termination and rate limiting are left to a reverse proxy. Even with a missing or invalid configuration, Argos starts in bootstrap mode (serving a config editor with live validation at `/setup` and HTTP 503 on `/`), preventing crash loops while alerting external monitors.

## Quick start

Requirements: JDK 25 to build (Amazon Corretto is the pinned toolchain; Gradle downloads it if missing) and a Java 25 runtime on Linux for `argos.jar`.

```bash
cp src/main/resources/static/example.json config.json   # or start without config and use the editor at /setup
./gradlew run                        # development: reads ./config.json
./gradlew build                      # production: build/libs/argos.jar
java -jar build/libs/argos.jar configPath=/path/to/config.json
```

With the server running, check health:

```bash
curl -i http://127.0.0.1:8080/
```

Tests: `./gradlew test` — GitHub Actions runs them on every push (`.github/workflows/test.yml`).

## Command line

| Argument | Default | Description |
|---|---|---|
| `configPath=<path>` | `config.json` | Path to JSON config file (see Configuration). |

Modes and exit codes:

| Mode / Code       | Meaning                                                                                                                                                                        |
|-------------------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `0`               | Normal operation (monitoring active, `/` returns `200`).                                                                                                                       |
| Bootstrap (`503`) | Missing/invalid config or inaccessible `dataDir`. Argos stays alive and serves `/setup` while `/` returns `503 Service Unavailable` with problem category. Details in journal. |
| `143`             | JVM exit code after SIGTERM (`systemctl stop`). Clean stop: checks cancelled, up to 30 s for alert deliveries in flight, final heartbeat written, WAL checkpointed.            |

## Configuration

One JSON file, `config.json` in the working directory by default (`configPath=<path>` overrides). Read once at startup; restart after changes. Strict validation: unknown fields, malformed values, or invalid references reject the config with an issue list in the journal and switch Argos to bootstrap mode. Passwords and webhook tokens are never logged.

### Example `config.json`

The same document is served as `/setup/example.json` and is what the editor at `/setup` starts with (a test keeps both identical).

```json
{
  "monitors": [
    {
      "id": "web-api",
      "name": "Public API",
      "intervalSeconds": 60,
      "timeoutSeconds": 10,
      "check": {
        "type": "http",
        "url": "https://api.example.com/health",
        "method": "GET",
        "headers": { "Authorization": "Bearer <token>" },
        "expectedStatusCodes": [200],
        "bodyRegex": "\"status\"\\s*:\\s*\"UP\"",
        "followRedirects": true
      },
      "notificationChannelIds": ["email-ops", "slack-alerts"]
    },
    {
      "id": "db-server",
      "name": "Database Port",
      "intervalSeconds": 30,
      "timeoutSeconds": 5,
      "check": { "type": "tcp", "host": "db.internal.example.com", "port": 5432 }
    },
    {
      "id": "gateway-ping",
      "name": "Internal Gateway",
      "intervalSeconds": 10,
      "timeoutSeconds": 2,
      "check": { "type": "ping", "host": "192.168.1.1" }
    },
    {
      "id": "dns-check",
      "name": "Domain Resolution",
      "intervalSeconds": 300,
      "timeoutSeconds": 5,
      "check": { "type": "dns", "hostname": "app.example.com", "expectedIp": "203.0.113.10" },
      "notificationChannelIds": []
    }
  ],
  "smtpChannels": [
    {
      "id": "email-ops",
      "host": "smtp.example.com",
      "port": 587,
      "username": "argos@example.com",
      "password": "secretpassword",
      "from": "argos@example.com",
      "to": ["ops@example.com"],
      "tls": "starttls",
      "systemEvents": true
    }
  ],
  "webhookChannels": [
    {
      "id": "slack-alerts",
      "url": "https://hooks.slack.com/services/XXX/YYY/ZZZ",
      "method": "POST",
      "headers": { "Content-Type": "application/json" },
      "bodyTemplate": "{\"text\": \"*{{subject}}*\\n{{body}}\"}",
      "systemEvents": true
    }
  ],
  "statusPages": [
    {
      "id": "public",
      "name": "Service Status",
      "monitorIds": ["web-api", "dns-check"]
    },
    {
      "id": "internal",
      "name": "Internal Status",
      "monitorIds": ["web-api", "db-server", "gateway-ping"],
      "basicAuth": {
        "username": "admin",
        "password": "change-me"
      }
    }
  ],
  "retentionDays": 365,
  "flappingThreshold": 3,
  "heartbeatGapMinutesThreshold": 2,
  "dataDir": "./data",
  "webHost": "0.0.0.0",
  "webPort": 8080
}
```

### Field reference

#### Global settings

| Field                          | Type                   | Default     | Description                                                                                  |
|--------------------------------|------------------------|-------------|----------------------------------------------------------------------------------------------|
| `monitors`                     | List\<Monitor\>        | `[]`        | List of monitors to execute.                                                                 |
| `smtpChannels`                 | List\<SmtpChannel\>    | `[]`        | Email notification targets.                                                                  |
| `webhookChannels`              | List\<WebhookChannel\> | `[]`        | HTTP webhook notification targets.                                                           |
| `statusPages`                  | List\<StatusPage\>     | `[]`        | Status page definitions.                                                                     |
| `retentionDays`                | Int                    | `365`       | Days to keep check history in SQLite. Old records are purged at startup and then every 24 h. |
| `flappingThreshold`            | Int                    | `3`         | Consecutive failures required before firing a DOWN alert.                                    |
| `heartbeatGapMinutesThreshold` | Int                    | `2`         | Minimum gap between heartbeats reported as downtime or pause.                                |
| `dataDir`                      | String                 | `"./data"`  | Directory for SQLite database (`argos.db`). Created if missing.                              |
| `webHost`                      | String                 | `"0.0.0.0"` | Bind interface for Ktor web server.                                                          |
| `webPort`                      | Int                    | `8080`      | Port for Ktor web server.                                                                    |

#### `monitors[]`

| Field                    | Type            | Default  | Description                                                                   |
|--------------------------|-----------------|----------|-------------------------------------------------------------------------------|
| `id`                     | String          | required | `[A-Za-z0-9_.-]`, 1–64 chars, unique. History key (renaming orphans history). |
| `name`                   | String          | required | Display name on status pages and in alerts.                                   |
| `intervalSeconds`        | Int             | required | Pause between two checks (> 0); the check's own duration adds to the period.  |
| `timeoutSeconds`         | Int             | required | Timeout (> 0 and < `intervalSeconds`). Covers connection and DNS resolution.  |
| `check`                  | Object          | required | Check configuration (`http`, `tcp`, `ping`, or `dns`).                        |
| `notificationChannelIds` | List\<String\>? | `null`   | Target channel IDs. `null` = all channels; `[]` = status-page only.           |

#### `check` types

| Type | Fields | Description |
|---|---|---|
| `http` | `url` (required), `method` (`GET`), `headers` (`{}`), `expectedStatusCodes` (`[200]`), `bodyRegex` (optional), `followRedirects` (`true`) | Custom HTTP request. `bodyRegex` matches first 1 MiB. Redirects followed for GET/HEAD only. |
| `tcp` | `host` (required), `port` (required, 1–65535) | TCP socket connection check. |
| `ping` | `host` (required) | ICMP echo via system `/usr/bin/ping` (iputils). Reports real RTT. |
| `dns` | `hostname` (required), `expectedIp` (optional) | DNS resolution. If `expectedIp` is given, checks resolved address. |

#### Notification channels

- **`smtpChannels[]`**: `id`, `host`, `port` (e.g. 587/465), `username`, `password`, `from`, `to` (List), `tls` (`"starttls"`, `"ssl"`, `"none"`), `systemEvents` (boolean, default `true`).
- **`webhookChannels[]`**: `id`, `url`, `method` (`POST`), `headers` (`{}`), `bodyTemplate`, `systemEvents` (boolean, default `true`). Placeholders: `{{status}}` (`DOWN`/`UP`/`SYSTEM`), `{{subject}}`, `{{body}}`, `{{monitorId}}`, `{{monitorName}}`. JSON payloads are automatically escaped when `Content-Type: application/json` is set. Any 2xx answer counts as delivered; each attempt may take up to 60 s, so webhook-to-mail bridges that send synchronously (e.g. KNot) are not retried while they are still delivering.

#### `statusPages[]`

| Field        | Type           | Default  | Description                                                                                                                                                                                                 |
|--------------|----------------|----------|-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `id`         | String         | required | Path component (`/status/<id>`). `[A-Za-z0-9_.-]`, 1–64 chars, unique.                                                                                                                                      |
| `name`       | String         | required | Heading displayed on status page.                                                                                                                                                                           |
| `monitorIds` | List\<String\> | required | IDs of monitors displayed on this page.                                                                                                                                                                     |
| `basicAuth`  | Object?        | `null`   | Optional `{ "username": "...", "password": "..." }`. Plain text, like the SMTP passwords — keep `config.json` at `chmod 600`. Protected pages show internal error logs. Replaces `passwordHash` from 0.1.0. |

## Web endpoints

### `GET /`

Health check endpoint:
- **`200`**: Valid configuration loaded, monitoring active.
- **`503 Service Unavailable`**: Bootstrap mode. Returned when config is missing, invalid, or `dataDir` cannot be opened. Response body names problem category; details in journal.

### `GET /setup`

Browser-based editor for `config.json`:
- A plain text field, pre-filled with the example config; a file can be loaded instead. Fields are described in the
  [field reference](#field-reference).
- Every change is checked against `POST /setup/validate` below (300 ms after the last keystroke), so the page shows
  exactly the issues `loadConfig` would report at startup — there is no second copy of the rules in JavaScript.
- Download (as `config.json`) and copy stay disabled until the server reports no issues for the current text.

### `POST /setup/validate`

Stateless validation used by the setup page (not part of the health check, and not a mutation — nothing is
read from or written to disk):
- Body: a `config.json` document, `Content-Type: application/json`, max 1 MiB (larger bodies get `413`, also when
  they are sent without `Content-Length`).
- Response: `{"issues": ["..."]}`, using the exact same messages `loadConfig` would reject the file with at
  startup. An empty list means the document is ready to save as `config.json`.
- No authentication and available in bootstrap mode too — this is a pure function over the submitted text, and
  `/setup` matters most exactly when no valid configuration is loaded yet.
- The draft, including SMTP passwords and webhook tokens, travels over the same connection the page itself was
  loaded from and is never logged or stored. Use `/setup` only via TLS or an SSH tunnel — which the page needed
  anyway, since whoever can tamper with that connection could also swap the page's script.

### `GET /status/{id}`

Server-side rendered HTML status page (`kotlinx.html`):
- Monitor statuses (UP / DOWN / UNKNOWN), last latency, check timestamp (`dd.MM.yyyy HH:mm:ss UTC`).
- 30-day SVG history bar chart: uptime percentage, check counts, daily latency. Cached 60 s per monitor.
- Auto-refreshes every 30 s; light and dark theme.
- Protected pages (via `basicAuth`) display internal error details; public pages hide them.

## Behaviour

**Scheduling & Checks.** Every monitor runs in its own loop: first check right at startup, then every `intervalSeconds`.
Checks of one monitor never overlap, and checks missed during a pause are not caught up. Latencies are measured with
`System.nanoTime()` with sub-millisecond precision. ICMP checks call `/usr/bin/ping` (iputils) unprivileged; if missing,
ping checks fail.

**Alert delivery.** Flapping protection triggers DOWN after `flappingThreshold` consecutive failures; recovery notices include outage duration. Alerts go to their channels in parallel, and every channel gets four attempts (pauses of 10/30/60 s). A channel that still fails is logged as an error (`… failed after 4 attempt(s), giving up`); alerts are not persisted, so they are not re-sent later or after a restart. The DOWN/UP state itself is rebuilt from the stored history at startup, so a monitor that is still down does not alert again.

**Self-monitoring & Heartbeat.** A heartbeat is written to SQLite every 30 s, at startup, and during clean shutdown.
Downtime exceeding `heartbeatGapMinutesThreshold` is reported as an unexpected offline period on the next start. Runtime
scheduler pauses (VM suspend, forward clock jumps) trigger pause alerts. System events go to channels with
`systemEvents: true`.

**Storage & Concurrency.** SQLite operates in WAL mode with 5 s busy timeout and `synchronous=NORMAL`. Writes are serialized via `Dispatchers.IO.limitedParallelism(1)`, while reads use a separate bounded dispatcher. Database schema version is validated at startup and automatically migrated. The JVM is pinned to UTC.

**Logging.** Application logs to stdout via Klogger; Klogger is also the SLF4J provider, so warnings of Ktor, HikariCP and Exposed land there too.
Timestamps are formatted in UTC. Passwords and webhook tokens are never logged.

## Deployment

### Quick install (Debian/Ubuntu)

[`scripts/install.sh`](scripts/install.sh) installs Argos as a systemd service and downloads `argos.jar` from the latest GitHub release:

```bash
sudo mkdir -p /opt/argos && cd /opt/argos && curl -fsSL https://raw.githubusercontent.com/nexus421/Argos/master/scripts/install.sh | sudo bash
```

It installs into the current directory, writes `/etc/systemd/system/argos.service` (service user: whoever ran `sudo`; `… | sudo bash -s -- --user NAME` overrides) and starts the service. `config.json` and `data/` are never modified.

- **First configuration**: without `config.json` Argos runs in bootstrap mode. Open `http://<host>:8080/setup`, fix every reported problem, download `config.json` and copy it into the install directory, then `sudo chown <user> config.json && sudo chmod 600 config.json && sudo systemctl restart argos`. `curl -i http://127.0.0.1:8080/` answers `200` once the configuration is accepted; on `503`, `sudo journalctl -u argos` lists the reasons.
- **Update**: run the same command again in the install directory. The previous jar is kept as `argos.jar.old`.
- **Rollback**: `sudo systemctl stop argos && sudo cp -p argos.jar.old argos.jar && sudo systemctl start argos` (in the install directory).
- **Own unit settings**: the installer rewrites the unit on every run; put overrides into a drop-in via `sudo systemctl edit argos`.
- **Uninstall**: `sudo systemctl disable --now argos && sudo rm /etc/systemd/system/argos.service && sudo systemctl daemon-reload`, then delete the install directory (it holds the configuration and the history).

### Manual systemd service

Create `/etc/systemd/system/argos.service`:

```ini
[Unit]
Description=Argos Monitoring
After=network-online.target
Wants=network-online.target

[Service]
Type=simple
User=argos
WorkingDirectory=/opt/argos
ExecStart=/usr/bin/java --enable-native-access=ALL-UNNAMED -Xmx256m -jar /opt/argos/argos.jar configPath=/opt/argos/config.json
Restart=always
RestartSec=5

[Install]
WantedBy=multi-user.target
```

Enable and start:

```bash
sudo systemctl daemon-reload && sudo systemctl enable --now argos.service
```

- **Unprivileged execution**: `/usr/bin/ping` uses the `cap_net_raw` file capability; root is not required. Do not set `NoNewPrivileges=true` as it disables this capability.
- **Reverse proxy**: Terminate TLS at a reverse proxy (e.g. Caddy, Zoraxy, nginx). Only `/status/*` needs to be public;
  keep `/setup` internal where possible — it is unauthenticated by design (see `POST /setup/validate` above). Apply
  rate limiting to `/status/*` if you want to slow down password guessing.
- **Backups**: Backup `<dataDir>/argos.db` while running using `sqlite3 argos.db ".backup argos-backup.db"`.

## Not in scope (deliberately)

No login/session authentication and no mutation API (`POST /setup/validate` only checks the submitted text and stores
nothing), no persistent alert queue, no runtime configuration hot-reload, no Docker target, no TLS in the web server,
and no catch-up of missed checks or jitter.
