package bayern.kickner.argos.state

import bayern.kickner.argos.checks.CheckResult
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import java.time.Duration
import java.time.Instant
import java.time.LocalDate

private val start = Instant.parse("2026-12-20T12:00:00Z")
private val ok = CheckResult(true, 10.0, null)
private val bad = CheckResult(false, 5000.0, "broken")

class StateTest : FunSpec({

    test("DOWN on the third failure in a row, once, and UP on the next success") {
        var state = MonitorState()
        val changes = listOf(bad, bad, ok, bad, bad, bad, bad, ok, ok).mapIndexed { index, result ->
            val (next, change) = state.record(result, start.plusSeconds(60L * index), failuresBeforeAlert = 3)
            state = next
            change
        }
        changes shouldBe listOf(null, null, null, null, null, StateChange.DOWN, null, StateChange.UP, null)
    }

    test("failingSince is the first failure of the row and cleared by a success") {
        val first = MonitorState().record(bad, start, 3).first
        val second = first.record(bad, start.plusSeconds(60), 3).first
        second.failingSince shouldBe start.toEpochMilli()
        second.record(ok, start.plusSeconds(120), 3).first.failingSince.shouldBeNull()
    }

    test("every check counts for its UTC day, only successful ones for the latency") {
        var state = MonitorState()
        listOf(ok, ok.copy(responseTimeMs = 30.0), bad).forEach { state = state.record(it, start, 3).first }
        state = state.record(ok, Instant.parse("2026-12-21T00:00:00Z"), 3).first

        state.days shouldBe listOf(Day("2026-12-20", 3, 1, 40.0), Day("2026-12-21", 1, 0, 10.0))
        state.days.first().averageOkMillis shouldBe 20.0
        Day("2026-12-20", 2, 2).averageOkMillis.shouldBeNull()
    }

    test("days older than the history are dropped") {
        var state = MonitorState()
        repeat(40) { state = state.record(ok, start.plus(Duration.ofDays(it.toLong())), 3).first }

        state.days.size shouldBe HISTORY_DAYS
        state.days.first().date shouldBe "2026-12-30"
    }

    test("the history has one entry per day, also without checks") {
        val history = MonitorState(days = listOf(Day("2026-12-20", 5))).history(LocalDate.parse("2026-12-21"))

        history.size shouldBe HISTORY_DAYS
        history.takeLast(2) shouldBe listOf(Day("2026-12-20", 5), Day("2026-12-21"))
    }
})
