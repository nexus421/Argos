package bayern.kickner.argos.state

import bayern.kickner.argos.checks.CheckResult
import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/** Days of history kept and shown per monitor, today included. */
const val HISTORY_DAYS = 30

/**
 * Everything Argos remembers, the content of `state.json`. Timestamps are Unix milliseconds.
 *
 * @property savedAt Time of the last save, which is also the heartbeat: a gap on the next start was downtime.
 * @property monitors State per monitor name.
 */
@Serializable
data class State(val savedAt: Long = 0, val monitors: Map<String, MonitorState> = emptyMap())

/**
 * @property failures Failed checks in a row.
 * @property down Whether the DOWN alert went out and no check has succeeded since.
 * @property failingSince First failure of the current row, null when the last check succeeded.
 * @property last Outcome of the last check, null before the first one.
 * @property days One entry per UTC day with checks, oldest first, at most [HISTORY_DAYS].
 */
@Serializable
data class MonitorState(
    val failures: Int = 0,
    val down: Boolean = false,
    val failingSince: Long? = null,
    val last: LastCheck? = null,
    val days: List<Day> = emptyList()
)

/** The last check: when it finished and how long it took. */
@Serializable
data class LastCheck(val at: Long, val millis: Double)

/**
 * Totals of one UTC day.
 *
 * @property date ISO date, `2026-12-20`.
 * @property okMillis Sum of the durations of all successful checks.
 */
@Serializable
data class Day(val date: String, val checks: Int = 0, val failed: Int = 0, val okMillis: Double = 0.0) {
    /** Mean duration of the successful checks, null when none succeeded. */
    val averageOkMillis: Double? get() = (checks - failed).takeIf { it > 0 }?.let { okMillis / it }
}

/** A change worth an alert. */
enum class StateChange { DOWN, UP }

/**
 * Adds the [result] of a check that finished at [now]. The monitor goes DOWN with the [failuresBeforeAlert]th failure in
 * a row and UP with the first success after that.
 *
 * @return the new state and the change, null when there is nothing to report.
 */
fun MonitorState.record(result: CheckResult, now: Instant, failuresBeforeAlert: Int): Pair<MonitorState, StateChange?> {
    val failures = if (result.success) 0 else failures + 1
    val isDown = result.success.not() && (down || failures >= failuresBeforeAlert)
    val next = MonitorState(
        failures = failures,
        down = isDown,
        failingSince = if (result.success) null else failingSince ?: now.toEpochMilli(),
        last = LastCheck(now.toEpochMilli(), result.responseTimeMs),
        days = days.plusCheck(result, now)
    )
    val change = when {
        isDown && down.not() -> StateChange.DOWN
        isDown.not() && down -> StateChange.UP
        else -> null
    }
    return next to change
}

private fun List<Day>.plusCheck(result: CheckResult, now: Instant): List<Day> {
    val today = now.utcDay()
    val previous = firstOrNull { it.date == today.toString() } ?: Day(today.toString())
    val updated = previous.copy(
        checks = previous.checks + 1,
        failed = previous.failed + if (result.success) 0 else 1,
        okMillis = previous.okMillis + if (result.success) result.responseTimeMs else 0.0
    )
    return (filterNot { it.date == updated.date } + updated).sortedBy { it.date }.within(today)
}

/** Only the days of the last [HISTORY_DAYS]. ISO dates sort like the days they name. */
fun List<Day>.within(today: LocalDate): List<Day> {
    val oldest = today.minusDays(HISTORY_DAYS - 1L).toString()
    return filter { it.date >= oldest }
}

/** One entry for each of the last [HISTORY_DAYS], oldest first. A day without checks has `checks == 0`. */
fun MonitorState.history(today: LocalDate): List<Day> {
    val byDate = days.associateBy { it.date }
    return (HISTORY_DAYS - 1L downTo 0L).map { today.minusDays(it).toString() }.map { byDate[it] ?: Day(it) }
}

/** The UTC day of this instant. */
fun Instant.utcDay(): LocalDate = atOffset(ZoneOffset.UTC).toLocalDate()
