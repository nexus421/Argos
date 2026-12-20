package bayern.kickner.argos.scheduler

import bayern.kickner.argos.checks.executeCheck
import bayern.kickner.argos.config.AppConfig
import bayern.kickner.argos.config.Monitor
import bayern.kickner.argos.formatDuration
import bayern.kickner.argos.formatUtc
import bayern.kickner.argos.notify.Alert
import bayern.kickner.argos.notify.Notifier
import bayern.kickner.argos.repeatEvery
import bayern.kickner.argos.rethrowCancellation
import bayern.kickner.argos.state.StateChange
import bayern.kickner.argos.state.StateStore
import bayern.kickner.klogger.KLogger
import bayern.kickner.klogger.staticLog
import kotlinx.coroutines.CoroutineScope
import java.time.Duration
import java.time.Instant
import kotlin.time.Duration.Companion.seconds

private const val TAG = "Scheduler"

/** How often the state is saved. The time of the save is the heartbeat the next start compares with. */
val SAVE_INTERVAL = 30.seconds

/**
 * Runs every monitor in its own loop: check, then pause for its interval. Checks of one monitor never overlap and
 * missed ones are not caught up.
 *
 * @param scope Scope of all loops, cancelling it stops the checks.
 */
class Scheduler(
    private val config: AppConfig,
    private val store: StateStore,
    private val notifier: Notifier,
    private val scope: CoroutineScope
) {
    /** Starts all loops. The first check of every monitor runs at once. */
    fun start() {
        config.monitors.forEach { monitor ->
            scope.repeatEvery(monitor.intervalSeconds.seconds, "Monitor '${monitor.name}'") { runCheck(monitor) }
        }
        scope.repeatEvery(SAVE_INTERVAL, "Saving the state") { store.save() }
    }

    private suspend fun runCheck(monitor: Monitor) {
        val result = executeCheck(monitor.check, monitor.timeoutSeconds)
        val now = Instant.now()
        val (before, change) = store.record(monitor.name, result, now, config.failuresBeforeAlert)
        change ?: return

        val since = before.failingSince?.let { Instant.ofEpochMilli(it) } ?: now
        val alert = when (change) {
            StateChange.DOWN -> downAlert(monitor.name, since, result.message, config.failuresBeforeAlert)
            StateChange.UP -> upAlert(monitor.name, since, now)
        }
        staticLog(if (change == StateChange.DOWN) KLogger.Level.WARN else KLogger.Level.INFO, TAG) {
            "${alert.subject}${result.message?.let { ": $it" }.orEmpty()}"
        }
        // Sent before the save: a shutdown or a full disk must not swallow the alert. Saved at once, so a restart does
        // not repeat it
        notifier.send(alert)
        runCatching { store.save() }
            .rethrowCancellation()
            .onFailure { staticLog(KLogger.Level.ERROR, TAG) { "Could not save the state: $it" } }
    }
}

private fun downAlert(monitor: String, since: Instant, reason: String?, failures: Int) = Alert(
    status = "DOWN",
    monitor = monitor,
    subject = "$monitor is DOWN",
    body = """
        |Since: ${formatUtc(since)}
        |Failed checks in a row: $failures
        |Reason: ${reason ?: "unknown"}
    """.trimMargin()
)

private fun upAlert(monitor: String, since: Instant, now: Instant) = Alert(
    status = "UP",
    monitor = monitor,
    subject = "$monitor is UP again",
    body = """
        |Down since: ${formatUtc(since)}
        |Up since: ${formatUtc(now)}
        |Duration: ${formatDuration(Duration.between(since, now))}
    """.trimMargin()
)
