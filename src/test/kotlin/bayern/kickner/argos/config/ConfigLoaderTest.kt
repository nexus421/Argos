package bayern.kickner.argos.config

import bayern.kickner.argos.ResultOf2
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.io.File

private fun parse(text: String): AppConfig = when (val result = parseConfig(text)) {
    is ResultOf2.Success -> result.value
    is ResultOf2.Failure -> throw AssertionError("rejected: ${result.value}")
}

private fun issues(text: String): List<String> = when (val result = parseConfig(text)) {
    is ResultOf2.Success -> emptyList()
    is ResultOf2.Failure -> result.value
}

/** Issues of a config with one monitor that consists of [fields]. */
private fun monitorIssues(fields: String) = issues("""{"monitors": [{"name": "A", $fields}]}""")

/** Issues of a config with a valid monitor and one webhook that consists of [fields]. */
private fun webhookIssues(fields: String) = issues("""{"monitors": [{"name": "A", "ping": "h"}], "webhooks": [{$fields}]}""")

class ConfigLoaderTest : FunSpec({

    test("a minimal config gets all defaults") {
        val config = parse("""{"monitors": [{"name": "Web", "http": "https://example.com"}]}""")

        config shouldBe AppConfig(
            title = "Service Status", host = "127.0.0.1", port = 8081, dataDir = "data", failuresBeforeAlert = 3,
            monitors = listOf(Monitor("Web", HttpCheck("https://example.com", listOf(200), null, emptyMap()), 60, 10, public = true)),
            webhooks = emptyList()
        )
    }

    test("every kind of monitor is read") {
        val config = parse(
            """{"monitors": [
                {"name": "a", "http": "http://h/x", "status": [302], "contains": "ok", "headers": {"X-A": "1"}, "intervalSeconds": 30, "timeoutSeconds": 5},
                {"name": "b", "tcp": "db.internal:5432", "public": false},
                {"name": "c", "tcp": "[2001:db8::1]:22"},
                {"name": "d", "ping": "2001:db8::1"}
            ]}"""
        )

        config.monitors.map { it.check } shouldContainExactly listOf(
            HttpCheck("http://h/x", listOf(302), "ok", mapOf("X-A" to "1")),
            TcpCheck("db.internal", 5432), TcpCheck("2001:db8::1", 22), PingCheck("2001:db8::1")
        )
        config.monitors[0].intervalSeconds shouldBe 30
        config.monitors[1].public shouldBe false
    }

    test("config.example.json and every JSON example in the docs are valid") {
        parse(File("config.example.json").readText())
        val blocks = listOf(File("README.md"), File("docs/configuration.md")).flatMap { file ->
            Regex("```json\\n(.*?)```", RegexOption.DOT_MATCHES_ALL).findAll(file.readText()).map { it.groupValues[1] }
        }
        blocks.size shouldBeGreaterThan 4
        // The examples of webhooks show only the webhook itself
        blocks.forEach { withClue(it) { if ("\"monitors\"" in it) parse(it) else webhookIssues(it.trim().removeSurrounding("{", "}")) shouldBe emptyList() } }
    }

    test("an unknown field is rejected with its path") {
        issues("""{"monitors": [{"name": "A", "ping": "h", "intervallSeconds": 5}]}""").single().let {
            it shouldContain "intervallSeconds"
            it shouldContain "monitors[0]"
        }
    }

    test("a broken document never shows up in the message") {
        listOf("""{"webhooks": [{"url": "https://h/secret"}""", """{"webhooks": [{"url": "https://h/secret", "x": 1}]}""", "", "[]").forEach {
            issues(it).single() shouldNotContain "secret"
        }
    }

    test("all issues are reported at once") {
        issues("""{"port": 0, "failuresBeforeAlert": 0, "monitors": []}""") shouldContainExactly listOf(
            "port must be between 1 and 65535", "failuresBeforeAlert must be at least 1", "monitors must not be empty"
        )
    }

    test("a name can be used only once") {
        issues("""{"monitors": [{"name": "A", "ping": "h"}, {"name": "A", "ping": "i"}]}""") shouldBe listOf("Monitor 'A': the name is used more than once")
    }

    test("broken monitors are rejected") {
        mapOf(
            """"public": true""" to "exactly one of",
            """"ping": "h", "tcp": "h:1"""" to "exactly one of",
            """"ping": "h", "contains": "x"""" to "only work with http",
            """"ping": "-f"""" to "not a hostname",
            """"ping": "h", "intervalSeconds": 10""" to "must be smaller than intervalSeconds",
            """"ping": "h", "intervalSeconds": 90000""" to "intervalSeconds must be between",
            """"ping": "h", "timeoutSeconds": 0""" to "timeoutSeconds must be at least 1",
            """"tcp": "h"""" to "host:port",
            """"tcp": "::1:22"""" to "host:port",
            """"tcp": "h:70000"""" to "must be between 1 and 65535",
            """"tcp": "-h:1"""" to "not a hostname",
            """"http": "example.com"""" to "http:// or https://",
            """"http": "https://"""" to "http:// or https://",
            """"http": "https://h", "status": []""" to "status must not be empty",
            """"http": "https://h", "status": [99]""" to "between 100 and 599",
            """"http": "https://h", "contains": " """" to "contains must not be blank",
            """"http": "https://h", "headers": {"a b": "x"}""" to "header 'a b'",
            """"http": "https://h", "headers": {"A": "x\ny"}""" to "header 'A'"
        ).forEach { (fields, expected) -> withClue(fields) { monitorIssues(fields).single() shouldContain expected } }
    }

    test("broken webhooks are rejected, they would swallow every alert") {
        mapOf(
            """"url": "h/hook"""" to "http:// or https://",
            """"url": "https://h", "body": "{\"text\": \"{{message}}\"}"""" to "unknown placeholders [message]",
            """"url": "https://h", "body": "{\"text\": \"{{ subject }}\"}"""" to "unknown placeholders",
            """"url": "https://h", "body": "{{subject}}"""" to "not valid JSON",
            """"url": "https://h", "headers": {"Content-Type": "nonsense"}, "body": "x"""" to "Content-Type is invalid"
        ).forEach { (fields, expected) -> withClue(fields) { webhookIssues(fields).single() shouldContain expected } }
    }

    test("a webhook may send plain text") {
        webhookIssues(""""url": "https://ntfy.example/t", "headers": {"content-type": "text/plain"}, "body": "{{subject}}"""") shouldBe emptyList()
    }

    test("the config is read from a file or from standard input") {
        val text = """{"monitors": [{"name": "A", "ping": "h"}]}"""
        loadConfig("-", text.byteInputStream()).isSuccess shouldBe true
        (loadConfig("/nowhere/config.json") as ResultOf2.Failure).value shouldContain "could not be read"
    }
})
