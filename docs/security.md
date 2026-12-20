# Security

To report a security issue, see [SECURITY.md](../SECURITY.md).

## In short

- Everything Argos serves is public and read-only: the status page, `/healthz` and an icon. There is no login, no form
  and no API to change anything.
- The status page shows names, states, latencies and history of all monitors without `"public": false`. It never shows
  error texts, addresses or webhooks. Error texts are in the alerts and in the log.
- The page contains no script, a strict Content Security Policy forbids any.
- Webhook URLs and headers never appear in the log, only the host of a webhook does.

## What you should do

- Keep the config readable for root only (`0600`), it holds API keys and tokens. The systemd unit hands it to Argos
  without opening it to other users.
- Put a reverse proxy with TLS in front, and a password there if the page should not be public.
- Choose monitor names you would show to strangers, or hide the monitor.
- Use `https` for webhooks that leave the machine, the key travels in a header.

## The service

The unit uses `DynamicUser`: a user without login that exists only while Argos runs. systemd then makes the system
read-only for it, gives it its own `/tmp` and forbids gaining new privileges. Argos can write to `/var/lib/argos` only.
Its one privilege is `CAP_NET_RAW`, for ping.
