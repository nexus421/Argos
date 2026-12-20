# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Project state

Argos ist ein kleines Kotlin/JVM-Monitoring (`bayern.kickner`): HTTP-, TCP- und Ping-Checks, Alarme per Webhook, eine
öffentliche Statusseite. Ein Fat Jar, eine JSON-Config, keine Datenbank, nur Linux. Aufbau von Repo, README, Unit und
Workflows folgt den Schwesterprojekten Dirl und Kodic.

Maßgeblich sind Code, dieses Dokument, `README.md` und `docs/`. Das Warum steht in `docs/decisions.md`, Neues dort
ergänzen. Packages: siehe `docs/development.md`.

## Commands

Gradle-Wrapper verwenden (`./gradlew`), keine System-Gradle-Installation.

```
./gradlew build shadowJar
./gradlew run --args="config=config.json"
./gradlew test
./gradlew test --tests "bayern.kickner.argos.config.ConfigLoaderTest"
```

`--tests` braucht bei Kotest den vollen Klassennamen, Wildcards finden nichts.

## Toolchain

- Versionen in `build.gradle.kts`, alle Abhängigkeiten in `gradle.lockfile` gepinnt: nach jeder Änderung
  `./gradlew dependencies --write-locks`.
- JVM-Toolchain Amazon Corretto 25. Tests: Kotest, Ktor `MockEngine` statt einer Mocking-Library.
- Klogger kommt aus `nexus421MavenReleases` und ist auch der einzige SLF4J-Provider (keinen zweiten hinzufügen).

## Code style

- `.not()` statt `!`.
- Kleine `if`s ohne Klammern, Bedingung zuerst einer `val` zuweisen, dann verzweigen.
- `runCatching` als Standard, in Coroutinen immer mit `.rethrowCancellation()` (`Coroutines.kt`).
- Sealed classes/interfaces statt nullable Felder plus Laufzeit-Checks (siehe `Check`). Die flache Config-Datei
  (`ConfigFile`, `MonitorEntry`) ist die Ausnahme und bleibt privat in `ConfigLoader.kt`.

## Regeln

- **Config:** Was einen Check crashen oder Alarme still verschlucken könnte, lehnt `parseConfig` ab. Neue Regel = dort
  plus Testfall in `ConfigLoaderTest`. Neues Feld = zusätzlich in `docs/configuration.md`. Meldungen enthalten nie
  JSON-Inhalt, URLs oder Header-Werte (Secrets). JSON-Beispiele in README und `docs/configuration.md`
  prüft ein Test.
- **`state.json`:** nur über `StateStore`. Checks ändern den Speicher, geschrieben wird alle 30 s und bei jedem DOWN/UP,
  immer atomar. `savedAt` ist zugleich der Heartbeat. Neue Felder brauchen einen Default (alte Dateien), unbekannte
  werden ignoriert (Rollback).
- **HTTP-Client:** genau einer (`sharedHttpClient`), ohne Redirects und ohne Ktor-eigene Timeouts: deren Exceptions
  tragen die volle URL (Token) in der Message. Zeitlimits setzt der Aufrufer per `withTimeout`.
- **Webhooks:** pro Webhook strikt der Reihe nach (`Mutex` in `Notifier`), sonst überholt ein UP das wiederholte DOWN.
  60 s pro Versuch, weil KNot synchron per SMTP zustellt. Kürzer erzeugt doppelte Mails.
- **Blockierende Aufrufe** (Socket, DNS, ping-Prozess) nur über `checks/BlockingTimeout.kt`, nie auf dem nackten
  `Dispatchers.IO`.
- **Statusseite:** öffentlich, deshalb nie Fehlertexte oder Adressen zeigen. Kein JavaScript (CSP verbietet es),
  nur dunkel, Animationen und Tooltips rein per CSS. Keine Einblend-Effekte (Reload alle 30 s).
- **Reihenfolge in `Main.kt`:** erst Port binden, dann „Argos started“ senden. Stop: Server, Checks, Zustellungen bis
  30 s, Speichern. Exit-Codes 1/64/78 gehören zu `RestartPreventExitStatus` in `deploy/argos.service`.
- **Ping** braucht kein root, aber `CAP_NET_RAW`. `CapabilityBoundingSet` in der Unit nie leeren.

## Nicht im Scope (bewusste Entscheidung)

Siehe Scope im README: keine Config-UI, kein Login, keine Mail, keine Datenbank, kein TLS, kein Hot-Reload, keine
persistente Alert-Warteschlange. Docker ist keine Zielplattform.
