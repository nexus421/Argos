# Configuration

Argos reads one JSON file at startup, `config.json` unless `config=<path>` names another. `config=-` reads it from
standard input, which is how the systemd unit hands it over. After a change restart Argos.

Every problem is reported at once, then Argos exits with code 78. Unknown fields are errors, so a typo never falls back
to a default silently. To only validate a file:

```bash
java -jar argos.jar config=config.json check
```

[config.example.json](../config.example.json) is a starting point for the systemd unit.

## Fields

| Field | Type | Default | Description |
|---|---|---|---|
| `title` | String | `Service Status` | Heading of the status page |
| `host` | String | `127.0.0.1` | Bind address. `0.0.0.0` if the reverse proxy runs on another machine |
| `port` | Int | `8081` | |
| `dataDir` | String | `data` | Holds `state.json`, created if missing. With the systemd unit `/var/lib/argos` |
| `failuresBeforeAlert` | Int | `3` | Failed checks in a row until a monitor is DOWN |
| `monitors` | List | required | At least one, see below |
| `webhooks` | List | none | Each one receives every alert, see below |

## Monitors

Each monitor has exactly one of `http`, `tcp` and `ping`.

| Field | Type | Default | Description |
|---|---|---|---|
| `name` | String | required | Unique. The history belongs to the name, a renamed monitor starts a new one |
| `http` | String | | URL for a GET request |
| `tcp` | String | | `host:port` or `[IPv6]:port` |
| `ping` | String | | Hostname or IP address |
| `status` | List of Int | `[200]` | Accepted status codes, only with `http` |
| `contains` | String | none | Text the body has to contain, only with `http` |
| `headers` | Object | none | Request headers as name and value, only with `http` |
| `intervalSeconds` | Int | `60` | Pause between two checks, at most one day |
| `timeoutSeconds` | Int | `10` | Limit of one check including DNS, smaller than `intervalSeconds` |
| `public` | Boolean | `true` | `false` hides the monitor on the status page. Alerts are sent either way |

### HTTP

```json
{
  "monitors": [
    { "name": "Website", "http": "https://www.example.com", "contains": "welcome" },
    { "name": "App behind login", "http": "https://app.example.com", "status": [302] },
    { "name": "API", "http": "https://api.example.com/health", "headers": { "Authorization": "Bearer token" } }
  ]
}
```

- **Redirects are not followed.** An app that sends visitors to a login page would otherwise be reported by the state
  of that login page. The alert names the target, enter the final URL or accept the redirect with `"status": [302]`.
- `contains` ignores upper and lower case and searches the first MiB of the source as the server sends it. What a page
  loads later with JavaScript is not in there.

### TCP

The check succeeds when something accepts the connection. A port nobody listens on fails at once, a firewall that
drops packets fails after the timeout. Whether the service behind it still works properly is not tested. A proxy can
keep a port open although the app behind it is gone, use `http` there.

### Ping

Uses `/usr/bin/ping` (package `iputils-ping`), no root needed. Without that program the monitor is reported as DOWN.

## Webhooks

| Field | Type | Default | Description |
|---|---|---|---|
| `url` | String | required | Receives a POST |
| `headers` | Object | none | Request headers as name and value. `Content-Type` is `application/json` unless set here |
| `body` | String | KNot's format | Template, see below |

An answer with a 2xx status counts as delivered. Otherwise Argos tries again after 10, 30 and 60 seconds, then logs an
error and gives up. Lost alerts are not sent later. A webhook gets its alerts in
order, so later ones wait until an earlier one is delivered or given up. Each attempt may take 60 seconds, because KNot answers only after
the mail is sent.

### KNot

Nothing but the URL and the API key of a target:

```json
{ "url": "http://127.0.0.1:8080/hook", "headers": { "X-API-Key": "the-knot-api-key" } }
```

### Other services

`body` can use these placeholders, anything else in `{{ }}` is rejected:

| Placeholder | Content |
|---|---|
| `{{subject}}` | Short text, for example `Website is DOWN` |
| `{{body}}` | Details: times, reason, duration, several lines |
| `{{status}}` | `DOWN`, `UP` or `SYSTEM` for messages about Argos itself |
| `{{monitor}}` | Name of the monitor, `Argos` for messages about Argos itself |

Values are escaped when the content type is JSON. Slack:

```json
{ "url": "https://hooks.slack.com/services/...", "body": "{\"text\": \"*{{subject}}*\\n{{body}}\"}" }
```

ntfy:

```json
{ "url": "https://ntfy.example.com/argos", "headers": { "Content-Type": "text/plain" }, "body": "{{subject}}\n{{body}}" }
```

### What is sent

- `<monitor> is DOWN` after `failuresBeforeAlert` failures in a row, once per outage, also across restarts of Argos
- `<monitor> is UP again` with the length of the outage
- `Argos started` on every start
- `Argos was offline` instead, when at least two minutes are missing since the last run

## Fixed values

Not configurable on purpose: 30 days of history, the state is saved every 30 seconds and with every DOWN and UP, and
all times are UTC.
