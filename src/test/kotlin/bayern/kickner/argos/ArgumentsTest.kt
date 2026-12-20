package bayern.kickner.argos

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.time.Instant

class ArgumentsTest : FunSpec({

    test("without arguments Argos runs with config.json") {
        parseArguments(emptyArray()) shouldBe ResultOf2.Success(Arguments("config.json", checkOnly = false))
    }

    test("config and check can be combined") {
        parseArguments(arrayOf("config=-", "check")) shouldBe ResultOf2.Success(Arguments("-", checkOnly = true))
    }

    test("unknown arguments are rejected, also configPath of 0.2.0") {
        val result = parseArguments(arrayOf("configPath=x.json", "config="))
        (result as ResultOf2.Failure).value shouldContain "configPath=x.json config="
    }

    val start = Instant.parse("2026-12-20T12:00:00Z")

    test("the first start and a short restart are just a start") {
        startAlert(null, start).subject shouldBe "Argos started"
        startAlert(start.minusSeconds(119), start).subject shouldBe "Argos started"
    }

    test("being away for two minutes is reported with its length") {
        val alert = startAlert(start.minusSeconds(120), start)
        alert.subject shouldBe "Argos was offline"
        alert.body shouldContain "From: 20.12.2026 11:58:00 UTC"
        alert.body shouldContain "Duration: 2 min 0 s"
    }
})
