package bayern.kickner.argos.web

import bayern.kickner.argos.state.Day
import java.util.*

/** Two decimals below 1 ms, one below 10 ms, whole milliseconds above. */
fun formatLatency(millis: Double): String = when {
    millis < 1.0 -> String.format(Locale.ROOT, "%.2f ms", millis)
    millis < 10.0 -> String.format(Locale.ROOT, "%.1f ms", millis)
    else -> String.format(Locale.ROOT, "%.0f ms", millis)
}

/**
 * Share of successful checks over [days], null without any check. Rounded down, so `100 %` really means that nothing
 * failed.
 */
fun formatUptime(days: List<Day>): String? {
    val checks = days.sumOf { it.checks.toLong() }
    val failed = days.sumOf { it.failed.toLong() }
    if (checks == 0L) return null
    if (failed == 0L) return "100 %"
    val hundredths = (checks - failed) * 10_000 / checks
    return String.format(Locale.ROOT, "%d.%02d %%", hundredths / 100, hundredths % 100)
}
