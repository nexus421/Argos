# Decisions

What was decided and why, in short.

## Removed in 0.3.0

- **SQLite:** the page shows daily totals, the current state and the last check. Single results were stored but never
  shown. A few numbers per monitor and day fit into one small JSON file, without driver, pool, migrations and cleanup.
- **Config editor:** the config changes rarely, and the new format is short enough to write by hand. The `check`
  command replaces the live validation.
- **Bootstrap mode:** with a broken config Argos exits with code 78 and systemd does not restart it, instead of running
  without monitoring.
- **Login for status pages, several pages:** access control is the job of the reverse proxy.
- **Mail:** KNot does it, and every other service takes a webhook.
- **DNS check:** an HTTP check with a hostname notices DNS problems anyway.
- **Alerts during a pause (suspended VM):** rare, and nothing to act on. Being offline is still reported at the start.
- **Channels per monitor:** every alert goes to every webhook. A wrong reference could silence a monitor.
- **install.sh:** a handful of commands in the deployment guide.

## Kept simple on purpose

- **30 days:** enough to judge a service in a homelab. A year would mean a second file for finished days that has to
  match the first one.
- **`state.json` is written every 30 seconds** and at once with every DOWN and UP. A crash loses a few counts of the
  last seconds, never an alert state. The time of the save is also the heartbeat for "Argos was offline".
- **The name is the key:** no separate ID. Renaming starts a new history.
- **No redirects:** an app behind a login would otherwise be reported by the state of the login page.
- **`contains` instead of a regex:** covers what a health check needs, without escaping inside JSON.
- **Alerts are not stored:** four attempts in about 100 seconds, then an error in the log and a failing `/healthz`.
- **One alert after the other per webhook:** a DOWN that is being retried would otherwise arrive after the UP that
  followed it. A dead webhook delays only its own alerts.
- **60 seconds per webhook attempt:** KNot sends the mail inside the request. A shorter limit would send it twice.
- **The port is bound before "Argos started" is sent:** otherwise a taken port would send that message every 5 seconds.

- **Dark only, no JavaScript:** one look to maintain. Animations and tooltips are CSS, the Content Security Policy forbids
  scripts. There are no entry animations, the page reloads every 30 seconds and would repeat them.
- **The eyes:** Argos Panoptes had a hundred, and never all of them slept. One turns red per service that is down. Every
  eye has its own timing and a random start. The favicon is a single eye, seven are unreadable at 16 pixels.

## The systemd unit

- **`DynamicUser`** brings most of the protection with no setup. A long list of further restrictions is not worth it for
  a service without login and secrets of users.
- **`AmbientCapabilities=CAP_NET_RAW`:** `DynamicUser` switches on `NoNewPrivileges`, so ping cannot rely on getting the
  privilege from its own file. With an empty `CapabilityBoundingSet` a ping that carries it does not even start.
- **`StandardInput=file:` for the config** instead of `LoadCredential`: it mounts nothing and therefore also works in an
  unprivileged LXC or Incus container.
