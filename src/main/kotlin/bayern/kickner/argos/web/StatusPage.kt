package bayern.kickner.argos.web

import bayern.kickner.argos.config.AppConfig
import bayern.kickner.argos.formatUtc
import bayern.kickner.argos.state.HISTORY_DAYS
import bayern.kickner.argos.state.MonitorState
import bayern.kickner.argos.state.StateStore
import bayern.kickner.argos.state.history
import bayern.kickner.argos.state.utcDay
import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.html.*
import io.ktor.server.response.*
import kotlinx.html.*
import java.time.Instant
import java.time.LocalDate

private const val CSS = """
:root { color-scheme: light dark; --bg: #f6f7f9; --card: #fff; --fg: #1f2328; --line: #d9dde3; --muted: #626a75; --up: #1a7f37; --down: #b91c1c; }
@media (prefers-color-scheme: dark) { :root { --bg: #14171c; --card: #1d2127; --fg: #dde1e6; --line: #363c45; --muted: #9aa3af; --up: #4ade80; --down: #f87171; } }
* { box-sizing: border-box; }
body { font-family: system-ui, sans-serif; max-width: 860px; margin: 2rem auto; padding: 0 1rem; background: var(--bg); color: var(--fg); }
header { display: flex; align-items: center; gap: .75rem; margin-bottom: 1.25rem; }
h1 { font-size: 1.5rem; margin: 0; }
h2 { font-size: 1.05rem; margin: 0; overflow-wrap: anywhere; }
.summary, .monitor { background: var(--card); border: 1px solid var(--line); border-radius: 10px; padding: 1rem; margin-bottom: .75rem; }
.summary { font-weight: 600; border-left: 5px solid var(--up); }
.summary.DOWN { border-left-color: var(--down); }
.summary.UNKNOWN { border-left-color: var(--muted); }
.monitor-head { display: flex; justify-content: space-between; gap: 1rem; }
.state { font-weight: 700; color: var(--muted); }
.state.UP { color: var(--up); }
.state.DOWN { color: var(--down); }
.muted { color: var(--muted); font-size: .875rem; margin: .4rem 0 0; }
svg.history { display: block; width: 100%; height: 40px; margin-top: .75rem; }
.bar-ok { fill: var(--up); }
.bar-failed { fill: var(--down); }
.bar-nodata { fill: var(--line); }
"""

/** State on the page. A single failed check does not count yet, DOWN is what was also alerted. */
internal enum class Status { UP, DOWN, UNKNOWN }

internal val MonitorState.status: Status
    get() = when {
        last == null -> Status.UNKNOWN
        down -> Status.DOWN
        else -> Status.UP
    }

/**
 * The public status page, rendered on the server and without any script. It never shows error texts, they name
 * internal hosts and ports. Those are in the alerts and in the log.
 */
suspend fun ApplicationCall.respondStatusPage(config: AppConfig, store: StateStore, now: Instant = Instant.now()) {
    val monitors = config.monitors.filter { it.public }.map { it.name to store.monitor(it.name) }
    response.header(HttpHeaders.CacheControl, "no-store")
    respondHtml {
        lang = "en"
        head {
            meta(charset = "UTF-8")
            meta(name = "viewport", content = "width=device-width, initial-scale=1")
            meta { httpEquiv = "refresh"; content = "30" }
            title { +config.title }
            link(rel = "icon", href = "/static/favicon.svg", type = "image/svg+xml")
            style { unsafe { raw(CSS) } }
        }
        body {
            header {
                img(src = "/static/favicon.svg", alt = "") { width = "36"; height = "36" }
                h1 { +config.title }
            }
            summary(monitors.map { it.second.status })
            monitors.forEach { (name, state) -> monitor(name, state, now.utcDay()) }
            p(classes = "muted") { +"Updated ${formatUtc(now)}, refreshes every 30 s. Monitored by Argos." }
        }
    }
}

private fun FlowContent.summary(states: List<Status>) {
    val down = states.count { it == Status.DOWN }
    val (status, text) = when {
        down > 0 -> Status.DOWN to "$down of ${states.size} services down"
        states.isEmpty() || Status.UNKNOWN in states -> Status.UNKNOWN to "Waiting for the first checks"
        else -> Status.UP to "All services are up"
    }
    div(classes = "summary $status") { +text }
}

private fun FlowContent.monitor(name: String, state: MonitorState, today: LocalDate) {
    val history = state.history(today)
    val last = state.last?.let { "${formatLatency(it.millis)}, checked ${formatUtc(Instant.ofEpochMilli(it.at))}" } ?: "Not checked yet"
    val uptime = formatUptime(history)?.let { "$it up in $HISTORY_DAYS days, " }.orEmpty()
    div(classes = "monitor") {
        div(classes = "monitor-head") {
            h2 { +name }
            span(classes = "state ${state.status}") { +state.status.name }
        }
        unsafe { raw(renderHistorySvg(history)) }
        p(classes = "muted") { +"$uptime$last" }
    }
}
