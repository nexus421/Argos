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

/** Seconds between two reloads, also the length of the progress line at the top. */
private const val REFRESH_SECONDS = 30

/** Dark only, on purpose. No entry animations: the page reloads every [REFRESH_SECONDS] and would repeat them each time. */
private const val CSS = """
:root { color-scheme: dark; --bg: #0b0f1a; --card: #121829; --fg: #dde4f0; --line: #232c44; --muted: #8b97b3; --up: #3ddc97; --down: #f0506a; --accent: #4f7cff; }
* { box-sizing: border-box; }
body { font-family: system-ui, sans-serif; max-width: 860px; margin: 2rem auto; padding: 0 1rem; background: var(--bg); color: var(--fg); }
header { display: flex; align-items: center; gap: 1.1rem; margin-bottom: 1.5rem; }
h1 { font-size: 1.6rem; margin: 0 0 .25rem; overflow-wrap: anywhere; }
h2 { font-size: 1.05rem; margin: 0; overflow-wrap: anywhere; }
.refresh { position: fixed; top: 0; left: 0; width: 100%; height: 2px; background: var(--accent); transform-origin: left; animation: refresh ${REFRESH_SECONDS}s linear forwards; }
.summary { margin: 0; font-weight: 600; color: var(--up); }
.summary.DOWN { color: var(--down); }
.summary.UNKNOWN { color: var(--muted); }
.monitor { background: var(--card); border: 1px solid var(--line); border-radius: 12px; padding: 1rem; margin-bottom: .75rem; transition: border-color .2s; }
.monitor:hover { border-color: #3d4c75; }
.monitor.DOWN { animation: breathe 3s infinite; }
.monitor-head { display: flex; align-items: center; gap: .7rem; }
.state { margin-left: auto; font-weight: 700; color: var(--muted); }
.UP .state { color: var(--up); }
.DOWN .state { color: var(--down); }
.dot { position: relative; flex-shrink: 0; width: 9px; height: 9px; border-radius: 50%; background: var(--muted); }
.UP .dot { background: var(--up); }
.DOWN .dot { background: var(--down); }
.UP .dot::after, .DOWN .dot::after { content: ""; position: absolute; inset: 0; border-radius: 50%; background: inherit; animation: ping 2.4s infinite; }
.DOWN .dot::after { animation-duration: 1.1s; }
.muted { color: var(--muted); font-size: .875rem; margin: .5rem 0 0; }
.history { display: flex; gap: 2px; height: 44px; margin-top: .8rem; }
.day { position: relative; flex: 1; display: flex; align-items: flex-end; outline: none; cursor: pointer; }
.bar { width: 100%; border-radius: 2px; background: var(--line); transition: opacity .15s; }
.bar.ok { background: var(--up); }
.bar.failed { background: var(--down); }
.history:hover .bar, .history:focus-within .bar { opacity: .4; }
.history .day:hover .bar, .history:not(:hover) .day:focus .bar { opacity: 1; }
.tip { display: none; position: absolute; z-index: 1; bottom: calc(100% + 6px); left: 50%; transform: translateX(-50%); white-space: nowrap; pointer-events: none; background: #232c44; border: 1px solid #3d4c75; border-radius: 6px; padding: .3rem .55rem; font-size: .8rem; }
.day:nth-child(-n+10) .tip { left: 0; transform: none; }
.day:nth-child(n+21) .tip { left: auto; right: 0; transform: none; }
.day:hover .tip, .history:not(:hover) .day:focus .tip { display: block; }
@media (max-width: 560px) { .history { position: relative; } .day { position: static; } .history .day .tip { left: 0; right: 0; transform: none; text-align: center; white-space: normal; } }
@keyframes refresh { from { transform: scaleX(0); } to { transform: scaleX(1); } }
@keyframes ping { 0% { transform: scale(1); opacity: .7; } 80%, 100% { transform: scale(2.8); opacity: 0; } }
@keyframes breathe { 0%, 100% { border-color: #4a2230; } 50% { border-color: var(--down); } }
$EYES_CSS
@media (prefers-reduced-motion: reduce) { *, *::after { animation: none !important; } .refresh { display: none; } }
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
            meta(name = "color-scheme", content = "dark")
            meta { httpEquiv = "refresh"; content = "$REFRESH_SECONDS" }
            title { +config.title }
            link(rel = "icon", href = "/static/favicon.svg", type = "image/svg+xml")
            style { unsafe { raw(CSS) } }
        }
        body {
            val states = monitors.map { it.second.status }
            div(classes = "refresh")
            header {
                unsafe { raw(renderEyes(down = states.count { it == Status.DOWN })) }
                div {
                    h1 { +config.title }
                    summary(states)
                }
            }
            monitors.forEach { (name, state) -> monitor(name, state, now.utcDay()) }
            p(classes = "muted") { +"Updated ${formatUtc(now)}, refreshes every $REFRESH_SECONDS s. Monitored by Argos." }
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
    p(classes = "summary $status") { +text }
}

private fun FlowContent.monitor(name: String, state: MonitorState, today: LocalDate) {
    val history = state.history(today)
    val last = state.last?.let { "${formatLatency(it.millis)}, checked ${formatUtc(Instant.ofEpochMilli(it.at))}" } ?: "Not checked yet"
    val uptime = formatUptime(history)?.let { "$it up in $HISTORY_DAYS days, " }.orEmpty()
    div(classes = "monitor ${state.status}") {
        div(classes = "monitor-head") {
            span(classes = "dot")
            h2 { +name }
            span(classes = "state") { +state.status.name }
        }
        historyChart(history)
        p(classes = "muted") { +"$uptime$last" }
    }
}
