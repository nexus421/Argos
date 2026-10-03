package bayern.kickner.argos.web

import bayern.kickner.argos.config.*
import bayern.kickner.argos.db.DaySummary
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.server.testing.*
import kotlinx.serialization.json.Json
import java.io.File
import java.net.URI
import java.time.Instant
import java.time.LocalDate

private val config = AppConfig(
    monitors = listOf(
        MonitorConfig("m1", "Public API", 60, 10, TcpCheckConfig("h", 1)),
        MonitorConfig("m2", "Database", 60, 10, TcpCheckConfig("h", 2))
    ),
    statusPages = listOf(
        StatusPageConfig("public", "Public Status", listOf("m1", "m2")),
        StatusPageConfig("private", "Private Status", listOf("m1"), BasicAuthConfig("admin", "secret"))
    )
)

private val today = LocalDate.parse("2026-01-01")
private val cleanHistory = List(HISTORY_DAYS) { DaySummary(today.minusDays(HISTORY_DAYS - 1L - it), 10, 0, 20.0) }
private val troubledHistory = cleanHistory.dropLast(1) + DaySummary(today, 10, 4, 900.0)

private val allStatuses = listOf(
    MonitorStatus("m1", "Public API", MonitorState.UP, Instant.parse("2026-01-01T12:00:00Z"), 0.036, null, cleanHistory),
    MonitorStatus("m2", "Database", MonitorState.DOWN, Instant.parse("2026-01-01T12:00:30Z"), 5000.0, "Connection refused <script>", troubledHistory)
)

private val statusSource = StatusSource { page -> allStatuses.filter { it.id in page.monitorIds } }

class WebModuleTest : FunSpec({

    test("status page shows monitor names, state, latency and last check time") {
        testApplication {
            application { configureWeb(config, statusSource) }

            val html = client.get("/status/public").bodyAsText()

            html shouldContain "Public API"
            html shouldContain "Database"
            html shouldContain "UP"
            html shouldContain "DOWN"
            html shouldContain "0.04 ms"
            html shouldContain "5000 ms"
            html shouldContain "01.01.2026 12:00:30 UTC"
            html shouldNotContain "2026-01-01T12:00:30Z"
        }
    }

    test("status page draws a 30-day history chart per monitor, on public pages too") {
        testApplication {
            application { configureWeb(config, statusSource) }

            val html = client.get("/status/public").bodyAsText()

            Regex("<svg class=\"history\"").findAll(html).count() shouldBe 2
            Regex("class=\"bar-failed\"").findAll(html).count() shouldBe 1
            html shouldContain "01.01.2026: 60.0 % up, 4/10 failed, avg 900 ms"
        }
    }

    test("protected status page HTML-escapes error messages") {
        val protectedConfig = config.copy(
            statusPages = listOf(
                StatusPageConfig(
                    "both",
                    "Both",
                    listOf("m1", "m2"),
                    BasicAuthConfig("admin", "secret")
                )
            )
        )
        testApplication {
            application { configureWeb(protectedConfig, statusSource) }

            val html = client.get("/status/both") { basicAuth("admin", "secret") }.bodyAsText()

            html shouldContain "&lt;script&gt;"
            html shouldNotContain "<script>"
        }
    }

    test("public status page shows state but hides error details, protected page shows them") {
        val protectedConfig = config.copy(
            statusPages = config.statusPages + StatusPageConfig(
                "both",
                "Both",
                listOf("m1", "m2"),
                BasicAuthConfig("admin", "secret")
            )
        )
        testApplication {
            application { configureWeb(protectedConfig, statusSource) }

            val public = client.get("/status/public").bodyAsText()
            public shouldContain "DOWN"
            public shouldNotContain "Connection refused"

            val protected = client.get("/status/both") { basicAuth("admin", "secret") }.bodyAsText()
            protected shouldContain "Connection refused"
        }
    }

    test("status page only lists the monitors assigned to it") {
        testApplication {
            application { configureWeb(config, statusSource) }

            val html = client.get("/status/private") { basicAuth("admin", "secret") }.bodyAsText()

            html shouldContain "Public API"
            html shouldNotContain "Database"
        }
    }

    test("protected status page requires valid Basic Auth credentials") {
        testApplication {
            application { configureWeb(config, statusSource) }

            client.get("/status/private").status shouldBe HttpStatusCode.Unauthorized
            client.get("/status/private") { basicAuth("admin", "wrong") }.status shouldBe HttpStatusCode.Unauthorized
            client.get("/status/private") { basicAuth("other", "secret") }.status shouldBe HttpStatusCode.Unauthorized
            client.get("/status/private") { basicAuth("admin", "secret") }.status shouldBe HttpStatusCode.OK
        }
    }

    test("without a config the root answers 503 with the category only — details stay in the log — and the setup page is served") {
        testApplication {
            application { configureWeb(null, statusSource, ConfigError.ValidationError(listOf("Monitor 'x': intervalSeconds must be positive", "Monitor 'db': host 'db.internal.corp' must be a hostname"))) }

            val root = client.get("/")
            root.status shouldBe HttpStatusCode.ServiceUnavailable
            root.bodyAsText() shouldContain "/setup"
            root.bodyAsText() shouldContain "invalid (2 issue(s))"
            root.bodyAsText() shouldContain "server log"
            root.bodyAsText() shouldNotContain "intervalSeconds"
            root.bodyAsText() shouldNotContain "db.internal.corp"
            client.get("/setup").status shouldBe HttpStatusCode.OK
            client.get("/status/public").status shouldBe HttpStatusCode.NotFound
        }
    }

    test("parse errors, unreadable files and an unusable data directory are reported without their details") {
        testApplication {
            application { configureWeb(null, statusSource, ConfigError.ParseError("Failed to parse type 'Int' for input 'geheim'")) }
            client.get("/").bodyAsText().let { it shouldContain "could not be parsed"; it shouldNotContain "geheim" }
        }
        testApplication {
            application { configureWeb(null, statusSource, ConfigError.Unreadable("/opt/argos/config.json (Permission denied)")) }
            client.get("/").bodyAsText().let { it shouldContain "could not be read"; it shouldNotContain "/opt/argos" }
        }
        testApplication {
            application { configureWeb(null, statusSource, ConfigError.DataDirUnusable("'/opt/argos/data' is not a writable directory")) }
            val root = client.get("/")
            root.status shouldBe HttpStatusCode.ServiceUnavailable
            root.bodyAsText().let { it shouldContain "data directory"; it shouldNotContain "/opt/argos" }
        }
    }

    test("every response carries nosniff; only authenticated status pages are marked no-store") {
        testApplication {
            application { configureWeb(config, statusSource) }

            client.get("/").headers["X-Content-Type-Options"] shouldBe "nosniff"
            client.get("/setup").headers["X-Content-Type-Options"] shouldBe "nosniff"
            client.get("/status/public").headers[HttpHeaders.CacheControl].shouldBeNull()
            client.get("/status/private") { basicAuth("admin", "secret") }.headers[HttpHeaders.CacheControl] shouldBe "no-store"
        }
    }

    test("every script and stylesheet the setup page references resolves from /setup, with and without a config") {
        listOf(config, null).forEach { current ->
            testApplication {
                application { configureWeb(current, statusSource) }

                val html = client.get("/setup").bodyAsText()
                val references = Regex("""(?:src|href)="([^"]+)"""").findAll(html).map { it.groupValues[1] }.toList()
                references shouldContain "/setup/editor.js"
                references shouldContain "/setup/editor.css"
                references shouldContain "/setup/favicon.svg"
                // External links (the field reference on GitHub) are not served by Argos
                references.filterNot { URI(it).isAbsolute }.forEach { reference ->
                    val resolved = URI("http://localhost/setup").resolve(reference).path
                    withClue("$reference resolved from /setup as $resolved") { client.get(resolved).status shouldBe HttpStatusCode.OK }
                }
            }
        }
    }

    test("status page includes favicon and nav-icon brand header") {
        testApplication {
            application { configureWeb(config, statusSource) }
            val html = client.get("/status/public").bodyAsText()
            html shouldContain "/setup/favicon.svg"
            html shouldContain "class=\"nav-icon\""
        }
    }

    test("a missing config file is reported without exposing the path") {
        testApplication {
            application { configureWeb(null, statusSource, ConfigError.FileNotFound("/opt/argos/config.json")) }

            val root = client.get("/")
            root.status shouldBe HttpStatusCode.ServiceUnavailable
            root.bodyAsText() shouldContain "not found"
            root.bodyAsText() shouldNotContain "/opt/argos"
        }
    }

    test("with a valid config the root answers 200") {
        testApplication {
            application { configureWeb(config, statusSource) }
            client.get("/").status shouldBe HttpStatusCode.OK
        }
    }

    // The setup page (static/editor.js) POSTs its draft config.json here instead of carrying its own copy of
    // ConfigLoader.validate in JavaScript. Nothing here is ever written or read on the server; see
    // config/ConfigLoaderTest.kt for the rule-by-rule coverage of validateConfigJson itself.
    test("POST /setup/validate answers no issues for a config loadConfig would accept") {
        testApplication {
            application { configureWeb(config, statusSource) }
            val response = client.post("/setup/validate") {
                contentType(ContentType.Application.Json)
                setBody("""{"monitors":[{"id":"m1","name":"M","intervalSeconds":60,"timeoutSeconds":10,"check":{"type":"tcp","host":"h","port":1}}]}""")
            }
            response.status shouldBe HttpStatusCode.OK
            response.headers["Content-Type"] shouldContain "application/json"
            response.bodyAsText() shouldBe """{"issues":[]}"""
        }
    }

    test("POST /setup/validate reports the same rule violations ConfigLoader.validate would") {
        testApplication {
            application { configureWeb(config, statusSource) }
            val response = client.post("/setup/validate") {
                contentType(ContentType.Application.Json)
                setBody("""{"monitors":[{"id":"bad id","name":"M","intervalSeconds":60,"timeoutSeconds":10,"check":{"type":"tcp","host":"h","port":1}}]}""")
            }
            response.bodyAsText() shouldContain "Monitor ID 'bad id' must match [A-Za-z0-9_.-] and be 1-64 characters long"
        }
    }

    test("POST /setup/validate works in bootstrap mode too — it must, since that is when /setup matters most") {
        testApplication {
            application { configureWeb(null, statusSource, ConfigError.FileNotFound("/opt/argos/config.json")) }
            val response = client.post("/setup/validate") {
                contentType(ContentType.Application.Json)
                setBody("{}")
            }
            response.status shouldBe HttpStatusCode.OK
            response.bodyAsText() shouldBe """{"issues":[]}"""
        }
    }

    test("POST /setup/validate rejects a body over 1 MiB with 413 instead of parsing it") {
        testApplication {
            application { configureWeb(config, statusSource) }
            val response = client.post("/setup/validate") {
                contentType(ContentType.Application.Json)
                setBody("x".repeat(2 * 1024 * 1024))
            }
            response.status shouldBe HttpStatusCode.PayloadTooLarge
        }
    }

    // editor.js loads this file into the editor; the README shows the same document as its example
    test("the example served at /setup/example.json is the README example and passes POST /setup/validate, also in bootstrap mode") {
        val readmeExample = File("README.md").readText()
            .substringAfter("### Example `config.json`").substringAfter("```json\n").substringBefore("\n```")
        listOf(config, null).forEach { current ->
            testApplication {
                application { configureWeb(current, statusSource) }

                val example = client.get("/setup/example.json")
                example.status shouldBe HttpStatusCode.OK
                example.headers["Content-Type"] shouldContain "application/json"
                Json.parseToJsonElement(example.bodyAsText()) shouldBe Json.parseToJsonElement(readmeExample)

                val response = client.post("/setup/validate") {
                    contentType(ContentType.Application.Json)
                    setBody(example.bodyAsText())
                }
                response.bodyAsText() shouldBe """{"issues":[]}"""
            }
        }
    }
})
