# Development

JDK 25 (Amazon Corretto is the pinned toolchain, Gradle downloads it if missing). Always use the Gradle wrapper.

## Build and test

```bash
./gradlew build shadowJar
```

Compiles, runs all tests and builds `build/libs/argos.jar`. CI does the same on every push. One test sends a real ping
to loopback and is skipped without `/usr/bin/ping`.

```bash
./gradlew test --tests "bayern.kickner.argos.config.ConfigLoaderTest"
```

Kotest only finds a class by its full name.

## Run locally

```bash
./gradlew run --args="config=config.json"
```

`config.json` and `data/` are ignored by Git.

## Project layout

| Package | Content |
|---|---|
| `Main.kt` | Arguments, start and stop order |
| `config` | The config model, loading and validation |
| `checks` | HTTP, TCP and ping |
| `state` | What Argos remembers, DOWN and UP detection, `state.json` |
| `notify` | Webhook delivery and templates |
| `scheduler` | One loop per monitor |
| `web` | Status page and `/healthz` |

## Release

1. Set `version` in `build.gradle.kts`, commit and push.
2. Publish a release on GitHub with the tag `v<version>`.

[release.yml](../.github/workflows/release.yml) checks that tag and version match, runs all tests and attaches
`argos.jar` and `argos.jar.sha256`.

The actions are pinned to commit hashes. Once a week [Dependabot](../.github/dependabot.yml) opens one pull request with
all new versions.

## Updating dependencies

Every version, transitive ones included, is locked in [gradle.lockfile](../gradle.lockfile). After changing a version in
`build.gradle.kts`:

```bash
./gradlew dependencies --write-locks
```

Review the diff of the lockfile and commit both files.
