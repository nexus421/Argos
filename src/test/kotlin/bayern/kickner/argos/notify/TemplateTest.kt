package bayern.kickner.argos.notify

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class TemplateTest : FunSpec({

    test("replaces placeholders and keeps unknown ones") {
        renderTemplate("{{status}}: {{subject}} {{other}}", mapOf("status" to "DOWN", "subject" to "X"), escapeJson = false) shouldBe "DOWN: X {{other}}"
    }

    test("a value that contains a placeholder is not expanded again") {
        renderTemplate("{{body}}", mapOf("body" to "{{subject}}", "subject" to "X"), escapeJson = false) shouldBe "{{subject}}"
    }

    test("escaped values survive a JSON round trip") {
        val nasty = "\"quoted\" \\ back\nline\ttab \u0001 ü 🚨"
        val json = renderTemplate("""{"a": "{{body}}"}""", mapOf("body" to nasty), escapeJson = true)
        Json.parseToJsonElement(json).jsonObject.getValue("a").jsonPrimitive.content shouldBe nasty
        jsonEscape("\"") shouldBe "\\\""
        jsonEscape("") shouldBe ""
    }
})
