package bayern.kickner.argos.web

import bayern.kickner.argos.state.Day
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.time.LocalDate

private val day = LocalDate.parse("2026-09-16")
private fun noData(at: LocalDate) = Day(at.toString())

/** A day with the given mean duration of its successful checks. */
private fun day(at: LocalDate, checks: Int, failed: Int, average: Double) = Day(at.toString(), checks, failed, average * (checks - failed))

class HistoryChartTest : FunSpec({

    test("grey stub without data, green when nothing failed, red as soon as one check failed") {
        barsOf(listOf(noData(day), day(day, 10, 0, 100.0), day(day, 10, 2, 50.0))).map { it.css } shouldBe listOf("nodata", "ok", "failed")
    }

    test("the height is the average latency relative to the slowest day, a day without any success is full height") {
        barsOf(listOf(day(day, 10, 0, 100.0), day(day, 10, 2, 50.0), day(day, 10, 10, 0.0), noData(day))).map { it.height } shouldBe listOf(100, 50, 100, 6)
    }

    test("days whose successful checks all took 0.0 ms are drawn at minimum height instead of failing on NaN") {
        barsOf(listOf(day(day, 10, 0, 0.0), day(day, 10, 1, 0.0))).map { it.height } shouldBe listOf(6, 6)
    }

    test("the tooltip names date, successful and all checks, uptime and average latency") {
        noData(day).tooltip() shouldBe "16.09.2026: no data"
        day(day, 1440, 3, 240.0).tooltip() shouldBe "16.09.2026: 1437 of 1440 checks ok, 99.79 % up, avg 240 ms"
        day(day, 5, 5, 0.0).tooltip() shouldBe "16.09.2026: 0 of 5 checks ok, 0.00 % up"
    }
})
