package bayern.kickner.argos.web

import bayern.kickner.argos.state.Day
import kotlinx.html.*
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

/** Percent of the chart height, so that a very fast day or one without checks is still visible. */
private const val MIN_BAR_HEIGHT = 6

private val dayFormat: DateTimeFormatter = DateTimeFormatter.ofPattern("dd.MM.yyyy")

/** One bar: its CSS class and its height in percent. */
internal data class Bar(val css: String, val height: Int)

/**
 * One bar per day: the height is the average latency relative to the slowest day, red means at least one check failed,
 * a grey stub is a day without checks. A day on which everything failed has no latency and is drawn at full height.
 */
internal fun barsOf(history: List<Day>): List<Bar> {
    val slowest = history.mapNotNull { it.averageOkMillis }.maxOrNull() ?: 0.0
    // Guards the NaN of 0.0 / 0.0, on which roundToInt would throw
    fun scaled(average: Double) = if (slowest > 0.0) (average / slowest * 100).roundToInt().coerceAtLeast(MIN_BAR_HEIGHT) else MIN_BAR_HEIGHT
    return history.map { day ->
        val average = day.averageOkMillis
        when {
            day.checks == 0 -> Bar("nodata", MIN_BAR_HEIGHT)
            average == null -> Bar("failed", 100)
            else -> Bar(if (day.failed > 0) "failed" else "ok", scaled(average))
        }
    }
}

/** `20.12.2026: 1433 of 1440 checks ok, 99.51 % up, avg 18 ms` */
internal fun Day.tooltip(): String {
    val day = dayFormat.format(LocalDate.parse(date))
    val uptime = formatUptime(listOf(this)) ?: return "$day: no data"
    val latency = averageOkMillis?.let { ", avg ${formatLatency(it)}" }.orEmpty()
    return "$day: ${checks - failed} of $checks checks ok, $uptime up$latency"
}

/**
 * Draws [barsOf] as plain elements. The tooltip is pure CSS and shows on hover and on tap: `tabindex` -1 makes a bar
 * react to a tap without adding 30 stops per monitor for keyboard users.
 */
internal fun FlowContent.historyChart(history: List<Day>) {
    div(classes = "history") {
        history.zip(barsOf(history)).forEach { (day, bar) ->
            div(classes = "day") {
                attributes["tabindex"] = "-1"
                div(classes = "bar ${bar.css}") { style = "height:${bar.height}%" }
                span(classes = "tip") { +day.tooltip() }
            }
        }
    }
}
