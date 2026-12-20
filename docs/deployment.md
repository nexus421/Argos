# Deployment

Argos is one fat JAR for Linux. It needs Java 25 or newer (for example Amazon Corretto 25) and, for ping monitors, the
package `iputils-ping`. It listens on `127.0.0.1:8081` by default and expects a reverse proxy in front that terminates
TLS.

## systemd

[deploy/argos.service](../deploy/argos.service) runs Argos as a dynamic user: it exists only while Argos runs, nobody
has to create it. The data lives in `/var/lib/argos`, the config stays root's own file in `/etc/argos`.

Every release carries `argos.jar` and its SHA-256 sum. The unit and the example config come from `master`:

```bash
cd "$(mktemp -d)"
curl -fL --remote-name-all https://github.com/nexus421/Argos/releases/latest/download/argos.jar{,.sha256} \
  https://raw.githubusercontent.com/nexus421/Argos/master/{deploy/argos.service,config.example.json}
sha256sum -c argos.jar.sha256
```

Then install, edit the config and start:

```bash
sudo mkdir -p /opt/argos /etc/argos
sudo install -m 0644 argos.jar /opt/argos/argos.jar
sudo install -m 0600 config.example.json /etc/argos/config.json
sudoedit /etc/argos/config.json
sudo install -m 0644 argos.service /etc/systemd/system/argos.service
sudo systemctl daemon-reload
sudo systemctl enable --now argos
journalctl -u argos -f
```

Keep `"dataDir": "/var/lib/argos"` from the example, the rest of the system is read-only for Argos. If Java is not
`/usr/bin/java`, change `ExecStart`.

Ping needs the privilege `CAP_NET_RAW` on some systems, the unit grants exactly this one. Without ping monitors you can
delete the two lines.

| Exit code | Meaning | Restarted |
|---|---|---|
| `1` | Argos could not start, for example because the port is taken or the disk is full | yes, every 5 seconds |
| `64` | Unknown argument | no |
| `78` | Config rejected or data directory not accessible, the journal lists why | no |

`systemctl stop` waits up to 30 seconds for alerts that are being delivered.

## Reverse proxy

The status page is public, so are all its monitor names. Caddy:

```
status.example.com {
    reverse_proxy 127.0.0.1:8081
}
```

To protect the page let the proxy ask for a password or forward to your identity provider. Argos has no login.

## Monitoring Argos

A dead Argos cannot report itself. Let something on another machine check `/healthz`, a second Argos for example. It
answers `200 ok`, or `503` when

- the state was not saved for two minutes (disk full, Argos hangs), or
- the last alert could not be delivered to every webhook. This clears with the next delivery. A restart sends
  `Argos started` and tests it at once.

A webhook that depends on the service it reports about does not help: if KNot or the mail server is down, its own
alert gets lost. A second webhook on another path covers that.

## Updates

Download the new JAR and its sum as above, then:

```bash
sudo install -m 0644 argos.jar /opt/argos/argos.jar
sudo systemctl restart argos
```

If the release notes say the unit changed, install the new `argos.service` too and run `daemon-reload`.

### From 0.2.0

Version 0.3.0 starts from scratch: the config has a new format, `argos.db` is not read any more and the history begins
anew. Remove the old installation first (the paths are those of the former `install.sh`), then install as above:

```bash
sudo systemctl disable --now argos
sudo rm /etc/systemd/system/argos.service
```

## Backups

Everything worth a backup is `/etc/argos/config.json`. `/var/lib/argos/state.json` holds the 30 days of history and can
be copied at any time, it is always replaced as a whole. A damaged file is kept as `state.json.broken` and Argos
continues without history.
