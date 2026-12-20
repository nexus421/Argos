package bayern.kickner.argos

import bayern.kickner.argos.checks.sharedHttpClient
import bayern.kickner.argos.config.AppConfig
import bayern.kickner.argos.config.loadConfig
import bayern.kickner.argos.notify.Alert
import bayern.kickner.argos.notify.Notifier
import bayern.kickner.argos.scheduler.Scheduler
import bayern.kickner.argos.state.StateStore
import bayern.kickner.argos.web.Health
import bayern.kickner.argos.web.argos
import bayern.kickner.klogger.KLogger
import bayern.kickner.klogger.slf4j.slf4jBridge
import bayern.kickner.klogger.staticLog
import io.ktor.server.cio.*
import io.ktor.server.engine.*
import kotlinx.coroutines.*
import java.time.Duration
import java.time.Instant
import kotlin.system.exitProcess
import kotlin.time.Duration.Companion.seconds

private const val TAG = "Main"

/** Port taken or disk full: a later try may work. */
private const val EXIT_START_FAILED = 1

/** `EX_USAGE` from sysexits.h: an unknown command line argument. */
private const val EXIT_USAGE = 64

/** `EX_CONFIG` from sysexits.h: config or data directory rejected. A restart cannot fix it. */
private const val EXIT_CONFIG_ERROR = 78

/** Being away at least this long is reported on the next start, and `/healthz` fails when nothing was saved for it. */
val OFFLINE_THRESHOLD: Duration = Duration.ofMinutes(2)

/** How long a shutdown waits for running checks to end. They are cancelled, so this is only a safety net. */
private val CHECKS_STOP = 5.seconds

/** How long a shutdown waits for alerts that are still being delivered. */
private val DELIVERY_DRAIN = 30.seconds

private const val USAGE = "Usage: java -jar argos.jar [config=<path> | config=-] [check]"

/** The version from the manifest of the fat JAR. */
private val version: String = object {}.javaClass.`package`?.implementationVersion ?: "dev"

/** The parsed command line. With [checkOnly] Argos validates the config and ends. */
data class Arguments(val configPath: String, val checkOnly: Boolean)

/** Entry point, see [USAGE]. */
fun main(args: Array<String>) {
    // Without a cache a changed DNS entry is used right away
    java.security.Security.setProperty("networkaddress.cache.ttl", "0")
    java.security.Security.setProperty("networkaddress.cache.negative.ttl", "0")
    // Argos stops the server itself, in the order of stopOnShutdown
    System.setProperty("io.ktor.server.engine.ShutdownHook", "false")
    KLogger.configure {
        logToConsole()
        minLevel = KLogger.Level.INFO
        // Ktor logs through SLF4J, only its warnings and errors are worth the journal
        slf4jBridge { minLevel = KLogger.Level.WARN }
    }

    val arguments = when (val parsed = parseArguments(args)) {
        is ResultOf2.Success -> parsed.value
        is ResultOf2.Failure -> fail(EXIT_USAGE, "${parsed.value} $USAGE")
    }
    val config = when (val result = loadConfig(arguments.configPath)) {
        is ResultOf2.Success -> result.value
        is ResultOf2.Failure -> fail(EXIT_CONFIG_ERROR, result.value)
    }
    if (arguments.checkOnly) {
        staticLog(KLogger.Level.INFO, TAG) { "The config is valid: ${config.monitors.size} monitor(s), ${config.webhooks.size} webhook(s)" }
        return
    }
    serve(config)
}

/** Parses `config=<path>` (default `config.json`) and `check`. */
internal fun parseArguments(args: Array<String>): ResultOf2<Arguments, String> {
    val unknown = args.filterNot { it == "check" || (it.startsWith("config=") && it.length > "config=".length) }
    if (unknown.isNotEmpty()) return ResultOf2.Failure("Unknown argument(s): ${unknown.joinToString(" ")}.")
    val path = args.lastOrNull { it.startsWith("config=") }?.substringAfter("=") ?: "config.json"
    return ResultOf2.Success(Arguments(path, checkOnly = "check" in args))
}

private fun serve(config: AppConfig) {
    val store = runCatching { StateStore.open(config.dataDir) }
        .getOrElse { fail(EXIT_CONFIG_ERROR, "The data directory '${config.dataDir}' cannot be used: $it") }

    val errorHandler = CoroutineExceptionHandler { _, error ->
        staticLog(KLogger.Level.ERROR, TAG) { "Unhandled error in a background job: $error" }
    }
    val checkScope = CoroutineScope(SupervisorJob() + Dispatchers.Default + errorHandler)
    // Deliveries have their own scope: a shutdown cancels the checks at once but lets alerts finish
    val deliveryScope = CoroutineScope(SupervisorJob() + Dispatchers.Default + errorHandler)
    val notifier = Notifier(config.webhooks, sharedHttpClient, deliveryScope)
    if (config.webhooks.isEmpty()) staticLog(KLogger.Level.WARN, TAG) { "No webhooks configured, nobody is alerted" }

    // Bound first: restarts because of a taken port must not send "Argos started" every few seconds
    val server = embeddedServer(CIO, host = config.host, port = config.port) { argos(config, store, Health(store, notifier)) }
    runCatching { server.start(wait = false) }
        .onFailure { fail(EXIT_START_FAILED, "Could not listen on ${config.host}:${config.port}: $it") }

    val startedAt = Instant.now()
    val lastSeen = store.savedAt
    runCatching { runBlocking { store.save(startedAt) } }
        .onFailure { fail(EXIT_START_FAILED, "The state cannot be saved in '${config.dataDir}': $it") }

    staticLog(KLogger.Level.INFO, TAG) { "Argos $version on http://${config.host}:${config.port}, ${config.monitors.size} monitor(s)" }
    notifier.send(startAlert(lastSeen, startedAt))
    Scheduler(config, store, notifier, checkScope).start()

    stopOnShutdown(server, checkScope, deliveryScope, store)
    Thread.currentThread().join()
}

/** Tells that Argos runs again and, after [OFFLINE_THRESHOLD], for how long nothing was monitored. */
internal fun startAlert(lastSeen: Instant?, startedAt: Instant): Alert {
    val away = lastSeen?.let { Duration.between(it, startedAt) }
    if (away == null || away < OFFLINE_THRESHOLD) {
        return Alert("SYSTEM", "Argos", "Argos started", "Started: ${formatUtc(startedAt)}\nVersion: $version")
    }
    return Alert(
        "SYSTEM", "Argos", "Argos was offline",
        """
            |Nothing was monitored in this time.
            |
            |From: ${formatUtc(lastSeen)}
            |To: ${formatUtc(startedAt)}
            |Duration: ${formatDuration(away)}
        """.trimMargin()
    )
}

private fun stopOnShutdown(server: EmbeddedServer<*, *>, checks: CoroutineScope, deliveries: CoroutineScope, store: StateStore) {
    Runtime.getRuntime().addShutdownHook(Thread {
        runCatching { server.stop(500, 2_000) }.onFailure { staticLog(KLogger.Level.WARN, TAG) { "The web server did not stop cleanly: $it" } }
        runBlocking {
            // Waits for the checks, so an alert that is just being sent is among the deliveries below
            withTimeoutOrNull(CHECKS_STOP) { checks.coroutineContext.job.cancelAndJoin() }
            val drained = withTimeoutOrNull(DELIVERY_DRAIN) { deliveries.coroutineContext.job.children.toList().joinAll() }
            if (drained == null) staticLog(KLogger.Level.WARN, TAG) { "Stopped although alerts were still being delivered" }
            runCatching { store.save() }.onFailure { staticLog(KLogger.Level.ERROR, TAG) { "Could not save the state: $it" } }
        }
    })
}

/** Logs [message] as error and ends the process with [code]. */
private fun fail(code: Int, message: String): Nothing {
    staticLog(KLogger.Level.ERROR, TAG) { message }
    exitProcess(code)
}
