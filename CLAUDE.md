# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Project state

Argos is a small Kotlin/JVM monitoring tool (`bayern.kickner`): HTTP, TCP and ping checks, alerts by webhook, a public
status page. One fat JAR, one JSON config, no database, Linux only. The structure of the repo, README, unit and
workflows follows the sister projects Dirl and Kodic.

What counts is the code, this document, `README.md` and `docs/`. The why is in `docs/decisions.md`, add new decisions
there. Packages: see `docs/development.md`.

## Commands

Use the Gradle wrapper (`./gradlew`), not a system Gradle installation.

```
./gradlew build shadowJar
./gradlew run --args="config=config.json"
./gradlew test
./gradlew test --tests "bayern.kickner.argos.config.ConfigLoaderTest"
```

With Kotest `--tests` needs the full class name, wildcards find nothing.

## Toolchain

- Versions are in `build.gradle.kts`, all dependencies are pinned in `gradle.lockfile`: run
  `./gradlew dependencies --write-locks` after every change.
- JVM toolchain Amazon Corretto 25. Tests: Kotest, Ktor `MockEngine` instead of a mocking library.
- Klogger comes from `nexus421MavenReleases` and is also the only SLF4J provider (do not add a second one).

## Code style

- `.not()` instead of `!`.
- Small `if`s without braces, assign the condition to a `val` first, then branch.
- `runCatching` by default, in coroutines always with `.rethrowCancellation()` (`Coroutines.kt`).
- Sealed classes/interfaces instead of nullable fields plus runtime checks (see `Check`). The flat config file
  (`ConfigFile`, `MonitorEntry`) is the exception and stays private in `ConfigLoader.kt`.

## Rules

- **Config:** `parseConfig` rejects whatever could crash a check or silently swallow alerts. A new rule goes there and
  gets a test case in `ConfigLoaderTest`. A new field also goes into `docs/configuration.md`. Messages never contain
  JSON content, URLs or header values (secrets). A test checks the JSON examples in the README and
  `docs/configuration.md`.
- **`state.json`:** only through `StateStore`. Checks change the memory, it is written every 30 s and on every DOWN/UP,
  always atomically. `savedAt` is also the heartbeat. New fields need a default (old files), unknown ones are ignored
  (rollback).
- **HTTP client:** exactly one (`sharedHttpClient`), without redirects and without Ktor's own timeouts: their exceptions
  carry the full URL (token) in the message. The caller sets time limits with `withTimeout`.
- **Webhooks:** strictly in order per webhook (`Mutex` in `Notifier`), otherwise an UP overtakes the repeated DOWN.
  60 s per attempt, because KNot delivers synchronously by SMTP. Less than that creates duplicate mails.
- **Blocking calls** (socket, DNS, ping process) only through `checks/BlockingTimeout.kt`, never on the bare
  `Dispatchers.IO`.
- **Status page:** public, so never show error texts or addresses. No JavaScript (the CSP forbids it), dark only,
  animations and tooltips purely in CSS. No fade-in effects (reload every 30 s).
- **Order in `Main.kt`:** bind the port first, then send "Argos started". Stop: server, checks, deliveries for up to
  30 s, save. The exit codes 1/64/78 belong to `RestartPreventExitStatus` in `deploy/argos.service`.
- **Ping** needs no root, but `CAP_NET_RAW`. Never empty `CapabilityBoundingSet` in the unit.

## Out of scope (deliberate decision)

See Scope in the README: no config UI, no login, no mail, no database, no TLS, no hot reload, no persistent alert
queue. Docker is not a target platform.
