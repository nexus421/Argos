package bayern.kickner.argos

import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

private val utcTimestamp: DateTimeFormatter = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm:ss 'UTC'").withZone(ZoneOffset.UTC)

/** The one timestamp format of status page and alerts. Always UTC, so the zone of server or reader does not matter. */
fun formatUtc(instant: Instant): String = utcTimestamp.format(instant)

/** Length of an outage for humans. */
fun formatDuration(duration: Duration): String {
    val seconds = duration.seconds.coerceAtLeast(0)
    return when {
        seconds < 60 -> "$seconds s"
        seconds < 3600 -> "${seconds / 60} min ${seconds % 60} s"
        else -> "${seconds / 3600} h ${seconds % 3600 / 60} min"
    }
}
