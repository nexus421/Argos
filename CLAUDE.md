# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Project state

Argos ist ein Kotlin/JVM-Monitoring-Tool (`bayern.kickner`), Fat Jar, ohne Login/Docker. Nutzt
Klogger (Logging) und KotNexLib (`ResultOf2`, `ArgsInterpreter`) wie in
[nexus421/DemoAiProject](https://github.com/nexus421/DemoAiProject) beschrieben.

Entry point: `Main.kt`. Packages unter `bayern.kickner.argos`:
- `config` — JSON-Config-Modelle, Laden/Validieren
- `db` — Exposed-Tabellen, SQLite/HikariCP-Setup
- `checks` — HTTP/TCP/Ping/DNS-Check-Implementierungen
- `notify` — Trigger-Logik, SMTP/Webhook-Versand
- `selfmonitor` — Heartbeat, Gap-Detection
- `scheduler` — Monitor-Schleifen, Heartbeat, Cleanup
- `web` — Ktor-Routing, Basic Auth, Status-Pages

Maßgeblich sind Code, dieses Dokument und `README.md`; frühere Plan-Dokumente liegen nur noch in der Git-History.

## Commands

Gradle-Wrapper verwenden (`./gradlew`), keine System-Gradle-Installation.

```
./gradlew build
./gradlew run
./gradlew run --args="configPath=config.json"
./gradlew test
./gradlew test --tests "bayern.kickner.argos.config.ConfigLoaderTest"
```

## Toolchain

- Kotlin JVM Plugin 2.4.10, Ktor-Plugin 3.5.2.
- JVM-Toolchain: Amazon Corretto 25, Vendor gepinnt über `JvmVendorSpec.AMAZON`.
- Gradle 9.6 via Wrapper.
- Test-Framework: Kotest (JUnit-Platform); Ktor `MockEngine` statt einer Mocking-Library.
- Group/Koordinaten: `bayern.kickner:Argos`, Version steht in `build.gradle.kts` (`version = "…"`).
- Zusätzliches Maven-Repo `nexus421MavenReleases` für `bayern.kickner:Klogger`/`KotNexLib`.

## Code style

- `.not()` statt `!`.
- Kleine `if`s ohne Klammern; Bedingung zuerst einer `val` zuweisen, dann verzweigen.
- `runCatching` als Standard; `try`/`catch` nur bei echt unterschiedlicher Recovery-Logik pro
  Exception-Typ, mit Kommentar.
- Sealed classes/interfaces statt nullable Felder plus Laufzeit-Checks (siehe `CheckConfig`,
  `TriggerDecision`).
- SQLite: `busy_timeout` immer vor `journal_mode=WAL` — beides als `SQLiteConfig`-Properties, **nicht**
  über `connectionInitSql` (sqlite-jdbc führt dort nur das erste Statement aus). Writes ausschließlich
  über `Dispatchers.IO.limitedParallelism(1)`, Reads über `readDispatcher` (`db/Database.kt`); History-Zugriffe
  über `db/CheckHistory.kt`. `synchronous=NORMAL` ist bewusst (WAL). Der HikariCP-Pool bleibt: ohne Pool wäre nach
  jeder Transaktion keine Verbindung mehr offen, und SQLite checkpointet beim Schließen der letzten Verbindung und
  löscht die WAL-Datei — bei jedem Schreibvorgang.
- Blockierende JDK-Netzaufrufe (DNS, Socket, ICMP) nur über `checks/BlockingTimeout.kt`, damit
  `timeoutSeconds` auch die Namensauflösung deckt.
- Scheduler: pro Monitor eine eigene Schleife über `repeatEvery` (`Coroutines.kt`): erster Check sofort beim Start,
  dann `delay(intervalSeconds)` nach jedem Check (die Check-Dauer addiert sich zur Periode, bewusst so) — kein
  Wanduhr-Grid, kein Nachholen, kein Overlap (sequenziell). Heartbeat und Cleanup sind ebenfalls
  `repeatEvery`-Schleifen; eine Exception
  im Block wird geloggt und die Schleife läuft weiter, nur Cancellation beendet sie. Pausen (VM-Suspend, Uhrsprung)
  erkennt `Scheduler.heartbeat` am Wanduhr-Abstand zweier Heartbeats.
- Config-Validierung ist hart: alles, was den Scheduler crashen oder Alerts still verschlucken könnte,
  lehnt `loadConfig` ab — auch unbekannte Keys (`Unknown field 'x' in path`). Parse-Fehler nie mit JSON-Inhalt
  loggen (Secrets). Ohne gültige Config (oder ohne nutzbares `dataDir`) läuft der Server im Bootstrap-Zustand
  weiter (`serveBootstrap` in Main.kt): nur `/setup` und 503 auf `/` mit der Kategorie, keine DB, kein Heartbeat —
  die Überwachungslücke wird nach dem nächsten gültigen Start als Gap gemeldet (kein Exit, kein Restart-Loop);
  Details stehen nur im Log.
  Neue Config-Regel = `ConfigLoader.validate` + Testfall in `ConfigLoaderTest`; der Editor zeigt sie ohne weiteres
  Zutun (`POST /setup/validate`). Neues Feld = zusätzlich in `*_KEYS` (`ConfigLoader.kt`) und in der README-
  Feldreferenz; gehört es ins Beispiel, dann in `resources/static/example.json` **und** das README-Beispiel
  (`WebModuleTest` prüft, dass beide gleich und gültig sind).
- Alerts werden nicht persistiert (bewusst, KISS): `runCheck` speichert das Ergebnis (`recordCheck`) und startet
  einen ausgelösten Alert im `notificationScope` (`NotificationDispatcher.sendMonitorNotification`), losgelöst vom
  Check. Der Dispatcher adressiert die Kanäle parallel, jeder bekommt 4 Versuche (10/30/60 s Pause), danach ein
  ERROR-Log `… giving up`. Webhook-Versuche dürfen 60 s dauern (`WEBHOOK_TIMEOUT_MS`): KNot stellt synchron per SMTP
  zu (bis ~50 s), ein kürzerer Timeout erzeugt doppelte Mails. Kein Nachsenden später oder nach Neustart; der DOWN/UP-Zustand kommt nach dem Start aus
  der History (`restoreState`), ein weiter ausgefallener Monitor alarmiert also nicht erneut.
- Schema-Änderungen: `SCHEMA_VERSION` erhöhen und Schritt in `migrations` (db/Database.kt) eintragen; neue
  Tabellen nur in `SchemaUtils.create` aufnehmen. Jede Erhöhung sperrt den Rollback auf `argos.jar.old` (ältere
  Builds lehnen neuere DBs ab) — deshalb bleibt `pending_alert` aus v0.1.0 und älter in alten DBs einfach liegen.
- Blockierende Aufrufe nur auf eigenen `Dispatchers.IO.limitedParallelism`-Views (Checks, DB-Reads, Mail);
  nie auf dem nackten `Dispatchers.IO`.
- Ktor-Shutdown-Hook ist per Property aus (`io.ktor.server.engine.ShutdownHook=false`); die Stop-Reihenfolge
  (Server → Checks → Zustellungen bis 30 s → Heartbeat → DB) steht in Main.kt.
- Ktor-CIO-Client für Checks: `requestTimeout = 0`, `connectTimeout = INFINITE` — nur das `withTimeout` des
  Checks darf einen Request beenden (`checks/HttpCheck.kt`). Derselbe Client (`clientWithRedirects`) bedient auch
  die Webhooks: Ktors eigene Timeout-Exceptions tragen die volle URL (Token) in der Message, die im Log landen würde.
  Keinen dritten `HttpClient` anlegen. Validierungsmeldungen enthalten ebenfalls keine URLs.
- Logging nur über Klogger: Klogger (ab 0.3.0) ist auch der SLF4J-Provider für Ktor/Hikari/Exposed (`slf4jBridge` in
  Main.kt, Bibliotheken ab WARN). Keinen zweiten Provider (slf4j-simple, logback) hinzufügen.
- `runCatching` in Coroutinen immer mit `.rethrowCancellation()` (`Coroutines.kt`), sonst wird ein
  Shutdown als fehlgeschlagener Check/Versand geloggt.
- Öffentliche Status-Pages (ohne `basicAuth`) zeigen keine Fehlertexte — die nennen interne Hosts/Ports.
- Zielplattform ist ausschließlich Linux — kein Code für Windows/macOS.
- Ping läuft über `/usr/bin/ping` (iputils, fest als `PING_BINARY`, keine PATH-Suche) per `ProcessBuilder`
  (`checks/PingCheck.kt`): kein root nötig, echte RTT aus `time=`, UP/DOWN aus dem Exit-Code, `LC_ALL=C`, Host hinter `--`,
  `destroyForcibly` nach Timeout. Ohne Binary schlägt der Check fehl (kein JDK-`isReachable`-Fallback: der
  braucht CAP_NET_RAW, sonst still TCP-Port-7). Latenzen sind `Double`-Millisekunden aus `nanoTime`.
- DNS-Caching ist per `Security.setProperty(...)` in `Main.kt` abgeschaltet.
- Die JVM läuft in UTC (`TimeZone.setDefault` als erste Zeile in `main`, Tests per `-Duser.timezone=UTC` in
  `build.gradle.kts`): Exposed schreibt SQLite-Zeitstempel als Text in der JVM-Default-Zone — nur in UTC bleibt die
  Sortierung über DST-Wechsel korrekt und `date(timestamp)` liefert UTC-Tage. Anzeige ebenfalls UTC mit Suffix.
- Status-Page-Verlauf: `dailySummaries` (db/CheckHistory.kt) aggregiert pro Tag in SQL (`GROUP BY date(timestamp)`),
  `StatusService` polstert auf `HISTORY_DAYS` (Tage ohne Daten = `checks == 0`) und cacht das Ergebnis `HISTORY_CACHE_TTL`
  lang pro Monitor (~12 ms pro Query bei Minuten-Checks — ungecacht wäre jede öffentliche Seite ein CPU-Verstärker),
  `web/HistoryChart.kt` rendert das
  Inline-SVG — nur Zahlen/Daten im Markup, deshalb `raw` auch auf öffentlichen Seiten erlaubt. Kein JavaScript.
- Config-Editor unter `/setup` (`resources/static/`, via `staticResources`): ein Textfeld für `config.json`, startet
  mit `example.json`; Datei laden per `File.text()`, Download als Blob. Kein Formular, kein JS-Modell der Config und
  keine JS-Kopie von Regeln oder Defaults. Geprüft wird ausschließlich serverseitig: `editor.js` schickt den Text
  300 ms nach der letzten Änderung an `POST /setup/validate` (`validateConfigJson` in ConfigLoader.kt = dieselbe
  Pipeline wie `loadConfig`) und zeigt die `issues`. Jede Änderung erhöht den `draft`-Zähler, nur die Antwort zum
  aktuellen Stand wird angezeigt; Download/Copy bleiben gesperrt, solange Issues offen sind, eine Antwort aussteht
  oder der Request fehlschlägt. Der Endpoint ist zustandslos (nichts gelesen/geschrieben, Body nie geloggt), ohne
  Auth und auch im Bootstrap-Zustand aktiv; Body-Limit 1 MiB über Ktors `RequestBodyLimit` (greift auch ohne
  `Content-Length`). Der Entwurf läuft über dieselbe Verbindung wie die Seite selbst — `/setup` nur über TLS/SSH-Tunnel.
  Tests: `ConfigLoaderTest` (`validateConfigJson`), `WebModuleTest` (Endpoint, Ressourcen, `example.json` = README-
  Beispiel); `editor.js` wird im Browser geprüft. Ressourcen-Pfade in `index.html` absolut (`/setup/…`), weil `/setup`
  ohne Slash ausgeliefert wird. UI-Sprache Englisch.
- Status-Page-Passwörter (`basicAuth.password`) stehen bewusst im Klartext in der Config — wie die SMTP-Passwörter und
  Webhook-Tokens daneben; `chmod 600` ist der Schutz. Vergleich in `WebModule.kt` per `MessageDigest.isEqual`, beide
  Felder immer (non-short-circuit `and`). Kein Hashing (Argon2 bis 0.1.0 entfernt: eigener CLI-Modus, 64 MiB pro
  Login-Versuch, Editor konnte das Feld nicht befüllen).
- Deployment: `scripts/install.sh` (Debian/systemd, `curl … | sudo bash` oder `sudo ./install.sh`) installiert ins
  aktuelle Verzeichnis, lädt `argos.jar` vom neuesten GitHub-Release (`nexus421/Argos`, Asset muss `argos.jar`
  heißen) und erzeugt die Unit (Service-User = `$SUDO_USER`, `--user` überschreibt; root technisch nicht nötig).
  Erneuter Lauf = Update. Die Betriebsanleitung steht nur im README (Abschnitt Deployment); eine von früheren
  Installer-Versionen erzeugte README.md (Marker `generated by Argos install.sh`) wird beim Update gelöscht.
  Die Unit existiert nur im Skript (`render_unit`), keine separate `.service`-Datei. Skript-URLs zeigen auf den
  Branch `master`.
  Das Skript nie lokal ausführen — Test in einer Debian-VM.

## Nicht im Scope (bewusste Entscheidung)

- Kein Login/Session/2FA, keine Mutations-API — der Config-Editor unter `/setup` ist keine: er erzeugt die
  Datei im Browser; `POST /setup/validate` prüft den Entwurf nur und speichert nichts.
- Keine persistente Alert-Warteschlange — nicht zustellbare Alerts werden geloggt, nicht nachgesendet.
- Kein Hot-Reload der Config — Änderung erfordert Neustart.
- Kein Docker-Support als Zielplattform.
- Kein TLS im Webserver — Argos läuft hinter einem Reverse-Proxy, der TLS terminiert.
- Kein Jitter und kein Wanduhr-Alignment im Scheduler, Bind-Fehler beendet den Prozess.
