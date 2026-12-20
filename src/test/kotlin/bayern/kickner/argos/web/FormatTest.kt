package bayern.kickner.argos.web

import bayern.kickner.argos.state.Day
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

class FormatTest : FunSpec({

    test("sub-millisecond latencies keep two decimals") {
        formatLatency(0.036) shouldBe "0.04 ms"
    }

    test("single-digit milliseconds keep one decimal") {
        formatLatency(1.44) shouldBe "1.4 ms"
    }

    test("larger latencies are whole milliseconds") {
        formatLatency(12.0) shouldBe "12 ms"
        formatLatency(5000.4) shouldBe "5000 ms"
    }

    test("formatting is locale independent") {
        java.util.Locale.setDefault(java.util.Locale.GERMANY)
        formatLatency(0.5) shouldBe "0.50 ms"
    }

    test("uptime is rounded down, only a clean history is 100 %") {
        formatUptime(listOf(Day("2026-12-19", 1440), Day("2026-12-20", 0))) shouldBe "100 %"
        formatUptime(listOf(Day("2026-12-19", 1_000_000, 1))) shouldBe "99.99 %"
        formatUptime(listOf(Day("2026-12-19", 3, 2), Day("2026-12-20", 1))) shouldBe "50.00 %"
        formatUptime(listOf(Day("2026-12-19"))) shouldBe null
    }
})
