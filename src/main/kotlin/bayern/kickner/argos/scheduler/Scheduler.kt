package bayern.kickner.argos.scheduler

import bayern.kickner.argos.checks.executeCheck
import bayern.kickner.argos.config.AppConfig
import bayern.kickner.argos.config.MonitorConfig
import bayern.kickner.argos.db.*
import bayern.kickner.argos.formatUtc
import bayern.kickner.argos.notify.*
import bayern.kickner.argos.repeatEvery
import bayern.kickner.argos.rethrowCancellation
import bayern.kickner.argos.selfmonitor.writeHeartbeat
import bayern.kickner.klogger.KLogger
import bayern.kickner.klogger.staticLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.jetbrains.exposed.v1.jdbc.Database
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.seconds

private const val TAG = "Scheduler"
val HEARTBEAT_INTERVAL = 30.seconds
private val CLEANUP_INTERVAL = 1.days

/** Subject and body of an alert. */
private data class AlertText(val event: MonitorEvent, val subject: String, val body: String)

/**
 * Runs every monitor in its own loop (check, then pause for its interval), writes heartbeats and cleans up old
 * history.
 *
 * A monitor's checks never overlap because its loop is sequential; missed runs are not caught up. Alert delivery
 * runs in [notificationScope], detached from the check, so a slow SMTP server neither blocks the next check nor
 * is cancelled together with the checks on shutdown. Alerts are not persisted: the [NotificationDispatcher]
 * retries each channel a few times and logs the ones it could not reach.
 *
 * @property config Application configuration.
 * @property database Database connection.
 * @property scope Scope for the monitor and housekeeping loops; cancelled first on shutdown.
 * @property notificationScope Scope for alert deliveries; drained (with a timeout) on shutdown.
 * @property notificationDispatcher Dispatcher for routing alert notifications.
 */
class Scheduler(
    private val config: AppConfig,
    private val database: Database,
    private val scope: CoroutineScope,
    private val notificationScope: CoroutineScope,
    private val notificationDispatcher: NotificationDispatcher
) {
    private val runtimeState = ConcurrentHashMap<String, MonitorRuntimeState>()

    /** Wall-clock time of the previous heartbeat; a much later next one means the process was suspended. */
    private var lastHeartbeat: Instant = Instant.now()

    /**
     * Current trigger state of a monitor, or null if it has not been evaluated yet.
     */
    fun stateOf(monitorId: String): MonitorRuntimeState? = runtimeState[monitorId]

    /**
     * Rebuilds the trigger state of every monitor from the stored history. Call before [start].
     */
    suspend fun restoreState() {
        config.monitors.forEach { monitor ->
            val latest = latestResults(database, monitor.id, config.flappingThreshold)
            runtimeState[monitor.id] = stateFromHistory(latest.map { it.success }, config.flappingThreshold)
        }
    }

    /**
     * Starts the monitor loops and the housekeeping loops. Every monitor runs once right away: a restart must
     * not leave an outage undetected until its next interval.
     */
    fun start() {
        config.monitors.forEach { monitor ->
            scope.repeatEvery(monitor.intervalSeconds.seconds, "Monitor '${monitor.id}'") { runCheck(monitor) }
        }
        scope.repeatEvery(HEARTBEAT_INTERVAL, "Heartbeat") { heartbeat() }
        scope.repeatEvery(CLEANUP_INTERVAL, "Retention cleanup") { cleanupOldHistory() }
    }

    /**
     * Writes a heartbeat. The loop runs on the monotonic clock, so a wall-clock gap beyond the interval means the
     * process was suspended (or the clock jumped forward); at [AppConfig.heartbeatGapMinutesThreshold] it is reported.
     */
    internal suspend fun heartbeat(now: Instant = Instant.now()) {
        val previous = lastHeartbeat
        lastHeartbeat = now
        val pausedSeconds = Duration.between(previous, now).seconds - HEARTBEAT_INTERVAL.inWholeSeconds
        val report = pausedSeconds >= config.heartbeatGapMinutesThreshold * 60L
        if (report) {
            staticLog(
                KLogger.Level.WARN,
                TAG
            ) { "No checks ran for about $pausedSeconds s (process suspended or clock jumped forward); resuming without replaying missed checks." }
            notificationScope.launch { notifyPause(previous, now) }
        }
        writeHeartbeat(database, now)
    }

    /**
     * Executes a single monitor check, evaluates the trigger, stores the result and hands a triggered alert to
     * [notificationScope]. A failing history write is logged but never suppresses the alert.
     */
    private suspend fun runCheck(monitor: MonitorConfig) {
        val result = executeCheck(monitor.check, monitor.timeoutSeconds)
        val finishedAt = Instant.now()

        // For the recovery text; read before the success is stored, otherwise the streak is already closed
        val wasDown = runtimeState[monitor.id]?.currentlyDown == true
        val downSince = if (result.success && wasDown) runCatching { failingSince(database, monitor.id) }.rethrowCancellation().getOrNull() else null

        val alert = when (transition(monitor.id, result.success)) {
            TriggerDecision.SendDownNotification ->
                AlertText(MonitorEvent.DOWN, "${monitor.name} is DOWN", "Detected at ${formatUtc(finishedAt)}. ${result.message ?: "No detail provided"}")
            TriggerDecision.SendRecoveryNotification ->
                AlertText(MonitorEvent.UP, "${monitor.name} is UP again", recoveryBody(downSince, finishedAt))
            TriggerDecision.None -> null
        }

        val entry = CheckHistoryEntry(monitor.id, finishedAt, result.success, result.responseTimeMs, result.message)
        runCatching { recordCheck(database, entry) }
            .rethrowCancellation()
            .onFailure { staticLog(KLogger.Level.ERROR, TAG) { "Monitor '${monitor.id}': could not store check result: ${it.message}" } }

        alert ?: return
        notificationScope.launch {
            notificationDispatcher.sendMonitorNotification(
                monitor.id, monitor.name, alert.subject, alert.body, alert.event, monitor.notificationChannelIds
            )
        }
    }

    /**
     * Atomically advances the trigger state of [monitorId] and returns the resulting decision.
     */
    private fun transition(monitorId: String, checkSucceeded: Boolean): TriggerDecision {
        var decision: TriggerDecision = TriggerDecision.None
        runtimeState.compute(monitorId) { _, previous ->
            val (next, nextDecision) = evaluateTrigger(previous ?: MonitorRuntimeState(), checkSucceeded, config.flappingThreshold)
            decision = nextDecision
            next
        }
        return decision
    }

    private fun recoveryBody(downSince: Instant?, now: Instant): String {
        downSince ?: return "Recovered"
        return "Recovered. Down since ${formatUtc(downSince)} (${formatDuration(Duration.between(downSince, now))})."
    }

    private suspend fun notifyPause(previousHeartbeat: Instant, now: Instant) {
        notificationDispatcher.sendSystemNotification(
            subject = "Argos: scheduler paused",
            body = "No checks ran between ${formatUtc(previousHeartbeat)} and ${formatUtc(now)} " +
                    "(${
                        Duration.between(
                            previousHeartbeat,
                            now
                        ).seconds
                    } s) — the process was suspended or the clock jumped forward. Checks resumed normally."
        )
    }

    /**
     * Deletes check history rows older than the configured retention period.
     */
    private suspend fun cleanupOldHistory() {
        val cutoff = Instant.now().minus(Duration.ofDays(config.retentionDays.toLong()))
        val deleted = deleteHistoryOlderThan(database, cutoff)
        if (deleted > 0) staticLog(KLogger.Level.INFO, TAG) { "Retention cleanup removed $deleted check results older than $cutoff." }
    }

}

/**
 * Human-readable outage length for the recovery alert.
 */
fun formatDuration(duration: Duration): String {
    val seconds = duration.seconds.coerceAtLeast(0)
    return when {
        seconds < 60 -> "$seconds s"
        seconds < 3600 -> "${seconds / 60} min ${seconds % 60} s"
        else -> "${seconds / 3600} h ${seconds % 3600 / 60} min"
    }
}
